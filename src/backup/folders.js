// @ts-check
//
// Where backup files go (docs/superpowers/spec-encrypted-backup.md, "Where it's written").
// Every folder has the same shape:
//
//   kind        'desktop' | 'android' | 'web' | 'download'
//   label()     -> Promise<string | null>   the folder's name, null when none is set
//   pick()      -> Promise<string | null>   ask the rider for a folder (needs a click)
//   ready(ask)  -> Promise<boolean>         set and writable now; ask: may prompt (web permission)
//   write(name, bytes), list() -> names, remove(name)
//
// Files go in chunks so a 100 MB backup never crosses a bridge as one message.
// Only names matching BACKUP_NAME are ever listed or removed.
//
import { BACKUP_NAME } from './backup-file.js';

const CHUNK = 512 * 1024;

/** @param {string} name */
function checkName(name) {
    if(!BACKUP_NAME.test(name)) throw new Error(`Not a backup file name: ${name}`);
}

/** @param {Uint8Array} bytes */
function* chunks(bytes) {
    for(let i = 0; i < bytes.length; i += CHUNK) yield bytes.subarray(i, Math.min(bytes.length, i + CHUNK));
}

/** @param {Uint8Array} bytes */
function toBase64(bytes) {
    let bin = '';
    for(let i = 0; i < bytes.length; i += 0x8000) bin += String.fromCharCode(...bytes.subarray(i, i + 0x8000));
    return btoa(bin);
}

/**
 * Chunked open/write/close over any bridge.
 * @param {{open(name: string): Promise<string>, chunk(id: string, part: Uint8Array): Promise<any>, close(id: string): Promise<any>, abort(id: string): Promise<any>}} io
 * @param {string} name @param {Uint8Array} bytes
 */
async function writeChunked(io, name, bytes) {
    checkName(name);
    const id = await io.open(name);
    try {
        for(const part of chunks(bytes)) await io.chunk(id, part);
        await io.close(id);
    } catch(err) {
        await io.abort(id).catch(() => {});
        throw err;
    }
}

/** The desktop app: window.daftDesktop.backup (electron/backup-folder.cjs). @param {any} api */
function desktopFolder(api) {
    return {
        kind: 'desktop',
        label: async () => (await api.folder()) ?? null,
        pick: async () => (await api.pick()) ?? null,
        ready: async () => Boolean(await api.folder()),
        /** @param {string} name @param {Uint8Array} bytes */
        write: (name, bytes) => writeChunked({
            open: n => api.open(n), chunk: (id, part) => api.chunk(id, part.slice()), close: id => api.close(id), abort: id => api.abort(id),
        }, name, bytes),
        list: async () => /** @type {string[]} */ ((await api.list()) ?? []).filter(n => BACKUP_NAME.test(n)),
        /** @param {string} name */
        remove: async (name) => { checkName(name); await api.remove(name); },
    };
}

/** Android: the BackupFolder plugin (BackupFolderPlugin.java), a folder picked through the system picker. @param {any} plugin */
function androidFolder(plugin) {
    return {
        kind: 'android',
        label: async () => (await plugin.status()).label ?? null,
        pick: async () => (await plugin.pick()).label ?? null,
        ready: async () => Boolean((await plugin.status()).ready),
        /** @param {string} name @param {Uint8Array} bytes */
        write: (name, bytes) => writeChunked({
            open: async n => (await plugin.open({name: n})).id,
            chunk: (id, part) => plugin.writeChunk({id, data: toBase64(part)}),
            close: id => plugin.close({id}),
            abort: id => plugin.abort({id}),
        }, name, bytes),
        list: async () => /** @type {string[]} */ ((await plugin.list()).names ?? []).filter(n => BACKUP_NAME.test(n)),
        /** @param {string} name */
        remove: async (name) => { checkName(name); await plugin.remove({name}); },
    };
}

/**
 * Chrome and Edge: a folder from showDirectoryPicker, its handle kept in IndexedDB.
 * The browser asks again for permission in a new session; only a click may ask.
 * @param {{get(): Promise<any>, set(h: any): Promise<void>}} handles @param {any} win
 */
function webFolder(handles, win) {
    /** @param {boolean} ask */
    async function dir(ask) {
        const h = await handles.get();
        if(!h) return null;
        const opts = {mode: 'readwrite'};
        if(await h.queryPermission?.(opts) === 'granted') return h;
        if(ask && await h.requestPermission?.(opts) === 'granted') return h;
        return null;
    }
    async function must() {
        const h = await dir(false);
        if(!h) throw new Error('The backup folder needs your permission again: use Back up now.');
        return h;
    }
    return {
        kind: 'web',
        label: async () => (await handles.get())?.name ?? null,
        pick: async () => {
            const h = await win.showDirectoryPicker({id: 'daft-backups', mode: 'readwrite'});
            await handles.set(h);
            return h.name;
        },
        ready: async (ask = false) => Boolean(await dir(ask)),
        /** @param {string} name @param {Uint8Array} bytes */
        write: async (name, bytes) => {
            checkName(name);
            const file = await (await must()).getFileHandle(name, {create: true});
            const w = await file.createWritable();   // the browser swaps the file in on close
            try {
                for(const part of chunks(bytes)) await w.write(part);
                await w.close();
            } catch(err) {
                await w.abort?.().catch(() => {});
                throw err;
            }
        },
        list: async () => {
            const h = await dir(false);
            if(!h) return [];
            const out = [];
            for await (const [name, entry] of h.entries()) if(entry.kind === 'file' && BACKUP_NAME.test(name)) out.push(name);
            return out;
        },
        /** @param {string} name */
        remove: async (name) => { checkName(name); await (await must()).removeEntry(name); },
    };
}

/** Everywhere else: the file is downloaded; nothing to list or prune. @param {{save(blob: Blob, name: string, type: string): Promise<any>}} files */
function downloadFolder(files) {
    return {
        kind: 'download',
        label: async () => null,
        pick: async () => null,
        ready: async () => true,
        /** @param {string} name @param {Uint8Array} bytes */
        write: async (name, bytes) => { await files.save(new Blob([/** @type {BlobPart} */ (bytes)], {type: 'application/octet-stream'}), name, 'application/octet-stream'); },
        list: async () => /** @type {string[]} */ ([]),
        remove: async () => {},
    };
}

/** A tiny IndexedDB slot for the web folder's handle. */
function idbHandleSlot(dbName = 'daftfit-backup-folder') {
    const open = () => new Promise((resolve, reject) => {
        const req = globalThis.indexedDB.open(dbName, 1);
        req.onupgradeneeded = () => req.result.createObjectStore('kv');
        req.onsuccess = () => resolve(req.result);
        req.onerror = () => reject(req.error);
    });
    /** @param {'readonly' | 'readwrite'} mode @param {(s: IDBObjectStore) => IDBRequest} fn */
    const run = async (mode, fn) => {
        const db = /** @type {IDBDatabase} */ (await open());
        return new Promise((resolve, reject) => {
            const req = fn(db.transaction('kv', mode).objectStore('kv'));
            req.onsuccess = () => resolve(req.result);
            req.onerror = () => reject(req.error);
        });
    };
    return {
        get: () => run('readonly', s => s.get('dir')),
        /** @param {any} h */
        set: async (h) => { await run('readwrite', s => s.put(h, 'dir')); },
    };
}

/**
 * The folder for this platform.
 * @param {{android?: boolean, desktop?: any, plugin?: any, win?: any, files: any, handles?: any}} env
 */
function platformFolder({android = false, desktop = null, plugin = null, win = globalThis, files, handles}) {
    if(android && plugin) return androidFolder(plugin);
    if(desktop?.backup) return desktopFolder(desktop.backup);
    if(typeof win?.showDirectoryPicker === 'function') return webFolder(handles ?? idbHandleSlot(), win);
    return downloadFolder(files);
}

export { platformFolder, desktopFolder, androidFolder, webFolder, downloadFolder, writeChunked, CHUNK };
