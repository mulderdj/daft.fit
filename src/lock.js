// @ts-check
import { xf } from './functions.js';

class ScreenWakeLock {
    /** @param {{ bus?: typeof xf }} [opts] */
    constructor({ bus = xf } = {}) {
        this.bus = bus;
        /** @type {any} */
        this.sentinel = undefined;
        this.isLocked = false;
        this.isLockable = false;
        this.isVisible = false;
        /** @type {Set<string>} */
        this.holds = new Set();
        this.nativeManaged = false;
        this.active = false;
        this._requesting = false;
        this._releasing = false;
        this.abort = new AbortController();
        this.init();
    }

    init() {
        const signal = this.abort.signal;
        if (typeof document !== 'undefined') {
            this.isVisible = this.checkVisibility();
            document.addEventListener('visibilitychange', () => this.onVisibilityChange(), { signal });
        }
        if (typeof navigator !== 'undefined') {
            this.isLockable = 'wakeLock' in navigator;
        }
        if (typeof window !== 'undefined') {
            window.addEventListener('beforeunload', () => {
                this.bus.dispatch('lock:beforeunload');
            }, { signal });
            window.addEventListener('pagehide', () => {
                this.bus.dispatch('lock:pagehide');
            }, { signal });
        }
        this.bus.sub('db:watchStatus', (/** @type {string} */ status) => {
            if (status === 'started' || status === 'paused') {
                this.hold('ride');
            } else {
                this.release('ride');
            }
        }, { signal });
    }

    checkVisibility() {
        return typeof document !== 'undefined' && document.visibilityState === 'visible';
    }

    /** @param {boolean} [flag] */
    useNativeWakeLock(flag = true) {
        const next = Boolean(flag);
        if (this.nativeManaged === next) return;
        this.nativeManaged = next;
        if (this.nativeManaged && this.sentinel) {
            this.releaseScreen();
        } else if (!this.nativeManaged && this.holds.size > 0) {
            this.lockScreen();
        }
        this.bus.dispatch('wake:active', this.holds.size > 0);
    }

    /** @param {string} reason */
    hold(reason) {
        this.holds.add(String(reason));
        this.syncActive();
    }

    /** @param {string} reason */
    release(reason) {
        this.holds.delete(String(reason));
        this.syncActive();
    }

    isHeld() {
        return this.holds.size > 0;
    }

    syncActive() {
        const want = this.holds.size > 0;
        if (want !== this.active) {
            this.active = want;
            this.bus.dispatch('wake:active', want);
        }
        if (this.nativeManaged) {
            if (this.sentinel) this.releaseScreen();
            return;
        }
        if (want) {
            this.lockScreen();
        } else {
            this.releaseScreen();
        }
    }

    onVisibilityChange() {
        this.isVisible = this.checkVisibility();
        if (!this.isVisible) {
            this.bus.dispatch('lock:hidden');
            return;
        }
        if (this.holds.size > 0 && !this.nativeManaged) {
            this.lockScreen();
        }
    }

    async lockScreen() {
        if (!this.isLockable || !this.checkVisibility() || this.nativeManaged || this.holds.size === 0 || this.sentinel || this._requesting) {
            return;
        }

        this._requesting = true;
        try {
            const sentinel = await navigator.wakeLock.request('screen');
            if (this.holds.size === 0 || this.nativeManaged || !this.checkVisibility()) {
                try { await sentinel?.release?.(); } catch {}
                return;
            }
            this.sentinel = sentinel;
            this.isLocked = true;

            sentinel.addEventListener?.('release', () => {
                const intentional = this._releasing;
                if (this.sentinel === sentinel) {
                    this.sentinel = undefined;
                    this.isLocked = false;
                }
                if (!intentional) {
                    this.bus.dispatch('lock:release');
                }
            });
        } catch {
            this.isLocked = false;
        } finally {
            this._requesting = false;
        }
    }

    async releaseScreen() {
        const sentinel = this.sentinel;
        if (!sentinel) return;
        this._releasing = true;
        this.sentinel = undefined;
        this.isLocked = false;
        try {
            await sentinel.release?.();
        } catch {
            // already released
        } finally {
            this._releasing = false;
        }
    }

    destroy() {
        this.holds.clear();
        this.active = false;
        this.abort.abort();
        return this.releaseScreen();
    }
}

const lock = new ScreenWakeLock();

export { lock, ScreenWakeLock };
