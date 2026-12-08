// @ts-check
//
// Full-app fullscreen toggle ([data-app-fullscreen]):
// On phones/touch screens, toggles `body.is-app-full` (hiding the in-app bottom
// bar while keeping Android's status/notification bar visible).
// On desktop, enters browser Fullscreen API while keeping the ride controls bar.
// Every change is announced as `app:fullscreen` (detail: true/false); the
// Android app hides its system bars on it (src/platform/android/index.js).
//

import { t } from '../i18n/index.js';

const ICON_ENTER = '<svg aria-hidden="true"><use href="#icon-fullscreen"></use></svg>';
const ICON_EXIT  = '<svg aria-hidden="true"><use href="#icon-fullscreen_exit"></use></svg>';

function initAppFullscreen(root = document) {
    /** @type {HTMLButtonElement | null} */
    const btn = root.querySelector('[data-app-fullscreen]');
    if(!btn) return null;

    let active = false;
    const ac = new AbortController();
    const signal = {signal: ac.signal};

    function sync() {
        document.body?.classList.toggle('is-app-full', active);
        btn.setAttribute('aria-pressed', String(active));
        const label = active ? 'layout.exitFullScreen' : 'layout.fullScreen';
        btn.dataset.i18nAria = label;
        btn.dataset.i18nTitle = label;
        btn.setAttribute('aria-label', t(label));
        btn.title = t(label);
        btn.innerHTML = active ? ICON_EXIT : ICON_ENTER;
        window.dispatchEvent(new CustomEvent('app:fullscreen', {detail: active}));
    }

    const isPhone = () => typeof window !== 'undefined' &&
        typeof window.matchMedia === 'function' &&
        window.matchMedia('(pointer: coarse)').matches;

    async function enter() {
        active = true;
        sync();
        // On phones, keep the Android notification/status bar visible by only
        // hiding the in-app navigation bar; on desktop, also enter OS fullscreen.
        if(isPhone()) return;
        try {
            const el = document.documentElement;
            if(el?.requestFullscreen) {
                await el.requestFullscreen({navigationUI: 'hide'});
            }
        } catch(_) {
            // Fall back to hiding the in-app navigation bar
        }
    }

    async function exit() {
        if(!active) return;
        active = false;
        sync();
        try {
            if(document.fullscreenElement === document.documentElement) {
                await document.exitFullscreen?.();
            }
        } catch(_) {}
    }

    btn.addEventListener('click', () => {
        if(active) exit();
        else enter();
    }, signal);

    document.addEventListener('fullscreenchange', () => {
        const isRootFull = document.fullscreenElement === document.documentElement;
        if(active && !isRootFull) {
            active = false;
            sync();
        } else if(!active && isRootFull) {
            active = true;
            sync();
        }
    }, signal);

    document.addEventListener('keydown', e => {
        if(e.key === 'Escape' && active && !document.fullscreenElement) {
            exit();
        }
    }, signal);

    sync();

    return {
        enter,
        exit,
        isActive: () => active,
        destroy() { ac.abort(); },
    };
}

if(typeof document !== 'undefined') {
    const start = () => initAppFullscreen(document);
    if(document.readyState === 'loading') document.addEventListener('DOMContentLoaded', start, {once: true});
    else start();
}

export { initAppFullscreen };
