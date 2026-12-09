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
  /** @returns {{clubs: Club[], removed: Record<string, number>, sync: boolean}} */
  function load() {
    try {
      const s = JSON.parse(storage.getItem(CLUBS_KEY) ?? 'null');
      if (s && Array.isArray(s.clubs)) {
        /** @type {Record<string, number>} */
        const removed = {};
        if (s.removed && typeof s.removed === 'object' && !Array.isArray(s.removed)) {
          for (const [pk, at] of Object.entries(s.removed)) {
            if (HEX64.test(pk) && Number.isFinite(at) && Number(at) > 0) removed[pk] = Number(at);
          }
        }
        return {
          clubs: s.clubs.filter((/** @type {any} */ c) => HEX64.test(c?.pubkey)),
          removed,
          sync: s.sync === true,
        };
      }
    } catch { /* start again */ }
    return { clubs: [], removed: {}, sync: false };
  }
  /** @param {{clubs: Club[], removed?: Record<string, number>, sync: boolean}} s */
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

  /** @param {{pubkey: string, name?: string, addedAt?: number}} club */
  function subscribe({ pubkey, name = '', addedAt }) {
    if (!HEX64.test(pubkey)) throw new Error('Not a club');
    const s = load();
    const at = Number.isFinite(addedAt) && Number(addedAt) > 0 ? Number(addedAt) : now();
    const clean = String(name).trim().slice(0, NAME_MAX);
    const existing = s.clubs.find((c) => c.pubkey === pubkey);
    if (existing) {
      existing.name = clean || existing.name;
      existing.addedAt = Math.max(existing.addedAt ?? 0, at);
    } else {
      if (s.clubs.length >= MAX_CLUBS) throw new Error('Too many clubs');
      s.clubs.push({ pubkey, name: clean, addedAt: at });
    }
    if (s.removed[pubkey] !== undefined && at >= s.removed[pubkey]) delete s.removed[pubkey];
    save(s);
    return s.clubs.find((c) => c.pubkey === pubkey);
  }

  /** @param {string} pubkey @param {number} [at] */
  function unsubscribe(pubkey, at = now()) {
    if (!HEX64.test(pubkey)) return;
    const s = load();
    s.clubs = s.clubs.filter((c) => c.pubkey !== pubkey);
    s.removed[pubkey] = Math.max(at, s.removed[pubkey] ?? 0);
    const keys = Object.keys(s.removed);
    if (keys.length > MAX_CLUBS) {
      const keep = Object.entries(s.removed).sort((a, b) => b[1] - a[1]).slice(0, MAX_CLUBS);
      s.removed = Object.fromEntries(keep);
    }
    save(s);
  }

  /**
   * Mirrors the phone's followed organisers on a paired computer (including removals).
   * @param {Array<{pubkey: string, name?: string}>} remoteClubs
   * @returns {number} how many entries were added, renamed, or removed
   */
  function adoptReplica(remoteClubs) {
    const s = load();
    const wanted = new Map();
    for (const c of Array.isArray(remoteClubs) ? remoteClubs : []) {
      if (HEX64.test(c?.pubkey)) wanted.set(c.pubkey, String(c.name ?? '').trim().slice(0, NAME_MAX));
    }
    const prevMap = new Map(s.clubs.map((c) => [c.pubkey, c]));
    let changed = 0;
    /** @type {Club[]} */
    const nextClubs = [];
    for (const [pubkey, name] of wanted) {
      const prev = prevMap.get(pubkey);
      if (!prev || prev.name !== name) changed++;
      nextClubs.push({ pubkey, name, addedAt: prev?.addedAt ?? now() });
    }
    for (const pk of prevMap.keys()) {
      if (!wanted.has(pk)) changed++;
    }
    if (changed) {
      s.clubs = nextClubs.slice(0, MAX_CLUBS);
      save(s);
    }
    return changed;
  }

  /** @param {boolean} on */
  function setSync(on) { const s = load(); s.sync = on === true; save(s); }

  function sk() {
    const key = getSecretKey();
    if (!key) throw new Error('This device has no rider key: sync clubs from your phone');
    return key;
  }

  let lastPushS = 0;

  /** Publishes the list (with removal tombstones), encrypted to the rider; nothing when sync is off. */
  async function push() {
    const s = load();
    if (!s.sync || !sharing) return null;
    const payload = [
      ...s.clubs.map((c) => ['p', c.pubkey, c.name, String(c.addedAt)]),
      ...Object.entries(s.removed).map(([pk, at]) => ['r', pk, String(at)]),
    ];
    const content = sealForSelf(payload, sk());
    const createdAt = Math.max(Math.floor(now() / 1000), lastPushS + 1);
    lastPushS = createdAt;
    return sharing.publish({ kind: FOLLOW_SET_KIND, created_at: createdAt, tags: [['d', CLUBS_LIST_D]], content });
  }

  /** Merges the rider's synced list(s) into this device's using LWW timestamps and removal tombstones. */
  async function pull() {
    const s = load();
    if (!s.sync || !sharing) return list();
    const events = await sharing.query([{ kinds: [FOLLOW_SET_KIND], authors: [getPubkey()], '#d': [CLUBS_LIST_D] }]);
    const mine = events
      .filter((/** @type {any} */ e) => e.pubkey === getPubkey())
      .sort((/** @type {any} */ a, /** @type {any} */ b) => a.created_at - b.created_at);
    if (!mine.length) return list();
    const key = sk();
    for (const ev of mine) {
      if (Number(ev.created_at) > lastPushS) lastPushS = Number(ev.created_at);
      /** @type {any[]} */
      let entries = [];
      try { entries = openForSelf(ev.content, key); } catch { continue; }
      const fallbackAt = (Number(ev.created_at) > 0 ? Number(ev.created_at) : 1) * 1000;
      for (const e of Array.isArray(entries) ? entries : []) {
        if (!Array.isArray(e) || !HEX64.test(e[1])) continue;
        if (e[0] === 'r') {
          const rAt = Number.isFinite(Number(e[2])) && Number(e[2]) > 0 ? Number(e[2]) : fallbackAt;
          const cur = load().clubs.find((c) => c.pubkey === e[1]);
          if (!cur || rAt >= (cur.addedAt ?? 0)) unsubscribe(e[1], rAt);
        } else if (e[0] === 'p') {
          const aAt = Number.isFinite(Number(e[3])) && Number(e[3]) > 0 ? Number(e[3]) : fallbackAt;
          const remAt = load().removed[e[1]] ?? 0;
          if (aAt > remAt) subscribe({ pubkey: e[1], name: typeof e[2] === 'string' ? e[2] : '', addedAt: aAt });
        }
      }
    }
    return list();
  }

  return {
    list, isClub, nameOf, subscribe, unsubscribe, adoptReplica, setSync, push, pull,
    sync: () => load().sync,
    /** @param {Award} award @param {Set<string>} [knownPeers] */
    trustOf: (award, knownPeers = new Set()) => trustOf(award, { isClub, knownPeers }),
  };
}

export { createClubs, trustOf, WITNESS_QUORUM };
