// @ts-check
//
// Climbs in a ride, found from its altitude and distance, so each one can be
// analysed like an interval. Pure; samples as readRide gives them (1 s,
// `distance` in m, `altitude` in m, null = missing).
//
// 1. The altitude is resampled every STEP m of distance and smoothed over
//    SMOOTH m, so GPS and barometer noise don't make climbs of their own.
// 2. Rises are found from valley to summit with HYSTERESIS m of slack.
// 3. Rises separated by a short dip (at most DIP_MAX m, or DIP_SHARE of the
//    height gained before it) are one climb.
// 4. A flat run-in or run-out (less than EDGE_GRADE over EDGE m) is trimmed.
// 5. What's left is a climb when it is at least MIN_LENGTH m long, gains at
//    least MIN_GAIN m and averages at least MIN_GRADE.
//
// Category from length (m) × average gradient (%), as Strava and most
// head units score it: 4 from 8,000, 3 from 16,000, 2 from 32,000, 1 from
// 64,000, HC from 80,000; below that a climb has no category.
//

const STEP = 10;
const SMOOTH = 50;
const HYSTERESIS = 3;
const DIP_MAX = 10;
const DIP_SHARE = 0.25;
const EDGE = 50;
const EDGE_GRADE = 0.02;
const MIN_LENGTH = 500;
const MIN_GAIN = 25;
const MIN_GRADE = 0.03;
const GRADE_SPAN = 100;          // m: the maximum gradient is over this distance
/** @type {Array<[number, string]>} */
const CATEGORIES = [[80000, 'HC'], [64000, '1'], [32000, '2'], [16000, '3'], [8000, '4']];

const num = x => typeof x === 'number' && Number.isFinite(x);
const round = (x, d = 0) => (num(x) ? Math.round(x * 10 ** d) / 10 ** d : null);

function categoryOf(lengthM, gradePct) {
    const score = lengthM * gradePct;
    return CATEGORIES.find(([min]) => score >= min)?.[1] ?? null;
}

// the samples with both distance and altitude, distance never going back
function trackOf(samples) {
    const track = [];
    let last = -Infinity;
    samples.forEach((s, i) => {
        if(!num(s?.distance) || !num(s?.altitude) || s.distance < last) return;
        last = s.distance;
        track.push({i, d: s.distance, alt: s.altitude});
    });
    return track;
}

// altitude every STEP m by linear interpolation, then a centred moving mean
function profileOf(track) {
    const d0 = track[0].d, d1 = track[track.length - 1].d;
    const n = Math.floor((d1 - d0) / STEP) + 1;
    const raw = new Array(n);
    let j = 0;
    for(let k = 0; k < n; k++) {
        const d = d0 + k * STEP;
        while(j < track.length - 2 && track[j + 1].d < d) j++;
        const a = track[j], b = track[Math.min(j + 1, track.length - 1)];
        const f = b.d > a.d ? Math.min(1, Math.max(0, (d - a.d) / (b.d - a.d))) : 0;
        raw[k] = a.alt + (b.alt - a.alt) * f;
    }
    const half = Math.max(1, Math.round(SMOOTH / STEP / 2));
    const prefix = [0];
    for(const v of raw) prefix.push(prefix[prefix.length - 1] + v);
    const alt = raw.map((_, k) => {
        const lo = Math.max(0, k - half), hi = Math.min(n - 1, k + half);
        return (prefix[hi + 1] - prefix[lo]) / (hi - lo + 1);
    });
    return {d0, alt};
}

// valley → summit rises, each with HYSTERESIS m of slack on the way
function risesOf(alt) {
    const rises = [];
    let lo = 0, hi = 0, rising = false;
    for(let k = 1; k < alt.length; k++) {
        if(!rising) {
            if(alt[k] < alt[lo]) lo = k;
            else if(alt[k] - alt[lo] >= HYSTERESIS) { rising = true; hi = k; }
        } else if(alt[k] > alt[hi]) {
            hi = k;
        } else if(alt[hi] - alt[k] >= HYSTERESIS) {
            rises.push({from: lo, to: hi});
            rising = false;
            lo = k;
        }
    }
    if(rising) rises.push({from: lo, to: hi});
    return rises;
}

// rises separated by a short dip are one climb
function mergeRises(rises, alt) {
    const out = [];
    for(const r of rises) {
        const prev = out[out.length - 1];
        if(prev) {
            const gained = alt[prev.to] - alt[prev.from];
            const dip = alt[prev.to] - alt[r.from];
            if(dip <= Math.max(DIP_MAX, DIP_SHARE * gained) && alt[r.to] >= alt[prev.to]) {
                prev.to = r.to;
                continue;
            }
        }
        out.push({...r});
    }
    return out;
}

// a flat run-in or run-out isn't part of the climb
function trim(r, alt) {
    const span = Math.round(EDGE / STEP);
    const grade = (a, b) => (alt[b] - alt[a]) / ((b - a) * STEP);
    let {from, to} = r;
    while(to - from > span && grade(from, from + span) < EDGE_GRADE) from += 1;
    while(to - from > span && grade(to - span, to) < EDGE_GRADE) to -= 1;
    return {from, to};
}

function maxGradeOf(alt, from, to) {
    const span = Math.max(1, Math.round(GRADE_SPAN / STEP));
    if(to - from < span) return (alt[to] - alt[from]) / ((to - from) * STEP || 1);
    let best = -Infinity;
    for(let k = from; k + span <= to; k++) best = Math.max(best, (alt[k + span] - alt[k]) / (span * STEP));
    return best;
}

/**
 * @param {Array<{distance?: number | null, altitude?: number | null}>} samples
 * @returns {Array<{kind: 'climb', climb: number, start: number, end: number,
 *   length: number, gain: number, avgGrade: number, maxGrade: number,
 *   category: string | null, startAlt: number, topAlt: number, startDistance: number}>}
 *   start/end are sample indices (end exclusive), grades in %
 */
function detectClimbs(samples = []) {
    const track = trackOf(samples);
    if(track.length < 2 || track[track.length - 1].d - track[0].d < MIN_LENGTH) return [];
    const {d0, alt} = profileOf(track);
    const found = mergeRises(risesOf(alt), alt).map(r => trim(r, alt));
    // a profile point back to the first sample at or past it
    const sampleAt = d => {
        let lo = 0, hi = track.length - 1;
        while(lo < hi) {
            const mid = (lo + hi) >> 1;
            if(track[mid].d < d) lo = mid + 1; else hi = mid;
        }
        return track[lo].i;
    };
    const climbs = [];
    for(const {from, to} of found) {
        const length = (to - from) * STEP;
        const gain = alt[to] - alt[from];
        if(length < MIN_LENGTH || gain < MIN_GAIN || gain / length < MIN_GRADE) continue;
        const avgGrade = gain / length * 100;
        const start = sampleAt(d0 + from * STEP);
        const end = sampleAt(d0 + to * STEP) + 1;
        if(end - start < 2) continue;
        climbs.push({
            kind: 'climb', climb: climbs.length + 1, start, end,
            length: Math.round(length), gain: Math.round(gain),
            avgGrade: round(avgGrade, 1), maxGrade: round(maxGradeOf(alt, from, to) * 100, 1),
            category: categoryOf(length, avgGrade),
            startAlt: Math.round(alt[from]), topAlt: Math.round(alt[to]),
            startDistance: Math.round(d0 + from * STEP),
        });
    }
    return climbs;
}

/**
 * The gradient under every sample (a fraction, e.g. 0.05 = 5 %), from the
 * same smoothed profile as the climbs: over `span` m centred on the sample.
 * null where the ride has no distance and altitude there.
 *
 * @param {Array<{distance?: number | null, altitude?: number | null}>} samples
 * @param {number} [span]
 * @returns {Array<number | null>}
 */
function gradeAlong(samples = [], span = 50) {
    const out = new Array(samples.length).fill(null);
    const track = trackOf(samples);
    if(track.length < 2 || track[track.length - 1].d - track[0].d < span) return out;
    const {d0, alt} = profileOf(track);
    const half = Math.max(1, Math.round(span / STEP / 2));
    let last = null;
    samples.forEach((s, i) => {
        if(!num(s?.distance)) { out[i] = last; return; }
        const k = Math.round((s.distance - d0) / STEP);
        if(k < 0 || k >= alt.length) { out[i] = last; return; }
        const lo = Math.max(0, k - half), hi = Math.min(alt.length - 1, k + half);
        last = hi > lo ? (alt[hi] - alt[lo]) / ((hi - lo) * STEP) : 0;
        out[i] = last;
    });
    return out;
}

export { detectClimbs, gradeAlong, categoryOf, MIN_LENGTH, MIN_GAIN, MIN_GRADE };
