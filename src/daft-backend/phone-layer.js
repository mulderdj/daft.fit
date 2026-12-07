// @ts-check
//
// The phone's data as this computer's training history reads it (the `phone`
// of history.connect): the copy, with the changes made here that the phone
// hasn't confirmed yet on top. Nothing of it is written to this computer's own
// stores, so forgetting the phone removes exactly its data.
//

import { sha256Hex } from '../daft-protocol/blob-sync.js';
import { fieldsOf } from './phone-records.js';

/**
 * @param {{
 *   rider: () => string | null,
 *   view: ReturnType<typeof import('./device-sync.js').createReplicaStore>['view'],
 *   queue: ReturnType<typeof import('./phone-queue.js').createPhoneQueue>,
 *   rideBytes: (id: string) => Promise<Uint8Array | null>,
 * }} o rider: whose phone belongs to the profile in use; rideBytes: the file of a ride recorded here
 */
function createPhoneLayer({ rider, view, queue, rideBytes }) {
  const who = () => /** @type {string} */ (rider());

  /** the copy with the unconfirmed changes on top @param {'plan' | 'ratings'} name @returns {Promise<{records: Map<string, any>, gone: Set<string>}>} */
  async function merged(name) {
    const r = who();
    const items = (await queue.items(r)).filter((i) => i.collection === name);   // first: a confirmed change must be in one of the two
    /** @type {Map<string, any>} */
    const records = new Map((await view.list(r, name)).map((v) => [v.id, { ...v.data, id: v.id }]));
    const gone = new Set(await view.deletedIds(r, name));
    const blank = Object.fromEntries((fieldsOf(name) ?? []).map((k) => [k, null]));
    for (const i of items) {
      if (gone.has(i.id)) continue;
      if (i.op === 'delete') { records.delete(i.id); gone.add(i.id); } else records.set(i.id, { origin: 'auuki', ...records.get(i.id), ...blank, ...i.data, id: i.id, deleted: false, updatedAt: i.at });
    }
    return { records, gone };
  }

  return Object.freeze({
    active: () => rider() !== null,

    /** the phone's rides, marked onPhone */
    rides: async () => (await view.list(who(), 'rides')).map((v) => /** @type {Record<string, any>} */ ({ ...v.data, id: v.id, onPhone: true })),
    goneRides: async () => new Set(await view.deletedIds(who(), 'rides')),
    /** on the phone, or on its way there @param {string} id */
    hasRide: async (id) => !!(await view.get(who(), 'rides', id)) || (await queue.items(who())).some((i) => i.collection === 'rides' && i.id === id),
    /** @param {string} id @returns {Promise<DataView | null>} */
    async rideFile(id) {
      const f = await view.rideFile(who(), id);
      return f ? new DataView(f.bytes.buffer, f.bytes.byteOffset, f.bytes.byteLength) : null;
    },
    plan: () => merged('plan'),
    ratings: async () => (await merged('ratings')).records,

    /** @param {Array<{collection: 'plan' | 'ratings' | 'workouts', id: string, record: Record<string, any> | null}>} changes record null: delete */
    change: (changes) => queue.put(who(), changes),
    /** a ride just recorded here, with its file @param {Record<string, any>} s its summary */
    async sendRide(s) {
      const bytes = await rideBytes(s.id);
      if (!bytes) return;
      await queue.put(who(), [{
        collection: 'rides', id: s.id, sha256: sha256Hex(bytes), start: s.start ?? 0,
        record: { name: s.name ?? null, workoutId: s.workoutId ?? null, ftp: s.ftp > 0 ? s.ftp : null, weight: s.weight > 0 ? s.weight : null },
      }]);
    },
    /** deleted here before it was sent @param {string} id */
    async dropRide(id) {
      await queue.drop(who(), 'rides', id);
      await queue.drop(who(), 'ratings', id);
    },
  });
}

export { createPhoneLayer };
