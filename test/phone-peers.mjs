// A phone and a computer for the Phase 7 tests: the real code on both sides,
// over a native link in memory that behaves like PhoneLinkPlugin.
import assert from 'node:assert/strict';
import { generateSecretKey, getPublicKey } from 'nostr-tools/pure';
import { bytesToHex } from 'nostr-tools/utils';
import * as nip19 from 'nostr-tools/nip19';
import { randomBytes } from '@noble/hashes/utils.js';
import { toBase64Url } from '../src/daft-protocol/pairing-v2.js';
import { createDeviceKeyStore, createPairedPhoneStore, createReplicaStore, memoryKeyValue, pairWithPhone, signInToPhone } from '../src/daft-backend/device-sync.js';
import { createPhoneHost } from '../src/daft-backend/phone-host.js';
import { createPhoneGrantStore } from '../src/daft-backend/phone-grants.js';

const tick = () => new Promise((r) => setImmediate(r));

// by time, not by turns of the event loop: under load (CI, the whole suite at once) a few
// thousand turns pass before a short timer is due
export async function until(cond, label = 'condition', ms = 2000) {
  const end = Date.now() + ms;
  for (let i = 0; i < 2000 || Date.now() < end; i++) {
    if (await cond()) return;
    await (i < 2000 ? tick() : new Promise((r) => setTimeout(r, 5)));
  }
  assert.fail(`timed out waiting for ${label}`);
}

export function memoryStorage() {
  const m = new Map();
  return { m, getItem: (k) => (m.has(k) ? m.get(k) : null), setItem: (k, v) => m.set(k, String(v)), removeItem: (k) => m.delete(k) };
}

export function fakeNative({ takenPorts = new Set() } = {}) {
  const listeners = { open: new Set(), message: new Set(), close: new Set() };
  const emit = (ev, e) => listeners[ev].forEach((fn) => fn(e));
  const fingerprint = toBase64Url(randomBytes(32));
  const n = {
    wire: [], running: false, starts: [], awakeNow: false, conns: new Map(), nextId: 1, hosts: ['192.168.1.20'], port: 0,
    async start({ port = 0, awake = true } = {}) {
      n.starts.push({ port, awake });
      if (takenPorts.has(port)) throw Object.assign(new Error('in use'), { code: 'failed' });
      n.running = true;
      n.awakeNow = awake;
      n.port = port || 40000 + n.starts.length;
      return { hosts: n.hosts, port: n.port, fingerprint };
    },
    async awake(on) { n.awakeNow = on; },
    async send(id, text) {
      const c = n.conns.get(id);
      if (!c) return false;
      n.wire.push(text);
      setImmediate(() => c.toComputer(JSON.parse(text)));
      await tick();   // like the native bridge: never in one go
      return true;
    },
    async disconnect(id) {
      const c = n.conns.get(id);
      if (!c) return;
      n.conns.delete(id);
      setImmediate(() => { c.closedByPhone(); emit('close', { id, code: 1000 }); });
    },
    async stop() { n.running = false; n.awakeNow = false; for (const id of [...n.conns.keys()]) await n.disconnect(id); },
    on(ev, fn) { listeners[ev].add(fn); return () => listeners[ev].delete(fn); },
    connect() {
      if (!n.running) throw Object.assign(new Error('unreachable'), { code: 'unreachable' });
      const id = `c${n.nextId++}`;
      const t = { onMsg: () => {}, onCls: () => {}, closed: false };
      n.conns.set(id, {
        toComputer: (m) => !t.closed && t.onMsg(m),
        closedByPhone: () => { if (!t.closed) { t.closed = true; t.onCls(); } },
      });
      emit('open', { id });
      return {
        id,
        get closed() { return t.closed; },
        send(m) {
          if (t.closed) throw new Error('closed');
          const text = JSON.stringify(m);
          n.wire.push(text);
          setImmediate(() => n.conns.has(id) && emit('message', { id, data: text }));
        },
        close() { if (t.closed) return; t.closed = true; n.conns.delete(id); setImmediate(() => emit('close', { id, code: 1000 })); },
        onMessage(cb) { t.onMsg = cb; },
        onClose(cb) { t.onCls = cb; },
      };
    },
  };
  return n;
}

export function rider() {
  const secret = generateSecretKey();
  return {
    secret,
    pubkey: getPublicKey(secret),
    forms: [bytesToHex(secret), toBase64Url(secret), Buffer.from(secret).toString('base64'), nip19.nsecEncode(secret)],
  };
}

export function makePhone({ source, who = rider(), writes, native = fakeNative(), storage = memoryStorage(), ...opts }) {
  const statuses = [];
  const grants = createPhoneGrantStore(storage);
  const current = { pubkey: who.pubkey };
  let port = 0;
  const host = createPhoneHost({
    link: native, riderPubkey: () => current.pubkey, source, grants, writes,
    port: { get: () => port, set: (p) => { port = p; } }, onStatus: (s) => statuses.push(s), ...opts,
  });
  return { who, current, native, storage, grants, host, statuses, get port() { return port; }, set port(p) { port = p; } };
}

export function makeComputer() {
  const storage = memoryStorage();
  const statuses = [];
  return {
    storage, statuses,
    deviceKeys: createDeviceKeyStore(storage),
    phones: createPairedPhoneStore(storage),
    replica: createReplicaStore({ kv: memoryKeyValue() }),
    status: (s) => statuses.push(s),
  };
}

/** the code, Allow, and one copy; the computer hangs up as its screen does */
export async function pair(phone, computer, { scopes, hangUp = true } = {}) {
  const uri = await phone.host.start();
  assert.ok(uri, JSON.stringify(phone.statuses.at(-1)));
  const from = phone.statuses.length;
  const paired = pairWithPhone({
    uri, deviceKeys: computer.deviceKeys, deviceName: 'DAFT.fit on Linux', transport: phone.native.connect(),
    phones: computer.phones, replica: computer.replica, onStatus: computer.status,
  });
  paired.catch(() => {});
  await until(() => phone.statuses.slice(from).some((s) => s.state === 'confirm'), 'the phone asks');
  await phone.host.allow();
  const { grant, sync } = await paired;
  await until(() => computer.statuses.some((s) => s.state === 'synced' && !s.more), 'the first copy');
  if (hangUp) {
    sync.stop();
    await until(() => phone.statuses.slice(from).some((s) => s.state === 'done'), 'the phone is done');
  }
  if (scopes) await phone.host.setScopes(grant.id, scopes);
  return { grant, sync };
}

/** again, without a code */
export function signIn(phone, computer, options = {}) {
  return signInToPhone({
    rider: phone.who.pubkey, deviceKeys: computer.deviceKeys, transport: phone.native.connect(),
    phones: computer.phones, replica: computer.replica, onStatus: computer.status, ...options,
  });
}
