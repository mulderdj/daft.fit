// @ts-check
//
// The rider's challenges: definitions they made or picked up, the awards they
// claimed, and the quest stages those awards unlock (Phase 9b Batch 1).
//
// Claiming signs an award (kind 8) with the rider's own key, citing the
// definition and carrying the proof the grader made from the .fit. Every
// event is checked for secrets before it is signed. How much an award counts
// is never stored: it is worked out each time from the clubs list and the
// peers this device knows, so removing a club takes effect at once.

import {
  AWARD_KIND, CHALLENGE_KIND, buildAwardTemplate, buildChallengeTemplate, buildClubCardTemplate, buildTrophyCaseTemplate,
  inviteLink, parseAward, parseChallenge, readInviteLink, verifyWitness,
} from '../daft-protocol/challenges.js';
import { assertNoSecrets } from '../daft-protocol/device-sync.js';

/** @typedef {import('../daft-protocol/challenges.js').Challenge} Challenge */
/** @typedef {import('../daft-protocol/challenges.js').ChallengeRules} ChallengeRules */
/** @typedef {import('../daft-protocol/challenges.js').Award} Award */
/** @typedef {import('./challenge-grader.js').Graded} Graded */
/** @typedef {{getItem: (k: string) => string | null, setItem: (k: string, v: string) => void}} KV */

const STORE_KEY = 'daftfit:challenges.v1';
const MAX_DEFINITIONS = 500;
const MAX_AWARDS = 2000;

/** @returns {string} 16 hex */
function newChallengeId() {
  const b = new Uint8Array(8);
  crypto.getRandomValues(b);
  return [...b].map((x) => x.toString(16).padStart(2, '0')).join('');
}

/**
 * A quest stage's workout at the rider's FTP, in the app's workout shape.
 * @param {Challenge} stage @param {number} ftp
 */
function stageWorkout(stage, ftp) {
  const steps = stage.rules.steps ?? [];
  if (!steps.length || !(ftp > 0)) return null;
  return {
    meta: { name: stage.rules.title, description: stage.rules.description ?? '' },
    intervals: steps.map((s) => ({ duration: s.durationS, steps: [{ duration: s.durationS, power: Math.round((s.pct / 100) * ftp) }] })),
  };
}

/**
 * @param {{storage: KV, sharing: any, clubs: ReturnType<typeof import('./clubs.js').createClubs>,
 *   getPubkey: () => string, getKnownPeers?: () => Set<string>, now?: () => number}} deps
 */
function createChallenges({ storage, sharing, clubs, getPubkey, getKnownPeers = () => new Set(), now = Date.now }) {
  const nowS = () => Math.floor(now() / 1000);

  /** @returns {{definitions: any[], awards: any[], rides: Record<string, string>}} rides: award id -> the ride it was claimed for */
  function load() {
    try {
      const s = JSON.parse(storage.getItem(STORE_KEY) ?? 'null');
      if (s && Array.isArray(s.definitions) && Array.isArray(s.awards)) return { ...s, rides: s.rides ?? {} };
    } catch { /* start again */ }
    return { definitions: [], awards: [], rides: {} };
  }
  /** @param {{definitions: any[], awards: any[], rides: Record<string, string>}} s */
  function save(s) {
    assertNoSecrets(s);
    storage.setItem(STORE_KEY, JSON.stringify(s));
  }

  /** @returns {Challenge[]} */
  const definitions = () => load().definitions.map(parseChallenge).filter((c) => c !== null);
  /** @param {string} coordinate */
  const definition = (coordinate) => definitions().find((c) => c.coordinate === coordinate) ?? null;

  /**
   * Keeps a signed definition (from a QR code, a club, a relay): the newest
   * version of each wins.
   * @param {any} event
   */
  function keepDefinition(event) {
    const c = parseChallenge(event);
    if (!c) throw new Error('Not a valid challenge');
    const s = load();
    const old = s.definitions.map(parseChallenge).find((x) => x?.coordinate === c.coordinate);
    if (old && old.event.created_at >= c.event.created_at) return old;
    s.definitions = s.definitions.filter((e) => parseChallenge(e)?.coordinate !== c.coordinate);
    s.definitions.push(event);
    if (s.definitions.length > MAX_DEFINITIONS) throw new Error('Too many challenges');
    save(s);
    return c;
  }

  /** Makes and publishes a challenge. @param {Omit<ChallengeRules, 'id'> & {id?: string}} rules */
  async function create(rules) {
    const template = buildChallengeTemplate({ ...rules, id: rules.id ?? newChallengeId() }, nowS());
    assertNoSecrets(template);
    const { event } = await sharing.publish(template);
    return keepDefinition(event);
  }

  /**
   * Signs and publishes an award for a ride (or block) that passed.
   * @param {{coordinate: string, graded: {pass: boolean, proof: any}, rideId?: string}} input
   */
  async function claim({ coordinate, graded, rideId }) {
    if (!graded?.pass) throw new Error('This ride does not meet the challenge');
    if (!definition(coordinate)) throw new Error('Unknown challenge');
    const template = buildAwardTemplate({ athlete: getPubkey(), coordinate, proof: graded.proof, createdAt: nowS() });
    assertNoSecrets(template);
    const { event } = await sharing.publish(template);
    const award = keepAward(event);
    if (rideId) { const s = load(); s.rides[award.id] = String(rideId); save(s); }
    return award;
  }

  /** Keeps a signed award (the rider's own, or one seen in a circle). @param {any} event */
  function keepAward(event) {
    const a = parseAward(event);
    if (!a) throw new Error('Not a valid award');
    const s = load();
    if (!s.awards.some((e) => e.id === event.id)) {
      s.awards.push(event);
      if (s.awards.length > MAX_AWARDS) s.awards.shift();
      save(s);
    }
    return a;
  }

  /** Awards with how they count right now. @param {{athlete?: string}} [filter] */
  function awards({ athlete } = {}) {
    const peers = getKnownPeers();
    const { rides } = load();
    return load().awards.map(parseAward).filter((a) => a !== null && (!athlete || a.athlete === athlete))
      .map((a) => ({ ...a, trust: clubs.trustOf(/** @type {Award} */ (a), peers), challenge: definition(/** @type {Award} */ (a).coordinate),
        rideId: rides[/** @type {Award} */ (a).id] ?? null }));
  }

  /** The rider's own awards that unlock a next stage, with that stage when known. */
  function unlockedStages() {
    const me = getPubkey();
    const out = [];
    for (const a of awards({ athlete: me })) {
      const next = a.challenge?.rules.unlocks;
      if (!next) continue;
      const stage = definitions().find((c) => c.issuer === a.issuer && c.rules.id === next) ?? null;
      out.push({ from: a.coordinate, nextId: next, issuer: a.issuer, stage });
    }
    return out;
  }

  /**
   * Publishes the Trophy Case: only awards from clubs the rider follows go in.
   * @param {string[]} awardIds
   */
  async function publishTrophyCase(awardIds) {
    const mine = awards({ athlete: getPubkey() }).filter((a) => awardIds.includes(a.id));
    if (mine.some((a) => a.trust !== 'curated')) throw new Error('Only club challenges go in the Trophy Case');
    const template = buildTrophyCaseTemplate(mine, nowS());
    assertNoSecrets(template);
    return sharing.publish(template);
  }

  /** Fetches a club's challenges from the rider's servers. @param {string} issuer */
  async function fetchFrom(issuer) {
    const events = await sharing.query([{ kinds: [CHALLENGE_KIND], authors: [issuer] }]);
    return events.map((/** @type {any} */ e) => { try { return keepDefinition(e); } catch { return null; } }).filter(Boolean);
  }

  /**
   * A circle partner witnessed one of the rider's awards: add the mark,
   * publish the award again with every witness, and delete the older copy.
   * Marks that don't check out, or for an award the rider doesn't have, are
   * ignored.
   * @param {{from: string, coordinate: string, proof: string, sig: string}} mark
   */
  async function takeWitness({ from, coordinate, proof, sig }) {
    const me = getPubkey();
    const mine = awards({ athlete: me }).filter((a) => a.coordinate === coordinate && a.proofJson === proof)
      .sort((a, b) => b.createdAt - a.createdAt)[0];
    if (!mine || !verifyWitness({ pubkey: from, sig }, me, coordinate, proof)) return null;
    if (mine.witnesses.some((w) => w.pubkey === from)) return mine;
    const template = buildAwardTemplate({ athlete: me, coordinate, proof: mine.proof, witnesses: [...mine.witnesses, { pubkey: from, sig }],
      createdAt: Math.max(nowS(), mine.createdAt + 1) });
    const { event } = await sharing.publish(template);
    const next = keepAward(event);
    const s = load();
    s.awards = s.awards.filter((e) => e.id !== mine.id);
    if (s.rides[mine.id]) { s.rides[next.id] = s.rides[mine.id]; delete s.rides[mine.id]; }
    save(s);
    await sharing.publish({ kind: 5, created_at: nowS(), content: '', tags: [['e', mine.id], ['k', String(AWARD_KIND)]] });
    return next;
  }

  /** Makes and publishes a club card (name and emblem) for the rider's club. @param {{name: string, emblem?: any, id?: string}} card */
  async function createClub({ name, emblem, id }) {
    const template = buildClubCardTemplate({ id: id ?? newChallengeId(), name, ...(emblem ? { emblem } : {}) }, nowS());
    const { event } = await sharing.publish(template);
    return { event, link: inviteLink(event) };
  }

  /** What an Invite QR or link holds, without acting on it. @param {string} link */
  const openInvite = (link) => readInviteLink(link);

  /**
   * Acts on an invite: a challenge is kept; a club is added to the rider's
   * clubs and its challenges are fetched when the rider's servers answer.
   * Works offline: the link carries the signed event.
   * @param {string} link
   */
  async function acceptInvite(link) {
    const invite = readInviteLink(link);
    if (!invite) throw new Error('This invite is not valid');
    if (invite.type === 'challenge') return { ...invite, challenge: keepDefinition(invite.challenge.event) };
    clubs.subscribe({ pubkey: invite.club.issuer, name: invite.club.card.name });
    let fetched = [];
    try { fetched = await fetchFrom(invite.club.issuer); } catch { /* offline: fetched later */ }
    return { ...invite, challenges: fetched };
  }

  return {
    definitions, definition, keepDefinition, create, claim, keepAward, awards, unlockedStages, publishTrophyCase, fetchFrom,
    takeWitness, createClub, openInvite, acceptInvite, AWARD_KIND,
  };
}

export { createChallenges, stageWorkout, newChallengeId };
