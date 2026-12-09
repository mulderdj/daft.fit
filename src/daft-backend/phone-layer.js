// @ts-check
//
// The phone's data as this computer's training history reads it (the `phone`
// of history.connect): the copy, with the changes made here that the phone
// hasn't confirmed yet on top. Nothing of it is written to this computer's own
// stores, so forgetting the phone removes exactly its data.
//

import { sha256Hex } from '../daft-protocol/blob-sync.js';
import { fieldsOf, healthOver, stable, withHealth } from './phone-records.js';

const HEALTH_DAYS = 90;
/** sign requests only a phone with the `studio-sign` feature takes */
const STUDIO_TYPES = ['studio-publish', 'trophy-case', 'block-claim', 'quest-claim', 'challenge-withdraw'];

/**
 * @param {{
 *   rider: () => string | null,
 *   view: ReturnType<typeof import('./device-sync.js').createReplicaStore>['view'],
 *   queue: ReturnType<typeof import('./phone-queue.js').createPhoneQueue>,
 *   rideBytes: (id: string) => Promise<Uint8Array | null>,
 *   sharesHealth?: () => boolean,
 *   sharesShoes?: () => boolean,
 *   sharesBikes?: () => boolean,
 *   sharesNotes?: () => boolean,
 *   sharesRequests?: () => boolean,
 *   signsRequests?: () => boolean,
 *   studioSigns?: () => boolean,
 *   syncsChallenges?: () => boolean,
 *   joinsChallenges?: () => boolean,
 * }} o sharesRequests: the phone's app takes share requests and this computer has the share scope; signsRequests: the same for sign requests (phone feature `sign`); sharesHealth: the phone allows it; sharesShoes, sharesBikes, sharesNotes: the phone's app knows shoes, bikes, AI notes on rides; rider: whose phone belongs to the profile in use; rideBytes: the file of a ride recorded here
 */
function createPhoneLayer({ rider, view, queue, rideBytes, sharesHealth = () => false, sharesShoes = () => false, sharesBikes = () => false, sharesNotes = () => false, sharesRequests = () => false, signsRequests = () => false, studioSigns = () => false, syncsChallenges = () => false, joinsChallenges = () => false }) {
  const who = () => /** @type {string} */ (rider());

  /** the copy with the unconfirmed changes on top @param {'plan' | 'ratings' | 'shoes' | 'bikes'} name @returns {Promise<{records: Map<string, any>, gone: Set<string>}>} */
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

  const healthWaiting = async () => new Map((await queue.items(who())).filter((i) => i.collection === 'wellness').map((i) => [i.id, i.data]));

  /** @param {Array<[string, Record<string, any>]>} days values to send, by day */
  async function sendHealth(days) {
    const waiting = await healthWaiting();
    const changes = days.map(([id, values]) => ({ collection: /** @type {const} */ ('wellness'), id, record: withHealth(waiting.get(id), values) }))
      .filter((c) => stable(c.record) !== stable(waiting.get(c.id) ?? {}));
    if (changes.length) await queue.put(who(), changes);
  }

  return Object.freeze({
    active: () => rider() !== null,

    /** the phone's health data by day, with what was saved here and isn't there yet @returns {Promise<Map<string, Record<string, any>>>} */
    async wellness() {
      if (!sharesHealth()) return new Map();
      const waiting = await healthWaiting();
      /** @type {Map<string, Record<string, any>>} */
      const days = new Map((await view.list(who(), 'wellness')).map((v) => [v.id, v.data]));
      for (const [day, values] of waiting) days.set(day, withHealth(days.get(day), healthOver(days.get(day), values, { equal: true })));
      return days;
    },
    /** a day saved on this computer: the values that changed @param {Record<string, any> | null} before @param {Record<string, any>} after */
    async healthSaved(before, after) {
      if (!rider() || !sharesHealth()) return;
      const changed = healthOver(before, after, { equal: true });
      const values = changed && healthOver((await view.get(who(), 'wellness', after.day))?.data, changed, { equal: true });
      if (values) await sendHealth([[after.day, values]]);
    },
    /**
     * What this computer has of the last weeks and the phone has not, or from
     * a lesser source. Never another value from the same source: both devices
     * would keep changing each other's.
     * @param {any[]} days this computer's own, oldest first
     */
    async fillHealth(days) {
      if (!rider() || !sharesHealth()) return;
      /** @type {Array<[string, Record<string, any>]>} */
      const send = [];
      for (const d of days.slice(-HEALTH_DAYS)) {
        const values = healthOver((await view.get(who(), 'wellness', d.day))?.data, d);
        if (values) send.push([d.day, values]);
      }
      await sendHealth(send);
    },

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
    sharesShoes: () => rider() !== null && sharesShoes(),
    /** the phone's shoes, with the changes made here on top; none from a phone that doesn't know shoes */
    shoes: async () => (sharesShoes() ? [...(await merged('shoes')).records.values()] : []),
    sharesNotes: () => rider() !== null && sharesNotes(),
    sharesBikes: () => rider() !== null && sharesBikes(),
    /** the phone's bikes, with the changes made here on top; none from a phone that doesn't know bikes */
    bikes: async () => (sharesBikes() ? [...(await merged('bikes')).records.values()] : []),

    /** @param {Array<{collection: 'plan' | 'ratings' | 'workouts' | 'shoes' | 'bikes', id: string, record: Record<string, any> | null}>} changes record null: delete */
    change: (changes) => queue.put(who(), changes),
    /** whether the phone takes share requests from this computer (Phase 9) */
    canAskToShare: () => rider() !== null && sharesRequests(),
    /**
     * Asks the phone to share one of its rides; the rider says yes on the
     * phone, which redacts, signs and publishes.
     * @param {{rideId: string, audience: 'public' | 'circle', circle?: string, withFile: boolean}} req
     */
    async askToShare({ rideId, audience, circle, withFile }) {
      if (!sharesRequests()) throw new Error('Your phone does not take share requests from this computer');
      const id = Array.from(globalThis.crypto.getRandomValues(new Uint8Array(16)), (b) => b.toString(16).padStart(2, '0')).join('');
      await queue.put(who(), [{ collection: 'share-requests', id, record: { rideId, audience, ...(audience === 'circle' ? { circle } : {}), withFile } }]);
      return id;
    },
    /** whether the phone sends its challenges, organisers and circle names (read-only) */
    syncsChallenges: () => rider() !== null && syncsChallenges(),
    /** whether the phone takes two-way challenge join/leave changes from this computer */
    canSyncChallengeJoin: () => rider() !== null && joinsChallenges(),
    /** queues a join or leave change for the phone (coalesced per challenge coordinate) */
    async syncChallengeJoin(/** @type {string} */ coordinate, /** @type {{event?: any, joinedAt?: number | null, leftAt?: number | null}} */ data) {
      if (!rider() || !joinsChallenges()) return false;
      /** @type {Record<string, any>} */
      const record = {};
      if (data.event) record.event = data.event;
      if (Number.isFinite(data.joinedAt) && Number(data.joinedAt) > 0) record.joinedAt = Number(data.joinedAt);
      if (Number.isFinite(data.leftAt) && Number(data.leftAt) > 0) record.leftAt = Number(data.leftAt);
      if (!Object.keys(record).length) return false;
      await queue.put(who(), [{ collection: 'challenges', id: coordinate, record }]);
      return true;
    },
    /** the phone's challenge records: definitions ("d:<coordinate>") and awards ("a:<event id>") */
    challengeRecords: async () => (syncsChallenges() ? view.list(who(), 'challenges') : []),
    /** the phone's circles by name, and whether the rider may post a challenge in each */
    circleDirectory: async () => (syncsChallenges()
      ? (await view.list(who(), 'circle-directory')).map((v) => ({ id: v.id, name: String(v.data.name ?? ''), canPostChallenges: !!v.data.canPostChallenges }))
      : []),
    /** the organisers the phone follows */
    clubs: async () => (syncsChallenges() ? (await view.list(who(), 'clubs')).map((v) => ({ pubkey: v.id, name: String(v.data.name ?? '') })) : []),
    /** whether the phone takes Studio bundles, Trophy Case and block or quest claims (phone feature `studio-sign`) */
    canAskStudio: () => rider() !== null && signsRequests() && studioSigns(),
    /** whether the phone signs challenges, awards and witness marks for this computer (Phase 9b) */
    canAskToSign: () => rider() !== null && signsRequests(),
    /**
     * Asks the phone to sign: a challenge to publish, an award to claim for
     * one of its rides, or a circle partner's award to witness. The rider says
     * yes on the phone, which grades the ride itself and signs.
     * @param {Record<string, any> & {type: string}} req
     */
    async askToSign(req) {
      if (!signsRequests()) throw new Error('Your phone does not sign for this computer');
      if (STUDIO_TYPES.includes(req.type) && !studioSigns()) throw new Error('Update the app on your phone to publish this from here');
      const id = Array.from(globalThis.crypto.getRandomValues(new Uint8Array(16)), (b) => b.toString(16).padStart(2, '0')).join('');
      await queue.put(who(), [{ collection: 'sign-requests', id, record: { ...req } }]);
      return id;
    },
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
