// Phase 3 Batch 3: the phone's side of pairing v2 and the read-only sync,
// against the real computer side (pairWithPhone), over a fake native link
// that behaves like PhoneLinkPlugin: text frames, one computer at a time.
import test from 'node:test';
import assert from 'node:assert/strict';
import { generateSecretKey, getPublicKey } from 'nostr-tools/pure';
import { bytesToHex } from 'nostr-tools/utils';
import * as nip19 from 'nostr-tools/nip19';
import { randomBytes } from '@noble/hashes/utils.js';
import { createComputerPairing, toBase64Url } from '../src/daft-protocol/pairing-v2.js';
import { buildPhoneMessages, validatePhoneMessage, SYNC_MAX_MESSAGE_BYTES } from '../src/daft-protocol/device-sync.js';
import { createDeviceKeyStore, createPairedPhoneStore, createReplicaStore, memoryKeyValue, pairWithPhone } from '../src/daft-backend/device-sync.js';
import { createPhoneHost } from '../src/daft-backend/phone-host.js';
import { createPhoneDataSource } from '../src/daft-backend/phone-data.js';
import { createDaftIdentityManager } from '../src/daft-backend/backend.js';

const riderSecret = generateSecretKey();
const riderPubkey = getPublicKey(riderSecret);
const SECRET_FORMS = [bytesToHex(riderSecret), toBase64Url(riderSecret), Buffer.from(riderSecret).toString('base64'), nip19.nsecEncode(riderSecret)];
const tick = () => new Promise((r) => setImmediate(r));
async function until(cond, label = 'condition') {
  for (let i = 0; i < 400; i++) { if (cond()) return; await tick(); }
  assert.fail(`timed out waiting for ${label}`);
}
function memoryStorage() {
  const m = new Map();
  return { getItem: (k) => (m.has(k) ? m.get(k) : null), setItem: (k, v) => m.set(k, String(v)), removeItem: (k) => m.delete(k) };
}

/** the native plugin, in memory: what crosses is text, as on the wire */
function fakeNative({ startError = null } = {}) {
  const listeners = { open: new Set(), message: new Set(), close: new Set() };
  const emit = (ev, e) => listeners[ev].forEach((fn) => fn(e));
  const n = {
    wire: [], running: false, starts: 0, stops: 0, conns: new Map(), nextId: 1,
    async start() {
      n.starts++;
      if (startError) throw Object.assign(new Error(startError), { code: startError });
      n.running = true;
      return { hosts: ['192.168.1.20'], port: 48731, fingerprint: toBase64Url(randomBytes(32)) };
    },
    async send(id, text) {
      const c = n.conns.get(id);
      if (!c) return false;
      n.wire.push(text);
      setImmediate(() => c.toComputer(JSON.parse(text)));
      return true;
    },
    async disconnect(id) { const c = n.conns.get(id); if (c) { n.conns.delete(id); setImmediate(() => c.closedByPhone()); } },
    async stop() { n.stops++; n.running = false; for (const id of [...n.conns.keys()]) await n.disconnect(id); },
    on(ev, fn) { listeners[ev].add(fn); return () => listeners[ev].delete(fn); },
    /** a computer connects: returns the transport pairWithPhone uses */
    connect() {
      assert.ok(n.running, 'server is running');
      const id = `c${n.nextId++}`;
      const t = { onMsg: () => {}, onCls: () => {}, closed: false };
      n.conns.set(id, {
        toComputer: (m) => !t.closed && t.onMsg(m),
        closedByPhone: () => { if (!t.closed) { t.closed = true; t.onCls(); } },
      });
      emit('open', { id });
      return {
        id,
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

const rides = [
  { id: 'r1', start: 1000, name: 'Tuesday', tss: 62, dirty: true },
  { id: 'r2', start: 2000, name: 'Sweet spot', tss: 80 },
];
function phoneData(overrides = {}) {
  const read = {
    rides: async () => rides,
    workouts: async () => [{ id: 'w1', name: 'Over-unders' }],
    plan: async () => [{ id: 'p1', day: '2026-12-07', workout: 'w1', updatedAt: 5 }, { id: 'p2', day: '2026-12-01', deleted: true }],
    ratings: async () => [{ id: 'r1', rpe: 6, dirty: true }],
    profile: async () => ({ ftp: 260, weight: 71, secretKeyHex: bytesToHex(riderSecret) }),
    ...overrides,
  };
  let clock = 1_000_000;
  return createPhoneDataSource({ rider: () => riderPubkey, read, kv: memoryKeyValue(), now: () => clock++ });
}

/** phone host + a computer pairing with it; the rider's taps are the test's */
async function setup({ approve = true, data = phoneData(), hostOpts = {}, computerNow } = {}) {
  const native = fakeNative();
  const statuses = [];
  const host = createPhoneHost({ link: native, riderPubkey: () => riderPubkey, source: data, onStatus: (s) => statuses.push(s), ...hostOpts });
  const uri = await host.start();
  assert.ok(uri, JSON.stringify(statuses));
  const storage = memoryStorage();
  const kv = memoryKeyValue();
  const c = {
    deviceKeys: createDeviceKeyStore(storage), phones: createPairedPhoneStore(storage),
    replica: createReplicaStore({ kv }), statuses: [],
  };
  const transport = native.connect();
  const paired = pairWithPhone({
    uri, deviceKeys: c.deviceKeys, deviceName: 'daft.fit on Linux', transport,
    phones: c.phones, replica: c.replica, onStatus: (s) => c.statuses.push(s), now: computerNow,
  });
  paired.catch(() => {});
  await until(() => statuses.some((s) => s.state === 'confirm') || statuses.some((s) => s.state === 'failed') || c.statuses.some((s) => s.state === 'failed'), 'the phone asks');
  if (approve === true) await host.allow();
  else if (approve === false) await host.deny();
  return { native, host, statuses, c, paired, transport };
}

test('pair, compare the numbers, Allow: the computer gets the rider\'s data; the phone stops serving', async () => {
  const s = await setup();
  const confirm = s.statuses.find((x) => x.state === 'confirm');
  const shown = s.c.statuses.find((x) => x.state === 'confirm-code');
  assert.equal(confirm.code, shown.code, 'both screens show the same 6 digits');
  assert.match(confirm.code, /^\d{6}$/);
  assert.equal(confirm.deviceName, 'daft.fit on Linux');

  const { grant } = await s.paired;
  assert.equal(grant.scope, 'read');
  assert.equal(grant.rider, riderPubkey);
  await until(() => s.c.statuses.some((x) => x.state === 'synced'), 'synced');
  const rides = await s.c.replica.view.list(riderPubkey, 'rides');
  assert.deepEqual(rides.map((r) => r.id).sort(), ['r1', 'r2']);
  assert.equal(rides.find((r) => r.id === 'r1').data.dirty, undefined, 'device bookkeeping stays on the phone');
  assert.deepEqual((await s.c.replica.view.get(riderPubkey, 'profile', 'self')).data, { ftp: 260, weight: 71 });
  assert.equal(await s.c.replica.view.isDeleted(riderPubkey, 'plan', 'p2'), true, 'deleted plan entries arrive as deletions');
  assert.ok(await s.c.replica.view.get(riderPubkey, 'plan', 'p1'));
  assert.deepEqual((await s.c.replica.view.get(riderPubkey, 'ratings', 'r1')).data, { rpe: 6 });

  const sent = s.statuses.find((x) => x.state === 'sent');
  assert.deepEqual(sent.summary, { rides: 2, workouts: 1, plan: 1, ratings: 1, profile: 1 });

  // the computer's screen stops the sync: the phone hears close and stops
  const { sync } = await s.paired;
  sync.stop();
  await until(() => s.statuses.some((x) => x.state === 'done'), 'done');
  assert.equal(s.native.running, false, 'server stopped after one copy');
  assert.equal(s.host.running, false);
});

test('no root secret on the wire, in any form; the phone never reads it', async () => {
  const s = await setup({ data: phoneData({ workouts: async () => [{ id: 'w1', name: 'ok' }, { id: 'w2', note: nip19.nsecEncode(riderSecret) }, { id: 'w3', privateKey: 'x' }] }) });
  await s.paired;
  await until(() => s.c.statuses.some((x) => x.state === 'synced'), 'synced');
  const wire = s.native.wire.join('\n');
  for (const form of SECRET_FORMS) assert.ok(!wire.includes(form), 'secret on the wire');
  const workouts = await s.c.replica.view.list(riderPubkey, 'workouts');
  assert.deepEqual(workouts.map((w) => w.id), ['w1'], 'records that look like keys are left out');
  assert.equal((await s.c.replica.view.get(riderPubkey, 'profile', 'self')).data.secretKeyHex, undefined);
  await s.host.cancel();

  // the identity read the phone uses: the stored public key, never derived from the secret
  const storage = memoryStorage();
  const id = createDaftIdentityManager(storage);
  assert.equal(id.publicKey(), null);
  storage.setItem('daftfit:nostr:identity.v1', JSON.stringify({ secretKeyHex: 'not-a-key', pubkey: riderPubkey }));
  assert.equal(id.publicKey(), riderPubkey);
});

test('Don\'t allow: the computer hears not-allowed', async () => {
  const s = await setup({ approve: false });
  await assert.rejects(s.paired, (e) => e.code === 'not-allowed');
  assert.ok(s.statuses.some((x) => x.state === 'denied'));
  assert.equal(s.native.running, false);
});

test('expired: a code past its time is refused, and the phone stops serving', async () => {
  let t = Math.floor(Date.now() / 1000);
  const s = await setup({ approve: null, hostOpts: { now: () => t, ttlSeconds: 60 }, computerNow: t });
  // the first computer is waiting; time runs out before a second hello arrives
  t += 61;
  const late = s.native.connect();
  const errors = [];
  late.onMessage((m) => errors.push(m));
  late.onClose(() => {});
  const pairing = createComputerPairing({ uri: s.statuses.find((x) => x.state === 'showing').uri, deviceSecretKey: generateSecretKey(), deviceName: 'Other', now: t - 61 });
  late.send(pairing.hello);
  await until(() => errors.length, 'refusal');
  assert.equal(errors[0].code, 'used', 'one computer at a time: the code is taken');
  await s.host.cancel();
  await assert.rejects(s.paired);
});

test('expired: hello after the code ran out', async () => {
  let t = Math.floor(Date.now() / 1000);
  const native = fakeNative();
  const statuses = [];
  const host = createPhoneHost({ link: native, riderPubkey: () => riderPubkey, source: phoneData(), onStatus: (x) => statuses.push(x), now: () => t, ttlSeconds: 60 });
  const uri = await host.start();
  const conn = native.connect();
  const got = [];
  conn.onMessage((m) => got.push(m));
  conn.onClose(() => {});
  const pairing = createComputerPairing({ uri, deviceSecretKey: generateSecretKey(), deviceName: 'Laptop', now: t });
  t += 61;
  conn.send(pairing.hello);
  await until(() => got.length, 'refusal');
  assert.deepEqual(got[0], { type: 'error', code: 'expired' });
  await until(() => statuses.some((x) => x.state === 'failed' && x.code === 'expired'), 'failed expired');
  assert.equal(native.running, false);
});

test('used: after Allow, the same code can\'t pair another computer', async () => {
  const s = await setup();
  await s.paired;
  const again = createComputerPairing({ uri: s.statuses.find((x) => x.state === 'showing').uri, deviceSecretKey: generateSecretKey(), deviceName: 'Other', now: Math.floor(Date.now() / 1000) });
  const other = s.native.connect();
  const got = [];
  other.onMessage((m) => got.push(m));
  other.onClose(() => {});
  other.send(again.hello);
  await until(() => got.length, 'refusal');
  assert.deepEqual(got[0], { type: 'error', code: 'used' });
  await s.host.cancel();
});

test('proof-rejected: a hello that doesn\'t prove the code is refused; the rider is never asked', async () => {
  const native = fakeNative();
  const statuses = [];
  const host = createPhoneHost({ link: native, riderPubkey: () => riderPubkey, source: phoneData(), onStatus: (x) => statuses.push(x) });
  const uri = await host.start();
  const conn = native.connect();
  const got = [];
  conn.onMessage((m) => got.push(m));
  conn.onClose(() => {});
  const p = createComputerPairing({ uri, deviceSecretKey: generateSecretKey(), deviceName: 'Laptop' });
  const forged = { ...p.hello, mac: p.hello.mac.replace(/^./, (c) => (c === '0' ? '1' : '0')) };
  conn.send(forged);
  await until(() => got.length, 'refusal');
  assert.deepEqual(got[0], { type: 'error', code: 'proof-rejected' });
  assert.ok(!statuses.some((x) => x.state === 'confirm'));
  assert.equal(native.running, true, 'one bad try: the code still works');
  await host.cancel();
  assert.equal(native.running, false);
});

/** after Allow, frames the computer sends on its own channel */
async function allowedChannel() {
  const native = fakeNative();
  const statuses = [];
  const host = createPhoneHost({ link: native, riderPubkey: () => riderPubkey, source: phoneData(), onStatus: (x) => statuses.push(x) });
  const uri = await host.start();
  const conn = native.connect();
  const got = [];
  let closed = false;
  conn.onMessage((m) => got.push(m));
  conn.onClose(() => { closed = true; });
  const p = createComputerPairing({ uri, deviceSecretKey: generateSecretKey(), deviceName: 'Laptop' });
  conn.send(p.hello);
  await until(() => statuses.some((x) => x.state === 'confirm'), 'confirm');
  await host.allow();
  await until(() => got.length, 'approval');
  const { channel } = p.acceptApproval(got.shift());
  return { native, statuses, conn, got, channel, isClosed: () => closed };
}

test('tampered: a changed frame ends the connection; nothing is sent', async () => {
  const a = await allowedChannel();
  const f = a.channel.seal({ type: 'req', since: 0, collections: ['rides'] });
  const flipped = { ...f, ct: (f.ct[0] === 'A' ? 'B' : 'A') + f.ct.slice(1) };
  a.conn.send(flipped);
  await until(() => a.native.running === false, 'stopped');
  assert.equal(a.got.length, 0, 'no data after a tampered frame');
});

test('out-of-order: a replayed request ends the connection', async () => {
  const a = await allowedChannel();
  const f = a.channel.seal({ type: 'req', since: 0, collections: ['rides'] });
  a.conn.send(f);
  await until(() => a.got.length === 1, 'answer');
  a.conn.send(f);   // the same frame again
  await until(() => a.native.running === false, 'stopped');
  assert.equal(a.got.length, 1, 'nothing more after the replay');
});

test('not-allowed: anything but a read request is refused, sealed, and the connection ends', async () => {
  for (const bad of [{ type: 'put', collection: 'rides', record: { id: 'x' } }, { type: 'publish', event: {} }, { type: 'delete', id: 'r1' }]) {
    const a = await allowedChannel();
    a.conn.send(a.channel.seal(bad));
    await until(() => a.got.length === 1, 'refusal');
    assert.deepEqual(a.channel.open(a.got[0]), { type: 'error', code: 'not-allowed' });
    await until(() => a.native.running === false, 'stopped');
  }
});

test('large answers come in parts within the limits; the computer adds them up', async () => {
  const many = Array.from({ length: 23 }, (_, i) => ({ id: `r${i}`, start: i, blob: 'x'.repeat(400) }));
  const s = await setup({ data: phoneData({ rides: async () => many }), hostOpts: { maxRecords: 5, maxBytes: 3000 } });
  await s.paired;
  await until(() => s.c.statuses.some((x) => x.state === 'synced' && !x.more), 'last part');
  const parts = s.c.statuses.filter((x) => x.state === 'synced');
  assert.ok(parts.length > 5, `${parts.length} parts`);
  assert.ok(parts.slice(0, -1).every((p) => p.more === true));
  assert.equal((await s.c.replica.view.list(riderPubkey, 'rides')).length, 23);
  const cursor = parts.at(-1).cursor;
  assert.equal(s.c.phones.get(riderPubkey).cursor, cursor);
  await s.host.cancel();
});

test('buildPhoneMessages: limits, cursors, only what changed since', () => {
  const data = { rides: { records: Array.from({ length: 12 }, (_, i) => ({ id: `r${i}`, updatedAt: 100 + i, data: { n: i } })), tombstones: [] },
    plan: { records: [], tombstones: [{ id: 'p9', deletedAt: 105 }] } };
  const { messages } = buildPhoneMessages({ rider: riderPubkey, since: 104, collections: ['rides', 'plan'], data, cursor: 111, maxRecords: 3 });
  const ids = messages.flatMap((m) => m.collections.rides?.records.map((r) => r.id) ?? []);
  assert.deepEqual(ids, ['r5', 'r6', 'r7', 'r8', 'r9', 'r10', 'r11']);
  assert.ok(messages.every((m) => Object.values(m.collections).reduce((n, b) => n + b.records.length + b.tombstones.length, 0) <= 3));
  assert.ok(messages.every((m) => m.type === 'changes'));
  assert.deepEqual(messages.map((m) => [m.cursor, m.more ?? false]), [...messages.slice(0, -1).map(() => [104, true]), [111, false]]);
  for (const m of messages) validatePhoneMessage(m, { rider: riderPubkey });
  assert.ok(messages.every((m) => new TextEncoder().encode(JSON.stringify(m)).length <= SYNC_MAX_MESSAGE_BYTES));
  // nothing new: one empty answer that still moves the cursor
  const none = buildPhoneMessages({ rider: riderPubkey, since: 200, collections: ['rides'], data, cursor: 200 });
  assert.deepEqual(none.messages, [{ type: 'changes', rider: riderPubkey, cursor: 200, collections: {} }]);
});

test('phone data: its own timestamps; unchanged records keep theirs; only plan deletions become tombstones', async () => {
  let list = [{ id: 'a', start: 1 }, { id: 'b', start: 2 }];
  let clock = 500;
  const kv = memoryKeyValue();
  const src = createPhoneDataSource({ rider: () => riderPubkey, kv, now: () => clock,
    read: { rides: async () => list, workouts: async () => [], plan: async () => [], ratings: async () => [], profile: async () => ({}) } });
  const first = await src.collect(['rides']);
  const at = Object.fromEntries(first.data.rides.records.map((r) => [r.id, r.updatedAt]));
  assert.ok(at.a !== at.b, 'two records never share a time');
  clock = 400;   // the clock went back: times still only go up
  list = [{ id: 'a', start: 1 }, { id: 'b', start: 2, name: 'renamed' }];
  const second = await src.collect(['rides']);
  const b2 = second.data.rides.records.find((r) => r.id === 'b').updatedAt;
  assert.equal(second.data.rides.records.find((r) => r.id === 'a').updatedAt, at.a);
  assert.ok(b2 > first.cursor && second.cursor === b2);
  list = [{ id: 'b', start: 2, name: 'renamed' }];
  const third = await src.collect(['rides']);
  assert.deepEqual(third.data.rides.tombstones, [], 'a ride removed on the phone: no tombstone (open item)');
});

test('start failures are plain codes: no network, permission, and the server is not left running', async () => {
  for (const code of ['no-network', 'local-network-denied', 'local-network-undeclared', 'boom']) {
    const native = fakeNative({ startError: code });
    const statuses = [];
    const host = createPhoneHost({ link: native, riderPubkey: () => riderPubkey, source: phoneData(), onStatus: (x) => statuses.push(x) });
    assert.equal(await host.start(), null);
    assert.deepEqual(statuses.at(-1), { state: 'failed', code: code === 'boom' ? 'unknown' : code });
    assert.equal(host.running, false);
  }
  const host = createPhoneHost({ link: fakeNative(), riderPubkey: () => null, source: phoneData(), onStatus: () => {} });
  assert.equal(await host.start(), null, 'no rider: nothing to serve');
});
