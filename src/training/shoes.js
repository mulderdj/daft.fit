// @ts-check
//
// Running shoes: how far each has run. Pure.
//
//   shoe  {id, name, brand, startMeters, retireMeters, isDefault,
//          defaults: [{from, to}], retiredAt, addedAt, updatedAt}
//
// A shoe's distance is never stored: it is startMeters plus the runs that
// count for it, worked out from the merged rides, so a run from Garmin, a
// .fit and intervals.icu counts once and a hidden run counts for none.
//
// Which shoe a run counts for: the one the rider chose for it (a rating's
// shoeId under any of the run's mergedIds; 'none' for no shoe), else the
// default shoe of the run's day. Each time a shoe becomes the default it gets
// a period {from, to} (days, to = null while it is the default), so changing
// the default never moves older runs. A shoe added with "older runs too" gets
// a period from the start of time: it counts for older runs that no other
// default covered (the period that starts latest wins).
//

import { isRunSport } from '../analysis/run.js';

const RETIRE_METERS = 700_000;
const WARN_AT = 0.8;
const EVER = '0000-01-01';
const DAY = /^\d{4}-\d{2}-\d{2}$/;
const MAX_METERS = 100_000_000;

/** @param {unknown} v */
const num = (v) => typeof v === 'number' && Number.isFinite(v);
/** @param {unknown} v */
const isDay = (v) => typeof v === 'string' && DAY.test(v);

/** the day before, as YYYY-MM-DD @param {string} day */
function dayBefore(day) {
    const d = new Date(`${day}T12:00:00Z`);
    d.setUTCDate(d.getUTCDate() - 1);
    return d.toISOString().slice(0, 10);
}

/**
 * Why this isn't a shoe, or null.
 * @param {Record<string, any>} s
 */
function shoeProblem(s) {
    if(!s || typeof s !== 'object') return 'not a shoe';
    if(typeof s.name !== 'string' || !s.name.trim() || s.name.length > 100) return 'bad name';
    if(s.brand != null && (typeof s.brand !== 'string' || s.brand.length > 100)) return 'bad brand';
    if(s.startMeters != null && !(num(s.startMeters) && s.startMeters >= 0 && s.startMeters <= MAX_METERS)) return 'bad start distance';
    if(s.retireMeters != null && !(num(s.retireMeters) && s.retireMeters >= 1000 && s.retireMeters <= MAX_METERS)) return 'bad retire distance';
    if(s.isDefault != null && typeof s.isDefault !== 'boolean') return 'bad default';
    if(s.retiredAt != null && !isDay(s.retiredAt)) return 'bad retire day';
    if(s.addedAt != null && !isDay(s.addedAt)) return 'bad day added';
    if(s.defaults != null) {
        if(!Array.isArray(s.defaults) || s.defaults.length > 100) return 'bad default days';
        for(const p of s.defaults) {
            if(!p || typeof p !== 'object' || !isDay(p.from) || !(p.to === null || p.to === undefined || isDay(p.to)) || (p.to && p.to < p.from)) return 'bad default days';
        }
    }
    return null;
}

/**
 * A new shoe. olderRuns: as the default, it also counts for older runs without one.
 * @param {{id: string, name: string, brand?: string | null, startMeters?: number, retireMeters?: number,
 *   isDefault?: boolean, olderRuns?: boolean, today: string}} o
 */
function newShoe({id, name, brand = null, startMeters = 0, retireMeters = RETIRE_METERS, isDefault = false, olderRuns = false, today}) {
    return {
        id, name: name.trim(), brand: brand?.trim() || null, startMeters, retireMeters, isDefault,
        defaults: isDefault ? [{from: olderRuns ? EVER : today, to: null}] : [], retiredAt: null, addedAt: today,
    };
}

/**
 * The shoes to store when `id` becomes the default from `today` (or none, id
 * null): the old default's period ends yesterday. Only changed shoes.
 * @param {Array<Record<string, any>>} shoes @param {string | null} id @param {string} today
 */
function withDefault(shoes, id, today) {
    const out = [];
    for(const s of shoes) {
        const open = (s.defaults ?? []).find((/** @type {any} */ p) => p.to == null);
        if(s.id === id) {
            if(open && s.isDefault) continue;
            out.push({...s, isDefault: true, defaults: [...(s.defaults ?? []), {from: today, to: null}]});
        } else if(open || s.isDefault) {
            out.push({...s, isDefault: false, defaults: closed(s.defaults ?? [], today)});
        }
    }
    return out;
}

// periods with the open one ended the day before `today` (dropped when it would end before it starts)
function closed(defaults, today) {
    return defaults.flatMap((/** @type {any} */ p) => {
        if(p.to != null) return [p];
        const to = dayBefore(today);
        return to >= p.from ? [{...p, to}] : [];
    });
}

/** a shoe retired today: no longer anyone's default @param {Record<string, any>} s @param {string} today */
function retired(s, today) {
    return {...s, isDefault: false, defaults: closed(s.defaults ?? [], today), retiredAt: today};
}

/**
 * The default shoe of a day: the period covering it that starts latest.
 * @param {Array<Record<string, any>>} shoes @param {string} day
 */
function defaultOn(shoes, day) {
    let best = null, from = '';
    for(const s of shoes) {
        for(const p of s.defaults ?? []) {
            if(p.from <= day && (p.to == null || day <= p.to) && p.from >= from) { best = s; from = p.from; }
        }
    }
    return best;
}

/**
 * The shoe a run counts for, or null.
 * @param {Record<string, any>} run a merged summary
 * @param {Array<Record<string, any>>} shoes
 * @param {Map<string, string>} chosen ride id -> shoeId ('none': no shoe)
 */
function shoeOf(run, shoes, chosen = new Map()) {
    for(const id of [run.id, ...(run.mergedIds ?? [])]) {
        const c = chosen.get(id);
        if(c === 'none') return null;
        if(c) return shoes.find((s) => s.id === c) ?? null;
    }
    return run.day ? defaultOn(shoes, run.day) : null;
}

/** the distance of a run in metres @param {Record<string, any>} run */
const metresOf = (run) => (num(run.distance) && run.distance > 0 ? run.distance : 0);

/**
 * Each shoe with its distance and warning ('near' from 80 %, 'retire' from
 * 100 % of its retire distance). Runs only, hidden ones left out.
 * @param {Array<Record<string, any>>} shoes
 * @param {Array<Record<string, any>>} runs merged summaries (history.summaries)
 * @param {Map<string, string>} chosen
 */
function shoeTotals(shoes, runs, chosen = new Map()) {
    /** @type {Map<string, {metres: number, runs: number}>} */
    const sum = new Map(shoes.map((s) => [s.id, {metres: 0, runs: 0}]));
    for(const r of runs) {
        if(r.hidden || !isRunSport(r.sport)) continue;
        const s = shoeOf(r, shoes, chosen);
        if(!s) continue;
        const t = /** @type {{metres: number, runs: number}} */ (sum.get(s.id));
        t.metres += metresOf(r);
        t.runs += 1;
    }
    return shoes.map((s) => {
        const t = sum.get(s.id) ?? {metres: 0, runs: 0};
        const metres = Math.round((num(s.startMeters) ? s.startMeters : 0) + t.metres);
        const limit = num(s.retireMeters) && s.retireMeters > 0 ? s.retireMeters : RETIRE_METERS;
        const share = metres / limit;
        return {shoe: s, metres, runs: t.runs, retireMeters: limit, share,
            warning: s.retiredAt ? null : share >= 1 ? 'retire' : share >= WARN_AT ? 'near' : null};
    });
}

export { RETIRE_METERS, WARN_AT, shoeProblem, newShoe, withDefault, retired, defaultOn, shoeOf, shoeTotals, dayBefore, closed };
