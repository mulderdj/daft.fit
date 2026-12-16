// @ts-check
//
// Personal bests and how they progressed, for running and cycling, over a
// set of distances (fastest time) or durations (running: best pace, cycling:
// best power). Pure.
//
// A progression is the efforts that beat every earlier one, oldest first; an
// equal effort doesn't count (the earlier one keeps the best).
//

import { addDays } from './dates.js';
import { isCycling } from './merge.js';
import { paceComparable } from './sports.js';

const RUN_DISTANCES = [1000, 1609, 3000, 5000, 10000, 21097, 42195];
const RIDE_DISTANCES = [10000, 20000, 40000, 100000];
const RUN_DURATIONS = [300, 600, 1200, 1800, 3600];
const RIDE_DURATIONS = [5, 60, 300, 1200, 3600];

const isRun = (/** @type {Record<string, any>} */ s) => !s.hidden && /run/.test(String(s.sport ?? ''));

// what each sport and basis reads from a summary; lower is better for a time
const KINDS = {
    run: {
        distance: {keys: RUN_DISTANCES, lower: true, ok: s => isRun(s) && paceComparable(s), read: (s, k) => s.bestEfforts?.[k]},
        duration: {keys: RUN_DURATIONS, lower: false, ok: s => isRun(s) && paceComparable(s), read: (s, k) => s.bestPace?.[k]},
    },
    ride: {
        distance: {keys: RIDE_DISTANCES, lower: true, ok: s => !s.hidden && isCycling(s), read: (s, k) => s.bestEfforts?.[k]},
        duration: {keys: RIDE_DURATIONS, lower: false, ok: s => !s.hidden && isCycling(s), read: (s, k) => s.best?.[k]},
    },
};

/**
 * @param {Array<Record<string, any>>} summaries
 * @param {{sport?: 'run' | 'ride', basis?: 'distance' | 'duration', today?: string, days?: number | null}} [opts]
 * @returns {Array<{key: number, value: number, day: string, id: any, name: any, previous: number | null, progression: Array<{day: string, id: any, name: any, value: number}>}>}
 */
function personalBests(summaries = [], {sport = 'run', basis = 'distance', today, days = null} = {}) {
    const kind = KINDS[sport]?.[basis];
    if(!kind) return [];
    // days: only efforts of the last `days` days count, else all time
    const from = days && today ? addDays(today, -days) : null;
    const list = summaries
        .filter(s => s.day && (!today || s.day <= today) && (!from || s.day >= from) && kind.ok(s))
        .sort((a, b) => (a.day < b.day ? -1 : a.day > b.day ? 1 : String(a.id).localeCompare(String(b.id))));
    const out = [];
    for(const key of kind.keys) {
        const progression = [];
        for(const s of list) {
            const v = kind.read(s, key);
            if(!(Number.isFinite(v) && v > 0)) continue;
            const last = progression[progression.length - 1];
            if(!last || (kind.lower ? v < last.value : v > last.value)) progression.push({day: s.day, id: s.id, name: s.name ?? null, value: v});
        }
        const pb = progression[progression.length - 1];
        if(!pb) continue;
        out.push({key, value: pb.value, day: pb.day, id: pb.id, name: pb.name, previous: progression.length > 1 ? progression[progression.length - 2].value : null, progression});
    }
    return out;
}

export { personalBests, RUN_DISTANCES, RIDE_DISTANCES, RUN_DURATIONS, RIDE_DURATIONS };
