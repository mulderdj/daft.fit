// @ts-check
//
// Navigation shell (<app-bar>): left navigation rail on desktop/tablet (>= 900 px)
// and bottom tab bar on phones, paired with a contextual Ride dock on the Ride
// page and a compact Active Session mini-bar when riding/paused on other pages.
// On the Ride page the ride controls float above the bar and step away after
// a moment (data-controls="away"); a touch, the mouse or a key brings them back.
//

import { xf } from '../functions.js';

/** How long the ride controls stay after the last touch (ms). */
const CONTROLS_AWAY_MS = 2000;

function barMode(watchStatus) {
    return (watchStatus === 'started' || watchStatus === 'paused') ? 'riding' : 'idle';
}

function fmtElapsed(sec) {
    const s = Math.max(0, Math.floor(Number(sec) || 0));
    const h = Math.floor(s / 3600);
    const m = Math.floor((s % 3600) / 60);
    const r = s % 60;
    const pad = n => String(n).padStart(2, '0');
    return h > 0 ? `${h}:${pad(m)}:${pad(r)}` : `${m}:${pad(r)}`;
}

class AppBar extends HTMLElement {
    connectedCallback() {
        this.abort = new AbortController();
        const signal = {signal: this.abort.signal};
        this.dataset.mode = this.dataset.mode || 'idle';
        this.dataset.page = this.dataset.page || document.querySelector('.page.active')?.getAttribute('page') || 'home';
        this.$menu = this.querySelector('.app-bar__menu');
        this.$live = /** @type {HTMLElement | null} */ (this.querySelector('[data-bar-live]'));
        this.$return = /** @type {HTMLElement | null} */ (this.querySelector('[data-bar-return]'));
        this.liveState = {power: 0, hr: 0, elapsed: 0};

        const syncChrome = () => {
            const awayRiding = this.dataset.mode === 'riding' && this.dataset.page !== 'home';
            if(this.$live) this.$live.hidden = !awayRiding;
            if(this.$return) this.$return.hidden = !awayRiding;
            document.body?.setAttribute('data-shell-page', this.dataset.page || 'home');
            document.body?.setAttribute('data-shell-mode', this.dataset.mode || 'idle');
            if(awayRiding) this.renderLive();
        };

        xf.sub('db:watchStatus', status => {
            this.dataset.mode = barMode(status);
            if(this.dataset.mode === 'idle') this.closeMenu();
            syncChrome();
        }, signal);

        xf.sub('db:page', page => {
            const next = typeof page === 'string' ? page : page?.page;
            if(typeof next === 'string' && next) {
                this.dataset.page = next;
                this.closeMenu();
                syncChrome();
            }
        }, signal);

        xf.sub('db:power1s', p => {
            this.liveState.power = Math.round(Number(p) || 0);
            if(this.dataset.mode === 'riding' && this.dataset.page !== 'home') this.renderLive();
        }, signal);
        xf.sub('db:heartRate', hr => {
            this.liveState.hr = Math.round(Number(hr) || 0);
            if(this.dataset.mode === 'riding' && this.dataset.page !== 'home') this.renderLive();
        }, signal);
        xf.sub('db:elapsed', sec => {
            this.liveState.elapsed = Number(sec) || 0;
            if(this.dataset.mode === 'riding' && this.dataset.page !== 'home') this.renderLive();
        }, signal);

        this.$return?.addEventListener('click', () => xf.dispatch('ui:page-set', 'home'), signal);
        this.$menu?.addEventListener('click', () => this.toggleMenu(), signal);
        this.querySelector('.app-bar__tabs')?.addEventListener('click', () => this.closeMenu(), signal);

        document.addEventListener('keydown', e => {
            if(e.key === 'Escape' && this.hasAttribute('data-menu-open')) {
                e.preventDefault();
                this.closeMenu();
                /** @type {HTMLElement | null} */ (this.$menu)?.focus?.();
            }
        }, signal);
        document.addEventListener('pointerdown', e => {
            if(this.hasAttribute('data-menu-open') && e.target instanceof Node && !this.contains(e.target)) {
                this.closeMenu();
            }
        }, signal);

        // the ride controls: back at a touch, away after a moment
        this.$controls = /** @type {HTMLElement | null} */ (this.querySelector('.app-bar__controls'));
        const wake = () => this.showControls();
        document.addEventListener('pointerdown', wake, {...signal, capture: true});
        document.addEventListener('keydown', wake, {...signal, capture: true});
        let movedAt = 0;
        document.addEventListener('pointermove', e => {
            if(e.pointerType !== 'mouse' || Date.now() - movedAt < 250) return;
            movedAt = Date.now();
            wake();
        }, signal);
        xf.sub('db:page', () => this.showControls(), signal);
        xf.sub('db:watchStatus', () => this.showControls(), signal);

        syncChrome();
        this.showControls();
    }

    disconnectedCallback() {
        this.abort?.abort();
        clearTimeout(this.awayTimer);
    }

    /** Whether the controls must stay: in use (keyboard focus, the mouse on them) or End armed for its second tap. */
    controlsHeld() {
        const c = this.$controls;
        if(!c) return false;
        return c.contains(document.activeElement) || c.matches(':hover') || !!c.querySelector('[data-armed="1"]');
    }

    /** Shows the ride controls; on the Ride page they step away again after a moment. */
    showControls() {
        clearTimeout(this.awayTimer);
        this.dataset.controls = 'shown';
        if(this.dataset.page !== 'home') return;
        const later = () => {
            if(this.controlsHeld()) { this.awayTimer = setTimeout(later, CONTROLS_AWAY_MS); return; }
            this.dataset.controls = 'away';
        };
        this.awayTimer = setTimeout(later, CONTROLS_AWAY_MS);
    }

    renderLive() {
        if(!this.$live) return;
        const parts = [`${this.liveState.power} W`];
        if(this.liveState.hr > 0) parts.push(`${this.liveState.hr} bpm`);
        parts.push(fmtElapsed(this.liveState.elapsed));
        this.$live.textContent = parts.join(' · ');
    }

    toggleMenu() {
        const open = !this.hasAttribute('data-menu-open');
        this.toggleAttribute('data-menu-open', open);
        this.$menu?.setAttribute('aria-expanded', String(open));
    }

    closeMenu() {
        this.removeAttribute('data-menu-open');
        this.$menu?.setAttribute('aria-expanded', 'false');
    }
}

customElements.define('app-bar', AppBar);

export { barMode };
