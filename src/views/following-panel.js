// @ts-check
//
// <following-panel>: on You, the riders you follow (their public rides show on
// Feed). Your own rider link to hand out, a field for someone else's link or
// ID, and the list with Unfollow.

import { xf } from '../functions.js';
import { t, onLocaleChange } from '../i18n/index.js';
import { esc } from './training/format.js';
import { daftBackend, sharing, sharePosts, follows, shareCircles } from '../daft-backend/index.js';
import { riders } from '../riders.js';
import { riderLink, parseRider } from '../daft-protocol/relay-lists.js';
import { shareEarlier } from './share-actions.js';
import { sharedAudiences, showShared, takeBackAll } from './shared-with.js';
import { confirmAction } from './confirm.js';

class FollowingPanel extends HTMLElement {
    connectedCallback() {
        this.abort = new AbortController();
        const signal = {signal: this.abort.signal};
        this.note = '';
        this.addEventListener('click', e => this.onClick(e), signal);
        this.addEventListener('submit', e => this.onSubmit(e), signal);
        xf.sub('follows:changed', () => this.render(), signal);
        this.offLocale = onLocaleChange(() => this.render());
        this.render();
    }

    disconnectedCallback() {
        this.abort?.abort();
        this.offLocale?.();
    }

    myLink() {
        try {
            const pubkey = daftBackend.identity.publicKey();
            return pubkey ? riderLink({pubkey, name: riders.current().name, relays: sharing.getEndpoints().relays}) : '';
        } catch {
            return '';
        }
    }

    /** @param {Event} e */
    async onClick(e) {
        const btn = e.target instanceof Element ? e.target.closest('[data-follow-act]') : null;
        if(!btn) return;
        const act = btn.getAttribute('data-follow-act');
        if(act === 'copy') {
            await navigator.clipboard?.writeText(this.myLink()).catch(() => {});
            xf.dispatch('ui:toast', {text: t('follow.copied'), duration: 2000});
        }
        if(act === 'earlier') await this.shareEarlier();
        if(act === 'show-shared') showShared(btn.getAttribute('data-key') ?? 'any');
        if(act === 'take-back-all') await this.takeBackAll(btn.getAttribute('data-key') ?? '');
        if(act === 'unfollow') {
            await follows.unfollow(btn.getAttribute('data-pubkey') ?? '').catch(() => {});
            xf.dispatch('follows:changed', Date.now());
        }
    }

    /** Shares earlier rides with the chosen audience, with progress. */
    async shareEarlier() {
        if(this.busy) return;
        const pick = (/** @type {string} */ name) => /** @type {HTMLSelectElement | null} */ (this.querySelector(`[name="${name}"]`))?.value ?? '';
        const audience = pick('earlier-to') === 'public' ? 'public' : 'mutual';
        const days = Number(pick('earlier-days')) || null;
        this.earlierTo = audience; this.earlierDays = days ? String(days) : '';
        this.busy = true;
        try {
            const res = await shareEarlier({audience, days, onProgress: (done, total) => {
                this.earlierNote = t('follow.earlierBusy', {done, total});
                this.render();
            }});
            this.earlierNote = t('follow.earlierDone', res);
        } catch(err) {
            this.earlierNote = err instanceof Error ? err.message : String(err);
        }
        this.busy = false;
        this.render();
        xf.dispatch('share:changed', null);
        xf.dispatch('follows:changed', Date.now());
    }

    /** Takes back every ride shared with one audience, after asking. @param {string} key */
    async takeBackAll(key) {
        const a = sharedAudiences().find(x => x.key === key);
        if(!a || this.busy) return;
        const ok = await confirmAction({title: t('follow.takeBackAllTitle', {who: a.name}), message: t('follow.takeBackAllMsg', {n: a.rides.length, who: a.name}),
            confirmLabel: t('follow.takeBackAll'), danger: true});
        if(!ok) return;
        this.busy = true;
        try {
            const res = await takeBackAll(key, {onProgress: (done, total) => { this.sharedNote = t('follow.takingBack', {done, total}); this.render(); }});
            this.sharedNote = t('follow.tookBack', res);
        } catch(err) {
            this.sharedNote = err instanceof Error ? err.message : String(err);
        }
        this.busy = false;
        this.render();
    }

    sharedHtml() {
        let list = [];
        try { list = sharedAudiences(); } catch { /* not started */ }
        return `<h4 class="rm--h">${esc(t('follow.sharedTitle'))}</h4>
            ${list.length ? `<ul class="rm--list">${list.map(a => `<li>${esc(t('follow.sharedLine', {who: a.name, n: a.rides.length}))}
                <button type="button" class="btn rm--btn rm--quiet btn--quiet" data-follow-act="show-shared" data-key="${esc(a.key)}">${esc(t('follow.show'))}</button>
                <button type="button" class="btn rm--btn rm--quiet btn--quiet" data-follow-act="take-back-all" data-key="${esc(a.key)}"${this.busy ? ' disabled' : ''}>${esc(t('follow.takeBackAll'))}</button></li>`).join('')}</ul>`
                : `<p class="rm--note">${esc(t('follow.sharedNone'))}</p>`}
            ${this.sharedNote ? `<p class="rm--note" role="status">${esc(this.sharedNote)}</p>` : ''}`;
    }

    earlierHtml() {
        let mutual = false;
        try { mutual = !!shareCircles.mutualId?.() && shareCircles.mutuals().length > 0; } catch { /* not started */ }
        const pub = this.earlierTo ? this.earlierTo === 'public' : sharePosts?.getSettings?.().defaultAudience === 'public';
        const days = this.earlierDays ?? '30';
        const opt = (/** @type {string} */ v, /** @type {string} */ key) => `<option value="${v}"${days === v ? ' selected' : ''}>${esc(t(key))}</option>`;
        return `<h4 class="rm--h">${esc(t('follow.earlier'))}</h4>
            <p class="rm--note">${esc(t('follow.earlierHint'))}</p>
            <div class="rm--inline">
                <select class="input" name="earlier-to" aria-label="${esc(t('follow.earlierWho'))}">
                    <option value="mutual"${mutual ? (pub ? '' : ' selected') : ' disabled'}>${esc(t('follow.mutualAudience'))}${mutual ? '' : ` (${esc(t('follow.noneMutual'))})`}</option>
                    <option value="public"${pub || !mutual ? ' selected' : ''}>${esc(t('share.audience.public'))}</option>
                </select>
                <select class="input" name="earlier-days" aria-label="${esc(t('follow.earlierPeriod'))}">
                    ${opt('30', 'follow.days30')}${opt('90', 'follow.days90')}${opt('', 'follow.daysAll')}
                </select>
                <button type="button" class="btn rm--btn" data-follow-act="earlier"${this.busy ? ' disabled' : ''}>${esc(t('follow.earlierGo'))}</button>
            </div>
            ${mutual ? '' : `<p class="rm--note">${esc(t('follow.noMutualHint'))}</p>`}
            ${this.earlierNote ? `<p class="rm--note" role="status">${esc(this.earlierNote)}</p>` : ''}`;
    }

    /** @param {Event} e */
    async onSubmit(e) {
        e.preventDefault();
        const form = /** @type {HTMLFormElement} */ (e.target);
        const who = parseRider(new FormData(form).get('rider'));
        if(!who) { this.note = t('follow.bad'); this.render(); return; }
        if(who.pubkey === daftBackend.identity.publicKey()) { this.note = t('follow.self'); this.render(); return; }
        this.note = t('follow.followed');
        await follows.follow(who.pubkey, {label: who.name, relays: who.relays}).catch(err => { this.note = err instanceof Error ? err.message : String(err); });
        xf.dispatch('follows:changed', Date.now());
    }

    render() {
        /** @type {{pubkey: string, label: string}[]} */
        const list = daftBackend.getFollows();
        const link = this.myLink();
        this.innerHTML = `
            <div class="daft-box">
                <h4 class="rm--h">${esc(t('follow.title'))}</h4>
                <p class="rm--note">${esc(t('follow.intro'))}</p>
                ${link ? `<p class="rm--note">${esc(t('follow.yourLink'))}</p>
                    <div class="rm--inline">
                        <input class="input" readonly value="${esc(link)}" aria-label="${esc(t('follow.yourLink'))}">
                        <button type="button" class="btn rm--btn" data-follow-act="copy">${esc(t('follow.copy'))}</button>
                    </div>` : ''}
                <form class="rm--form rm--inline">
                    <input class="input" name="rider" required placeholder="daftfit://rider?…" aria-label="${esc(t('follow.paste'))}">
                    <button type="submit" class="btn rm--btn">${esc(t('follow.follow'))}</button>
                </form>
                ${this.note ? `<p class="rm--note" role="status">${esc(this.note)}</p>` : ''}
                ${list.length
                    ? `<ul class="rm--list">${list.map(f => `<li>${esc(f.label || f.pubkey.slice(0, 12))}
                        ${shareCircles.isMutual(f.pubkey) ? `<span class="rm--tag">${esc(t('follow.mutual'))}</span>` : ''}
                        <button type="button" class="btn rm--btn rm--quiet btn--quiet" data-follow-act="unfollow" data-pubkey="${esc(f.pubkey)}">${esc(t('follow.unfollow'))}</button></li>`).join('')}</ul>`
                    : `<p class="rm--note">${esc(t('follow.none'))}</p>`}
                ${this.earlierHtml()}
                ${this.sharedHtml()}
            </div>`;
    }
}

if(!customElements.get('following-panel')) customElements.define('following-panel', FollowingPanel);

export { FollowingPanel };
