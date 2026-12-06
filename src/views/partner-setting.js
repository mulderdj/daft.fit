// @ts-check
//
// Settings > Ride & Trainer: the virtual partner on a route (src/partner.js).
//

import { xf } from '../functions.js';
import { partnerSettings } from '../partner.js';
import { t, onLocaleChange } from '../i18n/index.js';
import { esc } from './training/format.js';

class PartnerSetting extends HTMLElement {
    connectedCallback() {
        this.abortController = new AbortController();
        const signal = {signal: this.abortController.signal};
        this.innerHTML = `
            <select class="input partner-setting__mode" aria-label="${esc(t('settings.virtualPartner'))}">
                <option value="best">${esc(t('settings.partnerYourBest'))}</option>
                <option value="steady">${esc(t('settings.partnerSteady'))}</option>
                <option value="off">${esc(t('common.off'))}</option>
            </select>
            <label class="partner-setting__speed">
                <input class="input" type="number" min="5" max="80" step="0.5" inputmode="decimal" aria-label="${esc(t('settings.partnerSpeedAria'))}">
                <span>km/h</span>
            </label>`;
        this.$mode = /** @type {HTMLSelectElement} */ (this.querySelector('select'));
        this.$speed = /** @type {HTMLInputElement} */ (this.querySelector('input'));
        this.$speedRow = /** @type {HTMLElement} */ (this.querySelector('.partner-setting__speed'));
        this.$mode.addEventListener('change', () => { partnerSettings.mode = this.$mode.value; }, signal);
        this.$speed.addEventListener('change', () => { partnerSettings.speed = Number(this.$speed.value); this.render(); }, signal);
        xf.sub('partner:settings', () => this.render(), signal);
        window.addEventListener('riders:changed', () => this.render(), signal);
        this._offLocale = onLocaleChange(() => this.applyLocale());
        this.render();
    }
    disconnectedCallback() {
        this.abortController?.abort();
        this._offLocale?.();
        this._offLocale = null;
    }
    applyLocale() {
        if(!this.$mode) return;
        this.$mode.setAttribute('aria-label', t('settings.virtualPartner'));
        const opts = this.$mode.options;
        if(opts[0]) opts[0].textContent = t('settings.partnerYourBest');
        if(opts[1]) opts[1].textContent = t('settings.partnerSteady');
        if(opts[2]) opts[2].textContent = t('common.off');
        this.$speed?.setAttribute('aria-label', t('settings.partnerSpeedAria'));
        this.render();
    }
    render() {
        const {mode, speed} = partnerSettings.get();
        this.$mode.value = mode;
        this.$speed.value = String(speed);
        // "your best" uses the steady speed until a route has a ride to beat
        this.$speedRow.hidden = mode === 'off';
        this.$speedRow.title = mode === 'best' ? t('settings.partnerBestTitle') : '';
    }
}

customElements.define('partner-setting', PartnerSetting);

export { PartnerSetting };
