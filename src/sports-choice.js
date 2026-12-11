// @ts-check
//
// Which sports this rider uses the app for: cycling, running or both. With one,
// the other sport's pickers, settings and cards are hidden (its activities, if
// any, still show). Per rider, on this device. The page carries the choice as
// <html data-sports="…"> so stylesheets can hide what is tagged
// data-sport-only="cycling|running".

import { LocalStorageItem } from './storage/local-storage.js';
import { xf } from './functions.js';

/** @typedef {'both' | 'cycling' | 'running'} SportsChoice */
const CHOICES = /** @type {const} */ (['both', 'cycling', 'running']);

const item = LocalStorageItem({key: 'sports', fallback: 'both', isValid: (/** @type {unknown} */ v) => CHOICES.includes(/** @type {any} */ (v))});

/** @returns {SportsChoice} */
function sportsChoice() {
    try { const v = item.get(); return CHOICES.includes(v) ? v : 'both'; } catch { return 'both'; }
}

/** Marks the page with the rider's choice. */
function applySportsChoice() {
    if(typeof document !== 'undefined') document.documentElement.dataset.sports = sportsChoice();
}

/** @param {SportsChoice} v */
function setSportsChoice(v) {
    if(!CHOICES.includes(v)) return;
    item.set(v);
    applySportsChoice();
    xf.dispatch('sports:changed', v);
}

/** Whether this sport is shown. @param {'cycling' | 'running' | string} sport */
const allowsSport = (sport) => { const c = sportsChoice(); return c === 'both' || c === sport; };

/** The sports to offer where one is picked, in order. @param {ReadonlyArray<string>} [all] */
const offeredSports = (all = ['cycling', 'running']) => { const shown = all.filter(allowsSport); return shown.length ? shown : [...all]; };

if(typeof window !== 'undefined') {
    applySportsChoice();
    window.addEventListener('riders:changed', applySportsChoice);
}

export { CHOICES as SPORTS_CHOICES, sportsChoice, setSportsChoice, applySportsChoice, allowsSport, offeredSports };
