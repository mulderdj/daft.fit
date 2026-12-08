// @ts-check
//
// Encrypted full-device backup & recovery for DAFT.fit.
// Ties the backup directly to the rider's NIP-49 identity (ncryptsec + passphrase):
//   - Backup: exports the rider's 32-byte secret key as NIP-49 `ncryptsec1...`
//     (encrypted with the user's passphrase) and encrypts all localStorage +
//     IndexedDB stores (activities, FIT files, workouts, plans, gear, settings)
//     with AES-256-GCM using a key derived from the 32-byte secret key via
//     HKDF-SHA256. The backup file itself never stores the secret key or ncryptsec.
//   - Recovery: decrypts `ncryptsec1...` with the passphrase, verifies the pubkey
//     matches the backup file, derives the AES-256-GCM key, restores all local
//     data, and restores the rider's identity key on the device.
//

import { idb, DEFAULT_STORES } from './idb.js';
import { durable } from './durable.js';
import { encryptSecretKey, decryptSecretKey } from '../daft-protocol/nip49';
import { daftBackend } from '../daft-backend/index.js';

const BACKUP_FORMAT = 'daft.fit-backup';
const BACKUP_VERSION = 1;
const MIN_PASSPHRASE_LENGTH = 8;
const HKDF_INFO = 'daft.fit-device-backup-v1';
const SALT_BYTES = 16;
const IV_BYTES = 12;

/** @param {Uint8Array} bytes @returns {string} */
function bytesToBase64(bytes) {
    let bin = '';
    const chunk = 0x8000;
    for(let i = 0; i < bytes.length; i += chunk) {
        bin += String.fromCharCode(...bytes.subarray(i, i + chunk));
    }
    return btoa(bin);
}

/** @param {string} b64 @returns {Uint8Array<ArrayBuffer>} */
function base64ToBytes(b64) {
    const bin = atob(b64);
    const buf = new ArrayBuffer(bin.length);
    const out = new Uint8Array(buf);
    for(let i = 0; i < bin.length; i++) out[i] = bin.charCodeAt(i);
    return out;
}

/**
 * Recursively encode JS values (including Uint8Array, ArrayBuffer, Blob, Date)
 * into JSON-safe objects so binary FIT files survive backup & recovery intact.
 * @param {any} value
 * @returns {Promise<any>}
 */
async function encodeValue(value) {
    if(value === null || value === undefined || typeof value !== 'object') return value;
    if(value instanceof Date) return {__daftType: 'date', iso: value.toISOString()};
    if(value instanceof Uint8Array) return {__daftType: 'u8', data: bytesToBase64(value)};
    if(value instanceof ArrayBuffer) return {__daftType: 'ab', data: bytesToBase64(new Uint8Array(value))};
    if(typeof Blob !== 'undefined' && value instanceof Blob) {
        const ab = await value.arrayBuffer();
        return {__daftType: 'blob', type: value.type || 'application/octet-stream', data: bytesToBase64(new Uint8Array(ab))};
    }
    if(Array.isArray(value)) {
        const out = new Array(value.length);
        for(let i = 0; i < value.length; i++) out[i] = await encodeValue(value[i]);
        return out;
    }
    /** @type {Record<string, any>} */
    const out = {};
    for(const [k, v] of Object.entries(value)) {
        if(v === undefined || typeof v === 'function') continue;
        out[k] = await encodeValue(v);
    }
    return out;
}

/**
 * Recursively decode JSON-safe tagged values back to native JS / binary types.
 * @param {any} value
 * @returns {any}
 */
function decodeValue(value) {
    if(value === null || value === undefined || typeof value !== 'object') return value;
    if(Array.isArray(value)) return value.map(decodeValue);
    if(value.__daftType === 'date' && typeof value.iso === 'string') return new Date(value.iso);
    if(value.__daftType === 'u8' && typeof value.data === 'string') return base64ToBytes(value.data);
    if(value.__daftType === 'ab' && typeof value.data === 'string') return base64ToBytes(value.data).buffer;
    if(value.__daftType === 'blob' && typeof value.data === 'string') {
        const bytes = base64ToBytes(value.data);
        return typeof Blob !== 'undefined' ? new Blob([bytes], {type: value.type || 'application/octet-stream'}) : bytes;
    }
    /** @type {Record<string, any>} */
    const out = {};
    for(const [k, v] of Object.entries(value)) {
        out[k] = decodeValue(v);
    }
    return out;
}

/** @param {Uint8Array} data @returns {Promise<{bytes: Uint8Array, compressed: boolean}>} */
async function maybeCompress(data) {
    if(typeof CompressionStream === 'undefined') return {bytes: data, compressed: false};
    try {
        const cs = new CompressionStream('gzip');
        const writer = cs.writable.getWriter();
        writer.write(/** @type {any} */ (data));
        writer.close();
        const buf = await new Response(cs.readable).arrayBuffer();
        return {bytes: new Uint8Array(buf), compressed: true};
    } catch(_) {
        return {bytes: data, compressed: false};
    }
}

/** @param {Uint8Array} data @param {boolean} compressed @returns {Promise<Uint8Array>} */
async function maybeDecompress(data, compressed) {
    if(!compressed) return data;
    if(typeof DecompressionStream === 'undefined') {
        throw new Error('This browser cannot decompress gzip backups.');
    }
    const ds = new DecompressionStream('gzip');
    const writer = ds.writable.getWriter();
    writer.write(/** @type {any} */ (data));
    writer.close();
    const buf = await new Response(ds.readable).arrayBuffer();
    return new Uint8Array(buf);
}

function getCrypto() {
    const c = globalThis.crypto;
    if(!c?.subtle) throw new Error('Web Crypto is unavailable in this environment.');
    return c;
}

/**
 * Derive an AES-256-GCM key from the 32-byte rider secret key and random salt via HKDF-SHA256.
 * @param {Uint8Array} secretKey
 * @param {Uint8Array<ArrayBuffer>} salt
 * @param {KeyUsage[]} usages
 */
async function deriveBackupKey(secretKey, salt, usages) {
    const c = getCrypto();
    const keyBuf = new Uint8Array(new ArrayBuffer(secretKey.byteLength));
    keyBuf.set(secretKey);
    const ikm = await c.subtle.importKey('raw', keyBuf, 'HKDF', false, ['deriveKey']);
    return c.subtle.deriveKey(
        {
            name: 'HKDF',
            hash: 'SHA-256',
            salt,
            info: new TextEncoder().encode(HKDF_INFO),
        },
        ikm,
        {name: 'AES-GCM', length: 256},
        false,
        usages,
    );
}

/**
 * Collect all localStorage keys and all IndexedDB stores into a serializable snapshot.
 * @param {{storage?: Storage, db?: typeof idb, stores?: string[]}} [deps]
 */
async function collectSnapshot(deps = {}) {
    const ls = deps.storage ?? (typeof window !== 'undefined' ? window.localStorage : globalThis.localStorage);
    const db = deps.db ?? idb;
    const storeNames = deps.stores ?? DEFAULT_STORES;

    /** @type {Record<string, string>} */
    const localStorageData = {};
    if(ls) {
        for(let i = 0; i < ls.length; i++) {
            const k = ls.key(i);
            if(k === null) continue;
            const v = ls.getItem(k);
            if(v !== null) localStorageData[k] = v;
        }
    }

    /** @type {Record<string, any[]>} */
    const idbData = {};
    let idbRecords = 0;
    for(const name of storeNames) {
        let rows = [];
        try {
            const res = await db.getAll(name);
            rows = Array.isArray(res) ? res : [];
        } catch(_) {
            rows = [];
        }
        idbData[name] = await encodeValue(rows);
        idbRecords += rows.length;
    }

    return {
        snapshot: {
            format: BACKUP_FORMAT,
            version: BACKUP_VERSION,
            createdAt: new Date().toISOString(),
            localStorage: localStorageData,
            idb: idbData,
        },
        stats: {
            localKeys: Object.keys(localStorageData).length,
            idbRecords,
            stores: storeNames.length,
        },
    };
}

/**
 * Encrypt all local device data with the rider's identity key (derived via HKDF-SHA256)
 * and return both the .daftbackup Blob and the matching NIP-49 `ncryptsec1...` string
 * encrypted with `passphrase`.
 * @param {string} passphrase
 * @param {{
 *   storage?: Storage,
 *   db?: typeof idb,
 *   stores?: string[],
 *   identity?: {ensureIdentity(): {secretKey: Uint8Array, pubkey: string}, setSecretKey(sk: Uint8Array): any},
 *   logN?: number,
 * }} [deps]
 */
async function createEncryptedBackup(passphrase, deps = {}) {
    if(typeof passphrase !== 'string' || passphrase.length < MIN_PASSPHRASE_LENGTH) {
        throw new Error(`Passphrase must be at least ${MIN_PASSPHRASE_LENGTH} characters.`);
    }
    const idMgr = deps.identity ?? daftBackend.identity;
    const id = idMgr.ensureIdentity();
    const ncryptsec = encryptSecretKey(id.secretKey, passphrase, deps.logN ?? 16);

    const {snapshot, stats} = await collectSnapshot(deps);
    const rawUtf8 = new TextEncoder().encode(JSON.stringify(snapshot));
    const {bytes: plaintext, compressed} = await maybeCompress(rawUtf8);

    const c = getCrypto();
    const salt = new Uint8Array(new ArrayBuffer(SALT_BYTES));
    const iv = new Uint8Array(new ArrayBuffer(IV_BYTES));
    c.getRandomValues(salt);
    c.getRandomValues(iv);

    const key = await deriveBackupKey(id.secretKey, salt, ['encrypt']);
    const cipherBuf = await c.subtle.encrypt(
        {name: 'AES-GCM', iv},
        key,
        /** @type {BufferSource} */ (plaintext),
    );

    const envelope = {
        format: BACKUP_FORMAT,
        version: BACKUP_VERSION,
        createdAt: snapshot.createdAt,
        kdf: 'NIP49-HKDF-SHA256',
        cipher: 'AES-256-GCM',
        pubkey: id.pubkey,
        compressed,
        salt: bytesToBase64(salt),
        iv: bytesToBase64(iv),
        ciphertext: bytesToBase64(new Uint8Array(cipherBuf)),
    };

    const json = JSON.stringify(envelope);
    const blob = new Blob([json], {type: 'application/octet-stream'});
    const dateStamp = snapshot.createdAt.slice(0, 10);
    const filename = `daft-fit-backup-${dateStamp}.daftbackup`;

    return {blob, filename, ncryptsec, pubkey: id.pubkey, envelope, stats};
}

/**
 * Parse and validate an encrypted backup envelope without decrypting it.
 * @param {Blob | string} input
 */
async function inspectEncryptedBackup(input) {
    const text = typeof input === 'string' ? input : await input.text();
    let env;
    try {
        env = JSON.parse(text);
    } catch(_) {
        throw new Error('Not a valid DAFT.fit backup file.');
    }
    if(!env || env.format !== BACKUP_FORMAT || env.version !== BACKUP_VERSION) {
        throw new Error('Unsupported or invalid DAFT.fit backup file.');
    }
    if(env.kdf !== 'NIP49-HKDF-SHA256') {
        throw new Error('Unsupported backup encryption format.');
    }
    if(typeof env.salt !== 'string' || typeof env.iv !== 'string' || typeof env.ciphertext !== 'string') {
        throw new Error('Backup file is missing encrypted payload.');
    }
    return env;
}

/**
 * Decrypt a .daftbackup file using the rider's NIP-49 `ncryptsec1...` and passphrase,
 * verify the public key matches, restore all localStorage keys (via durable),
 * restore all IndexedDB stores, and restore the rider's identity key.
 * @param {Blob | string} input
 * @param {string} ncryptsec
 * @param {string} passphrase
 * @param {{
 *   storage?: Storage,
 *   durableStore?: typeof durable,
 *   db?: typeof idb,
 *   stores?: string[],
 *   identity?: {ensureIdentity(): {secretKey: Uint8Array, pubkey: string}, setSecretKey(sk: Uint8Array): any},
 * }} [deps]
 */
async function restoreEncryptedBackup(input, ncryptsec, passphrase, deps = {}) {
    if(typeof ncryptsec !== 'string' || !ncryptsec.trim().startsWith('ncryptsec1')) {
        throw new Error('Enter a valid ncryptsec1... backup key.');
    }
    if(typeof passphrase !== 'string' || passphrase.length === 0) {
        throw new Error('Enter your backup passphrase.');
    }

    const env = await inspectEncryptedBackup(input);

    let identity;
    try {
        identity = decryptSecretKey(ncryptsec.trim(), passphrase);
    } catch(_) {
        throw new Error('Could not unlock ncryptsec — check your backup key and passphrase.');
    }

    if(typeof env.pubkey === 'string' && env.pubkey && env.pubkey !== identity.pubkey) {
        throw new Error('This ncryptsec belongs to a different DAFT.fit account than the backup file.');
    }

    const salt = base64ToBytes(env.salt);
    const iv = base64ToBytes(env.iv);
    const ciphertext = base64ToBytes(env.ciphertext);

    const key = await deriveBackupKey(identity.secretKey, salt, ['decrypt']);
    let plainBuf;
    try {
        plainBuf = await getCrypto().subtle.decrypt({name: 'AES-GCM', iv}, key, ciphertext);
    } catch(_) {
        throw new Error('Backup file is corrupted or does not match this ncryptsec.');
    }

    const decompressed = await maybeDecompress(new Uint8Array(plainBuf), Boolean(env.compressed));
    const snapshot = JSON.parse(new TextDecoder().decode(decompressed));
    if(!snapshot || snapshot.format !== BACKUP_FORMAT) {
        throw new Error('Backup payload is invalid.');
    }

    const ls = deps.storage ?? (typeof window !== 'undefined' ? window.localStorage : globalThis.localStorage);
    const dur = deps.durableStore ?? (deps.storage ? null : durable);
    const db = deps.db ?? idb;
    const allowedStores = new Set(deps.stores ?? DEFAULT_STORES);

    // 1. Restore localStorage (remove stale keys first, then write restored keys)
    let localKeys = 0;
    if(ls && snapshot.localStorage && typeof snapshot.localStorage === 'object') {
        const existingKeys = [];
        for(let i = 0; i < ls.length; i++) {
            const k = ls.key(i);
            if(k !== null) existingKeys.push(k);
        }
        for(const k of existingKeys) {
            if(dur) dur.removeItem(k);
            else ls.removeItem(k);
        }
        for(const [k, v] of Object.entries(snapshot.localStorage)) {
            if(typeof v !== 'string') continue;
            if(dur) dur.setItem(k, v);
            else ls.setItem(k, v);
            localKeys += 1;
        }
    }

    // 2. Restore IndexedDB stores
    let idbRecords = 0;
    let restoredStores = 0;
    if(snapshot.idb && typeof snapshot.idb === 'object') {
        for(const [name, rawRows] of Object.entries(snapshot.idb)) {
            if(!allowedStores.has(name) || !Array.isArray(rawRows)) continue;
            await db.clear(name);
            for(const row of rawRows) {
                await db.put(name, decodeValue(row));
                idbRecords += 1;
            }
            restoredStores += 1;
        }
    }

    // 3. Ensure the unlocked rider identity is saved on this device
    const idMgr = deps.identity ?? daftBackend.identity;
    idMgr.setSecretKey(identity.secretKey);

    return {
        pubkey: identity.pubkey,
        createdAt: snapshot.createdAt ?? env.createdAt,
        stats: {localKeys, idbRecords, stores: restoredStores},
    };
}

export {
    BACKUP_FORMAT,
    BACKUP_VERSION,
    MIN_PASSPHRASE_LENGTH,
    encodeValue,
    decodeValue,
    createEncryptedBackup,
    inspectEncryptedBackup,
    restoreEncryptedBackup,
};
