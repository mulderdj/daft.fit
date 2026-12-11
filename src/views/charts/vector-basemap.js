// @ts-check
//
// The Vector map style: a MapLibre GL map drawn behind <route-map>'s canvas,
// moved to whatever the canvas shows. The canvas keeps the trace, markers,
// pan and zoom; MapLibre only paints the basemap (no input of its own).
// Loaded on first use, so the rest of the app never carries it. Two hosts:
// OpenFreeMap (OpenStreetMap data, no key) and MapTiler (the rider's key).

/** The map styles drawn this way, and their hosts' credits. */
const VECTOR_PROVIDERS = Object.freeze({
    vector: {attribution: '© OpenFreeMap · © OpenMapTiles · © OpenStreetMap'},
    maptiler: {attribution: '© MapTiler · © OpenStreetMap'},
});

/**
 * The style a vector map loads, light or dark; null when it needs a key the rider hasn't given.
 * @param {string} style 'vector' | 'maptiler' @param {boolean} light @param {string} [apiKey]
 * @returns {string | null}
 */
function vectorStyleUrl(style, light, apiKey = '') {
    if(style === 'vector') return `https://tiles.openfreemap.org/styles/${light ? 'liberty' : 'dark'}`;
    if(style === 'maptiler') {
        const key = apiKey.trim();
        return key ? `https://api.maptiler.com/maps/${light ? 'outdoor-v4' : 'outdoor-v4-dark'}/style.json?key=${encodeURIComponent(key)}` : null;
    }
    return null;
}

/**
 * The canvas's view as a MapLibre camera. The canvas sizes the world as 256 px
 * at zoom 0, MapLibre as 512 px: one zoom level apart.
 * @param {{cx: number, cy: number, zoom: number}} view the Web Mercator centre (0..1) and zoom
 * @returns {{center: [number, number], zoom: number}}
 */
function cameraOf(view) {
    const lon = view.cx * 360 - 180;
    const lat = (Math.atan(Math.sinh(Math.PI * (1 - 2 * view.cy))) * 180) / Math.PI;
    return {center: [lon, lat], zoom: Math.max(0, view.zoom - 1)};
}

import { cachedMapRequests } from './map-cache.js';

/** @type {Promise<any> | null} */
let loading = null;
/** MapLibre and its stylesheet, once. Replaced in tests. */
// its worker is a file of its own, named at run time: the build is told about it here
let load = () => (loading ??= Promise.all([import('maplibre-gl'), import('maplibre-gl/dist/maplibre-gl-worker.mjs?url'), import('maplibre-gl/dist/maplibre-gl.css')])
    .then(([m, worker]) => { const lib = /** @type {any} */ (m).default ?? m; lib.setWorkerUrl?.(worker.default); return lib; }));

class VectorBasemap {
    /**
     * @param {HTMLElement} host the <route-map>; the map goes behind its canvas
     * @param {{url: string, onReady: () => void}} opts the style to load
     */
    constructor(host, {url, onReady}) {
        this.url = url;
        this.ready = false;
        this.failed = false;
        /** @type {any} */
        this.map = null;
        /** @type {{center: [number, number], zoom: number} | null} */
        this.pending = null;
        this.el = document.createElement('div');
        this.el.className = 'rm-vector';
        this.el.setAttribute('aria-hidden', 'true');
        host.prepend(this.el);
        load().then((maplibre) => {
            if(!this.el.isConnected) return;
            const ok = typeof maplibre?.supported !== 'function' || maplibre.supported();
            if(!ok) throw new Error('WebGL is not available');
            // its files through the device's cache (map-cache.js): quicker, fewer requests, offline too
            const transformRequest = cachedMapRequests(maplibre);
            this.map = new maplibre.Map({
                container: this.el,
                style: url,
                ...(transformRequest ? {transformRequest} : {}),
                interactive: false,
                attributionControl: false,
                fadeDuration: 0,
                ...(this.pending ?? {center: [0, 0], zoom: 1}),
            });
            this.map.on('load', () => { this.ready = true; onReady(); });
            this.map.on('error', () => { /* a tile that fails: the rest still shows */ });
        }).catch(() => { this.failed = true; onReady(); });
    }

    /** Follows the canvas. @param {{cx: number, cy: number, zoom: number}} view */
    sync(view) {
        const cam = cameraOf(view);
        this.pending = cam;
        if(!this.map) return;
        this.map.resize?.();
        this.map.jumpTo(cam);
    }

    destroy() {
        try { this.map?.remove(); } catch { /* already gone */ }
        this.map = null;
        this.el.remove();
    }
}

/** For tests: how MapLibre is loaded. @param {() => Promise<any>} fn */
const setVectorLoader = (fn) => { load = fn; loading = null; };

export { VectorBasemap, cameraOf, vectorStyleUrl, VECTOR_PROVIDERS, setVectorLoader };
