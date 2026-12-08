// @ts-check
//
// <bikes-panel>: the Bikes section of You > Equipment, laid
// out as <shoes-panel>. Each bike with its distance, hours and rides, and,
// when it has a service interval, a bar to the next service. Add, Edit, Make
// default (of its slot: indoor or outdoor), Log service (with Undo) and
// Retire. Distances in km or mi as the rider measures. The work is in
// training/history.js and training/bikes.js; on a computer paired with a
// phone that knows bikes, the phone's bikes are shown and changed.
//

import { xf } from '../functions.js';
import { history } from '../training/history.js';
import { TYPES } from '../training/bikes.js';
import { t, onLocaleChange, dateLocale } from '../i18n/index.js';
import { esc } from './training/format.js';
import { confirmAction } from './confirm.js';
import { showToast } from './toast.js';
import { today as todayDay } from '../training/dates.js';
import { LocalStorageItem } from '../storage/local-storage.js';

const MILE_KM = 1.609344;
const TYPE_KEY = {road: 'bikes.typeRoad', gravel: 'bikes.typeGravel', mtb: 'bikes.typeMtb', indoor: 'bikes.typeIndoor'};

/** "Service due" or "Service in 120 km", for a bike's report row, or '' @param {Record<string, any>} r @param {boolean} mile */
function serviceText(r, mile) {
    if(!r?.serviceKm || r.bike?.retiredAt) return '';
    if(r.warning === 'service') return t('bikes.serviceDue');
    const left = Math.max(0, r.serviceKm - r.sinceService) / (mile ? MILE_KM : 1);
    return t('bikes.serviceIn', {d: `${Math.round(left).toLocaleString()} ${mile ? 'mi' : 'km'}`});
}

const measuresMiles = () => {
    try { return LocalStorageItem({key: 'measurement', fallback: 'metric'}).get() === 'imperial'; } catch(e) { return false; }
};

class BikesPanel extends HTMLElement {
    constructor() {
        super();
        /** @type {Array<Record<string, any>>} history.bikeReport() */
        this._rows = [];
        /** @type {string | null} null: no form; '': a new bike; else the bike being edited */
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

    get mile() { return measuresMiles(); }

    /** km as km or mi, whole @param {number} km */
    dist(km) {
        return `${(km / (this.mile ? MILE_KM : 1)).toLocaleString(dateLocale(), {maximumFractionDigits: 0})} ${this.mile ? 'mi' : 'km'}`;
    }

    async load() {
        try { this._rows = await history.bikeReport(); } catch(e) { this._rows = []; }
        this.render();
    }

    /** @param {Record<string, any> | null} row */
    form(row) {
        const b = row?.bike ?? {};
        const u = this.mile ? 'mi' : 'km', f = this.mile ? MILE_KM : 1;
        const v = (/** @type {any} */ km) => (Number.isFinite(km) ? Math.round(km / f) : '');
        const today = todayDay();
        const types = TYPES.map(k => `<option value="${k}"${(b.type ?? 'road') === k ? ' selected' : ''}>${esc(t(TYPE_KEY[k]))}</option>`).join('');
        return `<form class="sp-form" data-form="bike">
            <label class="field"><span class="field__label">${esc(t('bikes.name'))}</span>
                <input class="input" name="name" maxlength="100" required value="${esc(b.name ?? '')}"></label>
            <label class="field"><span class="field__label">${esc(t('bikes.type'))}</span>
                <select class="input" name="type">${types}</select></label>
            <label class="field"><span class="field__label">${esc(t('bikes.startDate'))}</span>
                <input class="input" name="start" type="date" max="${today}" value="${esc(b.startDate ?? today)}" required></label>
            <label class="field"><span class="field__label">${esc(t('bikes.initial'))} <span class="rm--unit">(${u})</span></span>
                <input class="input" name="initial" type="number" min="0" max="${Math.round(100000 / f)}" step="1" inputmode="numeric" value="${esc(v(b.initialKm ?? 0))}"></label>
            <label class="field"><span class="field__label">${esc(t('bikes.serviceEvery'))} <span class="rm--unit">(${u}, ${esc(t('bikes.optional'))})</span></span>
                <input class="input" name="service" type="number" min="${Math.ceil(50 / f)}" max="${Math.floor(20000 / f)}" step="1" inputmode="numeric" value="${esc(v(b.serviceKm))}"></label>
            ${row ? '' : `<label class="sp-check"><input type="checkbox" name="default" checked> ${esc(t('bikes.makeDefault'))}</label>
            <label class="sp-check"><input type="checkbox" name="older"> ${esc(t('bikes.olderRides'))}</label>`}
            <div class="sp-actions">
                <button type="submit" class="btn btn--primary rm--btn">${esc(t(row ? 'bikes.save' : 'bikes.add'))}</button>
                <button type="button" class="btn btn--quiet rm--btn" data-bike-act="cancel">${esc(t('bikes.cancel'))}</button>
            </div>
        </form>`;
    }

    /** @param {Record<string, any>} r */
    row(r) {
        const b = r.bike;
        const pct = r.share == null ? null : Math.min(100, Math.round(r.share * 100));
        const service = serviceText(r, this.mile);
        const totals = t('bikes.totals', {km: this.dist(r.km), h: r.hours.toLocaleString(dateLocale(), {maximumFractionDigits: 0}), n: r.rides});
        return `<li class="sp-row list-row" data-bike="${esc(b.id)}"${r.warning ? ` data-warning="${r.warning}"` : ''}>
            <div class="sp-head">
                <b class="sp-name">${esc(b.name)}</b> <small class="sp-brand">${esc(t(TYPE_KEY[b.type] ?? 'bikes.typeRoad'))}</small>
                ${b.isDefault ? `<span class="badge sp-tag">${esc(t('bikes.default'))}</span>` : ''}
                ${b.retiredAt ? `<span class="badge sp-tag">${esc(t('bikes.retired'))}</span>` : ''}
            </div>
            <p class="sp-dist">${esc(totals)}</p>
            ${pct != null && !b.retiredAt ? `<div class="sp-bar" role="progressbar" aria-valuemin="0" aria-valuemax="100" aria-valuenow="${pct}" aria-label="${esc(service)}"><i style="width: ${pct}%"></i></div>
            <p class="sp-dist">${r.warning === 'service' ? `<strong class="sp-warn">${esc(service)}</strong>` : esc(service)}</p>` : ''}
            ${this._editing === b.id ? this.form(r) : `<div class="sp-actions">
                <button type="button" class="btn btn--quiet rm--btn" data-bike-act="edit">${esc(t('bikes.edit'))}</button>
                ${b.retiredAt ? '' : `${b.isDefault ? '' : `<button type="button" class="btn btn--quiet rm--btn" data-bike-act="default">${esc(t('bikes.makeDefaultShort'))}</button>`}
                ${r.serviceKm ? `<button type="button" class="btn btn--quiet rm--btn" data-bike-act="service">${esc(t('bikes.logService'))}</button>` : ''}
                <button type="button" class="btn btn--quiet rm--btn" data-bike-act="retire">${esc(t('bikes.retire'))}</button>`}
            </div>`}
        </li>`;
    }

    render() {
        const active = this._rows.filter(r => !r.bike.retiredAt);
        const retired = this._rows.filter(r => r.bike.retiredAt);
        this.innerHTML = `<section class="sp">
            <h3 class="rm--h">${esc(t('bikes.title'))}</h3>
            <p class="rm--note">${esc(t('bikes.lead'))}</p>
            ${active.length ? `<ul class="sp-list list-reset">${active.map(r => this.row(r)).join('')}</ul>` : `<p class="rm--note">${esc(t('bikes.empty'))}</p>`}
            ${this._editing === '' ? this.form(null) : `<p><button type="button" class="btn rm--btn" data-bike-act="new">${esc(t('bikes.addBike'))}</button></p>`}
            ${retired.length ? `<button type="button" class="btn btn--quiet rm--btn" data-bike-act="toggle-retired" aria-expanded="${this._showRetired}">${esc(t('bikes.retiredCount', {n: retired.length}))}</button>
                ${this._showRetired ? `<ul class="sp-list list-reset">${retired.map(r => this.row(r)).join('')}</ul>` : ''}` : ''}
        </section>`;
    }

    /** @param {Event} e */
    async _onClick(e) {
        const el = /** @type {HTMLElement | null} */ (/** @type {HTMLElement} */ (e.target).closest('[data-bike-act]'));
        if(!el) return;
        const id = /** @type {HTMLElement | null} */ (el.closest('[data-bike]'))?.dataset.bike ?? null;
        switch(el.dataset.bikeAct) {
            case 'new': this._editing = ''; this.render(); /** @type {HTMLInputElement | null} */ (this.querySelector('input[name="name"]'))?.focus(); return;
            case 'edit': this._editing = id; this.render(); return;
            case 'cancel': this._editing = null; this.render(); return;
            case 'toggle-retired': this._showRetired = !this._showRetired; this.render(); return;
            case 'default': if(id) await history.setDefaultBike(id); break;
            case 'service': {
                if(!id) return;
                const before = await history.logService(id);
                if(before !== undefined) showToast({text: t('bikes.serviceLogged'), actionLabel: t('bikes.undo'), onAction: () => history.undoService(id, before)});
                break;
            }
            case 'retire': {
                const name = this._rows.find(r => r.bike.id === id)?.bike.name ?? '';
                if(id && await confirmAction({title: t('bikes.retireTitle', {name}), message: t('bikes.retireBody'), confirmLabel: t('bikes.retire')})) await history.retireBike(id);
                break;
            }
            default: return;
        }
        await this.load();
    }

    /** @param {Event} e */
    async _onSubmit(e) {
        const form = /** @type {HTMLFormElement} */ (e.target);
        if(form.dataset.form !== 'bike') return;
        e.preventDefault();
        const d = new FormData(form);
        const f = this.mile ? MILE_KM : 1;
        const km = (/** @type {string} */ k) => { const raw = String(d.get(k) ?? '').trim(); const v = Number(raw); return raw && Number.isFinite(v) && v >= 0 ? Math.round(v * f * 10) / 10 : null; };
        const type = String(d.get('type') ?? 'road');
        const start = String(d.get('start') ?? '');
        const service = km('service');
        const fields = {name: String(d.get('name') ?? '').trim(), type: TYPES.includes(type) ? type : 'road',
            startDate: /^\d{4}-\d{2}-\d{2}$/.test(start) && start <= todayDay() ? start : todayDay(),
            initialKm: Math.min(100000, km('initial') ?? 0), serviceKm: service == null ? null : Math.min(20000, Math.max(50, service))};
        if(!fields.name) return;
        if(this._editing) await history.editBike(this._editing, fields);
        else await history.addBike({...fields, isDefault: d.get('default') === 'on', olderRides: d.get('default') === 'on' && d.get('older') === 'on'});
        this._editing = null;
        await this.load();
    }
}

customElements.define('bikes-panel', BikesPanel);

export { BikesPanel, serviceText };
