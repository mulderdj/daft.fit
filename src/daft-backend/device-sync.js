// @ts-check
//
// The computer's side of phone pairing: its own device key, the phones it is
// paired with, a read-only copy of each rider's data, and the sync that
// fills it over a pairing v2 channel (src/daft-protocol/pairing-v2.ts).
//
// Read-only by construction: this layer can ask the phone for data and keep
// a copy; it has no way to publish, edit or delete as the rider, and it never
// sees the rider's account key (only the rider's public key). The device key
// is this computer's own, sealed at rest like the rider's key on the phone.
//
// A transport is anything that carries JSON both ways, e.g. the pinned WSS to
// the phone (Batch 4) or a test double:
//   {send(obj), close(), onMessage(cb), onClose(cb)}
//
// Ride files (.fit, Phase 4): while the channel is open the computer can ask
// for one ride's file at a time (blob-sync.ts). A file is kept only once its
// SHA-256 checks out, only for a ride in the copy that isn't deleted, and it
// goes when the phone deletes the ride. App code reads files through
// replica.view; only the sync writes them.
//

import { generateSecretKey, getPublicKey } from 'nostr-tools/pure';
import { bytesToHex, hexToBytes } from 'nostr-tools/utils';
import {
  isTailnet,
  PairingError,
  createComputerPairing,
  fromBase64Url,
  normalizeScopes,
  toBase64Url,
} from '../daft-protocol/pairing-v2.js';
import { closedError, createComputerSignIn, featuresOf, readOk } from '../daft-protocol/device-relay.js';
import {
  SYNC_COLLECTIONS,
  assertNoSecrets,
  computerRequest,
  emptyCollection,
  mergeCollection,
  syncFailure,
  validatePhoneMessage,
} from '../daft-protocol/device-sync.js';
import {
  BLOB_MAX_BYTES,
  BlobError,
  blobFailure,
  blobMessages,
  blobRequest,
  createBlobAssembler,
  sha256Hex,
  validateBlobMessage,
} from '../daft-protocol/blob-sync.js';

/** what a phone with the `challenges` feature also syncs (read-only) */
const CHALLENGE_COLLECTIONS = ['challenges', 'clubs', 'circle-directory'];

const DEVICE_KEY = 'daftfit:device:identity.v1';
const PHONES_KEY = 'daftfit:paired-phones.v1';
const HEX64 = /^[0-9a-f]{64}$/;

/** @typedef {{getItem: (k: string) => string | null, setItem: (k: string, v: string) => void, removeItem: (k: string) => void}} KeyValue */
/** @typedef {{get: (k: string) => Promise<any>, set: (k: string, v: any) => Promise<void>, delete: (k: string) => Promise<void>}} AsyncKeyValue */
/** @typedef {{send: (msg: any) => void, close: () => void, onMessage: (cb: (msg: any) => void) => void, onClose: (cb: (reason?: unknown) => void) => void}} Transport */
/** @typedef {{state: string, code?: string, message?: string, [k: string]: any}} SyncStatus */

/** @param {string | null} raw */
const parse = (raw) => {
  try { return raw ? JSON.parse(raw) : null; } catch { return null; }
};

// --- this computer's device key -------------------------------------------------

/**
 * The computer's own key. It identifies this computer to the phone; it is not
 * the rider's key and can't act as the rider. Keep `storage` a key vault with
 * DEVICE_KEY as a secret so it is sealed at rest (src/daft-backend/index.js).
 * @param {KeyValue} storage
 */
function createDeviceKeyStore(storage) {
  function read() {
    const rec = parse(storage.getItem(DEVICE_KEY));
    if (!rec || !HEX64.test(rec.secretKeyHex ?? '') || getPublicKey(hexToBytes(rec.secretKeyHex)) !== rec.pubkey) return null;
    return rec;
  }
  function freshRecord() {
    const sk = generateSecretKey();
    return { pubkey: getPublicKey(sk), secretKeyHex: bytesToHex(sk), createdAt: Math.floor(Date.now() / 1000), kind: 'device' };
  }
  return Object.freeze({
    /** @returns {{pubkey: string, secretKey: Uint8Array}} */
    ensure() {
      let rec = read();
      if (!rec) {
        rec = freshRecord();
        storage.setItem(DEVICE_KEY, JSON.stringify(rec));
      }
      return { pubkey: rec.pubkey, secretKey: hexToBytes(rec.secretKeyHex) };
    },
    /** @returns {Promise<{pubkey: string, secretKey: Uint8Array}>} */
    async ensureAsync() {
      let rec = read();
      if (!rec) {
        rec = freshRecord();
        const json = JSON.stringify(rec);
        if (typeof /** @type {any} */ (storage).setSecret === 'function') {
          await /** @type {any} */ (storage).setSecret(DEVICE_KEY, json);
        } else {
          storage.setItem(DEVICE_KEY, json);
        }
      }
      return { pubkey: rec.pubkey, secretKey: hexToBytes(rec.secretKeyHex) };
    },
    /** the public half only, or null before the first pairing */
    pubkey: () => read()?.pubkey ?? null,
  });
}

// --- the phones this computer is paired with -------------------------------------

/**
 * One record per rider: whose data, this computer's grant, and the pin for
 * reaching that phone again. No secrets: assertNoSecrets guards every save.
 * @param {KeyValue} storage
 */
function createPairedPhoneStore(storage) {
  /** @returns {Record<string, any>} */
  const all = () => {
    const v = parse(storage.getItem(PHONES_KEY));
    return v && typeof v === 'object' && !Array.isArray(v) ? v : {};
  };
  /** @param {Record<string, any>} v */
  const write = (v) => storage.setItem(PHONES_KEY, JSON.stringify(v));

  /** @param {Record<string, any>} record */
  function save(record) {
    if (!HEX64.test(record?.rider ?? '') || !HEX64.test(record?.device ?? '')) throw new PairingError('bad-message', 'Bad phone record');
    if (record.scope !== 'read') throw new PairingError('not-allowed', 'Only read-only access is supported');
    if (record.scopes !== undefined) record = { ...record, scopes: normalizeScopes(record.scopes) };
    assertNoSecrets(record);
    const next = all();
    next[record.rider] = record;
    write(next);
    return record;
  }

  return Object.freeze({
    list: () => Object.values(all()),
    /** @param {string} rider */
    get: (rider) => all()[rider] ?? null,
    save,
    /** @param {string} rider @param {Record<string, any>} patch */
    update(rider, patch) {
      const cur = all()[rider];
      return cur ? save({ ...cur, ...patch, rider: cur.rider, device: cur.device, scope: cur.scope }) : null;
    },
    /** @param {string} rider */
    forget(rider) {
      const next = all();
      delete next[rider];
      write(next);
    },
  });
}

// --- a read-only copy of each rider's data ----------------------------------------

/** @returns {AsyncKeyValue} */
function memoryKeyValue() {
  const m = new Map();
  return {
    get: async (k) => (m.has(k) ? structuredClone(m.get(k)) : undefined),
    set: async (k, v) => { m.set(k, structuredClone(v)); },
    delete: async (k) => { m.delete(k); },
  };
}

/**
 * IndexedDB as an AsyncKeyValue: one object store, values by key.
 * @param {string} [name]
 * @returns {AsyncKeyValue}
 */
function idbKeyValue(name = 'daftfit-replica') {
  /** @type {Promise<IDBDatabase> | null} */
  let db = null;
  const open = () => (db ??= new Promise((resolve, reject) => {
    const req = globalThis.indexedDB.open(name, 1);
    req.onupgradeneeded = () => req.result.createObjectStore('kv');
    req.onsuccess = () => resolve(req.result);
    req.onerror = () => reject(req.error);
  }));
  /** @param {IDBTransactionMode} mode @param {(s: IDBObjectStore) => IDBRequest} fn */
  const run = async (mode, fn) => {
    const store = (await open()).transaction('kv', mode).objectStore('kv');
    return new Promise((resolve, reject) => {
      const req = fn(store);
      req.onsuccess = () => resolve(req.result);
      req.onerror = () => reject(req.error);
    });
  };
  return {
    get: (k) => run('readonly', (st) => st.get(k)),
    set: async (k, v) => { await run('readwrite', (st) => st.put(v, k)); },
    delete: async (k) => { await run('readwrite', (st) => st.delete(k)); },
  };
}

/**
 * The rider's data as last sent by their phone. App code gets `view`, which
 * only reads; `apply` is for the sync below and takes only validated phone
 * messages.
 * @param {{kv?: AsyncKeyValue}} [options]
 */
function createReplicaStore({ kv = memoryKeyValue() } = {}) {
  /** @type {Map<string, Promise<import('../daft-protocol/device-sync').CollectionState>>} */
  const cache = new Map();
  /** @param {string} rider @param {string} name */
  const slot = (rider, name) => `${rider}:${name}`;
  // ride files: one entry per file, and an index of them per rider
  /** @param {string} rider @param {string} ride */
  const fileSlot = (rider, ride) => `${rider}:file:${ride}`;
  /** @param {string} rider */
  const filesSlot = (rider) => `${rider}:files`;
  /** file writes one after another, so the index never loses an entry */
  let writing = /** @type {Promise<unknown>} */ (Promise.resolve());
  /** @template T @param {() => Promise<T>} fn @returns {Promise<T>} */
  const exclusive = (fn) => {
    const run = writing.then(fn);
    writing = run.catch(() => {});
    return run;
  };
  /** @param {string} rider @returns {Promise<Record<string, {sha256: string, size: number, fetchedAt: number}>>} */
  const fileIndex = async (rider) => {
    const v = await kv.get(filesSlot(rider));
    return v && typeof v === 'object' && !Array.isArray(v) ? v : {};
  };
  /** @param {string} rider @param {string} ride */
  const removeFile = (rider, ride) => exclusive(async () => {
    const index = await fileIndex(rider);
    if (!(ride in index)) return false;
    delete index[ride];
    await kv.delete(fileSlot(rider, ride));
    await kv.set(filesSlot(rider), index);
    return true;
  });

  /** @param {string} rider @param {string} name */
  function load(rider, name) {
    const k = slot(rider, name);
    if (!cache.has(k)) {
      cache.set(k, kv.get(k).then((v) => {
        const state = emptyCollection();
        for (const r of v?.records ?? []) state.records.set(r.id, r);
        for (const [id, t] of v?.tombstones ?? []) state.tombstones.set(id, t);
        return state;
      }));
    }
    return /** @type {Promise<import('../daft-protocol/device-sync').CollectionState>} */ (cache.get(k));
  }

  /** @param {string} name */
  const checkName = (name) => {
    if (!(name in SYNC_COLLECTIONS)) throw new PairingError('bad-message', `Unknown collection: ${name}`);
  };

  /**
   * @param {string} rider
   * @param {unknown} message a phone data message (validated and screened here)
   */
  async function apply(rider, message) {
    const msg = validatePhoneMessage(message, { rider });   // never trust the caller to have checked
    if (msg.type === 'error') throw new PairingError('bad-message', 'Not data');
    /** @type {Record<string, {upserted: string[], deleted: string[]}>} */
    const changed = {};
    for (const [name, batch] of Object.entries(msg.collections)) {
      checkName(name);
      const state = await load(rider, name);
      changed[name] = mergeCollection(state, batch ?? { records: [], tombstones: [] }, SYNC_COLLECTIONS[name]);
      await kv.set(slot(rider, name), { records: [...state.records.values()], tombstones: [...state.tombstones] });
      // a ride deleted on the phone takes its file with it
      if (name === 'rides') for (const id of changed[name].deleted) await removeFile(rider, id);
    }
    return changed;
  }

  /**
   * Keeps a ride file the sync fetched and checked. Refused (BlobError) for
   * a ride not in the copy or deleted, a file over the cap, or bytes that
   * don't hash to `sha256`; nothing is written then.
   * @param {string} rider
   * @param {string} ride
   * @param {{sha256: string, bytes: Uint8Array}} file
   */
  async function putRideFile(rider, ride, { sha256, bytes }) {
    if (!HEX64.test(rider)) throw new PairingError('bad-message', 'Bad rider');
    blobRequest({ type: 'blob-req', ride, sha256 });   // a valid ride id and hash, nothing that reads as a key
    if (!(bytes instanceof Uint8Array)) throw new BlobError('bad-message', 'Not a file');
    if (bytes.length > BLOB_MAX_BYTES) throw new BlobError('too-large', 'This ride\'s file is too large');
    if (sha256Hex(bytes) !== sha256) throw new BlobError('hash-mismatch', 'The file doesn\'t match its hash');
    const rides = await load(rider, 'rides');
    if (rides.tombstones.has(ride)) throw new BlobError('not-found', 'This ride was deleted on the phone');
    if (!rides.records.has(ride)) throw new BlobError('not-found', 'This ride isn\'t in the copy');
    return exclusive(async () => {
      const fetchedAt = Date.now();
      await kv.set(fileSlot(rider, ride), { ride, sha256, size: bytes.length, bytes: bytes.slice(), fetchedAt });
      const index = await fileIndex(rider);
      index[ride] = { sha256, size: bytes.length, fetchedAt };
      await kv.set(filesSlot(rider), index);
      return { ride, sha256, size: bytes.length };
    });
  }

  const view = Object.freeze({
    /** @param {string} rider @param {string} name */
    async list(rider, name) {
      checkName(name);
      const s = await load(rider, name);
      return [...s.records.values()].sort((a, b) => b.updatedAt - a.updatedAt || (a.id < b.id ? -1 : 1)).map((r) => structuredClone(r));
    },
    /** @param {string} rider @param {string} name @param {string} id */
    async get(rider, name, id) {
      checkName(name);
      const r = (await load(rider, name)).records.get(id);
      return r ? structuredClone(r) : null;
    },
    /** @param {string} rider @param {string} name @param {string} id */
    async isDeleted(rider, name, id) {
      checkName(name);
      return (await load(rider, name)).tombstones.has(id);
    },
    /** ids deleted on the phone @param {string} rider @param {string} name @returns {Promise<string[]>} */
    async deletedIds(rider, name) {
      checkName(name);
      return [...(await load(rider, name)).tombstones.keys()];
    },
    /**
     * A ride's file as fetched from the phone, checked again on the way out;
     * null if there is none, the ride was deleted, or the stored copy is damaged.
     * @param {string} rider @param {string} ride
     * @returns {Promise<{ride: string, sha256: string, size: number, bytes: Uint8Array} | null>}
     */
    async rideFile(rider, ride) {
      if ((await load(rider, 'rides')).tombstones.has(ride)) return null;
      const rec = await kv.get(fileSlot(rider, ride));
      if (!(rec?.bytes instanceof Uint8Array) || typeof rec.sha256 !== 'string' || sha256Hex(rec.bytes) !== rec.sha256) return null;
      return { ride, sha256: rec.sha256, size: rec.bytes.length, bytes: rec.bytes };
    },
    /**
     * 'available' (fetched), 'deleted' (on the phone) or 'missing' (not fetched yet)
     * @param {string} rider @param {string} ride
     * @returns {Promise<'available' | 'deleted' | 'missing'>}
     */
    async rideFileStatus(rider, ride) {
      if ((await load(rider, 'rides')).tombstones.has(ride)) return 'deleted';
      return ride in (await fileIndex(rider)) ? 'available' : 'missing';
    },
  });

  return Object.freeze({
    view,
    apply,
    putRideFile,
    /** drop one collection, e.g. once the phone doesn't share it any more @param {string} rider @param {string} name */
    async drop(rider, name) {
      checkName(name);
      cache.delete(slot(rider, name));
      await kv.delete(slot(rider, name));
    },
    /** drop a rider's copy and files (e.g. after unpairing) @param {string} rider */
    async forget(rider) {
      for (const name of Object.keys(SYNC_COLLECTIONS)) {
        cache.delete(slot(rider, name));
        await kv.delete(slot(rider, name));
      }
      await exclusive(async () => {
        for (const ride of Object.keys(await fileIndex(rider))) await kv.delete(fileSlot(rider, ride));
        await kv.delete(filesSlot(rider));
      });
    },
  });
}

// --- sync -----------------------------------------------------------------------

/**
 * Where to look for the phone next time: where it is now, and the last address
 * of the other kind (Wi-Fi or Tailscale), so a sync at home doesn't lose the
 * way in from elsewhere. The certificate decides whether it is the phone.
 * @param {string[]} now @param {string[]} before
 */
function knownHosts(now, before) {
  const other = before.find((h) => !now.some((n) => isTailnet(n) === isTailnet(h)));
  return other ? [...now.slice(0, 1), other] : now.slice(0, 2);
}

/**
 * What the phone allows from now on. Health data comes and goes with its
 * permission: newly allowed, the next sync starts from the beginning (the
 * days from before are older than the last position); taken away, it goes.
 * @param {{phones: ReturnType<typeof createPairedPhoneStore>, replica: ReturnType<typeof createReplicaStore>, rider: string, scopes: string[], features?: string[]}} o features: what the phone's app can sync (undefined: unchanged)
 */
async function useScopes({ phones, replica, rider, scopes, features }) {
  const had = (phones.get(rider)?.scopes ?? []).includes('write:wellness');
  const has = scopes.includes('write:wellness');
  phones.update(rider, { scopes, ...(features !== undefined ? { features } : {}), ...(widens(phones.get(rider), scopes, features) ? { cursor: 0 } : {}) });
  if (had && !has) await replica.drop(rider, 'wellness');
}

/**
 * Whether the phone now shares what the copy can't have from before the last
 * position: health data newly allowed, or a kind of record its app just
 * learnt (it was updated). Then everything again, so older records come too.
 * @param {Record<string, any> | null} before the phone's record @param {string[]} scopes @param {string[]} [features] undefined: unchanged
 */
function widens(before, scopes, features) {
  const had = (before?.scopes ?? []).includes('write:wellness');
  const knew = before?.features ?? [];
  return (scopes.includes('write:wellness') && !had)
    || (features !== undefined && ['shoes', 'bikes', 'notes', 'challenges'].some((f) => features.includes(f) && !knew.includes(f)));
}

/**
 * Reads the rider's data over an open channel. `send` takes only `req`,
 * `blob-req` and `close`; changes and ride files the rider made here go
 * through sendChange and sendFile, signed (device-relay.ts), and the phone
 * decides. Every incoming frame is
 * authenticated, checked and screened for secrets before it is merged.
 * Any failure closes the channel and reports {state: 'failed', code}.
 * @param {{
 *   channel: import('../daft-protocol/pairing-v2').SecureChannel,
 *   transport: Transport,
 *   rider: string,
 *   phones: ReturnType<typeof createPairedPhoneStore>,
 *   replica: ReturnType<typeof createReplicaStore>,
 *   onStatus?: (s: SyncStatus) => void,
 *   fileIdleMs?: number,
 * }} o
 */
function createDeviceSync({ channel, transport, rider, phones, replica, onStatus = () => {}, fileIdleMs = 60_000 }) {
  let stopped = false;
  let queue = Promise.resolve();
  /** @type {ReturnType<typeof setTimeout> | undefined} waiting for an answer, and the phone has gone quiet */
  let idle;
  const disarm = () => { clearTimeout(idle); idle = undefined; };
  const arm = () => {
    disarm();
    idle = setTimeout(() => fail(new PairingError('closed', 'The phone stopped answering')), fileIdleMs);
    /** @type {any} */ (idle)?.unref?.();   // node (tests): don't hold the process open
  };

  /**
   * @typedef {{ride: string, sha256?: string, asm?: ReturnType<typeof createBlobAssembler>,
   *   resolve: (v: {ride: string, sha256: string, size: number}) => void, reject: (e: unknown) => void}} FileJob
   */
  /** @type {FileJob[]} files asked for, one at a time */
  const waiting = [];
  /** @type {FileJob | null} */
  let fetching = null;
  /** @type {string | null} a refused file whose remaining chunks are still arriving */
  let draining = null;
  /** @type {Array<{resolve: () => void, reject: (e: unknown) => void}>} waiting for the end of an answer */
  let pulls = [];
  /** @type {Map<string, {resolve: (v: {ok: boolean, code: any}) => void, reject: (e: unknown) => void}>} changes sent, by event */
  const changes = new Map();
  /** @type {{put: any, bytes: Uint8Array, sending: boolean, resolve: () => void, reject: (e: unknown) => void} | null} */
  let upload = null;

  /** nothing more will come @param {unknown} err */
  function dropWaiting(err) {
    const all = [...pulls, ...changes.values(), ...(upload ? [upload] : [])];
    pulls = [];
    changes.clear();
    upload = null;
    for (const w of all) w.reject(err);
  }

  /** @param {unknown} msg */
  const seal = (msg) => {
    if (stopped) throw new PairingError('closed', 'The connection was closed');
    transport.send(channel.seal(msg));
  };

  /** @param {unknown} err */
  function fail(err) {
    if (stopped) return;
    stopped = true;
    channel.close();
    try { transport.close(); } catch { /* already gone */ }
    dropFiles(err);
    dropWaiting(err);
    onStatus({ state: 'failed', ...syncFailure(err) });
  }

  /** refuses anything but a read request @param {unknown} msg */
  function send(msg) {
    const m = /** @type {any} */ (msg);
    const out = m && typeof m === 'object' && m.type === 'blob-req' ? blobRequest(m) : computerRequest(m);
    seal(out);
  }

  // --- ride files ---

  /** every file still asked for fails with this @param {unknown} err */
  function dropFiles(err) {
    disarm();
    const jobs = [...(fetching ? [fetching] : []), ...waiting.splice(0)];
    fetching = null;
    for (const j of jobs) j.reject(err);
  }

  /** @param {FileJob} job @param {unknown} err @param {any} [value] */
  function finish(job, err, value) {
    if (fetching !== job) return;
    fetching = null;
    if (!draining) disarm();
    if (err) job.reject(err);
    else job.resolve(value);
    pump();
  }

  /** asks for the next file once the last one is over */
  function pump() {
    if (fetching || draining || stopped) return;
    const job = waiting.shift();
    if (!job) return;
    fetching = job;
    (async () => {
      if (await replica.view.isDeleted(rider, 'rides', job.ride)) throw new BlobError('not-found', 'This ride was deleted on the phone');
      job.asm = createBlobAssembler({ ride: job.ride, sha256: job.sha256 });
      send({ type: 'blob-req', ride: job.ride, ...(job.sha256 ? { sha256: job.sha256 } : {}) });
      arm();
    })().catch((err) => finish(job, err));
  }

  /** the phone's answer to a file sent from here @param {NonNullable<typeof upload>} u @param {any} msg */
  async function handleUpload(u, msg) {
    if (msg.type === 'blob-error') {
      const refused = /** @type {import('../daft-protocol/blob-sync').BlobErrorMessage} */ (validateBlobMessage(msg));
      upload = null;
      disarm();
      u.reject(new BlobError(refused.code, 'The phone didn\'t take the ride file'));
    } else if (msg.sha256 !== u.put.sha256) {
      throw new PairingError('bad-message', 'An answer about another file');
    } else if (msg.type === 'blob-stored') {
      upload = null;
      disarm();
      u.resolve();
    } else if (!u.sending) {
      u.sending = true;
      for (const part of blobMessages({ ride: u.put.ride, bytes: u.bytes })) {
        if (upload !== u || stopped) return;
        seal(part);
        arm();
        await null;
      }
    }
  }

  /** one message of a file transfer @param {any} msg */
  async function handleFile(msg) {
    if (upload && msg.ride === upload.put.ride && ['blob-ready', 'blob-stored', 'blob-error'].includes(msg.type)) {
      await handleUpload(upload, msg);
      return;
    }
    const terminal = msg.type !== 'blob-chunk';
    if (draining) {
      if (msg.ride !== draining) throw new PairingError('bad-message', 'A file nobody asked for');
      if (terminal) { draining = null; disarm(); pump(); } else arm();
      return;
    }
    if (fetching) arm();
    const job = fetching;
    if (!job?.asm) throw new PairingError('bad-message', 'A file nobody asked for');
    let step;
    try {
      step = job.asm.accept(msg);
    } catch (err) {
      // this file is refused; the phone may still be sending the rest of it
      if (!terminal && msg?.ride === job.ride) draining = job.ride;
      finish(job, err);
      return;
    }
    if (!step.done) return;
    try {
      finish(job, null, await replica.putRideFile(rider, step.ride, { sha256: step.sha256, bytes: step.bytes }));
    } catch (err) {
      finish(job, err);
    }
  }

  /** @param {any} frame */
  async function handle(frame) {
    const opened = channel.open(frame);
    if (opened && typeof opened === 'object' && typeof opened.type === 'string' && opened.type.startsWith('blob-')) {
      await handleFile(opened);
      return;
    }
    const ok = readOk(opened);
    if (ok) {
      const waits = changes.get(ok.eventId);
      if (!waits) throw new PairingError('bad-message', 'An answer to a change nobody sent');
      changes.delete(ok.eventId);
      disarm();
      waits.resolve({ ok: ok.ok, code: ok.code });
      return;
    }
    // the rider changed what this computer may do
    if (opened && typeof opened === 'object' && opened.type === 'welcome') {
      const scopes = normalizeScopes(opened.grant?.scopes);
      await useScopes({ phones, replica, rider, scopes, features: featuresOf(opened.features) });
      onStatus({ state: 'access', scopes });
      return;
    }
    const msg = validatePhoneMessage(opened, { rider });
    if (msg.type === 'error') throw new PairingError(msg.code, 'The phone stopped the sync');
    const changed = await replica.apply(rider, msg);
    phones.update(rider, { cursor: msg.cursor, epoch: msg.epoch ?? null, lastSyncAt: Date.now() });
    // more: true while a large answer is still arriving
    onStatus({ state: 'synced', cursor: msg.cursor, changed, more: msg.more === true });
    if (!pulls.length) return;
    if (msg.more === true) { arm(); return; }
    disarm();
    pulls.shift()?.resolve();
  }

  transport.onMessage((frame) => {
    if (stopped) return;
    queue = queue.then(() => (stopped ? undefined : handle(frame))).catch(fail);
  });
  transport.onClose((reason) => fail(reason ?? new PairingError('closed', 'The phone disconnected')));

  const api = Object.freeze({
    /** ask for everything since the last sync */
    request(collections = Object.keys(SYNC_COLLECTIONS).filter((c) => (c !== 'wellness' || (phones.get(rider)?.scopes ?? []).includes('write:wellness'))
        && (!['shoes', 'bikes'].includes(c) || (phones.get(rider)?.features ?? []).includes(c))
        && (!CHALLENGE_COLLECTIONS.includes(c) || (phones.get(rider)?.features ?? []).includes('challenges')))) {
      const since = phones.get(rider)?.cursor ?? 0;
      const epoch = phones.get(rider)?.epoch;
      // a position is the phone's epoch's: the phone answers from the start if its epoch is another one
      send({ type: 'req', since, collections, ...(since > 0 && typeof epoch === 'string' ? { epoch } : {}) });
      onStatus({ state: 'syncing', since });
    },
    /** request(), and wait until all of it is in the copy @returns {Promise<void>} */
    pull() {
      return new Promise((resolve, reject) => {
        try { api.request(); } catch (err) { reject(err); return; }
        pulls.push({ resolve, reject });
        arm();
      });
    },
    send,
    /**
     * A signed change (createWriteEvent). Resolves with the phone's answer;
     * rejects only when the connection ends.
     * @param {{id: string}} event
     * @returns {Promise<{ok: boolean, code: import('../daft-protocol/device-relay').WriteCode | null}>}
     */
    sendChange(event) {
      return new Promise((resolve, reject) => {
        assertNoSecrets(event);
        seal(['EVENT', event]);
        changes.set(event.id, { resolve, reject });
        arm();
      });
    },
    /**
     * A ride's file, one at a time (createBlobPut). Resolves once the phone
     * has it; rejects with a BlobError when it doesn't take it.
     * @param {import('../daft-protocol/device-relay').BlobPut} put @param {Uint8Array} bytes
     * @returns {Promise<void>}
     */
    sendFile(put, bytes) {
      return new Promise((resolve, reject) => {
        if (upload || fetching || draining) throw new BlobError('bad-message', 'Another file is on its way');
        if (put.size !== bytes.length || put.sha256 !== sha256Hex(bytes)) throw new BlobError('hash-mismatch', 'The file isn\'t the one that was signed');
        seal(put);
        upload = { put, bytes, sending: false, resolve, reject };
        arm();
      });
    },
    /**
     * One ride's file from the phone, checked and kept read-only in the
     * replica. Resolves {ride, sha256, size}; rejects with a BlobError
     * (not-found, hash-mismatch, too-large, ...) or, if the connection
     * ends, the reason it ended. A refused file changes nothing here.
     * @param {string} ride
     * @param {{sha256?: string}} [options]
     * @returns {Promise<{ride: string, sha256: string, size: number}>}
     */
    fetchFile(ride, { sha256 } = {}) {
      return new Promise((resolve, reject) => {
        if (stopped) { reject(new PairingError('closed', 'The connection was closed')); return; }
        try {
          blobRequest({ type: 'blob-req', ride, ...(sha256 ? { sha256 } : {}) });
        } catch (err) {
          reject(err);
          return;
        }
        waiting.push({ ride, sha256, resolve, reject });
        pump();
      });
    },
    /**
     * The files of rides in the copy that aren't here yet, newest first, one
     * at a time. Reports {state: 'file-progress', done, total} as it goes and
     * {state: 'files', fetched, failed} when done (also when the connection
     * ends half-way: what arrived is kept). Never rejects for a file.
     * @param {{limit?: number, skip?: (ride: string) => Promise<boolean>}} [options]
     */
    async fetchMissingFiles({ limit = Infinity, skip = async () => false } = {}) {
      /** @type {string[]} */ const missing = [];
      for (const r of await replica.view.list(rider, 'rides')) {
        if (missing.length >= limit) break;
        if ((await replica.view.rideFileStatus(rider, r.id)) === 'missing' && !(await skip(r.id))) missing.push(r.id);
      }
      /** @type {string[]} */ const fetched = [];
      /** @type {Array<{ride: string, code: string}>} */ const failed = [];
      onStatus({ state: 'file-progress', done: 0, total: missing.length });
      for (const [i, ride] of missing.entries()) {
        try {
          fetched.push((await api.fetchFile(ride)).ride);
        } catch (err) {
          const { code } = blobFailure(err);
          failed.push({ ride, code });
          // the connection ended: this file and the ones not tried yet didn't come
          if (stopped) {
            for (const rest of missing.slice(i + 1)) failed.push({ ride: rest, code });
            break;
          }
        }
        onStatus({ state: 'file-progress', done: fetched.length + failed.length, total: missing.length });
      }
      onStatus({ state: 'files', fetched, failed });
      return { fetched, failed };
    },
    stop() {
      if (stopped) return;
      try { send({ type: 'close' }); } catch { /* closing anyway */ }
      stopped = true;
      channel.close();
      try { transport.close(); } catch { /* already gone */ }
      dropFiles(new PairingError('closed', 'The connection was closed'));
      dropWaiting(new PairingError('closed', 'The connection was closed'));
      onStatus({ state: 'stopped' });
    },
    /** resolves when every frame received so far is handled */
    settled: () => queue,
    get stopped() { return stopped; },
  });
  return api;
}

/**
 * The whole computer side: read the link, show the code, prove this computer
 * to the phone, wait for the rider to tap Allow, record the phone, start the
 * read-only sync. Statuses, in order: confirm-code {code}, paired {grant},
 * syncing, synced — or failed {code, message} at any point.
 * @param {{
 *   uri: string,
 *   deviceKeys: ReturnType<typeof createDeviceKeyStore>,
 *   deviceName: string,
 *   transport: Transport,
 *   phones: ReturnType<typeof createPairedPhoneStore>,
 *   replica: ReturnType<typeof createReplicaStore>,
 *   profile?: string,
 *   onStatus?: (s: SyncStatus) => void,
 *   now?: number,
 *   approvalTimeoutMs?: number,
 *   signal?: AbortSignal,
 * }} o profile: the profile on this computer the phone's data belongs to
 */
function pairWithPhone({ uri, deviceKeys, deviceName, transport, phones, replica, profile, onStatus = () => {}, now, approvalTimeoutMs = 180_000, signal }) {
  return new Promise((resolve, reject) => {
    let done = false;
    /** @type {ReturnType<typeof createComputerPairing> | null} */
    let pairing = null;
    /** @type {((frame: any) => void) | null} */
    let forward = null;
    /** @type {((reason?: unknown) => void) | null} */
    let closed = null;

    /** @param {unknown} err */
    const failed = (err) => {
      if (done) return;
      done = true;
      clearTimeout(timer);
      pairing?.cancel();
      try { transport.close(); } catch { /* already gone */ }
      onStatus({ state: 'failed', ...syncFailure(err) });
      reject(err);
    };
    const timer = setTimeout(() => failed(new PairingError('expired', 'Nobody tapped Allow on the phone in time')), approvalTimeoutMs);
    // the rider cancelled: close everything, report it as such (not as a failure)
    const cancel = () => {
      if (done) return;
      done = true;
      clearTimeout(timer);
      pairing?.cancel();
      try { transport.close(); } catch { /* already gone */ }
      onStatus({ state: 'cancelled' });
      reject(new PairingError('closed', 'Cancelled'));
    };
    if (signal?.aborted) { setTimeout(cancel); return; }
    signal?.addEventListener('abort', cancel, { once: true });

    // one listener each for the life of the transport; the sync takes over after approval
    transport.onMessage((msg) => {
      if (forward) return forward(msg);
      if (done || !pairing) return;
      try {
        if (msg && msg.type === 'error') {
          const refused = validatePhoneMessage(msg, { rider: '' });
          throw new PairingError(refused.type === 'error' ? refused.code : 'bad-message', 'The phone refused this computer');
        }
        const { grant, channel, features } = pairing.acceptApproval(msg);
        done = true;
        clearTimeout(timer);
        // The same phone (the certificate this connection was pinned to) paired again for the same
        // rider, with the copy still here (a revoked one was wiped): on from its position, under the
        // phone's epoch, which the phone checks. Anything else starts from the beginning.
        const before = phones.get(grant.rider);
        const fingerprint = toBase64Url(pairing.pin.fingerprint);
        const resume = !!grant.id && !!before && !before.revokedAt && before.pin?.fingerprint === fingerprint
          && typeof before.epoch === 'string' && Number.isSafeInteger(before.cursor) && before.cursor > 0
          && !widens(before, normalizeScopes(grant.scopes), features);
        phones.save({
          rider: grant.rider,
          device: grant.device,
          name: grant.name,
          scope: grant.scope,
          // a phone from before Phase 7 gives no id: this computer can't sign in there again
          ...(grant.id ? { grantId: grant.id, scopes: grant.scopes } : {}),
          pin: { hosts: pairing.pin.hosts, port: pairing.pin.port, fingerprint },
          pairedAt: grant.issuedAt,
          cursor: resume ? before.cursor : 0,
          ...(resume ? { epoch: before.epoch } : {}),
          features,
          ...(profile ? { profile } : {}),
        });
        // a profile has one phone
        if (profile) for (const p of phones.list()) if (p.profile === profile && p.rider !== grant.rider) phones.update(p.rider, { profile: null });
        onStatus({ state: 'paired', grant });
        /** @type {Transport} */
        const relay = {
          send: (m) => transport.send(m),
          close: () => transport.close(),
          onMessage: (cb) => { forward = cb; },
          onClose: (cb) => { closed = cb; },
        };
        const sync = createDeviceSync({ channel, transport: relay, rider: grant.rider, phones, replica, onStatus });
        sync.request();
        resolve({ grant, sync });
      } catch (err) {
        failed(err);
      }
    });
    transport.onClose((reason) => (closed ? closed(reason) : failed(reason ?? new PairingError('closed', 'The phone disconnected'))));

    (async () => {
      const keys = await (deviceKeys.ensureAsync ? deviceKeys.ensureAsync() : deviceKeys.ensure());
      if (done) { keys.secretKey.fill(0); return; }
      pairing = createComputerPairing({ uri, deviceSecretKey: keys.secretKey, deviceName, now });
      keys.secretKey.fill(0);
      onStatus({ state: 'confirm-code', code: pairing.code, hosts: pairing.pin.hosts });
      transport.send(pairing.hello);
    })().catch(failed);
  });
}

/**
 * Connects again to a phone this computer is paired with, without a code:
 * signs in with the device key and resolves with the sync. The phone's
 * current addresses and what it allows are kept. Rejects with a PairingError:
 * revoked, not-allowed, other-rider, busy, closed, ...
 * @param {{
 *   rider: string,
 *   deviceKeys: ReturnType<typeof createDeviceKeyStore>,
 *   transport: Transport,
 *   phones: ReturnType<typeof createPairedPhoneStore>,
 *   replica: ReturnType<typeof createReplicaStore>,
 *   onStatus?: (s: SyncStatus) => void,
 *   timeoutMs?: number,
 * }} o
 */
function signInToPhone({ rider, deviceKeys, transport, phones, replica, onStatus = () => {}, timeoutMs = 15_000 }) {
  return new Promise((resolve, reject) => {
    const record = phones.get(rider);
    /** @type {ReturnType<typeof createComputerSignIn> | null} */
    let signIn = null;
    let signingIn = false;
    let done = false;
    /** @type {((frame: any) => void) | null} */
    let forward = null;
    /** @type {((reason?: unknown) => void) | null} */
    let closed = null;
    /** @param {unknown} err */
    const failed = (err) => {
      if (done) return;
      done = true;
      clearTimeout(timer);
      signIn?.cancel();
      try { transport.close(); } catch { /* already gone */ }
      reject(err);
    };
    const timer = setTimeout(() => failed(new PairingError('closed', 'The phone didn\'t answer')), timeoutMs);

    transport.onMessage((msg) => {
      if (forward) return forward(msg);
      if (done) return;
      (async () => {
        const refused = closedError(msg);
        if (refused) throw refused;
        if (msg?.type === 'error') throw new PairingError('not-allowed', 'The phone refused this computer');
        if (!signIn) {
          if (signingIn) return;
          signingIn = true;
          const keys = await (deviceKeys.ensureAsync ? deviceKeys.ensureAsync() : deviceKeys.ensure());
          try {
            signIn = createComputerSignIn({
              message: msg, fingerprint: fromBase64Url(record.pin.fingerprint, 32), grantId: record.grantId, rider, deviceSecretKey: keys.secretKey,
            });
          } finally {
            keys.secretKey.fill(0);
          }
          if (!done) transport.send(signIn.reply);
          return;
        }
        const { welcome, channel } = signIn.open(msg);
        done = true;
        clearTimeout(timer);
        phones.update(rider, { pin: { ...record.pin, hosts: knownHosts(welcome.hosts, record.pin.hosts), port: welcome.port } });
        /** @type {Transport} */
        const relay = {
          send: (m) => transport.send(m),
          close: () => transport.close(),
          onMessage: (cb) => { forward = cb; },
          onClose: (cb) => { closed = cb; },
        };
        const sync = createDeviceSync({ channel, transport: relay, rider, phones, replica, onStatus });
        useScopes({ phones, replica, rider, scopes: welcome.grant.scopes, features: welcome.features }).then(() => {
          onStatus({ state: 'connected', scopes: welcome.grant.scopes });
          resolve({ sync, scopes: welcome.grant.scopes });
        }).catch((err) => { sync.stop(); reject(err); });
      })().catch(failed);
    });
    transport.onClose((reason) => (closed ? closed(reason) : failed(reason ?? new PairingError('closed', 'The phone disconnected'))));

    if (!record?.grantId || deviceKeys.pubkey() !== record.device) {
      failed(new PairingError('not-allowed', 'This computer has to be paired again'));
      return;
    }
    try { transport.send(['AUTH']); } catch (err) { failed(err); }
  });
}

export {
  signInToPhone,
  DEVICE_KEY,
  PHONES_KEY,
  createDeviceKeyStore,
  createPairedPhoneStore,
  createReplicaStore,
  createDeviceSync,
  pairWithPhone,
  memoryKeyValue,
  idbKeyValue,
};
