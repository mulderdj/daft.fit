// @ts-check
//
// <sports-select>: Settings > Sports. Cycling, running or both; with one, the
// other sport's pickers, settings and cards are hidden (sports-choice.js).

import { t, onLocaleChange } from '../i18n/index.js';
import { SPORTS_CHOICES, sportsChoice, setSportsChoice } from '../sports-choice.js';

class SportsSelect extends HTMLElement {
    connectedCallback() {
        this.classList.add('df-field');
        this.render();
        this.addEventListener('change', this.onChange);
        this._offLocale = onLocaleChange(() => this.render());
        this._onRider = () => this.render();
        window.addEventListener('riders:changed', this._onRider);
    }

    disconnectedCallback() {
        this.removeEventListener('change', this.onChange);
        this._offLocale?.();
        if(this._onRider) window.removeEventListener('riders:changed', this._onRider);
    }

    /** @param {Event} e */
    onChange = (e) => {
        const v = /** @type {HTMLSelectElement} */ (e.target).value;
        setSportsChoice(/** @type {import('../sports-choice.js').SportsChoice} */ (v));
    };

    render() {
        const now = sportsChoice();
        const select = document.createElement('select');
        select.className = 'df-field__input input';
        select.setAttribute('aria-label', t('settings.sports'));
        for(const k of SPORTS_CHOICES) {
            const opt = document.createElement('option');
            opt.value = k;
            opt.textContent = t(`settings.sports.${k}`);
            opt.selected = k === now;
            select.append(opt);
        }
        this.replaceChildren(select);
    }
}

if(!customElements.get('sports-select')) customElements.define('sports-select', SportsSelect);
