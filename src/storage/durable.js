// @ts-check
//
// Durable key-value storage: this device is the only source of truth.
//
// localStorage stays the synchronous working copy every module reads. Where
// the platform has a store the browser can't evict (Android: Capacitor
// Preferences, see src/platform/android/index.js), each write is mirrored
// there, and restore() copies back any key the WebView lost before the app
// starts. On the web and the desktop app there is no mirror; persist() asks
// the browser not to evict this origin's storage instead.
//
//   durable.setItem/getItem/removeItem   like localStorage, plus the mirror
//   durable.useMirror(m)                 m: {set, get, remove, keys} (Capacitor Preferences API)
//   durable.restore()                    -> number of keys restored from the mirror
//   durable.persist()                    -> whether the browser keeps storage
//

/** @typedef {{
 *   set: (o: {key: string, value: string}) => Promise<any>,
 *   get: (o: {key: string}) => Promise<{value: string | null}>,
 *   remove: (o: {key: string}) => Promise<any>,
 *   keys: () => Promise<{keys: string[]}>,
 * }} Mirror */

/** @type {Mirror | null} */
let mirror = null;

function local() {
    return typeof window !== 'undefined' && window.localStorage ? window.localStorage : globalThis.localStorage;
}

function warn(what, err) {
    console.warn(`:storage :durable :${what}`, err);
}

/** @param {string} key */
function getItem(key) {
    try { return local()?.getItem(key) ?? null; } catch(e) { return null; }
}

/** @param {string} key @param {string} value */
function setItem(key, value) {
    const v = String(value);
    local()?.setItem(key, v);   // throws on quota, like localStorage
    mirror?.set({key, value: v}).catch(e => warn('set', e));
}

/** @param {string} key */
function removeItem(key) {
    try { local()?.removeItem(key); } catch(e) { /* restricted storage */ }
    mirror?.remove({key}).catch(e => warn('remove', e));
}

/** @param {Mirror | null} m */
function useMirror(m) {
    mirror = m ?? null;
}

// keys the mirror has and this device's localStorage lost come back; keys
// only localStorage has (stored before the mirror existed) go to the mirror
async function restore() {
    if(!mirror) return 0;
    let restored = 0;
    try {
        const {keys} = await mirror.keys();
        const mirrored = new Set(keys ?? []);
        for(const key of mirrored) {
            if(getItem(key) !== null) continue;
            const {value} = await mirror.get({key});
            if(value === null || value === undefined) continue;
            try { local()?.setItem(key, value); restored++; } catch(e) { warn('restore', e); }
        }
        const store = local();
        for(let i = 0; store && i < store.length; i++) {
            const key = store.key(i);
            if(key === null || mirrored.has(key)) continue;
            const value = store.getItem(key);
            if(value !== null) await mirror.set({key, value});
        }
    } catch(e) {
        warn('restore', e);
    }
    return restored;
}

// ask the browser to keep this origin's IndexedDB and localStorage
async function persist() {
    try {
        const storage = globalThis.navigator?.storage;
        if(!storage?.persist) return false;
        if(await storage.persisted?.()) return true;
        return await storage.persist();
    } catch(e) {
        return false;
    }
}

function keys() {
    const out = [];
    try {
        const store = local();
        for(let i = 0; store && i < store.length; i++) {
            const k = store.key(i);
            if(k !== null) out.push(k);
        }
    } catch(e) { /* restricted storage */ }
    return out;
}

const durable = Object.freeze({getItem, setItem, removeItem, keys, useMirror, restore, persist});

export { durable };
