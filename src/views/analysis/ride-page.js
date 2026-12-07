//
// <ride-page>: one ride, analysed (page `analysis`, link `#ride=<id>`).
// The summary shows at once; the ride's file follows (from this device).
// Back returns to the
// page the ride was opened from.
//
//   openRide(id, from)   from: 'training' (default) or 'workouts'
//

import { xf } from '../../functions.js';
import { analyseRide } from '../../analysis/ride.js';
import { analyseRun, isRunSport, fmtPace } from '../../analysis/run.js';
import { subSportName } from '../../training/sports.js';
import { esc, fmtDuration, fmtDay, sportLabel } from '../training/format.js';
import { openRide, rideFromHash } from './open-ride.js';
import { confirmAction } from '../confirm.js';
import { history as rideHistory } from '../../training/history.js';
import { placeRiderMenu } from '../rider-pill.js';
import { t } from '../../i18n/index.js';
import { LocalStorageItem } from '../../storage/local-storage.js';
import './ride-chart.js';
import '../charts/route-map.js';
import './ride-insights.js';
import './run-insights.js';
import './interval-table.js';
import './ride-cards.js';
import './run-cards.js';
import '../challenge-check.js';

const SOURCES = {garmin: 'Garmin', intervals: 'intervals.icu', fit: 'Imported .fit'};
const sourceOf = s => SOURCES[s?.source] ?? (String(s?.id ?? '').startsWith('garmin-') ? 'Garmin' : String(s?.id ?? '').startsWith('icu-') ? 'intervals.icu' : 'DAFT.fit');

function activityNoun(s) {
    if(isRunSport(s?.sport)) return 'run';
    if(s?.sport === 'cycling' || (!s?.sport && Number.isFinite(s?.np))) return 'ride';
    return 'activity';
}

const cap = s => s.charAt(0).toUpperCase() + s.slice(1);

function problemText(reason, summary) {
    const from = sourceOf(summary);
    const kind = activityNoun(summary);
    return ({
        'unreadable': `The ${kind}'s file couldn't be read.`,
        'not-on-device': `This ${kind}'s file is not on this device${from !== 'DAFT.fit' ? ` (it came from ${from})` : ''}.`,
        'phone-missing': `This ${kind}'s file isn't on this computer yet. Connect to your phone again to copy it.`,
        'phone-deleted': `This ${kind} was deleted on your phone, so its file isn't kept on this computer.`,
        'garmin-not-connected': `This ${kind}'s file is still at Garmin. Connect Garmin in Settings to download it.`,
        'garmin-no-file': `Garmin has no .fit file for this ${kind}.`,
        'garmin-rate-limited': 'Garmin asks to wait before the next download. Try again in a while.',
        'garmin-failed': `This ${kind}'s file couldn't be downloaded from Garmin.`,
    })[reason] ?? `The ${kind} couldn't be loaded.`;
}

// may work a moment later
const RETRY = new Set(['', 'garmin-rate-limited', 'garmin-failed']);

let lastFrom = 'training';

// an interval's or climb's pace (s/km) from the distance it covered
function withPace(iv, samples) {
    if(!iv?.stats || iv.start === null || iv.start === undefined) return;
    const at = i => { for(let k = i; k >= 0; k--) if(Number.isFinite(samples[k]?.distance)) return samples[k].distance; return null; };
    const d0 = at(iv.start), d1 = at(Math.min(samples.length - 1, iv.end - 1));
    if(d0 !== null && d1 !== null && d1 > d0 && iv.stats.duration > 0) iv.stats.pace = iv.stats.duration / (d1 - d0) * 1000;
}

class RidePage extends HTMLElement {
    static source = null;          // set by views.js (ride-source.js); replaced in tests

    connectedCallback() {
        if(this.abort) return;
        this.abort = new AbortController();
        const signal = {signal: this.abort.signal};
        this.addEventListener('click', async e => {
            if(e.target.closest?.('[data-rp-retry]') && this.rideId) { this.open(this.rideId); return; }
            if(e.target.closest('[data-rp-back]')) { this.back(); return; }
            if(e.target.closest('[data-rp-share]') && this.rideId) {
                const { openShareDialog } = await import('../share-dialog.js');
                await openShareDialog(this.rideId);
                return;
            }
            if(e.target.closest('[data-rp-delete]') && this.rideId && this.canDelete()) {
                const kind = activityNoun(this.summary);
                const ok = await confirmAction({
                    title: `Delete ${kind}?`,
                    message: `Permanently delete this ${kind} from this device and your account?`,
                    confirmLabel: 'Delete',
                    danger: true,
                });
                if(ok) {
                    await rideHistory.deleteRide(this.rideId);
                    xf.dispatch('ui:toast', `${cap(kind)} deleted`);
                    this.back();
                }
            }
        }, signal);
        window.addEventListener('ride:open', e => { this.from = e.detail.from; this.open(e.detail.id); }, signal);
        window.addEventListener('hashchange', () => this.fromHash(), signal);
        window.addEventListener('popstate', () => this.fromHash(), signal);
        xf.sub('db:page', page => {
            // the app remembers its page: back on this one with no ride in the link → Training
            if(page === 'analysis' && !rideFromHash()) setTimeout(() => { if(!rideFromHash()) xf.dispatch('ui:page-set', 'training'); }, 0);
            // left by a tab: clear ride state and strip any stale #ride=<id> link
            if(page !== 'analysis' && (this.showing || rideFromHash())) {
                this.showing = false;
                this.rideId = null;
                if(rideFromHash()) history.replaceState(null, '', location.pathname + location.search);
            }
        }, signal);
        this.innerHTML = '';
        setTimeout(() => this.fromHash(), 0);          // the app opened with a ride's link
    }

    disconnectedCallback() {
        this.abort?.abort();
        this.abort = null;
    }

    fromHash() {
        const id = rideFromHash();
        // Back (the browser's or the phone's) took the ride out of the link
        if(!id) {
            if(this.showing) { this.showing = false; this.rideId = null; xf.dispatch('ui:page-set', this.from ?? lastFrom ?? 'training'); }
            return;
        }
        if(id === this.rideId) return;
        xf.dispatch('ui:page-set', 'analysis');
        this.open(id);
    }

    back() {
        const to = this.from ?? lastFrom ?? 'training';
        this.rideId = null;
        this.showing = false;
        history.replaceState(null, '', location.pathname + location.search);
        xf.dispatch('ui:page-set', to);
    }

    async open(id) {
        const src = RidePage.source;
        this.rideId = id;
        this.showing = true;
        const token = this.token = Symbol();
        let summary = src ? await src.summary(id) : null;
        if(token !== this.token) return;
        if(!summary) { this.renderNotFound(); return; }
        this.summary = summary;
        this.renderShell(summary);
        try {
            let [got, context] = await Promise.all([src.ride(id, {download: true}), src.context(summary)]);
            if(token !== this.token) return;
            // its file just came from Garmin: the summary now has the file's figures
            if(got.downloaded) {
                summary = await src.summary(id) ?? summary;
                context = await src.context(summary);
                if(token !== this.token) return;
                this.summary = summary;
                this.renderShell(summary);
            }
            if(!got.ride) { this.renderProblem(problemText(got.reason, summary), got.reason); return; }
            const ride = got.ride;
            // the FTP the ride was ridden with (kept in its summary), else today's
            context.ftp = summary.ftp > 0 ? summary.ftp : context.ftp;
            // the workout written into the ride's own file says what it followed
            context.workout = ride.workout ?? context.workout;
            // a run: pace, GAP, splits and dynamics first; its intervals come from its GAP
            const run = isRunSport(summary.sport ?? ride.sport) ? analyseRun(ride.samples, {pauses: ride.pauses ?? [],
                thresholdSpeed: context.runningPace > 0 ? 1000 / context.runningPace : null}) : null;
            const choice = await src.intervalChoice?.(id).catch(() => null) ?? null;
            if(token !== this.token) return;
            this.ride = ride; this.context = context; this.run = run;
            this.analysis = this.analyse(choice);
            this.renderRide();
        } catch(e) {
            console.error(':ride-page', e);
            if(token === this.token) this.renderProblem(`Something went wrong while analysing this ${activityNoun(summary)}.`);
        }
    }

    // the analysis with the intervals the rider chose (null: found automatically)
    analyse(choice) {
        const {ride, context, run, summary} = this;
        this.choice = choice;
        const analysis = analyseRide({
            samples: ride.samples, pauses: ride.pauses ?? [], laps: ride.laps ?? [], workout: context.workout,
            ftp: context.ftp, weight: context.weight, wprime: context.wprime, cp: context.cp ?? null, lthr: context.lthr,
            summaries: context.summaries, day: summary.day, id: this.rideId, gap: run?.series?.gap ?? null, choice,
        });
        if(run) for(const iv of [...analysis.intervals, ...(analysis.climbs ?? [])]) withPace(iv, ride.samples);
        return analysis;
    }

    // a new choice from the Intervals card: kept (and synced), and the page analysed again
    async chooseIntervals(choice) {
        const src = RidePage.source;
        this.analysis = this.analyse(choice);
        this.keepEditing = true;
        this.renderRide();
        try { await src?.setIntervalChoice?.(this.rideId, choice); } catch(e) { console.warn(':ride-page :intervals', e); }
    }

    // --- rendering ---

    // the facts under the title; a run's pace from its summary, then from its file
    facts(s, run = null) {
        const fact = (key, value) => (value === null || value === undefined || value === '' ? '' : `<div><dt data-i18n="${key}">${esc(t(key))}</dt><dd>${value}</dd></div>`);
        const km = Number.isFinite(s.distance) && s.distance > 0 ? `${(s.distance / 1000).toFixed(1)}<small> km</small>` : null;
        if(isRunSport(s.sport)) {
            const paceS = run?.pace ?? (s.distance > 0 && s.duration > 0 ? s.duration / s.distance * 1000 : null);
            const gapS = run?.gapPace ?? (s.gapSpeed > 0 ? 1000 / s.gapSpeed : null);
            return `<dl class="df-stat-grid rp-facts">
                ${fact('analysis.time', esc(fmtDuration(run?.movingSeconds ?? s.duration ?? 0)))}
                ${fact('analysis.distance', run ? `${(run.distance / 1000).toFixed(1)}<small> km</small>` : km)}
                ${fact('analysis.pace', Number.isFinite(paceS) ? `${fmtPace(paceS)}<small> /km</small>` : null)}
                ${fact('analysis.gap', Number.isFinite(gapS) ? `${fmtPace(gapS)}<small> /km</small>` : null)}
                ${fact('analysis.tss', Number.isFinite(run?.rtss) ? run.rtss : Number.isFinite(s.tss) ? Math.round(s.tss) : null)}
                ${fact('analysis.avgHr', Number.isFinite(s.avgHr) ? `${Math.round(s.avgHr)}<small> bpm</small>` : null)}
            </dl>`;
        }
        return `<dl class="df-stat-grid rp-facts">
                ${fact('analysis.time', esc(fmtDuration(s.duration ?? 0)))}
                ${fact('analysis.distance', km)}
                ${fact('analysis.tss', Number.isFinite(s.tss) ? Math.round(s.tss) : null)}
                ${fact('analysis.if', Number.isFinite(s.if) ? s.if.toFixed(2) : null)}
                ${fact('analysis.np', Number.isFinite(s.np) ? `${Math.round(s.np)}<small> W</small>` : null)}
                ${fact('analysis.avgHr', Number.isFinite(s.avgHr) ? `${Math.round(s.avgHr)}<small> bpm</small>` : null)}
            </dl>`;
    }

    canDelete() {
        return RidePage.source?.canEditIntervals?.() !== false;
    }

    header(s) {
        const when = s.start ? new Date(s.start).toLocaleTimeString(undefined, {hour: '2-digit', minute: '2-digit'}) : '';
        const kind = activityNoun(s);
        const deleteBtn = this.canDelete() ? `
                <button type="button" class="btn btn--icon btn--quiet rp-delete" data-rp-delete aria-label="Delete ${kind}" title="Delete ${kind}">
                    <svg viewBox="0 0 24 24" aria-hidden="true"><path d="M6 19c0 1.1.9 2 2 2h8c1.1 0 2-.9 2-2V7H6v12zM19 4h-3.5l-1-1h-5l-1 1H5v2h14V4z" fill="currentColor" stroke="none"/></svg>
                </button>` : '';
        return `
            <div class="rp-head cluster">
                <button type="button" class="btn btn--icon rp-back" data-rp-back data-i18n-aria="analysis.back" aria-label="${esc(t('analysis.back'))}">
                    <svg viewBox="0 0 24 24" aria-hidden="true"><path d="M15.4 7.4 14 6l-6 6 6 6 1.4-1.4L10.8 12z"/></svg>
                </button>
                <div class="rp-titles">
                    <h1 class="rp-title">${esc(s.name ?? cap(kind))}</h1>
                    <p class="rp-sub">${esc(fmtDay(s.day, {weekday: 'long', day: 'numeric', month: 'long', year: 'numeric'}))}${when ? ` · ${esc(when)}` : ''}
                        · ${esc(subSportName(s) || sportLabel(s.sport) || cap(kind))} <span class="badge rp-source">${esc(sourceOf(s))}</span></p>
                </div>
                <span class="page-head__rider" data-rider-slot></span>
                <button type="button" class="btn btn--icon btn--quiet rp-share" data-rp-share data-i18n-aria="share.title" aria-label="${esc(t('share.title'))}" title="${esc(t('share.title'))}">
                    <svg viewBox="0 0 24 24" aria-hidden="true"><path d="M18 16.1c-.8 0-1.4.3-2 .8l-7.1-4.2c.1-.2.1-.5.1-.7s0-.5-.1-.7L16 7.2c.5.5 1.2.8 2 .8 1.7 0 3-1.3 3-3s-1.3-3-3-3-3 1.3-3 3c0 .2 0 .5.1.7L8 9.8C7.5 9.3 6.8 9 6 9c-1.7 0-3 1.3-3 3s1.3 3 3 3c.8 0 1.5-.3 2-.8l7.1 4.2c-.1.2-.1.4-.1.6 0 1.6 1.3 2.9 2.9 2.9s2.9-1.3 2.9-2.9-1.2-2.9-2.8-2.9z" fill="currentColor" stroke="none"/></svg>
                </button>${deleteBtn}
            </div>
            ${this.facts(s)}
            ${s.id ? `<challenge-check ride="${esc(String(s.id))}"></challenge-check>` : ''}`;
    }

    renderNotFound() {
        this.innerHTML = `<div class="rp">
            <div class="rp-head cluster"><button type="button" class="btn btn--icon rp-back" data-rp-back data-i18n-aria="analysis.back" aria-label="${esc(t('analysis.back'))}">
                <svg viewBox="0 0 24 24" aria-hidden="true"><path d="M15.4 7.4 14 6l-6 6 6 6 1.4-1.4L10.8 12z"/></svg></button>
                <h1 class="rp-title" data-i18n="analysis.notFoundTitle">${esc(t('analysis.notFoundTitle'))}</h1>
                <span class="page-head__rider" data-rider-slot></span></div>
            <p class="card__note" data-i18n="analysis.notFoundNote">${esc(t('analysis.notFoundNote'))}</p>
            <button type="button" class="btn btn--secondary" data-rp-back data-i18n="analysis.back">${esc(t('analysis.back'))}</button></div>`;
        if(this.closest('.page.active')) placeRiderMenu();
    }

    renderShell(s) {
        const kind = activityNoun(s);
        this.innerHTML = `<div class="rp">${this.header(s)}
            <div class="rp-body"><p class="card__note rp-loading">${esc(t('analysis.readingActivity', {kind}))}</p></div></div>`;
        if(this.closest('.page.active')) placeRiderMenu();
    }

    // what the rider can do about it: try again, when it may work then
    renderProblem(text, reason = '') {
        const action = RETRY.has(reason) ? `<button type="button" class="btn btn--secondary" data-rp-retry data-i18n="analysis.tryAgain">${esc(t('analysis.tryAgain'))}</button>` : '';
        this.querySelector('.rp-body').innerHTML = `<div class="rp-problem card"><p>${esc(text)}</p>${action}</div>`;
    }

    renderRide() {
        const a = this.analysis;
        const workout = this.context.workout?.name ? `<p class="card__note rp-workout">${esc(t('analysis.plannedPrefix', {name: this.context.workout.name}))}</p>` : '';
        const gpsPoints = (this.ride.samples ?? [])
            .filter(s => Number.isFinite(s.lat) && Number.isFinite(s.lon))
            .map(s => ({
                lat: s.lat,
                lon: s.lon,
                power: s.power,
                heartRate: s.heartRate,
                speed: s.speed,
                altitude: s.altitude,
                distance: s.distance,
                cadence: s.cadence,
            }));
        const hasRoute = gpsPoints.length >= 2;
        this.querySelector('.rp-body').innerHTML = `
            ${workout}
            <section class="card rp-chart"><ride-chart></ride-chart></section>
            <section class="rp-intervals"></section>
            ${hasRoute ? `<section class="card rp-route"><div class="card__head"><h2 class="card__title" data-i18n="analysis.route">${esc(t('analysis.route'))}</h2></div><route-map class="rp-map"></route-map></section>` : ''}
            <ride-insights class="rp-insights"></ride-insights>
            ${this.run ? '<run-insights class="rp-insights"></run-insights>' : ''}
            <section class="rp-cards"></section>`;
        this.$chart = this.querySelector('ride-chart');
        const unit = LocalStorageItem({key: 'measurement', fallback: 'metric'}).get() === 'imperial' ? 'mile' : 'km';
        this.$chart.data = {samples: this.ride.samples, analysis: a, ftp: this.context.ftp, run: this.run, unit};
        if(this.run) this.querySelector('.rp-facts')?.replaceWith(Object.assign(document.createElement('div'), {innerHTML: this.facts(this.summary, this.run)}).firstElementChild);
        this.$map = hasRoute ? this.querySelector('route-map') : null;
        if(this.$map) {
            this.$map.setTrack({points: gpsPoints, ftp: this.context.ftp});
            this.$chart.addEventListener('ride-chart:cursor', e => {
                const idx = e.detail?.index;
                const s = Number.isInteger(idx) ? this.ride.samples[idx] : null;
                this.$map.setCursor(s && Number.isFinite(s.lat) && Number.isFinite(s.lon) ? {lat: s.lat, lon: s.lon} : null);
            });
        }
        const table = document.createElement('interval-table');
        this.querySelector('.rp-intervals').append(table);
        table.editing = !!this.keepEditing;
        this.keepEditing = false;
        table.data = {analysis: a, ftp: this.context.ftp, run: !!this.run, readOnly: !(RidePage.source?.canEditIntervals?.() ?? true)};
        table.addEventListener('interval-zoom', e => this.$chart.zoomTo(e.detail.start, e.detail.end));
        table.addEventListener('intervals-choice', e => this.chooseIntervals(e.detail.choice));
        // a click on the chart: a start or end while marking your own, else that interval's details
        this.$chart.addEventListener('ride-chart:pick', e => { if(!table.pick(e.detail.index)) table.openAt(e.detail.index); });
        const insights = this.querySelector('ride-insights');
        if(insights) insights.data = {samples: this.ride.samples, pauses: this.ride.pauses ?? [], analysis: a,
            ftp: this.context.ftp, summaries: this.context.summaries ?? [], day: this.summary.day, id: this.rideId, run: this.run};
        const runInsights = this.querySelector('run-insights');
        if(runInsights) runInsights.data = {samples: this.ride.samples, pauses: this.ride.pauses ?? [], run: this.run,
            summaries: this.context.summaries ?? [], day: this.summary.day, id: this.rideId};
        if(this.run) {
            const runCards = document.createElement('run-cards');
            runCards.className = 'rp-run-cards';
            this.querySelector('.rp-cards').append(runCards);
            runCards.data = {run: this.run, unit, shoes: RidePage.source?.shoes ? {rideId: this.rideId, load: RidePage.source.shoes, choose: RidePage.source.setRunShoe} : null};
            runCards.addEventListener('interval-zoom', e => this.$chart.zoomTo(e.detail.start, e.detail.end));
        }
        const cards = document.createElement('ride-cards');
        this.querySelector('.rp-cards').append(cards);
        // a run: no W′bal, power zones, power records or power:HR endurance from the bike's CP and FTP
        const cardsA = this.run ? {...a, wbal: null, powerZones: null, bests: [], durability: [], decoupling: null, ef: null} : a;
        cards.data = {analysis: cardsA, ftp: this.context.ftp, wbalSource: this.context.wbalSource};
        cards.addEventListener('interval-zoom', e => this.$chart.zoomTo(e.detail.start, e.detail.end));
        this.dispatchEvent(new CustomEvent('ride-analysed', {detail: {analysis: a}}));
    }
}

customElements.define('ride-page', RidePage);

export { RidePage, openRide, problemText };
