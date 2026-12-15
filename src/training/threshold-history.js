// @ts-check
//
// The rider's thresholds through time: cycling FTP (W), threshold heart rate
// for cycling and running (bpm) and running threshold pace (s/km), each with
// the day it took effect. Rides from outside (Garmin, intervals.icu, imported
// .fit files) are read with the thresholds of the day they were ridden, not
// with the FTP their device or service had; rides recorded in DAFT.fit keep
// the FTP they recorded (it was the rider's then).
//
// Kept per rider on this device: {seeded, entries: [{day, ftp?, cycling?,
// running?, runningPace?}]}, oldest first. An entry holds only what changed
// that day. On a day, each threshold is the latest entry's at or before it;
// before the first entry, the first entry's (the oldest value known stands
// for the time before it).
//
// Seeded once from the FTP and thresholds the rides recorded here were ridden
// with, and today's values; after that the rider's changes are recorded as
// they are made (record). Nothing is recorded before the seed: the seed takes
// today's values itself.
//

const KEY = 'training:thresholdHistory';
const FIELDS = /** @type {const} */ (['ftp', 'cycling', 'running', 'runningPace']);
const FIRST_DAY = '1970-01-01';   // "always": a value known with no day of its own
const DAY_RE = /^\d{4}-\d{2}-\d{2}$/;

/** @typedef {{ ftp?: number | null, cycling?: number | null, running?: number | null, runningPace?: number | null }} Thresholds */
/** @typedef {{ day: string } & Thresholds} Entry */

const RANGES = { ftp: [30, 1000], cycling: [80, 230], running: [80, 230], runningPace: [150, 900] };

/** @param {string} field @param {any} v */
function clean(field, v) {
    const n = Number(v);
    const [min, max] = RANGES[/** @type {keyof typeof RANGES} */ (field)];
    return v !== '' && v !== null && v !== undefined && Number.isFinite(n) && n >= min && n <= max ? Math.round(n) : null;
}

/** @param {string} day */
function nextDay(day) {
    const d = new Date(`${day}T12:00:00Z`);
    d.setUTCDate(d.getUTCDate() + 1);
    return d.toISOString().slice(0, 10);
}

/** @param {any} raw @returns {{ seeded: boolean, entries: Entry[] }} */
function normal(raw) {
    const entries = [];
    for (const e of Array.isArray(raw?.entries) ? raw.entries : []) {
        if (typeof e?.day !== 'string' || !DAY_RE.test(e.day)) continue;
        /** @type {Entry} */
        const out = { day: e.day };
        for (const f of FIELDS) { const v = clean(f, e[f]); if (v !== null) out[f] = v; }
        if (Object.keys(out).length > 1) entries.push(out);
    }
    entries.sort((a, b) => (a.day < b.day ? -1 : a.day > b.day ? 1 : 0));
    return { seeded: raw?.seeded === true, entries };
}

/** @param {Entry[]} entries @param {string} day @returns {Record<string, number | null>} */
function valuesOn(entries, day) {
    /** @type {Record<string, number | null>} */
    const out = { ftp: null, cycling: null, running: null, runningPace: null };
    for (const f of FIELDS) {
        let v = null, first = null;
        for (const e of entries) {
            if (e[f] == null) continue;
            if (first === null) first = e[f];
            if (e.day <= day) v = e[f];
            else break;
        }
        out[f] = v ?? first;
    }
    return out;
}

/** @param {any} s */
function fieldOfLthr(s) {
    return /run|walk|hike/i.test(String(s?.sport ?? '')) ? 'running' : 'cycling';
}

/**
 * @param {{
 *   key?: (k: string) => string,
 *   today?: () => string,
 *   onChange?: (fromDay: string) => void,
 *   storage?: () => Storage | null,
 * }} [o] onChange: a change that may change what rides on and after fromDay were read with
 */
function createThresholdHistory({ key = (k) => k, today = () => new Date().toISOString().slice(0, 10), onChange = () => {}, storage = () => globalThis.localStorage ?? null } = {}) {
    /** @type {{ key: string, value: { seeded: boolean, entries: Entry[] } } | null} */
    let cache = null;
    // the thresholds on each day asked for, while the history read stays the same
    /** @type {{ value: { seeded: boolean, entries: Entry[] } | null, days: Map<string, Record<string, number | null>> }} */
    let onDay = { value: null, days: new Map() };

    function read() {
        const k = key(KEY);
        if (cache?.key === k) return cache.value;
        let value;
        try { value = normal(JSON.parse(storage()?.getItem(k) ?? 'null')); } catch { value = normal(null); }
        cache = { key: k, value };
        return value;
    }

    /** @param {{ seeded: boolean, entries: Entry[] }} value */
    function write(value) {
        const k = key(KEY);
        const v = normal(value);
        cache = { key: k, value: v };
        try { storage()?.setItem(k, JSON.stringify(v)); } catch { /* full or unavailable: kept for this session */ }
    }

    return Object.freeze({
        /** @returns {Entry[]} */
        list: () => read().entries.map((e) => ({ ...e })),
        seeded: () => read().seeded,

        /** The thresholds on a day; null for one never known. @param {string} day */
        on(day) {
            const value = read(), d = typeof day === 'string' && DAY_RE.test(day) ? day : today();
            if (onDay.value !== value) onDay = { value, days: new Map() };
            let v = onDay.days.get(d);
            if (!v) { v = valuesOn(value.entries, d); onDay.days.set(d, v); }
            return { ...v };
        },

        /**
         * The rider changed thresholds: each value that differs from the one
         * in effect that day is recorded on it. Not before the seed.
         * @param {Thresholds} values @param {string} [day]
         * @returns {boolean} whether anything changed
         */
        record(values, day = today()) {
            const cur = read();
            if (!cur.seeded || !DAY_RE.test(day)) return false;
            const was = valuesOn(cur.entries, day);
            /** @type {Thresholds} */
            const next = {};
            for (const f of FIELDS) {
                if (!(f in (values ?? {}))) continue;
                const v = clean(f, /** @type {any} */ (values)[f]);
                if (v !== null && v !== was[f]) next[f] = v;
            }
            if (!Object.keys(next).length) return false;
            const entries = cur.entries.filter((e) => e.day !== day);
            entries.push({ ...(cur.entries.find((e) => e.day === day) ?? {}), ...next, day });
            write({ seeded: true, entries });
            onChange(day);
            return true;
        },

        /**
         * Once: the history from the rides recorded here (what they were ridden
         * with) and today's values (from the day after the last ride that had
         * another, else always). Entries recorded meanwhile stay.
         * @param {Array<Record<string, any>>} rides this device's own ride summaries
         * @param {Thresholds} current the rider's own values today
         * @returns {boolean} whether it seeded now
         */
        seed(rides, current) {
            const cur = read();
            if (cur.seeded) return false;
            /** @type {Map<string, Entry>} */
            const byDay = new Map();
            /** @type {Record<string, { v: number, day: string } | null>} */
            const last = { ftp: null, cycling: null, running: null, runningPace: null };
            const put = (/** @type {string} */ day, /** @type {string} */ f, /** @type {number} */ v) => {
                const e = byDay.get(day) ?? { day };
                /** @type {any} */ (e)[f] = v;
                byDay.set(day, e);
            };
            const sorted = [...(rides ?? [])].filter((s) => typeof s?.day === 'string' && DAY_RE.test(s.day))
                .sort((a, b) => (Number(a.start) || 0) - (Number(b.start) || 0));
            for (const s of sorted) {
                for (const [f, raw] of /** @type {Array<[string, any]>} */ ([['ftp', s.ftp], [fieldOfLthr(s), s.lthr], ['runningPace', s.runningPace]])) {
                    const v = clean(f, raw);
                    if (v === null) continue;
                    if (last[f]?.v !== v) put(s.day, f, v);
                    last[f] = { v, day: s.day };
                }
            }
            for (const f of FIELDS) {
                const v = clean(f, /** @type {any} */ (current)?.[f]);
                if (v === null || last[f]?.v === v) continue;
                // never after today: a value set later today would give way to it tomorrow
                const after = last[f] ? nextDay(/** @type {any} */ (last[f]).day) : FIRST_DAY;
                put([after, today()].sort()[0], f, v);
            }
            for (const e of cur.entries) byDay.set(e.day, { ...(byDay.get(e.day) ?? {}), ...e });
            const entries = [...byDay.values()];
            write({ seeded: true, entries });
            const from = read().entries[0]?.day;
            if (from) onChange(from);
            return true;
        },
    });
}

export { createThresholdHistory, FIRST_DAY };
