/**
 * @jest-environment node
 */
// The vector maps' files kept on the device: fetched once, then from the cache; offline, an old copy.
import { cachedMapRequests, ageOf, loadThroughCache } from '../../src/views/charts/map-cache.js';

// a Cache Storage stand-in
const store = new Map();
globalThis.caches = {
    open: async () => ({
        match: async url => (store.has(url) ? store.get(url).clone() : undefined),
        put: async (url, res) => { store.set(url, res); },
        keys: async () => [...store.keys()],
        delete: async url => store.delete(url),
    }),
};
const fetched = [];
let online = true;
globalThis.fetch = jest.fn(async url => {
    fetched.push(url);
    if(!online) throw new TypeError('offline');
    return new Response(new Uint8Array([1, 2, 3]), {status: 200, headers: {'content-type': 'application/x-protobuf'}});
});

const TILE = 'https://api.maptiler.com/tiles/v3/12/2120/1462.pbf?key=k';
const go = (url, type = 'arrayBuffer') => loadThroughCache({url: `daftcache://${url}`, type}, new AbortController());

beforeEach(() => { store.clear(); fetched.length = 0; online = true; });

test('only MapTiler and OpenFreeMap go through the cache; installed once', () => {
    const addProtocol = jest.fn();
    const t = cachedMapRequests({addProtocol});
    cachedMapRequests({addProtocol});
    expect(addProtocol).toHaveBeenCalledTimes(1);
    expect(t(TILE)).toEqual({url: `daftcache://${TILE}`});
    expect(t('https://tiles.openfreemap.org/styles/liberty')).toEqual({url: 'daftcache://https://tiles.openfreemap.org/styles/liberty'});
    expect(t('https://server.arcgisonline.com/x/1/2/3')).toBeUndefined();
    expect(cachedMapRequests({})).toBeNull();
});

test('fetched once, then from the cache; too old: fetched again; offline: the old copy', async () => {
    const a = await go(TILE);
    expect(new Uint8Array(a.data)).toEqual(new Uint8Array([1, 2, 3]));
    await go(TILE);
    expect(fetched).toEqual([TILE]);
    // a copy older than a tile's age
    const old = store.get(TILE);
    store.set(TILE, new Response(await old.clone().blob(), {headers: {'x-daft-at': String(Date.now() - 20 * 86_400_000)}}));
    await go(TILE);
    expect(fetched).toEqual([TILE, TILE]);
    store.set(TILE, new Response(new Uint8Array([9]), {headers: {'x-daft-at': '1'}}));
    online = false;
    const offline = await go(TILE);
    expect(new Uint8Array(offline.data)).toEqual(new Uint8Array([9]));
    store.clear();
    await expect(go(TILE)).rejects.toThrow('offline');
});

test('a style lives a day, a tile two weeks', () => {
    expect(ageOf('https://api.maptiler.com/maps/outdoor-v4/style.json?key=k')).toBe(86_400_000);
    expect(ageOf('https://tiles.openfreemap.org/styles/liberty')).toBe(86_400_000);
    expect(ageOf(TILE)).toBe(14 * 86_400_000);
    expect(ageOf('https://tiles.openfreemap.org/planet/20251203/12/2120/1462.pbf')).toBe(14 * 86_400_000);
});
