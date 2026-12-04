// @ts-check
//
// Settings > Ride & Trainer: the virtual partner on a route (src/partner.js).
//

import { xf } from '../functions.js';
import { partnerSettings } from '../partner.js';

class PartnerSetting extends HTMLElement {
    connectedCallback() {
        this.abortController = new AbortController();
        const signal = {signal: this.abortController.signal};
        this.innerHTML = `
            <select class="input partner-setting__mode" aria-label="Virtual partner">
                <option value="best">Your best</option>
                <option value="steady">Steady speed</option>
                <option value="off">Off</option>
            </select>
            <label class="partner-setting__speed">
                <input class="input" type="number" min="5" max="80" step="0.5" inputmode="decimal" aria-label="Partner speed in km/h">
                <span>km/h</span>
            </label>`;
        this.$mode = /** @type {HTMLSelectElement} */ (this.querySelector('select'));
        this.$speed = /** @type {HTMLInputElement} */ (this.querySelector('input'));
        this.$speedRow = /** @type {HTMLElement} */ (this.querySelector('.partner-setting__speed'));
        this.$mode.addEventListener('change', () => { partnerSettings.mode = this.$mode.value; }, signal);
        this.$speed.addEventListener('change', () => { partnerSettings.speed = Number(this.$speed.value); this.render(); }, signal);
        xf.sub('partner:settings', () => this.render(), signal);
        window.addEventListener('riders:changed', () => this.render(), signal);
        this.render();
    }
    disconnectedCallback() {
        this.abortController?.abort();
    }
    render() {
        const {mode, speed} = partnerSettings.get();
        this.$mode.value = mode;
        this.$speed.value = String(speed);
        // "your best" uses the steady speed until a route has a ride to beat
        this.$speedRow.hidden = mode === 'off';
        this.$speedRow.title = mode === 'best' ? 'Until you have ridden the route once' : '';
    }
}

customElements.define('partner-setting', PartnerSetting);

export { PartnerSetting };
