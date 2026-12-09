// @ts-check
//
// What the rider changed on this computer and the phone hasn't confirmed yet,
// kept per phone until it has. One change per record: a newer one takes its
// place. Each is signed once, so sending it again is the same event.
//
// A change names the version of the phone's record it was made on (`base`).
// When the phone has another version by then, the phone's stays and the rider
// gets a notice. Only what the rider does here is ever put in: what came from
// the phone never goes back.
//

import { WRITE_MAX_CONTENT, createWriteEvent } from '../daft-protocol/device-relay.js';
import { contentOf, healthOver, stable, versionOf } from './phone-records.js';

/** @typedef {import('../daft-protocol/device-relay').WriteCollection} WriteCollection */
/**
 * waiting: to be sent. restricted: the phone doesn't allow it (yet).
 * accepted: stored on the phone, shown from here until the copy has it.
 * @typedef {{
 *   collection: WriteCollection, id: string, op: 'put' | 'delete', data: Record<string, any> | null,
 *   base: string, sha256: string | null, start: number, at: number,
 *   state: 'waiting' | 'restricted' | 'accepted',
 *   event: any, grantId: string | null, sent: Array<{event: string, version: string}>,
 * }} QueueItem
 */
/** @typedef {{at: number, kind: 'conflict' | 'deleted' | 'invalid', collection: string, id: string, name: string | null, day: string | null}} Notice */

const MAX_NOTICES = 20;
const ASKS = new Set(['share-requests', 'sign-requests', 'challenges']);   // Phase 9: asks/syncs to the phone without a direct 1:1 replica id

/**
 * @param {{
 *   kv: import('./device-sync.js').AsyncKeyValue,
 *   view: ReturnType<typeof import('./device-sync.js').createReplicaStore>['view'],
 *   onChange?: () => void,
 *   onNotice?: (n: Notice) => void,
 *   now?: () => number,
 * }} o view: the phone's copy on this computer
 */
function createPhoneQueue({ kv, view, onChange = () => {}, onNotice = () => {}, now = Date.now }) {
  /** @param {string} rider */
  const key = (rider) => `${rider}:queue`;
  /** @param {string} rider @returns {Promise<QueueItem[]>} */
  const load = async (rider) => (await kv.get(key(rider))) ?? [];
  /** @type {Promise<unknown>} */
  let turn = Promise.resolve();
  /** @template T @param {() => Promise<T>} fn @returns {Promise<T>} */
  const inTurn = (fn) => {
    const run = turn.then(fn);
    turn = run.catch(() => {});
    return run;
  };
  /** @param {{collection: string, id: string}} a @param {{collection: string, id: string}} b */
  const same = (a, b) => a.collection === b.collection && a.id === b.id;
  /** the version the phone has once it took this @param {QueueItem} i */
  const result = (i) => (i.op === 'delete' ? 'none' : versionOf(i.collection, i.data));

  /** @param {string} rider @param {QueueItem} item @param {Notice['kind']} kind */
  async function notice(rider, item, kind) {
    const copy = ASKS.has(item.collection) ? {} : (await view.get(rider, item.collection, item.id))?.data ?? {};
    const d = { ...copy, ...(item.data ?? {}) };
    /** @type {Notice} */
    const n = {
      at: now(), kind, collection: item.collection, id: item.id,
      name: /** @type {any} */ (d).name ?? /** @type {any} */ (d).workout?.meta?.name ?? null, day: /** @type {any} */ (d).day ?? null,
    };
    await kv.set(`${rider}:notices`, [...((await kv.get(`${rider}:notices`)) ?? []), n].slice(-MAX_NOTICES));
    onNotice(n);
  }

  /**
   * One new change, worked into the list.
   * @param {string} rider @param {QueueItem[]} items
   * @param {{collection: WriteCollection, id: string, record: Record<string, any> | null, sha256?: string | null, start?: number}} c record null: delete
   */
  async function add(rider, items, { collection, id, record, sha256 = null, start = 0 }) {
    const before = items.find((i) => same(i, { collection, id }));
    if (collection === 'rides' && before) return items;
    const data = !record ? null : collection === 'rides' ? record
      : { ...contentOf(collection, record), ...(collection === 'plan' && record.origin === 'ai' ? { origin: 'ai' } : {}) };
    const base = before?.state === 'accepted' ? result(before)
      : before ? before.base
        : collection === 'rides' || ASKS.has(collection) ? 'none' : versionOf(collection, (await view.get(rider, collection, id))?.data);
    /** @type {QueueItem} */
    const item = {
      collection, id, op: record ? 'put' : 'delete', data, base, sha256, start, at: now(),
      state: 'waiting', event: null, grantId: null, sent: before && before.state !== 'accepted' ? before.sent : [],
    };
    const rest = items.filter((i) => i !== before);
    // undone before the phone heard of it
    if (collection !== 'rides' && !item.sent.length && result(item) === base) return rest;
    return [...rest, item];
  }

  return Object.freeze({
    items: (/** @type {string} */ rider) => inTurn(() => load(rider)),

    /** all of these, or none @param {string} rider @param {Array<Parameters<typeof add>[2]>} changes */
    put: (rider, changes) => inTurn(async () => {
      let items = await load(rider);
      for (const c of changes) items = await add(rider, items, c);
      await kv.set(key(rider), items);
      onChange();
    }),

    /** takes a change back, when it wasn't stored yet @param {string} rider @param {string} collection @param {string} id */
    drop: (rider, collection, id) => inTurn(async () => {
      await kv.set(key(rider), (await load(rider)).filter((i) => !same(i, { collection, id })));
    }),

    /**
     * The signed event of a change, the same one every time. Null when it is
     * gone by now, or can't be sent (too large, or it looks like it carries a key).
     * @param {string} rider @param {QueueItem} item @param {{grantId: string, deviceSecretKey: Uint8Array}} signer
     */
    sign: (rider, item, { grantId, deviceSecretKey }) => inTurn(async () => {
      const items = await load(rider);
      const i = items.find((v) => same(v, item) && v.at === item.at);
      if (!i) return null;
      if (i.event && i.grantId === grantId) return i.event;
      try {
        if (JSON.stringify(i.data ?? {}).length > WRITE_MAX_CONTENT) throw new Error('too large');
        i.event = JSON.parse(JSON.stringify(createWriteEvent({ collection: i.collection, id: i.id, op: i.op, base: i.base, sha256: i.sha256, data: i.data, grantId, deviceSecretKey })));
      } catch {
        await kv.set(key(rider), items.filter((v) => v !== i));
        await notice(rider, i, 'invalid');
        return null;
      }
      i.grantId = grantId;
      i.sent = [...i.sent, { event: i.event.id, version: result(i) }].slice(-10);
      await kv.set(key(rider), items);
      return i.event;
    }),

    /**
     * The phone's answer to a change.
     * @param {string} rider @param {QueueItem} item @param {string | null} event its id; null when only the ride's file was sent
     * @param {import('../daft-protocol/device-relay').WriteCode | null} code null: stored
     */
    answered: (rider, item, event, code) => inTurn(async () => {
      let items = await load(rider);
      const i = items.find((v) => same(v, item));
      if (!i) return;
      if (event && i.event?.id !== event) {
        // the rider changed it again meanwhile: the new change is on top of this one
        const was = i.sent.find((s) => s.event === event);
        if (code === null && was) { i.base = was.version; i.event = null; }
      } else if (code === null) i.state = 'accepted';
      else if (code === 'restricted') i.state = 'restricted';
      else if (code === 'revoked') { i.event = null; i.state = 'waiting'; }   // signed for an earlier pairing
      else if (code === 'error') i.state = 'waiting';
      else {
        items = items.filter((v) => v !== i);
        if (!(i.collection === 'rides' && code === 'deleted') && !(i.collection === 'wellness' && code === 'invalid')) await notice(rider, i, code);
      }
      await kv.set(key(rider), items);
    }),

    /**
     * After a sync: what the copy has now, or what the phone changed itself,
     * isn't waiting any more.
     * @param {string} rider
     */
    reconcile: (rider) => inTurn(async () => {
      /** @type {QueueItem[]} */
      const left = [];
      const items = await load(rider);
      for (const i of items) {
        if (i.state === 'accepted') continue;
        if (ASKS.has(i.collection)) { left.push(i); continue; }   // the copy never holds requests: waits for the phone's answer
        const copy = await view.get(rider, i.collection, i.id);
        const deleted = await view.isDeleted(rider, i.collection, i.id);
        if (i.collection === 'rides') { if (!copy && !deleted) left.push(i); continue; }
        const version = versionOf(i.collection, copy?.data);
        if (i.collection === 'wellness') {
          // value by value: what the phone has or knows better doesn't wait
          const still = healthOver(copy?.data, i.data, { equal: version === i.base });
          const asked = healthOver(copy?.data, i.data, { equal: true });
          if (Object.entries(asked?.sources ?? {}).some(([f, s]) => s === 'manual' && !(still && f in still))) await notice(rider, i, 'conflict');
          if (!still) continue;
          left.push(version === i.base && stable(still) === stable(i.data) ? i : { ...i, data: still, base: version, event: null });
          continue;
        }
        if (i.op === 'put' && deleted) { await notice(rider, i, 'deleted'); continue; }
        if (version === result(i)) continue;
        if (version !== i.base) {
          // an earlier change that did arrive, though its answer didn't
          if (!i.sent.some((s) => s.version === version)) { await notice(rider, i, 'conflict'); continue; }
          i.base = version;
          i.event = null;
        }
        left.push(i);
      }
      await kv.set(key(rider), left);
    }),

    /** @param {string} rider @returns {Promise<Notice[]>} */
    notices: async (rider) => (await kv.get(`${rider}:notices`)) ?? [],
    /** @param {string} rider */
    clearNotices: (rider) => inTurn(() => kv.delete(`${rider}:notices`)),

    /** forget a phone @param {string} rider */
    clear: (rider) => inTurn(async () => {
      await kv.delete(key(rider));
      await kv.delete(`${rider}:notices`);
    }),
  });
}

export { createPhoneQueue };
