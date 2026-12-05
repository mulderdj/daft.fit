// @ts-check
//
// What the rider's phone offers a paired computer: the read-only sync's data
// source (createPhoneSyncResponder in daft-protocol/device-sync.ts).
//
// Reads, never writes, the rider's own stores:
//   rides     history.summaries(): ride summaries and imported rides
//   workouts  the 'workouts' store (the rider's own workouts)
//   plan      the 'plan' store; entries marked deleted become tombstones
//   ratings   the 'rideRatings' store (how a ride felt)
//   profile   one record, "self": FTP and weight
//
// Most of these have no "last changed" time, so the phone keeps its own: a
// fingerprint of each record and the time it was first seen like that
// (stamps, per rider). A record that changes gets a new time; the computer
// asks for everything newer than the last time it saw. Only the plan store
// marks deletions, so only plan entries are ever deleted on the computer
// (rides removed from the phone stay on the computer: open item, Batch 6).
//

/** @typedef {import('../daft-protocol/device-sync').CollectionName} CollectionName */
/** @typedef {import('../daft-protocol/device-sync').PhoneData} PhoneData */
/** @typedef {{get(k: string): Promise<any>, set(k: string, v: any): Promise<void>}} AsyncKeyValue */

const STAMPS_KEY = 'daftfit:phone-sync:stamps.v1';

// fields that only matter on this device
const LOCAL_ONLY = new Set(['dirty']);

/** JSON with sorted keys, so equal records print alike @param {unknown} v @returns {string} */
function stable(v) {
  if (Array.isArray(v)) return `[${v.map(stable).join(',')}]`;
  if (v && typeof v === 'object') {
    return `{${Object.keys(v).sort().map((k) => `${JSON.stringify(k)}:${stable(/** @type {any} */ (v)[k])}`).join(',')}}`;
  }
  return JSON.stringify(v ?? null);
}

/** FNV-1a, 52 bits: a fingerprint, not a security measure @param {string} text */
function fingerprint(text) {
  let h = 0xcbf29ce484222325n;
  for (let i = 0; i < text.length; i++) {
    h ^= BigInt(text.charCodeAt(i));
    h = (h * 0x100000001b3n) & 0xfffffffffffffn;
  }
  return h.toString(36);
}

/** a plain copy without this device's own bookkeeping @param {Record<string, any>} r */
function clean(r) {
  /** @type {Record<string, any>} */
  const out = {};
  for (const [k, v] of Object.entries(r ?? {})) if (!LOCAL_ONLY.has(k) && v !== undefined) out[k] = v;
  return JSON.parse(JSON.stringify(out));
}

/**
 * @param {{
 *   rider: () => string | null,
 *   read: {
 *     rides: () => Promise<any[]>,
 *     workouts: () => Promise<any[]>,
 *     plan: () => Promise<any[]>,
 *     ratings: () => Promise<any[]>,
 *     profile: () => Promise<Record<string, any>> | Record<string, any>,
 *   },
 *   kv: AsyncKeyValue,
 *   now?: () => number,
 * }} options
 */
function createPhoneDataSource({ rider, read, kv, now = Date.now }) {
  /** @param {string} r */
  const key = (r) => `${STAMPS_KEY}:${r}`;

  /**
   * Raw entries per collection: [id, data | null (deleted)].
   * @param {CollectionName} name
   * @returns {Promise<Array<[string, Record<string, any> | null]>>}
   */
  async function entries(name) {
    /**
     * [id, value] for each item with a usable id
     * @param {any[]} list @param {(v: any) => Record<string, any> | null} value
     * @returns {Array<[string, Record<string, any> | null]>}
     */
    const pairs = (list, value) => {
      /** @type {Array<[string, Record<string, any> | null]>} */
      const out = [];
      for (const v of list) {
        if (typeof v?.id === 'string' || typeof v?.id === 'number') out.push([String(v.id), value(v)]);
      }
      return out;
    };
    switch (name) {
      case 'rides': return pairs(await read.rides(), clean);
      case 'workouts': return pairs(await read.workouts(), clean);
      case 'plan': return pairs(await read.plan(), (p) => (p.deleted ? null : clean(p)));
      case 'ratings': return pairs(await read.ratings(), (r) => ({ rpe: Number.isInteger(r.rpe) ? r.rpe : null }));
      case 'profile': {
        const p = (await read.profile()) ?? {};
        const data = {};
        for (const k of ['ftp', 'weight']) if (Number.isFinite(p[k])) /** @type {any} */ (data)[k] = p[k];
        return [['self', data]];
      }
      default:
        return [];
    }
  }

  return Object.freeze({
    /**
     * Everything the phone holds for these collections, with its stamps.
     * @param {CollectionName[]} collections
     * @returns {Promise<{data: PhoneData, cursor: number}>}
     */
    async collect(collections) {
      const r = rider();
      if (!r) throw Object.assign(new Error('No rider on this phone'), { code: 'unavailable' });
      /** @type {Record<string, Record<string, [string, number]>>} */
      const stamps = (await kv.get(key(r))) ?? {};
      let last = Math.max(0, ...Object.values(stamps).flatMap((c) => Object.values(c).map((s) => s[1])));
      // strictly increasing: two changes never share a time
      const next = () => (last = Math.max(last + 1, now()));

      /** @type {PhoneData} */
      const data = {};
      for (const name of collections) {
        const before = stamps[name] ?? {};
        /** @type {Record<string, [string, number]>} */
        const after = {};
        const batch = { records: /** @type {any[]} */ ([]), tombstones: /** @type {any[]} */ ([]) };
        for (const [id, value] of await entries(name)) {
          const fp = value === null ? 'deleted' : fingerprint(stable(value));
          const at = before[id]?.[0] === fp ? before[id][1] : next();
          after[id] = [fp, at];
          if (value === null) batch.tombstones.push({ id, deletedAt: at });
          else batch.records.push({ id, updatedAt: at, data: value });
        }
        stamps[name] = after;   // ids no longer here drop out (no tombstone: see above)
        data[name] = batch;
      }
      await kv.set(key(r), stamps);
      return { data, cursor: last };
    },
  });
}

export { createPhoneDataSource, STAMPS_KEY };
