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
import { xf } from '../../functions.js';
import { shareCircles, refreshCircles, challenges, daftBackend } from '../../daft-backend/index.js';
import { familyOf } from '../../training/sports.js';
import { t, onLocaleChange, dateLocale } from '../../i18n/index.js';
import { esc, fmtDuration, sportLabelFor } from './format.js';
import { LocalStorageItem } from '../../storage/local-storage.js';
import { openRide } from '../analysis/open-ride.js';
import { circleRideId, circleOf, commentsOn, fmtDate, fmtDistance, whoOf, isNote, photoUrl } from '../circle-rides.js';
import { shrinkPhotos } from '../photo-shrink.js';
import { mediaHtml, fillMedia, openPhotoViewer } from '../media-strip.js';
import { readRide } from '../../training/fit-records.js';
import { answer, planGroupRide, replanGroupRide, readRoute, groupRideHtml, answersHtml } from '../group-rides.js';
import { challengeOf, challengeHtml, challengeArt, challengeTrack, joinHtml, standingsHtml, join } from '../circle-challenges.js';
import '../charts/route-map.js';
import '../challenge-studio.js';
import { riders } from '../../riders.js';
import { isValidAvatar } from '../../avatar.js';
import { CIRCLE_REACTIONS, CIRCLE_PHOTOS_MAX, circlePostCoordinate } from '../../daft-protocol/circles.js';
import { REACT_EMOJI } from '../reactions.js';
import { attachMentions, mentionsIn, mentionHtml } from '../mentions.js';

/** The most of a post's text the feed shows; the rest is a tap away. */
const PREVIEW_CHARS = 220;

/** A post's title: at most this long. */
const TITLE_CHARS = 80;

/**
 * A post's title and its text: a plain post or announcement with more than one
 * line takes its first (short) line as the title. A post that is only a title
 * (one line) is all text.
 * @param {CircleNote} n @returns {{title: string, body: string}}
 */
function splitTitle(n) {
    const text = String(n.text ?? '').trim();
    const [first, ...rest] = text.split('\n');
    const titled = (n.type === 'post' || n.type === 'announce') && rest.join('').trim() !== '' && first.trim().length <= TITLE_CHARS;
    return titled ? {title: first.trim(), body: rest.join('\n').trim()} : {title: '', body: text};
}

/**
 * A post's text from its title and words: the title as its first line, so
 * every app shows it. @param {string} title @param {string} body
 */
const joinTitle = (title, body) => (title && body ? `${title}\n${body}` : title || body);

/**
 * A post's title and the start of its text.
 * @param {CircleNote} n @returns {{title: string, start: string, more: boolean}}
 */
function previewOf(n) {
    const {title, body} = splitTitle(n);
    if(body.length <= PREVIEW_CHARS) return {title, start: body, more: false};
    const cut = body.slice(0, PREVIEW_CHARS);
    const space = cut.lastIndexOf(' ');
    return {title, start: (space > PREVIEW_CHARS * 0.6 ? cut.slice(0, space) : cut).trimEnd(), more: true};
}

/** A post's or ride's photos (an older post: its one photo). @param {CircleRide | CircleNote} x */
const photosOf = x => (x.photos?.length ? x.photos : 'photo' in x && x.photo ? [x.photo] : []);

/**
 * The route a tile can draw: a group ride's route file, a shared ride's .fit.
 * @param {CircleRide | CircleNote} x @returns {{id: string, load: () => Promise<Array<{lat: number, lon: number}>>} | null}
 */
function trackOf(x) {
    if(isNote(x)) {
        const route = x.ride?.route;
        if(x.type === 'challenge') return challengeTrack(x);
        return route ? {id: route.sha256, load: async () => readRoute(await shareCircles.fetchFile(route), `route.${route.format}`).track} : null;
    }
    const file = x.file;
    return file ? {id: file.sha256, load: async () => {
        const bytes = await shareCircles.fetchFile(file);
        return readRide(new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength)).samples.map(s => ({lat: s.lat, lon: s.lon, altitude: s.altitude}));
    }} : null;
}

/** A post's title and the start of its text, with "read more" when there is more. @param {CircleNote} n @param {string} [when] a plain post's time, under its title */
function previewText(n, when = '') {
    const {title, start, more} = previewOf(n);
    return `${title ? `<p class="cf-post__title">${esc(title)}</p>` : ''}
        ${when ? `<p class="cf-post__when">${esc(when)}</p>` : ''}
        ${start ? `<p class="cf-post__text">${mentionHtml(start, n.mentions, n.circle)}${more ? `… <span class="cf-more">${esc(t('cpost.readMore'))}</span>` : ''}</p>` : ''}`;
}

/**
 * Every tile's body: one square of pictures (photos first, then the route on
 * the map with its height profile, then any other picture) beside its words.
 * @param {CircleRide | CircleNote} item @param {number} i @param {string} text @param {{art?: string, badge?: string}} [pics]
 */
function tileHtml(item, i, text, {art = '', badge = ''} = {}) {
    const media = mediaHtml(`m${i}`, {photos: photosOf(item), track: !!trackOf(item), art, badge});
    return `<div class="cf-preview${media ? ' cf-preview--photo' : ''}">${media}<div class="cf-preview__text">${text}</div></div>`;
}


/**
 * The bar under a tile: reactions (with a picker when open), comments, and,
 * for a group ride still to come, going or not.
 * @param {CircleRide | CircleNote} item @param {number} i @param {number} comments @param {boolean} picking
 */
function barHtml(item, i, comments, picking) {
    const all = shareCircles.reactions?.().get(circlePostCoordinate(item)) ?? [];
    const mine = all.find(r => shareCircles.isMine(/** @type {any} */ (r)))?.react ?? null;
    /** @type {Map<string, number>} */
    const counts = new Map();
    for(const r of all) counts.set(r.react, (counts.get(r.react) ?? 0) + 1);
    // most given first, stacked; none yet: a thumb to give the first
    const shown = CIRCLE_REACTIONS.filter(k => counts.has(k)).sort((a, b) => (counts.get(b) ?? 0) - (counts.get(a) ?? 0));
    const name = (/** @type {string} */ k) => t(`cbar.react.${k}`);
    const summary = shown.length
        ? `<span class="cf-stack" aria-hidden="true">${shown.map(k => `<span class="cf-stack__e">${REACT_EMOJI[k]}</span>`).join('')}</span><span class="cf-stack__n">${all.length}</span>`
        : '<svg class="cf-bar__icon" aria-hidden="true"><use href="#icon-thumb_up"></use></svg>';
    // open: each one with how many gave it; a tap gives it (the same again takes it back)
    const picker = picking ? `<div class="cf-bar__pick cluster" role="group" aria-label="${esc(t('cbar.react'))}">${CIRCLE_REACTIONS.map(k =>
        `<button type="button" class="cf-bar__emoji" data-react="${k}" aria-pressed="${mine === k}" aria-label="${esc(t('cbar.reactWith', {name: name(k)}))}${counts.has(k) ? ` (${counts.get(k)})` : ''}" title="${esc(name(k))}"><span aria-hidden="true">${REACT_EMOJI[k]}</span>${counts.has(k) ? `<span class="cf-bar__num">${counts.get(k)}</span>` : ''}</button>`).join('')}</div>` : '';
    const end = isNote(item) && item.ride ? answersHtml(item) : isNote(item) && item.type === 'challenge' ? joinHtml(item) : '';
    return `<div class="cf-barwrap" data-item="${i}"><div class="cf-bar">
        <button type="button" class="cf-bar__btn${mine ? ' is-mine' : ''}" data-react-open aria-expanded="${picking}"
            aria-label="${esc(all.length ? t('cbar.reactions', {n: all.length}) : t('cbar.react'))}">${summary}</button>
        <button type="button" class="cf-bar__btn" data-open aria-label="${esc(t('cbar.comments', {n: comments}))}"><svg class="notes-icon" aria-hidden="true"><use href="#icon-chat_bubble"></use></svg>${comments || ''}</button>
        ${end ? `<span class="cf-bar__end">${end}</span>` : ''}
    </div>${picker}</div>`;
}

/**
 * The avatar: this rider's own photo on their posts, a member's the photo they
 * put in the circle (loaded after), else the first letter.
 * @param {{author?: string}} item @param {string} who
 */
function avatarHtml(item, who) {
    const mine = item.author ? shareCircles.isMine?.(/** @type {any} */ (item)) : false;
    const photo = mine ? riders.current()?.avatar : null;
    if(isValidAvatar(photo)) return `<img src="${photo}" alt="">`;
    const theirs = !mine && item.author ? shareCircles.avatarOf?.(item.author) : null;
    return theirs ? `<img data-avatar="${esc(item.author)}" alt=""><span class="af-avatar__letter">${esc(who.charAt(0).toUpperCase())}</span>` : esc(who.charAt(0).toUpperCase());
}

/** Members' photos, as they come; the letter stays if one can't be had. @param {ParentNode} root */
function fillAvatars(root) {
    for(const img of /** @type {NodeListOf<HTMLImageElement>} */ (root.querySelectorAll('img[data-avatar]'))) {
        const file = shareCircles.avatarOf?.(img.getAttribute('data-avatar') ?? '');
        if(!file) { img.remove(); continue; }
        photoUrl(file).then(url => { img.src = url; img.nextElementSibling?.remove(); }, () => img.remove());
    }
}

/** @typedef {import('../../daft-backend/share-circles.js').CircleRide} CircleRide */
/** @typedef {import('../../daft-backend/share-circles.js').CircleNote} CircleNote */

/** When it happened: a ride's start, a note's writing. @param {CircleRide | CircleNote} x */
const timeOf = x => (isNote(x) ? (x.postedAt ?? x.createdAt) * 1000 : x.summary.startMs);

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
            if(view === 'circles' || view === 'following') refreshCircles();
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
        for(const ev of ['db:page', 'circles:changed', 'daft:identity', 'follows:changed']) xf.sub(ev, () => this.render(), signal);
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
        // Following: its own feed, once the rider follows someone
        const following = (daftBackend?.getFollows?.() ?? []).length > 0;
        const want = feedChoice.get();
        const view = inCircle && want === 'circles' ? 'circles' : following && want === 'following' ? 'following' : 'mine';
        this.closest('training-page')?.setAttribute('data-feed', view);
        this.hidden = !inCircle && !following;
        const chosen = chosenCircle(circles);
        const name = circles.find(c => c.id === chosen)?.name;
        const opt = (/** @type {string} */ id, /** @type {string} */ label) => `<option value="${esc(id)}" ${chosen === id ? 'selected' : ''}>${esc(label)}</option>`;
        this.innerHTML = inCircle || following ? `<div class="segmented" role="group" aria-label="${esc(t('cfeed.which'))}">
            ${option('data-feed-view', 'mine', t('cfeed.mine'), view === 'mine')}
            ${inCircle ? `<span class="fs-circles">
                ${option('data-feed-view', 'circles', name ?? t('cfeed.circles'), view === 'circles')}
                <span class="fs-chev" aria-hidden="true"></span>
                <select class="fs-pick" data-circle-choose aria-label="${esc(t('cfeed.choose'))}">${opt('all', t('cfeed.all'))}${circles.map(c => opt(c.id, c.name)).join('')}</select>
            </span>` : ''}
            ${following ? option('data-feed-view', 'following', t('follow.tabFollowing'), view === 'following') : ''}</div>` : '';
    }
}

class CircleFeed extends HTMLElement {
    connectedCallback() {
        this.shown = PAGE;
        this.abort = new AbortController();
        const signal = {signal: this.abort.signal};
        this.innerHTML = '<div data-compose></div><div data-list></div>';
        this.addEventListener('studio:close', () => this.compose(false), signal);
        this.addEventListener('studio:classic', () => this.compose(false), signal);
        this.addEventListener('click', e => {
            const el = /** @type {Element} */ (e.target);
            if(el.closest?.('[data-post-open]')) return this.compose(true);
            if(el.closest?.('[data-ride-open]')) return this.compose(true, 'ride');
            if(el.closest?.('[data-challenge-open]')) return this.compose(true, 'challenge');
            // a tile's pictures: a photo full screen, the route opens the post
            const pic = el.closest?.('[data-ms-photo]');
            const strip = el.closest?.('[data-media]');
            if(strip) {
                const i = Number(strip.getAttribute('data-media')?.slice(1));
                if(pic) return void openPhotoViewer(photosOf(this.items[i]), Number(pic.getAttribute('data-ms-photo')), photoUrl);
                if(el.closest('[data-ms-map]') || el.closest('[data-ms-art]')) return this.open(String(i));
                return;
            }
            const bar = el.closest?.('[data-item]');
            if(bar) {
                const i = Number(bar.getAttribute('data-item'));
                const reacting = el.closest('[data-react]');
                if(reacting) return this.react(reacting);
                if(el.closest('[data-react-open]')) { this.picking = this.picking === i ? null : i; return this.render(); }
                if(el.closest('[data-open]')) return this.open(String(i));
                const rsvp = el.closest('[data-rsvp]');
                if(rsvp) return this.answer(rsvp);
                const joining = el.closest('[data-join]');
                if(joining) return this.join(joining);
                return;   // the bar itself: not a tap on the post
            }
            // the writer's own: edit, pin or unpin
            const menu = el.closest?.('[data-menu]');
            if(menu) { const i = Number(menu.getAttribute('data-menu')); this.menu = this.menu === i ? null : i; return this.render(); }
            const fixing = el.closest?.('[data-edit-challenge]');
            if(fixing) return this.studio(challengeOf(/** @type {CircleNote} */ (this.items[Number(fixing.getAttribute('data-edit-challenge'))]))?.coordinate);
            const editing = el.closest?.('[data-edit]');
            if(editing) return this.compose(true, 'edit', Number(editing.getAttribute('data-edit')));
            const pinning = el.closest?.('[data-pin]');
            if(pinning) return this.pin(Number(pinning.getAttribute('data-pin')));
            if(el.closest?.('.cf-menu')) return;
            const joining = el.closest?.('[data-join]');
            if(joining) return this.join(joining);
            if(el.closest?.('[data-post-cancel]')) return this.compose(false);
            if(el.closest?.('[data-challenge-studio]')) return this.studio();
            const rsvp = el.closest?.('[data-rsvp]');
            if(rsvp) return this.answer(rsvp);
            const note = el.closest?.('[data-note]');
            if(note) return this.open(note.getAttribute('data-note'));
            if(!el.closest?.('[data-more]')) return;
            this.shown += PAGE;
            this.render();
        }, signal);
        this.addEventListener('keydown', e => {
            const note = /** @type {Element} */ (e.target).closest?.('[data-note]');
            if(note && note === e.target && (e.key === 'Enter' || e.key === ' ')) { e.preventDefault(); this.open(note.getAttribute('data-note')); }
        }, signal);
        this.addEventListener('change', e => {
            if(/** @type {HTMLSelectElement} */ (e.target).name === 'circle') this.showAnnounce();
        }, signal);
        this.addEventListener('submit', e => { e.preventDefault(); this.send(/** @type {HTMLFormElement} */ (e.target)); }, signal);
        xf.sub('feed:circle', () => { this.shown = PAGE; this.render(); }, signal);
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

    /** what the list shows, in order: announcements first @type {(CircleRide | CircleNote)[]} */
    items = [];
    /** the new-post box is open */
    writing = false;

    /** Going or not, from the card. @param {Element} button */
    async answer(button) {
        const n = /** @type {CircleNote | undefined} */ (this.items[Number(button.closest('[data-note]')?.getAttribute('data-note'))]);
        const to = /** @type {'going' | 'no'} */ (button.getAttribute('data-rsvp'));
        if(!n) return;
        button.setAttribute('disabled', '');
        try {
            await answer(n, to);
            xf.dispatch('ui:toast', t(to === 'going' ? 'cgroup.inCalendar' : 'cgroup.notGoingSaid'));
        } catch(err) {
            xf.dispatch('ui:toast', {text: err instanceof Error ? err.message : String(err), tone: 'warn', duration: 8000});
        }
        xf.dispatch('circles:changed', Date.now());
    }

    /** Join, from the card. @param {Element} button */
    async join(button) {
        const n = /** @type {CircleNote | undefined} */ (this.items[Number(button.closest('[data-note]')?.getAttribute('data-note'))]);
        if(!n) return;
        button.setAttribute('disabled', '');
        try {
            await join(n);
            xf.dispatch('challenges:changed', Date.now());
            xf.dispatch('ui:toast', t('ccha.joinedToast'));
        } catch(err) {
            xf.dispatch('ui:toast', {text: err instanceof Error ? err.message : String(err), tone: 'warn', duration: 8000});
        }
        xf.dispatch('circles:changed', Date.now());
    }

    /** the tile whose reaction picker is open, by its place in the list @type {number | null} */
    picking = null;

    /** A reaction from the picker: the same one again takes it back. @param {Element} button */
    async react(button) {
        const i = Number(button.closest('[data-item]')?.getAttribute('data-item'));
        const item = this.items[i];
        const to = /** @type {import('../../daft-protocol/circles.js').CircleReact} */ (button.getAttribute('data-react'));
        if(!item) return;
        this.picking = null;
        button.setAttribute('disabled', '');
        try {
            await shareCircles.react(item, button.getAttribute('aria-pressed') === 'true' ? 'none' : to);
        } catch(err) {
            xf.dispatch('ui:toast', {text: err instanceof Error ? err.message : String(err), tone: 'warn', duration: 8000});
        }
        xf.dispatch('circles:changed', Date.now());
    }

    /** the tile whose menu (edit, pin) is open @type {number | null} */
    menu = null;

    /** Pins one of the rider's posts on top, or unpins it. @param {number} i */
    async pin(i) {
        const n = this.items[i];
        this.menu = null;
        if(!n || !isNote(n)) return;
        try {
            await shareCircles.edit(n, {pinned: n.type !== 'announce'});
            xf.dispatch('ui:toast', t(n.type === 'announce' ? 'cpost.unpinned' : 'cpost.pinned'));
        } catch(err) {
            xf.dispatch('ui:toast', {text: err instanceof Error ? err.message : String(err), tone: 'warn', duration: 8000});
        }
        xf.dispatch('circles:changed', Date.now());
    }

    /** @param {string | null | undefined} i */
    open(i) {
        const item = i ? this.items[Number(i)] : null;
        if(item) shareCircles.markSeen?.(item);
        if(item) openRide(circleRideId(item), 'training');
    }

    render() {
        const circles = activeCircles();
        const list = /** @type {HTMLElement} */ (this.querySelector('[data-list]'));
        const box = /** @type {HTMLElement} */ (this.querySelector('[data-compose]'));
        if(!list || !box) return;
        if(circles.length === 0) { this.items = []; list.innerHTML = box.innerHTML = ''; this.writing = false; return; }
        const chosen = chosenCircle(circles);
        const mine = (/** @type {{circle: string}} */ x) => chosen === 'all' || x.circle === chosen;
        const notes = shareCircles.notes().filter(mine);
        // announcements, then group rides still to come, soonest first; the rest by time
        const ahead = (/** @type {CircleNote} */ n) => n.type === 'ride' && (n.ride?.startAt ?? 0) > Date.now() - 3 * 3600_000;
        const coming = notes.filter(ahead).sort((a, b) => (a.ride?.startAt ?? 0) - (b.ride?.startAt ?? 0));
        const pinned = [...notes.filter(n => n.type === 'announce'), ...coming];
        const rest = [...shareCircles.rides().filter(mine), ...notes.filter(n => n.type !== 'announce' && !ahead(n))].sort((a, b) => timeOf(b) - timeOf(a));
        this.items = [...pinned, ...rest];
        const comments = shareCircles.comments();
        const shown = Math.max(this.shown ?? PAGE, pinned.length + PAGE);
        const left = this.items.length - shown;
        if(!this.writing) box.innerHTML = `<div class="cluster"><button type="button" class="btn btn--secondary cf-new" data-post-open>${esc(t('cpost.new'))}</button>
            ${this.mayIn(chosen === 'all' ? circles : circles.filter(c => c.id === chosen), 'rides').length ? `<button type="button" class="btn btn--secondary cf-new" data-ride-open>${esc(t('cgroup.new'))}</button>` : ''}
            ${this.mayIn(chosen === 'all' ? circles : circles.filter(c => c.id === chosen), 'challenges').length ? `<button type="button" class="btn btn--secondary cf-new" data-challenge-open>${esc(t('ccha.new'))}</button>` : ''}</div>`;
        list.innerHTML = `${this.items.length === 0 ? `<p class="card__note">${esc(t('cfeed.none'))}</p>` : `
            <ol class="af-list list-reset">${this.items.slice(0, shown).map((r, i) => (isNote(r) ? this.noteHtml(r, i, commentsOn(r, comments)) : this.rowHtml(r, i, commentsOn(r, comments)))).join('')}</ol>`}
            ${left > 0 ? `<button type="button" class="btn btn--secondary af-more" data-more>${esc(t('feed.showMore', {count: left}))}</button>` : ''}`;
        this.items.slice(0, shown).forEach((x, i) => fillMedia(list, `m${i}`, {photos: photosOf(x), track: trackOf(x), urlOf: photoUrl}));
        fillAvatars(list);
    }

    /**
     * The circles of these where this rider may do this.
     * @template {{id: string}} C @param {C[]} circles @param {'announce' | 'rides' | 'challenges'} what @returns {C[]}
     */
    mayIn(circles, what) {
        return circles.filter(c => {
            const me = shareCircles.get(c.id)?.members?.find(m => m.status === 'member' && shareCircles.isMine({author: m.pubkey}))?.pubkey;
            return !!me && shareCircles.may(c.id, me, what);
        });
    }

    /** A note in the list: a post, an announcement (pinned), a group ride or a challenge, all one tile. @param {CircleNote} n @param {number} i @param {import('../../daft-backend/share-circles.js').CircleComment[]} notes */
    noteHtml(n, i, notes) {
        const item = n, who = whoOf(n), count = notes.length, latest = notes.at(-1);
        const when = new Date((n.postedAt ?? n.createdAt) * 1000).toLocaleString(dateLocale(), {weekday: 'short', day: 'numeric', month: 'short', hour: '2-digit', minute: '2-digit'});
        const kind = t(n.type === 'announce' ? 'cpost.announcement' : n.type === 'ride' ? 'cgroup.ride' : n.type === 'challenge' ? 'ccha.challenge' : 'cpost.post');
        const text = n.ride ? `${groupRideHtml(n, true)}${previewText(n)}`
            : n.type === 'challenge' ? `${challengeHtml(n, true)}${previewText(n)}`
            : previewText(n, when);
        return `<li><article class="card cf-post${n.type === 'announce' ? ' cf-post--pinned' : n.type === 'ride' ? ' cf-post--ride' : n.type === 'challenge' ? ' cf-post--challenge' : ''}" data-note="${i}" tabindex="0" role="link"
            aria-label="${esc(t('cpost.openAria', {kind, who, date: when}))}">
            ${this.headHtml(n, i, who, n.type !== 'post' ? kind : '')}
            ${tileHtml(n, i, text, n.type === 'challenge' ? challengeArt(n) : {})}
            ${n.type === 'challenge' ? standingsHtml(n) : ''}
            ${latest ? `<p class="cf-post__foot"><span class="af-latest cf-latest"><span class="af-latest__who">${esc(whoOf(latest))}:</span> ${mentionHtml(latest.text, latest.mentions, item.circle)}</span></p>` : ''}
            ${barHtml(n, i, count, this.picking === i)}
        </article></li>`;
    }

    /**
     * A tile's head: who, what (a badge), a pin when pinned, the circle, and
     * for the rider's own notes a menu: edit, pin or unpin.
     * @param {CircleRide | CircleNote} item @param {number} i @param {string} who @param {string} kind '' for no badge
     */
    headHtml(item, i, who, kind) {
        const note = isNote(item) ? item : null;
        const mine = !!note && shareCircles.isMine(note);
        const canPin = mine && (note?.type === 'post' || note?.type === 'announce') && shareCircles.may(note.circle, note.author, 'announce');
        const open = this.menu === i;
        return `<div class="af-head cluster">
                <span class="af-avatar" aria-hidden="true">${avatarHtml(item, who)}</span>
                <span class="af-who">${esc(who)}</span>
                ${kind ? `<span class="cf-badge">${esc(kind)}</span>` : ''}
                ${note?.type === 'announce' ? `<svg class="cf-pin" role="img" aria-label="${esc(t('cpost.isPinned'))}"><use href="#icon-keep-fill"></use></svg>` : ''}
                <span class="cf-circle">${esc(circleOf(item))}</span>
                ${shareCircles.isMentioned?.(item) ? `<span class="cf-mention" role="img" aria-label="${esc(t('mention.marker'))}">@</span>` : ''}
                ${note && shareCircles.isUpdated?.(note) ? `<span class="cf-updated">${esc(t('cpost.updated'))}</span>` : note?.postedAt ? `<span class="cf-edited">${esc(t('cpost.edited'))}</span>` : ''}
                ${mine ? `<button type="button" class="btn btn--icon cf-menu-btn" data-menu="${i}" aria-expanded="${open}" aria-label="${esc(t('cpost.options'))}"><svg aria-hidden="true"><use href="#icon-more_vert"></use></svg></button>` : ''}
            </div>
            ${open ? `<div class="cf-menu cluster" role="group" aria-label="${esc(t('cpost.options'))}">
                <button type="button" class="btn btn--secondary" data-edit="${i}"><svg aria-hidden="true"><use href="#icon-edit"></use></svg> ${esc(t('cpost.edit'))}</button>
                ${note?.type === 'challenge' && note.challenge?.pubkey === note.author && challengeOf(note)?.spec ? `<button type="button" class="btn btn--secondary" data-edit-challenge="${i}"><svg aria-hidden="true"><use href="#icon-edit"></use></svg> ${esc(t('cpost.editChallenge'))}</button>` : ''}
                ${canPin ? `<button type="button" class="btn btn--secondary" data-pin="${i}">${note?.type === 'announce' ? '<svg aria-hidden="true"><use href="#icon-keep_off"></use></svg>' : '<svg aria-hidden="true"><use href="#icon-keep"></use></svg>'} ${esc(t(note?.type === 'announce' ? 'cpost.unpin' : 'cpost.pinIt'))}</button>` : ''}
            </div>` : ''}`;
    }

    /** Opens the Challenge Studio in the compose box, posting to the chosen circle (or editing one of the rider's). @param {string} [edit] */
    studio(edit) {
        this.writing = true;
        this.menu = null;
        const box = /** @type {HTMLElement} */ (this.querySelector('[data-compose]'));
        const picked = /** @type {HTMLSelectElement | null} */ (box.querySelector('[name="circle"]'));
        const circle = picked?.value || chosenCircle(this.mayIn(activeCircles(), 'challenges'))?.id || '';
        box.innerHTML = `<div class="card cf-compose"><challenge-studio data-circle="${esc(circle)}"${edit ? ` data-edit="${esc(edit)}"` : ''}></challenge-studio></div>`;
        if(edit) box.scrollIntoView?.({block: 'nearest'});
    }

    /**
     * Opens or closes the new-post box, or the group ride or challenge one, or
     * the box to edit the rider's own post at `at`.
     * @param {boolean} on @param {'post' | 'ride' | 'challenge' | 'edit'} [kind] @param {number} [at]
     */
    compose(on, kind = 'post', at = -1) {
        this.writing = on;
        this.menu = null;
        const box = /** @type {HTMLElement} */ (this.querySelector('[data-compose]'));
        if(!on) { this.render(); return; }
        if(kind === 'edit') { this.editBox(box, at); return; }
        const active = activeCircles(), chosen = chosenCircle(active);
        const circles = kind === 'ride' ? this.mayIn(active, 'rides') : kind === 'challenge' ? this.mayIn(active, 'challenges') : active;
        const only = chosen !== 'all' ? circles.find(c => c.id === chosen) : circles.length === 1 ? circles[0] : null;
        const where = only ? `<input type="hidden" name="circle" value="${esc(only.id)}"><p class="card__note">${esc(t('cpost.inCircle', {circle: only.name}))}</p>`
            : `<label class="cf-compose__row"><span>${esc(t('cpost.circle'))}</span> <select class="input" name="circle">${circles.map(c => `<option value="${esc(c.id)}">${esc(c.name)}</option>`).join('')}</select></label>`;
        const buttons = `<p class="card__note" data-post-status role="status"></p>
            <div class="cluster">
                <button type="submit" class="btn btn--primary">${esc(t(kind === 'ride' ? 'cgroup.send' : kind === 'challenge' ? 'ccha.send' : 'cpost.send'))}</button>
                <button type="button" class="btn btn--secondary" data-post-cancel>${esc(t('common.cancel'))}</button>
            </div>`;
        if(kind === 'challenge') {
            const defs = challenges.definitions();
            const make = `<button type="button" class="btn btn--secondary" data-challenge-studio>${esc(t('ccha.make'))}</button>`;
            box.innerHTML = `<form class="card cf-compose" data-post-form data-kind="challenge">
                <h2 class="card__title">${esc(t('ccha.new'))}</h2>
                ${circles.length ? `<div class="cluster">${make}</div>` : ''}
                ${where}
                ${defs.length ? `<label class="cf-compose__row"><span>${esc(t('ccha.which'))}</span> <select class="input" name="challenge">${defs.map(c =>
                    `<option value="${esc(c.coordinate)}">${esc(`${c.rules.title} · ${t(`ch.tier.${c.rules.tier}`)}`)}</option>`).join('')}</select></label>
                <textarea class="input" name="text" rows="2" maxlength="4000" aria-label="${esc(t('ccha.note'))}" placeholder="${esc(t('ccha.note'))}"></textarea>
                ${buttons}` : `<p class="card__note">${esc(t('ccha.none'))}</p>
                <div class="cluster"><button type="button" class="btn btn--secondary" data-post-cancel>${esc(t('common.cancel'))}</button></div>`}
            </form>`;
            this.mentionBox(box);
            return;
        }
        if(kind === 'ride') {
            const soon = new Date(Date.now() + 86400_000);
            soon.setHours(9, 0, 0, 0);
            const local = new Date(soon.getTime() - soon.getTimezoneOffset() * 60_000).toISOString().slice(0, 16);
            box.innerHTML = `<form class="card cf-compose" data-post-form data-kind="ride">
                <h2 class="card__title">${esc(t('cgroup.new'))}</h2>
                ${where}
                <label class="cf-compose__row"><span>${esc(t('cgroup.title'))}</span> <input class="input" name="title" maxlength="120" required></label>
                <label class="cf-compose__row"><span>${esc(t('cgroup.start'))}</span> <input class="input" type="datetime-local" name="start" value="${local}" required></label>
                <label class="cf-compose__row"><span>${esc(t('cgroup.place'))}</span> <input class="input" name="place" maxlength="200"></label>
                <textarea class="input" name="text" rows="2" maxlength="4000" aria-label="${esc(t('cgroup.note'))}" placeholder="${esc(t('cgroup.note'))}"></textarea>
                <label class="cf-compose__row"><span>${esc(t('cgroup.route'))}</span> <input type="file" name="route" accept=".gpx,.tcx,.fit,application/gpx+xml,application/octet-stream"></label>
                ${buttons}
            </form>`;
            /** @type {HTMLElement} */ (box.querySelector('[name=title]')).focus();
            this.mentionBox(box);
            return;
        }
        box.innerHTML = `<form class="card cf-compose" data-post-form>
            <h2 class="card__title">${esc(t('cpost.new'))}</h2>
            ${only ? `<input type="hidden" name="circle" value="${esc(only.id)}"><p class="card__note">${esc(t('cpost.inCircle', {circle: only.name}))}</p>`
                : `<label class="cf-compose__row"><span>${esc(t('cpost.circle'))}</span> <select class="input" name="circle">${circles.map(c => `<option value="${esc(c.id)}">${esc(c.name)}</option>`).join('')}</select></label>`}
            <label class="cf-compose__row"><span>${esc(t('cpost.title'))}</span> <input class="input" name="title" maxlength="${TITLE_CHARS}"></label>
            <textarea class="input" name="text" rows="3" maxlength="4000" aria-label="${esc(t('cpost.text'))}" placeholder="${esc(t('cpost.text'))}"></textarea>
            <label class="cf-compose__row"><span>${esc(t('cpost.photo'))}</span> <input type="file" name="photo" accept="image/*" multiple></label>
            <label class="rm--check" data-announce><input type="checkbox" name="announce"> <span>${esc(t('cpost.pin'))}</span></label>
            <p class="card__note" data-post-status role="status"></p>
            <div class="cluster">
                <button type="submit" class="btn btn--primary">${esc(t('cpost.send'))}</button>
                <button type="button" class="btn btn--secondary" data-post-cancel>${esc(t('common.cancel'))}</button>
            </div>
        </form>`;
        this.showAnnounce();
        this.mentionBox(box);
        /** @type {HTMLElement} */ (box.querySelector('textarea')).focus();
    }

    /**
     * The box to edit one of the rider's posts: its words (a group ride's
     * title, start and meeting place too). Its photos, route and challenge stay.
     * @param {HTMLElement} box @param {number} at
     */
    editBox(box, at) {
        const n = this.items[at];
        if(!n || !isNote(n) || !shareCircles.isMine(n)) { this.writing = false; this.render(); return; }
        const r = n.ride;
        // a plain post or announcement: its title apart, as the feed shows it
        const plain = n.type === 'post' || n.type === 'announce';
        const {title, body} = plain ? splitTitle(n) : {title: '', body: n.text};
        const local = r ? new Date(r.startAt - new Date(r.startAt).getTimezoneOffset() * 60_000).toISOString().slice(0, 16) : '';
        box.innerHTML = `<form class="card cf-compose" data-post-form data-kind="edit" data-at="${at}">
            <h2 class="card__title">${esc(t('cpost.editTitle'))}</h2>
            <p class="card__note">${esc(t('cpost.inCircle', {circle: circleOf(n)}))}</p>
            ${r ? `<label class="cf-compose__row"><span>${esc(t('cgroup.title'))}</span> <input class="input" name="title" maxlength="120" required value="${esc(r.title)}"></label>
            <label class="cf-compose__row"><span>${esc(t('cgroup.start'))}</span> <input class="input" type="datetime-local" name="start" value="${local}" required></label>
            <label class="cf-compose__row"><span>${esc(t('cgroup.place'))}</span> <input class="input" name="place" maxlength="200" value="${esc(r.place)}"></label>` : ''}
            ${plain ? `<label class="cf-compose__row"><span>${esc(t('cpost.title'))}</span> <input class="input" name="title" maxlength="${TITLE_CHARS}" value="${esc(title)}"></label>` : ''}
            <textarea class="input" name="text" rows="3" maxlength="4000" aria-label="${esc(t('cpost.text'))}" placeholder="${esc(t('cpost.text'))}">${esc(body)}</textarea>
            ${photosOf(n).length ? `<div class="cf-editpics">${photosOf(n).map((p, j) => `<label class="cf-editpic"><img data-editpic="${j}" alt="${esc(t('media.photoOf', {n: j + 1, of: photosOf(n).length}))}">
                <span><input type="checkbox" name="keep" value="${esc(p.sha256)}" checked> ${esc(t('cpost.keepPhoto'))}</span></label>`).join('')}</div>` : ''}
            <label class="cf-compose__row"><span>${esc(t('cpost.addPhotos'))}</span> <input type="file" name="photo" accept="image/*" multiple></label>
            ${r?.route || n.challenge ? `<p class="card__note">${esc(t('cpost.editKeeps'))}</p>` : ''}
            <p class="card__note" data-post-status role="status"></p>
            <div class="cluster">
                <button type="submit" class="btn btn--primary">${esc(t('cpost.save'))}</button>
                <button type="button" class="btn btn--secondary" data-post-cancel>${esc(t('common.cancel'))}</button>
            </div>
        </form>`;
        for(const img of /** @type {NodeListOf<HTMLImageElement>} */ (box.querySelectorAll('img[data-editpic]'))) {
            const p = photosOf(n)[Number(img.getAttribute('data-editpic'))];
            if(p) photoUrl(p).then(url => { img.src = url; }, () => {});
        }
        attachMentions(/** @type {HTMLTextAreaElement} */ (box.querySelector('textarea')), () => n.circle, n.mentions ?? []);
        box.scrollIntoView?.({block: 'nearest'});
        /** @type {HTMLElement} */ (box.querySelector(r ? '[name=title]' : 'textarea')).focus();
    }

    /** Saves an edited post. @param {HTMLFormElement} form */
    async sendEdit(form) {
        const n = this.items[Number(form.getAttribute('data-at'))];
        const fd = new FormData(form);
        const status = /** @type {HTMLElement} */ (form.querySelector('[data-post-status]'));
        const button = /** @type {HTMLButtonElement} */ (form.querySelector('[type=submit]'));
        if(!n || !isNote(n)) return;
        const body = String(fd.get('text') ?? '').trim();
        const text = n.ride ? body : joinTitle(String(fd.get('title') ?? '').trim(), body);
        const had = photosOf(n), keep = /** @type {string[]} */ (fd.getAll('keep')), files = /** @type {File[]} */ (fd.getAll('photo')).filter(f => f?.size);
        if(keep.length + files.length > CIRCLE_PHOTOS_MAX) { status.textContent = t('cpost.tooManyPhotos', {n: CIRCLE_PHOTOS_MAX}); return; }
        /** @type {{text: string, mentions: string[], ride?: {title: string, startAt: number, place: string}, photos?: {keep: string[], add: Array<{bytes: Uint8Array, w: number, h: number}>}}} */
        const changes = {text, mentions: mentionsIn(form.querySelector('textarea'), text)};
        if(n.ride) {
            const title = String(fd.get('title') ?? '').trim(), startAt = new Date(String(fd.get('start') ?? '')).getTime();
            if(!title || !Number.isFinite(startAt)) { status.textContent = t('cgroup.needs'); return; }
            changes.ride = {title, startAt, place: String(fd.get('place') ?? '').trim()};
        } else if(!text && !keep.length && !files.length && !n.challenge) { status.textContent = t('cpost.empty'); return; }
        button.disabled = true;
        try {
            // photos only when they changed: some taken away, or new ones
            if(files.length || keep.length !== had.length) {
                status.textContent = files.length ? t('cpost.sendingPhoto') : t('cpost.sending');
                changes.photos = {keep, add: files.length ? await shrinkPhotos(files) : []};
            }
            status.textContent = t('cpost.sending');
            const made = await shareCircles.edit(n, changes);
            // a group ride moved: the calendar follows
            if(n.ride && changes.ride && (changes.ride.startAt !== n.ride.startAt || changes.ride.title !== n.ride.title || changes.ride.place !== n.ride.place)) await replanGroupRide(made).catch(() => {});
            this.writing = false;
            xf.dispatch('circles:changed', Date.now());
            xf.dispatch('ui:toast', t('cpost.saved'));
        } catch(err) {
            status.textContent = err instanceof Error ? err.message : String(err);
            button.disabled = false;
        }
    }

    /** A new post's text box: @ names the members of the circle chosen. @param {HTMLElement} box */
    mentionBox(box) {
        const text = /** @type {HTMLTextAreaElement | null} */ (box.querySelector('textarea'));
        const form = /** @type {HTMLFormElement | null} */ (box.querySelector('form'));
        if(text && form) attachMentions(text, () => String(new FormData(form).get('circle') ?? ''));
    }

    /** The announcement switch, only where this rider may post one. */
    showAnnounce() {
        const form = /** @type {HTMLFormElement | null} */ (this.querySelector('[data-post-form]:not([data-kind])'));
        if(!form) return;
        const circle = String(new FormData(form).get('circle') ?? '');
        const me = shareCircles.get(circle)?.members.find(m => m.status === 'member' && shareCircles.isMine({author: m.pubkey}))?.pubkey;
        const row = /** @type {HTMLElement} */ (form.querySelector('[data-announce]'));
        row.hidden = !me || !shareCircles.may(circle, me, 'announce');
        if(row.hidden) /** @type {HTMLInputElement} */ (row.querySelector('input')).checked = false;
    }

    /** @param {HTMLFormElement} form */
    async send(form) {
        if(!form.matches('[data-post-form]')) return;
        if(form.matches('[data-kind=edit]')) return this.sendEdit(form);
        if(form.matches('[data-kind=ride]')) return this.sendRide(form);
        if(form.matches('[data-kind=challenge]')) return this.sendChallenge(form);
        const fd = new FormData(form);
        const files = /** @type {File[]} */ (fd.getAll('photo')).filter(f => f?.size);
        const status = /** @type {HTMLElement} */ (form.querySelector('[data-post-status]'));
        const button = /** @type {HTMLButtonElement} */ (form.querySelector('[type=submit]'));
        const text = joinTitle(String(fd.get('title') ?? '').trim(), String(fd.get('text') ?? '').trim());
        if(!text && !files.length) { status.textContent = t('cpost.empty'); return; }
        button.disabled = true;
        try {
            status.textContent = files.length ? t('cpost.sendingPhoto') : t('cpost.sending');
            const photos = files.length ? await shrinkPhotos(files) : [];
            const named = mentionsIn(form.querySelector('textarea'), text);
            await shareCircles.post({circle: String(fd.get('circle') ?? ''), text, photos, announce: fd.get('announce') === 'on', ...(named.length ? {mentions: named} : {})});
            this.writing = false;
            xf.dispatch('circles:changed', Date.now());
            xf.dispatch('ui:toast', t('cpost.sent'));
        } catch(err) {
            status.textContent = err instanceof Error ? err.message : String(err);
            button.disabled = false;
        }
    }

    /** A group ride: its route read here, then sent; the organiser's calendar has it. @param {HTMLFormElement} form */
    async sendChallenge(form) {
        const fd = new FormData(form);
        const status = /** @type {HTMLElement} */ (form.querySelector('[data-post-status]'));
        const button = /** @type {HTMLButtonElement} */ (form.querySelector('[type=submit]'));
        const chosen = challenges.definition(String(fd.get('challenge') ?? ''));
        if(!chosen) return;
        button.disabled = true;
        try {
            status.textContent = t('cpost.sending');
            const named = mentionsIn(form.querySelector('textarea'));
            await shareCircles.post({circle: String(fd.get('circle') ?? ''), text: String(fd.get('text') ?? '').trim(), challenge: chosen.event, ...(named.length ? {mentions: named} : {})});
            this.writing = false;
            xf.dispatch('circles:changed', Date.now());
            xf.dispatch('ui:toast', t('ccha.sent'));
        } catch(err) {
            status.textContent = err instanceof Error ? err.message : String(err);
            button.disabled = false;
        }
    }

    /** @param {HTMLFormElement} form */
    async sendRide(form) {
        const fd = new FormData(form);
        const status = /** @type {HTMLElement} */ (form.querySelector('[data-post-status]'));
        const button = /** @type {HTMLButtonElement} */ (form.querySelector('[type=submit]'));
        const title = String(fd.get('title') ?? '').trim();
        const startAt = new Date(String(fd.get('start') ?? '')).getTime();
        if(!title || !Number.isFinite(startAt)) { status.textContent = t('cgroup.needs'); return; }
        const file = /** @type {File | null} */ (fd.get('route'));
        button.disabled = true;
        try {
            let route = null;
            if(file?.size) {
                const bytes = new Uint8Array(await file.arrayBuffer());
                const {format, name, distanceM, climbM} = readRoute(bytes, file.name);
                route = {bytes, format, name, distanceM, climbM};
            }
            status.textContent = route ? t('cgroup.sendingRoute') : t('cpost.sending');
            const circle = String(fd.get('circle') ?? '');
            const ride = {title, startAt, place: String(fd.get('place') ?? '').trim(), route};
            const named = mentionsIn(form.querySelector('textarea'));
            const made = await shareCircles.post({circle, text: String(fd.get('text') ?? '').trim(), ride, ...(named.length ? {mentions: named} : {})});
            await planGroupRide(made).catch(() => {});
            this.writing = false;
            xf.dispatch('circles:changed', Date.now());
            xf.dispatch('ui:toast', t('cgroup.sent'));
        } catch(err) {
            status.textContent = err instanceof Error ? err.message : String(err);
            button.disabled = false;
        }
    }

    /** A ride a member shared: the same tile, its figures beside the map and photos. @param {CircleRide} r @param {number} i @param {import('../../daft-backend/share-circles.js').CircleComment[]} notes */
    rowHtml(r, i, notes) {
        const item = r, n = notes.length, latest = notes.at(-1);
        const s = r.summary, who = whoOf(r), name = s.name || t('feed.activity');
        const figures = [sportLabelFor(s), s.distanceM ? fmtDistance(s.distanceM) : '', fmtDuration(s.durationS), typeof s.tss === 'number' ? `${Math.round(s.tss)} TSS` : ''].filter(Boolean).join(' · ');
        const extra = [
            typeof s.normalizedPowerW === 'number' ? `<span><b>${Math.round(s.normalizedPowerW)}</b> W NP</span>` : '',
            typeof s.avgHrBpm === 'number' ? `<span><b>${Math.round(s.avgHrBpm)}</b> bpm</span>` : '',
        ].join('');
        const text = `<p class="cf-post__title">${esc(name)}</p>
            <p class="cf-post__when">${esc(fmtDate(s.startMs, {weekday: 'short', day: 'numeric', month: 'short'}))}</p>
            <p class="cf-figures">${esc(figures)}</p>
            ${extra ? `<p class="af-stats">${extra}</p>` : ''}`;
        return `<li><article class="card cf-post cf-post--shared" data-family="${esc(familyOf(s))}" data-note="${i}" data-ride="${i}" tabindex="0" role="link"
            aria-label="${esc(t('cfeed.openAria', {who, name, date: fmtDate(s.startMs, {weekday: 'long', day: 'numeric', month: 'long'})}))}">
            ${this.headHtml(r, i, who, '')}
            ${tileHtml(r, i, text)}
            ${latest ? `<p class="cf-post__foot"><span class="af-latest cf-latest"><span class="af-latest__who">${esc(whoOf(latest))}:</span> ${mentionHtml(latest.text, latest.mentions, item.circle)}</span></p>` : ''}
            ${barHtml(r, i, n, this.picking === i)}
        </article></li>`;
    }
}

if(!customElements.get('feed-switch')) customElements.define('feed-switch', FeedSwitch);
if(!customElements.get('circle-feed')) customElements.define('circle-feed', CircleFeed);

export { CircleFeed, FeedSwitch };
