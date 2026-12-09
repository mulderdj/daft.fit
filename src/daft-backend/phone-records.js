// @ts-check
//
// What a planned workout, a rating or a library workout says, without what a
// device noted on it (times, sync marks). The phone and the computer both work
// out a record's version from this: a change names the version it was made on
// (`base`), and a sync alone never makes a new one.
//

import { sha256Hex } from '../daft-protocol/blob-sync.js';
import { METRIC_FIELDS, SOURCE_PRECEDENCE } from '../connectors/wellness-store.js';

/** @typedef {import('../daft-protocol/device-relay').WriteCollection} WriteCollection */

/** @type {Record<string, string[]>} */
const FIELDS = {
  plan: ['day', 'kind', 'event', 'name', 'workout', 'rideId', 'original'],
  ratings: ['rpe', 'notes', 'aiNotes', 'shoeId', 'bikeId'],
  bikes: ['name', 'type', 'isDefault', 'startDate', 'initialKm', 'serviceKm', 'servicedAt', 'defaults', 'retiredAt', 'addedAt'],
  shoes: ['name', 'brand', 'startMeters', 'retireMeters', 'isDefault', 'defaults', 'retiredAt', 'addedAt'],
  wellness: [...METRIC_FIELDS, 'sources'],
  challenges: ['event', 'joinedAt', 'leftAt'],
  'share-requests': ['rideId', 'audience', 'circle', 'withFile'],
  'sign-requests': ['type', 'rules', 'coordinate', 'rideId', 'circle', 'post', 'bundle', 'awardIds', 'rideIds', 'partAwardIds'],
};
const NOTES = new Set(['id', 'dirty', 'updatedAt', 'from']);

/** JSON with sorted keys, so equal records print alike @param {unknown} v @returns {string} */
function stable(v) {
  if (Array.isArray(v)) return `[${v.map(stable).join(',')}]`;
  if (v && typeof v === 'object') {
    return `{${Object.keys(v).sort().map((k) => `${JSON.stringify(k)}:${stable(/** @type {any} */ (v)[k])}`).join(',')}}`;
  }
  return JSON.stringify(v ?? null);
}

/** @param {string} collection @param {Record<string, any>} record @returns {Record<string, any>} */
function contentOf(collection, record) {
  /** @type {Record<string, any>} */
  const out = {};
  for (const k of FIELDS[collection] ?? Object.keys(record).filter((f) => !NOTES.has(f))) {
    if (record[k] !== undefined && record[k] !== null) out[k] = record[k];
  }
  return JSON.parse(JSON.stringify(out));
}

/**
 * The version of a record; "none" when there is none, or it says nothing (a
 * rating that was taken away).
 * @param {string} collection @param {Record<string, any> | null | undefined} record
 */
function versionOf(collection, record) {
  const content = record && !record.deleted ? contentOf(collection, record) : {};
  return Object.keys(content).length ? sha256Hex(new TextEncoder().encode(stable(content))) : 'none';
}

// --- health data: one record a day, each value with where it came from ---

/** @param {any} v */
const rank = (v) => SOURCE_PRECEDENCE[v] ?? 0;

/** a day's values and their sources, nothing else @param {Record<string, any> | null | undefined} record @returns {Record<string, any>} */
function healthOf(record) {
  /** @type {Record<string, any>} */
  const out = {};
  /** @type {Record<string, string>} */
  const sources = {};
  for (const f of METRIC_FIELDS) {
    const v = record?.[f];
    if (v === undefined || v === null) continue;
    out[f] = v;
    sources[f] = record?.sources?.[f] ?? (rank(record?.source) ? record?.source : 'garmin');
  }
  return Object.keys(out).length ? { ...JSON.parse(JSON.stringify(out)), sources } : {};
}

/**
 * The values of `mine` that go before those of `theirs`: missing there, or
 * from a better source. With `equal` also other values from as good a source.
 * @param {Record<string, any> | null | undefined} theirs @param {Record<string, any> | null | undefined} mine
 * @param {{equal?: boolean}} [o]
 * @returns {Record<string, any> | null} null: none
 */
function healthOver(theirs, mine, { equal = false } = {}) {
  const a = healthOf(theirs);
  const b = healthOf(mine);
  /** @type {Record<string, any>} */
  const out = {};
  /** @type {Record<string, string>} */
  const sources = {};
  for (const f of METRIC_FIELDS) {
    if (!(f in b)) continue;
    const better = !(f in a) || rank(b.sources[f]) > rank(a.sources[f]);
    if (!better && !(equal && b.sources[f] === a.sources[f] && stable(b[f]) !== stable(a[f]))) continue;
    out[f] = b[f];
    sources[f] = b.sources[f];
  }
  return Object.keys(out).length ? { ...out, sources } : null;
}

/** `values` (from healthOver) put over a day @param {Record<string, any> | null | undefined} day @param {Record<string, any> | null | undefined} values */
function withHealth(day, values) {
  const a = healthOf(day);
  const b = healthOf(values);
  const out = { ...a, ...b, sources: { ...a.sources, ...b.sources } };
  return Object.keys(out).length > 1 ? out : {};
}

/** which fields a change may carry (null: any but a device's notes) @param {string} collection */
const fieldsOf = (collection) => FIELDS[collection] ?? null;

export { contentOf, versionOf, fieldsOf, healthOf, healthOver, withHealth, stable };
