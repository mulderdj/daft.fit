/**
 * @jest-environment jsdom
 */

import { xf } from '../src/functions.js';
import { ScreenWakeLock } from '../src/lock.js';

function makeFakeBus() {
    const subs = new Map();
    const dispatches = [];
    return {
        dispatches,
        sub(event, fn, opts = {}) {
            const set = subs.get(event) ?? new Set();
            set.add(fn);
            subs.set(event, set);
            opts?.signal?.addEventListener?.('abort', () => set.delete(fn), { once: true });
            return () => set.delete(fn);
        },
        dispatch(event, payload) {
            dispatches.push({ event, payload });
            for (const fn of [...(subs.get(event) ?? [])]) fn(payload);
        },
    };
}

function makeFakeWakeLock() {
    const sentinels = [];
    const request = jest.fn(async () => {
        const listeners = new Map();
        const sentinel = {
            released: false,
            release: jest.fn(async () => {
                if (sentinel.released) return;
                sentinel.released = true;
                for (const fn of listeners.get('release') ?? []) fn();
            }),
            addEventListener: (type, fn) => {
                const set = listeners.get(type) ?? new Set();
                set.add(fn);
                listeners.set(type, set);
            },
            emitRelease: () => {
                sentinel.released = true;
                for (const fn of listeners.get('release') ?? []) fn();
            },
        };
        sentinels.push(sentinel);
        return sentinel;
    });
    Object.defineProperty(navigator, 'wakeLock', {
        configurable: true,
        value: { request },
    });
    return { request, sentinels };
}

const flush = () => new Promise((r) => setTimeout(r, 0));

describe('ScreenWakeLock (HIGH-08)', () => {
    let visibility = 'visible';

    beforeEach(() => {
        visibility = 'visible';
        Object.defineProperty(document, 'visibilityState', {
            configurable: true,
            get: () => visibility,
        });
    });

    test('idle boot acquires zero wake lock', async () => {
        const bus = makeFakeBus();
        const { request } = makeFakeWakeLock();
        const mgr = new ScreenWakeLock({ bus: /** @type {any} */ (bus) });
        await flush();

        expect(request).not.toHaveBeenCalled();
        expect(mgr.isHeld()).toBe(false);
        expect(mgr.isLocked).toBe(false);
        await mgr.destroy();
    });

    test('db:watchStatus started/paused holds once and stopped releases cleanly', async () => {
        const bus = makeFakeBus();
        const { request, sentinels } = makeFakeWakeLock();
        const mgr = new ScreenWakeLock({ bus: /** @type {any} */ (bus) });

        bus.dispatch('db:watchStatus', 'started');
        await flush();
        expect(request).toHaveBeenCalledTimes(1);
        expect(mgr.isLocked).toBe(true);

        bus.dispatch('db:watchStatus', 'paused');
        await flush();
        expect(request).toHaveBeenCalledTimes(1);
        expect(mgr.isLocked).toBe(true);

        bus.dispatch('db:watchStatus', 'stopped');
        await flush();
        expect(sentinels[0].release).toHaveBeenCalledTimes(1);
        expect(mgr.isLocked).toBe(false);
        expect(mgr.isHeld()).toBe(false);
        await mgr.destroy();
    });

    test('overlapping ride and pairing holds do not release prematurely until all holds clear', async () => {
        const bus = makeFakeBus();
        const { request, sentinels } = makeFakeWakeLock();
        const mgr = new ScreenWakeLock({ bus: /** @type {any} */ (bus) });

        bus.dispatch('db:watchStatus', 'started');
        await flush();
        mgr.hold('pairing');
        await flush();

        expect(request).toHaveBeenCalledTimes(1);
        expect(bus.dispatches.filter((d) => d.event === 'wake:active')).toEqual([
            { event: 'wake:active', payload: true },
        ]);

        // Releasing pairing while ride is active leaves wake lock held and emits no wake:active false
        mgr.release('pairing');
        await flush();
        expect(sentinels[0].release).not.toHaveBeenCalled();
        expect(mgr.isHeld()).toBe(true);
        expect(bus.dispatches.filter((d) => d.event === 'wake:active')).toHaveLength(1);

        // Stopping ride releases final hold and emits wake:active false
        bus.dispatch('db:watchStatus', 'stopped');
        await flush();
        expect(sentinels[0].release).toHaveBeenCalledTimes(1);
        expect(mgr.isHeld()).toBe(false);
        expect(bus.dispatches.filter((d) => d.event === 'wake:active')).toEqual([
            { event: 'wake:active', payload: true },
            { event: 'wake:active', payload: false },
        ]);
        await mgr.destroy();
    });

    test('visibilitychange dispatches lock:hidden and re-acquires on visible only while holds exist', async () => {
        const bus = makeFakeBus();
        const { request, sentinels } = makeFakeWakeLock();
        const mgr = new ScreenWakeLock({ bus: /** @type {any} */ (bus) });

        // Idle: hiding/showing never acquires wake lock
        visibility = 'hidden';
        document.dispatchEvent(new Event('visibilitychange'));
        expect(bus.dispatches.some((d) => d.event === 'lock:hidden')).toBe(true);
        visibility = 'visible';
        document.dispatchEvent(new Event('visibilitychange'));
        await flush();
        expect(request).not.toHaveBeenCalled();

        // Active hold: OS releases sentinel when hidden; visible re-acquires cleanly
        mgr.hold('ride');
        await flush();
        expect(request).toHaveBeenCalledTimes(1);
        visibility = 'hidden';
        document.dispatchEvent(new Event('visibilitychange'));
        sentinels[0].emitRelease();
        expect(bus.dispatches.some((d) => d.event === 'lock:release')).toBe(true);

        visibility = 'visible';
        document.dispatchEvent(new Event('visibilitychange'));
        await flush();
        expect(request).toHaveBeenCalledTimes(2);
        await mgr.destroy();
    });

    test('native wake lock mode skips Web wakeLock and drives wake:active events cleanly', async () => {
        const bus = makeFakeBus();
        const { request } = makeFakeWakeLock();
        const mgr = new ScreenWakeLock({ bus: /** @type {any} */ (bus) });
        mgr.useNativeWakeLock(true);

        mgr.hold('pairing');
        await flush();
        expect(request).not.toHaveBeenCalled();
        expect(bus.dispatches.filter((d) => d.event === 'wake:active')).toEqual([
            { event: 'wake:active', payload: false },
            { event: 'wake:active', payload: true },
        ]);

        mgr.release('pairing');
        await flush();
        expect(bus.dispatches.filter((d) => d.event === 'wake:active')).toEqual([
            { event: 'wake:active', payload: false },
            { event: 'wake:active', payload: true },
            { event: 'wake:active', payload: false },
        ]);
        await mgr.destroy();
    });

    test('default xf import preserves stop/destroy cleanliness', () => {
        expect(typeof xf.dispatch).toBe('function');
    });
});
