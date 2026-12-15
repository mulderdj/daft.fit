// @ts-check
import { exists, existance, empty } from '../functions.js';
import { uuid } from './uuid.js';

const DEFAULT_STORES = [
    'session',
    'workouts',
    'activity',
    'rideSummaries',
    'plan',
    'externalRides',
    'hiddenRides',
    'wellness',
    'rideRatings',
    'rideIntervals',
    'ignoredExternalIds',
    'shoes',
    'bikes',
];

function wrapRequest(request) {
    return new Promise((resolve, reject) => {
        request.onsuccess = () => resolve(request.result);
        request.onerror = () => reject(request.error);
    });
}

function getIndexedDB() {
    if (typeof window !== 'undefined' && window.indexedDB) {
        return window.indexedDB;
    }
    return globalThis.indexedDB;
}

function createIdbManager() {
    /** @type {IDBDatabase | undefined} */
    let database;
    // how many writes have ended (and databases opened): a read made with the
    // same count saw the same data (history.js shares its reads by it)
    let writeCount = 0;
    const wrote = () => { writeCount += 1; };

    function attachConnection(conn) {
        database = conn;
        database.onversionchange = () => {
            database?.close();
            database = undefined;
            if (typeof window !== 'undefined' && typeof CustomEvent === 'function') {
                window.dispatchEvent(new CustomEvent('idb:versionchange'));
            }
        };
    }

    function createStore(name, keyPath = 'id') {
        if (!database) return;
        if (!database.objectStoreNames.contains(name)) {
            database.createObjectStore(name, { keyPath });
        }
    }

    function ensureStores(storeNames, keyPaths = []) {
        storeNames.forEach((storeName, idx) => {
            createStore(storeName, existance(keyPaths[idx], 'id'));
        });
    }

    function open(name, version = 6, storeNames = DEFAULT_STORES, { blockedTimeoutMs = 10_000 } = {}) {
        const factory = getIndexedDB();
        const request = factory.open(name, version);

        return new Promise((resolve, reject) => {
            /** @type {ReturnType<typeof setTimeout> | null} */
            let blockedTimer = null;
            const clearBlocked = () => {
                if (blockedTimer !== null) {
                    clearTimeout(blockedTimer);
                    blockedTimer = null;
                }
            };
            request.onblocked = () => {
                console.warn(':idb :blocked', name, version);
                if (blockedTimer === null && blockedTimeoutMs > 0) {
                    blockedTimer = setTimeout(() => {
                        reject(new Error(`IndexedDB open blocked for "${name}"`));
                    }, blockedTimeoutMs);
                    /** @type {any} */ (blockedTimer)?.unref?.();
                }
            };
            request.onupgradeneeded = () => {
                clearBlocked();
                attachConnection(request.result);
                ensureStores(storeNames);
            };
            request.onerror = () => {
                clearBlocked();
                reject(request.error);
            };
            request.onsuccess = () => {
                clearBlocked();
                attachConnection(request.result);
                wrote();
                resolve(request.result);
            };
        });
    }

    async function start(name = '', version = 6, stores = DEFAULT_STORES) {
        if (!exists(name) || empty(name)) {
            throw new Error('idb.start requires a non-empty database name');
        }
        await open(name, version, stores);
    }

    function deleteStore(name) {
        if (!database) return Promise.resolve({});
        try {
            database.deleteObjectStore(name);
            wrote();
            return Promise.resolve({});
        } catch {
            return Promise.resolve({});
        }
    }

    function runStoreOp(storeName, method, arg = undefined, mode = /** @type {IDBTransactionMode} */ ('readonly')) {
        if (!database || !database.objectStoreNames.contains(storeName)) {
            return Promise.resolve(method === 'getAll' ? [] : method === 'get' ? null : undefined);
        }

        const tx = database.transaction(storeName, mode);
        const store = tx.objectStore(storeName);
        const req = arg === undefined ? store[method]() : store[method](arg);

        if (mode === 'readwrite') {
            return new Promise((resolve, reject) => {
                let result;
                req.onsuccess = () => { result = req.result; };
                req.onerror = () => reject(req.error);
                tx.oncomplete = () => { wrote(); resolve(result); };
                tx.onabort = () => { wrote(); reject(tx.error ?? req.error ?? new Error('IndexedDB transaction aborted')); };
                tx.onerror = () => { wrote(); reject(tx.error ?? req.error); };
            });
        }

        return wrapRequest(req).catch(() => (method === 'getAll' ? [] : null));
    }

    function add(storeName, item) {
        return runStoreOp(storeName, 'add', item, 'readwrite');
    }

    function put(storeName, item) {
        return runStoreOp(storeName, 'put', item, 'readwrite');
    }

    function get(storeName, key) {
        return runStoreOp(storeName, 'get', key, 'readonly');
    }

    function getAll(storeName) {
        return runStoreOp(storeName, 'getAll', undefined, 'readonly');
    }

    /**
     * Like getAll, but a store that can't be read is an error, never an empty
     * list: for callers that would take "nothing there" for "all deleted".
     * @param {string} storeName
     * @returns {Promise<any[]>}
     */
    async function read(storeName) {
        if (!database) throw new Error('The database is not open');
        return wrapRequest(database.transaction(storeName, 'readonly').objectStore(storeName).getAll());
    }

    function remove(storeName, key) {
        return runStoreOp(storeName, 'delete', key, 'readwrite');
    }

    /**
     * Reads a whole store and writes to it in one transaction, so nothing can
     * come in between and either everything is written or nothing is.
     * @param {string} storeName
     * @param {(items: any[]) => any[] | null} fn the items to put; null (or throwing) writes nothing
     * @returns {Promise<boolean>} whether it was written
     */
    function change(storeName, fn) {
        if (!database || !database.objectStoreNames.contains(storeName)) return Promise.resolve(false);
        const tx = database.transaction(storeName, 'readwrite');
        const store = tx.objectStore(storeName);
        return new Promise((resolve, reject) => {
            let written = false;
            /** @type {unknown} */
            let failure = null;
            const req = store.getAll();
            req.onsuccess = () => {
                try {
                    const items = fn(req.result);
                    if (!items) return;
                    for (const item of items) store.put(item);
                    written = true;
                } catch (e) {
                    failure = e;
                    tx.abort();
                }
            };
            tx.oncomplete = () => { wrote(); resolve(written); };
            tx.onabort = () => { wrote(); reject(failure ?? tx.error ?? new Error('IndexedDB transaction aborted')); };
        });
    }

    function clear(storeName) {
        return runStoreOp(storeName, 'clear', undefined, 'readwrite');
    }

    /**
     * Clears and repopulates multiple object stores inside a single IndexedDB
     * readwrite transaction so any write/quota error aborts all stores together.
     * @param {readonly string[]} stores
     * @param {Record<string, any[]>} dataByStore
     * @returns {Promise<number>}
     */
    function replaceStoresAtomically(stores, dataByStore) {
        if (!database) return Promise.reject(new Error('The database is not open'));
        /** @type {string[]} */
        const targetStores = [];
        for (const storeName of Array.from(stores)) {
            const rows = dataByStore?.[storeName];
            if (rows !== undefined && !Array.isArray(rows)) {
                return Promise.reject(new Error(`Invalid records for store "${storeName}"`));
            }
            if (!database.objectStoreNames.contains(storeName)) {
                if (rows && rows.length > 0) {
                    return Promise.reject(new Error(`IndexedDB store "${storeName}" does not exist`));
                }
                continue;
            }
            targetStores.push(storeName);
        }
        if (targetStores.length === 0) return Promise.resolve(0);

        const tx = database.transaction(targetStores, 'readwrite');
        return new Promise((resolve, reject) => {
            let settled = false;
            let count = 0;
            /** @type {unknown} */
            let failure = null;
            const finishResolve = (/** @type {number} */ n) => {
                if (settled) return;
                settled = true;
                resolve(n);
            };
            const finishReject = (/** @type {unknown} */ err) => {
                if (settled) return;
                settled = true;
                reject(err);
            };
            tx.oncomplete = () => { wrote(); finishResolve(count); };
            tx.onabort = () => { wrote(); finishReject(failure ?? tx.error ?? new Error('IndexedDB transaction aborted')); };
            tx.onerror = () => { if (!failure) failure = tx.error; };
            try {
                for (const storeName of targetStores) {
                    const store = tx.objectStore(storeName);
                    const clearReq = store.clear();
                    clearReq.onerror = () => { if (!failure) failure = clearReq.error; };
                    for (const row of dataByStore?.[storeName] ?? []) {
                        const putReq = store.put(row);
                        putReq.onerror = () => { if (!failure) failure = putReq.error; };
                        count += 1;
                    }
                }
            } catch (e) {
                failure = e;
                try { tx.abort(); } catch (_) { finishReject(e); }
            }
        });
    }

    function setId(item, explicitId = undefined) {
        if (!exists(item.id)) {
            item.id = exists(explicitId) ? explicitId : uuid();
        }
        return item;
    }

    return Object.freeze({
        start,
        open,
        createStore,
        deleteStore,
        add,
        put,
        get,
        getAll,
        read,
        remove,
        change,
        clear,
        replaceStoresAtomically,
        setId,
        /** @returns {number} writes ended so far (see writeCount) */
        writes: () => writeCount,
    });
}

const idb = createIdbManager();

export { idb, createIdbManager, DEFAULT_STORES };
