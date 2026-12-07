// @ts-check
//
// What a planned workout, a rating or a library workout says, without what a
// device noted on it (times, sync marks). The phone and the computer both work
// out a record's version from this: a change names the version it was made on
// (`base`), and a sync alone never makes a new one.
//

import { sha256Hex } from '../daft-protocol/blob-sync.js';

/** @typedef {import('../daft-protocol/device-relay').WriteCollection} WriteCollection */

/** @type {Record<string, string[]>} */
const FIELDS = {
  plan: ['day', 'kind', 'event', 'name', 'workout', 'rideId', 'original'],
  ratings: ['rpe', 'notes'],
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

/** which fields a change may carry (null: any but a device's notes) @param {string} collection */
const fieldsOf = (collection) => FIELDS[collection] ?? null;

export { contentOf, versionOf, fieldsOf, stable };
