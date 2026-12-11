// @ts-check
//
// Map colours: as the app (light maps with a light theme), always light, or
// always dark. Per rider; on <body data-map-tone>, which route-map.js reads.
//
//   mapTone()        'auto' | 'light' | 'dark'
//   setMapTone(v)    saves and applies it

import { LocalStorageItem } from '../storage/local-storage.js';

const TONES = /** @type {const} */ (['auto', 'light', 'dark']);
const item = LocalStorageItem({key: 'mapTone', fallback: 'auto', isValid: (/** @type {unknown} */ v) => TONES.includes(/** @type {any} */ (v))});

/** @returns {'auto' | 'light' | 'dark'} */
function mapTone() {
    try { const v = item.get(); return TONES.includes(v) ? v : 'auto'; } catch { return 'auto'; }
}

/** @param {string} tone */
function applyMapTone(tone) {
    if(typeof document === 'undefined' || !document.body) return;
    if(tone === 'light' || tone === 'dark') document.body.dataset.mapTone = tone;
    else delete document.body.dataset.mapTone;
}

/** @param {string} tone */
function setMapTone(tone) {
    if(!TONES.includes(/** @type {any} */ (tone))) return;
    try { item.set(tone); } catch { /* kept for now only */ }
    applyMapTone(tone);
}

if(typeof window !== 'undefined') {
    applyMapTone(mapTone());
    // another rider: their own choice
    window.addEventListener('riders:changed', () => applyMapTone(mapTone()));
}

export { TONES as MAP_TONES, mapTone, setMapTone };
