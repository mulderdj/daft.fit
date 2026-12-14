// @ts-check
//
// <activity-kind-select>: what the next activity is: a ride or a run, indoors
// or out (activity-kind.js). A small badge on Start shows it; holding Start
// (or right-clicking it, or Shift+F10 / the menu key on it) opens a menu to
// change it, and a short tap still just starts. Fixed once the activity has
// started. With one sport chosen in Settings > Sports, only that sport's kinds
// are offered. Below them, Share Live Beacon (Phase 9c): a circle to share this
// ride with live, or Stop sharing; that part stays open during a paused ride.

import { xf } from '../functions.js';
import { t, onLocaleChange } from '../i18n/index.js';
import { ACTIVITY_KINDS, setActivityKind, storedKind, isRun } from '../activity-kind.js';
import { allowsSport } from '../sports-choice.js';
import { liveChoices, startLive, stopLive } from '../live-share.js';

/** How long Start is held before the menu opens. */
export const HOLD_MS = 500;
// a finger that wanders this far is scrolling, not holding
const SLOP_PX = 12;

/** @type {Record<string, string>} */
const ICON = {
    'ride-indoor': '#icon-trainer',
    'ride-outdoor': '#icon-directions_bike',
    'run-indoor': '#icon-treadmill',
    'run-outdoor': '#icon-directions_run',
};

/** @param {string} s */
const esc = (s) => String(s).replace(/[&<>"']/g, c => ({'&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;'})[c] ?? c);

const svgIcon = (/** @type {string} */ href, /** @type {string} */ cls) =>
    `<svg class="${cls}" width="20" height="20" aria-hidden="true"><use href="${href}"></use></svg>`;

class ActivityKindSelect extends HTMLElement {
    connectedCallback() {
        this.abort = new AbortController();
        const signal = {signal: this.abort.signal};
        this.kind = storedKind();
        this.locked = false;
        this.start = /** @type {HTMLElement | null} */ (document.querySelector('#watch-start'));
        this.badge = this.start?.querySelector('[data-kind-badge]') ?? null;
        this.menu = document.createElement('div');
        this.menu.className = 'kind-menu';
        this.menu.setAttribute('role', 'menu');
        this.menu.hidden = true;
        this.replaceChildren(this.menu);

        xf.sub('db:activityKind', (/** @type {string} */ k) => {
            const changed = k !== this.kind;
            this.kind = k;
            this.render();
            if(changed && this.picked) xf.dispatch('ui:toast', {text: t(`activityKind.${k}`), duration: 1800});
            this.picked = false;
        }, signal);
        xf.sub('db:watchStatus', (/** @type {string} */ s) => {
            this.locked = s === 'started' || s === 'paused';
            if(this.locked) this.close(false);
            this.render();
        }, signal);
        xf.sub('sports:changed', () => this.render(), signal);
        xf.sub('live:state', () => this.render(), signal);
        xf.sub('circles:changed', () => this.render(), signal);
        this.offLocale = onLocaleChange(() => this.render());

        this.bindHold(signal);
        this.menu.addEventListener('click', e => {
            const live = e.target instanceof Element ? e.target.closest('[data-live-act]') : null;
            if(live instanceof HTMLElement) { this.onLive(live); return; }
            const item = e.target instanceof Element ? e.target.closest('[data-kind]') : null;
            if(!(item instanceof HTMLElement)) return;
            this.picked = true;
            setActivityKind(/** @type {import('../activity-kind.js').ActivityKind} */ (item.dataset.kind));
            this.close();
        }, signal);
        this.menu.addEventListener('keydown', e => this.onMenuKey(e), signal);
        document.addEventListener('pointerdown', e => {
            if(this.menu.hidden || !(e.target instanceof Node) || this.menu.contains(e.target)) return;
            this.close(false);
        }, {capture: true, ...signal});
        window.addEventListener('resize', () => this.close(false), signal);
        this.render();
    }

    disconnectedCallback() {
        clearTimeout(this.holdTimer);
        this.abort?.abort();
        this.offLocale?.();
    }

    /** Hold on Start opens the menu, and the click that ends the hold doesn't start. @param {{signal: AbortSignal}} signal */
    bindHold(signal) {
        const start = this.start;
        if(!start) return;
        /** @type {{x: number, y: number} | null} */
        let down = null;
        const cancel = () => { clearTimeout(this.holdTimer); down = null; };
        start.addEventListener('pointerdown', e => {
            if(!this.canOpen() || e.button > 0) return;
            down = {x: e.clientX, y: e.clientY};
            clearTimeout(this.holdTimer);
            this.holdTimer = setTimeout(() => { down = null; this.held = true; this.open(); }, HOLD_MS);
        }, signal);
        start.addEventListener('pointermove', e => {
            if(down && Math.hypot(e.clientX - down.x, e.clientY - down.y) > SLOP_PX) cancel();
        }, signal);
        for(const type of ['pointerup', 'pointercancel', 'pointerleave']) start.addEventListener(type, cancel, signal);
        // the long-press menu of the system (Android) and a right click
        start.addEventListener('contextmenu', e => {
            e.preventDefault();
            if(!this.canOpen()) return;
            cancel();
            this.held = true;
            this.open();
        }, signal);
        start.addEventListener('keydown', e => {
            if(!this.canOpen() || !(e.key === 'ContextMenu' || (e.shiftKey && e.key === 'F10'))) return;
            e.preventDefault();
            this.open();
        }, signal);
        // before any other click handler: a hold is not a tap
        window.addEventListener('click', e => {
            if(!this.held) return;
            if(!(e.target instanceof Element) || !e.target.closest('#watch-start')) return;
            this.held = false;
            e.stopPropagation();
            e.preventDefault();
        }, {capture: true, ...signal});
    }

    /** The menu opens before a ride, and during a paused one when there is something to share. */
    canOpen() {
        if(!this.locked) return true;
        const c = this.liveNow();
        return !!c.sending || c.circles.length > 0;
    }

    liveNow() {
        try { return liveChoices(); } catch { return {sending: null, circles: [], zones: 1}; }
    }

    /** @param {HTMLElement} el */
    onLive(el) {
        const act = el.dataset.liveAct;
        this.close();
        if(act === 'stop') { stopLive(); return; }
        if(act === 'zones') { xf.dispatch('ui:page-set', 'settings'); return; }
        const problem = startLive(el.dataset.circle ?? '');
        if(problem) xf.dispatch('ui:toast', {text: problem, tone: 'warn', duration: 4000});
        else xf.dispatch('ui:toast', {text: t('beacon.pill', {circle: el.textContent?.trim() ?? ''}), duration: 2000});
    }

    liveHtml() {
        const c = this.liveNow();
        if(!c.sending && !c.circles.length) return '';
        const icon = svgIcon('#icon-sensors', 'kind-menu__icon');
        const items = c.sending
            ? `<button type="button" class="kind-menu__item" role="menuitemradio" aria-checked="true" data-live-act="stop">${icon}<span>${esc(t('beacon.stop'))}</span></button>`
            : c.circles.map(x => `<button type="button" class="kind-menu__item" role="menuitem" data-live-act="start" data-circle="${esc(x.id)}">${icon}<span>${esc(x.name)}</span></button>`).join('');
        const head = c.sending ? t(c.sending.hidden ? 'beacon.pillHidden' : 'beacon.pill', {circle: c.sending.name}) : t('beacon.toggle');
        const tip = !c.sending && c.zones === 0 ? `<button type="button" class="kind-menu__note kind-menu__tip" data-live-act="zones">${esc(t('beacon.noZone'))}</button>` : '';
        return `${this.locked ? '' : '<div class="kind-menu__sep" role="separator"></div>'}<p class="kind-menu__title">${esc(head)}</p>${items}${tip}`;
    }

    kinds() {
        return ACTIVITY_KINDS.filter(k => k === this.kind || allowsSport(isRun(k) ? 'running' : 'cycling'));
    }

    open() {
        if(!this.canOpen() || !this.start || !this.menu.hidden) return;
        this.render();
        const r = this.start.getBoundingClientRect();
        this.menu.style.bottom = `${Math.max(8, window.innerHeight - r.top + 8)}px`;
        this.menu.style.right = `${Math.max(8, window.innerWidth - r.right)}px`;
        this.menu.hidden = false;
        this.start.setAttribute('aria-expanded', 'true');
        navigator.vibrate?.(15);
        const current = this.menu.querySelector('[aria-checked="true"]') ?? this.menu.querySelector('.kind-menu__item');
        if(current instanceof HTMLElement) current.focus();
    }

    close(focusStart = true) {
        if(this.menu.hidden) return;
        this.menu.hidden = true;
        this.start?.setAttribute('aria-expanded', 'false');
        if(focusStart) this.start?.focus();
    }

    /** @param {KeyboardEvent} e */
    onMenuKey(e) {
        const items = /** @type {HTMLElement[]} */ ([...this.menu.querySelectorAll('.kind-menu__item')]);
        const i = items.indexOf(/** @type {HTMLElement} */ (document.activeElement));
        if(e.key === 'Escape' || e.key === 'Tab') { e.preventDefault(); this.close(); return; }
        const step = e.key === 'ArrowDown' ? 1 : e.key === 'ArrowUp' ? -1 : 0;
        if(step) { e.preventDefault(); items[(i + step + items.length) % items.length]?.focus(); }
        if(e.key === 'Home') { e.preventDefault(); items[0]?.focus(); }
        if(e.key === 'End') { e.preventDefault(); items[items.length - 1]?.focus(); }
    }

    render() {
        const label = t(`activityKind.${this.kind}`);
        this.dataset.kind = this.kind;
        this.menu.setAttribute('aria-label', t('activityKind.label'));
        const live = this.liveNow().sending;
        this.menu.innerHTML = (this.locked ? [] : this.kinds()).map(k => `
            <button type="button" class="kind-menu__item" role="menuitemradio" data-kind="${k}" aria-checked="${k === this.kind}">
                ${svgIcon(ICON[k], 'kind-menu__icon')}<span>${t(`activityKind.${k}`)}</span>
            </button>`).join('') + this.liveHtml();
        if(this.badge instanceof HTMLElement) {
            this.badge.innerHTML = svgIcon(ICON[this.kind] ?? ICON['ride-indoor'], 'watch-start__kind-icon');
            this.badge.dataset.kind = this.kind;
        }
        if(this.start) {
            this.start.dataset.kind = this.kind;
            if(live) this.start.dataset.live = '1'; else delete this.start.dataset.live;
            this.start.setAttribute('aria-haspopup', 'menu');
            this.start.setAttribute('aria-description', `${label}. ${t('activityKind.holdHint')}`);
            this.start.title = `${t('ride.startRide')}: ${label} (${t('activityKind.holdHint')})`;
        }
    }
}

customElements.define('activity-kind-select', ActivityKindSelect);

export { ActivityKindSelect };
