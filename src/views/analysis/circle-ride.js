// @ts-check
//
// <circle-ride>: a ride someone shared in a circle, read-only, on the ride
// page (#ride=circle:…). Its figures show at once; with a file, the file is
// fetched from the rider's own file servers and opened here: its curves and
// its route, as far as they were shared. Under it the circle's comments; on
// the rider's own ride also Take back. The file gets the analysis of the
// rider's own ride page, read-only: intervals, insights, a run's splits and
// dynamics, the cards. Zones, IF and W′ only with the thresholds the other
// shared (never this rider's own); nothing compared with this rider's history.
//

import { xf } from '../../functions.js';
import { shareCircles, refreshCircles } from '../../daft-backend/index.js';
import { readRide } from '../../training/fit-records.js';
import { analyseRun, isRunSport, withPace, fmtPace } from '../../analysis/run.js';
import { analyseRide } from '../../analysis/ride.js';
import { t, onLocaleChange, dateLocale } from '../../i18n/index.js';
import { esc, sportLabel } from '../training/format.js';
import { findCircleRide, commentsOn, fmtDate, imperial, whoOf, circleOf, statsOf, isNote, photoUrl } from '../circle-rides.js';
import { openPhotoViewer } from '../media-strip.js';

/** A post's or ride's photos (an older post: its one photo). @param {any} x */
const photosOf = x => (x?.photos?.length ? x.photos : x?.photo ? [x.photo] : []);

/** Thumbnails of photos `from` on, each opening full screen. @param {any[]} photos @param {number} [from] */
const galleryHtml = (photos, from = 0) => (photos.length > from ? `<div class="cr-gallery">${photos.slice(from).map((p, k) =>
    `<button type="button" class="cr-thumb" data-cr-photo="${from + k}" aria-label="${esc(t('media.photoOf', {n: from + k + 1, of: photos.length}))}"><img data-cr-thumb="${from + k}" width="${p.w}" height="${p.h}" alt=""></button>`).join('')}</div>` : '');
import { placeRiderMenu } from '../rider-pill.js';
import { answer, readRoute, groupRideHtml, unplanGroupRide } from '../group-rides.js';
import { challengeHtml, join } from '../circle-challenges.js';
import { confirmAction } from '../confirm.js';
import './ride-chart.js';
import '../charts/route-map.js';
import './ride-insights.js';
import './run-insights.js';
import './interval-table.js';
import './ride-cards.js';
import './run-cards.js';
import { trackOf } from '../../daft-backend/segment-crop.js';
import { elevationProfileSvg } from '../charts/elevation-profile.js';
import { attachMentions, mentionsIn, mentionHtml } from '../mentions.js';

/** @param {any} s */
const hasFix = (s) => Number.isFinite(s.lat) && Number.isFinite(s.lon);

class CircleRidePage extends HTMLElement {
    /** @type {string} */
    rideId = '';
    /** @type {import('../circle-rides.js').CircleRide | import('../circle-rides.js').CircleNote | null} */
    ride = null;
    /** a note's photo, opened */
    photo = '';
    /** @type {'none' | 'loading' | 'failed' | 'ready'} */
    state = 'none';
    /** @type {any} */
    file = null;
    /** a run's analysis, once its file is read @type {any} */
    run = null;

    connectedCallback() {
        this.abort = new AbortController();
        const signal = {signal: this.abort.signal};
        this.addEventListener('click', e => {
            const el = /** @type {Element} */ (e.target);
            if(el.closest?.('[data-cr-retry]')) this.load();
            if(el.closest?.('[data-cr-takeback]')) this.takeBack();
            const rsvp = el.closest?.('[data-rsvp]'), ride = this.ride;
            const joining = el.closest?.('[data-join]');
            if(joining && isNote(ride)) this.act(joining, async () => { await join(ride); xf.dispatch('challenges:changed', Date.now()); xf.dispatch('ui:toast', t('ccha.joinedToast')); });
            if(rsvp && isNote(ride)) {
                const to = /** @type {'going' | 'no'} */ (rsvp.getAttribute('data-rsvp'));
                this.act(rsvp, async () => { await answer(ride, to); xf.dispatch('ui:toast', t(to === 'going' ? 'cgroup.inCalendar' : 'cgroup.notGoingSaid')); });
            }
            const pic = el.closest?.('[data-cr-photo]');
            if(pic) return void openPhotoViewer(photosOf(ride), Number(pic.getAttribute('data-cr-photo')), photoUrl);
            const del = el.closest?.('[data-cr-delete]');
            if(del) this.act(del, () => shareCircles.removeComment(del.getAttribute('data-cr-delete') ?? ''));
        }, signal);
        this.addEventListener('submit', async e => {
            e.preventDefault();
            const form = /** @type {HTMLFormElement} */ (e.target), ride = this.ride;
            const box = /** @type {HTMLTextAreaElement} */ (form.elements.namedItem('text'));
            if(!ride || !box.value.trim()) return;
            await this.act(form.querySelector('button'), async () => {
                await shareCircles.addComment(ride, box.value, {mentions: mentionsIn(box)});
                box.value = '';
                box.dataset.mentions = '{}';
            });
        }, signal);
        // opened from a link while the app starts: the rides can be read a moment later
        for(const ev of ['daft:identity', 'circles:changed']) xf.sub(ev, () => {
            if(!this.ride) return this.load();
            this.renderComments();
            const card = this.querySelector('.cg, .cc');
            if(card && isNote(this.ride)) card.outerHTML = this.ride.type === 'challenge' ? challengeHtml(this.ride) : groupRideHtml(this.ride);
        }, signal);
        this._offLocale = onLocaleChange(() => this.render());
        this.load();
        refreshCircles();
    }

    disconnectedCallback() {
        this.abort?.abort();
        this._offLocale?.();
        this._offLocale = null;
    }

    /** One thing at a time; a failure is said. @param {Element | null} button @param {() => Promise<void>} fn */
    async act(button, fn) {
        button?.setAttribute('disabled', '');
        try {
            await fn();
            xf.dispatch('circles:changed', Date.now());
        } catch(err) {
            xf.dispatch('ui:toast', {text: err instanceof Error ? err.message : String(err), tone: 'warn', duration: 8000});
        }
        button?.removeAttribute('disabled');
    }

    async takeBack() {
        const ride = this.ride;
        if(!ride || !await confirmAction({title: t('cride.takeBackTitle'), message: t('cride.takeBackMsg'), confirmLabel: t('share.takeBack'), danger: true})) return;
        await this.act(this.querySelector('[data-cr-takeback]'), async () => {
            await shareCircles.takeBack(ride);
            if(isNote(ride) && ride.type === 'ride') await unplanGroupRide(ride).catch(() => {});
            xf.dispatch('ui:toast', t('share.takenBack'));
            /** @type {HTMLElement | null} */ (this.querySelector('[data-rp-back]'))?.click();
        });
    }

    async load() {
        const ride = this.ride = findCircleRide(this.rideId);
        if(isNote(ride)) {
            if(ride.ride?.route) this.loadRoute(ride.ride.route);
            return this.loadPhoto(ride);
        }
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

    /** A note: its text at once, its photo when it has come. @param {import('../circle-rides.js').CircleNote} note */
    async loadPhoto(note) {
        this.photo = '';
        this.state = note.photo ? 'loading' : 'none';
        this.render();
        if(!note.photo) return;
        try {
            this.photo = await photoUrl(note.photo);
            this.state = 'ready';
        } catch(err) {
            console.warn(':circle-ride :photo', err instanceof Error ? err.message : '');
            this.state = 'failed';
        }
        if(this.isConnected) this.render();
    }

    /** the route of a group ride, on a map @type {{lat: number, lon: number}[] | null} */
    track = null;
    /** @type {'loading' | 'ready' | 'failed'} */
    routeState = 'loading';

    /** @param {{sha256: string, key: string, format: string}} route */
    async loadRoute(route) {
        this.track = null;
        this.routeState = 'loading';
        try {
            this.track = readRoute(await shareCircles.fetchFile(route), `route.${route.format}`).track;
            this.routeState = 'ready';
        } catch(err) {
            console.warn(':circle-ride :route', err instanceof Error ? err.message : '');
            this.routeState = 'failed';
        }
        if(this.isConnected && this.ride) this.render();
    }

    /** the route's elevation profile, when its file has altitude */
    profileHtml() {
        const track = trackOf(this.track ?? []);
        const alts = track.map(p => p.alt).filter(a => a !== null);
        return alts.some(a => a !== alts[0]) ? elevationProfileSvg(track, {label: t('ch.studio.profile')}) : '';
    }

    /** the route's map, or why there is none @param {import('../circle-rides.js').CircleNote} n */
    routeHtml(n) {
        if(!n.ride?.route) return '';
        const body = this.routeState === 'ready' ? `<route-map class="rp-map"></route-map>${this.profileHtml()}`
            : this.routeState === 'failed' ? `<div class="rp-problem"><p>${esc(t('cgroup.routeFailed'))}</p><button type="button" class="btn btn--secondary" data-cr-retry>${esc(t('analysis.tryAgain'))}</button></div>`
            : `<p class="card__note" role="status">${esc(t('cride.loading'))}</p>`;
        return `<section class="card rp-route"><div class="card__head"><h2 class="card__title">${esc(t('analysis.route'))}</h2></div>${body}</section>`;
    }

    /** @param {import('../circle-rides.js').CircleNote} n */
    noteHtml(n) {
        const photo = !n.photo ? '' : this.state === 'ready' ? `<button type="button" class="cr-photo-btn" data-cr-photo="0"><img class="cr-photo" src="${esc(this.photo)}" width="${n.photo.w}" height="${n.photo.h}" alt="${esc(t('cpost.photoBy', {who: whoOf(n)}))}"></button>${galleryHtml(photosOf(n), 1)}`
            : this.state === 'failed' ? `<div class="rp-problem"><p>${esc(t('cpost.photoFailed'))}</p><button type="button" class="btn btn--secondary" data-cr-retry>${esc(t('analysis.tryAgain'))}</button></div>`
            : `<div class="cr-photo cr-photo--wait" style="aspect-ratio:${n.photo.w}/${n.photo.h}" role="status" aria-label="${esc(t('cride.loading'))}"></div>`;
        return `<section class="card cr-note">${n.ride ? groupRideHtml(n) : ''}${n.type === 'challenge' ? challengeHtml(n) : ''}${n.text ? `<p class="cr-note__text">${mentionHtml(n.text, n.mentions, n.circle)}</p>` : ''}${photo}</section>${this.routeHtml(n)}`;
    }

    render() {
        const r = this.ride;
        const typed = this.querySelector('textarea')?.value ?? '';   // the file may arrive while the rider types
        const back = `<button type="button" class="btn btn--icon rp-back" data-rp-back aria-label="${esc(t('analysis.back'))}">
            <svg aria-hidden="true"><use href="#icon-arrow_back"></use></svg></button>`;
        if(isNote(r)) {
            this.innerHTML = `<div class="rp">
                <div class="rp-head cluster">${back}
                    <div class="rp-titles">
                        <h1 class="rp-title">${esc(t(r.type === 'announce' ? 'cpost.announcement' : r.type === 'ride' ? 'cgroup.ride' : r.type === 'challenge' ? 'ccha.challenge' : 'cpost.post'))}</h1>
                        <p class="rp-sub">${esc([whoOf(r), circleOf(r)].filter(Boolean).join(' · '))}<br>
                            ${esc(new Date(r.createdAt * 1000).toLocaleString(dateLocale(), {weekday: 'long', day: 'numeric', month: 'long', hour: '2-digit', minute: '2-digit'}))}</p>
                    </div>
                    <span class="page-head__rider" data-rider-slot></span>
                </div>
                <div class="rp-body">${this.noteHtml(r)}${this.commentsHtml(r)}</div>
            </div>`;
            /** @type {HTMLTextAreaElement} */ (this.querySelector('textarea')).value = typed;
            this.renderComments();
            this.fillGallery(r);
            const map = /** @type {any} */ (this.querySelector('route-map'));
            if(map && this.track) map.setTrack({points: this.track});
            if(this.closest('.page.active')) placeRiderMenu();
            return;
        }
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
                <dl class="df-stat-grid rp-facts">${this.facts(s).map(([k, v]) => `<div><dt>${esc(k)}</dt><dd>${esc(v)}</dd></div>`).join('')}</dl>
                ${s.gear ? `<p class="card__note cr-gear">${esc(t(isRunSport(s.sport) ? 'cride.shoes' : 'cride.bike', {name: s.gear}))}</p>` : ''}
                ${s.notes ? `<section class="card cr-notes"><h2 class="card__title">${esc(t('cride.notes', {who: whoOf(r)}))}</h2><p class="dd-comment__text">${esc(s.notes)}</p></section>` : ''}
                ${photosOf(r).length ? `<section class="card cr-photos">${galleryHtml(photosOf(r))}</section>` : ''}
                <div class="rp-body">${this.bodyHtml(r)}${this.commentsHtml(r)}</div>
            </div>`;
            /** @type {HTMLTextAreaElement} */ (this.querySelector('textarea')).value = typed;
            this.renderComments();
            this.fillGallery(r);
            if(this.state === 'ready') this.draw(r);
        }
        if(this.closest('.page.active')) placeRiderMenu();
    }

    /** The gallery's thumbnails, as their photos come. @param {any} r */
    fillGallery(r) {
        const photos = photosOf(r);
        for(const img of /** @type {NodeListOf<HTMLImageElement>} */ (this.querySelectorAll('img[data-cr-thumb]'))) {
            const p = photos[Number(img.getAttribute('data-cr-thumb'))];
            if(p) photoUrl(p).then(url => { img.src = url; }, () => img.closest('.cr-thumb')?.remove());
        }
    }

    /** The comments, and Take back on the rider's own. @param {import('../circle-rides.js').CircleRide | import('../circle-rides.js').CircleNote} r */
    commentsHtml(r) {
        return `<section class="card">
                        <h2 class="card__title">${esc(t('dialog.comments'))}</h2>
                        <div data-cr-comments></div>
                        <form class="dd-comment-form">
                            <textarea class="input" name="text" rows="2" maxlength="1000" placeholder="${esc(t('cride.commentHint', {circle: circleOf(r)}))}" aria-label="${esc(t('dd.addComment'))}" required></textarea>
                            <button type="submit" class="btn">${esc(t('dialog.send'))}</button>
                        </form>
                    </section>
                    ${shareCircles.isMine(r) ? `<button type="button" class="btn btn--secondary" data-cr-takeback>${esc(t('share.takeBack'))}</button>` : ''}`;
    }

    /** Only the list: not over a comment being typed. */
    renderComments() {
        const box = this.querySelector('[data-cr-comments]');
        if(!box || !this.ride) return;
        const when = (/** @type {number} */ s) => new Date(s * 1000).toLocaleString(dateLocale(), {day: 'numeric', month: 'short', hour: '2-digit', minute: '2-digit'});
        const list = commentsOn(this.ride);
        // opened: no longer marked changed or naming the rider
        shareCircles.markSeen?.(this.ride);
        const typing = /** @type {HTMLTextAreaElement | null} */ (this.querySelector('.dd-comment-form textarea'));
        const ride = this.ride;
        if(typing) attachMentions(typing, () => ride.circle);
        box.innerHTML = list.length === 0 ? `<p class="card__note">${esc(t('cride.noComments'))}</p>` : `<ul class="dd-list dd-comments list-reset">${list.map(c => `
            <li class="list-row dd-comment"><div class="list-row__main">
                <div class="list-row__meta"><b>${esc(whoOf(c))}</b> · ${esc(when(c.createdAt))}</div>
                <div class="dd-comment__text">${mentionHtml(c.text, c.mentions, this.ride?.circle ?? '')}</div></div>
                ${shareCircles.isMine(c) ? `<button type="button" class="btn btn--quiet" data-cr-delete="${esc(c.id)}" aria-label="${esc(t('dd.deleteComment'))}">${esc(t('common.delete'))}</button>` : ''}
            </li>`).join('')}</ul>`;
    }

    /**
     * The figures under the title: what was shared; a run's pace (moving, from its
     * file once read) after its distance.
     * @param {any} s
     * @returns {Array<[string, string]>}
     */
    facts(s) {
        const list = /** @type {Array<[string, string]>} */ (statsOf(s));
        if(!isRunSport(s.sport)) return list;
        const pace = this.run?.pace ?? (s.distanceM > 0 && s.durationS > 0 ? s.durationS / s.distanceM * 1000 : null);
        const out = [...list];
        if(Number.isFinite(pace)) out.splice(Math.min(2, out.length), 0, [t('analysis.pace'), `${fmtPace(/** @type {number} */ (pace))} /km`]);
        if(Number.isFinite(this.run?.gapPace)) out.splice(Math.min(3, out.length), 0, [t('analysis.gap'), `${fmtPace(this.run.gapPace)} /km`]);
        return out;
    }

    /**
     * The analysis of the file, as on the rider's own ride page; with the other's
     * thresholds when shared, else without zones, IF and W′.
     * @param {import('../circle-rides.js').CircleRide} r
     */
    analyse(r) {
        const {samples, pauses = [], laps = []} = this.file;
        const th = r.summary.thresholds ?? {};
        const ftp = th.ftpW ?? (this.file.ftp > 0 ? this.file.ftp : null);
        const run = isRunSport(r.summary.sport) || isRunSport(this.file.sport)
            ? analyseRun(samples, {pauses, thresholdSpeed: th.paceSPerKm > 0 ? 1000 / th.paceSPerKm : null}) : null;
        const day = r.summary.startMs ? new Date(r.summary.startMs).toISOString().slice(0, 10) : null;
        const a = analyseRide({samples, pauses, laps, workout: this.file.workout ?? null, ftp, weight: null,
            wprime: th.wPrimeJ ?? null, cp: th.cpW ?? null, lthr: th.lthrBpm ?? null,
            summaries: [], day, id: this.rideId, gap: run?.series?.gap ?? null, choice: null});
        if(run) for(const iv of [...a.intervals, ...(a.climbs ?? [])]) withPace(iv, samples);
        // worked out from a guess, not the other's FTP or threshold heart rate: left out
        const analysis = {...a,
            ...(ftp ? {} : {powerZones: null, wbal: null, target: null}),
            ...(th.lthrBpm ? {} : {hrZones: null}),
            ...(run ? {wbal: null, powerZones: null, bests: [], durability: [], decoupling: null, ef: null} : {})};
        return {analysis, run, ftp, day};
    }

    /** @param {import('../circle-rides.js').CircleRide} r */
    bodyHtml(r) {
        if(this.state === 'none') return `<p class="card__note">${esc(t('cride.noFile'))}</p>`;
        if(this.state === 'loading') return `<p class="card__note" role="status">${esc(t('cride.loading'))}</p>`;
        if(this.state === 'failed') return `<div class="rp-problem card"><p>${esc(t('cride.failed', {who: whoOf(r)}))}</p>
            <button type="button" class="btn btn--secondary" data-cr-retry>${esc(t('analysis.tryAgain'))}</button></div>`;
        const route = this.file.samples.filter(hasFix).length >= 2;
        const run = isRunSport(r.summary.sport) || isRunSport(this.file.sport);
        return `<section class="card rp-chart"><ride-chart></ride-chart></section>
            <section class="rp-intervals"></section>
            ${route ? `<section class="card rp-route"><div class="card__head"><h2 class="card__title">${esc(t('analysis.route'))}</h2></div><route-map class="rp-map"></route-map></section>`
            : `<p class="card__note">${esc(t('cride.noRoute'))}</p>`}
            <ride-insights class="rp-insights"></ride-insights>
            ${run ? '<run-insights class="rp-insights"></run-insights>' : ''}
            <section class="rp-cards"></section>`;
    }

    /** @param {import('../circle-rides.js').CircleRide} r */
    draw(r) {
        const {samples, pauses = []} = this.file;
        const {analysis: a, run, ftp, day} = this.analyse(r);
        this.run = run;
        const unit = imperial() ? 'mile' : 'km';
        /** @type {any} */
        const chart = this.querySelector('ride-chart');
        chart.data = {samples, analysis: a, ftp, run, unit};
        // a run's moving pace and GAP, now that the file is read
        if(run) this.querySelector('.rp-facts')?.replaceChildren(...this.facts(r.summary).map(([k, v]) =>
            Object.assign(document.createElement('div'), {innerHTML: `<dt>${esc(k)}</dt><dd>${esc(v)}</dd>`})));
        /** @type {any} */
        const table = document.createElement('interval-table');
        this.querySelector('.rp-intervals')?.append(table);
        table.data = {analysis: a, ftp, run: !!run, readOnly: true};
        table.addEventListener('interval-zoom', (/** @type {CustomEvent} */ e) => chart.zoomTo(e.detail.start, e.detail.end));
        chart.addEventListener('ride-chart:pick', (/** @type {CustomEvent} */ e) => table.openAt(e.detail.index));
        // nothing from this rider's own history: it isn't the other's
        /** @type {any} */
        const insights = this.querySelector('ride-insights');
        if(insights) insights.data = {samples, pauses, analysis: a, ftp, summaries: [], day, id: this.rideId, run};
        /** @type {any} */
        const runInsights = this.querySelector('run-insights');
        if(runInsights) runInsights.data = {samples, pauses, run, summaries: [], day, id: this.rideId};
        const cardsAt = this.querySelector('.rp-cards');
        if(run && cardsAt) {
            /** @type {any} */
            const runCards = document.createElement('run-cards');
            runCards.className = 'rp-run-cards';
            cardsAt.append(runCards);
            runCards.data = {run, unit, shoes: null};
            runCards.addEventListener('interval-zoom', (/** @type {CustomEvent} */ e) => chart.zoomTo(e.detail.start, e.detail.end));
        }
        if(cardsAt) {
            /** @type {any} */
            const cards = document.createElement('ride-cards');
            cardsAt.append(cards);
            cards.data = {analysis: a, ftp, wbalSource: null};
            cards.addEventListener('interval-zoom', (/** @type {CustomEvent} */ e) => chart.zoomTo(e.detail.start, e.detail.end));
        }
        /** @type {any} */
        const map = this.querySelector('route-map');
        if(!map) return;
        map.setTrack({points: samples.filter(hasFix), ftp});
        chart.addEventListener('ride-chart:cursor', (/** @type {CustomEvent} */ e) => {
            const s = samples[e.detail?.index];
            map.setCursor(s && hasFix(s) ? {lat: s.lat, lon: s.lon} : null);
        });
    }
}

if(!customElements.get('circle-ride')) customElements.define('circle-ride', CircleRidePage);

export { CircleRidePage };
