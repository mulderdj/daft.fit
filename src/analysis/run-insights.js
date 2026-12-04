// @ts-check
//
// One run, looked at more closely (the run page's extra cards):
//
//   runPaceCurve      the run's best grade-adjusted speed from 30 s to 2 h,
//                     against the best of the 90 days before it
//   dynamicsByGrade   cadence, step length, ground contact and vertical ratio
//                     by gradient (steep down … steep up), first half vs second
//   thirds            the first third against the last: pace per heartbeat,
//                     heart rate, and the dynamics (form fading late in the run)
//
// Pure. run: analyseRun's (series.gap, series.grade per sample); samples as readRide gives them.
//

import { bestMeans, RUN_DURATIONS } from './run.js';

const SHORT = [30];      // shorter than 30 s, a watch's GPS speed is too noisy to be a best
const CURVE = [...SHORT, ...RUN_DURATIONS];
const num = x => typeof x === 'number' && Number.isFinite(x);
const mean = xs => (xs.length ? xs.reduce((a, b) => a + b, 0) / xs.length : null);
const round = (x, d = 0) => (num(x) ? Math.round(x * 10 ** d) / 10 ** d : null);
const inPause = (t, pauses) => pauses.some(p => t >= p.start && t < p.end);
const addDays = (day, n) => { const d = new Date(`${day}T00:00:00Z`); d.setUTCDate(d.getUTCDate() + n); return d.toISOString().slice(0, 10); };

// moving samples: not paused, with a speed a runner moves at
function movingIndex(samples, run, pauses) {
    const gap = run?.series?.gap ?? [];
    const out = [];
    samples.forEach((s, i) => { if(!inPause(s.t ?? i, pauses) && num(gap[i]) && gap[i] >= 0.5) out.push(i); });
    return out;
}

/**
 * @returns {{durations: number[], run: Array<number|null>, before: Array<{speed: number, day: string, name: string|null}|null>}}
 */
function runPaceCurve(run, samples = [], {summaries = [], day = null, id = null, pauses = []} = {}) {
    const gap = run?.series?.gap ?? [];
    const idx = movingIndex(samples, run, pauses);
    const best = bestMeans(idx.map(i => gap[i]), CURVE);
    const from = day ? addDays(day, -90) : null;
    const before = CURVE.map(d => {
        let top = null;
        for(const s of summaries) {
            if(s.id === id || s.hidden || !/run/.test(String(s.sport ?? '')) || !day || !(s.day < day) || s.day < from) continue;
            const v = s.bestGap?.[d];
            if(num(v) && (!top || v > top.speed)) top = {speed: v, day: s.day, name: s.name ?? null};
        }
        return top;
    });
    // a best over a longer time is a best over every shorter time too (as on the
    // power curve): a fast–walk–fast stretch can average more over 3 min than
    // any 2 min of it, which a curve shouldn't show as a dip
    const mine = CURVE.map(d => best[d] ?? null);
    for(let i = CURVE.length - 2; i >= 0; i--) {
        if(num(mine[i + 1]) && (!num(mine[i]) || mine[i + 1] > mine[i])) mine[i] = mine[i + 1];
        if(before[i + 1] && (!before[i] || before[i + 1].speed > before[i].speed)) before[i] = before[i + 1];
    }
    return {durations: CURVE, run: mine, before};
}

const GRADES = [
    {key: 'steep-down', label: 'Steep down', test: g => g < -0.06},
    {key: 'down', label: 'Down', test: g => g >= -0.06 && g < -0.02},
    {key: 'flat', label: 'Flat', test: g => g >= -0.02 && g <= 0.02},
    {key: 'up', label: 'Up', test: g => g > 0.02 && g <= 0.06},
    {key: 'steep-up', label: 'Steep up', test: g => g > 0.06},
];

// the dynamics of one sample, in the units runners read them
const METRICS = {
    cadence:       {label: 'Cadence', unit: 'spm', digits: 0, of: s => (num(s.cadence) && s.cadence > 0 ? s.cadence * 2 : null)},
    stepLength:    {label: 'Step length', unit: 'm', digits: 2, of: s => (num(s.stepLength) && s.stepLength > 0 ? s.stepLength / 1000 : null)},
    stanceTime:    {label: 'Ground contact', unit: 'ms', digits: 0, of: s => (num(s.stanceTime) && s.stanceTime > 0 ? s.stanceTime : null)},
    verticalRatio: {label: 'Vertical ratio', unit: '%', digits: 1, of: s => (num(s.verticalRatio) && s.verticalRatio > 0 ? s.verticalRatio : null)},
};

const MIN_SECONDS = 30;     // a gradient band needs half a minute of running to count

/**
 * Per gradient band, each metric's mean in the first and the second half
 * (null where there are fewer than 30 s of it), and the seconds in the band.
 */
function dynamicsByGrade(samples = [], run, {pauses = []} = {}) {
    const grade = run?.series?.grade ?? [];
    const idx = movingIndex(samples, run, pauses);
    const half = idx[Math.floor(idx.length / 2)] ?? 0;
    const has = Object.fromEntries(Object.keys(METRICS).map(k => [k, idx.some(i => METRICS[k].of(samples[i]) !== null)]));
    const bands = GRADES.map(g => {
        const inBand = idx.filter(i => num(grade[i]) && g.test(grade[i]));
        const parts = [inBand.filter(i => i < half), inBand.filter(i => i >= half)];
        const values = Object.fromEntries(Object.entries(METRICS).map(([k, m]) => [k, parts.map(p => {
            const xs = p.map(i => m.of(samples[i])).filter(num);
            return xs.length >= MIN_SECONDS ? round(mean(xs), m.digits + 1) : null;
        })]));
        return {key: g.key, label: g.label, seconds: inBand.length, values};
    });
    return {bands, has};
}

/**
 * The first and the last third of the moving time: GAP (m/s), heart rate,
 * metres a minute per beat, and the dynamics; change in % (last vs first).
 */
function thirds(samples = [], run, {pauses = []} = {}) {
    const gap = run?.series?.gap ?? [];
    const idx = movingIndex(samples, run, pauses);
    if(idx.length < 15 * 60) return null;
    const n = Math.floor(idx.length / 3);
    const parts = [idx.slice(0, n), idx.slice(idx.length - n)];
    const of = (part, f) => { const xs = part.map(f).filter(num); return xs.length >= n * 0.5 ? mean(xs) : null; };
    const rows = [
        {key: 'gap', label: 'Pace (GAP)', unit: '/km', better: 'up', values: parts.map(p => of(p, i => gap[i]))},
        {key: 'hr', label: 'Heart rate', unit: 'bpm', better: 'down', values: parts.map(p => of(p, i => (samples[i].heartRate > 0 ? samples[i].heartRate : null)))},
    ];
    const ef = rows[0].values.map((v, k) => (num(v) && num(rows[1].values[k]) ? v * 60 / rows[1].values[k] : null));
    rows.push({key: 'ef', label: 'Pace per beat', unit: 'm/min per bpm', better: 'up', values: ef});
    for(const [key, m] of Object.entries(METRICS)) {
        rows.push({key, label: m.label, unit: m.unit, better: key === 'stanceTime' || key === 'verticalRatio' ? 'down' : 'up',
            values: parts.map(p => of(p, i => m.of(samples[i])))});
    }
    return rows.filter(r => r.values.every(num)).map(r => ({...r, change: round((r.values[1] - r.values[0]) / r.values[0] * 100, 1)}));
}

export { runPaceCurve, dynamicsByGrade, thirds, GRADES, METRICS, CURVE };
