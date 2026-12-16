// @ts-check
//
// Personal bests, for the Personal bests card. Running over distances
// (fastest time, from a run's bestEfforts), cycling over durations (best
// power, from a ride's best): how runners and riders think of them, and the
// two that compare between activities (ride speed is wind, hills and drafting).
//
// Per distance or duration: the all-time best; the best of a period (the
// last `days` days); what it was before the period and how much the period
// improved on that; every activity's best in the period as % of the
// all-time best (100 = as good as ever; for a time the speed, so up is
// better for both); and the progression: the efforts that beat every
// earlier one, oldest first (an equal one keeps the earlier). Pure.
//

import { addDays } from './dates.js';
import { isCycling } from './merge.js';
import { paceComparable } from './sports.js';

const RUN_DISTANCES = [1000, 1609, 5000, 10000, 21097, 42195];
const RIDE_DURATIONS = [5, 60, 300, 1200, 3600, 7200];

const isRun = (/** @type {Record<string, any>} */ s) => !s.hidden && /run/.test(String(s.sport ?? ''));

// lower: a time (lower is better), else watts; trail and treadmill pace don't compare
const KINDS = {
    run: {keys: RUN_DISTANCES, lower: true, ok: s => isRun(s) && paceComparable(s), read: (s, k) => s.bestEfforts?.[k]},
    ride: {keys: RIDE_DURATIONS, lower: false, ok: s => !s.hidden && isCycling(s), read: (s, k) => s.best?.[k]},
};

/** @typedef {{value: number, day: string, id: any, name: any}} Effort */

/**
 * @param {Array<Record<string, any>>} summaries
 * @param {{sport?: 'run' | 'ride', today?: string, days?: number | null}} [opts] days: the period, else all time
 */
function pbOverview(summaries = [], {sport = 'run', today, days = null} = {}) {
    const kind = KINDS[sport] ?? KINDS.run;
    const from = days && today ? addDays(today, -(days - 1)) : null;
    const better = (/** @type {number} */ a, /** @type {number} */ b) => (kind.lower ? a < b : a > b);
    const list = summaries
        .filter(s => s.day && (!today || s.day <= today) && kind.ok(s))
        .sort((a, b) => (a.day < b.day ? -1 : a.day > b.day ? 1 : String(a.id).localeCompare(String(b.id))));

    const keys = kind.keys.map(key => {
        /** @type {Effort[]} */
        const progression = [];
        /** @type {Effort | null} */
        let period = null;
        /** @type {number | null} */
        let before = null;
        const inPeriod = [];
        for(const s of list) {
            const v = kind.read(s, key);
            if(!(Number.isFinite(v) && v > 0)) continue;
            const e = {value: v, day: s.day, id: s.id, name: s.name ?? null};
            const last = progression[progression.length - 1];
            if(!last || better(v, last.value)) progression.push(e);
            if(from && s.day < from) {
                if(before === null || better(v, before)) before = v;
            } else {
                inPeriod.push(v);
                if(!period || better(v, period.value)) period = e;
            }
        }
        const ever = progression[progression.length - 1] ?? null;
        const pct = (/** @type {number} */ v) => (kind.lower ? ever.value / v : v / ever.value) * 100;
        // all time: the previous best is what it was before
        if(!from && progression.length > 1) before = progression[progression.length - 2].value;
        const gain = period && before !== null && better(period.value, before) ? Math.abs(period.value - before) : null;
        return {
            key, ever, period, before, gain, progression,
            isNew: !!(from && ever && ever.day >= from),
            efforts: ever ? inPeriod.map(pct) : [],
            periodPct: ever && period ? pct(period.value) : null,
        };
    });

    const withBest = keys.filter(k => k.ever);
    const oldest = withBest.reduce((o, k) => (!o || k.ever.day < o.ever.day ? k : o), null);
    return {
        sport: kind === KINDS.ride ? 'ride' : 'run', lower: kind.lower, from, keys,
        newKeys: keys.filter(k => k.isNew).map(k => k.key),
        oldest: oldest?.key ?? null,
        any: withBest.length > 0,
    };
}

export { pbOverview, RUN_DISTANCES, RIDE_DURATIONS };
