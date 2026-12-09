// @ts-check
//
// The rider's challenges: definitions they made or picked up (v1 and Studio v2),
// which challenges they joined, automatic local completions, explicit
// phone-confirmed outbound awards (kind 8), dry-run calibration against past
// rides, and quest stages (Phase 9b + Challenge Studio Slice 1).
//
// Locked rule: grading runs automatically on this device for joined challenges
// and records local completions immediately, without signing or publishing any
// outbound event. Publishing a kind 8 award always requires explicit rider
// confirmation. Every stored record and outbound event passes assertNoSecrets.

import { sha256 } from '@noble/hashes/sha2.js';
import { bytesToHex } from '@noble/hashes/utils.js';
import {
  AWARD_KIND,
  CHALLENGE_KIND,
  PROOF_V2,
  GRADER_V2,
  buildAwardTemplate,
  buildChallengeTemplate,
  buildChallengeV2Template,
  buildClubCardTemplate,
  buildTrophyCaseTemplate,
  canonicalProof,
  decodePolyline,
  inviteLink,
  parseAward,
  parseChallenge,
  readInviteLink,
  verifyWitness,
  workoutStepsSha256,
} from '../daft-protocol/challenges.js';
import { assertNoSecrets } from '../daft-protocol/device-sync.js';
import { gradeBlock, gradeQuestV2, gradeRide, gradeRideV2, gradeTotalsV2, medalRankOf, nextMedalTargetOf, workoutFromSteps } from './challenge-grader.js';

/** @typedef {import('../daft-protocol/challenges.js').Challenge} Challenge */
/** @typedef {import('../daft-protocol/challenges.js').ChallengeRules} ChallengeRules */
/** @typedef {import('../daft-protocol/challenges.js').ChallengeV2Input} ChallengeV2Input */
/** @typedef {import('../daft-protocol/challenges.js').ChallengeSpecV2} ChallengeSpecV2 */
/** @typedef {import('../daft-protocol/challenges.js').Tier} Tier */
/** @typedef {import('../daft-protocol/challenges.js').Proof} Proof */
/** @typedef {import('../daft-protocol/challenges.js').Award} Award */
/** @typedef {import('./challenge-grader.js').Graded} Graded */
/** @typedef {{getItem: (k: string) => string | null, setItem: (k: string, v: string) => void}} KV */
/** @typedef {{get: (k: string) => Promise<any>, set: (k: string, v: any) => Promise<void>}} AsyncKV */
/**
 * @typedef {{
 *   coordinate: string,
 *   medal: Tier,
 *   proof: Proof,
 *   proofJson: string,
 *   rideIds: string[],
 *   earnedAt: number,
 *   publishedEventId: string | null,
 *   supersededEventId?: string | null,
 *   upgradedFrom?: Tier | null,
 * }} EarnedCompletion
 */

const STORE_KEY = 'daftfit:challenges.v1';
const MAX_DEFINITIONS = 500;
const MAX_AWARDS = 2000;

/** @param {Uint8Array} bytes */
const sha256Hex = (bytes) => bytesToHex(sha256(bytes));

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
  if (stage.version === 2 && stage.spec?.block.kind === 'workout' && stage.spec.block.steps?.length && ftp > 0) {
    return workoutFromSteps(stage.spec.block.steps, ftp, { name: stage.rules.title, description: stage.rules.description ?? '' });
  }
  const steps = stage.rules.steps ?? [];
  if (!steps.length || !(ftp > 0)) return null;
  return {
    meta: { name: stage.rules.title, description: stage.rules.description ?? '' },
    intervals: steps.map((s) => ({ duration: s.durationS, steps: [{ duration: s.durationS, power: Math.round((s.pct / 100) * ftp) }] })),
  };
}

/**
 * Dry-run calibration: tests a draft challenge against historical ride entries
 * without saving or signing anything.
 * @param {{
 *   sport: 'cycling' | 'running' | 'multisport',
 *   spec?: ChallengeSpecV2 | null,
 *   rules?: ChallengeRules | null,
 *   entries?: Array<{rideId: string, name?: string, day?: string, ride: any, fitBytes: Uint8Array, athlete?: any, summary?: any}>,
 *   assets?: {segmentPolyline?: string, segmentPoints?: Array<{lat: number, lon: number}>, workoutSteps?: any[]},
 *   parts?: Array<{coordinate: string, medal: Tier | null, proof: Proof | null}>,
 * }} input
 */
function dryRunChallenge({ sport, spec = null, rules = null, entries = [], assets = {}, parts = [] }) {
  if (spec && spec.block.kind === 'quest') {
    const g = gradeQuestV2({ spec, parts });
    return { kind: /** @type {const} */ ('quest'), totalChecked: parts.length, medal: g.medal, done: g.progress.done, of: g.progress.of };
  }
  if (spec && spec.block.kind === 'totals') {
    const res = gradeTotalsV2({ sport, spec, entries, joinedAt: null });
    return {
      kind: /** @type {const} */ ('totals'),
      totalChecked: entries.length,
      passed: res.pass,
      medal: res.medal,
      value: res.value,
      next: res.next,
      qualifyingSessions: res.rideIds.length,
      rideIds: res.rideIds,
    };
  }

  /** @type {Record<Tier, number>} */
  const medalCounts = { bronze: 0, silver: 0, gold: 0, signature: 0 };
  const hits = [];

  for (const item of entries) {
    if (spec) {
      const g = gradeRideV2({
        ride: item.ride,
        fitBytes: item.fitBytes,
        sport,
        spec,
        athlete: item.athlete,
        summary: item.summary,
        joinedAt: null,
        assets,
      });
      if (g.pass && g.medal) {
        medalCounts[g.medal]++;
        hits.push({
          rideId: item.rideId,
          name: item.name ?? item.summary?.name ?? '',
          day: item.day ?? item.summary?.day ?? g.proof?.completed_at?.slice(0, 10) ?? '',
          medal: g.medal,
          value: g.value,
          proof: g.proof,
        });
      }
    } else if (rules) {
      const g = gradeRide({ ride: item.ride, fitBytes: item.fitBytes, rules, athlete: item.athlete });
      if (g.pass) {
        medalCounts[rules.tier]++;
        hits.push({
          rideId: item.rideId,
          name: item.name ?? item.summary?.name ?? '',
          day: item.day ?? item.summary?.day ?? g.proof.completed_at.slice(0, 10),
          medal: rules.tier,
          value: g.proof.distance_m ?? g.proof.climb_m ?? g.proof.compliance_pct ?? g.proof.duration_s,
          proof: g.proof,
        });
      }
    }
  }

  const lowerIsBetter = spec?.block.kind === 'segment'
    || (spec?.block.kind === 'best_effort' && spec.block.metric === 'run_distance_s');
  hits.sort((a, b) => {
    const mr = medalRankOf(b.medal) - medalRankOf(a.medal);
    if (mr !== 0) return mr;
    if (a.value != null && b.value != null && a.value !== b.value) {
      return lowerIsBetter ? a.value - b.value : b.value - a.value;
    }
    return String(b.day).localeCompare(String(a.day));
  });

  return {
    kind: /** @type {const} */ ('per-ride'),
    totalChecked: entries.length,
    passedCount: hits.length,
    medalCounts,
    bestHit: hits[0] ?? null,
    hits,
  };
}

/**
 * @param {{storage: KV, sharing: any, clubs: ReturnType<typeof import('./clubs.js').createClubs>,
 *   getPubkey: () => string, getKnownPeers?: () => Set<string>, now?: () => number,
 *   assetStore?: AsyncKV | null}} deps
 */
function createChallenges({ storage, sharing, clubs, getPubkey, getKnownPeers = () => new Set(), now = Date.now, assetStore = null }) {
  const nowS = () => Math.floor(now() / 1000);
  /** @type {Map<string, string>} sha256 -> utf8 text mirror for synchronous access after load/put */
  const memoryAssets = new Map();

  /**
   * @returns {{
   *   definitions: any[],
   *   awards: any[],
   *   rides: Record<string, string>,
   *   joined: Record<string, number>,
   *   left: Record<string, number>,
   *   earned: Record<string, EarnedCompletion>,
   *   trophyPick: string[],
   *   withdrawn?: string[],
   * }}
   */
  function load() {
    try {
      const s = JSON.parse(storage.getItem(STORE_KEY) ?? 'null');
      if (s && Array.isArray(s.definitions) && Array.isArray(s.awards)) {
        return {
          definitions: s.definitions,
          awards: s.awards,
          rides: s.rides && typeof s.rides === 'object' ? s.rides : {},
          joined: s.joined && typeof s.joined === 'object' ? s.joined : {},
          left: s.left && typeof s.left === 'object' ? s.left : {},
          earned: s.earned && typeof s.earned === 'object' ? s.earned : {},
          trophyPick: Array.isArray(s.trophyPick) ? s.trophyPick : [],
          ...(Array.isArray(s.withdrawn) ? { withdrawn: s.withdrawn } : {}),
        };
      }
    } catch { /* start again */ }
    return { definitions: [], awards: [], rides: {}, joined: {}, left: {}, earned: {}, trophyPick: [] };
  }

  /** @param {ReturnType<typeof load>} s */
  function save(s) {
    assertNoSecrets(s);
    storage.setItem(STORE_KEY, JSON.stringify(s));
  }

  /** Stores a large segment/workout text asset in IndexedDB (and memory cache), keyed by SHA-256. @param {string | Uint8Array} raw */
  async function putAsset(raw) {
    const bytes = typeof raw === 'string' ? new TextEncoder().encode(raw) : raw;
    const text = typeof raw === 'string' ? raw : new TextDecoder('utf-8').decode(raw);
    assertNoSecrets(text);
    const hash = sha256Hex(bytes);
    memoryAssets.set(hash, text);
    if (assetStore) await assetStore.set(hash, text);
    return { sha256: hash, bytes, text };
  }

  /** @param {string} hash @returns {Promise<string | null>} */
  async function getAsset(hash) {
    if (memoryAssets.has(hash)) return memoryAssets.get(hash) ?? null;
    if (!assetStore) return null;
    const found = await assetStore.get(hash).catch(() => null);
    if (typeof found === 'string') {
      memoryAssets.set(hash, found);
      return found;
    }
    return null;
  }

  /** @returns {Challenge[]} */
  const definitions = () => load().definitions.map(parseChallenge).filter((c) => c !== null);
  /** @param {string} coordinate */
  const definition = (coordinate) => definitions().find((c) => c.coordinate === coordinate) ?? null;

  /**
   * Keeps a signed definition (from a QR code, a club, a circle, a relay): the
   * newest version of each wins.
   * @param {any} event
   * @param {{join?: boolean, joinedAt?: number}} [opts]
   */
  function keepDefinition(event, opts = {}) {
    const c = parseChallenge(event);
    if (!c) throw new Error('Not a valid challenge');
    const s = load();
    if ((s.withdrawn ?? []).includes(c.coordinate)) throw new Error('This challenge was withdrawn');
    const old = s.definitions.map(parseChallenge).find((x) => x?.coordinate === c.coordinate);
    const chosen = old && old.event.created_at >= c.event.created_at ? old : c;
    if (!old || old.event.created_at < c.event.created_at) {
      s.definitions = s.definitions.filter((e) => parseChallenge(e)?.coordinate !== c.coordinate);
      s.definitions.push(event);
      if (s.definitions.length > MAX_DEFINITIONS) throw new Error('Too many challenges');
    }
    if (opts.join && s.joined[chosen.coordinate] === undefined) {
      const at = Number.isFinite(opts.joinedAt) ? /** @type {number} */ (opts.joinedAt) : now();
      s.joined[chosen.coordinate] = at;
      if (s.left[chosen.coordinate] !== undefined && at >= s.left[chosen.coordinate]) delete s.left[chosen.coordinate];
    }
    // a joined quest's parts are graded too: join those kept here (unless left after the quest was joined)
    if (s.joined[chosen.coordinate] !== undefined && chosen.spec?.block.kind === 'quest') {
      const qJoin = s.joined[chosen.coordinate];
      const kept = new Set(s.definitions.map((e) => parseChallenge(e)?.coordinate));
      for (const part of chosen.spec.block.parts) {
        if (kept.has(part) && s.joined[part] === undefined && (s.left[part] ?? 0) < qJoin) {
          s.joined[part] = qJoin;
          delete s.left[part];
        }
      }
    }
    // a stage that arrives after its quest was joined: joined with the quest (only when new here,
    // so a stage the rider left after joining the quest stays left)
    if (!old && s.joined[chosen.coordinate] === undefined) {
      for (const e of s.definitions) {
        const q = parseChallenge(e);
        if (q?.spec?.block.kind === 'quest' && s.joined[q.coordinate] !== undefined
          && q.spec.block.parts.includes(chosen.coordinate) && (s.left[chosen.coordinate] ?? 0) < s.joined[q.coordinate]) {
          s.joined[chosen.coordinate] = s.joined[q.coordinate];
          delete s.left[chosen.coordinate];
          break;
        }
      }
    }
    save(s);
    return chosen;
  }

  /** Marks a challenge as joined (preserving existing joinedAt if already joined). @param {string} coordinate @param {number} [at] */
  function joinChallenge(coordinate, at = now()) {
    const c = definition(coordinate);
    if (!c) throw new Error('Unknown challenge');
    const s = load();
    if (s.joined[coordinate] === undefined) {
      s.joined[coordinate] = at;
      delete s.left[coordinate];
      if (c.spec?.block.kind === 'quest') {
        const kept = new Set(s.definitions.map((e) => parseChallenge(e)?.coordinate));
        for (const part of c.spec.block.parts) {
          if (kept.has(part) && s.joined[part] === undefined && (s.left[part] ?? 0) < at) {
            s.joined[part] = at;
            delete s.left[part];
          }
        }
      }
      save(s);
    }
    return s.joined[coordinate];
  }

  /** Leaves a challenge without deleting earned awards or rides. @param {string} coordinate @param {number} [at] */
  function leaveChallenge(coordinate, at = now()) {
    const s = load();
    const prevLeft = s.left[coordinate] ?? 0;
    if (s.joined[coordinate] !== undefined || at > prevLeft) {
      delete s.joined[coordinate];
      s.left[coordinate] = Math.max(at, prevLeft);
      save(s);
    }
    return s.left[coordinate];
  }

  /**
   * LWW merge of challenge membership between phone and paired computer.
   * @param {{coordinate: string, event?: any, joinedAt?: number | null, leftAt?: number | null}} input
   * @returns {boolean} whether definition or membership changed
   */
  function applyMembership({ coordinate, event = null, joinedAt: jAt = null, leftAt: lAt = null }) {
    let changed = false;
    if (event) {
      const before = definition(coordinate);
      const kept = keepDefinition(event);
      if (!before || before.event.id !== kept.event.id) changed = true;
    }
    const c = definition(coordinate);
    if (!c) return changed;
    const s = load();
    const remoteJ = Number.isFinite(jAt) && Number(jAt) > 0 ? Number(jAt) : 0;
    const remoteL = Number.isFinite(lAt) && Number(lAt) > 0 ? Number(lAt) : 0;
    const localJ = s.joined[coordinate] ?? 0;
    const localL = s.left[coordinate] ?? 0;
    const remoteBest = Math.max(remoteJ, remoteL);
    const localBest = Math.max(localJ, localL);

    if (remoteBest > localBest) {
      if (remoteJ >= remoteL && remoteJ > 0) {
        if (s.joined[coordinate] !== remoteJ) {
          s.joined[coordinate] = remoteJ;
          delete s.left[coordinate];
          if (c.spec?.block.kind === 'quest') {
            const kept = new Set(s.definitions.map((e) => parseChallenge(e)?.coordinate));
            for (const part of c.spec.block.parts) {
              if (kept.has(part) && s.joined[part] === undefined && (s.left[part] ?? 0) < remoteJ) {
                s.joined[part] = remoteJ;
                delete s.left[part];
              }
            }
          }
          save(s);
          changed = true;
        }
      } else if (remoteL > remoteJ) {
        if (s.joined[coordinate] !== undefined || (s.left[coordinate] ?? 0) < remoteL) {
          delete s.joined[coordinate];
          s.left[coordinate] = remoteL;
          save(s);
          changed = true;
        }
      }
    }
    return changed;
  }

  /** @param {string} coordinate */
  const joinedAt = (coordinate) => load().joined[coordinate] ?? null;
  /** @param {string} coordinate */
  const leftAt = (coordinate) => load().left[coordinate] ?? null;
  /** @param {string} coordinate */
  const isJoined = (coordinate) => load().joined[coordinate] !== undefined;
  /** All challenges currently joined by the rider, with joinedAt. */
  function joinedChallenges() {
    const s = load();
    return definitions()
      .filter((c) => s.joined[c.coordinate] !== undefined)
      .map((c) => ({ challenge: c, joinedAt: s.joined[c.coordinate] }));
  }

  /** Makes and publishes a v1 challenge. @param {Omit<ChallengeRules, 'id'> & {id?: string}} rules */
  async function create(rules) {
    const template = buildChallengeTemplate({ ...rules, id: rules.id ?? newChallengeId() }, nowS());
    assertNoSecrets(template);
    const { event } = await sharing.publish(template);
    return keepDefinition(event, { join: true });
  }

  /**
   * Makes and publishes a v2 Studio challenge (with optional large asset stored locally).
   * @param {Omit<ChallengeV2Input, 'id'> & {id?: string}} input
   * @param {{assetBytes?: Uint8Array | string | null}} [opts]
   */
  async function createV2(input, opts = {}) {
    let blob = input.blob;
    if (opts.assetBytes) {
      const stored = await putAsset(opts.assetBytes);
      const kind = input.spec.block.kind === 'segment' ? 'segment' : 'workout';
      blob = { sha256: stored.sha256, kind };
    }
    const full = { ...input, id: input.id ?? newChallengeId(), ...(blob ? { blob } : {}) };
    const template = buildChallengeV2Template(full, nowS());
    assertNoSecrets(template);
    const { event } = await sharing.publish(template);
    return keepDefinition(event, { join: true });
  }

  /**
   * Records a local earned completion (or upgrades to a higher medal) without
   * signing or publishing an outbound Nostr event.
   * @param {{coordinate: string, medal: Tier, proof: Proof, rideIds: string[]}} input
   * @returns {{updated: boolean, completion: EarnedCompletion}}
   */
  function recordEarned({ coordinate, medal, proof, rideIds }) {
    if (!definition(coordinate)) throw new Error('Unknown challenge');
    const proofJson = canonicalProof(proof);
    const s = load();
    const prev = s.earned[coordinate];
    if (prev && medalRankOf(medal) <= medalRankOf(prev.medal)) {
      return { updated: false, completion: prev };
    }
    /** @type {EarnedCompletion} */
    const next = {
      coordinate,
      medal,
      proof,
      proofJson,
      rideIds: [...new Set(rideIds.map(String))],
      earnedAt: now(),
      publishedEventId: null,
      ...(prev?.publishedEventId ? { supersededEventId: prev.publishedEventId } : prev?.supersededEventId ? { supersededEventId: prev.supersededEventId } : {}),
      ...(prev ? { upgradedFrom: prev.medal } : {}),
    };
    s.earned[coordinate] = next;
    save(s);
    return { updated: true, completion: next };
  }

  /** All local earned completions, enriched with their challenge definition and trust. */
  function earned() {
    const s = load();
    const published = new Map(awards({ athlete: getPubkey() }).map((a) => [a.id, a]));
    return Object.values(s.earned).map((e) => ({
      ...e,
      challenge: definition(e.coordinate),
      publishedAward: e.publishedEventId ? (published.get(e.publishedEventId) ?? null) : null,
    }));
  }

  /** Local completions associated with a specific ride id. @param {string} rideId */
  function earnedForRide(rideId) {
    const id = String(rideId);
    return earned().filter((e) => e.rideIds.includes(id));
  }

  /**
   * One challenge against some rides: what each passing ride (or block of
   * rides) earned, and the progress. Null when a file it needs is missing.
   * Quests are graded from their stages instead (gradeQuest).
   * @param {Challenge} c @param {number | null} jAt when the rider joined
   * @param {Array<{rideId: string, ride: any, fitBytes: Uint8Array, athlete?: any, summary?: any}>} entries
   * @returns {Promise<{hits: Array<{medal: Tier, proof: Proof, rideIds: string[]}>, value: number | null, perRide: boolean, progress: {value: number | null, medal: Tier | null, next: {medal: Tier, target: number} | null}, reasons: string[]} | null>}
   */
  async function gradeChallenge(c, jAt, entries) {
    /** @type {Array<{medal: Tier, proof: Proof, rideIds: string[]}>} */
    const hits = [];
    /** @type {string[]} */
    const reasons = [];
    if (c.version === 2 && c.spec) {
      const spec = c.spec;
      if (spec.block.kind === 'totals') {
        const g = gradeTotalsV2({ sport: c.rules.sport, spec, entries, joinedAt: jAt });
        if (g.pass && g.medal && g.proof) hits.push({ medal: g.medal, proof: g.proof, rideIds: g.rideIds });
        else reasons.push(...(g.reasons ?? []));
        return { hits, value: g.value, perRide: false, progress: { value: g.value, medal: g.medal, next: g.next }, reasons };
      }
      if (spec.block.kind === 'quest') return null;
      const assets = await assetsOf(c);
      if (!assets) return null;
      const lowerIsBetter = spec.block.kind === 'segment'
        || (spec.block.kind === 'best_effort' && spec.block.metric === 'run_distance_s');
      let bestVal = null;
      for (const item of entries) {
        const g = gradeRideV2({
          ride: item.ride, fitBytes: item.fitBytes, sport: c.rules.sport, spec,
          athlete: item.athlete, summary: item.summary, joinedAt: jAt, assets,
        });
        if (g.value !== null && (bestVal === null || (lowerIsBetter ? g.value < bestVal : g.value > bestVal))) bestVal = g.value;
        if (g.pass && g.medal && g.proof) hits.push({ medal: g.medal, proof: g.proof, rideIds: [item.rideId] });
        else reasons.push(...g.reasons);
      }
      return { hits, value: bestVal, perRide: true, progress: { value: bestVal, medal: null, next: null }, reasons };
    }
    // v1 definitions joined by the rider
    const eligible = jAt === null ? entries : entries.filter((e) => Number(e.ride?.start ?? e.summary?.start ?? 0) >= jAt);
    if (c.rules.minSessions !== undefined) {
      const graded = eligible.map((e) => ({ rideId: e.rideId, g: gradeRide({ ride: e.ride, fitBytes: e.fitBytes, rules: c.rules, athlete: e.athlete }) }));
      const blk = gradeBlock(c.rules, graded.map((x) => x.g));
      if (blk.pass && blk.proof) hits.push({ medal: c.rules.tier, proof: blk.proof, rideIds: graded.filter((x) => x.g.pass).map((x) => x.rideId) });
      else reasons.push('sessions');
      return {
        hits, value: blk.sessions, perRide: false, reasons,
        progress: { value: blk.sessions, medal: blk.pass ? c.rules.tier : null, next: blk.pass ? null : { medal: c.rules.tier, target: /** @type {number} */ (c.rules.minSessions) } },
      };
    }
    for (const item of eligible) {
      const g = gradeRide({ ride: item.ride, fitBytes: item.fitBytes, rules: c.rules, athlete: item.athlete });
      if (g.pass) hits.push({ medal: c.rules.tier, proof: g.proof, rideIds: [item.rideId] });
      else reasons.push(...g.reasons);
    }
    return { hits, value: null, perRide: false, progress: { value: null, medal: hits.length ? c.rules.tier : null, next: null }, reasons };
  }

  /**
   * On the phone, once the rider said yes: grades the challenge again from
   * the phone's own rides (or, for a quest, its own stage medals), keeps the
   * best result and signs and publishes it. Nothing is signed when it fails.
   * @param {string} coordinate
   * @param {Array<{rideId: string, ride: any, fitBytes: Uint8Array, athlete?: any, summary?: any}>} entries
   * @returns {Promise<{passed: false, reasons: string[]} | {passed: true, award: any}>}
   */
  async function claimRegraded(coordinate, entries) {
    const c = definition(coordinate);
    if (!c) throw new Error('This phone does not have that challenge yet');
    if (c.version === 2 && c.spec?.block.kind === 'quest') {
      const g = gradeQuest(c);
      if (!g.pass || !g.medal || !g.proof) return { passed: false, reasons: g.reasons };
      const ids = c.spec.block.parts.flatMap((p) => load().earned[p]?.rideIds ?? []);
      recordEarned({ coordinate, medal: g.medal, proof: g.proof, rideIds: ids });
      return { passed: true, award: await publishAward(coordinate) };
    }
    const g = await gradeChallenge(c, joinedAt(coordinate), entries);
    if (!g) return { passed: false, reasons: ['file'] };
    if (!g.hits.length) return { passed: false, reasons: [...new Set(g.reasons)] };
    const best = g.hits.reduce((a, h) => (medalRankOf(h.medal) > medalRankOf(a.medal) ? h : a), g.hits[0]);
    recordEarned({ coordinate, medal: best.medal, proof: best.proof, rideIds: best.rideIds });
    return { passed: true, award: await publishAward(coordinate) };
  }

  /**
   * Automatically grades joined challenges against the rider's rides. When
   * `autoPublish` is true (on the phone / device holding the rider's own key),
   * newly earned or upgraded medals for joined challenges are signed and
   * published automatically without an extra tap; on a paired computer
   * (`autoPublish: false`), grading stays local until the phone signs.
   * @param {Array<{rideId: string, ride: any, fitBytes: Uint8Array, athlete?: any, summary?: any}>} entries
   * @param {{autoPublish?: boolean}} [opts]
   * @returns {Promise<{newlyEarned: EarnedCompletion[], autoPublished: Award[], progress: Record<string, {value: number | null, medal: Tier | null, next: {medal: Tier, target: number} | null}>}>}
   */
  async function autoGradeRides(entries, { autoPublish = false } = {}) {
    const joinedList = joinedChallenges();
    /** @type {EarnedCompletion[]} */
    const newlyEarned = [];
    /** @type {Award[]} */
    const autoPublished = [];
    /** @type {Record<string, {value: number | null, medal: Tier | null, next: {medal: Tier, target: number} | null}>} */
    const progress = {};
    if (!joinedList.length || !entries.length) return { newlyEarned, autoPublished, progress };

    for (const { challenge: c, joinedAt: jAt } of joinedList) {
      if (c.version === 2 && c.spec?.block.kind === 'quest') continue;
      // one challenge that cannot be graded never stops the others
      const g = await gradeChallenge(c, jAt, entries).catch(() => null);
      if (!g) continue;
      for (const hit of g.hits) {
        const rec = recordEarned({ coordinate: c.coordinate, medal: hit.medal, proof: hit.proof, rideIds: hit.rideIds });
        if (rec.updated) newlyEarned.push(rec.completion);
      }
      if (autoPublish && load().earned[c.coordinate] && !load().earned[c.coordinate].publishedEventId) {
        const award = await publishAward(c.coordinate).catch(() => null);
        if (award) autoPublished.push(award);
      }
      const curEarned = load().earned[c.coordinate]?.medal ?? null;
      progress[c.coordinate] = g.perRide
        ? { value: g.value, medal: curEarned, next: nextMedalTargetOf(/** @type {any} */ (c.spec).block.medals, curEarned) }
        : g.progress;
    }

    // quests last: they roll up the medals just earned on their parts
    for (const { challenge: c } of joinedList) {
      if (c.version !== 2 || c.spec?.block.kind !== 'quest') continue;
      let g;
      try { g = gradeQuest(c); } catch { continue; }
      progress[c.coordinate] = { value: g.value, medal: g.medal, next: null };
      if (g.pass && g.medal && g.proof) {
        const ids = c.spec.block.parts.flatMap((p) => load().earned[p]?.rideIds ?? []);
        const rec = recordEarned({ coordinate: c.coordinate, medal: g.medal, proof: g.proof, rideIds: ids });
        if (rec.updated) newlyEarned.push(rec.completion);
        if (autoPublish && load().earned[c.coordinate] && !load().earned[c.coordinate].publishedEventId) {
          const award = await publishAward(c.coordinate).catch(() => null);
          if (award) autoPublished.push(award);
        }
      }
    }
    if (autoPublished.length) {
      const latest = load().earned;
      for (let i = 0; i < newlyEarned.length; i++) {
        if (latest[newlyEarned[i].coordinate]) newlyEarned[i] = latest[newlyEarned[i].coordinate];
      }
    }
    return { newlyEarned, autoPublished, progress };
  }

  /**
   * What a per-ride v2 challenge needs besides its definition: a segment's
   * line or a workout's steps, from the definition or its stored file.
   * Null when the file is missing here.
   * @param {Challenge} c
   * @returns {Promise<{segmentPolyline?: string, workoutSteps?: any[]} | null>}
   */
  async function assetsOf(c) {
    const block = /** @type {ChallengeSpecV2} */ (c.spec).block;
    if (block.kind === 'segment') {
      const line = block.polyline ?? (c.blob?.kind === 'segment' ? await getAsset(c.blob.sha256) : null);
      return line ? { segmentPolyline: line } : null;
    }
    if (block.kind === 'workout' && !block.steps?.length) {
      const text = c.blob?.kind === 'workout' ? await getAsset(c.blob.sha256) : null;
      try {
        const steps = text ? JSON.parse(text) : null;
        return Array.isArray(steps) && workoutStepsSha256(steps) === block.workoutSha256 ? { workoutSteps: steps } : null;
      } catch { return null; }
    }
    return {};
  }

  /** A quest graded from the rider's local completions of its parts. @param {Challenge} c */
  function gradeQuest(c) {
    const s = load();
    const block = /** @type {any} */ (c.spec).block;
    const parts = block.parts.map((/** @type {string} */ coordinate) => ({
      coordinate,
      medal: s.earned[coordinate]?.medal ?? null,
      proof: s.earned[coordinate]?.proof ?? null,
    }));
    return gradeQuestV2({ spec: /** @type {ChallengeSpecV2} */ (c.spec), parts });
  }

  /**
   * The rider's joined quests with each part's state, and the next part to
   * ride (for an ordered quest, the first not yet earned; else every part
   * not yet earned).
   */
  function questStages() {
    const s = load();
    return joinedChallenges()
      .filter(({ challenge: c }) => c.version === 2 && c.spec?.block.kind === 'quest')
      .map(({ challenge: c }) => {
        const block = /** @type {any} */ (c.spec).block;
        const parts = block.parts.map((/** @type {string} */ coordinate) => ({
          coordinate,
          challenge: definition(coordinate),
          medal: s.earned[coordinate]?.medal ?? null,
        }));
        const open = parts.filter((/** @type {any} */ x) => !x.medal);
        return {
          quest: c,
          parts,
          next: block.mode === 'ordered' ? open.slice(0, 1) : open,
          medal: s.earned[c.coordinate]?.medal ?? null,
        };
      });
  }

  /**
   * Explicitly signs and publishes an earned local completion as a Nostr kind 8
   * award (replacing any superseded lower-medal award via NIP-09 kind 5).
   * @param {string} coordinate
   */
  async function publishAward(coordinate) {
    const s = load();
    const item = s.earned[coordinate];
    if (!item) throw new Error('No earned completion to publish');
    if (item.publishedEventId) {
      const existing = awards({ athlete: getPubkey() }).find((a) => a.id === item.publishedEventId);
      if (existing) return existing;
    }
    const oldEvent = item.supersededEventId ? s.awards.find((e) => e.id === item.supersededEventId) : null;
    const createdAt = oldEvent ? Math.max(nowS(), (oldEvent.created_at ?? 0) + 1) : nowS();
    const template = buildAwardTemplate({ athlete: getPubkey(), coordinate, proof: item.proof, createdAt });
    assertNoSecrets(template);
    const { event } = await sharing.publish(template);
    const award = keepAward(event);

    const next = load();
    const lastRideId = item.rideIds[item.rideIds.length - 1];
    if (lastRideId) next.rides[award.id] = String(lastRideId);
    if (item.supersededEventId) {
      next.awards = next.awards.filter((e) => e.id !== item.supersededEventId);
      delete next.rides[item.supersededEventId];
    }
    if (next.earned[coordinate]) {
      next.earned[coordinate] = {
        ...next.earned[coordinate],
        publishedEventId: award.id,
        supersededEventId: null,
      };
    }
    save(next);

    if (item.supersededEventId) {
      await sharing.publish({
        kind: 5,
        created_at: Math.max(nowS(), createdAt),
        content: '',
        tags: [['e', item.supersededEventId], ['k', String(AWARD_KIND)]],
      }).catch(() => null);
    }
    return award;
  }

  /**
   * Signs and publishes an award for a ride (or block) that passed (Phase 9b v1 API + v2 bridge).
   * @param {{coordinate: string, graded: {pass: boolean, proof: any, medal?: Tier}, rideId?: string}} input
   */
  async function claim({ coordinate, graded, rideId }) {
    if (!graded?.pass) throw new Error('This ride does not meet the challenge');
    const def = definition(coordinate);
    if (!def) throw new Error('Unknown challenge');
    const template = buildAwardTemplate({ athlete: getPubkey(), coordinate, proof: graded.proof, createdAt: nowS() });
    assertNoSecrets(template);
    const { event } = await sharing.publish(template);
    const award = keepAward(event);
    const s = load();
    if (rideId) s.rides[award.id] = String(rideId);
    const medal = graded.proof?.medal ?? graded.medal ?? def.rules.tier;
    s.earned[coordinate] = {
      coordinate,
      medal,
      proof: graded.proof,
      proofJson: canonicalProof(graded.proof),
      rideIds: rideId ? [String(rideId)] : [],
      earnedAt: now(),
      publishedEventId: award.id,
    };
    save(s);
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
      .map((a) => ({
        ...a,
        trust: clubs.trustOf(/** @type {Award} */ (a), peers),
        challenge: definition(/** @type {Award} */ (a).coordinate),
        rideId: rides[/** @type {Award} */ (a).id] ?? null,
      }));
  }

  /**
   * What a paired computer may read (phone -> computer, read-only): each kept
   * definition with when the rider joined it, and each award. Signed public
   * events only.
   * @returns {Array<[string, Record<string, any>]>}
   */
  function replicaRecords() {
    const s = load();
    /** @type {Array<[string, Record<string, any>]>} */
    const out = [];
    for (const e of s.definitions) {
      const c = parseChallenge(e);
      if (c) {
        out.push([`d:${c.coordinate}`, {
          event: e,
          joinedAt: s.joined[c.coordinate] ?? null,
          leftAt: s.left[c.coordinate] ?? null,
        }]);
      }
    }
    for (const e of s.awards) out.push([`a:${e.id}`, { event: e, rideId: s.rides[e.id] ?? null }]);
    assertNoSecrets(out);
    return out;
  }

  /**
   * Takes the phone's copy (computer side): keeps its definitions and awards
   * (each checked by its signature) and merges joined/left timestamps via LWW.
   * Never signs.
   * @param {Array<{id: string, data: Record<string, any>}>} records
   * @returns {number} how many were new or changed here
   */
  function adoptReplica(records) {
    let added = 0;
    for (const r of records) {
      try {
        if (r.id.startsWith('d:')) {
          const coord = r.id.slice(2);
          if (applyMembership({
            coordinate: coord,
            event: r.data.event,
            joinedAt: Number.isFinite(r.data.joinedAt) ? r.data.joinedAt : null,
            leftAt: Number.isFinite(r.data.leftAt) ? r.data.leftAt : null,
          })) {
            added++;
          }
        } else if (r.id.startsWith('a:')) {
          const s = load();
          if (s.awards.some((e) => e.id === r.data.event?.id)) continue;
          const a = keepAward(r.data.event);
          const n = load();
          if (typeof r.data.rideId === 'string') n.rides[a.id] = r.data.rideId;
          // the phone published a medal earned here too: it no longer waits
          const mine = n.earned[a.coordinate];
          if (a.athlete === getPubkey() && mine && !mine.publishedEventId && a.proofJson === mine.proofJson) {
            n.earned[a.coordinate] = { ...mine, publishedEventId: a.id, supersededEventId: null };
          }
          save(n);
          added++;
        }
      } catch { /* not valid: skipped */ }
    }
    return added;
  }

  /** Persisted Trophy Case selection IDs (up to 4). */
  const trophySelection = () => load().trophyPick;
  /** @param {string[]} ids */
  function setTrophySelection(ids) {
    const s = load();
    s.trophyPick = [...new Set(ids.map(String))].slice(0, 4);
    save(s);
    return s.trophyPick;
  }

  /** The rider's own awards (or local completions) that unlock a next stage, with that stage when known. */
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
    setTrophySelection(awardIds);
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
   * @param {{from: string, coordinate: string, proof: string, sig: string}} mark
   */
  async function takeWitness({ from, coordinate, proof, sig }) {
    const me = getPubkey();
    const mine = awards({ athlete: me }).filter((a) => a.coordinate === coordinate && a.proofJson === proof)
      .sort((a, b) => b.createdAt - a.createdAt)[0];
    if (!mine || !verifyWitness({ pubkey: from, sig }, me, coordinate, proof)) return null;
    if (mine.witnesses.some((w) => w.pubkey === from)) return mine;
    const template = buildAwardTemplate({
      athlete: me,
      coordinate,
      proof: mine.proof,
      witnesses: [...mine.witnesses, { pubkey: from, sig }],
      createdAt: Math.max(nowS(), mine.createdAt + 1),
    });
    const { event } = await sharing.publish(template);
    const next = keepAward(event);
    const s = load();
    s.awards = s.awards.filter((e) => e.id !== mine.id);
    if (s.rides[mine.id]) { s.rides[next.id] = s.rides[mine.id]; delete s.rides[mine.id]; }
    if (s.earned[coordinate]?.publishedEventId === mine.id) s.earned[coordinate].publishedEventId = next.id;
    save(s);
    await sharing.publish({ kind: 5, created_at: nowS(), content: '', tags: [['e', mine.id], ['k', String(AWARD_KIND)]] });
    return next;
  }

  /**
   * Takes a challenge off this device: its definition and joining go; medals already
   * earned stay. @param {string} coordinate @param {{withdrawn?: boolean}} [opts]
   */
  function forget(coordinate, { withdrawn = false } = {}) {
    const s = load();
    s.definitions = s.definitions.filter((e) => parseChallenge(e)?.coordinate !== coordinate);
    delete s.joined[coordinate];
    delete s.left[coordinate];
    if (withdrawn) s.withdrawn = [...new Set([...(s.withdrawn ?? []), coordinate])].slice(-500);
    save(s);
  }

  /**
   * The organiser withdraws their own challenge: a deletion is published, and the
   * definition leaves this device for good. Members keep the medals they earned.
   * @param {string} coordinate
   */
  async function withdraw(coordinate) {
    const c = definition(coordinate);
    if (!c) throw new Error('Unknown challenge');
    if (c.issuer !== getPubkey()) throw new Error('Only the organiser can withdraw a challenge');
    await sharing.publish({
      kind: 5, created_at: nowS(), content: 'Withdrawn by the organiser',
      tags: [['e', c.event.id], ['a', coordinate], ['k', String(c.event.kind)]],
    });
    forget(coordinate, { withdrawn: true });
  }

  /**
   * A challenge's leaderboard among given riders (a circle's members): the medals they
   * chose to publish for it, each rider's best, best first. Read-only.
   * @param {string} coordinate @param {string[]} athletes
   * @param {{spec?: any, tier?: Tier}} [about] the challenge, when it is not kept here
   * @returns {Promise<Array<{athlete: string, medal: Tier | null, value: number | null, at: string, witnesses: number}>>}
   */
  async function standings(coordinate, athletes, about = {}) {
    const who = [...new Set(athletes.filter((p) => /^[0-9a-f]{64}$/.test(p)))].slice(0, 200);
    if (!who.length) return [];
    const events = await sharing.query([{ kinds: [AWARD_KIND], authors: who, '#a': [coordinate] }]).catch(() => []);
    const c = definition(coordinate);
    const b = (c?.spec ?? about.spec)?.block;
    const lower = b?.kind === 'segment' || (b?.kind === 'best_effort' && b.metric === 'run_distance_s');
    /** @param {any} p */
    const valueOf = (p) => p.segment_time_s ?? p.best_value ?? p.total_value ?? p.compliance_pct ?? null;
    /** @type {Map<string, {athlete: string, medal: Tier | null, value: number | null, at: string, witnesses: number}>} */
    const best = new Map();
    const better = (/** @type {any} */ x, /** @type {any} */ y) => {
      const r = medalRankOf(x.medal) - medalRankOf(y.medal);
      if (r) return r > 0;
      if (x.value !== null && y.value !== null && x.value !== y.value) return lower ? x.value < y.value : x.value > y.value;
      return x.at < y.at;
    };
    for (const e of events) {
      const a = parseAward(e);
      if (!a || a.coordinate !== coordinate || !who.includes(a.athlete)) continue;
      const row = { athlete: a.athlete, medal: /** @type {Tier | null} */ (a.proof.medal ?? c?.rules.tier ?? about.tier ?? null), value: valueOf(a.proof), at: a.proof.completed_at, witnesses: a.witnesses.length };
      const prev = best.get(a.athlete);
      if (!prev || better(row, prev)) best.set(a.athlete, row);
    }
    return [...best.values()].sort((x, y) => (better(x, y) ? -1 : better(y, x) ? 1 : 0));
  }

  /** Makes and publishes a club card (name and emblem) for the rider's club. @param {{name: string, emblem?: any, id?: string}} card */
  async function createClub({ name, emblem, id }) {
    const template = buildClubCardTemplate({ id: id ?? newChallengeId(), name, ...(emblem ? { emblem } : {}) }, nowS());
    const { event } = await sharing.publish(template);
    return { event, link: inviteLink(event) };
  }

  /** What an Invite QR or link holds, without acting on it (resolves local pointer hits offline). @param {string} link */
  function openInvite(link) {
    const inv = readInviteLink(link);
    if (inv?.type === 'challenge-pointer') {
      const local = definition(inv.pointer.coordinate);
      if (local && local.event.id === inv.pointer.eventId) return { type: /** @type {const} */ ('challenge'), challenge: local };
    }
    return inv;
  }

  /**
   * Acts on an invite: a challenge is kept and joined; a content-pinned pointer
   * is fetched and hash-checked against `pointer.eventId` (respecting onlyMyHosts);
   * a club is added and its challenges fetched when online.
   * @param {string} link
   */
  async function acceptInvite(link) {
    const invite = openInvite(link);
    if (!invite) throw new Error('This invite is not valid');
    if (invite.type === 'challenge') {
      return { ...invite, challenge: keepDefinition(invite.challenge.event, { join: true }) };
    }
    if (invite.type === 'challenge-pointer') {
      const ptr = invite.pointer;
      const events = await sharing.query([{ kinds: [CHALLENGE_KIND], authors: [ptr.issuer], '#d': [ptr.d] }]);
      const exact = events.find((/** @type {any} */ e) => e?.id === ptr.eventId);
      if (!exact) throw new Error('Challenge could not be fetched from your connected servers');
      const parsed = parseChallenge(exact);
      if (!parsed || parsed.event.id !== ptr.eventId) throw new Error('Challenge signature or content hash did not match the invite');
      return { type: /** @type {const} */ ('challenge'), challenge: keepDefinition(parsed.event, { join: true }) };
    }
    clubs.subscribe({ pubkey: invite.club.issuer, name: invite.club.card.name });
    let fetched = [];
    try { fetched = await fetchFrom(invite.club.issuer); } catch { /* offline: fetched later */ }
    return { ...invite, challenges: fetched };
  }

  return {
    definitions,
    definition,
    keepDefinition,
    joinChallenge,
    leaveChallenge,
    applyMembership,
    forget,
    withdraw,
    standings,
    isJoined,
    joinedAt,
    leftAt,
    joinedChallenges,
    create,
    createV2,
    putAsset,
    getAsset,
    assetsOf,
    recordEarned,
    earned,
    earnedForRide,
    autoGradeRides,
    publishAward,
    claim,
    keepAward,
    awards,
    trophySelection,
    setTrophySelection,
    unlockedStages,
    questStages,
    replicaRecords,
    adoptReplica,
    claimRegraded,
    publishTrophyCase,
    fetchFrom,
    takeWitness,
    createClub,
    openInvite,
    acceptInvite,
    dryRun: dryRunChallenge,
    AWARD_KIND,
    PROOF_V2,
    GRADER_V2,
    decodePolyline,
  };
}

export { createChallenges, stageWorkout, newChallengeId, dryRunChallenge };
