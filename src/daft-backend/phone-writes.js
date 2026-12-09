// @ts-check
//
// Where a paired computer's changes go on the phone, once they passed the gate
// (WriteGate in daft-protocol/device-sync.ts): the rider's own stores. The
// phone's version is the version:
//
//   - a change made on another version than the phone's is refused (conflict)
//   - what was deleted here stays deleted
//   - the same change twice gets the same answer and is stored once (receipts)
//   - a ride's numbers come from its file, not from the computer
//   - a planned workout that was ridden, or comes from intervals.icu, can't be
//     changed by a computer; it can only be marked as ridden
//   - health data is taken value by value: manual, then Garmin, then
//     intervals.icu; of two values from the same source, the phone's stays
//     unless the computer had seen it
//
// A ride's file arrives before its change and waits here. One nobody asked to
// keep is dropped after an hour.
//

import { BlobError } from '../daft-protocol/blob-sync.js';
import { SYNC_MAX_ID_LENGTH } from '../daft-protocol/device-sync.js';
import { normalizeGoalEvent } from '../training/season.js';
import { matchRide } from '../training/plan.js';
import { sameRide } from '../training/merge.js';
import { inWellnessTurn, mergeWellnessRecord, normalizeWellnessMetrics, SOURCE_PRECEDENCE, wellnessRecordId } from '../connectors/wellness-store.js';
import { contentOf, fieldsOf, healthOf, healthOver, stable, versionOf } from './phone-records.js';
import { shoeProblem } from '../training/shoes.js';
import { bikeProblem } from '../training/bikes.js';
import { AI_NOTES_MAX, AI_NOTE_LENGTH } from '../training/ai-notes.js';
import { checkRules, parseChallenge, readCoordinate } from '../daft-protocol/challenges.js';
import { checkStudioBundle } from './studio-bundle.js';

/** @typedef {import('../daft-protocol/device-relay').DeviceWrite} DeviceWrite */
/** @typedef {import('../daft-protocol/device-relay').WriteCode} WriteCode */
/** @typedef {{ok: true} | {ok: false, code: WriteCode, reason?: string}} Answer */

const RECEIPTS = 'receipts';        // [event id, code or null], newest last
const RECEIVED = 'received';        // ids of rides a computer sent: gone from the store means deleted here
const WAITING = 'waiting';          // ride id -> {sha256, at}
const DAY = 'day';                  // files per computer today
const MAX_RECEIPTS = 2000;
const WAIT_MS = 60 * 60 * 1000;
const FILES_PER_DAY = 200;
const SHARE_REQUESTS = 'share-requests';   // [{id, device, rideId, audience, circle, withFile, at}], newest last
const MAX_SHARE_REQUESTS = 50;
const SIGN_REQUESTS = 'sign-requests';     // [{id, device, type, ..., at}], newest last
const HEX32 = /^[0-9a-f]{32}$/;
const HEX64 = /^[0-9a-f]{64}$/;

/** @type {Answer} */
const OK = { ok: true };
/** @param {WriteCode} code @param {string} reason @returns {Answer} */
const no = (code, reason) => ({ ok: false, code, reason });

/** @param {unknown} v @returns {v is Record<string, any>} */
const isObject = (v) => typeof v === 'object' && v !== null && !Array.isArray(v);
/** @param {unknown} v @param {number} max */
const text = (v, max) => v === undefined || v === null || (typeof v === 'string' && v.length <= max);
/** @param {unknown} v */
const aiNotesOk = (v) => v === undefined || (Array.isArray(v) && v.length <= AI_NOTES_MAX
  && v.every((n) => n && typeof n.id === 'string' && n.id.length <= 64 && Number.isFinite(n.at) && typeof n.text === 'string' && n.text.length <= AI_NOTE_LENGTH));
/** @param {unknown} v */
const isWorkout = (v) => isObject(v) && Array.isArray(v.intervals);

/** why this isn't a planned workout or goal event, or null @param {Record<string, any>} d */
function planProblem(d) {
  if (typeof d.day !== 'string' || !/^\d{4}-\d{2}-\d{2}$/.test(d.day) || Number.isNaN(Date.parse(d.day))) return 'bad day';
  if (!text(d.name, 300) || !text(d.rideId, SYNC_MAX_ID_LENGTH)) return 'bad name or ride';
  if (d.kind === 'event' || d.event) {
    try {
      return d.kind === 'event' && !d.workout && stable(normalizeGoalEvent(d.event)) === stable(d.event) ? null : 'bad goal event';
    } catch { return 'bad goal event'; }
  }
  if (d.kind !== undefined && d.kind !== 'workout') return 'unknown kind';
  if (!isWorkout(d.workout)) return 'bad workout';
  if (d.original !== undefined && !(isObject(d.original) && (d.original.workout === null || isWorkout(d.original.workout)))) return 'bad workout';
  return null;
}

/**
 * @param {{
 *   idb: Pick<ReturnType<typeof import('../storage/idb.js').createIdbManager>, 'get' | 'put' | 'read' | 'remove' | 'change'>,
 *   kv: import('./device-sync.js').AsyncKeyValue,
 *   summaryFromFit: (bytes: Uint8Array, meta: Record<string, any>, o: {ftp?: number, weight?: number}) => Promise<Record<string, any> | null>,
 *   toZwo?: (workout: any) => string | null,
 *   isDeleted?: (collection: string, id: string) => Promise<boolean>,
 *   profile?: () => string,
 *   challenges?: any,
 *   onChange?: (collection: string, id: string) => void,
 *   now?: () => number,
 *   filesPerDay?: number,
 * }} o isDeleted: the phone told computers that this record is gone; profile: whose health data
 * @returns {Required<import('./phone-host.js').Writes> & {shareRequests: () => Promise<any[]>, dropShareRequest: (id: string) => Promise<void>, signRequests: () => Promise<any[]>, dropSignRequest: (id: string) => Promise<void>}}
 */
function createPhoneWrites({ idb, kv, summaryFromFit, toZwo = () => null, isDeleted = async () => false, profile = () => 'default', challenges = null, onChange = () => {}, now = Date.now, filesPerDay = FILES_PER_DAY }) {
  /** @type {Promise<unknown>} one after the other */
  let turn = Promise.resolve();
  /** @template T @param {() => Promise<T>} fn @returns {Promise<T>} */
  const inTurn = (fn) => {
    const run = turn.then(fn);
    turn = run.catch(() => {});
    return run;
  };
  const fileKey = (/** @type {string} */ ride) => `file:${ride}`;

  /** @param {string} ride */
  async function dropFile(ride) {
    const waiting = (await kv.get(WAITING)) ?? {};
    if (!(ride in waiting)) return;
    delete waiting[ride];
    await kv.delete(fileKey(ride));
    await kv.set(WAITING, waiting);
  }

  async function dropOldFiles() {
    for (const [ride, f] of Object.entries((await kv.get(WAITING)) ?? {})) if (!(now() - f.at < WAIT_MS)) await dropFile(ride);
  }

  /** 'here', 'deleted' or 'new' @param {string} ride */
  async function rideState(ride) {
    if (await idb.get('rideSummaries', ride)) return 'here';
    if (((await kv.get(RECEIVED)) ?? []).includes(ride) || await isDeleted('rides', ride)) return 'deleted';
    return 'new';
  }

  /**
   * One record of a store, checked and written in one go.
   * @param {DeviceWrite} w @param {() => boolean} allowed
   * @param {string} store
   * @param {(current: Record<string, any> | null) => Answer | Record<string, any>} decide an answer, or the record to write
   * @returns {Promise<Answer>}
   */
  async function update(w, allowed, store, decide) {
    /** @type {Answer} */
    let answer = no('error', 'the store isn\'t open');
    let wrote = false;
    await idb.change(store, (all) => {
      const r = decide(all.find((v) => String(v.id) === w.id) ?? null);
      if (typeof r.ok === 'boolean') { answer = /** @type {Answer} */ (r); return null; }
      if (!allowed()) { answer = no('revoked', 'access was taken away'); return null; }
      answer = OK;
      wrote = true;
      return [r];
    });
    if (wrote) onChange(w.collection, w.id);
    return answer;
  }

  /** @param {DeviceWrite} w @param {() => boolean} allowed */
  function plan(w, allowed) {
    const { origin = 'auuki', ...rest } = w.data ?? {};
    const data = contentOf('plan', rest);
    if (w.op === 'put') {
      const problem = origin === 'auuki' || origin === 'ai' ? planProblem(data) : 'bad origin';
      if (problem) return no('invalid', problem);
    }
    let zwo = /** @type {string | null} */ (null);
    if (data.workout) { try { zwo = toZwo(data.workout) || null; } catch { /* planned without one */ } }
    return update(w, allowed, 'plan', (cur) => {
      if (cur?.deleted) return w.op === 'delete' ? OK : no('deleted', 'removed on the phone');
      if (!cur && w.op === 'delete') return OK;
      if (!cur && w.base !== 'none') return no('deleted', 'removed on the phone');
      const version = versionOf('plan', cur);
      if (w.op === 'put' && version === versionOf('plan', data)) return OK;
      if (version !== w.base) return no('conflict', 'changed on the phone');
      if (cur && (cur.rideId || cur.origin === 'intervals')) {
        const ridden = w.op === 'put' && !cur.rideId && data.rideId && stable({ ...contentOf('plan', cur), day: 0, rideId: 0 }) === stable({ ...data, day: 0, rideId: 0 });
        if (!ridden) return no('conflict', cur.rideId ? 'already ridden' : 'planned on intervals.icu');
      }
      const updatedAt = Math.max(now(), (cur?.updatedAt ?? 0) + 1);
      if (w.op === 'delete') return { ...cur, deleted: true, updatedAt, dirty: true };
      const blank = Object.fromEntries((fieldsOf('plan') ?? []).map((k) => [k, null]));
      const sameWorkout = cur && stable(cur.workout ?? null) === stable(data.workout ?? null);
      const { kind, ...fields } = { ...blank, ...data };
      return {
        ...(cur ?? { origin }), ...fields, ...(kind || cur?.kind ? { kind } : {}), id: w.id,
        zwo: sameWorkout ? cur.zwo ?? zwo : zwo, deleted: false, updatedAt, dirty: true,
      };
    });
  }

  /** @param {DeviceWrite} w @param {() => boolean} allowed */
  async function ratings(w, allowed) {
    const data = contentOf('ratings', w.data ?? {});
    if (w.op !== 'put' || !(data.rpe === undefined || (Number.isInteger(data.rpe) && data.rpe >= 1 && data.rpe <= 10)) || !text(data.notes, 10_000) || !aiNotesOk(data.aiNotes)
        || !text(data.shoeId, SYNC_MAX_ID_LENGTH) || !text(data.bikeId, SYNC_MAX_ID_LENGTH)) return no('invalid', 'bad rating');
    if ((await rideState(w.id)) === 'deleted') return no('deleted', 'the ride was removed on the phone');
    return update(w, allowed, 'rideRatings', (cur) => {
      const version = versionOf('ratings', cur);
      if (version === versionOf('ratings', data)) return OK;
      if (version !== w.base) return no('conflict', 'changed on the phone');
      return { ...(cur ?? {}), id: w.id, rpe: data.rpe ?? null, notes: data.notes ?? null,
        ...(cur?.aiNotes != null || data.aiNotes != null ? { aiNotes: data.aiNotes ?? null } : {}),
        ...(cur?.shoeId != null || data.shoeId != null ? { shoeId: data.shoeId ?? null } : {}),
        ...(cur?.bikeId != null || data.bikeId != null ? { bikeId: data.bikeId ?? null } : {}), dirty: true };
    });
  }

  /** a shoe or bike added or changed on a computer; never deleted there (retired instead) @param {'shoes' | 'bikes'} name @param {DeviceWrite} w @param {() => boolean} allowed */
  async function equipment(name, w, allowed) {
    const data = contentOf(name, w.data ?? {});
    if (w.op !== 'put') return no('invalid', name === 'shoes' ? 'a shoe is retired, not deleted' : 'a bike is retired, not deleted');
    const problem = name === 'shoes' ? shoeProblem(data) : bikeProblem(data);
    if (problem) return no('invalid', problem);
    const deleted = await isDeleted(name, w.id);
    return update(w, allowed, name, (cur) => {
      if (!cur && (deleted || w.base !== 'none')) return no('deleted', 'removed on the phone');
      const version = versionOf(name, cur);
      if (version === versionOf(name, data)) return OK;
      if (version !== w.base) return no('conflict', 'changed on the phone');
      const blank = Object.fromEntries((fieldsOf(name) ?? []).map((k) => [k, null]));
      return { ...(cur ?? {}), ...blank, ...data, id: w.id, updatedAt: Math.max(now(), (cur?.updatedAt ?? 0) + 1) };
    });
  }

  /** a computer's own library workouts @param {DeviceWrite} w @param {() => boolean} allowed */
  async function workouts(w, allowed) {
    const data = contentOf('workouts', w.data ?? {});
    if (w.op === 'put' && (!isWorkout(data) || !isObject(data.meta) || !text(data.meta.name, 300))) return no('invalid', 'bad workout');
    if (w.op === 'delete') {
      const cur = await idb.get('workouts', w.id);
      if (!cur) return OK;
      if (cur.from !== w.device || versionOf('workouts', cur) !== w.base) return no('conflict', 'the phone\'s own workout');
      if (!allowed()) return no('revoked', 'access was taken away');
      await idb.remove('workouts', w.id);
      onChange('workouts', w.id);
      return OK;
    }
    const deleted = await isDeleted('workouts', w.id);
    return update(w, allowed, 'workouts', (cur) => {
      if (!cur && (deleted || w.base !== 'none')) return no('deleted', 'removed on the phone');
      const version = versionOf('workouts', cur);
      if (version === versionOf('workouts', data)) return OK;
      if (version !== w.base || (cur && cur.from !== w.device)) return no('conflict', 'changed on the phone');
      return { ...data, id: w.id, from: w.device };
    });
  }

  /** @param {DeviceWrite} w @param {() => boolean} allowed */
  async function rides(w, allowed) {
    const d = w.data ?? {};
    if (w.op !== 'put' || !w.sha256) return no('invalid', 'a ride needs its file');
    const positive = (/** @type {unknown} */ v, /** @type {number} */ max) => v === undefined || v === null || (typeof v === 'number' && v > 0 && v <= max);
    if (!text(d.name, 300) || !text(d.workoutId, SYNC_MAX_ID_LENGTH) || !positive(d.ftp, 1000) || !positive(d.weight, 400)) return no('invalid', 'bad ride');
    const state = await rideState(w.id);
    if (state !== 'new') {
      await dropFile(w.id);
      return state === 'here' ? OK : no('deleted', 'removed on the phone');
    }
    const file = await kv.get(fileKey(w.id));
    if (file?.sha256 !== w.sha256) return no('error', 'the file isn\'t here yet');
    const name = d.name || 'Free ride';
    const summary = await summaryFromFit(file.bytes, { id: w.id, name, workoutId: d.workoutId ?? null }, { ftp: /** @type {any} */ (d.ftp) ?? undefined, weight: /** @type {any} */ (d.weight) ?? undefined });
    if (!summary || !(summary.start > 0) || summary.start > now() + 86_400_000) {
      await dropFile(w.id);
      return no('invalid', 'the file can\'t be read');
    }
    // both devices recorded it: the phone keeps its own
    if (!(await idb.read('rideSummaries')).some((s) => sameRide(s, summary))) {
      if (!allowed()) return no('revoked', 'access was taken away');
      await idb.put('activity', {
        id: w.id,
        blob: new Blob([file.bytes], { type: 'application/octet-stream' }),
        summary: {
          id: w.id, timestamp: summary.start + summary.duration * 1000, name, duration: summary.duration,
          status: { strava: 'none', intervals: 'none', trainingPeaks: 'none' },
        },
      });
      await idb.put('rideSummaries', summary);
      await kv.set(RECEIVED, [...((await kv.get(RECEIVED)) ?? []), w.id]);
      // like a ride recorded here: it counts for the day's planned workout
      await idb.change('plan', (all) => {
        if (all.some((e) => e.rideId === w.id)) return null;
        const id = matchRide(summary, all);
        const e = id ? all.find((x) => x.id === id) : null;
        return e ? [{ ...e, rideId: w.id, updatedAt: Math.max(now(), (e.updatedAt ?? 0) + 1), dirty: true }] : null;
      });
      onChange('rides', w.id);
    }
    await dropFile(w.id);
    return OK;
  }

  /** @param {DeviceWrite} w @param {() => boolean} allowed */
  async function wellness(w, allowed) {
    const day = w.id;
    const data = w.data ?? {};
    const values = healthOf(data);
    const { sources = {}, ...metrics } = values;
    if (w.op !== 'put' || !/^\d{4}-\d{2}-\d{2}$/.test(day) || Number.isNaN(Date.parse(day)) || !Object.keys(metrics).length
        || stable(values) !== stable(data) || stable(normalizeWellnessMetrics(metrics)) !== stable(metrics)
        || !Object.values(sources).every((s) => Object.hasOwn(SOURCE_PRECEDENCE, s))) return no('invalid', 'bad health data');
    const rider = profile();
    const id = wellnessRecordId(rider, day);
    let kept = false;   // a value the rider typed on both devices
    /** @type {Answer} */
    let answer = no('error', 'the store isn\'t open');
    let wrote = false;
    await inWellnessTurn(() => idb.change('wellness', (all) => {
      const mine = (/** @type {any} */ r) => (r.rider ?? 'default') === rider && r.day === day;
      const cur = all.find((r) => r.id === id) ?? all.find(mine) ?? null;
      const seen = versionOf('wellness', healthOf(cur)) === w.base;
      const take = healthOver(cur, values, { equal: seen });
      const asked = healthOver(cur, values, { equal: true });
      kept = Object.entries(asked?.sources ?? {}).some(([f, s]) => s === 'manual' && !(take && f in take));
      answer = OK;
      if (!take) return null;
      if (!allowed()) { answer = no('revoked', 'access was taken away'); return null; }
      let next = cur;
      for (const source of new Set(Object.values(take.sources))) {
        const part = Object.fromEntries(Object.keys(take.sources).filter((f) => take.sources[f] === source).map((f) => [f, take[f]]));
        next = mergeWellnessRecord(next, { rider, day, source: /** @type {any} */ (source), metrics: part, now: now() });
      }
      wrote = true;
      return [next];
    }));
    if (wrote) onChange('wellness', day);
    return answer === OK && kept ? no('conflict', 'changed on the phone') : answer;
  }

  /**
   * A computer asks the phone to share a ride (Phase 9). Nothing is shared
   * here: the request waits until the rider says yes on the phone, which
   * redacts, signs and publishes. Asking for a ride the phone doesn't have,
   * or again for the same ride and audience, is answered without a copy.
   * @param {DeviceWrite} w @param {() => boolean} allowed
   */
  async function shareRequest(w, allowed) {
    const d = w.data ?? {};
    const keys = Object.keys(d).sort().join(',');
    if (w.op !== 'put' || !HEX32.test(w.id) || !['audience,rideId,withFile', 'audience,circle,rideId,withFile'].includes(keys)
      || typeof d.rideId !== 'string' || !d.rideId || d.rideId.length > SYNC_MAX_ID_LENGTH || typeof d.withFile !== 'boolean'
      || !((d.audience === 'public' && d.circle === undefined) || (d.audience === 'circle' && HEX32.test(String(d.circle))))) return no('invalid', 'not a share request');
    if ((await rideState(d.rideId)) !== 'here') return no('deleted', 'no such ride on the phone');
    if (!allowed()) return no('revoked', 'access was taken away');
    /** @type {any[]} */
    const list = (await kv.get(SHARE_REQUESTS)) ?? [];
    const same = (/** @type {any} */ r) => r.rideId === d.rideId && r.audience === d.audience && r.circle === d.circle;
    const entry = { id: w.id, device: w.device, rideId: d.rideId, audience: d.audience, ...(d.circle ? { circle: d.circle } : {}), withFile: d.withFile, at: now() };
    await kv.set(SHARE_REQUESTS, [...list.filter((r) => !same(r)), entry].slice(-MAX_SHARE_REQUESTS));
    onChange('share-requests', w.id);
    return OK;
  }

  /**
   * A computer asks the phone to sign something for the rider (Phase 9b):
   * publish a challenge, claim an award for one of the phone's rides, or
   * witness a circle partner's award. Nothing is signed here: the request
   * waits until the rider says yes on the phone, which grades or re-grades
   * the ride itself rather than trusting the computer's numbers.
   * @param {DeviceWrite} w @param {() => boolean} allowed
   */
  async function signRequest(w, allowed) {
    const d = w.data ?? {};
    const keys = Object.keys(d).sort().join(',');
    let ok = false;
    try {
      ok = w.op === 'put' && HEX32.test(w.id) && (
        (d.type === 'challenge' && keys === 'rules,type' && !!checkRules(/** @type {any} */ (d.rules)))
        || (d.type === 'claim' && keys === 'coordinate,rideId,type' && !!readCoordinate(String(d.coordinate))
          && typeof d.rideId === 'string' && !!d.rideId && d.rideId.length <= SYNC_MAX_ID_LENGTH)
        || (d.type === 'witness' && keys === 'circle,post,type' && HEX32.test(String(d.circle)) && HEX32.test(String(d.post)))
        // Challenge Studio (Slice 3)
        || (d.type === 'studio-publish' && keys === 'bundle,type' && !!checkStudioBundle(d.bundle))
        || (d.type === 'trophy-case' && keys === 'awardIds,type' && Array.isArray(d.awardIds) && d.awardIds.length >= 1 && d.awardIds.length <= 4
          && d.awardIds.every((/** @type {any} */ x) => HEX64.test(String(x))))
        || (d.type === 'block-claim' && keys === 'coordinate,rideIds,type' && !!readCoordinate(String(d.coordinate)) && Array.isArray(d.rideIds)
          && d.rideIds.length >= 1 && d.rideIds.length <= 120 && d.rideIds.every((/** @type {any} */ x) => typeof x === 'string' && !!x && x.length <= SYNC_MAX_ID_LENGTH))
        || (d.type === 'quest-claim' && keys === 'coordinate,partAwardIds,type' && !!readCoordinate(String(d.coordinate)) && Array.isArray(d.partAwardIds)
          && d.partAwardIds.length <= 12 && d.partAwardIds.every((/** @type {any} */ x) => HEX64.test(String(x))))
        || (d.type === 'challenge-withdraw' && keys === 'coordinate,type' && !!readCoordinate(String(d.coordinate))));
    } catch { ok = false; }
    if (!ok) return no('invalid', 'not a sign request');
    if (d.type === 'claim' && (await rideState(String(d.rideId))) !== 'here') return no('deleted', 'no such ride on the phone');
    if (!allowed()) return no('revoked', 'access was taken away');
    /** @type {any[]} */
    const list = (await kv.get(SIGN_REQUESTS)) ?? [];
    const key = (/** @type {any} */ r) => (r.type === 'challenge' ? `c:${r.rules.id}` : r.type === 'claim' ? `a:${r.coordinate}:${r.rideId}`
      : r.type === 'studio-publish' ? `s:${r.bundle.bundleId}` : r.type === 'trophy-case' ? 't'
        : r.type === 'block-claim' || r.type === 'quest-claim' ? `b:${r.coordinate}`
          : r.type === 'challenge-withdraw' ? `x:${r.coordinate}` : `w:${r.circle}:${r.post}`);
    const entry = { id: w.id, device: w.device, ...d, at: now() };
    await kv.set(SIGN_REQUESTS, [...list.filter((r) => key(r) !== key(entry)), entry].slice(-MAX_SHARE_REQUESTS));
    onChange('sign-requests', w.id);
    return OK;
  }

  /**
   * A paired computer syncs a challenge join or leave back to the phone (LWW).
   * Signed challenge definitions are verified before keeping; no secret key is touched.
   * @param {DeviceWrite} w @param {() => boolean} allowed
   */
  async function challengeMembership(w, allowed) {
    const d = w.data ?? {};
    const keys = Object.keys(d).filter((k) => d[k] !== undefined && d[k] !== null);
    if (w.op !== 'put' || !readCoordinate(w.id) || !keys.length || !keys.every((k) => k === 'event' || k === 'joinedAt' || k === 'leftAt')) {
      return no('invalid', 'not a challenge membership change');
    }
    const jAt = d.joinedAt !== undefined && d.joinedAt !== null ? d.joinedAt : null;
    const lAt = d.leftAt !== undefined && d.leftAt !== null ? d.leftAt : null;
    if ((jAt !== null && (typeof jAt !== 'number' || !Number.isSafeInteger(jAt) || jAt <= 0))
      || (lAt !== null && (typeof lAt !== 'number' || !Number.isSafeInteger(lAt) || lAt <= 0))
      || (jAt === null && lAt === null)) {
      return no('invalid', 'bad challenge membership timestamp');
    }
    let parsed = null;
    if (d.event !== undefined && d.event !== null) {
      parsed = parseChallenge(/** @type {any} */ (d.event));
      if (!parsed || parsed.coordinate !== w.id) return no('invalid', 'bad challenge definition');
    }
    if (!challenges) return no('error', 'challenges unavailable');
    if (jAt !== null && !parsed && !challenges.definition(w.id)) return no('deleted', 'no such challenge on the phone');
    if (!allowed()) return no('revoked', 'access was taken away');
    try {
      challenges.applyMembership({ coordinate: w.id, event: parsed?.event ?? null, joinedAt: jAt, leftAt: lAt });
    } catch {
      return no('invalid', 'challenge was withdrawn');
    }
    onChange('challenges', w.id);
    return OK;
  }

  /** @param {DeviceWrite} w @param {() => boolean} allowed @returns {Promise<Answer>} */
  async function store(w, allowed) {
    switch (w.collection) {
      case 'plan': return plan(w, allowed);
      case 'ratings': return ratings(w, allowed);
      case 'workouts': return workouts(w, allowed);
      case 'rides': return rides(w, allowed);
      case 'wellness': return wellness(w, allowed);
      case 'shoes': return equipment('shoes', w, allowed);
      case 'bikes': return equipment('bikes', w, allowed);
      case 'challenges': return challengeMembership(w, allowed);
      case 'share-requests': return shareRequest(w, allowed);
      case 'sign-requests': return signRequest(w, allowed);
      default: return no('invalid', 'not supported');
    }
  }

  return {
    /** what computers asked the phone to share, waiting for the rider */
    shareRequests: () => inTurn(async () => /** @type {any[]} */ ((await kv.get(SHARE_REQUESTS)) ?? [])),
    /** answered (shared or declined) @param {string} id */
    dropShareRequest: (id) => inTurn(async () => {
      await kv.set(SHARE_REQUESTS, (/** @type {any[]} */ ((await kv.get(SHARE_REQUESTS)) ?? [])).filter((r) => r.id !== id));
    }),

    /** what computers asked the phone to sign, waiting for the rider */
    signRequests: () => inTurn(async () => /** @type {any[]} */ ((await kv.get(SIGN_REQUESTS)) ?? [])),
    /** answered (signed or declined) @param {string} id */
    dropSignRequest: (id) => inTurn(async () => {
      await kv.set(SIGN_REQUESTS, (/** @type {any[]} */ ((await kv.get(SIGN_REQUESTS)) ?? [])).filter((r) => r.id !== id));
    }),

    apply: (w, allowed) => inTurn(async () => {
      /** @type {Array<[string, WriteCode | null]>} */
      const receipts = (await kv.get(RECEIPTS)) ?? [];
      const before = receipts.find(([id]) => id === w.eventId);
      if (before) return before[1] === null ? OK : no(before[1], 'answered before');
      const answer = await store(w, allowed);
      const code = answer.ok === false ? answer.code : null;
      // "not now" isn't an answer to keep
      if (code !== 'error' && code !== 'revoked') await kv.set(RECEIPTS, [...receipts, [w.eventId, code]].slice(-MAX_RECEIPTS));
      return answer;
    }),

    wantsFile: ({ ride, sha256 }) => inTurn(async () => {
      await dropOldFiles();
      const state = await rideState(ride);
      if (state === 'here') return 'have';
      if (state === 'deleted') return 'not-found';
      if (((await kv.get(WAITING)) ?? {})[ride]?.sha256 === sha256) return 'have';
      const today = await kv.get(DAY);
      return today?.day === Math.floor(now() / 86_400_000) && today.files >= filesPerDay ? 'error' : 'send';
    }),

    storeFile: ({ ride, sha256, bytes }, allowed) => inTurn(async () => {
      if (!allowed()) throw new BlobError('restricted', 'Access was taken away');
      await kv.set(fileKey(ride), { sha256, bytes: bytes.slice() });
      await kv.set(WAITING, { ...((await kv.get(WAITING)) ?? {}), [ride]: { sha256, at: now() } });
      const day = Math.floor(now() / 86_400_000);
      const before = await kv.get(DAY);
      await kv.set(DAY, { day, files: (before?.day === day ? before.files : 0) + 1 });
    }),
  };
}

export { createPhoneWrites };
