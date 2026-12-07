// @ts-check
//
// Daily wellness persistence in IndexedDB `wellness` keyed by (rider, day)
// with strict per-metric source precedence:
//
//   manual (3) > garmin (2) > intervals (1)
//
// Manual entries are never overwritten by connector pulls, and Garmin metrics
// never get downgraded by intervals.icu while allowing missing fields (such as
// SpO2 or weight when absent on one source) to fill in cleanly.
//

import { idb as defaultIdb } from '../storage/idb.js';

const WELLNESS_STORE = 'wellness';
const DEFAULT_RIDER = 'default';

/** @type {Record<string, number>} */
const SOURCE_PRECEDENCE = Object.freeze({
    manual: 3,
    garmin: 2,
    intervals: 1,
});

const METRIC_FIELDS = Object.freeze([
    'hrv',
    'hrvWeekly',
    'hrvBaseline',
    'hrvStatus',
    'restingHr',
    'sleepSeconds',
    'sleepScore',
    'bodyBattery',
    'stress',
    'spo2',
    'weight',
    'vo2max',
]);

/**
 * @param {string | undefined | null} rider
 * @param {string} day
 */
function wellnessRecordId(rider, day) {
    const r = typeof rider === 'string' && rider.trim() ? rider.trim() : DEFAULT_RIDER;
    return `${r}:${day}`;
}

/** @param {unknown} v */
function finitePos(v) {
    const n = typeof v === 'number' ? v : (typeof v === 'string' && v.trim() !== '' ? Number(v) : NaN);
    return Number.isFinite(n) && n > 0 ? n : null;
}

/** @param {unknown} v */
function finiteNonNeg(v) {
    const n = typeof v === 'number' ? v : (typeof v === 'string' && v.trim() !== '' ? Number(v) : NaN);
    return Number.isFinite(n) && n >= 0 ? n : null;
}

/**
 * Normalizes incoming wellness metric aliases (e.g. HRV/hrv, restingHR/restingHr,
 * sleep/sleepSeconds, spO2/spo2) into canonical DAFT.fit wellness fields.
 * @param {Record<string, any>} raw
 */
function normalizeWellnessMetrics(raw = {}) {
    /** @type {Record<string, any>} */
    const out = {};

    const hrv = finitePos(raw.hrv ?? raw.HRV ?? raw.rmssd);
    if (hrv !== null) out.hrv = Math.round(hrv * 10) / 10;

    const hrvWeekly = finitePos(raw.hrvWeekly);
    if (hrvWeekly !== null) out.hrvWeekly = Math.round(hrvWeekly * 10) / 10;

    if (raw.hrvBaseline && typeof raw.hrvBaseline === 'object') {
        const low = finitePos(raw.hrvBaseline.low);
        const high = finitePos(raw.hrvBaseline.high);
        if (low !== null && high !== null) out.hrvBaseline = { low, high };
    }

    if (typeof raw.hrvStatus === 'string' && raw.hrvStatus.trim()) {
        out.hrvStatus = raw.hrvStatus.trim();
    }

    const restingHr = finitePos(raw.restingHr ?? raw.restingHR);
    if (restingHr !== null) out.restingHr = Math.round(restingHr);

    let sleepSeconds = finitePos(raw.sleepSeconds ?? raw.sleepSecs);
    if (sleepSeconds === null && raw.sleep !== undefined && raw.sleep !== null) {
        if (typeof raw.sleep === 'object') {
            sleepSeconds = finitePos(raw.sleep.seconds ?? raw.sleep.sleepSeconds);
        } else {
            const val = finitePos(raw.sleep);
            // Values <= 24 represent hours; > 24 represent seconds
            if (val !== null) sleepSeconds = val <= 24 ? Math.round(val * 3600) : Math.round(val);
        }
    }
    if (sleepSeconds !== null) out.sleepSeconds = Math.round(sleepSeconds);

    const sleepScore = finitePos(raw.sleepScore ?? raw.sleep?.score);
    if (sleepScore !== null) out.sleepScore = Math.round(sleepScore);

    const bodyBattery = finitePos(raw.bodyBattery);
    if (bodyBattery !== null) out.bodyBattery = Math.round(bodyBattery);

    const stress = finiteNonNeg(raw.stress);
    if (stress !== null) out.stress = Math.round(stress * 10) / 10;

    const spo2 = finitePos(raw.spo2 ?? raw.spO2 ?? raw.SpO2);
    if (spo2 !== null) out.spo2 = Math.round(spo2 * 10) / 10;

    const weight = finitePos(raw.weight);
    if (weight !== null) out.weight = Math.round(weight * 100) / 100;

    const vo2max = finitePos(raw.vo2max ?? raw.vo2Max);
    if (vo2max !== null) out.vo2max = Math.round(vo2max * 10) / 10;

    return out;
}

/**
 * @param {string | undefined} source
 */
function rankOf(source) {
    return SOURCE_PRECEDENCE[String(source ?? '').toLowerCase()] ?? 0;
}

/**
 * Pure merge of a single `(rider, day)` wellness record under source precedence.
 * @param {Record<string, any> | null | undefined} existing
 * @param {{
 *   rider?: string,
 *   day: string,
 *   source: 'manual' | 'garmin' | 'intervals',
 *   metrics: Record<string, any>,
 *   now?: number,
 * }} input
 */
function mergeWellnessRecord(existing, { rider = DEFAULT_RIDER, day, source, metrics, now = Date.now() }) {
    if (typeof day !== 'string' || !/^\d{4}-\d{2}-\d{2}$/.test(day)) {
        throw new Error(`Invalid wellness day: ${day}`);
    }
    const incomingRank = rankOf(source);
    if (incomingRank === 0) {
        throw new Error(`Unknown wellness source: ${source}`);
    }

    const r = typeof rider === 'string' && rider.trim() ? rider.trim() : DEFAULT_RIDER;
    const id = wellnessRecordId(r, day);
    const normalized = normalizeWellnessMetrics(metrics);

    /** @type {Record<string, string>} */
    const prevSources = existing?.sources && typeof existing.sources === 'object'
        ? { ...existing.sources }
        : {};
    const fallbackExistingSource = typeof existing?.source === 'string' ? existing.source : 'garmin';

    /** @type {Record<string, any>} */
    const next = {
        ...(existing ? { ...existing } : {}),
        id,
        rider: r,
        day,
    };

    for (const field of METRIC_FIELDS) {
        if (!(field in normalized)) continue;
        const incomingVal = normalized[field];
        if (incomingVal === null || incomingVal === undefined) continue;

        const hasExisting = next[field] !== undefined && next[field] !== null;
        const currentFieldSource = prevSources[field] ?? (hasExisting ? fallbackExistingSource : null);
        const currentRank = currentFieldSource ? rankOf(currentFieldSource) : 0;

        if (!hasExisting || incomingRank >= currentRank) {
            next[field] = incomingVal;
            prevSources[field] = source;
        }
    }

    // Keep common aliases aligned for consumers expecting restingHR or sleep
    if (next.restingHr !== undefined && next.restingHr !== null) {
        next.restingHR = next.restingHr;
    }
    if (next.sleepSeconds !== undefined && next.sleepSeconds !== null) {
        next.sleep = next.sleepSeconds;
    }

    next.sources = prevSources;
    next.updatedAt = now;
    return next;
}

/** @type {Promise<any>} one write after the other: each reads what the one before it left */
let writing = Promise.resolve();

/** @template T @param {() => Promise<T>} fn @returns {Promise<T>} a write of health data from elsewhere, in the same line */
function inWellnessTurn(fn) {
    const done = writing.then(fn);
    writing = done.catch(() => {});
    return done;
}

/** @type {Set<(before: Record<string, any> | null, after: Record<string, any>) => void>} */
const savedListeners = new Set();

/** hears of each day saved on this device @param {(before: Record<string, any> | null, after: Record<string, any>) => void} fn @returns {() => void} */
function onWellnessSaved(fn) {
    savedListeners.add(fn);
    return () => { savedListeners.delete(fn); };
}

/**
 * Upserts one `(rider, day)` wellness record into IndexedDB `wellness`.
 * @param {{
 *   rider?: string,
 *   day: string,
 *   source: 'manual' | 'garmin' | 'intervals',
 *   metrics: Record<string, any>,
 *   idb?: typeof defaultIdb,
 *   now?: number,
 * }} options
 */
function upsertWellnessDay(options) {
    return inWellnessTurn(() => writeWellnessDay(options));
}

/** @param {Parameters<typeof upsertWellnessDay>[0]} options */
async function writeWellnessDay({ rider = DEFAULT_RIDER, day, source, metrics, idb = defaultIdb, now = Date.now() }) {
    const r = typeof rider === 'string' && rider.trim() ? rider.trim() : DEFAULT_RIDER;
    const id = wellnessRecordId(r, day);
    let existing = await idb.get(WELLNESS_STORE, id);
    let migrateLegacyKey = false;
    if (!existing && r === DEFAULT_RIDER) {
        const legacy = await idb.get(WELLNESS_STORE, day);
        if (legacy && (!legacy.rider || legacy.rider === DEFAULT_RIDER)) {
            existing = legacy;
            migrateLegacyKey = legacy.id === day;
        }
    }
    const merged = mergeWellnessRecord(existing, { rider: r, day, source, metrics, now });
    await idb.put(WELLNESS_STORE, merged);
    if (migrateLegacyKey && id !== day) {
        await idb.remove(WELLNESS_STORE, day).catch(() => {});
    }
    for (const fn of savedListeners) { try { fn(existing ?? null, merged); } catch (e) { console.error(':wellness', e); } }
    return merged;
}

/**
 * Batch-upserts multiple daily wellness entries for one rider and source.
 * @param {{
 *   rider?: string,
 *   source: 'manual' | 'garmin' | 'intervals',
 *   days: Array<{ day: string, [k: string]: any }> | Map<string, Record<string, any>>,
 *   idb?: typeof defaultIdb,
 *   now?: number,
 * }} options
 */
async function upsertWellnessBatch({ rider = DEFAULT_RIDER, source, days, idb = defaultIdb, now = Date.now() }) {
    const entries = days instanceof Map
        ? [...days.entries()].map(([day, m]) => ({ ...m, day }))
        : (Array.isArray(days) ? days : []);
    const saved = [];
    for (const item of entries) {
        if (!item?.day) continue;
        saved.push(await upsertWellnessDay({ rider, day: item.day, source, metrics: item, idb, now }));
    }
    return saved;
}

/**
 * Reads all wellness days for `rider`, sorted ascending by `day`.
 * @param {{ rider?: string, idb?: typeof defaultIdb }} [options]
 */
async function getWellnessDays({ rider = DEFAULT_RIDER, idb = defaultIdb } = {}) {
    const r = typeof rider === 'string' && rider.trim() ? rider.trim() : DEFAULT_RIDER;
    const all = (await idb.getAll(WELLNESS_STORE)) ?? [];
    /** @type {Map<string, any>} */
    const byDay = new Map();
    for (const rec of all) {
        if (!rec || typeof rec.day !== 'string') continue;
        if (rec.rider && rec.rider !== r) continue;
        if (!rec.rider && r !== DEFAULT_RIDER) continue;
        const prev = byDay.get(rec.day);
        if (!prev || (rec.id === wellnessRecordId(r, rec.day) && prev.id !== rec.id)) {
            byDay.set(rec.day, rec);
        }
    }
    return [...byDay.values()].sort((a, b) => (a.day < b.day ? -1 : a.day > b.day ? 1 : 0));
}

export {
    SOURCE_PRECEDENCE,
    METRIC_FIELDS,
    wellnessRecordId,
    normalizeWellnessMetrics,
    mergeWellnessRecord,
    upsertWellnessDay,
    upsertWellnessBatch,
    getWellnessDays,
    inWellnessTurn,
    onWellnessSaved,
};
