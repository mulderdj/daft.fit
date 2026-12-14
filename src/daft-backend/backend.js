// @ts-check
//
// The rider's Nostr identity on this device (sealed at rest by the key vault,
// index.js), NIP-49 backup and restore, the riders they follow, and their
// own relays and Blossom servers (sharing.js).
//
// The server-era publishing, follower epochs and key grants that lived here
// are gone (Phase 9): public posts are share-posts.js, circles share-circles.js.
//

import { getPublicKey, generateSecretKey } from 'nostr-tools/pure';
import { bytesToHex, hexToBytes } from 'nostr-tools/utils';
import { encryptSecretKey } from '../daft-protocol/nip49.js';
import { encryptSecretKeyAsync, decryptSecretKeyAsync } from '../workers/crypto-client.js';
import { readShareEndpoints } from './sharing.js';

const STORAGE_KEY_IDENTITY = 'daftfit:nostr:identity.v1';
const STORAGE_KEY_FOLLOWS = 'daftfit:nostr:follows.v1';

function readJsonFrom(storage, key, fallback) {
  try {
    const raw = storage?.getItem(key);
    if (!raw) return fallback;
    return JSON.parse(raw);
  } catch {
    return fallback;
  }
}

function writeJsonTo(storage, key, value) {
  try {
    storage?.setItem(key, JSON.stringify(value));
  } catch {
    // Ignore storage quota or restricted storage contexts
  }
}

function createMemoryStorage() {
  const map = new Map();
  return {
    getItem: (k) => (map.has(k) ? map.get(k) : null),
    setItem: (k, v) => {
      map.set(k, String(v));
    },
    removeItem: (k) => {
      map.delete(k);
    },
  };
}

export class IdentityLockedError extends Error {
  /**
   * @param {'locked' | 'no-sealer'} code
   * @param {string} message
   */
  constructor(code, message) {
    super(message);
    this.name = 'IdentityLockedError';
    this.code = code;
  }
}

/**
 * @param {any} [storage]
 * @param {{maxLogN?: number | (() => number)}} [opts]
 */
export function createDaftIdentityManager(storage = globalThis.localStorage ?? createMemoryStorage(), { maxLogN } = /** @type {{maxLogN?: number | (() => number)}} */ ({})) {
  const hasVault = () => typeof /** @type {any} */ (storage)?.setSecret === 'function';

  function loadStored() {
    try {
      const raw = storage.getItem(STORAGE_KEY_IDENTITY);
      if (!raw) return null;
      const parsed = JSON.parse(raw);
      if (typeof parsed?.secretKeyHex === 'string' && /^[0-9a-f]{64}$/i.test(parsed.secretKeyHex)) {
        const sk = hexToBytes(parsed.secretKeyHex.toLowerCase());
        const pk = getPublicKey(sk);
        return {
          secretKey: sk,
          secretKeyHex: parsed.secretKeyHex.toLowerCase(),
          pubkey: pk,
          createdAt: Number(parsed.createdAt) || Date.now(),
        };
      }
    } catch {
      // Fall through
    }
    return null;
  }

  function buildRecord(secretKeyInput) {
    const sk = typeof secretKeyInput === 'string'
      ? hexToBytes(secretKeyInput.trim().toLowerCase())
      : new Uint8Array(secretKeyInput);
    const hex = bytesToHex(sk);
    const pk = getPublicKey(sk);
    return { sk, hex, pk, rec: { secretKeyHex: hex, pubkey: pk, createdAt: Date.now() } };
  }

  async function saveSecretKey(secretKeyInput) {
    const { sk, hex, pk, rec } = buildRecord(secretKeyInput);
    const json = JSON.stringify(rec);
    if (hasVault()) {
      await /** @type {any} */ (storage).setSecret(STORAGE_KEY_IDENTITY, json);
    } else {
      storage.setItem(STORAGE_KEY_IDENTITY, json);
    }
    return { secretKey: sk, secretKeyHex: hex, pubkey: pk, createdAt: rec.createdAt };
  }

  // a new key only when there is none: never while the stored one is still
  // sealed (the app is starting, or the key could not be opened)
  function ensureIdentity() {
    const stored = loadStored();
    if (stored) return stored;
    if (storage.isLocked?.(STORAGE_KEY_IDENTITY)) {
      throw new IdentityLockedError('locked', 'Your account key is locked: restart the app and try again');
    }
    if (hasVault()) {
      throw new IdentityLockedError('no-sealer', 'Your account key is locked or secure key storage is unavailable on this device');
    }
    const { sk, hex, pk, rec } = buildRecord(generateSecretKey());
    storage.setItem(STORAGE_KEY_IDENTITY, JSON.stringify(rec));
    return { secretKey: sk, secretKeyHex: hex, pubkey: pk, createdAt: rec.createdAt };
  }

  async function ensureIdentityAsync() {
    const stored = loadStored();
    if (stored) return stored;
    if (storage.isLocked?.(STORAGE_KEY_IDENTITY)) {
      throw new IdentityLockedError('locked', 'Your account key is locked: restart the app and try again');
    }
    return saveSecretKey(generateSecretKey());
  }

  function exportBackup(password, logN = 16) {
    const id = ensureIdentity();
    return encryptSecretKey(id.secretKey, password, logN);
  }

  async function exportBackupAsync(password, logN = 16) {
    const id = ensureIdentity();
    return encryptSecretKeyAsync(id.secretKey, password, logN);
  }

  /** @param {string} ncryptsec @param {string} password @param {{maxLogN?: number}} [opts] */
  async function importBackup(ncryptsec, password, opts = {}) {
    const rawCap = opts.maxLogN !== undefined ? opts.maxLogN : maxLogN;
    const cap = typeof rawCap === 'function' ? rawCap() : rawCap;
    const decrypted = await decryptSecretKeyAsync(ncryptsec, password, cap !== undefined ? { maxLogN: cap } : undefined);
    return saveSecretKey(decrypted.secretKey);
  }

  // the rider's public key as stored beside the secret, never derived from it:
  // for code that must not touch the secret (phone pairing, phone-host.js)
  function publicKey() {
    try {
      const pk = JSON.parse(storage.getItem(STORAGE_KEY_IDENTITY) ?? 'null')?.pubkey;
      return typeof pk === 'string' && /^[0-9a-f]{64}$/.test(pk) ? pk : null;
    } catch {
      return null;
    }
  }

  return {
    getIdentity: loadStored,
    publicKey,
    ensureIdentity,
    ensureIdentityAsync,
    setSecretKey: saveSecretKey,
    exportBackup,
    exportBackupAsync,
    importBackup,
  };
}

/**
 * @param {{storage?: any, maxLogN?: number | (() => number)}} [opts]
 */
export function createDaftBackendController({
  storage = globalThis.localStorage ?? createMemoryStorage(),
  maxLogN = undefined,
} = /** @type {{storage?: any, maxLogN?: number | (() => number)}} */ ({})) {
  const identityManager = createDaftIdentityManager(storage, { maxLogN });
  const readStorageJson = (key, fallback) => readJsonFrom(storage, key, fallback);
  const writeStorageJson = (key, value) => writeJsonTo(storage, key, value);

  // the rider's own relays and Blossom servers (sharing.js); key grants are
  // always gift-wrapped (Phase 9 decision 2)
  function getEndpoints() {
    const ep = readShareEndpoints(storage);
    return { relays: ep.relays, blossomUrl: ep.blossom[0] ?? '', useGiftWrapGrants: true };
  }

  function getFollows() {
    const list = readStorageJson(STORAGE_KEY_FOLLOWS, []);
    return Array.isArray(list) ? list : [];
  }

  function addFollow(pubkeyHex, label = '') {
    const clean = String(pubkeyHex || '').trim().toLowerCase();
    if (!/^[0-9a-f]{64}$/.test(clean)) {
      throw new Error('Invalid 64-character hex pubkey');
    }
    const current = getFollows();
    const existing = current.find((f) => f.pubkey === clean);
    const updated = existing
      ? current.map((f) => (f.pubkey === clean ? { ...f, label: label || f.label } : f))
      : [...current, { pubkey: clean, label: label || clean.slice(0, 12), addedAt: Date.now() }];
    writeStorageJson(STORAGE_KEY_FOLLOWS, updated);
    return updated;
  }

  function removeFollow(pubkeyHex) {
    const clean = String(pubkeyHex || '').trim().toLowerCase();
    const updated = getFollows().filter((f) => f.pubkey !== clean);
    writeStorageJson(STORAGE_KEY_FOLLOWS, updated);
    return updated;
  }

  return {
    identity: identityManager,
    getEndpoints,
    getFollows,
    addFollow,
    removeFollow,
  };
}
