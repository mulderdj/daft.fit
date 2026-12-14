// @ts-check
//
// <you-page>: the You tab (#you). A header with the athlete's photo, name
// and DAFT.fit ID, the Settings gear, a line when the computer waits for the
// rider's yes (phone only), then one row per section. A row opens its
// section as its own view (#you/<section>); Back steps out of it.
//
// A section's panel is mounted only while it is open and You is on screen,
// so a QR scanner or a form never keeps running on another page.
//
//   startYouBadge()   once at start: the request count on the You tab
//

import { xf } from '../functions.js';
import { riders } from '../riders.js';
import { models } from '../models/models.js';
import { platform } from '../platform/index.js';
import { daftBackend } from '../daft-backend/index.js';
import { t, onLocaleChange } from '../i18n/index.js';
import { pickAvatar, avatarMarkup } from './athlete-profile.js';
import './athletes-panel.js';
import './circles-panel.js';
import './following-panel.js';
import './challenges-panel.js';
import './shoes-panel.js';
import './bikes-panel.js';

function esc(s) {
    return String(s ?? '').replace(/[&<>"']/g, c => ({'&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;'}[c]));
}

/** The sections, in row order: title key, hint, and what the view mounts. */
const SECTIONS = Object.freeze({
    profile:    {title: 'settings.profileThresholds', body: '<athlete-profile></athlete-profile>'},
    equipment:  {title: 'equipment.title', hint: 'you.equipmentHint', body: '<shoes-panel></shoes-panel><bikes-panel></bikes-panel>'},
    challenges: {title: 'you.challenges', hint: 'you.challengesHint', body: '<challenges-panel section="challenges"></challenges-panel>'},
    following:  {title: 'follow.title', hint: 'follow.hint', body: '<following-panel></following-panel>'},
    circles:    {title: 'you.circles', hint: 'you.circlesHint', body: '<circles-panel></circles-panel><challenges-panel section="clubs"></challenges-panel>'},   // section clubs: Verify only
    athletes:   {title: 'rider.athletesOnDevice', body: '<athletes-panel></athletes-panel>'},
});
const ALIASES = {shoes: 'equipment', bikes: 'equipment', riders: 'athletes', users: 'athletes'};

/** @param {string | null | undefined} name @returns {string} a known section, or '' for the list */
function youSection(name) {
    const key = String(name ?? '').toLowerCase();
    const s = ALIASES[key] ?? key;
    return Object.prototype.hasOwnProperty.call(SECTIONS, s) ? s : '';
}

/** requests from the paired computer that wait for a yes (phone only) */
let waiting = 0;

class YouPage extends HTMLElement {
    connectedCallback() {
        this.section = '';
        this.flash = '';
        const ftp = models.ftp.restore();
        const weight = models.weight.restore();
        this._ftp = Number.isFinite(ftp) ? ftp : models.ftp.default;
        this._weight = Number.isFinite(weight) ? weight : models.weight.default;
        this._measurement = models.measurement.restore() || models.measurement.default;

        this.abort = new AbortController();
        const signal = {signal: this.abort.signal};
        this.addEventListener('click', e => this.onClick(e), signal);
        xf.sub('db:page', p => {
            const page = typeof p === 'string' ? p : p?.page;
            this.shown = page === 'you';
            // leaving You closes the open section, which unmounts its panel
            if(!this.shown && this.section) this.open('');
        }, signal);
        window.addEventListener('you:section', e => this.open(youSection(/** @type {CustomEvent} */ (e).detail)), signal);
        // the You tab (or the photo pill) while a section is open: back to the list
        xf.sub('ui:page-set', p => {
            if(p !== 'you' || !this.shown || !this.section) return;
            try { history.replaceState({page: 'you'}, '', '#you'); } catch(_) {}
            this.open('');
        }, signal);
        window.addEventListener('riders:changed', () => { if(!this.section) this.render(); }, signal);
        window.addEventListener('you:requests', () => { if(!this.section) this.render(); }, signal);
        xf.sub('daft:identity', () => { if(!this.section) this.render(); }, signal);
        xf.sub('db:ftp', v => { this._ftp = v; if(!this.section) this.render(); }, signal);
        xf.sub('db:weight', v => { this._weight = v; if(!this.section) this.render(); }, signal);
        xf.sub('db:measurement', v => { this._measurement = v; if(!this.section) this.render(); }, signal);
        this._offLocale = onLocaleChange(() => this.render());
        this.shown = !!this.closest('.page')?.classList.contains('active');
        this.section = this.shown ? youSection(/^#you\/([a-z]+)$/i.exec(location.hash)?.[1]) : '';
        this.render();
    }

    disconnectedCallback() {
        this.abort?.abort();
        this._offLocale?.();
        this._offLocale = null;
        this.innerHTML = '';
    }

    /** Show a section's view, or the list for ''. @param {string} section */
    open(section) {
        if(section === this.section && this.innerHTML) return;
        this.section = section;
        this.flash = '';
        this.render();
        if(typeof window.scrollTo === 'function') {
            try { window.scrollTo({top: 0}); } catch(_) {}
        }
    }

    say(text) {
        this.flash = text;
        const el = /** @type {HTMLElement | null} */ (this.querySelector('.you__flash'));
        if(el) { el.textContent = text; el.hidden = !text; }
    }

    render() {
        this.dataset.section = this.section;
        this.innerHTML = this.section ? this.viewHtml(this.section) : this.listHtml();
    }

    profileSummary() {
        const imperial = this._measurement === 'imperial';
        const weight = imperial ? `${Math.round(2.20462 * this._weight)} lb` : `${this._weight} kg`;
        return `FTP ${this._ftp} W · ${weight}`;
    }

    rowHint(key) {
        if(key === 'profile') return this.profileSummary();
        if(key === 'athletes') return riders.list().map(r => r.name).join(', ');
        return t(SECTIONS[key].hint);
    }

    listHtml() {
        const r = riders.current();
        const pubkey = this.pubkey();
        return `
            <header class="page-head you__head">
                <h1 class="page-head__title">${esc(t('nav.you'))}</h1>
                <button type="button" class="btn btn--icon page-head__gear" data-you="settings" aria-label="${esc(t('nav.settings'))}" title="${esc(t('nav.settings'))}">
                    <svg width="22" height="22" aria-hidden="true"><use href="#icon-settings"></use></svg>
                </button>
            </header>
            <section class="card you__who">
                <button type="button" class="rm--avatar rm--big rm--avatar-btn" data-you="photo" title="${esc(t('rider.changePhoto'))}" aria-label="${esc(t('rider.changePhoto'))}">${avatarMarkup(r)}</button>
                <div class="you__who-text">
                    <h2 class="you__name">${esc(r.name)}</h2>
                    <small class="you__where">${esc(t('rider.thisDeviceOnly'))}</small>
                    ${pubkey ? `<span class="you__id">${esc(t('rider.daftPubkey'))} <code>${esc(pubkey.slice(0, 8))}…${esc(pubkey.slice(-4))}</code>
                        <button type="button" class="btn btn--quiet you__copy" data-you="copy-id">${esc(t('rider.copyFullHex'))}</button></span>` : ''}
                </div>
            </section>
            <p class="you__flash card__note" role="status" ${this.flash ? '' : 'hidden'}>${esc(this.flash)}</p>
            ${waiting > 0 ? `<a class="card you__requests" href="#settings/devices">
                <span>${esc(t('you.requests', {count: waiting}))}</span>
                <span class="you__requests-go">${esc(t('you.review'))}</span>
            </a>` : ''}
            <nav class="you__rows" aria-label="${esc(t('nav.you'))}">
                ${Object.keys(SECTIONS).map(key => `
                <a class="card you__row" href="#you/${key}" data-you-row="${key}">
                    <span class="you__row-text">
                        <b class="you__row-title">${esc(t(SECTIONS[key].title))}</b>
                        <small class="you__row-hint">${esc(this.rowHint(key))}</small>
                    </span>
                    <svg class="you__row-chevron" width="20" height="20" aria-hidden="true"><use href="#icon-chevron_right"></use></svg>
                </a>`).join('')}
            </nav>`;
    }

    viewHtml(key) {
        return `
            <header class="page-head you__view-head">
                <a class="btn btn--icon you__back" href="#you" aria-label="${esc(t('you.back'))}" title="${esc(t('you.back'))}">
                    <svg width="22" height="22" aria-hidden="true"><use href="#icon-arrow_back"></use></svg>
                </a>
                <h1 class="page-head__title">${esc(t(SECTIONS[key].title))}</h1>
            </header>
            <div class="card you__view" data-you-view="${key}">${SECTIONS[key].body}</div>`;
    }

    /** the rider's DAFT.fit ID, made on first use as Circles does; '' until the key is opened */
    pubkey() {
        try { return daftBackend.identity.ensureIdentity().pubkey ?? ''; } catch(_) { return ''; }
    }

    async onClick(e) {
        const b = /** @type {Element} */ (e.target).closest('[data-you]');
        if(!b) return;
        const act = b.getAttribute('data-you');
        if(act === 'settings') xf.dispatch('ui:page-set', 'settings');
        if(act === 'photo') pickAvatar(riders.current().id, msg => this.say(msg));
        if(act === 'copy-id') {
            await navigator.clipboard?.writeText(this.pubkey()).catch(() => {});
            this.say(t('rider.copiedPubkey'));
        }
    }
}

/** Show the waiting count on the photo pill and tell an open You page. @param {number} n */
function setWaiting(n) {
    waiting = Math.max(0, Number(n) || 0);
    const badge = /** @type {HTMLElement | null} */ (document.querySelector('[data-you-badge]'));
    if(badge) {
        badge.textContent = waiting ? String(waiting) : '';
        badge.hidden = !waiting;
    }
    window.dispatchEvent(new CustomEvent('you:requests', {detail: waiting}));
}

/**
 * On the phone: count what the paired computer asks (share a ride, sign a
 * challenge) and keep the You tab's badge up to date. Nothing elsewhere.
 * @param {{count?: () => Promise<number>}} [opts]
 */
function startYouBadge({count} = {}) {
    if(!platform.android) return;
    const recount = count ?? (async () => {
        const svc = await import('../daft-backend/phone-service.js');
        const [share, sign] = await Promise.all([svc.shareRequests().catch(() => []), svc.signRequests().catch(() => [])]);
        return share.length + sign.length;
    });
    const update = () => recount().then(setWaiting, () => {});
    xf.sub('share:requested', update);
    xf.sub('sign:requested', update);
    // the list in Settings recounts after each yes or no
    xf.sub('phone:requests', n => setWaiting(n));
    update();
}

customElements.define('you-page', YouPage);

export { YouPage, youSection, startYouBadge, setWaiting, SECTIONS };
