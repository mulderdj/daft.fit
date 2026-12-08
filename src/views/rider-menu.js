// @ts-check
//
// <rider-menu>: the athlete's photo pill in the page headers. A tap opens
// You (#you): profile, equipment, challenges, circles and the athletes on
// this device. rider-pill.js moves this one element between page headers.
//

import { xf } from '../functions.js';
import { riders } from '../riders.js';
import { avatarMarkup } from './athlete-profile.js';
import { t, onLocaleChange } from '../i18n/index.js';

class RiderMenu extends HTMLElement {
    connectedCallback() {
        this.innerHTML = `
            <button type="button" class="rm--pill pill">
                <span class="rm--avatar"></span>
                <span class="rm--name sr-only"></span>
                <span class="rm--dot" aria-hidden="true"></span>
            </button>`;

        /** @type {HTMLElement} */
        this.$pill = this.querySelector('.rm--pill');
        this.abort = new AbortController();
        const signal = {signal: this.abort.signal};
        this.$pill.addEventListener('click', () => xf.dispatch('ui:page-set', 'you'), signal);
        window.addEventListener('riders:changed', () => this.renderPill(), signal);
        this._offLocale = onLocaleChange(() => this.renderPill());
        this.renderPill();
    }

    renderPill() {
        const r = riders.current();
        this.$pill.querySelector('.rm--avatar').innerHTML = avatarMarkup(r);
        this.$pill.querySelector('.rm--name').textContent = r.name;
        this.$pill.dataset.sync = 'off';
        this.$pill.title = r.name;
        this.$pill.setAttribute('aria-label', t('you.open', {name: r.name}));
    }

    disconnectedCallback() {
        this.abort?.abort();
        this._offLocale?.();
        this._offLocale = null;
    }
}

customElements.define('rider-menu', RiderMenu);

export { RiderMenu };
