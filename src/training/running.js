// @ts-check
//
// Running over time: kilometres, hours and runs per week, and the fastest
// times over 1 km, 5 km, 10 km and the half marathon (from runs whose file
// was read: bestEfforts, see history.js). Pure.
//

import { addDays, weekStart } from './dates.js';
import { paceComparable } from './sports.js';

const isRun = s => !s.hidden && /run/.test(String(s.sport ?? ''));
const DISTANCES = [[1000, '1 km'], [5000, '5 km'], [10000, '10 km'], [21097, 'Half marathon']];

/**
 * @param {Array<Record<string, any>>} summaries
 * @param {string} today
 * @param {number} [weeks]
 */
function weeklyRunning(summaries = [], today, weeks = 52) {
    const last = weekStart(today);
    const out = Array.from({length: weeks}, (_, i) => ({week: addDays(last, -7 * (weeks - 1 - i)), km: 0, hours: 0, runs: 0, climb: 0}));
    const byWeek = new Map(out.map(w => [w.week, w]));
    for(const s of summaries) {
        if(!isRun(s) || !s.day) continue;
        const w = byWeek.get(weekStart(s.day));
        if(!w) continue;
        w.km += (Number(s.distance) || 0) / 1000;
        w.hours += (Number(s.duration) || 0) / 3600;
        w.climb += Number(s.elevationGain) || 0;
        w.runs += 1;
    }
    for(const w of out) { w.km = Math.round(w.km * 10) / 10; w.hours = Math.round(w.hours * 100) / 100; w.climb = Math.round(w.climb); }
    return out;
}

/**
 * The fastest time over each distance, in the last `days` days and ever.
 *
 * @param {Array<Record<string, any>>} summaries
 * @param {{today: string, days?: number}} opts
 */
function bestRuns(summaries = [], {today, days = 90}) {
    const from = addDays(today, -days);
    return DISTANCES.map(([metres, label]) => {
        let recent = null, ever = null;
        for(const s of summaries) {
            // road and track runs only: trail, treadmill and virtual pace don't compare
            const t = isRun(s) && paceComparable(s) ? s.bestEfforts?.[metres] : null;
            if(!(t > 0)) continue;
            const entry = {seconds: t, day: s.day, id: s.id, name: s.name};
            if(!ever || t < ever.seconds) ever = entry;
            if(s.day >= from && (!recent || t < recent.seconds)) recent = entry;
        }
        return {metres, label, recent, ever};
    }).filter(b => b.ever);
}

export { weeklyRunning, bestRuns };
