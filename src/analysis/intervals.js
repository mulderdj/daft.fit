// @ts-check
//
// A ride's intervals, from (in this order) the workout it followed, the
// file's laps (the pressed ones: run-intervals.js), or the power itself; a
// run's from its grade-adjusted pace instead of power.
//
//   interval = {start, end, kind: 'work'|'rest'|'lap', target?, planned?, rep?, lap?, paused?}
//   start/end: seconds on the ride's time line (samples[t]); end exclusive.
//   A planned rep the ride never reached has start = end = null.
//

import { pressedLaps, detectRunIntervals } from './run-intervals.js';

const WORK = 0.88;      // a step at or above 88 % FTP is work (tempo and up); detection uses the same
const SMOOTH = 30;      // s, rolling average for detection
const MIN_EFFORT = 30;  // s
const MERGE_GAP = 20;   // s

const inPause = (t, pauses) => pauses.some(p => t >= p.start && t < p.end);

// the workout's steps on the ride's time line: workout time stands still
// while the ride is paused (the app's workout clock does too)
const LAP_FIT = 0.25;    // laps match the workout when their lengths are within 25 % (median) of the intervals'

// which lap holds the workout's first interval (0: the workout started with the
// clock; 1–2: a free ride before it), or null when the laps aren't the workout's
function lapOffset(workout, laps, pauses) {
    const planned = (workout?.intervals ?? []).map(iv => iv.duration ?? 0);
    if(laps.length < 2 || planned.length < 2) return null;
    const pausedIn = (a, b) => pauses.reduce((n, p) => n + Math.max(0, Math.min(b, p.end) - Math.max(a, p.start)), 0);
    let best = null;
    for(let k = 0; k <= 2; k++) {
        const n = Math.min(laps.length - k, planned.length) - 1;      // the last lap may be cut short
        if(n < 2) continue;
        const diffs = [];
        for(let i = 0; i < n; i++) {
            const lap = laps[k + i], ridden = lap.end - lap.start - pausedIn(lap.start, lap.end);
            diffs.push(Math.abs(ridden - planned[i]) / Math.max(1, planned[i]));
        }
        diffs.sort((a, b) => a - b);
        const score = diffs[Math.floor(diffs.length / 2)];
        if(!best || score < best.score) best = {k, score};
    }
    return best && best.score <= LAP_FIT ? best.k : null;
}

const WATTS_FROM = 10;  // 10 and up is watts (.erg), below is relative to FTP
const toFrac = (p, ftp) => (p >= WATTS_FROM ? (ftp > 0 ? p / ftp : 0) : p);
const toWatts = (p, ftp) => Math.round(p >= WATTS_FROM ? p : p * ftp);
const pausedIn = (a, b, pauses = []) => pauses.reduce((n, p) => n + Math.max(0, Math.min(b, p.end) - Math.max(a, p.start)), 0);

// work or rest, per workout interval: work at tempo and up (WORK), or clearly
// above the workout's own level (its time-weighted median): the strides of an
// endurance ride, the efforts of a sweet-spot session
const ABOVE_LEVEL = 1.15;
const MIN_WORK = 0.55;  // never below this share of FTP (spin-ups in a recovery ride)
function workKinds(workout, ftp) {
    const avgs = (workout?.intervals ?? []).map(iv => {
        const duration = Math.max(0, Math.round(iv.duration ?? 0));
        const steps = (iv.steps?.length ? iv.steps : [{duration, power: iv.power}]);
        const stepTotal = Math.max(1, steps.reduce((a, s) => a + (s.duration ?? 0), 0));
        return {avg: steps.reduce((a, s) => a + toFrac(s.power ?? 0, ftp) * (s.duration ?? 0), 0) / stepTotal, duration};
    });
    const byPower = [...avgs].sort((a, b) => a.avg - b.avg);
    const total = byPower.reduce((a, x) => a + x.duration, 0);
    let seen = 0, level = 0;
    for(const x of byPower) { seen += x.duration; level = x.avg; if(seen >= total / 2) break; }
    return avgs.map(({avg}) => (avg >= WORK || (avg >= MIN_WORK && level > 0 && avg >= level * ABOVE_LEVEL) ? 'work' : 'rest'));
}

function intervalsFromSteps(workout, samples, {ftp = 0, pauses = [], laps = []} = {}) {
    const offset = lapOffset(workout, laps, pauses);
    if(offset !== null) return stepsOnLaps(workout, samples, {ftp, pauses, laps: laps.slice(offset)});
    const n = samples.length;
    const target = new Array(n).fill(null);
    const intervals = [];
    let t = 0, rep = 0, index = 0;
    const kinds = workKinds(workout, ftp);
    const advance = () => { while(t < n && inPause(t, pauses)) t++; };
    for(const iv of workout?.intervals ?? []) {
        const duration = Math.max(0, Math.round(iv.duration ?? 0));
        const steps = (iv.steps?.length ? iv.steps : [{duration, power: iv.power}]);
        const stepTotal = Math.max(1, steps.reduce((a, s) => a + (s.duration ?? 0), 0));
        const kind = kinds[index++];
        const watts = Math.round(steps.reduce((a, s) => a + (Number.isFinite(s.power) ? toWatts(s.power, ftp) : 0) * (s.duration ?? 0), 0) / stepTotal);
        advance();
        if(t >= n) {
            intervals.push({start: null, end: null, kind, target: watts, planned: duration, ...(kind === 'work' ? {rep: ++rep} : {})});
            continue;
        }
        const start = t;
        let done = 0, paused = 0;
        let stepIndex = 0, stepLeft = steps[0]?.duration ?? duration;
        while(done < duration && t < n) {
            if(inPause(t, pauses)) { t++; paused++; continue; }
            while(stepLeft <= 0 && stepIndex < steps.length - 1) stepLeft = steps[++stepIndex].duration ?? 0;
            const p = steps[stepIndex]?.power;
            target[t] = Number.isFinite(p) ? toWatts(p, ftp) : null;
            t++; done++; stepLeft--;
        }
        intervals.push({start, end: t, kind, target: watts, planned: duration, ...(paused ? {paused} : {}), ...(kind === 'work' ? {rep: ++rep} : {})});
    }
    return {intervals, target};
}

// each workout interval on its own lap (the app writes one per interval): a
// late start or a skipped step don't shift the rest
function stepsOnLaps(workout, samples, {ftp, pauses, laps}) {
    const n = samples.length;
    const target = new Array(n).fill(null);
    const intervals = [];
    let rep = 0;
    const kinds = workKinds(workout, ftp);
    workout.intervals.forEach((iv, i) => {
        const duration = Math.max(0, Math.round(iv.duration ?? 0));
        const steps = (iv.steps?.length ? iv.steps : [{duration, power: iv.power}]);
        const stepTotal = Math.max(1, steps.reduce((a, s) => a + (s.duration ?? 0), 0));
        const avg = steps.reduce((a, s) => a + toFrac(s.power ?? 0, ftp) * (s.duration ?? 0), 0) / stepTotal;
        const watts = Math.round(steps.reduce((a, s) => a + (Number.isFinite(s.power) ? toWatts(s.power, ftp) : 0) * (s.duration ?? 0), 0) / stepTotal);
        const kind = kinds[i];
        const extra = kind === 'work' ? {rep: ++rep} : {};
        const lap = laps[i];
        if(!lap || lap.start >= n) { intervals.push({start: null, end: null, kind, target: watts, planned: duration, ...extra}); return; }
        const start = lap.start, end = Math.min(lap.end, n);
        let paused = 0, stepIndex = 0, stepLeft = steps[0]?.duration ?? duration;
        for(let t = start; t < end; t++) {
            if(inPause(t, pauses)) { paused++; continue; }
            while(stepLeft <= 0 && stepIndex < steps.length - 1) stepLeft = steps[++stepIndex].duration ?? 0;
            const p = steps[stepIndex]?.power;
            target[t] = Number.isFinite(p) ? toWatts(p, ftp) : null;
            stepLeft--;
        }
        intervals.push({start, end, kind, target: Math.round(avg * ftp), planned: duration, ...(paused ? {paused} : {}), ...extra});
    });
    return {intervals, target};
}

function intervalsFromLaps(allLaps = [], pauses = [], samples = []) {
    const laps = pressedLaps(allLaps, samples);
    if(laps.length < 2) return [];
    return laps.map((l, i) => {
        const paused = pausedIn(l.start, l.end, pauses);
        return {start: l.start, end: l.end, kind: 'lap', lap: i + 1, ...(paused ? {paused} : {})};
    });
}

// efforts from power: a 30 s average at or above 88 % FTP for 30 s or more,
// efforts less than 20 s apart merged (never across a pause)
function detectIntervals(samples, ftp, pauses = []) {
    if(!(ftp > 0) || !samples.some(s => s.power > 0)) return [];
    const n = samples.length;
    const half = Math.floor(SMOOTH / 2);
    const on = new Array(n).fill(false);
    let sum = 0, count = 0;
    const q = [];
    for(let t = 0; t < n + half; t++) {
        if(t < n) {
            const p = inPause(t, pauses) ? null : samples[t].power;
            q.push(p);
            if(Number.isFinite(p)) { sum += p; count++; }
            if(q.length > SMOOTH) { const old = q.shift(); if(Number.isFinite(old)) { sum -= old; count--; } }
        } else if(q.length) {
            const old = q.shift();
            if(Number.isFinite(old)) { sum -= old; count--; }
        }
        const mid = t - half;
        if(mid >= 0 && mid < n && !inPause(mid, pauses) && count > 0) on[mid] = sum / count >= WORK * ftp;
    }
    const efforts = [];
    let s = null;
    for(let t = 0; t <= n; t++) {
        if(t < n && on[t]) { if(s === null) s = t; }
        else if(s !== null) { efforts.push({start: s, end: t}); s = null; }
    }
    const merged = [];
    for(const e of efforts) {
        const last = merged.at(-1);
        if(last && e.start - last.end < MERGE_GAP && pausedIn(last.end, e.start, pauses) === 0) last.end = e.end;
        else merged.push({...e});
    }
    return merged.filter(e => e.end - e.start >= MIN_EFFORT).map((e, i) => ({...e, kind: 'work', rep: i + 1}));
}

const MIN_GAP_REST = 10;     // s: shorter between two marked intervals is no recovery

// every km or mile as a lap, from the distance
function distanceSplits(samples, metres) {
    const out = [];
    let start = 0, next = metres;
    samples.forEach((s, i) => {
        if(Number.isFinite(s?.distance) && s.distance >= next) {
            out.push({start, end: i, kind: 'lap', lap: out.length + 1});
            start = i;
            while(s.distance >= next) next += metres;
        }
    });
    if(samples.length - start >= 30) out.push({start, end: samples.length, kind: 'lap', lap: out.length + 1});
    return out.length >= 2 ? out : [];
}

// the rider's own: work, numbered, with the recoveries between them
function markedIntervals(marked = []) {
    const out = [];
    const list = [...marked].filter(m => Number.isFinite(m.start) && Number.isFinite(m.end) && m.end > m.start).sort((a, b) => a.start - b.start);
    list.forEach((m, i) => {
        out.push({start: m.start, end: m.end, kind: 'work', rep: i + 1});
        const next = list[i + 1];
        if(next && next.start - m.end >= MIN_GAP_REST) out.push({start: m.end, end: next.start, kind: 'rest'});
    });
    return out;
}

function withPaused(list, pauses) {
    return list.map(iv => {
        if(iv.start === null || iv.start === undefined || iv.end === null || iv.end === undefined || iv.paused !== undefined) return iv;
        const paused = pausedIn(iv.start, iv.end, pauses);
        return paused ? {...iv, paused} : iv;
    });
}

// the rider's choice for this ride (history.js): how to find them, or their own
function chosenIntervals(choice, {laps, samples, pauses, ftp, gap}) {
    switch(choice.mode) {
    case 'none': return {source: 'none', intervals: [], target: null};
    case 'laps': {
        const all = laps.length >= 2 ? laps.map((l, i) => ({start: l.start, end: l.end, kind: 'lap', lap: i + 1})) : [];
        return {source: all.length ? 'laps' : 'none', intervals: withPaused(all, pauses), target: null};
    }
    case 'km': case 'mile': {
        const splits = distanceSplits(samples, choice.mode === 'km' ? 1000 : 1609.34);
        return {source: splits.length ? 'splits' : 'none', intervals: withPaused(splits, pauses), target: null};
    }
    case 'found': {
        const found = gap ? detectRunIntervals(gap, {pauses, hr: samples.map(s => s?.heartRate ?? null), speed: samples.map(s => s?.speed ?? null)}) : detectIntervals(samples, ftp, pauses);
        return {source: found.length ? (gap ? 'detected-pace' : 'detected') : 'none', intervals: withPaused(found, pauses), target: null};
    }
    case 'mine': {
        const marked = markedIntervals(choice.intervals);
        return {source: 'mine', intervals: withPaused(marked, pauses), target: null};
    }
    default: return null;
    }
}

// gap: a run's grade-adjusted speed per sample (its intervals come from pace, not power)
// choice: the rider's (history.js), else found as below
function pickIntervals({workout = null, laps = [], samples = [], pauses = [], ftp = 0, gap = null, choice = null} = {}) {
    const chosen = choice?.mode ? chosenIntervals(choice, {laps, samples, pauses, ftp, gap}) : null;
    // the workout's target stays on the chart, whichever intervals the rider chose
    if(chosen) return workout?.intervals?.length ? {...chosen, target: intervalsFromSteps(workout, samples, {ftp, pauses, laps}).target} : chosen;
    if(workout?.intervals?.length) {
        const {intervals, target} = intervalsFromSteps(workout, samples, {ftp, pauses, laps});
        return {source: 'workout', intervals, target};
    }
    const fromLaps = intervalsFromLaps(laps, pauses, samples);
    if(fromLaps.length) {
        // a run: a set found in the pace beats a few pressed laps around it (a lap
        // pressed at the start of the session, another at the end)
        if(gap) {
            const fromPace = withPaused(detectRunIntervals(gap, {pauses, hr: samples.map(s => s?.heartRate ?? null), speed: samples.map(s => s?.speed ?? null)}), pauses);
            const reps = fromPace.filter(iv => iv.kind === 'work').length;
            if(reps >= 3 && fromLaps.length < reps) return {source: 'detected-pace', intervals: fromPace, target: null};
        }
        return {source: 'laps', intervals: fromLaps, target: null};
    }
    if(gap) {
        const fromPace = withPaused(detectRunIntervals(gap, {pauses, hr: samples.map(s => s?.heartRate ?? null), speed: samples.map(s => s?.speed ?? null)}), pauses);
        return fromPace.length ? {source: 'detected-pace', intervals: fromPace, target: null} : {source: 'none', intervals: [], target: null};
    }
    const found = detectIntervals(samples, ftp, pauses);
    if(found.length) return {source: 'detected', intervals: found, target: null};
    return {source: 'none', intervals: [], target: null};
}

export { intervalsFromSteps, intervalsFromLaps, detectIntervals, pickIntervals, distanceSplits, markedIntervals, pausedIn, WORK };
