// @ts-check
//
// What the rider wants to be told, per rider on this device:
//
//   notifySettings.get()            {on, kinds: {circle, workout, challenge, sync}, reminderAt: 'HH:MM'}
//   notifySettings.set(change)      merges and stores; returns the stored settings
//   notifySettings.enabled(kind)    the master switch and that kind's switch both on
//   seen.has(id) / seen.add(id)     a small ledger: the same event never notifies twice
//   notifyState.get() / .set(c)     what the sources keep between runs (watermarks, bests)
//
// Everything is on by default ("all, but able to switch off in the app"). The
// keys go through LocalStorageItem, so on Android they are mirrored to
// Preferences, where a native background job can read them too.
//
import { LocalStorageItem } from '../storage/local-storage.js';

const KINDS = /** @type {const} */ (['circle', 'workout', 'challenge', 'sync']);
/** @typedef {typeof KINDS[number]} NotifyKind */
/** @typedef {{on: boolean, kinds: Record<NotifyKind, boolean>, reminderAt: string}} NotifySettings */

const DEFAULT_REMINDER = '07:30';
const SEEN_MAX = 500;

/** @returns {NotifySettings} */
const defaults = () => ({on: true, kinds: {circle: true, workout: true, challenge: true, sync: true}, reminderAt: DEFAULT_REMINDER});

const isObject = (/** @type {unknown} */ v) => !!v && typeof v === 'object' && !Array.isArray(v);
const json = {
    parse: (/** @type {string} */ raw) => { try { return JSON.parse(raw); } catch { return null; } },
    encode: (/** @type {unknown} */ v) => JSON.stringify(v),
};

const settingsItem = LocalStorageItem({key: 'notify:settings', fallback: null, isValid: isObject, ...json});
const seenItem = LocalStorageItem({key: 'notify:seen', fallback: [], isValid: Array.isArray, ...json});
const stateItem = LocalStorageItem({key: 'notify:state', fallback: {}, isValid: isObject, ...json});

/** 'HH:MM' (24 h) or null. @param {unknown} v */
function validTime(v) {
    const m = /^(\d{1,2}):(\d{2})$/.exec(String(v ?? '').trim());
    if(!m || Number(m[1]) > 23 || Number(m[2]) > 59) return null;
    return `${m[1].padStart(2, '0')}:${m[2]}`;
}

/** Fills in what is missing or wrong. @param {any} raw @returns {NotifySettings} */
function normalize(raw) {
    const d = defaults();
    const r = isObject(raw) ? raw : {};
    const kinds = /** @type {Record<NotifyKind, boolean>} */ (Object.fromEntries(KINDS.map(k => [k, typeof r.kinds?.[k] === 'boolean' ? r.kinds[k] : d.kinds[k]])));
    return {on: typeof r.on === 'boolean' ? r.on : d.on, kinds, reminderAt: validTime(r.reminderAt) ?? d.reminderAt};
}

const notifySettings = Object.freeze({
    /** @returns {NotifySettings} */
    get: () => normalize(settingsItem.get()),
    /** @param {{on?: boolean, kinds?: Partial<Record<NotifyKind, boolean>>, reminderAt?: string}} change @returns {NotifySettings} */
    set(change) {
        const cur = normalize(settingsItem.get());
        const next = normalize({...cur, ...change, kinds: {...cur.kinds, ...(change?.kinds ?? {})}});
        settingsItem.set(next);
        return next;
    },
    /** @param {string} kind */
    enabled(kind) {
        const s = normalize(settingsItem.get());
        return s.on && /** @type {any} */ (s.kinds)[kind] === true;
    },
});

const seen = Object.freeze({
    /** @param {string} id */
    has: (id) => /** @type {string[]} */ (seenItem.get() ?? []).includes(String(id)),
    /** Remembers an id; false when it was there already. @param {string} id */
    add(id) {
        const all = /** @type {string[]} */ (seenItem.get() ?? []);
        if(all.includes(String(id))) return false;
        seenItem.set([...all, String(id)].slice(-SEEN_MAX));
        return true;
    },
});

const notifyState = Object.freeze({
    /** @returns {Record<string, any>} */
    get: () => /** @type {Record<string, any>} */ (stateItem.get() ?? {}),
    /** @param {Record<string, any>} change */
    set: (change) => stateItem.set({.../** @type {Record<string, any>} */ (stateItem.get() ?? {}), ...change}),
});

export { KINDS, DEFAULT_REMINDER, SEEN_MAX, notifySettings, seen, notifyState, validTime };
