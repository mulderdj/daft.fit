// @ts-check
//
// <ride-thumb data-id="…" [data-athlete="…"]>: one small figure on a feed card, the ride's
// route map with a line of its power (else height profile, heart rate,
// speed) laid over its foot; without GPS the line alone.
// It reads the ride only once the card scrolls into view, two at a time,
// and remembers the preview for the session. Nothing to show: hidden.
//

import { rideSource } from '../analysis/ride-source.js';
import { ridePreviewAsync } from '../../workers/crypto-client.js';
import '../charts/route-map.js';import { t } from '../../i18n/index.js';


const cache = new Map();          // `${athlete ?? ''}:${id}` -> preview
const waiting = [];
let running = 0;
const MAX_RUNNING = 2;

const cacheKey = (id, athlete) => `${athlete ?? ''}:${id}`;

// read in a worker: a feed's thumbnails don't hold up the page
async function load(id, athlete) {
    const view = await rideSource.file(id);
    return view ? ridePreviewAsync(view) : null;
}

function next() {
    while(running < MAX_RUNNING && waiting.length) {
        const {id, athlete, key, done} = waiting.shift();
        running++;
        load(id, athlete)
            .then(p => { if(p) cache.set(key, p); done(p); })   // no file yet: it may come with a sync
            .catch(() => { done(null); })
            .finally(() => { running--; next(); });
    }
}

function preview(id, athlete = null) {
    const key = cacheKey(id, athlete);
    if(cache.has(key)) return Promise.resolve(cache.get(key));
    return new Promise(done => { waiting.push({id, athlete, key, done}); next(); });
}

const COLOR = {power: 'var(--chart-accent, var(--accent))', altitude: 'var(--chart-good, var(--good))', heartRate: 'var(--chart-hr, var(--hr, #e5484d))', speed: 'var(--chart-good, var(--good))'};
const LABEL = {power: 'ride.power', altitude: 'thumb.altitude', heartRate: 'analysis.heartRate', speed: 'ride.speed'};

function plotSvg(plot) {
    const v = plot.values;
    // the height profile from its lowest point, the rest from zero
    const lo = plot.key === 'altitude' ? Math.min(...v) : 0;
    const span = Math.max(1, Math.max(...v) - lo);
    const w = v.length - 1 || 1, h = 32;
    const pts = v.map((y, i) => `${i},${(h - ((y - lo) / span) * (h - 2)).toFixed(1)}`).join(' ');
    return `<svg class="rt-plot" viewBox="0 0 ${w} ${h}" preserveAspectRatio="none" role="img" aria-label="${t('thumb.over', {what: LABEL[plot.key] ? t(LABEL[plot.key]) : plot.key})}">
        <polygon points="0,${h} ${pts} ${w},${h}" fill="${COLOR[plot.key]}" fill-opacity="0.18"/>
        <polyline points="${pts}" fill="none" stroke="${COLOR[plot.key]}" stroke-width="1.5" vector-effect="non-scaling-stroke"/>
    </svg>`;
}

class RideThumb extends HTMLElement {
    connectedCallback() {
        const id = this.dataset.id;
        if(!id) { this.hidden = true; return; }
        const key = cacheKey(id, this.dataset.athlete || null);
        if(cache.has(key)) { this.show(cache.get(key)); return; }
        this.hidden = true;
        if(typeof IntersectionObserver !== 'function') { this.fetch(id); return; }
        this.io = new IntersectionObserver(entries => {
            if(!entries.some(e => e.isIntersecting)) return;
            this.io?.disconnect();
            this.fetch(id);
        }, {rootMargin: '200px'});
        // hidden elements never intersect: watch the card instead
        this.io.observe(this.parentElement ?? this);
    }
    disconnectedCallback() { this.io?.disconnect(); }
    async fetch(id) {
        const p = await preview(id, this.dataset.athlete || null);
        if(this.isConnected && this.dataset.id === id) this.show(p);
    }
    show(p) {
        if(!p) { this.hidden = true; return; }
        this.hidden = false;
        this.classList.toggle('rt--map', p.track.length > 0);
        this.innerHTML = `${p.track.length ? '<route-map class="rt-map" preview></route-map>' : ''}${p.plot ? plotSvg(p.plot) : ''}`;
        const map = /** @type {any} */ (this.querySelector('route-map'));
        // the line over the map's foot (feed.css: 38 %): the route fitted above it
        if(map && p.plot) map.fitBottom = 0.38;
        map?.setTrack({points: p.track});
    }
}

customElements.define('ride-thumb', RideThumb);

export { RideThumb };
