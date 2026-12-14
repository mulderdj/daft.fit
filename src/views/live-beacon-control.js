// @ts-check
//
// <live-beacon-control>: on the ride screen, Share Live Beacon with a circle
// picker before or during a ride (off by default every ride), and while live
// a pill, "Live with <Circle>", that offers Stop sharing. Shown only to a
// rider in a circle they can share with.

import { xf } from '../functions.js';
import { t, onLocaleChange } from '../i18n/index.js';
import { esc } from './training/format.js';
import { liveBeacon, shareCircles, sharePosts } from '../daft-backend/index.js';
import { startLive, stopLive } from '../live-share.js';

class LiveBeaconControl extends HTMLElement {
    connectedCallback() {
        this.abort = new AbortController();
        const signal = {signal: this.abort.signal};
        this.open = false;
        xf.sub('live:changed', () => this.render(), signal);
        xf.sub('circles:changed', () => this.render(), signal);
        this.offLocale = onLocaleChange(() => this.render());
        this.addEventListener('click', e => this.onClick(e), signal);
        this.addEventListener('keydown', e => { if(e.key === 'Escape' && this.open) { this.open = false; this.render(); this.querySelector('button')?.focus(); } }, signal);
        document.addEventListener('pointerdown', e => {
            if(this.open && e.target instanceof Node && !this.contains(e.target)) { this.open = false; this.render(); }
        }, {capture: true, ...signal});
        this.render();
    }

    disconnectedCallback() {
        this.abort?.abort();
        this.offLocale?.();
    }

    /** Circles with a current key, by name. */
    circles() {
        try {
            return shareCircles.liveKeys().map(k => ({id: k.circle, name: shareCircles.get(k.circle)?.name ?? ''}));
        } catch {
            return [];
        }
    }

    /** @param {Event} e */
    onClick(e) {
        const el = e.target instanceof Element ? e.target.closest('[data-live-act]') : null;
        if(!el) return;
        const act = el.getAttribute('data-live-act');
        if(act === 'menu') this.open = !this.open;
        if(act === 'start') {
            this.open = false;
            const problem = startLive(el.getAttribute('data-circle') ?? '');
            if(problem) xf.dispatch('ui:toast', {text: problem, tone: 'warn', duration: 4000});
        }
        if(act === 'stop') { this.open = false; stopLive(); }
        if(act === 'zones') { this.open = false; xf.dispatch('ui:page-set', 'settings'); }
        this.render();
        if(this.open) /** @type {HTMLElement | null} */ (this.querySelector('.live-menu [data-live-act]'))?.focus();
    }

    render() {
        const sending = liveBeacon.sending();
        const circles = this.circles();
        this.hidden = !sending && circles.length === 0;
        if(this.hidden) { this.replaceChildren(); return; }
        const name = sending ? (shareCircles.get(sending.circle)?.name ?? '') : '';
        const label = sending ? t(sending.hidden ? 'beacon.pillHidden' : 'beacon.pill', {circle: name}) : t('beacon.toggle');
        let zones = 1;
        try { zones = sharePosts.getSettings().zones.length; } catch { /* no settings yet */ }
        const menu = !this.open ? '' : sending
            ? `<div class="live-menu" role="menu">
                <button type="button" class="live-menu__item" role="menuitem" data-live-act="stop">${esc(t('beacon.stop'))}</button>
               </div>`
            : `<div class="live-menu" role="menu" aria-label="${esc(t('beacon.pickCircle'))}">
                <p class="live-menu__title">${esc(t('beacon.pickCircle'))}</p>
                ${circles.length
                    ? circles.map(c => `<button type="button" class="live-menu__item" role="menuitem" data-live-act="start" data-circle="${esc(c.id)}">${esc(c.name)}</button>`).join('')
                    : `<p class="live-menu__note">${esc(t('beacon.noCircle'))}</p>`}
                ${zones === 0 ? `<button type="button" class="live-menu__note live-menu__tip" data-live-act="zones">${esc(t('beacon.noZone'))}</button>` : ''}
               </div>`;
        this.innerHTML = `
            <button type="button" class="live-pill${sending ? ' live-pill--on' : ''}${sending?.hidden ? ' live-pill--hidden' : ''}" data-live-act="menu"
                aria-haspopup="menu" aria-expanded="${this.open}">
                <svg class="live-pill__icon" width="18" height="18" aria-hidden="true"><use href="#icon-sensors"></use></svg>
                <span class="live-pill__text">${esc(label)}</span>
            </button>${menu}`;
    }
}

if(!customElements.get('live-beacon-control')) customElements.define('live-beacon-control', LiveBeaconControl);

export { LiveBeaconControl };
