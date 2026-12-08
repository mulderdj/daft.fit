// @ts-check
//
// <circle-feed>: "From your circles" on the Feed page. The rides others shared
// in the rider's active circles, newest first; a tap shows what was shared.
// Nothing at all for a rider without a circle. The rides come from the last
// refresh (share-circles.js rides()), so they are there offline too.
//

import './feed.css';
import '@daft/ui/components/activity-row.js';
import { xf } from '../../functions.js';
import { shareCircles, refreshCircles } from '../../daft-backend/index.js';
import { models } from '../../models/models.js';
import { familyOf } from '../../training/sports.js';
import { t, onLocaleChange, dateLocale } from '../../i18n/index.js';
import { esc, fmtDuration, sportLabelFor } from './format.js';

/** @typedef {import('../../daft-backend/share-circles.js').CircleRide} CircleRide */

const PAGE = 3;
const MORE = 10;
const MILE = 1609.344;
const FOOT = 0.3048;

const imperial = () => (models.measurement.restore() || models.measurement.default) === 'imperial';
/** @param {number} m */
const fmtDistance = (m) => (imperial() ? `${(m / MILE).toFixed(1)} mi` : `${(m / 1000).toFixed(1)} km`);
/** @param {number} m */
const fmtClimb = (m) => (imperial() ? `${Math.round(m / FOOT)} ft` : `${Math.round(m)} m`);
/** @param {CircleRide} r */
const whoOf = (r) => r.by || `${r.author.slice(0, 8)}…${r.author.slice(-4)}`;
/** @param {CircleRide} r */
const circleOf = (r) => shareCircles.get(r.circle)?.name ?? '';
/** @param {number} ms @param {Intl.DateTimeFormatOptions} opts */
const fmtDate = (ms, opts) => new Date(ms).toLocaleDateString(dateLocale(), opts);

/** What was shared, as [label, value]; fields that weren't shared are left out. @param {CircleRide['summary']} s */
function statsOf(s) {
    /** @type {[string, number | null | undefined, (n: number) => string][]} */
    const all = [
        ['cfeed.distance', s.distanceM || null, fmtDistance],
        ['cfeed.time', s.durationS, fmtDuration],
        ['cfeed.climb', s.elevationGainM || null, fmtClimb],
        ['cfeed.avgPower', s.avgPowerW, n => `${Math.round(n)} W`],
        ['cfeed.np', s.normalizedPowerW, n => `${Math.round(n)} W`],
        ['cfeed.avgHr', s.avgHrBpm, n => `${Math.round(n)} bpm`],
        ['cfeed.maxHr', s.maxHrBpm, n => `${Math.round(n)} bpm`],
        ['cfeed.load', s.tss, n => `${Math.round(n)} TSS`],
    ];
    return all.flatMap(([key, n, fmt]) => (typeof n === 'number' ? [[t(key), fmt(n)]] : []));
}

/** @param {CircleRide} r */
function openCircleRide(r) {
    /** @type {HTMLDialogElement | null} */
    let d = document.querySelector('#dialog--circle-ride');
    if(!d) {
        d = document.createElement('dialog');
        d.id = 'dialog--circle-ride';
        d.className = 'dialog confirm-dialog';
        d.setAttribute('aria-labelledby', 'circle-ride-title');
        d.addEventListener('click', e => {
            if(/** @type {Element} */ (e.target).closest?.('[data-close]')) /** @type {HTMLDialogElement} */ (e.currentTarget).close();
        });
        document.body.append(d);
    }
    const sport = sportLabelFor(r.summary);
    d.innerHTML = `
        <h2 id="circle-ride-title" class="card__title">${esc(r.summary.name || t('feed.activity'))}</h2>
        <p class="card__note">${esc([whoOf(r), circleOf(r)].filter(Boolean).join(' · '))}<br>
            ${esc([fmtDate(r.summary.startMs, {weekday: 'long', day: 'numeric', month: 'long', year: 'numeric'}), sport].filter(Boolean).join(' · '))}</p>
        <dl class="cf-stats">${statsOf(r.summary).map(([k, v]) => `<dt>${esc(k)}</dt><dd>${esc(v)}</dd>`).join('')}</dl>
        <div class="confirm-dialog__actions"><button type="button" class="btn btn--secondary" data-close>${esc(t('common.close'))}</button></div>`;
    if(typeof d.showModal === 'function') d.showModal(); else d.open = true;
}

class CircleFeed extends HTMLElement {
    connectedCallback() {
        this.shown = PAGE;
        this.abort = new AbortController();
        const signal = {signal: this.abort.signal};
        this.addEventListener('click', e => {
            if(!(/** @type {Element} */ (e.target).closest?.('[data-more]'))) return;
            this.shown += MORE;
            this.render();
        }, signal);
        this.addEventListener('df-select', e => {
            const i = /** @type {Element} */ (e.target).closest?.('[data-ride]')?.getAttribute('data-ride');
            const ride = i ? this.rides[Number(i)] : null;
            if(ride) openCircleRide(ride);
        }, signal);
        xf.sub('db:page', page => {
            if(page !== 'training') return;
            this.render();
            refreshCircles();
        }, signal);
        for(const ev of ['circles:changed', 'daft:identity', 'db:measurement']) xf.sub(ev, () => this.render(), signal);
        this._offLocale = onLocaleChange(() => this.render());
        this.render();
    }

    disconnectedCallback() {
        this.abort?.abort();
        this._offLocale?.();
        this._offLocale = null;
    }

    /** @type {CircleRide[]} */
    rides = [];

    render() {
        const inCircle = shareCircles.list().some(c => c.status === 'active');
        this.hidden = !inCircle;
        if(!inCircle) { this.rides = []; this.innerHTML = ''; return; }
        this.rides = shareCircles.rides();
        const left = this.rides.length - (this.shown ?? PAGE);
        this.innerHTML = `<h2 class="af-title">${esc(t('cfeed.title'))}</h2>
            ${this.rides.length === 0 ? `<p class="card__note">${esc(t('cfeed.none'))}</p>` : `
            <ol class="af-list list-reset">${this.rides.slice(0, this.shown).map((r, i) => this.rowHtml(r, i)).join('')}</ol>`}
            ${left > 0 ? `<button type="button" class="btn btn--secondary af-more" data-more>${esc(t('feed.showMore', {count: left}))}</button>` : ''}`;
    }

    /** @param {CircleRide} r @param {number} i */
    rowHtml(r, i) {
        const s = r.summary, who = whoOf(r), name = s.name || t('feed.activity');
        const extra = [
            typeof s.normalizedPowerW === 'number' ? `<span><b>${Math.round(s.normalizedPowerW)}</b> W NP</span>` : '',
            typeof s.avgHrBpm === 'number' ? `<span><b>${Math.round(s.avgHrBpm)}</b> bpm</span>` : '',
        ].join('');
        return `<li><df-activity-row class="af-item" data-family="${esc(familyOf(s))}" data-ride="${i}"
            title="${esc(name)}"
            date="${esc(fmtDate(s.startMs, {weekday: 'short', day: 'numeric', month: 'short'}))}"
            sport="${esc(sportLabelFor(s))}"
            ${s.distanceM ? `distance="${esc(fmtDistance(s.distanceM))}"` : ''}
            duration="${esc(fmtDuration(s.durationS))}"
            ${typeof s.tss === 'number' ? `load="${Math.round(s.tss)} TSS"` : ''}
            aria-label="${esc(t('cfeed.openAria', {who, name, date: fmtDate(s.startMs, {weekday: 'long', day: 'numeric', month: 'long'})}))}">
            <span class="af-head cluster" data-slot="header">
                <span class="af-avatar" aria-hidden="true">${esc(who.charAt(0).toUpperCase())}</span>
                <span class="af-who">${esc(who)}</span>
                <span class="cf-circle">${esc(circleOf(r))}</span>
            </span>
            ${extra ? `<div class="af-footer" data-slot="footer"><span class="af-stats">${extra}</span></div>` : ''}
        </df-activity-row></li>`;
    }
}

if(!customElements.get('circle-feed')) customElements.define('circle-feed', CircleFeed);

export { CircleFeed };
