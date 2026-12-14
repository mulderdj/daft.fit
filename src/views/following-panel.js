// @ts-check
//
// <following-panel>: on You, the riders you follow (their public rides show on
// Feed). Your own rider link to hand out, a field for someone else's link or
// ID, and the list with Unfollow.

import { xf } from '../functions.js';
import { t, onLocaleChange } from '../i18n/index.js';
import { esc } from './training/format.js';
import { daftBackend, sharing, follows, shareCircles } from '../daft-backend/index.js';
import { riders } from '../riders.js';
import { riderLink, parseRider } from '../daft-protocol/relay-lists.js';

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
        if(act === 'unfollow') {
            await follows.unfollow(btn.getAttribute('data-pubkey') ?? '').catch(() => {});
            xf.dispatch('follows:changed', Date.now());
        }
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
            </div>`;
    }
}

if(!customElements.get('following-panel')) customElements.define('following-panel', FollowingPanel);

export { FollowingPanel };
