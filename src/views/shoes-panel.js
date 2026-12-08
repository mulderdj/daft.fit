// @ts-check
//
// <shoes-panel>: shoes on You > Equipment. Each shoe with how far it ran
// against its retire distance (a bar, a warning from 80 %), and Add, Edit,
// Default and Retire. Distances in km or mi as the rider measures. The work
// is in training/history.js and training/shoes.js; on a computer paired
// with a phone that knows shoes, the phone's shoes are shown and changed.
//

import { xf } from '../functions.js';
import { history } from '../training/history.js';
import { RETIRE_METERS } from '../training/shoes.js';
import { t, onLocaleChange, dateLocale } from '../i18n/index.js';
import { esc } from './training/format.js';
import { confirmAction } from './confirm.js';
import { LocalStorageItem } from '../storage/local-storage.js';

const MILE = 1609.344;

class ShoesPanel extends HTMLElement {
    constructor() {
        super();
        /** @type {Array<{shoe: Record<string, any>, metres: number, runs: number, retireMeters: number, share: number, warning: string | null}>} */
        this._rows = [];
        /** @type {string | null} null: no form; '': a new shoe; else the shoe being edited */
        this._editing = null;
        this._showRetired = false;
        /** @type {AbortController | null} */
        this._abort = null;
        /** @type {(() => void) | null} */
        this._unsubLocale = null;
        /** @type {any} */
        this._unsubChanged = null;
    }

    connectedCallback() {
        this._abort = new AbortController();
        const signal = {signal: this._abort.signal};
        this.addEventListener('click', e => this._onClick(e), signal);
        this.addEventListener('submit', e => this._onSubmit(e), signal);
        this._unsubLocale = onLocaleChange(() => this.render());
        this._unsubChanged = xf.sub('training:changed', () => this.load());
        this.load();
    }

    disconnectedCallback() {
        this._abort?.abort();
        this._unsubLocale?.();
        if(this._unsubChanged) xf.unsub('training:changed', this._unsubChanged);
    }

    get mile() {
        try { return LocalStorageItem({key: 'measurement', fallback: 'metric'}).get() === 'imperial'; } catch(e) { return false; }
    }

    /** metres as km or mi, one decimal @param {number} m */
    dist(m) {
        return (m / (this.mile ? MILE : 1000)).toLocaleString(dateLocale(), {maximumFractionDigits: 0});
    }

    async load() {
        try { this._rows = await history.shoeReport(); } catch(e) { this._rows = []; }
        this.render();
    }

    form(row) {
        const s = row?.shoe ?? {};
        const u = this.mile ? 'mi' : 'km', f = this.mile ? MILE : 1000;
        const v = m => (Number.isFinite(m) ? Math.round(m / f) : '');
        return `<form class="sp-form" data-form="shoe">
            <label class="field"><span class="field__label">${esc(t('shoes.name'))}</span>
                <input class="input" name="name" maxlength="100" required value="${esc(s.name ?? '')}"></label>
            <label class="field"><span class="field__label">${esc(t('shoes.brand'))}</span>
                <input class="input" name="brand" maxlength="100" value="${esc(s.brand ?? '')}"></label>
            <label class="field"><span class="field__label">${esc(t('shoes.startDistance'))} <span class="rm--unit">(${u})</span></span>
                <input class="input" name="start" type="number" min="0" max="10000" step="1" inputmode="numeric" value="${esc(v(s.startMeters ?? 0))}"></label>
            <label class="field"><span class="field__label">${esc(t('shoes.retireAt'))} <span class="rm--unit">(${u})</span></span>
                <input class="input" name="retire" type="number" min="1" max="10000" step="1" inputmode="numeric" value="${esc(v(s.retireMeters ?? RETIRE_METERS))}" required></label>
            ${row ? '' : `<label class="sp-check"><input type="checkbox" name="default" checked> ${esc(t('shoes.makeDefault'))}</label>
            <label class="sp-check"><input type="checkbox" name="older"> ${esc(t('shoes.olderRuns'))}</label>`}
            <div class="sp-actions">
                <button type="submit" class="btn btn--primary rm--btn">${esc(t(row ? 'shoes.save' : 'shoes.add'))}</button>
                <button type="button" class="btn btn--quiet rm--btn" data-shoe-act="cancel">${esc(t('shoes.cancel'))}</button>
            </div>
        </form>`;
    }

    row(r) {
        const s = r.shoe;
        const pct = Math.min(100, Math.round(r.share * 100));
        const warn = r.warning === 'retire' ? t('shoes.warnRetire') : r.warning === 'near' ? t('shoes.warnNear') : '';
        const u = this.mile ? 'mi' : 'km';
        return `<li class="sp-row list-row" data-shoe="${esc(s.id)}"${r.warning ? ` data-warning="${r.warning}"` : ''}>
            <div class="sp-head">
                <b class="sp-name">${esc(s.name)}</b>${s.brand ? ` <small class="sp-brand">${esc(s.brand)}</small>` : ''}
                ${s.isDefault ? `<span class="badge sp-tag">${esc(t('shoes.default'))}</span>` : ''}
                ${s.retiredAt ? `<span class="badge sp-tag">${esc(t('shoes.retired'))}</span>` : ''}
            </div>
            <div class="sp-bar" role="progressbar" aria-valuemin="0" aria-valuemax="100" aria-valuenow="${pct}" aria-label="${esc(t('shoes.used', {pct}))}"><i style="width: ${pct}%"></i></div>
            <p class="sp-dist">${esc(this.dist(r.metres))} / ${esc(this.dist(r.retireMeters))} ${u} · ${esc(t('shoes.runs', {n: r.runs}))}${warn ? ` · <strong class="sp-warn">${esc(warn)}</strong>` : ''}</p>
            ${this._editing === s.id ? this.form(r) : `<div class="sp-actions">
                <button type="button" class="btn btn--quiet rm--btn" data-shoe-act="edit">${esc(t('shoes.edit'))}</button>
                ${s.retiredAt ? '' : `${s.isDefault ? '' : `<button type="button" class="btn btn--quiet rm--btn" data-shoe-act="default">${esc(t('shoes.makeDefaultShort'))}</button>`}
                <button type="button" class="btn btn--quiet rm--btn" data-shoe-act="retire">${esc(t('shoes.retire'))}</button>`}
            </div>`}
        </li>`;
    }

    render() {
        const active = this._rows.filter(r => !r.shoe.retiredAt);
        const retired = this._rows.filter(r => r.shoe.retiredAt);
        this.innerHTML = `<section class="sp">
            <h3 class="rm--h">${esc(t('shoes.title'))}</h3>
            <p class="rm--note">${esc(t('shoes.lead'))}</p>
            ${active.length ? `<ul class="sp-list list-reset">${active.map(r => this.row(r)).join('')}</ul>` : `<p class="rm--note">${esc(t('shoes.empty'))}</p>`}
            ${this._editing === '' ? this.form(null) : `<p><button type="button" class="btn rm--btn" data-shoe-act="new">${esc(t('shoes.addShoe'))}</button></p>`}
            ${retired.length ? `<button type="button" class="btn btn--quiet rm--btn" data-shoe-act="toggle-retired" aria-expanded="${this._showRetired}">${esc(t('shoes.retiredCount', {n: retired.length}))}</button>
                ${this._showRetired ? `<ul class="sp-list list-reset">${retired.map(r => this.row(r)).join('')}</ul>` : ''}` : ''}
        </section>`;
    }

    /** @param {Event} e */
    async _onClick(e) {
        const b = /** @type {HTMLElement | null} */ (/** @type {HTMLElement} */ (e.target).closest('[data-shoe-act]'));
        if(!b) return;
        const id = /** @type {HTMLElement | null} */ (b.closest('[data-shoe]'))?.dataset.shoe ?? null;
        switch(b.dataset.shoeAct) {
            case 'new': this._editing = ''; this.render(); /** @type {HTMLInputElement | null} */ (this.querySelector('input[name="name"]'))?.focus(); return;
            case 'edit': this._editing = id; this.render(); return;
            case 'cancel': this._editing = null; this.render(); return;
            case 'toggle-retired': this._showRetired = !this._showRetired; this.render(); return;
            case 'default': if(id) await history.setDefaultShoe(id); break;
            case 'retire': {
                const name = this._rows.find(r => r.shoe.id === id)?.shoe.name ?? '';
                if(id && await confirmAction({title: t('shoes.retireTitle', {name}), message: t('shoes.retireBody'), confirmLabel: t('shoes.retire')})) await history.retireShoe(id);
                break;
            }
            default: return;
        }
        await this.load();
    }

    /** @param {Event} e */
    async _onSubmit(e) {
        const form = /** @type {HTMLFormElement} */ (e.target);
        if(form.dataset.form !== 'shoe') return;
        e.preventDefault();
        const d = new FormData(form);
        const f = this.mile ? MILE : 1000;
        const num = k => { const v = Number(d.get(k)); return Number.isFinite(v) && v >= 0 ? Math.round(v * f) : null; };
        const fields = {name: String(d.get('name') ?? '').trim(), brand: String(d.get('brand') ?? '').trim() || null,
            startMeters: num('start') ?? 0, retireMeters: Math.max(1000, num('retire') ?? RETIRE_METERS)};
        if(!fields.name) return;
        if(this._editing) await history.editShoe(this._editing, fields);
        else await history.addShoe({...fields, isDefault: d.get('default') === 'on', olderRuns: d.get('default') === 'on' && d.get('older') === 'on'});
        this._editing = null;
        await this.load();
    }
}

customElements.define('shoes-panel', ShoesPanel);

export { ShoesPanel };
