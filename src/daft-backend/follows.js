// @ts-check
//
// Following riders: the rider's follow list, the private notices that make
// follows mutual (share-circles.js followed/unfollowed, gift-wrapped), and the
// private list that keeps paired devices and a fresh install in step
// (follow-list.ts: NIP-51 kind 30000, sealed to the rider). No public contact
// list (kind 3) is ever published. See docs/superpowers/spec-following-feed.md.

import { FOLLOW_LIST_KIND, FOLLOW_LIST_D, openFollowList, signFollowList } from '../daft-protocol/follow-list.js';

const AT_KEY = 'daftfit:share:follows-at.v1';
const HEX64 = /^[0-9a-f]{64}$/;

/**
 * @param {{
 *   backend: {getFollows: () => Array<{pubkey: string, label: string, addedAt?: number}>, addFollow: (pk: string, label?: string) => unknown, removeFollow: (pk: string) => unknown},
 *   circles: {followed: (pk: string) => Promise<unknown>, unfollowed: (pk: string) => Promise<unknown>, reconcileMutual: () => Promise<unknown>,
 *     followers: () => Record<string, {circle: string, at: number, on: boolean}>, mergeFollowers: (f: Record<string, {circle: string, at: number, on: boolean}>) => Promise<boolean>,
 *     adoptMutual: (id: string) => Promise<boolean>, mutualId: () => string},
 *   sharing: {query: (f: any[]) => Promise<any[]>, publishSigned: (e: any) => Promise<unknown>},
 *   storage: {getItem: (k: string) => string | null, setItem: (k: string, v: string) => void},
 *   getSecretKey: () => Uint8Array,
 *   getPubkey: () => string,
 *   peerRelays?: {learn: (pk: string, relays: unknown) => void, refresh: () => Promise<unknown>},
 *   now?: () => number,
 * }} options
 */
export function createFollows({ backend, circles, sharing, storage, getSecretKey, getPubkey, peerRelays, now = Date.now }) {
  const localAt = () => Number(storage.getItem(AT_KEY)) || 0;
  // later than the last change, also when the clock was set back
  const touch = () => { const at = Math.max(now(), localAt() + 1); storage.setItem(AT_KEY, String(at)); return at; };

  /** One change at a time, so quick follow-unfollow taps keep their order. */
  let queue = Promise.resolve();
  /** @template T @param {() => Promise<T>} fn @returns {Promise<T>} */
  const serial = (fn) => { const run = queue.then(fn, fn); queue = run.then(() => {}, () => {}); return run; };

  /** The private list as it is here. */
  const snapshot = () => ({ at: localAt() || now(), mutual: circles.mutualId(), follows: backend.getFollows().map((f) => ({ pubkey: f.pubkey, label: f.label ?? '', addedAt: f.addedAt ?? now() })), followers: circles.followers() });

  async function publish() {
    await sharing.publishSigned(signFollowList(snapshot(), getSecretKey(), Math.floor(now() / 1000)));
  }

  /**
   * Follows a rider: kept here, told privately, mutual if they follow back.
   * @param {string} pubkey @param {{label?: string, relays?: string[]}} [o]
   */
  function follow(pubkey, { label = '', relays = [] } = {}) {
    if (!HEX64.test(pubkey) || pubkey === getPubkey()) throw new Error('Not a rider key');
    return serial(async () => {
      backend.addFollow(pubkey, label);
      peerRelays?.learn(pubkey, relays);
      touch();
      await peerRelays?.refresh().catch(() => {});
      await circles.followed(pubkey);
      await publish().catch(() => {});
    });
  }

  /** Unfollows: told privately; the mutual circle gets a new key without them at once. @param {string} pubkey */
  function unfollow(pubkey) {
    if (!HEX64.test(pubkey)) throw new Error('Not a rider key');
    return serial(async () => {
      backend.removeFollow(pubkey);
      touch();
      await circles.unfollowed(pubkey);
      await publish().catch(() => {});
    });
  }

  /**
   * Reads the rider's private list back from the relays. A newer one (another
   * device) replaces the follows here and brings its mutual circle id and
   * followers; an older or missing one gets this device's list.
   * @returns {Promise<'pulled' | 'pushed' | 'same'>}
   */
  function pull() {
    return serial(async () => {
      const me = getPubkey();
      const events = await sharing.query([{ kinds: [FOLLOW_LIST_KIND], authors: [me], '#d': [FOLLOW_LIST_D] }]);
      const lists = events.map((e) => openFollowList(e, getSecretKey(), me)).filter((l) => l !== null);
      const newest = lists.sort((a, b) => b.at - a.at)[0] ?? null;
      if (newest && newest.at > localAt()) {
        const want = new Map(newest.follows.map((f) => [f.pubkey, f]));
        for (const f of backend.getFollows()) if (!want.has(f.pubkey)) backend.removeFollow(f.pubkey);
        for (const f of want.values()) backend.addFollow(f.pubkey, f.label);
        storage.setItem(AT_KEY, String(newest.at));
        if (newest.mutual) await circles.adoptMutual(newest.mutual);
        await circles.mergeFollowers(newest.followers);
        await circles.reconcileMutual();
        return 'pulled';
      }
      if (!newest && !backend.getFollows().length) return 'same';
      if (!newest || newest.at < localAt()) { if (!localAt()) touch(); await publish(); return 'pushed'; }
      return 'same';
    });
  }

  return { follow, unfollow, pull, list: () => backend.getFollows() };
}
