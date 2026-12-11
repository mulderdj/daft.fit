// @ts-check
//
// The vector maps' files (MapTiler, OpenFreeMap: styles, tiles, fonts,
// sprites) kept on this device (Cache Storage), so the same place is not
// asked for again and again: quicker, fewer of the rider's MapTiler
// requests, and the map still there offline. MapLibre asks through a
// protocol of our own (daftcache://); a copy younger than its age is used as
// it is, an older one is fetched again (and used anyway when that fails).
// Where Cache Storage is missing, MapLibre fetches as before.
//
//   cachedMapRequests(maplibre)  -> a transformRequest for new maplibre.Map(...)
//

const CACHE = 'daft-map-v1';
const SCHEME = 'daftcache://';
const HOSTS = ['api.maptiler.com', 'tiles.openfreemap.org'];
const DAY = 86_400_000;
// styles and tile lists change now and then; tiles, fonts and sprites hardly
const AGE = {style: DAY, tile: 14 * DAY};
// at most this many files; the oldest go first
const MAX_FILES = 6000;
const PRUNE_EVERY = 300;

let installed = false;
let puts = 0;

/** Whether this device can keep them. */
const canCache = () => typeof caches !== 'undefined' && typeof caches.open === 'function';

/** @param {string} url */
const isOurs = (url) => { try { return HOSTS.includes(new URL(url).hostname); } catch { return false; } };

/** How long a copy of this file serves. @param {string} url */
const ageOf = (url) => (/style\.json|\/styles\/|tiles\.json|\.json(\?|$)/.test(url) && !/\.pbf|\/\d+\/\d+\/\d+/.test(url) ? AGE.style : AGE.tile);

/** @param {Response} res @param {string} type */
async function bodyOf(res, type) {
    if(type === 'json') return res.json();
    if(type === 'string') return res.text();
    return res.arrayBuffer();
}

async function prune() {
    try {
        const cache = await caches.open(CACHE);
        const keys = await cache.keys();
        const over = keys.length - MAX_FILES;
        for(const k of keys.slice(0, Math.max(0, over + MAX_FILES / 10))) await cache.delete(k);
    } catch { /* storage full or gone: the next put tries again */ }
}

/**
 * A file through the cache: a fresh copy as it is, else the network (kept), else
 * an old copy.
 * @param {{url: string, type?: string, headers?: any}} params @param {AbortController} abort
 */
async function load(params, abort) {
    const url = params.url.slice(SCHEME.length);
    const type = params.type ?? 'arrayBuffer';
    const cache = await caches.open(CACHE);
    const hit = await cache.match(url).catch(() => undefined);
    const at = Number(hit?.headers.get('x-daft-at') ?? 0);
    if(hit && Date.now() - at < ageOf(url)) return {data: await bodyOf(hit, type)};
    try {
        const res = await fetch(url, {signal: abort.signal, headers: params.headers});
        if(!res.ok) throw new Error(`${res.status}`);
        const blob = await res.blob();
        const kept = new Response(blob, {headers: {'content-type': res.headers.get('content-type') ?? '', 'x-daft-at': String(Date.now())}});
        await cache.put(url, kept).catch(() => {});
        if(++puts % PRUNE_EVERY === 0) prune();
        return {data: await bodyOf(new Response(blob), type)};
    } catch(err) {
        // offline, or the server failing: the old copy is better than none
        if(hit) return {data: await bodyOf(hit, type)};
        throw err;
    }
}

/**
 * Lets MapLibre fetch our map hosts' files through the cache; returns the
 * transformRequest to give each map (null: no cache here).
 * @param {any} maplibre
 * @returns {((url: string, type?: string) => {url: string} | undefined) | null}
 */
function cachedMapRequests(maplibre) {
    if(!canCache() || typeof maplibre?.addProtocol !== 'function') return null;
    if(!installed) {
        maplibre.addProtocol('daftcache', (/** @type {any} */ params, /** @type {AbortController} */ abort) => load(params, abort));
        installed = true;
    }
    return (url) => (typeof url === 'string' && /^https:\/\//.test(url) && isOurs(url) ? {url: SCHEME + url} : undefined);
}

export { cachedMapRequests, ageOf, load as loadThroughCache };
