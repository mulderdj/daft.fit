// @ts-check
//
// <live-now>: at the top of Feed, the circle members riding live now: a map
// with the last point and the trail since this page opened, and a strip with
// speed or pace, power, heart rate, distance, time and how fresh the point is.
// A point older than 60 s greys out; a finished ride shows for 10 minutes.

import { xf } from '../functions.js';
import { t, onLocaleChange, getLocale } from '../i18n/index.js';
import { esc } from './training/format.js';
import { fmtDistance } from './circle-rides.js';
import { formatPace } from './pace-value.js';
import { liveBeacon, shareCircles } from '../daft-backend/index.js';
import { isLiveStale } from '../daft-protocol/live-beacon.js';
import './charts/route-map.js';

const REFRESH_MS = 15_000;

/** @param {number} s */
const fmtElapsed = (s) => {
    const h = Math.floor(s / 3600), m = Math.floor((s % 3600) / 60), sec = Math.floor(s % 60);
    return h ? `${h}:${String(m).padStart(2, '0')}:${String(sec).padStart(2, '0')}` : `${m}:${String(sec).padStart(2, '0')}`;
};

/** "2 min ago" @param {number} ms */
function ago(ms) {
    const f = new Intl.RelativeTimeFormat(getLocale(), {numeric: 'auto'});
    const s = Math.round(ms / 1000);
    return s < 60 ? f.format(-s, 'second') : f.format(-Math.round(s / 60), 'minute');
}

class LiveNow extends HTMLElement {
    connectedCallback() {
        this.abort = new AbortController();
        const signal = {signal: this.abort.signal};
        xf.sub('live:changed', (/** @type {string} */ what) => { if(what === 'following') this.render(); }, signal);
        xf.sub('circles:changed', () => this.render(), signal);
        this.offLocale = onLocaleChange(() => this.render());
        this.timer = setInterval(() => this.render(), REFRESH_MS);
        this.render();
    }

    disconnectedCallback() {
        this.abort?.abort();
        this.offLocale?.();
        clearInterval(this.timer);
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
        this.innerHTML = `
            <h2 class="live-now__title"><svg class="live-now__dot" width="16" height="16" aria-hidden="true"><use href="#icon-sensors"></use></svg> ${esc(t('beacon.liveNow'))}</h2>
            ${list.map((b, i) => {
                const p = b.point;
                const ended = p.status === 'ended';
                const stale = !ended && isLiveStale(p, now);
                const run = p.sport === 'running';
                const where = p.status === 'hidden' ? t('beacon.hiddenHere') : !p.pos && !b.trail.length ? t('beacon.indoor') : '';
                const cells = [
                    p.speed !== null ? (run ? `${formatPace(p.speed)} /km` : `${(p.speed * 3.6).toFixed(1)} km/h`) : '',
                    p.power !== null ? `${p.power} W` : '',
                    p.hr !== null ? `${p.hr} bpm` : '',
                    p.dist !== null ? fmtDistance(p.dist) : '',
                    p.elapsed !== null ? fmtElapsed(p.elapsed) : '',
                ].filter(Boolean);
                return `<article class="live-now__rider${stale ? ' live-now__rider--stale' : ''}${ended ? ' live-now__rider--ended' : ''}">
                    <p class="live-now__who"><b>${esc(this.nameOf(b.circle, b.rider))}</b> · ${esc(shareCircles.get(b.circle)?.name ?? '')}</p>
                    ${b.trail.length && !ended ? `<route-map class="live-now__map" data-live-map="${i}"></route-map>` : ''}
                    ${ended ? `<p class="live-now__note">${esc(t('beacon.finished'))}</p>` : where ? `<p class="live-now__note">${esc(where)}</p>` : ''}
                    ${!ended && cells.length ? `<p class="live-now__strip">${cells.map(c => `<span>${esc(c)}</span>`).join('')}</p>` : ''}
                    ${stale ? `<p class="live-now__fresh">${esc(t('beacon.lastUpdate', {ago: ago(now - p.t)}))}</p>` : ''}
                </article>`;
            }).join('')}`;
        for(const el of this.querySelectorAll('[data-live-map]')) {
            const b = list[Number(el.getAttribute('data-live-map'))];
            /** @type {any} */ (el).setTrack?.({points: b.trail.map(p => ({...p}))});
        }
    }
}

if(!customElements.get('live-now')) customElements.define('live-now', LiveNow);

export { LiveNow };
