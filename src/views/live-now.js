// @ts-check
//
// <live-now>: at the top of Feed, the circle members riding live now, as a
// grid a coach can watch: one tile per rider with the workout step and how
// well they hold its target (green, amber, red), power and heart rate with
// their zones, cadence, speed or pace, distance, climb, time and how fresh the
// point is. A tap opens the tile wide: the map with the trail since this page
// opened, and the last 10 minutes of power and heart rate. A point older than
// 60 s greys out; a finished ride shows for 10 minutes.

import { xf } from '../functions.js';
import { t, onLocaleChange, getLocale } from '../i18n/index.js';
import { esc } from './training/format.js';
import { fmtDistance } from './circle-rides.js';
import { formatPace } from './pace-value.js';
import { liveBeacon, shareCircles } from '../daft-backend/index.js';
import { isLiveStale } from '../daft-protocol/live-beacon.js';
import './charts/route-map.js';

const REFRESH_MS = 15_000;
const SPARK_W = 300, SPARK_H = 56;

/** @param {number} s */
const fmtTime = (s) => {
    const h = Math.floor(s / 3600), m = Math.floor((s % 3600) / 60), sec = Math.floor(s % 60);
    return h ? `${h}:${String(m).padStart(2, '0')}:${String(sec).padStart(2, '0')}` : `${m}:${String(sec).padStart(2, '0')}`;
};

/** "2 min ago" @param {number} ms */
function ago(ms) {
    const f = new Intl.RelativeTimeFormat(getLocale(), {numeric: 'auto'});
    const s = Math.round(ms / 1000);
    return s < 60 ? f.format(-s, 'second') : f.format(-Math.round(s / 60), 'minute');
}

/** @param {number | null} mps @param {boolean} run */
const fmtSpeed = (mps, run) => (mps === null ? '' : run ? `${formatPace(mps)} /km` : `${(mps * 3.6).toFixed(1)} km/h`);

/**
 * How well the rider holds the step's target: ok within 5 %, near within 10 %,
 * else off; null without a target to hold.
 * @param {import('../daft-protocol/live-beacon.js').LivePoint} p
 */
export function holdOf(p) {
    const tg = p.step?.target;
    if(!tg) return null;
    const pairs = /** @type {[number | null, number | null][]} */ ([[p.power, tg.power], [p.speed, tg.speed], [p.hr, tg.hr]]);
    const pair = pairs.find(([, want]) => want !== null);
    if(!pair || pair[0] === null || pair[1] === null) return null;
    const off = Math.abs(pair[0] / pair[1] - 1);
    return off <= 0.05 ? 'ok' : off <= 0.10 ? 'near' : 'off';
}

/** The step's target as words: "300 W", "4:30 /km", "90 rpm". @param {import('../daft-protocol/live-beacon.js').LiveStep} st @param {boolean} run */
function targetText(st, run) {
    const tg = st.target;
    if(tg.power !== null) return `${tg.power} W`;
    if(tg.speed !== null) return fmtSpeed(tg.speed, run);
    if(tg.hr !== null) return `${tg.hr} bpm`;
    if(tg.cadence !== null) return `${tg.cadence} ${run ? 'spm' : 'rpm'}`;
    return '';
}

/** A line of one series over the last 10 minutes. @param {{t: number, v: number | null}[]} pts @param {number} t0 @param {number} t1 */
function sparkPoints(pts, t0, t1) {
    const vs = pts.map(p => p.v).filter(v => v !== null);
    if(vs.length < 2) return '';
    const lo = Math.min(...vs), hi = Math.max(...vs), span = hi - lo || 1, w = t1 - t0 || 1;
    return pts.filter(p => p.v !== null)
        .map(p => `${(((p.t - t0) / w) * SPARK_W).toFixed(1)},${(SPARK_H - 4 - ((/** @type {number} */ (p.v) - lo) / span) * (SPARK_H - 8)).toFixed(1)}`)
        .join(' ');
}

class LiveNow extends HTMLElement {
    connectedCallback() {
        this.abort = new AbortController();
        const signal = {signal: this.abort.signal};
        /** @type {string | null} the tile opened wide */
        this.open = null;
        xf.sub('live:changed', (/** @type {string} */ what) => { if(what === 'following') this.render(); }, signal);
        xf.sub('circles:changed', () => this.render(), signal);
        this.offLocale = onLocaleChange(() => this.render());
        this.addEventListener('click', e => this.toggle(e), signal);
        this.addEventListener('keydown', e => { if(e.key === 'Enter' || e.key === ' ') this.toggle(e); }, signal);
        this.timer = setInterval(() => this.render(), REFRESH_MS);
        this.render();
    }

    disconnectedCallback() {
        this.abort?.abort();
        this.offLocale?.();
        clearInterval(this.timer);
    }

    /** @param {Event} e */
    toggle(e) {
        const tile = e.target instanceof Element ? e.target.closest('[data-beacon]') : null;
        if(!(tile instanceof HTMLElement) || (e.target instanceof Element && e.target.closest('route-map'))) return;
        e.preventDefault();
        const id = tile.dataset.beacon ?? null;
        this.open = this.open === id ? null : id;
        this.render();
        /** @type {HTMLElement | null} */ (this.querySelector(`[data-beacon="${id}"]`))?.focus();
    }

    /** @param {string} circle @param {string} rider */
    nameOf(circle, rider) {
        try {
            return shareCircles.memberNames(circle, {all: true}).find((/** @type {{pubkey: string}} */ m) => m.pubkey === rider)?.name || t('beacon.someone');
        } catch {
            return t('beacon.someone');
        }
    }

    render() {
        /** @type {ReturnType<typeof liveBeacon.liveIn>} */
        let list = [];
        try { list = liveBeacon.liveIn(); } catch { /* not started */ }
        this.hidden = list.length === 0;
        if(this.hidden) { this.replaceChildren(); return; }
        const now = Date.now();
        // riders before finished rides; a coach reads names in a steady order
        const sorted = [...list].sort((a, b) => Number(a.point.status === 'ended') - Number(b.point.status === 'ended')
            || this.nameOf(a.circle, a.rider).localeCompare(this.nameOf(b.circle, b.rider)));
        this.innerHTML = `
            <h2 class="live-now__title"><svg class="live-now__dot" width="16" height="16" aria-hidden="true"><use href="#icon-sensors"></use></svg> ${esc(t('beacon.liveNow'))}</h2>
            <div class="live-now__grid">${sorted.map(b => this.tile(b, now, new Set(list.map(x => x.circle)).size > 1)).join('')}</div>`;
        const wide = sorted.find(b => b.beacon === this.open);
        const map = this.querySelector('[data-live-map]');
        if(wide && map) /** @type {any} */ (map).setTrack?.({points: wide.trail.map(p => ({...p}))});
    }

    /** @param {ReturnType<typeof liveBeacon.liveIn>[number]} b @param {number} now @param {boolean} circles more than one circle: say which */
    tile(b, now, circles) {
        const p = b.point;
        const ended = p.status === 'ended';
        const stale = !ended && isLiveStale(p, now);
        const run = p.sport === 'running';
        const wide = this.open === b.beacon;
        const hold = ended ? null : holdOf(p);
        const where = p.status === 'hidden' ? t('beacon.hiddenHere') : !p.pos && !b.trail.length ? t(run ? 'beacon.indoorRun' : 'beacon.indoor') : '';
        const zone = (/** @type {number | null | undefined} */ z) => (z ? ` <span class="live-now__zone">Z${z}</span>` : '');
        const big = [
            p.power !== null ? `<span class="live-now__big">${p.power} W${zone(p.zones?.power)}</span>` : '',
            p.hr !== null ? `<span class="live-now__big">${p.hr} bpm${zone(p.zones?.hr)}</span>` : '',
        ].join('');
        const small = [
            p.cadence !== null ? `${p.cadence} ${run ? 'spm' : 'rpm'}` : '',
            fmtSpeed(p.speed, run),
            p.dist !== null ? fmtDistance(p.dist) : '',
            p.climb ? t('beacon.climb', {m: String(p.climb)}) : '',
            p.elapsed !== null ? fmtTime(p.elapsed) : '',
        ].filter(Boolean);
        const st = !ended ? p.step : null;
        const stepLine = st ? `<p class="live-now__step">${esc(t('beacon.step', {i: String(st.i), n: String(st.n)}))}${st.left !== null ? ` · ${esc(t('beacon.left', {time: fmtTime(st.left)}))}` : ''}${targetText(st, run) ? ` · <b>${esc(targetText(st, run))}</b>` : ''}</p>` : '';
        const t0 = now - 10 * 60_000;
        const spark = wide && !ended ? (() => {
            const pw = sparkPoints(b.history.map(h => ({t: h.t, v: h.power})), t0, now);
            const hr = sparkPoints(b.history.map(h => ({t: h.t, v: h.hr})), t0, now);
            return pw || hr ? `<svg class="live-now__spark" viewBox="0 0 ${SPARK_W} ${SPARK_H}" preserveAspectRatio="none" role="img" aria-label="${esc(t('beacon.last10'))}">
                ${pw ? `<polyline class="live-now__spark-power" points="${pw}" />` : ''}${hr ? `<polyline class="live-now__spark-hr" points="${hr}" />` : ''}</svg>
                <p class="live-now__legend">${pw ? `<span class="live-now__legend-power">${esc(t('beacon.sparkPower'))}</span>` : ''}${hr ? `<span class="live-now__legend-hr">${esc(t('beacon.sparkHr'))}</span>` : ''} <span>${esc(t('beacon.last10short'))}</span></p>` : '';
        })() : '';
        return `<article class="live-now__rider${stale ? ' live-now__rider--stale' : ''}${ended ? ' live-now__rider--ended' : ''}${hold ? ` live-now__rider--${hold}` : ''}${wide ? ' live-now__rider--wide' : ''}"
                data-beacon="${esc(b.beacon)}" role="button" tabindex="0" aria-expanded="${wide}">
            <p class="live-now__who"><b>${esc(this.nameOf(b.circle, b.rider))}</b>${circles ? ` <span class="live-now__circle">${esc(shareCircles.get(b.circle)?.name ?? '')}</span>` : ''}</p>
            ${ended ? `<p class="live-now__note">${esc(t('beacon.finished'))}</p>` : ''}
            ${stepLine}
            ${!ended && big ? `<p class="live-now__bigs">${big}</p>` : ''}
            ${!ended && small.length ? `<p class="live-now__strip">${small.map(c => `<span>${esc(c)}</span>`).join('')}</p>` : ''}
            ${!ended && where ? `<p class="live-now__note">${esc(where)}</p>` : ''}
            ${stale ? `<p class="live-now__fresh">${esc(t('beacon.lastUpdate', {ago: ago(now - p.t)}))}</p>` : ''}
            ${wide && !ended && b.trail.length ? '<route-map class="live-now__map" data-live-map></route-map>' : ''}
            ${spark}
        </article>`;
    }
}

if(!customElements.get('live-now')) customElements.define('live-now', LiveNow);

export { LiveNow };
