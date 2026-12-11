// @ts-check
//
// The rider's map keys, one per provider (MapTiler, Mapy, Thunderforest, a
// custom URL), kept in the one `mapApiKey` setting as JSON. A key saved before
// there was one per provider (a plain string) still serves every provider
// until the rider sets one of its own.

const KEYED = /** @type {const} */ (['maptiler', 'mapy', 'thunderforest', 'custom']);

/** @param {string} style */
const isKeyed = style => /** @type {readonly string[]} */ (KEYED).includes(style);

/**
 * @param {string | null | undefined} raw
 * @returns {{shared: string, keys: Record<string, string>}}
 */
function parseMapKeys(raw) {
    const s = (raw ?? '').trim();
    if(s.startsWith('{')) {
        try {
            const o = JSON.parse(s);
            /** @type {Record<string, string>} */
            const keys = {};
            for(const k of KEYED) if(typeof o?.[k] === 'string' && o[k].trim()) keys[k] = o[k].trim();
            return {shared: typeof o?.['*'] === 'string' ? o['*'].trim() : '', keys};
        } catch { /* not ours: a key that happens to start with { */ }
    }
    return {shared: s, keys: {}};
}

/** The key for this map style ('' when none). @param {string | null | undefined} raw @param {string} style */
function mapKeyFor(raw, style) {
    if(!isKeyed(style)) return '';
    const {shared, keys} = parseMapKeys(raw);
    return keys[style] ?? shared;
}

/**
 * The setting with this style's key set (or cleared, back to the shared one).
 * @param {string | null | undefined} raw @param {string} style @param {string} key
 */
function withMapKey(raw, style, key) {
    if(!isKeyed(style)) return (raw ?? '').trim();
    const {shared, keys} = parseMapKeys(raw);
    const k = key.trim();
    if(k) keys[style] = k;
    else delete keys[style];
    // the old shared key no longer fills a slot the rider emptied on purpose
    const out = /** @type {Record<string, string>} */ ({...keys});
    if(shared && k === '') { for(const s of KEYED) if(!(s in keys) && s !== style) out[s] = shared; }
    else if(shared) out['*'] = shared;
    return Object.keys(out).length ? JSON.stringify(out) : '';
}

export { parseMapKeys, mapKeyFor, withMapKey, KEYED };
