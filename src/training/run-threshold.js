// @ts-check
//
// The running threshold pace, estimated from the rider's runs: speed against
// average heart rate over the last DAYS days, a straight line through them,
// read at the running threshold heart rate. Grade-adjusted speed (gapSpeed,
// stored once a run's file was read) where known; otherwise the average
// speed of runs that are flat enough. It needs MIN_RUNS runs, a line that
// rises with heart rate and fits reasonably (r² ≥ MIN_R2), and a threshold
// heart rate no more than EXTRAPOLATE bpm above the hardest run.
//

import { paceComparable } from './sports.js';

const DAYS = 120;
const MIN_RUNS = 5;
const MIN_R2 = 0.3;
const MIN_SECONDS = 15 * 60;
const FLAT = 15;                    // m up per km
const EXTRAPOLATE = 12;             // bpm

const num = x => typeof x === 'number' && Number.isFinite(x);

/**
 * @param {Array<Record<string, any>>} summaries
 * @param {{lthr: number | null, today: string}} opts
 * @returns {{pace: number, speed: number, runs: number, r2: number} | null} pace in s/km
 */
function estimateThresholdPace(summaries = [], {lthr, today}) {
    if(!num(lthr) || lthr <= 0) return null;
    const from = Date.parse(today) - DAYS * 86400000;
    const pts = [];
    for(const s of summaries) {
        if(s.hidden || !/run/.test(String(s.sport ?? '')) || !paceComparable(s) || !(Date.parse(s.day) >= from)) continue;
        if(!(s.duration >= MIN_SECONDS) || !(s.avgHr > 0)) continue;
        let speed = num(s.gapSpeed) && s.gapSpeed > 0 ? s.gapSpeed : null;
        if(speed === null && s.distance > 0) {
            const gain = s.elevationGain;
            if(num(gain) && gain / (s.distance / 1000) > FLAT) continue;
            speed = s.distance / s.duration;
        }
        if(speed === null || speed < 1.5 || speed > 7) continue;
        pts.push([s.avgHr, speed]);
    }
    if(pts.length < MIN_RUNS) return null;
    const n = pts.length;
    const mx = pts.reduce((a, [x]) => a + x, 0) / n, my = pts.reduce((a, [, y]) => a + y, 0) / n;
    let sxx = 0, sxy = 0, syy = 0;
    for(const [x, y] of pts) { sxx += (x - mx) ** 2; sxy += (x - mx) * (y - my); syy += (y - my) ** 2; }
    if(!(sxx > 0) || !(syy > 0)) return null;
    const slope = sxy / sxx;
    const r2 = sxy ** 2 / (sxx * syy);
    if(slope <= 0 || r2 < MIN_R2) return null;
    if(lthr > Math.max(...pts.map(([x]) => x)) + EXTRAPOLATE) return null;
    const speed = my + slope * (lthr - mx);
    if(!(speed >= 2) || speed > 7) return null;
    return {pace: Math.round(1000 / speed), speed: Math.round(speed * 1000) / 1000, runs: n, r2: Math.round(r2 * 100) / 100};
}

/** "4:52" or "4.52" → 292 seconds per km; null when it isn't a pace */
function parsePace(text) {
    const m = String(text ?? '').trim().match(/^(\d{1,2})[:.,'](\d{1,2})$/);
    if(!m) return null;
    const sec = Number(m[1]) * 60 + Number(m[2]);
    return Number(m[2]) < 60 && sec >= 150 && sec <= 900 ? sec : null;
}

export { estimateThresholdPace, parsePace };
