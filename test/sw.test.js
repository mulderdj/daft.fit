/**
 * @jest-environment jsdom
 */
import fs from 'node:fs';
import path from 'node:path';
import { registerServiceWorker } from '../src/sw-register.js';

function loadSw({ cacheKeys = [], version = 'test-v1', manifest = ['/assets/main.js'] } = {}) {
    const listeners = {};
    const store = new Map();
    const cache = {
        put: jest.fn(async (key, res) => { store.set(typeof key === 'string' ? key : key.url, res); }),
        match: jest.fn(async (key) => store.get(typeof key === 'string' ? key : key.url)),
        addAll: jest.fn(async () => {}),
        add: jest.fn(async () => {}),
    };
    const cachesMock = {
        open: jest.fn(async () => cache),
        keys: jest.fn(async () => [...cacheKeys]),
        delete: jest.fn(async () => true),
    };
    const swSelf = {
        location: { origin: 'https://daft.local' },
        addEventListener: (type, fn) => { listeners[type] = fn; },
        skipWaiting: jest.fn(),
        clients: { claim: jest.fn(async () => {}) },
    };
    const src = fs.readFileSync(path.resolve(process.cwd(), 'src/sw.js'), 'utf8');
    const runSw = new Function('self', 'caches', 'fetch', 'URL', '__DAFT_MANIFEST__', '__DAFT_VERSION__', src);
    return { listeners, cache, cachesMock, swSelf, run: (fetchMock = jest.fn()) => runSw(swSelf, cachesMock, fetchMock, URL, manifest, version) };
}

function makeFakeBus() {
    const subs = new Map();
    const dispatches = [];
    return {
        dispatches,
        sub(event, fn) {
            const set = subs.get(event) ?? new Set();
            set.add(fn);
            subs.set(event, set);
            return () => set.delete(fn);
        },
        dispatch(event, payload) {
            dispatches.push({ event, payload });
            for (const fn of subs.get(event) ?? []) fn(payload);
        },
    };
}

function makeFakeSwContainer({ hasController = true } = {}) {
    const containerListeners = new Map();
    const regListeners = new Map();
    const reg = {
        installing: null,
        waiting: null,
        addEventListener: (type, fn) => {
            const set = regListeners.get(type) ?? new Set();
            set.add(fn);
            regListeners.set(type, set);
        },
        emit: (type) => { for (const fn of regListeners.get(type) ?? []) fn(); },
    };
    return {
        reg,
        container: {
            controller: hasController ? {} : null,
            register: jest.fn(async () => reg),
            addEventListener: (type, fn) => {
                const set = containerListeners.get(type) ?? new Set();
                set.add(fn);
                containerListeners.set(type, set);
            },
            emit: (type) => { for (const fn of containerListeners.get(type) ?? []) fn(); },
        },
    };
}

describe('service worker navigation cache isolation', () => {
    test('navigating to /privacy.html does not overwrite cached / SPA shell', async () => {
        const makeRes = (body) => ({
            ok: true,
            status: 200,
            type: 'basic',
            body,
            clone() { return makeRes(body); },
        });
        let online = true;
        const fetchMock = jest.fn(async (req) => {
            if (!online) throw new Error('offline');
            const url = typeof req === 'string' ? req : req.url;
            if (url.endsWith('/privacy.html')) return makeRes('<html>Privacy Policy</html>');
            return makeRes('<html>DAFT.fit SPA</html>');
        });

        const { listeners, run } = loadSw({ manifest: [] });
        run(fetchMock);

        const nav = async (pathname) => {
            let responsePromise;
            const waits = [];
            listeners.fetch({
                request: { method: 'GET', mode: 'navigate', url: `https://daft.local${pathname}` },
                respondWith: (p) => { responsePromise = p; },
                waitUntil: (p) => { waits.push(p); },
            });
            const res = await responsePromise;
            await Promise.all(waits);
            return res;
        };

        const home = await nav('/');
        expect(home.body).toBe('<html>DAFT.fit SPA</html>');

        const privacy = await nav('/privacy.html');
        expect(privacy.body).toBe('<html>Privacy Policy</html>');

        online = false;
        const offlineHome = await nav('/');
        expect(offlineHome.body).toBe('<html>DAFT.fit SPA</html>');
    });

    test('activate prunes only old app-shell caches and preserves daft-map-v1 and fonts', async () => {
        const keys = [
            'daft-v0.2.2',
            'daft-a1b2c3d4e5f6',
            'daft-shell-old123',
            'daft-shell-test-v1',
            'daft-fonts',
            'daft-fonts-v1',
            'daft-map-v1',
            'other-cache',
        ];
        const { listeners, cachesMock, swSelf, run } = loadSw({ cacheKeys: keys, version: 'test-v1' });
        run();

        const waits = [];
        listeners.activate({ waitUntil: (p) => waits.push(p) });
        await Promise.all(waits);

        expect(cachesMock.delete.mock.calls.map(([k]) => k)).toEqual([
            'daft-v0.2.2',
            'daft-a1b2c3d4e5f6',
            'daft-shell-old123',
        ]);
        expect(swSelf.clients.claim).toHaveBeenCalledTimes(1);
    });

    test('install waits for explicit SKIP_WAITING message before skipping waiting', async () => {
        const { listeners, swSelf, run } = loadSw();
        run();

        const waits = [];
        listeners.install({ waitUntil: (p) => waits.push(p) });
        await Promise.all(waits);

        expect(swSelf.skipWaiting).not.toHaveBeenCalled();

        listeners.message({ data: { type: 'OTHER' } });
        expect(swSelf.skipWaiting).not.toHaveBeenCalled();

        listeners.message({ data: { type: 'SKIP_WAITING' } });
        expect(swSelf.skipWaiting).toHaveBeenCalledTimes(1);
    });
});

describe('registerServiceWorker (ride-safe updates)', () => {
    const t = (k) => k;

    test('defers SKIP_WAITING during active or paused ride and offers reload when stopped', async () => {
        const xf = makeFakeBus();
        const { container, reg } = makeFakeSwContainer({ hasController: true });
        const reload = jest.fn();

        const handle = registerServiceWorker({ sw: /** @type {any} */ (container), xf, t, reload });
        await handle.ready;

        xf.dispatch('db:watchStatus', 'started');
        const workerListeners = new Map();
        const installing = {
            state: 'installing',
            postMessage: jest.fn(),
            addEventListener: (type, fn) => workerListeners.set(type, fn),
        };
        reg.installing = installing;
        reg.emit('updatefound');

        installing.state = 'installed';
        workerListeners.get('statechange')();

        expect(installing.postMessage).not.toHaveBeenCalled();
        expect(reload).not.toHaveBeenCalled();
        expect(xf.dispatches.filter((d) => d.event === 'ui:toast')).toEqual([
            { event: 'ui:toast', payload: { text: 'sw.updateAfterRide', tone: 'info', duration: 6000 } },
        ]);

        // Pausing still defers
        xf.dispatch('db:watchStatus', 'paused');
        expect(installing.postMessage).not.toHaveBeenCalled();

        // Stopping shows actionable toast; clicking reload activates + reloads once
        xf.dispatch('db:watchStatus', 'stopped');
        const toasts = xf.dispatches.filter((d) => d.event === 'ui:toast');
        expect(toasts).toHaveLength(2);
        expect(toasts[1].payload).toMatchObject({ text: 'sw.updateReady', actionLabel: 'sw.reload' });

        toasts[1].payload.onAction();
        expect(installing.postMessage).toHaveBeenCalledWith({ type: 'SKIP_WAITING' });

        container.emit('controllerchange');
        container.emit('controllerchange');
        expect(reload).toHaveBeenCalledTimes(1);
        handle.dispose();
    });

    test('activates idle updates immediately and skips reload on first install without controller', async () => {
        const xf = makeFakeBus();
        const idle = makeFakeSwContainer({ hasController: true });
        const reloadIdle = jest.fn();
        const h1 = registerServiceWorker({ sw: /** @type {any} */ (idle.container), xf, t, reload: reloadIdle });
        await h1.ready;

        const w1 = { state: 'installed', postMessage: jest.fn(), addEventListener: jest.fn() };
        idle.reg.installing = w1;
        idle.reg.emit('updatefound');
        w1.addEventListener.mock.calls[0][1]();
        expect(w1.postMessage).toHaveBeenCalledWith({ type: 'SKIP_WAITING' });
        idle.container.emit('controllerchange');
        expect(reloadIdle).toHaveBeenCalledTimes(1);
        h1.dispose();

        const first = makeFakeSwContainer({ hasController: false });
        const reloadFirst = jest.fn();
        const h2 = registerServiceWorker({ sw: /** @type {any} */ (first.container), xf, t, reload: reloadFirst });
        await h2.ready;
        const w2 = { state: 'installed', postMessage: jest.fn(), addEventListener: jest.fn() };
        first.reg.installing = w2;
        first.reg.emit('updatefound');
        w2.addEventListener.mock.calls[0][1]();
        expect(w2.postMessage).not.toHaveBeenCalled();
        first.container.emit('controllerchange');
        expect(reloadFirst).not.toHaveBeenCalled();
        h2.dispose();
    });
});
