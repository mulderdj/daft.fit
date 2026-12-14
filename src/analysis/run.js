// @ts-check
//
// One run, analysed: pace, grade-adjusted pace (GAP), normalized graded pace
// (NGP), running load (rTSS), splits per km, running dynamics and pace:HR
// decoupling. Pure; samples as readRide gives them (1 s, speed in m/s,
// distance and altitude in m, cadence in strides per minute as FIT stores
// it for running, null = missing).
//
// GAP: the energy cost of running on a gradient against the flat (Minetti
// et al. 2002, J Appl Physiol 93:1039), C(i) = 155.4i⁵ − 30.4i⁴ − 43.3i³ +
// 46.3i² + 19.5i + 3.6 J/kg/m, 3.6 on the flat. Uphill this holds well;
// downhill it promises more than runners get (braking, footing), so the
// gradient is held to −25 … +15 % and the downhill gain to at most 20 %.
// Altitude spikes (barometer or GPS) are taken out before the gradient is
// worked out: an altitude more than 8 m from the median of the 15 s around
// it becomes that median. A gradient beyond 45 % over 50 m is unknown (no
// correction): no runner runs that.
//
// NGP: a 30 s rolling GAP speed, averaged as the fourth-power mean (the way
// NP treats power), so surges and hills count for what they cost.
// rTSS = moving hours × (NGP ÷ threshold speed)² × 100.
//

import { gradeAlong } from './climbs.js';
import { despikeHampel, smoothScalarRTS } from './gps-kalman.js';

const MOVING = 0.5;                  // m/s: below this the runner stands
const SLOWEST = 1000 / (20 * 60);    // 20 min/km: slower than this isn't a pace to show
const ROLL = 30;
const KM = 1000;
const MILE = 1609.344;
const LAST_SPLIT_MIN = 100;
const DECOUPLING_MIN = 30 * 60;
// durations (s) for a run's best grade-adjusted speeds: the pace curve and critical speed
const RUN_DURATIONS = [15, 30, 60, 120, 180, 300, 420, 600, 720, 900, 1200, 1800, 2700, 3600, 5400, 7200];
// distances (m) for best efforts kept with a run
const EFFORT_DISTANCES = [400, 1000, 1609, 3000, 5000, 10000, 21097, 42195];
// a run's fields (bestGap, bestPace, bestRunPower, ...) worked out again when stored with an older version
// 3: Kalman + RTS smoothing on speed and altitude, 15 s / 30 s pace and power curves
const RUN_VERSION = 3;
const SPIKE_WINDOW = 15;   // s
const SPIKE_M = 8;         // m from the window's median
const GRADE_UNKNOWN = 0.45;
const STOP_BREAK = 10;     // s: a longer stop or a pause ends a best-effort window

const num = x => typeof x === 'number' && Number.isFinite(x);
const mean = xs => (xs.length ? xs.reduce((a, b) => a + b, 0) / xs.length : null);
const round = (x, d = 0) => (num(x) ? Math.round(x * 10 ** d) / 10 ** d : null);

const RUN_SPORTS = /run|walk|hike/;
/** @param {string | null | undefined} sport */
const isRunSport = sport => typeof sport === 'string' && /run/.test(sport.toLowerCase());
/** pace-based sports: runs, walks, hikes */
const isOnFoot = sport => typeof sport === 'string' && RUN_SPORTS.test(sport.toLowerCase());

/** @param {number} grade a fraction */
// uphill the correction stops growing at 15 %: steeper, runners hike, and
// Minetti's running cost overstates the effort (Strava's heart-rate-based
// model gives less credit there too)
const UP_MAX = 0.15;

function gapFactor(grade) {
    const i = Math.max(-0.25, Math.min(UP_MAX, num(grade) ? grade : 0));
    const cost = 155.4 * i ** 5 - 30.4 * i ** 4 - 43.3 * i ** 3 + 46.3 * i ** 2 + 19.5 * i + 3.6;
    return Math.max(0.8, cost / 3.6);
}

/** m/s → seconds per km (null when standing or crawling) */
function paceOf(speed) {
    return num(speed) && speed >= SLOWEST ? 1000 / speed : null;
}

/** seconds per km → "4:52" */
function fmtPace(secPerKm) {
    if(!num(secPerKm) || secPerKm <= 0) return '–';
    const t = Math.round(secPerKm);
    return `${Math.floor(t / 60)}:${String(t % 60).padStart(2, '0')}`;
}

// speed per sample: the file's, else from distance
function speedsOf(samples) {
    return samples.map((s, i) => {
        if(num(s.speed)) return s.speed;
        const prev = samples[i - 1];
        return prev && num(s.distance) && num(prev.distance) ? Math.max(0, s.distance - prev.distance) : null;
    });
}

// speed per sample: Hampel despike (strips 1-3 s GPS blips) followed by zero-phase
// Kalman + RTS smoother (never across pauses), with cadence=0 ZUPT when available
function steadySpeeds(samples, speed, pauses = []) {
    const isPaused = i => {
        const t = samples[i]?.t ?? i;
        return pauses.some(p => t >= p.start && t < p.end);
    };
    return smoothScalarRTS(speed, {
        paused: isPaused,
        cadence: samples.map(s => (num(s?.cadence) ? s.cadence : null)),
        hampel: true,
        hampelHalf: 3,
        hampelMinDelta: 0.6,
        hampelSigma: 3.5,
        processNoise: 0.25,
        measNoise: 0.35,
        rateDecayTau: 6,
        initRateVar: 0.5,
        minValue: 0,
        maxValue: 15,
        maxRate: 6,
    });
}

// altitude with spikes replaced by the median of the 15 s around them, then
// zero-phase Kalman + RTS smoothed (splitting cleanly at cliff re-anchors)
function despiked(samples) {
    const half = Math.floor(SPIKE_WINDOW / 2);
    let changed = false;
    const base = samples.map((s, i) => {
        if(!num(s?.altitude)) return s;
        const xs = [];
        for(let k = Math.max(0, i - half); k <= Math.min(samples.length - 1, i + half); k++) if(num(samples[k]?.altitude)) xs.push(samples[k].altitude);
        if(xs.length < 3) return s;
        xs.sort((x, y) => x - y);
        const m = xs[Math.floor(xs.length / 2)];
        if(Math.abs(s.altitude - m) <= SPIKE_M) return s;
        changed = true;
        return {...s, altitude: m};
    });
    const alts = base.map(s => (num(s?.altitude) ? s.altitude : null));
    const smoothed = smoothScalarRTS(alts, {
        hampel: false,
        processNoise: 0.04,
        measNoise: 1.2,
        rateDecayTau: 15,
        initRateVar: 0.25,
        gateReject: 4.5,
        gateHuber: 2.5,
        minValue: -500,
        maxValue: 9000,
        maxRate: 5,
    });
    const out = base.map((s, i) => {
        if(!num(smoothed[i]) || smoothed[i] === s.altitude) return s;
        changed = true;
        return {...s, altitude: smoothed[i]};
    });
    return changed ? out : samples;
}

// the moving seconds cut where the runner paused or stood for more than 10 s
function segmentsOf(samples, moving, paused) {
    const segments = [];
    let cur = [], still = 0;
    samples.forEach((s, i) => {
        if(paused(s.t ?? i)) { if(cur.length) segments.push(cur); cur = []; still = 0; return; }
        if(!moving[i]) { if(++still > STOP_BREAK && cur.length) { segments.push(cur); cur = []; } return; }
        still = 0;
        cur.push(i);
    });
    if(cur.length) segments.push(cur);
    return segments;
}

// the best of bestMeans over each segment
function bestOverSegments(segments, valOf, durations = RUN_DURATIONS) {
    const out = {};
    for(const seg of segments) {
        for(const [d, v] of Object.entries(bestMeans(seg.map(valOf), durations))) if(!(out[d] >= v)) out[d] = v;
    }
    return out;
}

function fourthPowerMean(values, window) {
    const rolled = [];
    let sum = 0;
    const q = [];
    for(const v of values) {
        q.push(v); sum += v;
        if(q.length > window) sum -= q.shift();
        if(q.length === window) rolled.push(sum / window);
    }
    if(!rolled.length) return mean(values);
    return (rolled.reduce((a, b) => a + b ** 4, 0) / rolled.length) ** 0.25;
}

/**
 * @param {Array<Record<string, any>>} samples
 * @param {{pauses?: Array<{start: number, end: number}>, thresholdSpeed?: number | null}} [opts]
 */
function analyseRun(samples = [], {pauses = [], thresholdSpeed = null} = {}) {
    const paused = t => pauses.some(p => t >= p.start && t < p.end);
    const speed = speedsOf(samples);
    const grade = gradeAlong(despiked(samples)).map(g => (num(g) && Math.abs(g) > GRADE_UNKNOWN ? null : g));
    // GAP from the watch's speed smoothed with Hampel + Kalman + RTS, not second
    // by second: a GPS blip on a steep climb, times the gradient, isn't a pace
    const steady = steadySpeeds(samples, speed, pauses);
    const gap = steady.map((v, i) => (num(v) ? v * gapFactor(grade[i] ?? 0) : null));
    const moving = samples.map((s, i) => !paused(s.t ?? i) && num(speed[i]) && speed[i] >= MOVING);
    const idx = samples.map((_, i) => i).filter(i => moving[i]);
    const movingSeconds = idx.length;
    if(movingSeconds < 60) return null;

    const first = samples.find(s => num(s.distance))?.distance ?? 0;
    const last = [...samples].reverse().find(s => num(s.distance))?.distance ?? 0;
    const distance = last - first > 0 ? last - first : idx.reduce((a, i) => a + speed[i], 0);
    const avgSpeed = distance / movingSeconds;
    const gapSpeeds = idx.map(i => gap[i]);
    const gapDistance = gapSpeeds.reduce((a, b) => a + b, 0);
    const gapSpeed = gapDistance / movingSeconds;
    const ngp = fourthPowerMean(gapSpeeds, ROLL);
    const intensity = num(thresholdSpeed) && thresholdSpeed > 0 ? ngp / thresholdSpeed : null;
    const rtss = intensity ? movingSeconds / 3600 * intensity ** 2 * 100 : null;

    // elevation from the smoothed profile: the gradient × distance per second
    let gain = 0, loss = 0;
    idx.forEach(i => { const up = (grade[i] ?? 0) * speed[i]; if(up > 0) gain += up; else loss -= up; });

    const pick = key => idx.map(i => samples[i][key]).filter(x => num(x) && x > 0);
    const hrs = pick('heartRate');
    const cadences = pick('cadence');
    const powers = pick('power');
    const segments = segmentsOf(samples, moving, paused);
    const hasPower = powers.length >= movingSeconds * 0.5;
    const rawPower = samples.map(s => (num(s?.power) && s.power > 0 ? s.power : null));
    const steadyPower = hasPower ? despikeHampel(rawPower, {
        paused: i => paused(samples[i]?.t ?? i),
        halfWindow: 3,
        minDelta: 60,
        thresholdSigma: 3.5,
    }) : [];
    const dynamics = {
        cadence: cadences.length ? round(mean(cadences) * 2) : null,               // steps per minute
        stepLength: pick('stepLength').length ? round(mean(pick('stepLength')) / 1000, 2) : null,   // mm → m
        stanceTime: pick('stanceTime').length ? round(mean(pick('stanceTime'))) : null,            // ms
        verticalOscillation: pick('verticalOscillation').length ? round(mean(pick('verticalOscillation')) / 10, 1) : null, // mm → cm
        verticalRatio: pick('verticalRatio').length ? round(mean(pick('verticalRatio')), 1) : null,  // %
        stanceBalance: pick('stanceTimeBalance').length ? round(mean(pick('stanceTimeBalance')), 1) : null, // % left
    };

    // pace:HR decoupling on a long run: GAP per heartbeat, second half against the first
    let decoupling = null;
    if(movingSeconds >= DECOUPLING_MIN && hrs.length >= movingSeconds * 0.8) {
        const half = Math.floor(idx.length / 2);
        const ef = part => {
            const pairs = part.filter(i => num(samples[i].heartRate) && samples[i].heartRate > 0);
            const hr = mean(pairs.map(i => samples[i].heartRate));
            return hr ? mean(pairs.map(i => gap[i])) / hr : null;
        };
        const a = ef(idx.slice(0, half)), b = ef(idx.slice(half));
        if(a && b) decoupling = round((a - b) / a * 100, 1);
    }

    return {
        movingSeconds, distance: Math.round(distance),
        avgSpeed, pace: paceOf(avgSpeed), gapSpeed, gapPace: paceOf(gapSpeed),
        ngp, ngpPace: paceOf(ngp),
        intensity: round(intensity, 2), rtss: round(rtss),
        gain: Math.round(gain), loss: Math.round(loss),
        avgHr: round(mean(hrs)), maxHr: hrs.length ? hrs.reduce((m, x) => (x > m ? x : m), hrs[0]) : null,
        avgPower: powers.length ? round(mean(powers)) : null,
        dynamics, decoupling,
        bestGap: bestOverSegments(segments, i => gap[i]),
        bestPace: bestOverSegments(segments, i => steady[i]),
        bestRunPower: hasPower ? bestOverSegments(segments, i => (num(steadyPower[i]) && steadyPower[i] > 0 ? steadyPower[i] : 0)) : {},
        splits: splitsOf(samples, {speed, gap, grade, moving}),
        mileSplits: splitsOf(samples, {speed, gap, grade, moving}, MILE),
        // the chart's lines break while paused or standing; `speed` keeps raw watch speed, `steadySpeed` carries KF+RTS speed
        series: {
            speed: speed.map((v, i) => (moving[i] ? v : null)),
            steadySpeed: steady.map((v, i) => (moving[i] ? v : null)),
            gap: gap.map((v, i) => (moving[i] ? v : null)),
            grade,
        },
    };
}

// every full km (or mile), and the last part when 100 m or more; pace stays in s/km
function splitsOf(samples, {speed, gap, grade, moving}, SPLIT = KM) {
    const splits = [];
    let start = samples.findIndex(s => num(s.distance));
    if(start < 0) return splits;
    let from = samples[start].distance;
    let acc = newSplit(start);
    for(let i = start; i < samples.length; i++) {
        const s = samples[i];
        if(moving[i]) {
            acc.seconds += 1;
            acc.gapDistance += gap[i] ?? 0;
            if(num(s.heartRate) && s.heartRate > 0) acc.hr.push(s.heartRate);
            if(num(s.cadence) && s.cadence > 0) acc.cad.push(s.cadence);
            if(num(s.power) && s.power > 0) acc.pow.push(s.power);
            const up = (grade[i] ?? 0) * (speed[i] ?? 0);
            if(up > 0) acc.gain += up; else acc.loss -= up;
        }
        // split marks at whole kilometres from the start, so overshoots don't add up
        while(num(s.distance) && s.distance - from >= SPLIT) {
            splits.push(closeSplit(acc, splits.length + 1, SPLIT, i + 1));
            from += SPLIT;
            acc = newSplit(i + 1);
        }
    }
    const lastDistance = [...samples].reverse().find(s => num(s.distance))?.distance ?? from;
    if(lastDistance - from >= LAST_SPLIT_MIN && acc.seconds > 0) splits.push(closeSplit(acc, splits.length + 1, lastDistance - from, samples.length));
    return splits;
}

// the best mean of `values` (moving GAP speeds, m/s) over each duration;
// {seconds: m/s}, durations longer than the run left out
function bestMeans(values = [], durations = RUN_DURATIONS) {
    const prefix = new Float64Array(values.length + 1);
    for(let i = 0; i < values.length; i++) prefix[i + 1] = prefix[i] + (num(values[i]) ? values[i] : 0);
    const out = {};
    for(const d of durations) {
        if(values.length < d) continue;
        let best = 0;
        for(let i = d; i <= values.length; i++) { const s = prefix[i] - prefix[i - d]; if(s > best) best = s; }
        if(best > 0) out[d] = round(best / d, 3);
    }
    return out;
}

function newSplit(start) {
    return {start, seconds: 0, gapDistance: 0, hr: [], cad: [], pow: [], gain: 0, loss: 0};
}

function closeSplit(a, n, metres, end) {
    return {
        n, start: a.start, end, distance: Math.round(metres), seconds: a.seconds,
        pace: a.seconds > 0 ? a.seconds / metres * 1000 : null,
        gapPace: a.gapDistance > 0 ? a.seconds / a.gapDistance * 1000 : null,
        avgHr: round(mean(a.hr)), cadence: a.cad.length ? round(mean(a.cad) * 2) : null,
        avgPower: a.pow.length ? round(mean(a.pow)) : null,
        gain: Math.round(a.gain), loss: Math.round(a.loss),
        grade: metres > 0 ? round((a.gain - a.loss) / metres * 100, 1) : null,   // % net, up positive
    };
}

/**
 * Fastest time over each distance within a run (moving time, from the
 * distance stream), e.g. {1000: 241, 5000: 1290}.
 *
 * @param {Array<Record<string, any>>} samples
 * @param {number[]} [distances]
 */
function bestEfforts(samples = [], distances = [1000, 5000, 10000, 21097]) {
    const pts = [];
    let lastD = -Infinity;
    samples.forEach((s, i) => {
        if(num(s.distance) && s.distance >= lastD) {
            lastD = s.distance;
            pts.push({t: s.t ?? i, d: s.distance, m: pts.length});
        }
    });
    const out = {};
    for(const want of distances) {
        if(!pts.length || pts[pts.length - 1].d - pts[0].d < want) continue;
        let best = Infinity, j = 0;
        for(let i = 0; i < pts.length; i++) {
            if(j < i) j = i;
            while(j < pts.length && pts[j].d - pts[i].d < want) j++;
            if(j >= pts.length) break;
            const dt = pts[j].m - pts[i].m;
            if(dt > 0) best = Math.min(best, dt);
        }
        if(Number.isFinite(best)) out[want] = best;
    }
    return out;
}

/**
 * An interval's or climb's pace (s/km) from the distance it covered, into its stats.
 * @param {any} iv @param {Array<Record<string, any>>} samples
 */
function withPace(iv, samples) {
    if(!iv?.stats || iv.start === null || iv.start === undefined) return;
    const at = (/** @type {number} */ i) => { for(let k = i; k >= 0; k--) if(Number.isFinite(samples[k]?.distance)) return samples[k].distance; return null; };
    const d0 = at(iv.start), d1 = at(Math.min(samples.length - 1, iv.end - 1));
    if(d0 !== null && d1 !== null && d1 > d0 && iv.stats.duration > 0) iv.stats.pace = iv.stats.duration / (d1 - d0) * 1000;
}

export { withPace, analyseRun, bestEfforts, bestMeans, gapFactor, paceOf, fmtPace, isRunSport, isOnFoot, RUN_DURATIONS, EFFORT_DISTANCES, RUN_VERSION };
