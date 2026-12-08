// @ts-check
//
// <circle-ride>: a ride someone shared in a circle, read-only, on the ride
// page (#ride=circle:…). Its figures show at once; with a file, the file is
// fetched from the rider's own file servers and opened here: its curves and
// its route, as far as they were shared. No zones or W′: those would be
// worked out with this rider's FTP, not the other's.
//

import { xf } from '../../functions.js';
import { shareCircles } from '../../daft-backend/index.js';
import { readRide } from '../../training/fit-records.js';
import { analyseRun, isRunSport } from '../../analysis/run.js';
import { t, onLocaleChange } from '../../i18n/index.js';
import { esc, sportLabel } from '../training/format.js';
import { findCircleRide, fmtDate, imperial, whoOf, circleOf, statsOf } from '../circle-rides.js';
import { placeRiderMenu } from '../rider-pill.js';
import './ride-chart.js';
import '../charts/route-map.js';

/** @param {any} s */
const hasFix = (s) => Number.isFinite(s.lat) && Number.isFinite(s.lon);

class CircleRidePage extends HTMLElement {
    /** @type {string} */
    rideId = '';
    /** @type {import('../circle-rides.js').CircleRide | null} */
    ride = null;
    /** @type {'none' | 'loading' | 'failed' | 'ready'} */
    state = 'none';
    /** @type {any} */
    file = null;

    connectedCallback() {
        this.abort = new AbortController();
        const signal = {signal: this.abort.signal};
        this.addEventListener('click', e => {
            if(/** @type {Element} */ (e.target).closest?.('[data-cr-retry]')) this.load();
        }, signal);
        // opened from a link while the app starts: the rides can be read a moment later
        for(const ev of ['daft:identity', 'circles:changed']) xf.sub(ev, () => { if(!this.ride) this.load(); }, signal);
        this._offLocale = onLocaleChange(() => this.render());
        this.load();
    }

    disconnectedCallback() {
        this.abort?.abort();
        this._offLocale?.();
        this._offLocale = null;
    }

    async load() {
        const ride = this.ride = findCircleRide(this.rideId);
        this.state = ride?.file ? 'loading' : 'none';
        this.render();
        if(!ride?.file) return;
        try {
            const bytes = await shareCircles.fetchFile(ride.file);
            const file = readRide(new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength));
            if(file.samples.length === 0) throw new Error('no samples in the file');
            this.file = file;
            this.state = 'ready';
        } catch(err) {
            console.warn(':circle-ride :file', err instanceof Error ? err.message : '');
            this.state = 'failed';
        }
        if(this.isConnected) this.render();
    }

    render() {
        const r = this.ride;
        const back = `<button type="button" class="btn btn--icon rp-back" data-rp-back aria-label="${esc(t('analysis.back'))}">
            <svg aria-hidden="true"><use href="#icon-arrow_back"></use></svg></button>`;
        if(!r) {
            this.innerHTML = `<div class="rp"><div class="rp-head cluster">${back}
                <h1 class="rp-title">${esc(t('analysis.notFoundTitle'))}</h1><span class="page-head__rider" data-rider-slot></span></div>
                <p class="card__note">${esc(t('cride.notFound'))}</p></div>`;
        } else {
            const s = r.summary;
            this.innerHTML = `<div class="rp">
                <div class="rp-head cluster">${back}
                    <div class="rp-titles">
                        <h1 class="rp-title">${esc(s.name || t('feed.activity'))}</h1>
                        <p class="rp-sub">${esc([whoOf(r), circleOf(r)].filter(Boolean).join(' · '))}<br>
                            ${esc([fmtDate(s.startMs, {weekday: 'long', day: 'numeric', month: 'long', year: 'numeric'}), sportLabel(s.sport)].filter(Boolean).join(' · '))}</p>
                    </div>
                    <span class="page-head__rider" data-rider-slot></span>
                </div>
                <dl class="df-stat-grid rp-facts">${statsOf(s).map(([k, v]) => `<div><dt>${esc(k)}</dt><dd>${esc(v)}</dd></div>`).join('')}</dl>
                <div class="rp-body">${this.bodyHtml(r)}</div>
            </div>`;
            if(this.state === 'ready') this.draw(r);
        }
        if(this.closest('.page.active')) placeRiderMenu();
    }

    /** @param {import('../circle-rides.js').CircleRide} r */
    bodyHtml(r) {
        if(this.state === 'none') return `<p class="card__note">${esc(t('cride.noFile'))}</p>`;
        if(this.state === 'loading') return `<p class="card__note" role="status">${esc(t('cride.loading'))}</p>`;
        if(this.state === 'failed') return `<div class="rp-problem card"><p>${esc(t('cride.failed', {who: whoOf(r)}))}</p>
            <button type="button" class="btn btn--secondary" data-cr-retry>${esc(t('analysis.tryAgain'))}</button></div>`;
        const route = this.file.samples.filter(hasFix).length >= 2;
        return `${route ? `<section class="card rp-route"><div class="card__head"><h2 class="card__title">${esc(t('analysis.route'))}</h2></div><route-map class="rp-map"></route-map></section>`
            : `<p class="card__note">${esc(t('cride.noRoute'))}</p>`}
            <section class="card rp-chart"><ride-chart></ride-chart></section>`;
    }

    /** @param {import('../circle-rides.js').CircleRide} r */
    draw(r) {
        const {samples, pauses = []} = this.file;
        const run = isRunSport(r.summary.sport) ? analyseRun(samples, {pauses, thresholdSpeed: null}) : null;
        const hasPower = samples.some((/** @type {any} */ s) => s.power > 0);
        /** @type {any} */
        const chart = this.querySelector('ride-chart');
        chart.data = {samples, analysis: {hasPower, intervals: [], climbs: [], target: null, wbal: null}, ftp: null, run, unit: imperial() ? 'mile' : 'km'};
        /** @type {any} */
        const map = this.querySelector('route-map');
        if(!map) return;
        map.setTrack({points: samples.filter(hasFix)});
        chart.addEventListener('ride-chart:cursor', (/** @type {CustomEvent} */ e) => {
            const s = samples[e.detail?.index];
            map.setCursor(s && hasFix(s) ? {lat: s.lat, lon: s.lon} : null);
        });
    }
}

if(!customElements.get('circle-ride')) customElements.define('circle-ride', CircleRidePage);

export { CircleRidePage };
