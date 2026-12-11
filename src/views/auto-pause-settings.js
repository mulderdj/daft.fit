// @ts-check
//
// <auto-pause-by>: Settings > Ride behaviour, under Auto Pause: what tells it
// the ride stopped (auto-pause.js), and below what speed, in the rider's
// units. Kept in sources (autoPauseBy, autoPauseKmh).
//

import { xf } from '../functions.js';
import { db } from '../db.js';
import { t, onLocaleChange } from '../i18n/index.js';
import { AUTO_PAUSE_BY, SPEED_DEFAULT_KMH } from '../auto-pause.js';
import { esc } from './training/format.js';

const KMH_PER_MPH = 1.609344;

class AutoPauseBy extends HTMLElement {
    connectedCallback() {
        this.abort = new AbortController();
        const signal = {signal: this.abort.signal};
        xf.sub('db:sources', () => { if(!this.contains(document.activeElement)) this.render(); }, signal);
        xf.sub('db:measurement', () => this.render(), signal);
        this._offLocale = onLocaleChange(() => this.render());
        this.addEventListener('change', e => {
            const el = /** @type {HTMLInputElement | HTMLSelectElement} */ (e.target);
            if(el.name === 'autoPauseBy') xf.dispatch('sources', {autoPauseBy: el.value});
            if(el.name === 'autoPauseSpeed') {
                const v = Number(String(el.value).replace(',', '.'));
                if(Number.isFinite(v) && v >= 0) xf.dispatch('sources', {autoPauseKmh: Math.round((db.measurement === 'imperial' ? v * KMH_PER_MPH : v) * 10) / 10});
            }
            this.render();
        }, signal);
        this.render();
    }

    disconnectedCallback() {
        this.abort?.abort();
        this._offLocale?.();
    }

    render() {
        const s = /** @type {any} */ (db.sources ?? {});
        const by = AUTO_PAUSE_BY.includes(s.autoPauseBy) ? s.autoPauseBy : 'auto';
        const kmh = Number.isFinite(s.autoPauseKmh) ? s.autoPauseKmh : SPEED_DEFAULT_KMH;
        const imperial = db.measurement === 'imperial';
        const shown = Math.round((imperial ? kmh / KMH_PER_MPH : kmh) * 10) / 10;
        this.innerHTML = `
            <label class="option--name" for="auto-pause-by">${esc(t('settings.autoPauseBy'))}</label>
            <select id="auto-pause-by" class="input auto-pause__by" name="autoPauseBy">${AUTO_PAUSE_BY.map(v =>
                `<option value="${v}"${v === by ? ' selected' : ''}>${esc(t(`settings.autoPauseBy.${v}`))}</option>`).join('')}</select>
            ${by === 'speed' || by === 'auto' ? `<label class="auto-pause__speed"><span>${esc(t('settings.autoPauseBelow'))}</span>
                <input class="input" type="number" name="autoPauseSpeed" min="0" max="${imperial ? 18 : 30}" step="0.5" inputmode="decimal" value="${shown}">
                <span>${imperial ? 'mph' : 'km/h'}</span></label>` : ''}
            <small class="auto-pause__hint">${esc(t(`settings.autoPauseHint.${by}`))}</small>`;
    }
}

if(!customElements.get('auto-pause-by')) customElements.define('auto-pause-by', AutoPauseBy);

export { AutoPauseBy };
