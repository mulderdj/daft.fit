// @ts-check
//
// The virtual partner on a route (src/course.js): your best earlier ride of
// the same route, or someone at a steady speed. Each ride of a route is kept
// as its time at every 50 m (per rider, in localStorage); the best ones stay.
//
//   partner:update  {distance, gap, lat, lon, kind} while riding, null when not
//                   gap: seconds you are behind the partner (negative: ahead)
//   partner:result  {time, best, previous} when you finish the route
//
// Settings (per rider): partner:mode 'best' | 'steady' | 'off' (best falls
// back to steady while a route has no ride yet), partner:speed in km/h.
//

import { xf } from './functions.js';
import { db } from './db.js';
import { riders } from './riders.js';
import { indexAt, positionAt } from './course.js';

const STEP = 50;            // metres between kept times
const KEEP = 3;             // best rides kept per route
const MODES = ['best', 'steady', 'off'];
const DEFAULT_SPEED = 25;   // km/h

function read(key, fallback) {
    try { const v = localStorage.getItem(riders.key(key)); return v === null ? fallback : JSON.parse(v); } catch(e) { return fallback; }
}
function write(key, value) {
    try { localStorage.setItem(riders.key(key), JSON.stringify(value)); } catch(e) { /* full: not kept */ }
}

const settings = {
    get mode() { const m = read('partner:mode', 'best'); return MODES.includes(m) ? m : 'best'; },
    set mode(m) { if(MODES.includes(m)) { write('partner:mode', m); xf.dispatch('partner:settings', settings.get()); } },
    get speed() { const v = Number(read('partner:speed', DEFAULT_SPEED)); return v >= 5 && v <= 80 ? v : DEFAULT_SPEED; },
    set speed(v) { const n = Number(v); if(n >= 5 && n <= 80) { write('partner:speed', n); xf.dispatch('partner:settings', settings.get()); } },
    get() { return {mode: settings.mode, speed: settings.speed}; },
};

/** a route by its name and length: loading the same file again finds its rides */
function routeKey(workout) {
    if(!(Array.isArray(workout?.points) && workout.points.length > 1)) return null;
    return `${workout.meta?.name ?? 'Route'}|${Math.round(workout.meta?.distance ?? 0)}`;
}

const allAttempts = () => read('partner:routes', {}) ?? {};
const attemptsOf = key => (key ? allAttempts()[key] ?? [] : []);

function saveAttempt(key, attempt) {
    const all = allAttempts();
    all[key] = [...(all[key] ?? []), attempt].sort((a, b) => a.time - b.time).slice(0, KEEP);
    write('partner:routes', all);
}

/**
 * A partner from a ride's times every STEP metres (the last one at the end).
 * @param {{time: number, splits: number[]}} best
 * @param {number} total route length
 */
function fromSplits(best, total) {
    const t = best.splits;
    const dAt = i => Math.min(i * STEP, total);
    return {
        kind: 'best',
        time: best.time,
        timeAt(d) {
            if(d >= total) return best.time;
            const i = Math.floor(d / STEP);
            if(i + 1 >= t.length) return best.time;
            const a = dAt(i), b = dAt(i + 1);
            return t[i] + (t[i + 1] - t[i]) * (b > a ? (d - a) / (b - a) : 0);
        },
        distanceAt(time) {
            if(time >= best.time) return total;
            let i = 0;
            while(i + 1 < t.length && t[i + 1] <= time) i++;
            if(i + 1 >= t.length) return total;
            const span = t[i + 1] - t[i];
            return Math.min(total, dAt(i) + (dAt(i + 1) - dAt(i)) * (span > 0 ? (time - t[i]) / span : 0));
        },
    };
}

/** @param {number} kmh @param {number} total */
function steady(kmh, total) {
    const v = kmh / 3.6;
    return {
        kind: 'steady',
        time: total / v,
        timeAt: d => Math.min(d, total) / v,
        distanceAt: time => Math.min(total, Math.max(0, time) * v),
    };
}

function choose(key, total, {mode, speed}) {
    if(mode === 'off' || !(total > 0)) return null;
    const best = mode === 'best' ? attemptsOf(key)[0] : null;
    return best ? fromSplits(best, total) : steady(speed, total);
}

function createPartner() {
    const abort = new AbortController();
    const signal = {signal: abort.signal};
    let route = null, key = null, total = 0;
    let partner = null;
    let riding = false, done = false;
    let mine = 0;                 // my distance along the route
    let splits = [], nextMark = STEP;

    function reset() {
        riding = false; done = false; partner = null; mine = 0; splits = []; nextMark = STEP;
        xf.dispatch('partner:update', null);
    }

    function onWorkout(w) {
        route = Array.isArray(w?.points) && w.points.length > 1 ? w : null;
        key = routeKey(route);
        total = route?.meta?.distance ?? 0;
        reset();
    }

    function onStart() {
        if(!route || riding) return;
        reset();
        riding = true;
        splits = [0];
        partner = choose(key, total, settings.get());
        tell(Number(db.elapsed) || 0);
    }

    function tell(t) {
        if(!riding || !partner) return;
        const d = partner.distanceAt(t);
        const pts = route.points;
        const pos = positionAt(pts, d, indexAt(pts, d));
        const gap = mine > 0 ? t - partner.timeAt(mine) : 0;
        xf.dispatch('partner:update', {distance: d, gap, lat: pos.position_lat, lon: pos.position_long, kind: partner.kind});
    }

    function onProgress(p) {
        if(!riding || done || !Number.isFinite(p?.distance)) return;
        mine = p.distance;
        const t = Number(db.elapsed) || 0;
        while(mine >= nextMark && nextMark < total) { splits.push(t); nextMark += STEP; }
    }

    function onFinished() {
        if(!riding || done || !key) return;
        done = true;
        mine = total;
        const time = Number(db.elapsed) || 0;
        if(!(time > 0)) return;
        const previous = attemptsOf(key)[0]?.time ?? null;
        saveAttempt(key, {date: Date.now(), time, splits: [...splits, time]});
        xf.dispatch('partner:result', {time, best: previous === null || time < previous, previous});
    }

    xf.sub('db:workout', onWorkout, signal);
    xf.sub('ui:watchStart', onStart, signal);
    xf.sub('course:progress', onProgress, signal);
    xf.sub('course:finished', onFinished, signal);
    xf.sub('db:elapsed', t => tell(Number(t) || 0), signal);
    xf.sub('watch:stopped', reset, signal);
    xf.sub('partner:settings', () => { if(riding && !done) partner = choose(key, total, settings.get()); }, signal);

    return Object.freeze({stop: () => abort.abort()});
}

const partner = createPartner();

// the time of a finished route, told once
xf.sub('partner:result', r => {
    if(!r) return;
    const clock = s => { const total = Math.max(0, Math.round(s)), m = Math.floor(total / 60), x = total % 60; return `${m}:${String(x).padStart(2, '0')}`; };
    const diff = r.previous === null ? '' : ` (${clock(Math.abs(r.time - r.previous))} ${r.time < r.previous ? 'faster than' : 'slower than'} your best)`;
    xf.dispatch('ui:toast', `Route done in ${clock(r.time)}${diff}`);
});

export { partner, createPartner, settings as partnerSettings, routeKey, fromSplits, steady, STEP };
