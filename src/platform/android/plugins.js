// @ts-check
//
// The app's own native plugins on Android, wherever the page runs:
//
//   in the app       Capacitor's bridge (registerPlugin)
//   with no window   the page a background job opens when the app is closed
//                    (src/background.html, HeadlessRunner.java) has no
//                    Capacitor: window.DaftHeadless carries the calls instead,
//                    for the few plugins that page needs (KeyVault, Notify,
//                    BackupFolder) and the connectors' HTTP (as the desktop app's)
//
import { registerPlugin } from '@capacitor/core';

/** @type {Map<string, {resolve: (v: any) => void, reject: (e: any) => void}>} */
const waiting = new Map();
let next = 0;

/** @returns {any} */
const bridge = () => (typeof window !== 'undefined' ? /** @type {any} */ (window).DaftHeadless : undefined);

/** Whether this page is the one with no window. */
const isHeadless = () => Boolean(bridge());

/** One call to the native side; its answer comes back through __daftHeadlessReply. @param {string} plugin @param {string} method @param {any} options */
function callNative(plugin, method, options = {}) {
    return new Promise((resolve, reject) => {
        const id = String(++next);
        waiting.set(id, {resolve, reject});
        try {
            bridge().call(plugin, method, JSON.stringify(options ?? {}), id);
        } catch(e) {
            waiting.delete(id);
            reject(e);
        }
    });
}

/** @param {string} id @param {boolean} ok @param {string} json */
function reply(id, ok, json) {
    const w = waiting.get(String(id));
    if(!w) return;
    waiting.delete(String(id));
    /** @type {any} */
    let data = null;
    try { data = JSON.parse(json || 'null'); } catch { /* not JSON */ }
    if(ok) w.resolve(data ?? {});
    else w.reject(new Error(data?.message ?? 'native call failed'));
}

/** @param {Uint8Array} bytes */
function toBase64(bytes) {
    let s = '';
    for(let i = 0; i < bytes.length; i += 0x8000) s += String.fromCharCode(...bytes.subarray(i, i + 0x8000));
    return btoa(s);
}

/** @param {string} text */
function fromBase64(text) {
    const s = atob(text || '');
    const out = new Uint8Array(s.length);
    for(let i = 0; i < s.length; i++) out[i] = s.charCodeAt(i);
    return out;
}

/**
 * The backup folder with no window: the chunks kept here, the file written at
 * once on close (BackupFolderPlugin.writeWhole).
 */
function headlessBackupFolder() {
    /** @type {Map<string, {name: string, parts: string[]}>} */
    const files = new Map();
    return {
        status: () => callNative('BackupFolder', 'status'),
        pick: async () => { throw new Error('Choose the folder in the app.'); },
        list: () => callNative('BackupFolder', 'list'),
        /** @param {{name: string}} o */
        remove: (o) => callNative('BackupFolder', 'remove', o),
        /** @param {{name: string}} o */
        open: async (o) => { const id = `f${++next}`; files.set(id, {name: o.name, parts: []}); return {id}; },
        /** @param {{id: string, data: string}} o */
        writeChunk: async (o) => { files.get(o.id)?.parts.push(o.data); },
        /** @param {{id: string}} o */
        async close(o) {
            const f = files.get(o.id);
            files.delete(o.id);
            if(!f) throw new Error('No such backup file open.');
            const bytes = f.parts.map(fromBase64);
            const all = new Uint8Array(bytes.reduce((n, b) => n + b.length, 0));
            let at = 0;
            for(const b of bytes) { all.set(b, at); at += b.length; }
            await callNative('BackupFolder', 'writeWhole', {name: f.name, data: toBase64(all)});
        },
        /** @param {{id: string}} o */
        abort: async (o) => { files.delete(o.id); },
    };
}

/** A plugin whose methods are native calls. @param {string} name */
function proxyPlugin(name) {
    return new Proxy({}, {
        get: (_, method) => (typeof method === 'string' && method !== 'then'
            ? (/** @type {any} */ options) => callNative(name, method, options)
            : undefined),
    });
}

/**
 * The plugin by its name: Capacitor's in the app, the headless bridge's otherwise.
 * @param {string} name
 * @returns {any}
 */
function nativePlugin(name) {
    if(!isHeadless()) return registerPlugin(name);
    return name === 'BackupFolder' ? headlessBackupFolder() : proxyPlugin(name);
}

/** The page with no window: answers come back, the connectors fetch through the bridge. */
function installHeadless() {
    const w = /** @type {any} */ (window);
    w.__daftHeadlessReply = reply;
    w.daftHeadless = {
        /** @param {{url: string, method: string, headers: Record<string, string>, body: string | null}} req */
        async connectorFetch(req) {
            const res = await callNative('Http', 'request', req);
            return {status: res.status, headers: res.headers ?? {}, body: fromBase64(res.data ?? '')};
        },
    };
}

export { nativePlugin, installHeadless, isHeadless, callNative, reply, toBase64, fromBase64 };
