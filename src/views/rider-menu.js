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
import { confirmAction } from './confirm.js';

class RiderMenu extends HTMLElement {
    connectedCallback() {
        this.innerHTML = `
            <button type="button" class="rm--pill pill">
                <span class="rm--avatar"></span>
                <span class="rm--name sr-only"></span>
                <span class="rm--dot" aria-hidden="true"></span>
                <span class="rm--badge" data-you-badge hidden></span>
            </button>
            <button type="button" class="rm--live-badge" data-live-badge hidden>
                <svg width="14" height="14" aria-hidden="true"><use href="#icon-sensors"></use></svg>
            </button>`;

        /** @type {HTMLElement} */
        this.$pill = this.querySelector('.rm--pill');
        this.abort = new AbortController();
        const signal = {signal: this.abort.signal};
        this.$pill.addEventListener('click', () => xf.dispatch('ui:page-set', 'you'), signal);
        window.addEventListener('riders:changed', () => this.renderPill(), signal);
        // what the paired computer asks waits on You: its count on the pill that opens it
        window.addEventListener('you:requests', (e) => {
            const n = Number(/** @type {CustomEvent} */ (e).detail) || 0;
            const badge = /** @type {HTMLElement} */ (this.querySelector('[data-you-badge]'));
            badge.textContent = n ? String(n) : '';
            badge.hidden = !n;
        }, signal);
        // Phase 9c: while the ride is shared live, a red badge says so; a tap offers Stop sharing
        this.$live = /** @type {HTMLElement} */ (this.querySelector('[data-live-badge]'));
        this.live = null;
        xf.sub('live:state', (/** @type {{name: string, hidden: boolean} | null} */ s) => { this.live = s; this.renderLive(); }, signal);
        this.$live.addEventListener('click', async () => {
            if(!this.live) return;
            const ok = await confirmAction({title: t('beacon.pill', {circle: this.live.name}), confirmLabel: t('beacon.stop'), danger: true});
            if(ok) xf.dispatch('ui:live-stop');
        }, signal);
        this._offLocale = onLocaleChange(() => { this.renderPill(); this.renderLive(); });
        this.renderPill();
        this.renderLive();
    }

    renderLive() {
        const s = this.live;
        this.$live.hidden = !s;
        this.classList.toggle('rm--is-live', !!s);
        if(!s) return;
        const label = t(s.hidden ? 'beacon.pillHidden' : 'beacon.pill', {circle: s.name});
        this.$live.setAttribute('aria-label', label);
        this.$live.title = label;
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
