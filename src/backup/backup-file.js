// @ts-check
//
// The .daftbackup file (docs/superpowers/spec-encrypted-backup.md).
//
//   header   one line of UTF-8 JSON ending with 0x0A, readable without the passphrase:
//            {daftBackup: 1, createdAt, app, pubkey, rider: {name}, ncryptsec,
//             cipher: 'aes-256-gcm', kdf: 'hkdf-sha256', compressed, salt, iv}
//   body     raw AES-256-GCM ciphertext of the (gzipped) payload JSON,
//            AAD = the header bytes up to and including the 0x0A
//
// The data key is HKDF-SHA256(nsec, salt, info), so a backup can be written
// without the passphrase (the app holds the nsec); the passphrase only opens
// the header's ncryptsec on restore. Values in the payload go through a tagged
// codec so IndexedDB records (Uint8Array, ArrayBuffer, Blob, Date) come back
// exactly.
//
import { encryptSecretKey, Nip49Error } from '../daft-protocol/nip49.js';
import { encryptSecretKeyAsync, decryptSecretKeyAsync } from '../workers/crypto-client.js';

const FILE_VERSION = 1;
const CIPHER = 'aes-256-gcm';
const KDF = 'hkdf-sha256';
const HKDF_INFO = 'daft.fit backup v1';
const SALT_BYTES = 16;
const IV_BYTES = 12;
const NEWLINE = 0x0a;
const MIN_PASSPHRASE_LENGTH = 12;

class BackupError extends Error {
    /** @param {'not-a-backup' | 'unsupported' | 'wrong-passphrase' | 'damaged' | 'weak-passphrase' | 'bad-value' | 'unbacked-data'} code @param {string} message */
    constructor(code, message) {
        super(message);
        this.name = 'BackupError';
        this.code = code;
    }
}

// ---------- base64 ----------

/** @param {Uint8Array} bytes */
function toBase64(bytes) {
    let bin = '';
    for(let i = 0; i < bytes.length; i += 0x8000) bin += String.fromCharCode(...bytes.subarray(i, i + 0x8000));
    return btoa(bin);
}

/** @param {string} b64 @returns {Uint8Array<ArrayBuffer>} */
function fromBase64(b64) {
    const bin = atob(b64);
    const out = new Uint8Array(new ArrayBuffer(bin.length));
    for(let i = 0; i < bin.length; i++) out[i] = bin.charCodeAt(i);
    return out;
}

// ---------- tagged codec ----------

/** @param {any} value @returns {Promise<any>} */
async function encodeValue(value) {
    if(value === null || typeof value !== 'object') return value;
    if(value instanceof Date) return {$t: 'date', ms: value.getTime()};
    if(value instanceof Uint8Array) return {$t: 'u8', b64: toBase64(value)};
    if(value instanceof ArrayBuffer) return {$t: 'ab', b64: toBase64(new Uint8Array(value))};
    if(ArrayBuffer.isView(value)) return {$t: 'u8', b64: toBase64(new Uint8Array(value.buffer, value.byteOffset, value.byteLength))};
    if(typeof Blob !== 'undefined' && value instanceof Blob) {
        return {$t: 'blob', type: value.type, b64: toBase64(new Uint8Array(await value.arrayBuffer()))};
    }
    if(Array.isArray(value)) {
        const out = [];
        for(const v of value) out.push(await encodeValue(v));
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

/** @param {any} value @returns {any} */
function decodeValue(value) {
    if(value === null || typeof value !== 'object') return value;
    if(Array.isArray(value)) return value.map(decodeValue);
    if('$t' in value) {
        switch(value.$t) {
        case 'date': return new Date(value.ms);
        case 'u8': return fromBase64(value.b64);
        case 'ab': return fromBase64(value.b64).buffer;
        case 'blob': return new Blob([fromBase64(value.b64)], {type: value.type ?? ''});
        default: throw new BackupError('bad-value', `Unknown value type in backup: ${String(value.$t)}`);
        }
    }
    /** @type {Record<string, any>} */
    const out = {};
    for(const [k, v] of Object.entries(value)) out[k] = decodeValue(v);
    return out;
}

// ---------- compression ----------

/** @param {Uint8Array} data @param {'gzip'} format @param {boolean} inflate */
async function pipe(data, format, inflate) {
    const stream = inflate ? new DecompressionStream(format) : new CompressionStream(format);
    const writer = stream.writable.getWriter();
    writer.write(/** @type {any} */ (data)).catch(() => {});
    writer.close().catch(() => {});
    return new Uint8Array(await new Response(stream.readable).arrayBuffer());
}

const canGzip = () => typeof CompressionStream !== 'undefined' && typeof DecompressionStream !== 'undefined';

// ---------- crypto ----------

function subtle() {
    const s = globalThis.crypto?.subtle;
    if(!s) throw new Error('Web Crypto is unavailable here.');
    return s;
}

/** @param {Uint8Array} secretKey @param {Uint8Array<ArrayBuffer>} salt @param {KeyUsage} usage */
async function dataKey(secretKey, salt, usage) {
    const ikm = await subtle().importKey('raw', new Uint8Array(secretKey), 'HKDF', false, ['deriveKey']);
    return subtle().deriveKey(
        {name: 'HKDF', hash: 'SHA-256', salt, info: new TextEncoder().encode(HKDF_INFO)},
        ikm, {name: 'AES-GCM', length: 256}, false, [usage],
    );
}

// ---------- passphrase ----------

/**
 * The ncryptsec stored for scheduled backups. Checks the passphrase length here,
 * the strength hint is the UI's.
 * @param {Uint8Array} secretKey @param {string} passphrase @param {number} [logN]
 */
function makeNcryptsec(secretKey, passphrase, logN = 16) {
    if(typeof passphrase !== 'string' || [...passphrase].length < MIN_PASSPHRASE_LENGTH) {
        throw new BackupError('weak-passphrase', `Use a passphrase of at least ${MIN_PASSPHRASE_LENGTH} characters.`);
    }
    return encryptSecretKey(secretKey, passphrase, logN);
}

/** @param {Uint8Array} secretKey @param {string} passphrase @param {number} [logN] */
async function makeNcryptsecAsync(secretKey, passphrase, logN = 16) {
    if(typeof passphrase !== 'string' || [...passphrase].length < MIN_PASSPHRASE_LENGTH) {
        throw new BackupError('weak-passphrase', `Use a passphrase of at least ${MIN_PASSPHRASE_LENGTH} characters.`);
    }
    return encryptSecretKeyAsync(secretKey, passphrase, logN);
}

// ---------- file ----------

/**
 * @param {{
 *   secretKey: Uint8Array, pubkey: string, ncryptsec: string, payload: any,
 *   riderName?: string, app?: string, now?: Date, compress?: boolean,
 * }} input
 * @returns {Promise<{bytes: Uint8Array, header: any}>}
 */
async function writeBackupFile({secretKey, pubkey, ncryptsec, payload, riderName = '', app = '', now = new Date(), compress = true}) {
    const salt = crypto.getRandomValues(new Uint8Array(new ArrayBuffer(SALT_BYTES)));
    const iv = crypto.getRandomValues(new Uint8Array(new ArrayBuffer(IV_BYTES)));
    const raw = new TextEncoder().encode(JSON.stringify(await encodeValue(payload)));
    const compressed = compress && canGzip() ? 'gzip' : 'none';
    const plain = compressed === 'gzip' ? await pipe(raw, 'gzip', false) : raw;
    const header = {
        daftBackup: FILE_VERSION, createdAt: now.toISOString(), app, pubkey,
        rider: {name: riderName}, ncryptsec, cipher: CIPHER, kdf: KDF, compressed,
        salt: toBase64(salt), iv: toBase64(iv),
    };
    const head = new TextEncoder().encode(JSON.stringify(header) + '\n');
    const key = await dataKey(secretKey, salt, 'encrypt');
    const body = new Uint8Array(await subtle().encrypt({name: 'AES-GCM', iv, additionalData: head}, key, /** @type {BufferSource} */ (plain)));
    const bytes = new Uint8Array(head.length + body.length);
    bytes.set(head, 0);
    bytes.set(body, head.length);
    return {bytes, header};
}

/** @param {Uint8Array} bytes */
function splitFile(bytes) {
    const nl = bytes.indexOf(NEWLINE);
    if(nl < 0) throw new BackupError('not-a-backup', 'This is not a DAFT.fit backup file.');
    let header;
    try { header = JSON.parse(new TextDecoder('utf-8', {fatal: true}).decode(bytes.subarray(0, nl))); } catch(_) {
        throw new BackupError('not-a-backup', 'This is not a DAFT.fit backup file.');
    }
    if(!header || typeof header !== 'object' || !('daftBackup' in header)) {
        throw new BackupError('not-a-backup', 'This is not a DAFT.fit backup file.');
    }
    if(header.daftBackup !== FILE_VERSION || header.cipher !== CIPHER || header.kdf !== KDF || !['gzip', 'none'].includes(header.compressed)) {
        throw new BackupError('unsupported', 'This backup was made by a newer DAFT.fit. Update the app to restore it.');
    }
    if(typeof header.ncryptsec !== 'string' || typeof header.salt !== 'string' || typeof header.iv !== 'string' || typeof header.pubkey !== 'string') {
        throw new BackupError('damaged', 'This backup file is damaged.');
    }
    return {header, head: bytes.subarray(0, nl + 1), body: bytes.subarray(nl + 1)};
}

/**
 * Who a backup belongs to, without the passphrase (for the restore screen).
 * @param {Uint8Array} bytes
 */
function readBackupHeader(bytes) {
    const {header} = splitFile(bytes);
    return {pubkey: header.pubkey, riderName: String(header.rider?.name ?? ''), createdAt: header.createdAt, app: header.app, ncryptsec: header.ncryptsec};
}

/**
 * @param {Uint8Array} bytes @param {string} passphrase
 * @param {{maxLogN?: number | (() => number)}} [opts]
 * @returns {Promise<{secretKey: Uint8Array, pubkey: string, ncryptsec: string, header: any, payload: any}>}
 */
async function openBackupFile(bytes, passphrase, opts = {}) {
    const {header, head, body} = splitFile(bytes);
    let id;
    const cap = typeof opts.maxLogN === 'function' ? opts.maxLogN() : opts.maxLogN;
    try {
        id = await decryptSecretKeyAsync(header.ncryptsec, passphrase, cap !== undefined ? { maxLogN: cap } : undefined);
    } catch(err) {
        if(err instanceof Nip49Error && err.code === 'UNSUPPORTED_LOG_N') {
            throw new BackupError('unsupported', err.message);
        }
        throw new BackupError('wrong-passphrase', 'That passphrase does not open this backup.');
    }
    if(id.pubkey !== header.pubkey) throw new BackupError('damaged', 'This backup file is damaged.');
    let plain;
    try {
        const key = await dataKey(id.secretKey, fromBase64(header.salt), 'decrypt');
        plain = new Uint8Array(await subtle().decrypt({name: 'AES-GCM', iv: fromBase64(header.iv), additionalData: new Uint8Array(head)}, key, new Uint8Array(body)));
    } catch(_) {
        throw new BackupError('damaged', 'This backup file is damaged.');
    }
    const raw = header.compressed === 'gzip' ? await pipe(plain, 'gzip', true) : plain;
    const payload = decodeValue(JSON.parse(new TextDecoder().decode(raw)));
    return {secretKey: id.secretKey, pubkey: id.pubkey, ncryptsec: header.ncryptsec, header, payload};
}

// ---------- name ----------

/** @param {string} riderName @param {string} pubkey @param {Date} [now] @param {string} [suffix] */
function backupFileName(riderName, pubkey, now = new Date(), suffix = '') {
    const slug = String(riderName ?? '').normalize('NFKD').replace(/[̀-ͯ]/g, '').toLowerCase()
        .replace(/[^a-z0-9]+/g, '-').replace(/^-+|-+$/g, '').slice(0, 24).replace(/-+$/, '') || 'rider';
    const p = (n) => String(n).padStart(2, '0');
    const stamp = `${now.getFullYear()}-${p(now.getMonth() + 1)}-${p(now.getDate())}-${p(now.getHours())}${p(now.getMinutes())}${p(now.getSeconds())}`;
    return `daft-${slug}-${String(pubkey).slice(0, 8)}-${stamp}${suffix ? `-${suffix}` : ''}.daftbackup`;
}

const BACKUP_NAME = /^daft-[a-z0-9-]+-[0-9a-f]{8}-\d{4}-\d{2}-\d{2}-\d{6}(-before-restore)?\.daftbackup$/;

export {
    BackupError, BACKUP_NAME, MIN_PASSPHRASE_LENGTH,
    encodeValue, decodeValue, makeNcryptsec, makeNcryptsecAsync,
    writeBackupFile, readBackupHeader, openBackupFile, backupFileName,
};
