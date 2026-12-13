// @ts-check
//
// The rider's Clubs & Organizers list, and how much an award counts on this
// device (Phase 9b Batch 1). There are no built-in clubs or curators: a club
// counts only because the rider added it, and stops counting the moment they
// remove it. Removing a club never deletes rides or quest progress; its
// awards just show as Personal (or Circle Verified when witnessed).
//
// The list stays on the device. Sync to the rider's own servers is off by
// default; when on, it is a NIP-51 follow set (kind 30000) whose entries are
// encrypted to the rider, so relays never see which clubs they follow.

import { CLUBS_LIST_D, FOLLOW_SET_KIND } from '../daft-protocol/challenges.js';
import { openForSelf, sealForSelf } from '../daft-protocol/circles.js';
import { assertNoSecrets } from '../daft-protocol/device-sync.js';
import { verifySignedEvent } from '../daft-protocol/nostr.js';

/** @typedef {import('../daft-protocol/challenges.js').Award} Award */
/** @typedef {'curated' | 'peer_witnessed' | 'personal'} TrustSource */
/** @typedef {{pubkey: string, name: string, addedAt: number}} Club */
/** @typedef {{clubs: Club[], sync: boolean}} ClubsState */
/** @typedef {{getItem: (k: string) => string | null, setItem: (k: string, v: string) => void}} KV */

const CLUBS_KEY = 'daftfit:clubs.v1';
const MAX_CLUBS = 200;
const NAME_MAX = 60;
const WITNESS_QUORUM = 2;
const HEX64 = /^[0-9a-f]{64}$/;

/**
 * How an award counts for the viewer: a club they follow defined the
 * challenge; or 2 peers they know (circle members, riders they follow)
 * witnessed it; or it is the athlete's own.
 * @param {Award} award @param {{isClub: (pk: string) => boolean, knownPeers: Set<string>}} viewer
 * @returns {TrustSource}
 */
function trustOf(award, { isClub, knownPeers }) {
  if (isClub(award.issuer)) return 'curated';
  const peers = new Set(award.witnesses.map((w) => w.pubkey).filter((pk) => pk !== award.athlete && knownPeers.has(pk)));
  return peers.size >= WITNESS_QUORUM ? 'peer_witnessed' : 'personal';
}

/**
 * @param {{storage: KV, sharing?: any, getSecretKey?: () => Uint8Array | null, getPubkey?: () => string, now?: () => number}} deps
 */
/**
 * getCircleLeaders: the owners and admins of the rider's circles, by pubkey,
 * with the circle's name; they count as organisers the rider follows (never
 * the rider themselves: nobody vouches for their own challenges).
 * @param {{storage: any, sharing: any, getSecretKey?: () => any, getPubkey?: () => string, now?: () => number,
 *   getCircleLeaders?: () => Map<string, string>}} deps
 */
function createClubs({ storage, sharing, getSecretKey = () => null, getPubkey = () => '', now = Date.now, getCircleLeaders = () => new Map() }) {
  /** @returns {ClubsState} */
  function load() {
    try {
      const s = JSON.parse(storage.getItem(CLUBS_KEY) ?? 'null');
      if (s && Array.isArray(s.clubs)) return { clubs: s.clubs.filter((/** @type {any} */ c) => HEX64.test(c?.pubkey)), sync: s.sync === true };
    } catch { /* start again */ }
    return { clubs: [], sync: false };
  }
  /** @param {ClubsState} s */
  function save(s) {
    assertNoSecrets(s);
    storage.setItem(CLUBS_KEY, JSON.stringify(s));
  }

  const list = () => load().clubs;
  /** @param {string} pubkey */
  const isClub = (pubkey) => load().clubs.some((c) => c.pubkey === pubkey) || circleLeader(pubkey) !== null;
  /** the circle this pubkey leads (owner or admin), by name, or null @param {string} pubkey */
  function circleLeader(pubkey) {
    if (!pubkey || pubkey === getPubkey()) return null;
    try { return getCircleLeaders().get(pubkey) ?? null; } catch { return null; }
  }
  /** what to call an organiser: its own name, else the circle it leads @param {string} pubkey */
  const nameOf = (pubkey) => load().clubs.find((c) => c.pubkey === pubkey)?.name || circleLeader(pubkey) || '';

  /** @param {{pubkey: string, name?: string}} club */
  function subscribe({ pubkey, name = '' }) {
    if (!HEX64.test(pubkey)) throw new Error('Not a club');
    const s = load();
    const clean = String(name).trim().slice(0, NAME_MAX);
    const existing = s.clubs.find((c) => c.pubkey === pubkey);
    if (existing) existing.name = clean || existing.name;
    else {
      if (s.clubs.length >= MAX_CLUBS) throw new Error('Too many clubs');
      s.clubs.push({ pubkey, name: clean, addedAt: now() });
    }
    save(s);
    return s.clubs.find((c) => c.pubkey === pubkey);
  }

  /** @param {string} pubkey */
  function unsubscribe(pubkey) {
    const s = load();
    s.clubs = s.clubs.filter((c) => c.pubkey !== pubkey);
    save(s);
  }

  /** @param {boolean} on */
  function setSync(on) { const s = load(); s.sync = on === true; save(s); }

  function sk() {
    const key = getSecretKey();
    if (!key) throw new Error('This device has no rider key: sync clubs from your phone');
    return key;
  }

  /** Publishes the list, encrypted to the rider; nothing when sync is off. */
  async function push() {
    const s = load();
    if (!s.sync || !sharing) return null;
    const content = sealForSelf(s.clubs.map((c) => ['p', c.pubkey, c.name]), sk());
    return sharing.publish({ kind: FOLLOW_SET_KIND, created_at: Math.floor(now() / 1000), tags: [['d', CLUBS_LIST_D]], content });
  }

  /** Merges the rider's newest synced list into this device's. */
  async function pull() {
    const s = load();
    if (!s.sync || !sharing) return list();
    const events = await sharing.query([{ kinds: [FOLLOW_SET_KIND], authors: [getPubkey()], '#d': [CLUBS_LIST_D] }]);
    const latest = events
      .map((/** @type {any} */ e) => verifySignedEvent(e))
      .filter((/** @type {any} */ e) => e
        && e.pubkey === getPubkey()
        && e.kind === FOLLOW_SET_KIND
        && e.tags.some((/** @type {string[]} */ t) => t[0] === 'd' && t[1] === CLUBS_LIST_D))
      .sort((/** @type {any} */ a, /** @type {any} */ b) => b.created_at - a.created_at)[0];
    if (!latest) return list();
    /** @type {any[]} */
    let entries = [];
    try { entries = openForSelf(latest.content, sk()); } catch { return list(); }
    for (const e of Array.isArray(entries) ? entries : []) {
      if (Array.isArray(e) && e[0] === 'p' && HEX64.test(e[1])) subscribe({ pubkey: e[1], name: typeof e[2] === 'string' ? e[2] : '' });
    }
    return list();
  }

  return {
    list, isClub, nameOf, subscribe, unsubscribe, setSync, push, pull,
    sync: () => load().sync,
    /** @param {Award} award @param {Set<string>} [knownPeers] */
    trustOf: (award, knownPeers = new Set()) => trustOf(award, { isClub, knownPeers }),
  };
}

export { createClubs, trustOf, WITNESS_QUORUM };
