// @ts-check
//
// <ride-metric>: standalone live metric tile for Ride screens so riders can
// place multiple cards from the same category side-by-side (e.g. Current HR +
// Avg HR + Max HR, or Current Power + 3s Power + Lap Power + NP).
//

import { xf } from '../functions.js';
import { db } from '../db.js';
import { models } from '../models/models.js';
import { t } from '../i18n/index.js';
import { isRun } from '../activity-kind.js';
import { gapFactor } from '../analysis/run.js';
import { formatPace } from './pace-value.js';

const fmtInt = v => (Number.isFinite(v) && v > 0 ? String(Math.round(v)) : '--');
const fmtDec = (v, d = 1) => (Number.isFinite(v) && v > 0 ? v.toFixed(d) : '--');

const RIDE_METRICS = {
    'hr-avg':      {unit: 'bpm',  prop: 'db:heartRateAvg', read: () => db.heartRateAvg, fmt: fmtInt},
    'hr-lap':      {unit: 'bpm',  prop: 'db:heartRateLap', read: () => db.heartRateLap, fmt: fmtInt},
    'hr-max':      {unit: 'bpm',  prop: 'db:heartRateMax', read: () => db.heartRateMax, fmt: fmtInt},
    'power-3s':    {unit: 'W',    prop: 'db:power3s',      read: () => db.power3s,      fmt: fmtInt},
    'power-lap':   {unit: 'W',    prop: 'db:powerLap',     read: () => db.powerLap,     fmt: fmtInt},
    'power-np':    {unit: 'W',    analytics: s => s.np,                                 fmt: fmtInt},
    'power-max':   {unit: 'W',    analytics: s => s.maxPower,                           fmt: fmtInt},
    'power-wkg':   {unit: 'W/kg', custom: 'wkg'},
    'cadence-avg': {unit: 'rpm', runUnit: 'spm',  prop: 'db:cadenceAvg',   read: () => db.cadenceAvg,   fmt: fmtInt},
    'cadence-lap': {unit: 'rpm', runUnit: 'spm',  prop: 'db:cadenceLap',   read: () => db.cadenceLap,   fmt: fmtInt},
    'speed-avg':   {unit: 'km/h', custom: 'speedAvg'},
    'pace-avg':    {unit: '/km',  custom: 'pace', speed: () => ratio(db.distance, db.elapsed)},
    'pace-lap':    {unit: '/km',  custom: 'pace', speed: () => ratio(db.distance - lap.distance, db.elapsed - lap.elapsed)},
    'pace-gap':    {unit: '/km',  custom: 'pace', speed: () => gapSpeed(recent)},
    'route-left':  {unit: 'km',   custom: 'routeLeft'},
    'ascent':      {unit: 'm',    prop: 'db:ascent',       read: () => db.ascent,       fmt: v => (Number.isFinite(v) ? String(Math.round(Math.max(0, v))) : '--')},
    'route-climb': {unit: 'm',    custom: 'routeClimb'},
    'climb-left':  {unit: 'm',    custom: 'climbLeft'},
    'vam':         {unit: 'm/h',  custom: 'vam', window: 30},
    'vam-3s':      {unit: 'm/h',  custom: 'vam', window: 3},
    'partner-gap': {unit: '',     custom: 'partnerGap'},
    'tss':         {unit: '',     analytics: s => s.tss,                                fmt: fmtInt},
    'if':          {unit: '',     analytics: s => s.intensity,                          fmt: v => fmtDec(v, 2)},
    'kj':          {unit: 'kJ',   analytics: s => s.kj,                                 fmt: fmtInt},
};

const ratio = (/** @type {number} */ d, /** @type {number} */ s) => (d > 0 && s > 0 ? d / s : 0);

// where the lap began, and the last seconds run: kept here, as a tile may come on screen later
const lap = {distance: 0, elapsed: 0};
/** @type {Array<{t: number, d: number, alt: number}>} */
const recent = [];
const GAP_WINDOW = 20;

/**
 * Grade-adjusted speed (m/s) over these samples: the flat speed that costs as
 * much as this one on this slope (as on the run's own page, analysis/run.js).
 * @param {Array<{t: number, d: number, alt: number}>} samples
 */
function gapSpeed(samples) {
    const a = samples[0], b = samples[samples.length - 1];
    if(!a || !b || b.t - a.t < 5 || !(b.d > a.d)) return 0;
    const grade = Number.isFinite(a.alt) && Number.isFinite(b.alt) ? (b.alt - a.alt) / (b.d - a.d) : 0;
    return (b.d - a.d) / (b.t - a.t) * gapFactor(grade);
}

const markLap = () => { lap.distance = Number(db.distance) || 0; lap.elapsed = Number(db.elapsed) || 0; };
xf.sub('watch:lap', markLap);
xf.sub('workout:restore', markLap);
xf.sub('db:elapsed', (/** @type {number} */ s) => {
    if(!(s >= lap.elapsed)) { lap.distance = 0; lap.elapsed = 0; }       // a new activity
    const last = recent[recent.length - 1];
    if(last && s < last.t) recent.length = 0;
    if(!(s > 0) || (last && s === last.t)) return;
    recent.push({t: s, d: Number(db.distance) || 0, alt: Number(db.altitude)});
    while(recent[0].t < s - GAP_WINDOW) recent.shift();
});

class RideMetric extends HTMLElement {
    connectedCallback() {
        this.metric = this.dataset.metric || this.getAttribute('metric') || 'hr-avg';
        const def = RIDE_METRICS[this.metric];
        if(!def) return;

        this.classList.add('tile', 'rm-metric');
        const labelKey = this.metric === 'kj' ? 'tile.kj.label' : `tile.${this.metric}.name`;
        this.innerHTML = `
            <h2 class="tile__label" data-i18n="${labelKey}">${t(labelKey)}</h2>
            <div class="tile__value" data-rm-val>--</div>
            <span class="tile__unit" data-rm-unit>${def.unit}</span>`;
        this.$val = this.querySelector('[data-rm-val]');
        this.$unit = this.querySelector('[data-rm-unit]');

        this.abort?.abort();
        this.abort = new AbortController();
        const signal = {signal: this.abort.signal};

        if(def.runUnit) xf.sub('db:activityKind', k => { if(this.$unit) this.$unit.textContent = isRun(k) ? def.runUnit : def.unit; }, signal);
        if(def.prop) {
            this.setVal(def.fmt(def.read()));
            xf.sub(def.prop, v => this.setVal(def.fmt(v)), signal);
        } else if(def.analytics) {
            xf.sub('analytics:update', session => {
                const s = session?.summary?.();
                this.setVal(s ? def.fmt(def.analytics(s)) : '--');
            }, signal);
        } else if(def.custom === 'wkg') {
            const render = () => {
                const p = Number.isFinite(db.power1s) ? db.power1s : db.power;
                const w = db.weight > 0 ? db.weight : 75;
                this.setVal(Number.isFinite(p) && p > 0 ? (p / w).toFixed(2) : '--');
            };
            render();
            xf.sub('db:power1s', render, signal);
            xf.sub('db:weight', render, signal);
        } else if(def.custom === 'speedAvg') {
            const render = () => {
                const imperial = db.measurement === 'imperial';
                if(this.$unit) this.$unit.textContent = imperial ? 'mph' : 'km/h';
                const dist = Number(db.distance) || 0;
                const sec = Number(db.elapsed) || 0;
                if(!(dist > 0 && sec > 0)) { this.setVal('--'); return; }
                const mps = dist / sec;
                const val = imperial ? models.speed.mpsToMph(mps) : models.speed.mpsToKmh(mps);
                this.setVal(val.toFixed(1));
            };
            render();
            xf.sub('db:distance', render, signal);
            xf.sub('db:elapsed', render, signal);
            xf.sub('db:measurement', render, signal);
        } else if(def.custom === 'pace') {
            const render = () => {
                if(this.$unit) this.$unit.textContent = db.measurement === 'imperial' ? '/mi' : '/km';
                this.setVal(formatPace(def.speed(), db.measurement));
            };
            render();
            xf.sub('db:elapsed', render, signal);
            xf.sub('db:distance', render, signal);
            xf.sub('db:measurement', render, signal);
        } else if(def.custom === 'routeLeft') {
            // riding a route (src/course.js): the distance to its end
            let left = null;
            const render = () => {
                const imperial = db.measurement === 'imperial';
                if(this.$unit) this.$unit.textContent = imperial ? 'mi' : 'km';
                if(!Number.isFinite(left)) { this.setVal('--'); return; }
                const v = left / (imperial ? 1609.344 : 1000);
                this.setVal(v.toFixed(v < 10 ? 2 : 1));
            };
            render();
            xf.sub('course:progress', p => { left = p?.left; render(); }, signal);
            xf.sub('db:workout', () => { left = null; render(); }, signal);
            xf.sub('db:measurement', render, signal);        } else if(def.custom === 'routeClimb' || def.custom === 'climbLeft') {
            // riding a route (src/course.js): its climbing done out of all, or still to do
            let p = null;
            const render = () => {
                if(!p || !Number.isFinite(p.climbTotal)) { this.setVal('--'); return; }
                this.setVal(def.custom === 'climbLeft'
                    ? String(Math.round(Math.max(0, p.climbLeft)))
                    : `${Math.round(p.climb)} / ${Math.round(p.climbTotal)}`);
            };
            render();
            xf.sub('course:progress', v => { p = v; render(); }, signal);
            xf.sub('course:climb', total => { p = Number.isFinite(total) ? {climb: 0, climbTotal: total, climbLeft: total} : null; render(); }, signal);
        } else if(def.custom === 'vam') {
            // climbing speed: metres up an hour, over the last `window` seconds of the ride
            const samples = [];
            const render = () => {
                const now = samples[samples.length - 1];
                const then = samples.find(x => x.t >= now.t - def.window);
                if(!now || !then || now.t - then.t < Math.min(def.window, 3) * 0.66) { this.setVal('--'); return; }
                const vam = (now.alt - then.alt) / (now.t - then.t) * 3600;
                this.setVal(String(Math.round(Math.max(0, vam))));
            };
            this.setVal('--');
            xf.sub('db:elapsed', t => {
                const alt = Number(db.altitude);
                if(!Number.isFinite(t) || !Number.isFinite(alt)) return;
                if(samples.length && t < samples[samples.length - 1].t) samples.length = 0;   // a new ride
                if(samples.length && t === samples[samples.length - 1].t) samples[samples.length - 1].alt = alt;
                else samples.push({t, alt});
                while(samples.length && samples[0].t < t - def.window - 2) samples.shift();
                render();
            }, signal);
            xf.sub('watch:stopped', () => { samples.length = 0; this.setVal('--'); }, signal);
        } else if(def.custom === 'partnerGap') {
            // the virtual partner on a route (src/partner.js): seconds behind or ahead
            const render = p => {
                if(!p || !Number.isFinite(p.gap)) { this.setVal('--'); if(this.$unit) this.$unit.textContent = ''; return; }
                const s = Math.round(Math.abs(p.gap));
                this.setVal(s >= 60 ? `${Math.floor(s / 60)}:${String(s % 60).padStart(2, '0')}` : `${s} s`);
                if(this.$unit) this.$unit.textContent = s === 0 ? 'level' : (p.gap > 0 ? 'behind' : 'ahead');
                this.dataset.gap = s === 0 ? 'level' : (p.gap > 0 ? 'behind' : 'ahead');
            };
            render(null);
            xf.sub('partner:update', render, signal);
        }
    }

    disconnectedCallback() {
        this.abort?.abort();
    }

    setVal(text) {
        if(this.$val && this.$val.textContent !== text) this.$val.textContent = text;
    }
}

if(!customElements.get('ride-metric')) {
    customElements.define('ride-metric', RideMetric);
}

export { RideMetric, RIDE_METRICS, gapSpeed };
