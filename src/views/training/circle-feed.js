// @ts-check
//
// <circle-feed>: "From your circles" on the Feed page. The rides shared
// in the rider's active circles, their own too, with the latest comment, newest first; a tap opens the ride (circle-ride.js).
// Nothing at all for a rider without a circle. The rides come from the last
// refresh (share-circles.js rides()), so they are there offline too.
//

import './feed.css';
import '@daft/ui/components/activity-row.js';
import { xf } from '../../functions.js';
import { shareCircles, refreshCircles } from '../../daft-backend/index.js';
import { familyOf } from '../../training/sports.js';
import { t, onLocaleChange } from '../../i18n/index.js';
import { esc, fmtDuration, sportLabelFor } from './format.js';
import { openRide } from '../analysis/open-ride.js';
import { circleRideId, circleOf, commentsOn, fmtDate, fmtDistance, whoOf } from '../circle-rides.js';

/** @typedef {import('../../daft-backend/share-circles.js').CircleRide} CircleRide */

const PAGE = 3;
const MORE = 10;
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
            if(ride) openRide(circleRideId(ride), 'training');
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
        const comments = shareCircles.comments();
        const left = this.rides.length - (this.shown ?? PAGE);
        this.innerHTML = `<h2 class="af-title">${esc(t('cfeed.title'))}</h2>
            ${this.rides.length === 0 ? `<p class="card__note">${esc(t('cfeed.none'))}</p>` : `
            <ol class="af-list list-reset">${this.rides.slice(0, this.shown).map((r, i) => this.rowHtml(r, i, commentsOn(r, comments))).join('')}</ol>`}
            ${left > 0 ? `<button type="button" class="btn btn--secondary af-more" data-more>${esc(t('feed.showMore', {count: left}))}</button>` : ''}`;
    }

    /** @param {CircleRide} r @param {number} i @param {import('../../daft-backend/share-circles.js').CircleComment[]} notes */
    rowHtml(r, i, notes) {
        const n = notes.length, latest = notes.at(-1);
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
                ${n ? `<span class="cf-notes" aria-label="${esc(t(n === 1 ? 'cride.oneComment' : 'cride.nComments', {n}))}"><svg class="notes-icon" aria-hidden="true"><use href="#icon-chat_bubble"></use></svg>${n}</span>` : ''}
            </span>
            ${extra || latest ? `<div class="af-footer" data-slot="footer">
                ${extra ? `<span class="af-stats">${extra}</span>` : ''}
                ${latest ? `<span class="af-latest cf-latest"><span class="af-latest__who">${esc(whoOf(latest))}:</span> ${esc(latest.text)}</span>` : ''}
            </div>` : ''}
        </df-activity-row></li>`;
    }
}

if(!customElements.get('circle-feed')) customElements.define('circle-feed', CircleFeed);

export { CircleFeed };
