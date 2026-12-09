// @ts-check
//
// The Feed page's two feeds, for a rider in a circle (else only their own):
//   <feed-switch>  My feed or Circle feed; puts the choice on <training-page>
//                  (data-feed), where feed.css shows one or the other
//   <circle-feed>  the rides shared in the rider's active circles, their own
//                  too, with the latest comment, newest first: all circles or
//                  one; a tap opens the ride (circle-ride.js). They come from
//                  the last refresh (share-circles.js rides()), so they are
//                  there offline too.
// Both choices are remembered per rider.
//

import './feed.css';
import '@daft/ui/components/activity-row.js';
import { xf } from '../../functions.js';
import { shareCircles, refreshCircles } from '../../daft-backend/index.js';
import { familyOf } from '../../training/sports.js';
import { t, onLocaleChange } from '../../i18n/index.js';
import { esc, fmtDuration, sportLabelFor } from './format.js';
import { LocalStorageItem } from '../../storage/local-storage.js';
import { openRide } from '../analysis/open-ride.js';
import { circleRideId, circleOf, commentsOn, fmtDate, fmtDistance, whoOf } from '../circle-rides.js';

/** @typedef {import('../../daft-backend/share-circles.js').CircleRide} CircleRide */

const PAGE = 20;
const feedChoice = LocalStorageItem({key: 'feed:view', fallback: 'mine'});
const circleChoice = LocalStorageItem({key: 'feed:circle', fallback: 'all'});
const activeCircles = () => shareCircles.list().filter(c => c.status === 'active');
// a circle the rider left is no choice any more
const chosenCircle = (/** @type {{id: string}[]} */ circles) => circles.some(c => c.id === circleChoice.get()) ? circleChoice.get() : 'all';
/** @param {string} attr @param {string} value @param {string} label @param {boolean} on */
const option = (attr, value, label, on) => `<button type="button" class="segmented__opt" ${attr}="${esc(value)}" aria-pressed="${on}">${esc(label)}</button>`;

class FeedSwitch extends HTMLElement {
    connectedCallback() {
        this.abort = new AbortController();
        const signal = {signal: this.abort.signal};
        this.addEventListener('click', e => {
            const view = /** @type {Element} */ (e.target).closest?.('[data-feed-view]')?.getAttribute('data-feed-view');
            if(!view) return;
            feedChoice.set(view);
            this.render();
            /** @type {HTMLElement | null} */ (this.querySelector('[aria-pressed="true"]'))?.focus();
            if(view === 'circles') refreshCircles();
        }, signal);
        // which circle: the list behind the arrow on Circle feed
        this.addEventListener('change', e => {
            const el = /** @type {HTMLSelectElement} */ (e.target);
            if(!el.matches?.('[data-circle-choose]')) return;
            circleChoice.set(el.value);
            feedChoice.set('circles');
            this.render();
            /** @type {HTMLElement | null} */ (this.querySelector('[data-circle-choose]'))?.focus();
            xf.dispatch('feed:circle', el.value);
        }, signal);
        for(const ev of ['db:page', 'circles:changed', 'daft:identity']) xf.sub(ev, () => this.render(), signal);
        this._offLocale = onLocaleChange(() => this.render());
        this.render();
    }

    disconnectedCallback() {
        this.abort?.abort();
        this._offLocale?.();
        this._offLocale = null;
    }

    render() {
        const circles = activeCircles(), inCircle = circles.length > 0;
        const view = inCircle && feedChoice.get() === 'circles' ? 'circles' : 'mine';
        this.closest('training-page')?.setAttribute('data-feed', view);
        this.hidden = !inCircle;
        const chosen = chosenCircle(circles);
        const name = circles.find(c => c.id === chosen)?.name;
        const opt = (/** @type {string} */ id, /** @type {string} */ label) => `<option value="${esc(id)}" ${chosen === id ? 'selected' : ''}>${esc(label)}</option>`;
        this.innerHTML = inCircle ? `<div class="segmented" role="group" aria-label="${esc(t('cfeed.which'))}">
            ${option('data-feed-view', 'mine', t('cfeed.mine'), view === 'mine')}
            <span class="fs-circles">
                ${option('data-feed-view', 'circles', name ?? t('cfeed.circles'), view === 'circles')}
                <span class="fs-chev" aria-hidden="true"></span>
                <select class="fs-pick" data-circle-choose aria-label="${esc(t('cfeed.choose'))}">${opt('all', t('cfeed.all'))}${circles.map(c => opt(c.id, c.name)).join('')}</select>
            </span></div>` : '';
    }
}

class CircleFeed extends HTMLElement {
    connectedCallback() {
        this.shown = PAGE;
        this.abort = new AbortController();
        const signal = {signal: this.abort.signal};
        this.addEventListener('click', e => {
            const el = /** @type {Element} */ (e.target);
            if(!el.closest?.('[data-more]')) return;
            this.shown += PAGE;
            this.render();
        }, signal);
        xf.sub('feed:circle', () => { this.shown = PAGE; this.render(); }, signal);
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
        const circles = activeCircles();
        if(circles.length === 0) { this.rides = []; this.innerHTML = ''; return; }
        const chosen = chosenCircle(circles);
        this.rides = shareCircles.rides().filter(r => chosen === 'all' || r.circle === chosen);
        const comments = shareCircles.comments();
        const left = this.rides.length - (this.shown ?? PAGE);
        this.innerHTML = `${this.rides.length === 0 ? `<p class="card__note">${esc(t('cfeed.none'))}</p>` : `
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

if(!customElements.get('feed-switch')) customElements.define('feed-switch', FeedSwitch);
if(!customElements.get('circle-feed')) customElements.define('circle-feed', CircleFeed);

export { CircleFeed, FeedSwitch };
