// @ts-check
//
// What the rider's phone offers a paired computer: the read-only sync's data
// source (createPhoneSyncResponder in daft-protocol/device-sync.ts).
//
// Reads, never writes, the rider's own stores:
//   rides     history.summaries(): ride summaries and imported rides
//   workouts  the 'workouts' store (the rider's own workouts)
//   plan      the 'plan' store; entries marked deleted become tombstones
//   ratings   the 'rideRatings' store (how a ride felt, the rider's notes, and
//             the shoe of a run, the bike of a ride)
//   shoes     the 'shoes' store (running shoes; only asked for by a computer
//             that knows them)
//   bikes     the 'bikes' store (the same, for bikes)
//   wellness  health data, one record a day with each value's source; only
//             sent to a computer the rider allowed to have it
//   profile   one record, "self": FTP, weight and threshold heart rate
//             (lthr: {cycling, running}); power zones are fixed shares of
//             FTP, so the computer works them out
//   rideFile  a ride's .fit (history.rideFile), only for a ride that is
//             still on the phone: a deleted ride's file is never sent
//
// Most of these have no "last changed" time, so the phone keeps its own: a
// fingerprint of each record and the time it was first seen like that
// (stamps, per rider). A record that changes gets a new time; the computer
// asks for everything newer than the last time it saw.
//
// Deletions: the plan marks deleted entries; rides, workouts and ratings are
// simply removed (history.deleteRide). So a record the stamps know but the
// store no longer has is gone: it becomes a tombstone, stamped once with the
// time the phone noticed, and kept in the stamps so a computer that syncs
// later still hears of it (and one that already did isn't told again: its
// cursor is past that time). Anything never stamped was never sent, so no
// computer can hold it. Tombstones are final: a ride imported again with the
// same id stays deleted on computers that saw the deletion.
//
// Because they are final, a store that suddenly reads as empty is not
// believed at once (a failed read, a database the system cleared): nothing is
// sent as deleted until it was empty in two runs of the app. A read that
// fails has to throw.
//
// The stamps have an epoch: a random id made with them, sent along with the
// data. Stamps that are gone (the app's data cleared) take their epoch with
// them, so a computer that resumes from an old position gets everything again.
//

import { contentOf, healthOf, stable } from './phone-records.js';

/** @typedef {import('../daft-protocol/device-sync').CollectionName} CollectionName */
/** @typedef {import('../daft-protocol/device-sync').PhoneData} PhoneData */
/** @typedef {{get(k: string): Promise<any>, set(k: string, v: any): Promise<void>}} AsyncKeyValue */

const STAMPS_KEY = 'daftfit:phone-sync:stamps.v1';
const EMPTY_KEY = 'daftfit:phone-sync:empty.v1';
const EPOCH_KEY = 'daftfit:phone-sync:epoch.v1';

// fields that only matter on this device
const LOCAL_ONLY = new Set(['dirty', 'from']);
const DELETED = 'deleted';
const RUN = `${Date.now()}-${Math.random()}`;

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
 *     wellness?: () => Promise<any[]>,
 *     shoes?: () => Promise<any[]>,
 *     bikes?: () => Promise<any[]>,
 *     challenges?: () => Promise<Array<[string, Record<string, any>]>> | Array<[string, Record<string, any>]>,
 *     clubs?: () => Promise<any[]> | any[],
 *     circleDirectory?: () => Promise<any[]> | any[],
 *     profile: () => Promise<Record<string, any>> | Record<string, any>,
 *     rideFile?: (id: string) => Promise<{view?: DataView, reason?: string}>,
 *   },
 *   kv: AsyncKeyValue,
 *   now?: () => number,
 *   run?: string,
 * }} options run: this run of the app (two runs have to agree that everything is gone)
 */
function createPhoneDataSource({ rider, read, kv, now = Date.now, run = RUN }) {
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
      case 'ratings': return pairs(await read.ratings(), (r) => ({
        rpe: Number.isInteger(r.rpe) ? r.rpe : null,
        ...(typeof r.notes === 'string' && r.notes ? { notes: r.notes } : {}),
        ...(Array.isArray(r.aiNotes) && r.aiNotes.length ? { aiNotes: r.aiNotes } : {}),
        ...(typeof r.shoeId === 'string' && r.shoeId ? { shoeId: r.shoeId } : {}),
        ...(typeof r.bikeId === 'string' && r.bikeId ? { bikeId: r.bikeId } : {}),
      }));
      case 'shoes': return pairs((await read.shoes?.()) ?? [], (v) => contentOf('shoes', v));
      case 'bikes': return pairs((await read.bikes?.()) ?? [], (v) => contentOf('bikes', v));
      // Challenge Studio: public signed events and plain names, never a key
      case 'challenges': return ((await read.challenges?.()) ?? []).map(([id, data]) => /** @type {[string, Record<string, any>]} */ ([id, clean(data)]));
      case 'clubs': return ((await read.clubs?.()) ?? []).filter((c) => /^[0-9a-f]{64}$/.test(String(c?.pubkey)))
        .map((c) => /** @type {[string, Record<string, any>]} */ ([c.pubkey, { name: String(c.name ?? '') }]));
      case 'circle-directory': return ((await read.circleDirectory?.()) ?? []).filter((c) => typeof c?.id === 'string' && c.id)
        .map((c) => /** @type {[string, Record<string, any>]} */ ([c.id, { name: String(c.name ?? ''), canPostChallenges: !!c.canPostChallenges }]));
      case 'wellness':
        return ((await read.wellness?.()) ?? [])
          .map((d) => /** @type {[string, Record<string, any>]} */ ([String(d?.day), healthOf(d)]))
          .filter(([day, values]) => /^\d{4}-\d{2}-\d{2}$/.test(day) && Object.keys(values).length > 0);
      case 'profile': {
        const p = (await read.profile()) ?? {};
        /** @type {Record<string, any>} */
        const data = {};
        for (const k of ['ftp', 'weight']) if (Number.isFinite(p[k])) data[k] = p[k];
        /** @type {Record<string, number>} */
        const lthr = {};
        for (const sport of ['cycling', 'running']) {
          const v = p.lthr?.[sport];
          if (Number.isFinite(v) && v >= 80 && v <= 230) lthr[sport] = Math.round(v);
        }
        if (Object.keys(lthr).length) data.lthr = lthr;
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
     * @returns {Promise<{data: PhoneData, cursor: number, epoch: string}>}
     */
    async collect(collections) {
      const r = rider();
      if (!r) throw Object.assign(new Error('No rider on this phone'), { code: 'unavailable' });
      /** @type {Record<string, Record<string, [string, number]>> | undefined} */
      const kept = await kv.get(key(r));
      // no stamps: a new epoch, stored before the stamps are, so none outlive theirs
      let epoch = kept ? await kv.get(`${EPOCH_KEY}:${r}`) : null;
      if (typeof epoch !== 'string' || !/^[0-9a-f]{32}$/.test(epoch)) {
        epoch = [...globalThis.crypto.getRandomValues(new Uint8Array(16))].map((b) => b.toString(16).padStart(2, '0')).join('');
        await kv.set(`${EPOCH_KEY}:${r}`, epoch);
      }
      /** @type {Record<string, Record<string, [string, number]>>} */
      const stamps = kept ?? {};
      let last = Math.max(0, ...Object.values(stamps).flatMap((c) => Object.values(c).map((s) => s[1])));
      // strictly increasing: two changes never share a time
      const next = () => (last = Math.max(last + 1, now()));

      /** @type {Record<string, string>} collections that read as empty, and the run that saw it first */
      const empty = (await kv.get(`${EMPTY_KEY}:${r}`)) ?? {};

      /** @type {PhoneData} */
      const data = {};
      for (const name of collections) {
        const before = stamps[name] ?? {};
        /** @type {Record<string, [string, number]>} */
        const after = {};
        const batch = { records: /** @type {any[]} */ ([]), tombstones: /** @type {any[]} */ ([]) };
        const found = await entries(name);
        const gone = !found.length && Object.values(before).some(([fp]) => fp !== DELETED);
        if (!gone) delete empty[name];
        else if (!empty[name] || empty[name] === run) {
          empty[name] = run;
          // only what was already deleted before
          data[name] = { records: [], tombstones: Object.entries(before).filter(([, [fp]]) => fp === DELETED).map(([id, [, at]]) => ({ id, deletedAt: at })) };
          continue;
        }
        for (const [id, value] of found) {
          const fp = value === null ? DELETED : fingerprint(stable(value));
          const at = before[id]?.[0] === fp ? before[id][1] : next();
          after[id] = [fp, at];
          if (value === null) batch.tombstones.push({ id, deletedAt: at });
          else batch.records.push({ id, updatedAt: at, data: value });
        }
        // known but no longer here: removed from the phone (not the profile: never deleted)
        if (name !== 'profile') {
          for (const [id, [fp, at]] of Object.entries(before)) {
            if (after[id]) continue;
            const deletedAt = fp === DELETED ? at : next();   // stamped once
            after[id] = [DELETED, deletedAt];
            batch.tombstones.push({ id, deletedAt });
          }
        }
        stamps[name] = after;
        data[name] = batch;
      }
      await kv.set(key(r), stamps);
      await kv.set(`${EMPTY_KEY}:${r}`, empty);
      return { data, cursor: last, epoch };
    },

    /**
     * Whether computers were told that this record is gone.
     * @param {string} name @param {string} id
     */
    async isDeleted(name, id) {
      const r = rider();
      return !!r && (await kv.get(key(r)))?.[name]?.[id]?.[0] === DELETED;
    },

    /**
     * A current ride's file, as read-only bytes over the stored ones (never
     * copied or changed); null when there is none to send.
     * @param {string} ride
     * @returns {Promise<Uint8Array | null>}
     */
    async rideFile(ride) {
      if (!rider() || !read.rideFile) return null;
      // deleted on the phone (a tombstone for computers): its file stays here too
      const current = (await read.rides()).some((v) => (typeof v?.id === 'string' || typeof v?.id === 'number') && String(v.id) === ride);
      if (!current) return null;
      const view = (await read.rideFile(ride))?.view;
      return view instanceof DataView ? new Uint8Array(view.buffer, view.byteOffset, view.byteLength) : null;
    },
  });
}

export { createPhoneDataSource, STAMPS_KEY };
