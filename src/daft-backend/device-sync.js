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

import { generateSecretKey, getPublicKey } from 'nostr-tools/pure';
import { bytesToHex, hexToBytes } from 'nostr-tools/utils';
import {
  PairingError,
  createComputerPairing,
  toBase64Url,
} from '../daft-protocol/pairing-v2.js';
import {
  SYNC_COLLECTIONS,
  assertNoSecrets,
  computerRequest,
  emptyCollection,
  mergeCollection,
  syncFailure,
  validatePhoneMessage,
} from '../daft-protocol/device-sync.js';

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
  return Object.freeze({
    /** @returns {{pubkey: string, secretKey: Uint8Array}} */
    ensure() {
      let rec = read();
      if (!rec) {
        const sk = generateSecretKey();
        rec = { pubkey: getPublicKey(sk), secretKeyHex: bytesToHex(sk), createdAt: Math.floor(Date.now() / 1000), kind: 'device' };
        storage.setItem(DEVICE_KEY, JSON.stringify(rec));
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
    }
    return changed;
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
  });

  return Object.freeze({
    view,
    apply,
    /** drop a rider's copy (e.g. after unpairing) @param {string} rider */
    async forget(rider) {
      for (const name of Object.keys(SYNC_COLLECTIONS)) {
        cache.delete(slot(rider, name));
        await kv.delete(slot(rider, name));
      }
    },
  });
}

// --- sync -----------------------------------------------------------------------

/**
 * Reads the rider's data over an open channel. Sends only `req` and `close`
 * (computerRequest refuses anything else); every incoming frame is
 * authenticated, checked and screened for secrets before it is merged.
 * Any failure closes the channel and reports {state: 'failed', code}.
 * @param {{
 *   channel: import('../daft-protocol/pairing-v2').SecureChannel,
 *   transport: Transport,
 *   rider: string,
 *   phones: ReturnType<typeof createPairedPhoneStore>,
 *   replica: ReturnType<typeof createReplicaStore>,
 *   onStatus?: (s: SyncStatus) => void,
 * }} o
 */
function createDeviceSync({ channel, transport, rider, phones, replica, onStatus = () => {} }) {
  let stopped = false;
  let queue = Promise.resolve();

  /** @param {unknown} err */
  function fail(err) {
    if (stopped) return;
    stopped = true;
    channel.close();
    try { transport.close(); } catch { /* already gone */ }
    onStatus({ state: 'failed', ...syncFailure(err) });
  }

  /** the one way out: refuses anything but a read request @param {unknown} msg */
  function send(msg) {
    const out = computerRequest(msg);
    if (stopped) throw new PairingError('closed', 'The connection was closed');
    transport.send(channel.seal(out));
  }

  /** @param {any} frame */
  async function handle(frame) {
    const msg = validatePhoneMessage(channel.open(frame), { rider });
    if (msg.type === 'error') throw new PairingError(msg.code, 'The phone stopped the sync');
    const changed = await replica.apply(rider, msg);
    phones.update(rider, { cursor: msg.cursor, lastSyncAt: Date.now() });
    // more: true while a large answer is still arriving
    onStatus({ state: 'synced', cursor: msg.cursor, changed, more: msg.more === true });
  }

  transport.onMessage((frame) => {
    if (stopped) return;
    queue = queue.then(() => (stopped ? undefined : handle(frame))).catch(fail);
  });
  transport.onClose((reason) => fail(reason ?? new PairingError('closed', 'The phone disconnected')));

  return Object.freeze({
    /** ask for everything since the last sync */
    request(collections = Object.keys(SYNC_COLLECTIONS)) {
      const since = phones.get(rider)?.cursor ?? 0;
      send({ type: 'req', since, collections });
      onStatus({ state: 'syncing', since });
    },
    send,
    stop() {
      if (stopped) return;
      try { send({ type: 'close' }); } catch { /* closing anyway */ }
      stopped = true;
      channel.close();
      try { transport.close(); } catch { /* already gone */ }
      onStatus({ state: 'stopped' });
    },
    /** resolves when every frame received so far is handled */
    settled: () => queue,
    get stopped() { return stopped; },
  });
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
 *   onStatus?: (s: SyncStatus) => void,
 *   now?: number,
 *   approvalTimeoutMs?: number,
 *   signal?: AbortSignal,
 * }} o
 */
function pairWithPhone({ uri, deviceKeys, deviceName, transport, phones, replica, onStatus = () => {}, now, approvalTimeoutMs = 180_000, signal }) {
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
        const { grant, channel } = pairing.acceptApproval(msg);
        done = true;
        clearTimeout(timer);
        phones.save({
          rider: grant.rider,
          device: grant.device,
          name: grant.name,
          scope: grant.scope,
          pin: { hosts: pairing.pin.hosts, port: pairing.pin.port, fingerprint: toBase64Url(pairing.pin.fingerprint) },
          pairedAt: grant.issuedAt,
          cursor: 0,
        });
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

    try {
      const keys = deviceKeys.ensure();
      pairing = createComputerPairing({ uri, deviceSecretKey: keys.secretKey, deviceName, now });
      keys.secretKey.fill(0);
      onStatus({ state: 'confirm-code', code: pairing.code, hosts: pairing.pin.hosts });
      transport.send(pairing.hello);
    } catch (err) {
      failed(err);
    }
  });
}

export {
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
