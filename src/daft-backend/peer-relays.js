// @ts-check
//
// Peers' relays (outbox model, NIP-65): where the riders you follow and your
// circle members write, so the app can read their posts, circle posts and live
// beacons, and reach them with a gift wrap. The rider's own relay list goes
// out when it changes (and weekly), to their relays and once to their peers'.
// See docs/superpowers/spec-following-feed.md.

import { RELAY_LIST_KIND, cleanRelays, readRelayList, relayListTemplate } from '../daft-protocol/relay-lists.js';

const KEY = 'daftfit:share:peer-relays.v1';
// all peers' relays together, so reads stay bounded
const PEER_RELAYS_MAX = 20;
const REPUBLISH_MS = 7 * 86_400_000;
const HEX64 = /^[0-9a-f]{64}$/;

/**
 * @typedef {{lists: Record<string, {relays: string[], at: number}>, hints: Record<string, string[]>, published: {relays: string, at: number} | null}} PeerState
 */

/**
 * @param {{
 *   sharing: {getEndpoints: () => {relays: string[]}, query: (f: any[], o?: any) => Promise<any[]>, publish: (t: any) => Promise<any>, publishTo: (urls: string[], e: any) => Promise<any>},
 *   storage: {getItem: (k: string) => string | null, setItem: (k: string, v: string) => void},
 *   getPeers: () => Iterable<string>,
 *   now?: () => number,
 * }} options
 */
export function createPeerRelays({ sharing, storage, getPeers, now = Date.now }) {
  /** @returns {PeerState} */
  function read() {
    try {
      const v = JSON.parse(storage.getItem(KEY) ?? 'null');
      if (v && typeof v === 'object') return { lists: v.lists ?? {}, hints: v.hints ?? {}, published: v.published ?? null };
    } catch { /* start over */ }
    return { lists: {}, hints: {}, published: null };
  }
  /** @param {PeerState} s */
  const write = (s) => storage.setItem(KEY, JSON.stringify(s));

  const peers = () => [...new Set(getPeers())].filter((p) => HEX64.test(p));

  /** Where one rider writes: their relay list, else the hints we have. @param {string} pubkey */
  function of(pubkey) {
    const s = read();
    return s.lists[pubkey]?.relays ?? s.hints[pubkey] ?? [];
  }

  /** Every peer's relays (not the rider's own), at most 20. */
  function all() {
    const own = new Set(sharing.getEndpoints().relays);
    const out = [];
    for (const p of peers()) for (const r of of(p)) if (!own.has(r) && !out.includes(r)) out.push(r);
    return out.slice(0, PEER_RELAYS_MAX);
  }

  /** Relays a link or an invite named for a rider. @param {string} pubkey @param {unknown} relays */
  function learn(pubkey, relays) {
    if (!HEX64.test(pubkey)) return;
    const clean = cleanRelays(relays);
    if (!clean.length) return;
    const s = read();
    s.hints[pubkey] = clean;
    write(s);
  }

  /** Asks for the peers' newest relay lists and keeps them. */
  async function refresh() {
    const list = peers();
    if (!list.length) return false;
    const events = await sharing.query([{ kinds: [RELAY_LIST_KIND], authors: list }]);
    const s = read();
    let changed = false;
    const wanted = new Set(list);
    for (const ev of events) {
      const r = readRelayList(ev);
      if (!r || !wanted.has(r.pubkey) || !r.relays.length) continue;
      if ((s.lists[r.pubkey]?.at ?? 0) >= r.createdAt) continue;
      s.lists[r.pubkey] = { relays: r.relays, at: r.createdAt };
      changed = true;
    }
    if (changed) write(s);
    return changed;
  }

  /** Publishes the rider's own relay list when it changed or a week went by. */
  async function publishOwn() {
    const own = cleanRelays(sharing.getEndpoints().relays);
    if (!own.length) return false;
    const s = read();
    const sig = own.join(' ');
    if (s.published?.relays === sig && now() - s.published.at < REPUBLISH_MS) return false;
    const { event } = await sharing.publish(relayListTemplate(own, Math.floor(now() / 1000)));
    // and to the peers' relays, so a circle owner finds a new member's relays
    const theirs = all();
    if (theirs.length) await sharing.publishTo(theirs, event).catch(() => {});
    write({ ...read(), published: { relays: sig, at: now() } });
    return true;
  }

  return { of, all, learn, refresh, publishOwn };
}
