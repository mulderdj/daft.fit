// @ts-check
//
// Background work, per rider on this device:
//
//   bgSettings.get()          {on, everyH}   on by default, every 3 hours
//   bgSettings.set(change)    merges and stores; returns the stored settings
//   bgLast.get() / .set(run)  the last run: when, why and what each job did
//   bgState.get() / .set(c)   what the jobs keep between runs (rides seen, marks)
//
// Through LocalStorageItem, so on Android the keys are mirrored to Preferences.
//
import { LocalStorageItem } from '../storage/local-storage.js';

const EVERY_H = /** @type {const} */ ([1, 3, 6, 12]);
const DEFAULT_EVERY_H = 3;

/** @typedef {{on: boolean, everyH: number}} BgSettings */

const isObject = (/** @type {unknown} */ v) => !!v && typeof v === 'object' && !Array.isArray(v);
const json = {
    parse: (/** @type {string} */ raw) => { try { return JSON.parse(raw); } catch { return null; } },
    encode: (/** @type {unknown} */ v) => JSON.stringify(v),
};

const settingsItem = LocalStorageItem({key: 'bg:settings', fallback: null, isValid: isObject, ...json});
const lastItem = LocalStorageItem({key: 'bg:last', fallback: null, isValid: isObject, ...json});
const stateItem = LocalStorageItem({key: 'bg:state', fallback: {}, isValid: isObject, ...json});

/** @param {any} raw @returns {BgSettings} */
function normalize(raw) {
    const r = isObject(raw) ? raw : {};
    return {
        on: typeof r.on === 'boolean' ? r.on : true,
        everyH: EVERY_H.includes(/** @type {any} */ (r.everyH)) ? r.everyH : DEFAULT_EVERY_H,
    };
}

const bgSettings = Object.freeze({
    /** @returns {BgSettings} */
    get: () => normalize(settingsItem.get()),
    /** @param {Partial<BgSettings>} change @returns {BgSettings} */
    set(change) {
        const next = normalize({...normalize(settingsItem.get()), ...change});
        settingsItem.set(next);
        return next;
    },
});

const bgLast = Object.freeze({
    /** @returns {any} */
    get: () => lastItem.get(),
    /** @param {any} run */
    set: (run) => lastItem.set(run),
});

const bgState = Object.freeze({
    /** @returns {Record<string, any>} */
    get: () => /** @type {Record<string, any>} */ (stateItem.get() ?? {}),
    /** @param {Record<string, any>} change */
    set: (change) => stateItem.set({.../** @type {Record<string, any>} */ (stateItem.get() ?? {}), ...change}),
});

export { EVERY_H, DEFAULT_EVERY_H, bgSettings, bgLast, bgState };
