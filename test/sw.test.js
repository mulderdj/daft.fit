/**
 * @jest-environment jsdom
 */
import fs from 'node:fs';
import path from 'node:path';

describe('service worker navigation cache isolation', () => {
    test('navigating to /privacy.html does not overwrite cached / SPA shell', async () => {
        const listeners = {};
        const store = new Map();
        const cache = {
            put: jest.fn(async (key, res) => { store.set(typeof key === 'string' ? key : key.url, res); }),
            match: jest.fn(async (key) => store.get(typeof key === 'string' ? key : key.url)),
            addAll: jest.fn(async () => {}),
        };
        const cachesMock = {
            open: jest.fn(async () => cache),
            keys: jest.fn(async () => []),
            delete: jest.fn(async () => true),
        };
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
            return makeRes('<html>Soigneur SPA</html>');
        });

        const swSelf = {
            location: { origin: 'https://soigneur.local' },
            addEventListener: (type, fn) => { listeners[type] = fn; },
            skipWaiting: jest.fn(),
            clients: { claim: jest.fn() },
        };

        const src = fs.readFileSync(path.resolve(process.cwd(), 'src/sw.js'), 'utf8');
        const runSw = new Function('self', 'caches', 'fetch', 'URL', '__SOIGNEUR_MANIFEST__', '__SOIGNEUR_VERSION__', src);
        runSw(swSelf, cachesMock, fetchMock, URL, [], 'test-v1');

        const nav = async (pathname) => {
            let responsePromise;
            const waits = [];
            listeners.fetch({
                request: { method: 'GET', mode: 'navigate', url: `https://soigneur.local${pathname}` },
                respondWith: (p) => { responsePromise = p; },
                waitUntil: (p) => { waits.push(p); },
            });
            const res = await responsePromise;
            await Promise.all(waits);
            return res;
        };

        const home = await nav('/');
        expect(home.body).toBe('<html>Soigneur SPA</html>');

        const privacy = await nav('/privacy.html');
        expect(privacy.body).toBe('<html>Privacy Policy</html>');

        online = false;
        const offlineHome = await nav('/');
        expect(offlineHome.body).toBe('<html>Soigneur SPA</html>');
    });
});
