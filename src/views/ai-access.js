// @ts-check
//
// <ai-access>: Settings > Connectors > AI Access, in the desktop app only. Named keys for AI
// apps, each with what it may do; a new key is shown once and only here (the
// app keeps its hash, electron/ai-grants.cjs).
//

import { riders } from '../riders.js';
import { t, onLocaleChange, dateLocale } from '../i18n/index.js';
import { esc } from './training/format.js';
import { confirmAction } from './confirm.js';

/** @param {number | null} ms */
const day = ms => (ms ? new Date(ms).toLocaleDateString(dateLocale(), {day: 'numeric', month: 'short', year: 'numeric'}) : '');

const SCOPE_LABEL = {read: 'aiAccess.scopeRead', health: 'aiAccess.scopeHealth', plan: 'aiAccess.scopePlan', notes: 'aiAccess.scopeNotes'};

class AiAccess extends HTMLElement {
    constructor() {
        super();
        /** @type {any} */
        this.bridge = /** @type {any} */ (globalThis).daftDesktop?.aiAccess ?? null;
        /** @type {Array<{id: string, name: string, scopes: string[], createdAt: number, lastUsedAt: number | null}>} */
        this._keys = [];
        this._token = '';       // the new key, until Done or the panel closes
        this._say = '';
        this._busy = false;
        /** @type {AbortController | null} */
        this._abort = null;
        /** @type {(() => void) | null} */
        this._unsubLocale = null;
    }

    connectedCallback() {
        if(!this.bridge) { this.hidden = true; return; }
        this._abort = new AbortController();
        const signal = {signal: this._abort.signal};
        this.addEventListener('click', e => this._onClick(e), signal);
        this.addEventListener('submit', e => this._onSubmit(e), signal);
        // leaving Settings unmounts this (disconnectedCallback), and closing
        // a dialog around it, if any, takes the key off the screen too
        this.closest('dialog')?.addEventListener('close', () => { this._token = ''; this.render(); }, signal);
        this._unsubLocale = onLocaleChange(() => this.render());
        this.render();
        this._load();
    }

    disconnectedCallback() {
        this._token = '';
        this.innerHTML = '';
        this._abort?.abort();
        this._unsubLocale?.();
        this._unsubLocale = null;
    }

    async _load() {
        try { this._keys = await this.bridge.list(riders.current().id); } catch(e) { this._say = t('aiAccess.failed'); }
        if(this.isConnected) this.render();
    }

    /** @param {() => Promise<void>} fn */
    async _run(fn) {
        if(this._busy) return;
        this._busy = true;
        this._say = '';
        try { await fn(); } catch(e) { this._say = t('aiAccess.failed'); }
        this._busy = false;
        if(this.isConnected) await this._load();
        else this._token = '';
    }

    /** @param {SubmitEvent} e */
    _onSubmit(e) {
        e.preventDefault();
        e.stopPropagation();     // the account dialog has forms of its own
        const fd = new FormData(/** @type {HTMLFormElement} */ (e.target));
        const name = String(fd.get('name') ?? '').trim();
        if(!name) return;
        const scopes = ['read', ...['health', 'plan', 'notes'].filter(s => fd.get(s) === 'on')];
        this._run(async () => {
            this._token = (await this.bridge.create({name, scopes, rider: riders.current().id})).token;
        });
    }

    /** @param {MouseEvent} e */
    async _onClick(e) {
        const btn = e.target instanceof Element ? e.target.closest('[data-ai-act]') : null;
        if(!btn) return;
        e.stopPropagation();
        const act = btn.getAttribute('data-ai-act');
        if(act === 'done') { this._token = ''; this._say = ''; this.render(); }
        if(act === 'copy') {
            try { await navigator.clipboard.writeText(this._token); this._say = t('aiAccess.copied'); } catch(err) { this._say = t('aiAccess.copyFailed'); }
            const $say = this.querySelector('[data-ai-say]');
            if($say) $say.textContent = this._say;
        }
        if(act === 'remove') {
            const key = this._keys.find(k => k.id === btn.getAttribute('data-id'));
            if(!key) return;
            const ok = await confirmAction({
                title: t('aiAccess.removeTitle'), message: t('aiAccess.removeMessage', {name: key.name}),
                confirmLabel: t('aiAccess.remove'), danger: true,
            });
            if(!ok) return;
            await this._run(async () => {
                await this.bridge.revoke(key.id, riders.current().id);
                this._token = '';
                this._say = t('aiAccess.removed', {name: key.name});
            });
        }
    }

    render() {
        if(!this.bridge) return;
        const typed = /** @type {HTMLInputElement | null} */ (this.querySelector('input[name="name"]'))?.value ?? '';
        this.innerHTML = `
            <h3 class="rm--h">${esc(t('aiAccess.title'))}</h3>
            <p class="rm--note">${esc(t('aiAccess.note'))}</p>
            ${this._token ? `
            <div class="rm--ai-new" data-ai-new>
                <b>${esc(t('aiAccess.copyNow'))}</b>
                <div class="rm--inline">
                    <input class="input rm--mono" readonly value="${esc(this._token)}" aria-label="${esc(t('aiAccess.newKey'))}" data-ai-key>
                    <button type="button" class="btn rm--btn" data-ai-act="copy">${esc(t('aiAccess.copy'))}</button>
                    <button type="button" class="btn rm--btn" data-ai-act="done">${esc(t('aiAccess.done'))}</button>
                </div>
                <small>${esc(t('aiAccess.useAs'))}</small>
            </div>` : ''}
            <p class="rm--note" role="status" data-ai-say>${esc(this._say)}</p>
            <div class="rm--ai">
            ${this._keys.map(k => `
                <div class="rm--service" data-ai-row="${esc(k.id)}">
                    <div class="rm--svc-body">
                        <b>${esc(k.name)}</b>
                        <small>${esc(k.scopes.map(s => t(SCOPE_LABEL[s])).join(' · '))}</small>
                        <small>${esc(t('aiAccess.created', {date: day(k.createdAt)}))}, ${esc(k.lastUsedAt ? t('aiAccess.lastUsed', {date: day(k.lastUsedAt)}) : t('aiAccess.notUsed'))}</small>
                    </div>
                    <div class="rm--svc-actions">
                        <button type="button" class="btn rm--btn rm--quiet btn--quiet" data-ai-act="remove" data-id="${esc(k.id)}" aria-label="${esc(t('aiAccess.remove'))} ${esc(k.name)}">${esc(t('aiAccess.remove'))}</button>
                    </div>
                </div>`).join('') || `<p class="rm--empty">${esc(t('aiAccess.none'))}</p>`}
            </div>
            <form class="rm--form" data-ai-form autocomplete="off">
                <label class="field">${esc(t('aiAccess.name'))}
                    <input class="input" name="name" maxlength="60" value="${esc(this._token ? '' : typed)}" placeholder="${esc(t('aiAccess.namePlaceholder'))}" required>
                </label>
                <label class="rm--check"><input type="checkbox" name="read" checked disabled> <span>${esc(t('aiAccess.scopeRead'))}</span></label>
                <label class="rm--check"><input type="checkbox" name="health"> <span>${esc(t('aiAccess.scopeHealth'))}</span></label>
                <label class="rm--check"><input type="checkbox" name="plan"> <span>${esc(t('aiAccess.scopePlan'))}</span></label>
                <p class="rm--note">${esc(t('aiAccess.planNote'))}</p>
                <label class="rm--check"><input type="checkbox" name="notes"> <span>${esc(t('aiAccess.scopeNotes'))}</span></label>
                <button type="submit" class="btn rm--btn">${esc(t('aiAccess.create'))}</button>
            </form>`;
    }
}

if(!customElements.get('ai-access')) customElements.define('ai-access', AiAccess);

export { AiAccess };
