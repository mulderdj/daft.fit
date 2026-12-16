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
import { analyseRun, isRunSport, fmtPace, withPace } from '../../analysis/run.js';
import { subSportName, familyOf } from '../../training/sports.js';
import { esc, fmtDuration, fmtDay, sportLabel, linkedText } from '../training/format.js';
import { openRide, rideFromHash } from './open-ride.js';
import { confirmAction } from '../confirm.js';
import { history as rideHistory } from '../../training/history.js';
import { placeRiderMenu } from '../rider-pill.js';
import { t, dateLocale } from '../../i18n/index.js';
import { LocalStorageItem } from '../../storage/local-storage.js';
import './ride-chart.js';
import './ride-crop.js';
import '../charts/route-map.js';
import './ride-insights.js';
import './run-insights.js';
import './interval-table.js';
import './ride-cards.js';
import './run-cards.js';
import './bike-card.js';
import './ride-notes.js';
import '../challenge-check.js';
import './circle-ride.js';
import { isCircleRide } from '../circle-rides.js';

const SOURCES = {garmin: 'Garmin', intervals: 'intervals.icu'};
const sourceOf = s => (s?.source === 'fit' ? t('rpg.imported') : null) ?? SOURCES[s?.source] ?? (String(s?.id ?? '').startsWith('garmin-') ? 'Garmin' : String(s?.id ?? '').startsWith('icu-') ? 'intervals.icu' : 'DAFT.fit');

// ride, run or activity in the rider's language
const nounOf = s => t(`rpg.noun.${activityNoun(s)}`);

function activityNoun(s) {
    if(isRunSport(s?.sport)) return 'run';
    if(s?.sport === 'cycling' || (!s?.sport && Number.isFinite(s?.np))) return 'ride';
    return 'activity';
}

const cap = s => s.charAt(0).toUpperCase() + s.slice(1);

function problemText(reason, summary) {
    const from = sourceOf(summary);
    const kind = nounOf(summary);
    return ({
        'unreadable': t('rpg.unreadable', {kind}),
        'not-on-device': t('rpg.notOnDevice', {kind, from: from !== 'DAFT.fit' ? t('rpg.cameFrom', {src: from}) : ''}),
        'phone-missing': t('rpg.phoneMissing', {kind}),
        'phone-deleted': t('rpg.phoneDeleted', {kind}),
        'garmin-not-connected': t('place.garminFile'),
        'garmin-no-file': t('rpg.garminNoFile', {kind}),
        'garmin-rate-limited': t('rpg.garminWait'),
        'garmin-failed': t('rpg.garminFailed', {kind}),
        'intervals-not-connected': t('place.intervalsFile'),
        'intervals-no-file': t('rpg.intervalsNoFile', {kind}),
        'intervals-rate-limited': t('rpg.intervalsWait'),
        'intervals-failed': t('rpg.intervalsFailed', {kind}),
    })[reason] ?? t('rpg.notLoaded', {kind});
}

// may work a moment later
const RETRY = new Set(['', 'garmin-rate-limited', 'garmin-failed', 'intervals-rate-limited', 'intervals-failed']);

let lastFrom = 'training';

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
                const kind = nounOf(this.summary);
                const ok = await confirmAction({
                    title: t('rpg.deleteTitle', {kind}),
                    message: t('rpg.deleteMsg', {kind}),
                    confirmLabel: t('common.delete'),
                    danger: true,
                });
                if(ok) {
                    await rideHistory.deleteRide(this.rideId);
                    xf.dispatch('ui:toast', t('rpg.deleted', {kind: cap(kind)}));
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
        // someone else's, shared in a circle: a page of its own, read-only
        if(isCircleRide(id)) {
            this.summary = null;
            const el = /** @type {any} */ (document.createElement('circle-ride'));
            el.rideId = id;
            this.replaceChildren(el);
            return;
        }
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
            if(token === this.token) this.renderProblem(t('rpg.failed', {kind: nounOf(summary)}));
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

    // Crop activity, when its file is on this device: saved or undone, the page reads it again
    async setupCrop() {
        const src = RidePage.source, id = this.rideId, el = /** @type {any} */ (this.querySelector('ride-crop'));
        const state = el && src?.cropState ? await src.cropState(id).catch(() => null) : null;
        if(!state?.canCrop || id !== this.rideId || !this.ride?.start) { el?.remove(); return; }
        el.setup({samples: this.ride.samples, start: this.ride.start, cropped: state.cropped,
            crop: (/** @type {number} */ a, /** @type {number} */ b) => src.cropRide(id, a, b), uncrop: () => src.uncropRide(id)});
        el.addEventListener('ride-crop:done', (/** @type {CustomEvent} */ e) => {
            xf.dispatch('ui:toast', t(e.detail?.act === 'undo' ? 'rcrop.undone' : 'rcrop.saved'));
            this.open(id);
        }, {once: true});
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
        // a ride's speed over its riding time; km/h says little about a swim or a hike
        const kmh = activityNoun(s) === 'ride' && s.distance > 0 && s.duration > 0 ? s.distance / s.duration * 3.6 : null;
        return `<dl class="df-stat-grid rp-facts">
                ${fact('analysis.time', esc(fmtDuration(s.duration ?? 0)))}
                ${fact('analysis.distance', km)}
                ${fact('analysis.avgSpeed', kmh === null ? null : `${kmh.toFixed(1)}<small> km/h</small>`)}
                ${fact('analysis.tss', Number.isFinite(s.tss) ? Math.round(s.tss) : null)}
                ${fact('analysis.if', Number.isFinite(s.if) ? s.if.toFixed(2) : null)}
                ${fact('analysis.np', Number.isFinite(s.np) ? `${Math.round(s.np)}<small> W</small>` : null)}
                ${fact('analysis.avgHr', Number.isFinite(s.avgHr) ? `${Math.round(s.avgHr)}<small> bpm</small>` : null)}
            </dl>`;
    }

    // not a ride copied from the rider's phone: that one is deleted on the phone
    canDelete() {
        return RidePage.source?.canEditIntervals?.() !== false && !this.summary?.onPhone;
    }

    header(s) {
        const when = s.start ? new Date(s.start).toLocaleTimeString(dateLocale(), {hour: '2-digit', minute: '2-digit'}) : '';
        const kind = nounOf(s);
        const deleteBtn = this.canDelete() ? `
                <button type="button" class="btn btn--icon btn--quiet rp-delete" data-rp-delete aria-label="${esc(t('rpg.deleteAria', {kind}))}" title="${esc(t('rpg.deleteAria', {kind}))}">
                    <svg aria-hidden="true"><use href="#icon-delete"></use></svg>
                </button>` : '';
        return `
            <div class="rp-head cluster">
                <button type="button" class="btn btn--icon rp-back" data-rp-back data-i18n-aria="analysis.back" aria-label="${esc(t('analysis.back'))}">
                    <svg aria-hidden="true"><use href="#icon-arrow_back"></use></svg>
                </button>
                <div class="rp-titles">
                    <h1 class="rp-title">${esc(s.name ?? cap(kind))}</h1>
                    <p class="rp-sub">${esc(fmtDay(s.day, {weekday: 'long', day: 'numeric', month: 'long', year: 'numeric'}))}${when ? ` · ${esc(when)}` : ''}
                        · ${esc(subSportName(s) || sportLabel(s.sport) || cap(kind))} <span class="badge rp-source">${esc(sourceOf(s))}</span></p>
                </div>
                <span class="page-head__rider" data-rider-slot></span>
                <button type="button" class="btn btn--icon btn--quiet rp-share" data-rp-share data-i18n-aria="share.title" aria-label="${esc(t('share.title'))}" title="${esc(t('share.title'))}">
                    <svg aria-hidden="true"><use href="#icon-share"></use></svg>
                </button>${deleteBtn}
            </div>
            ${this.facts(s)}
            ${s.id ? `<challenge-check ride="${esc(String(s.id))}"></challenge-check>` : ''}`;
    }

    renderNotFound() {
        this.innerHTML = `<div class="rp">
            <div class="rp-head cluster"><button type="button" class="btn btn--icon rp-back" data-rp-back data-i18n-aria="analysis.back" aria-label="${esc(t('analysis.back'))}">
                <svg aria-hidden="true"><use href="#icon-arrow_back"></use></svg></button>
                <h1 class="rp-title" data-i18n="analysis.notFoundTitle">${esc(t('analysis.notFoundTitle'))}</h1>
                <span class="page-head__rider" data-rider-slot></span></div>
            <p class="card__note" data-i18n="analysis.notFoundNote">${esc(t('analysis.notFoundNote'))}</p>
            <button type="button" class="btn btn--secondary" data-rp-back data-i18n="analysis.back">${esc(t('analysis.back'))}</button></div>`;
        if(this.closest('.page.active')) placeRiderMenu();
    }

    renderShell(s) {
        const kind = nounOf(s);
        const src = RidePage.source;
        this.innerHTML = `<div class="rp">${this.header(s)}${src?.notes && s.id ? '<ride-notes></ride-notes>' : ''}
            <div class="rp-body"><p class="card__note rp-loading">${esc(t('analysis.readingActivity', {kind}))}</p></div></div>`;
        const notes = /** @type {any} */ (this.querySelector('ride-notes'));
        if(notes) notes.data = {rideId: s.id, load: src.notes, save: src.setNotes, remove: src.removeAiNote};
        if(this.closest('.page.active')) placeRiderMenu();
    }

    // what the rider can do about it: try again, when it may work then
    renderProblem(text, reason = '') {
        const action = RETRY.has(reason) ? `<button type="button" class="btn btn--secondary" data-rp-retry data-i18n="analysis.tryAgain">${esc(t('analysis.tryAgain'))}</button>` : '';
        const place = {'garmin-not-connected': 'place.garminFile', 'intervals-not-connected': 'place.intervalsFile'}[reason];
        const body = place ? linkedText(place, '#settings/connectors', 'connectors.title') : esc(text);
        this.querySelector('.rp-body').innerHTML = `<div class="rp-problem card"><p>${body}</p>${action}</div>`;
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
            <section class="rp-cards"></section>
            <ride-crop class="rp-crop"></ride-crop>`;
        this.setupCrop();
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
        if(!this.run && familyOf(this.summary) === 'cycling' && RidePage.source?.bikes) {
            const bike = document.createElement('bike-card');
            this.querySelector('.rp-cards').append(bike);
            bike.data = {rideId: this.rideId, load: RidePage.source.bikes, choose: RidePage.source.setRideBike};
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
