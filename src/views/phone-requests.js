// @ts-check
//
// <phone-requests>: on the phone, everything a paired computer asked and
// waits for the rider's yes, in one list: sharing a ride, and publishing,
// claiming or verifying a challenge. Only the phone signs, so the computer
// asks (`share` and `sign` scopes) and the rider confirms here. Nothing shows
// while nothing waits, and nothing at all off the phone.
//
// This module never touches the rider's key: sharing goes through
// share-actions.js and signing through sign-requests.js, both behind the
// rider's tap.
//
import { xf } from '../functions.js';
import { challenges, shareCircles } from '../daft-backend/index.js';
import { platform } from '../platform/index.js';
import { t, onLocaleChange } from '../i18n/index.js';
import { esc } from './training/format.js';
import { signRequestsHere } from './challenge-actions.js';
import { bundleSummary } from '../daft-backend/studio-bundle.js';

const short = (/** @type {string} */ id) => `${id.slice(0, 8)}…${id.slice(-4)}`;

/** What a Studio bundle holds, one challenge a line, for the card's details. @param {any} r */
function bundleDetails(r) {
    if(r?.type !== 'studio-publish') return '';
    const defs = Array.isArray(r.bundle?.definitions) ? r.bundle.definitions : [];
    if(defs.length < 2 && !r.bundle?.noteText) return '';
    return `<details class="ch-details"><summary>${esc(t('ch.details.title'))}</summary><ul>
        ${defs.map((/** @type {any} */ d) => `<li>${esc(String(d.title ?? ''))}</li>`).join('')}
        ${r.bundle?.noteText ? `<li>${esc(r.bundle.noteText)}</li>` : ''}</ul></details>`;
}

/** One line for a request. @param {{kind: 'share' | 'sign', r: any}} x */
function lineFor({kind, r}) {
    if(kind === 'share') {
        const to = r.audience === 'public' ? t('share.audience.public') : (shareCircles.get(r.circle)?.name ?? short(String(r.circle ?? '')));
        return t('share.requestLine', {to});
    }
    if(r.type === 'challenge') return t('ch.req.challenge', {title: r.rules?.title ?? ''});
    if(r.type === 'studio-publish') {
        const b = bundleSummary(r.bundle);
        const line = b.stages ? t('ch.req.studioStages', {title: b.title, n: b.stages}) : t('ch.req.studio', {title: b.title});
        const names = b.circles.map((/** @type {string} */ id) => shareCircles.get(id)?.name ?? short(id));
        return names.length ? t('ch.req.studioTo', {line, circles: names.join(', ')}) : line;
    }
    if(r.type === 'challenge-withdraw') return t('ch.req.withdraw', {title: challenges.definition(r.coordinate)?.rules.title ?? t('ch.unknownChallenge')});
    if(r.type === 'trophy-case') return t('ch.req.trophy', {n: r.awardIds?.length ?? 0});
    if(r.type === 'block-claim' || r.type === 'quest-claim') return t('ch.req.blockClaim', {title: challenges.definition(r.coordinate)?.rules.title ?? t('ch.unknownChallenge')});
    if(r.type === 'claim') return t('ch.req.claim', {title: challenges.definition(r.coordinate)?.rules.title ?? t('ch.unknownChallenge')});
    return t('ch.req.witness');
}

class PhoneRequests extends HTMLElement {
    constructor() {
        super();
        /** where the requests come from and how they are carried out; tests swap it */
        this.service = {
            async share() { return (await import('../daft-backend/phone-service.js')).shareRequests(); },
            async sign() { return (await import('../daft-backend/phone-service.js')).signRequests(); },
            async doShare(/** @type {any} */ r) {
                const {shareRide} = await import('./share-actions.js');
                await shareRide(r.rideId, {audience: r.audience, circle: r.circle, withFile: r.withFile});
            },
            async dropShare(/** @type {string} */ id) { return (await import('../daft-backend/phone-service.js')).dropShareRequest(id); },
            signer: () => signRequestsHere(),
        };
    }

    connectedCallback() {
        this.hidden = true;
        if(!platform.android) return;
        this.abort = new AbortController();
        const signal = {signal: this.abort.signal};
        /** @type {{kind: 'share' | 'sign', r: any}[]} */
        this._items = [];
        this._flash = '';
        this.addEventListener('click', e => this.onClick(e), signal);
        xf.sub('share:requested', () => this.load(), signal);
        xf.sub('sign:requested', () => this.load(), signal);
        this._offLocale = onLocaleChange(() => this.render());
        this.load();
    }

    disconnectedCallback() {
        this.abort?.abort();
        this._offLocale?.();
        this._offLocale = null;
    }

    async load() {
        const [share, sign] = await Promise.all([
            this.service.share().catch(() => []),
            this.service.sign().catch(() => []),
        ]);
        this._items = [
            ...share.map((/** @type {any} */ r) => ({kind: /** @type {const} */ ('share'), r})),
            ...sign.map((/** @type {any} */ r) => ({kind: /** @type {const} */ ('sign'), r})),
        ];
        xf.dispatch('phone:requests', this._items.length);
        this.render();
    }

    /** @param {Event} e */
    async onClick(e) {
        const btn = /** @type {Element} */ (e.target).closest('[data-req]');
        if(!btn) return;
        const [kind, id] = String(btn.getAttribute('data-arg') ?? '').split(':');
        const item = this._items.find(x => x.kind === kind && String(x.r.id) === id);
        if(!item) return;
        const yes = btn.getAttribute('data-req') === 'yes';
        try {
            if(kind === 'share') {
                // a request is answered once, even when sharing fails: the
                // computer can ask again
                try {
                    if(yes) { await this.service.doShare(item.r); this._flash = t('share.result.shared'); }
                } finally {
                    await this.service.dropShare(id);
                }
            } else {
                const signer = await this.service.signer();
                if(yes) {
                    const res = await signer.confirm(item.r);
                    this._flash = ['claim', 'block-claim', 'quest-claim'].includes(res?.type) && !res.passed ? t('ch.req.notMet') : t('ch.req.done');
                } else {
                    await signer.decline({id});
                }
            }
        } catch(err) {
            this._flash = err instanceof Error ? err.message : String(err);
        }
        await this.load();
    }

    render() {
        this.hidden = !this._items.length && !this._flash;
        if(this.hidden) { this.innerHTML = ''; return; }
        this.innerHTML = `
            <h3 class="rm--h">${esc(t('requests.title'))}</h3>
            ${this._flash ? `<p class="rm--note" role="status"><b>${esc(this._flash)}</b></p>` : ''}
            <ul class="rm--list">${this._items.map(x => {
                const arg = `${x.kind}:${esc(String(x.r.id))}`;
                const yes = x.kind === 'share' ? t('share.shareBtn') : t('ch.req.confirm');
                const no = x.kind === 'share' ? t('share.decline') : t('ch.req.decline');
                return `<li>${esc(lineFor(x))}${x.kind === 'sign' ? bundleDetails(x.r) : ''}
                    <button type="button" class="btn rm--btn" data-req="yes" data-arg="${arg}">${esc(yes)}</button>
                    <button type="button" class="btn rm--btn rm--quiet btn--quiet" data-req="no" data-arg="${arg}">${esc(no)}</button></li>`;
            }).join('')}</ul>`;
    }
}

if(!customElements.get('phone-requests')) customElements.define('phone-requests', PhoneRequests);

export { PhoneRequests, lineFor };
