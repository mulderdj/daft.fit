// @ts-check
//
// Key vault: the rider's identity key, sealed at rest.
//
// A sealer encrypts the key with a key the page never sees in the clear:
//
//   keystore     Android Keystore (KeyVaultPlugin.java), hardware-backed where the phone has it
//   safeStorage  the desktop app: the OS keychain through Electron safeStorage (electron/main.cjs)
//   webcrypto    everywhere else: a non-extractable AES-GCM key kept in IndexedDB
//
// The record stays where it was (durable storage, one per rider) but holds
// only {v: 2, pubkey, createdAt, sealed: {kind, data}}; the opened key lives
// in memory. Backup and Recover Account (NIP-49 ncryptsec) are unchanged.
//
// A key is never lost: a new key is written as plain text first and replaced
// by its sealed record only once that record opens back to the same key; a
// sealed record that can't be opened is never overwritten (set aside as
// <key>.unopened.<time>), nor is another key replaced without keeping it
// (<key>.replaced.<time>).
//

/** @typedef {{kind: string, seal: (text: string) => Promise<string>, open: (data: string) => Promise<string>}} Sealer */
/** @typedef {{getItem: (k: string) => string | null, setItem: (k: string, v: string) => void, removeItem: (k: string) => void}} KeyValue */

const WRAP_ID = 'identity-wrap.v1';
const IV_BYTES = 12;

function warn(what, err) {
    console.warn(`:key-vault :${what}`, err);
}

function parse(raw) {
    try { return raw ? JSON.parse(raw) : null; } catch(e) { return null; }
}

function toBase64(bytes) {
    let s = '';
    for(const b of bytes) s += String.fromCharCode(b);
    return btoa(s);
}

/** @param {string} text @returns {Uint8Array<ArrayBuffer>} */
function fromBase64(text) {
    const s = atob(text);
    const out = new Uint8Array(s.length);
    for(let i = 0; i < s.length; i++) out[i] = s.charCodeAt(i);
    return out;
}

// --- sealers --------------------------------------------------------------------

/**
 * The wrapping key's own store: IndexedDB, which keeps a CryptoKey without
 * exposing its bytes. claim() keeps the first key stored (two tabs at once).
 * @param {string} [name]
 */
function idbKeyStore(name = 'daftfit-keys') {
    function open() {
        return new Promise((resolve, reject) => {
            const req = globalThis.indexedDB.open(name, 1);
            req.onupgradeneeded = () => req.result.createObjectStore('keys');
            req.onsuccess = () => resolve(req.result);
            req.onerror = () => reject(req.error);
        });
    }
    /** @param {string} id @param {any} value */
    async function claim(id, value) {
        const db = /** @type {IDBDatabase} */ (await open());
        return new Promise((resolve, reject) => {
            const tx = db.transaction('keys', 'readwrite');
            const store = tx.objectStore('keys');
            let result = value;
            const get = store.get(id);
            get.onsuccess = () => {
                if(get.result) result = get.result;
                else if(value !== undefined) store.add(value, id);
            };
            tx.oncomplete = () => { db.close(); resolve(result); };
            tx.onerror = tx.onabort = () => { db.close(); reject(tx.error); };
        });
    }
    return {claim};
}

/**
 * @param {{subtle?: SubtleCrypto, store?: {claim: (id: string, value: any) => Promise<any>}, random?: (b: Uint8Array<ArrayBuffer>) => Uint8Array<ArrayBuffer>}} [options]
 * @returns {Sealer}
 */
function webCryptoSealer({subtle = globalThis.crypto?.subtle, store = idbKeyStore(), random = b => globalThis.crypto.getRandomValues(b)} = {}) {
    /** @type {Promise<CryptoKey> | null} */
    let wrap = null;
    function key() {
        wrap ??= (async () => {
            const found = await store.claim(WRAP_ID, undefined);
            if(found) return found;
            const fresh = await subtle.generateKey({name: 'AES-GCM', length: 256}, false, ['encrypt', 'decrypt']);
            return store.claim(WRAP_ID, fresh);
        })();
        wrap.catch(() => { wrap = null; });
        return wrap;
    }
    return {
        kind: 'webcrypto',
        async seal(text) {
            const iv = random(new Uint8Array(IV_BYTES));
            const ct = new Uint8Array(await subtle.encrypt({name: 'AES-GCM', iv}, await key(), new TextEncoder().encode(text)));
            const out = new Uint8Array(iv.length + ct.length);
            out.set(iv);
            out.set(ct, iv.length);
            return toBase64(out);
        },
        async open(data) {
            const all = fromBase64(data);
            const pt = await subtle.decrypt({name: 'AES-GCM', iv: all.slice(0, IV_BYTES)}, await key(), all.slice(IV_BYTES));
            return new TextDecoder().decode(pt);
        },
    };
}

/** @param {{seal: (text: string) => Promise<string>, open: (data: string) => Promise<string>}} bridge the desktop app's keyVault */
function safeStorageSealer(bridge) {
    return {kind: 'safeStorage', seal: text => bridge.seal(text), open: data => bridge.open(data)};
}

/** @param {{seal: (o: {text: string}) => Promise<{data: string}>, open: (o: {data: string}) => Promise<{text: string}>}} plugin KeyVaultPlugin */
function keystoreSealer(plugin) {
    return {
        kind: 'keystore',
        seal: async text => (await plugin.seal({text})).data,
        open: async data => (await plugin.open({data})).text,
    };
}

/**
 * The sealers this platform has, the one to seal with first; WebCrypto is
 * always kept to open what it sealed before.
 * @param {{kind: 'web' | 'android' | 'desktop'}} platform
 * @returns {Promise<Sealer[]>}
 */
async function platformSealers(platform) {
    /** @type {Sealer[]} */
    const list = [];
    if(platform.kind === 'android') {
        try {
            const { registerPlugin } = await import('@capacitor/core');
            list.push(keystoreSealer(/** @type {any} */ (registerPlugin('KeyVault'))));
        } catch(e) { warn('keystore', e); }
    } else if(platform.kind === 'desktop') {
        const bridge = /** @type {any} */ (globalThis).daftDesktop?.keyVault;
        try {
            if(bridge && await bridge.available()) list.push(safeStorageSealer(bridge));
        } catch(e) { warn('safeStorage', e); }
    }
    if(globalThis.crypto?.subtle && globalThis.indexedDB) list.push(webCryptoSealer());
    return list;
}

// --- sealed storage ---------------------------------------------------------------

/**
 * Key-value storage that seals the records isSecret() picks.
 * @param {KeyValue} base
 * @param {{isSecret: (k: string) => boolean, sealers?: Sealer[]}} options
 */
function createKeyVault(base, {isSecret, sealers = []}) {
    /** @type {Map<string, string>} opened records, by storage key */
    const opened = new Map();
    /** @type {Sealer[]} */
    let list = sealers;
    /** @type {Promise<any>} */
    let pending = Promise.resolve();

    const byKind = kind => list.find(s => s.kind === kind);

    /** seals a plain record in place; true once the sealed record is stored */
    async function seal(k, text) {
        const sealer = list[0];
        const rec = parse(text);
        if(!sealer || !rec?.secretKeyHex) return false;
        try {
            const data = await sealer.seal(text);
            if(await sealer.open(data) !== text) throw new Error('sealed key does not open to the same key');
            if(opened.get(k) !== text) return false;   // changed meanwhile: that change seals itself
            base.setItem(k, JSON.stringify({v: 2, pubkey: rec.pubkey, createdAt: rec.createdAt, sealed: {kind: sealer.kind, data}}));
            return true;
        } catch(e) {
            warn('seal', e);   // stays plain text: never lose the key
            return false;
        }
    }

    /** @param {string} k */
    function getItem(k) {
        if(!isSecret(k)) return base.getItem(k);
        if(opened.has(k)) return opened.get(k) ?? null;
        const raw = base.getItem(k);
        return parse(raw)?.sealed ? null : raw;   // sealed and not opened yet: open() first
    }

    /** a sealed record that isn't opened (yet) @param {string} k */
    function isLocked(k) {
        return isSecret(k) && !opened.has(k) && Boolean(parse(base.getItem(k))?.sealed);
    }

    /** @param {string} k @param {string} v */
    function setItem(k, v) {
        if(!isSecret(k)) { base.setItem(k, v); return; }
        const raw = base.getItem(k);
        const existing = parse(raw);
        if(existing?.sealed && !opened.has(k)) {
            base.setItem(`${k}.unopened.${Date.now()}`, JSON.stringify(existing));   // a key we couldn't open: kept
        } else {
            const before = parse(opened.get(k) ?? raw);
            if(raw && before?.secretKeyHex && before.secretKeyHex !== parse(v)?.secretKeyHex) {
                base.setItem(`${k}.replaced.${Date.now()}`, raw);   // e.g. Recover Account over a key: kept, as stored
            }
        }
        opened.set(k, v);
        base.setItem(k, v);   // plain until sealed: a key is never only in memory
        pending = pending.then(() => seal(k, v));
    }

    /** @param {string} k */
    function removeItem(k) {
        opened.delete(k);
        base.removeItem(k);
    }

    /**
     * Opens the record for k (or seals one stored in plain text).
     * @param {string} k
     * @returns {Promise<'none' | 'opened' | 'sealed' | 'plain' | 'locked'>}
     */
    async function open(k) {
        const raw = base.getItem(k);
        const rec = parse(raw);
        if(!raw || !rec) return 'none';
        if(rec.sealed) {
            const sealer = byKind(rec.sealed.kind);
            if(!sealer) { warn('open', new Error(`no ${rec.sealed.kind} sealer here`)); return 'locked'; }
            try {
                opened.set(k, await sealer.open(rec.sealed.data));
                return 'opened';
            } catch(e) {
                warn('open', e);
                return 'locked';
            }
        }
        if(!rec.secretKeyHex) return 'none';
        opened.set(k, raw);
        const done = seal(k, raw);
        pending = pending.then(() => done);
        return (await done) ? 'sealed' : 'plain';
    }

    return Object.freeze({
        getItem,
        setItem,
        removeItem,
        isLocked,
        open,
        /** @param {Sealer[]} next */
        useSealers(next) { list = next; },
        get kind() { return list[0]?.kind ?? 'none'; },
        /** resolves when every write so far is sealed (or left plain) */
        settled: () => pending,
    });
}

export { createKeyVault, platformSealers, webCryptoSealer, safeStorageSealer, keystoreSealer, idbKeyStore };
