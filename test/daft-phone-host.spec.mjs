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
import { createBlobAssembler, sha256Hex } from '../src/daft-protocol/blob-sync.js';
import { PAIRING_V2_MAX_FRAME_BYTES } from '../src/daft-protocol/pairing-v2.js';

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
function fakeNative({ startError = null, fingerprint = null } = {}) {
  const listeners = { open: new Set(), message: new Set(), close: new Set() };
  const emit = (ev, e) => listeners[ev].forEach((fn) => fn(e));
  const n = {
    wire: [], running: false, starts: 0, stops: 0, conns: new Map(), nextId: 1,
    async start() {
      n.starts++;
      if (startError) throw Object.assign(new Error(startError), { code: startError });
      n.running = true;
      return { hosts: ['192.168.1.20'], port: 48731, fingerprint: fingerprint ?? toBase64Url(randomBytes(32)) };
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
async function setup({ approve = true, data = phoneData(), hostOpts = {}, computerNow, computer = null, native = fakeNative() } = {}) {
  const statuses = [];
  const host = createPhoneHost({ link: native, riderPubkey: () => riderPubkey, source: data, onStatus: (s) => statuses.push(s), ...hostOpts });
  const uri = await host.start();
  assert.ok(uri, JSON.stringify(statuses));
  const storage = memoryStorage();
  const kv = memoryKeyValue();
  const c = computer ? Object.assign(computer, { statuses: [] }) : {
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
async function allowedChannel({ data = phoneData(), hostOpts = {} } = {}) {
  const native = fakeNative();
  const statuses = [];
  const host = createPhoneHost({ link: native, riderPubkey: () => riderPubkey, source: data, onStatus: (x) => statuses.push(x), ...hostOpts });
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

test('phone data: its own timestamps; unchanged records keep theirs; removed records become tombstones once', async () => {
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
  // a ride deleted on the phone (history.deleteRide removes it outright): a tombstone, stamped once
  list = [{ id: 'b', start: 2, name: 'renamed' }];
  clock = 900;
  const third = await src.collect(['rides']);
  assert.deepEqual(third.data.rides.tombstones, [{ id: 'a', deletedAt: 900 }]);
  assert.equal(third.cursor, 900);
  clock = 2000;
  const fourth = await src.collect(['rides']);
  assert.deepEqual(fourth.data.rides.tombstones, [{ id: 'a', deletedAt: 900 }], 'the same time every time');
  assert.equal(fourth.cursor, 900, 'nothing changed: the cursor stays');
  // a computer that synced before the deletion hears of it once; one past it, never again
  const ask = (since) => buildPhoneMessages({ rider: riderPubkey, since, collections: ['rides'], data: fourth.data, cursor: fourth.cursor })
    .messages.flatMap((m) => m.collections.rides?.tombstones ?? []);
  assert.deepEqual(ask(second.cursor), [{ id: 'a', deletedAt: 900 }]);
  assert.deepEqual(ask(900), []);
  // the profile is never deleted; never-stamped ids never become tombstones
  // everything gone at once: believed only when the next run of the app sees it too
  list = [];
  const doubt = await src.collect(['rides', 'profile']);
  assert.deepEqual(doubt.data.rides.tombstones.map((t) => t.id), ['a']);
  const nextRun = createPhoneDataSource({ rider: () => riderPubkey, kv, now: () => clock, run: 'next',
    read: { rides: async () => list, workouts: async () => [], plan: async () => [], ratings: async () => [], profile: async () => ({}) } });
  const fifth = await nextRun.collect(['rides', 'profile']);
  assert.deepEqual(fifth.data.rides.tombstones.map((t) => t.id).sort(), ['a', 'b']);
  assert.deepEqual(fifth.data.profile.tombstones, []);
});

test('deletions reach a paired computer: rides, workouts, ratings removed on the phone', async () => {
  let list = [...rides];
  let workouts = [{ id: 'w1', name: 'Over-unders' }, { id: 'w2', name: 'Sweet spot' }];
  let ratings = [{ id: 'r1', rpe: 6 }, { id: 'r2', rpe: 4 }];
  const data = phoneData({ rides: async () => list, workouts: async () => workouts, ratings: async () => ratings });
  const first = await setup({ data });
  await first.paired;
  await until(() => first.c.statuses.some((x) => x.state === 'synced' && !x.more), 'first copy');
  const view = first.c.replica.view;
  assert.ok(await view.get(riderPubkey, 'rides', 'r2'));
  (await first.paired).sync.stop();
  await until(() => first.statuses.some((x) => x.state === 'done'), 'first done');

  list = list.filter((r) => r.id !== 'r2');   // deleteRide('r2'): the ride and its rating
  ratings = ratings.filter((r) => r.id !== 'r2');
  workouts = workouts.filter((w) => w.id !== 'w2');
  const second = await setup({ data, computer: first.c });
  await second.paired;
  await until(() => second.c.statuses.some((x) => x.state === 'synced' && !x.more), 'second copy');
  assert.equal(await view.isDeleted(riderPubkey, 'rides', 'r2'), true);
  assert.equal(await view.get(riderPubkey, 'rides', 'r2'), null);
  assert.equal(await view.isDeleted(riderPubkey, 'ratings', 'r2'), true);
  assert.equal(await view.isDeleted(riderPubkey, 'workouts', 'w2'), true);
  assert.ok(await view.get(riderPubkey, 'rides', 'r1'), 'the rest stays');
  assert.equal(await view.isDeleted(riderPubkey, 'rides', 'r1'), false);
  await second.host.cancel();
});

test('profile: FTP, weight and threshold heart rate (lthr), nothing else', async () => {
  const src = (profile) => createPhoneDataSource({ rider: () => riderPubkey, kv: memoryKeyValue(),
    read: { rides: async () => [], workouts: async () => [], plan: async () => [], ratings: async () => [], profile: async () => profile } });
  const self = async (profile) => (await src(profile).collect(['profile'])).data.profile.records[0].data;
  assert.deepEqual(await self({ ftp: 260, weight: 71, lthr: { cycling: 168, running: 175, runningPace: 270 }, zones: [1, 2] }),
    { ftp: 260, weight: 71, lthr: { cycling: 168, running: 175 } });
  assert.deepEqual(await self({ ftp: 260, lthr: { cycling: null, running: 999 } }), { ftp: 260 }, 'unset or out-of-range thresholds are left out');
  assert.deepEqual(await self({ lthr: { cycling: 167.6 } }), { lthr: { cycling: 168 } });
});

test('one record over the 4 MiB limit is skipped and counted; the rest of the copy finishes', async () => {
  const huge = { id: 'huge', start: 3, track: 'x'.repeat(SYNC_MAX_MESSAGE_BYTES + 1) };
  const s = await setup({ data: phoneData({ rides: async () => [...rides, huge] }) });
  await s.paired;
  await until(() => s.c.statuses.some((x) => x.state === 'synced' && !x.more), 'the copy finishes');
  const got = (await s.c.replica.view.list(riderPubkey, 'rides')).map((r) => r.id).sort();
  assert.deepEqual(got, ['r1', 'r2']);
  const sent = s.statuses.find((x) => x.state === 'sent');
  assert.equal(sent.skipped, 1);
  assert.ok(s.native.wire.every((f) => Buffer.byteLength(f) <= 4 * 1024 * 1024), 'no frame over the cap');
  (await s.paired).sync.stop();
  await until(() => s.statuses.some((x) => x.state === 'done'), 'done');
  assert.equal(s.native.running, false);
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

test('audit: no pairing or sync module can read the rider\'s secret; the v1 key-copying flow is gone', async () => {
  const { readFileSync, existsSync } = await import('node:fs');
  const root = new URL('../', import.meta.url);
  const wirePaths = [
    'src/daft-protocol/pairing-v2.ts', 'src/daft-protocol/device-sync.ts',
    'src/daft-backend/phone-host.js', 'src/daft-backend/phone-data.js', 'src/daft-backend/phone-link.js',
    'src/platform/android/phone-link.js', 'src/views/computer-connect.js', 'src/views/phone-connect.js', 'src/views/phone-requests.js',
    'electron/pairing-transport.cjs',
  ];
  // the rider's secret is reached only through these (backend.js identity manager)
  const secretApis = /\b(ensureIdentity|getIdentity|exportBackup|setSecretKey|importBackup|nsecEncode|secretKeyHex)\b/;
  for (const p of wirePaths) {
    const src = readFileSync(new URL(p, root), 'utf8');
    assert.doesNotMatch(src, secretApis, p);
  }
  for (const p of ['src/daft-backend/pairing.js', 'src/daft-protocol/pairing.ts']) assert.equal(existsSync(new URL(p, root)), false, p);
  // the computer side reads only its own device key, never the rider identity
  const computer = readFileSync(new URL('src/daft-backend/device-sync.js', root), 'utf8');
  assert.doesNotMatch(computer, /\b(ensureIdentity|getIdentity|exportBackup|daftBackend)\b|nostr:identity\.v1/);
});

// ---------- Phase 4 Batch 2: ride files (.fit) ----------

const fileOf = (n, seed = 7) => Uint8Array.from({ length: n }, (_, i) => (i * 31 + seed) & 0xff);
/** the phone's data with ride files, as history.rideFile gives them (a DataView) */
function withFiles(files, overrides = {}) {
  return phoneData({
    rideFile: async (id) => (files[id] ? { view: new DataView(files[id].buffer, files[id].byteOffset, files[id].byteLength) } : { reason: 'not-on-device', message: 'not here' }),
    ...overrides,
  });
}
/** sends a request, opens what comes back until the answer is complete */
async function askFile(a, req) {
  a.conn.send(a.channel.seal(req));
  const out = [];
  await until(() => {
    while (a.got.length) out.push(a.channel.open(a.got.shift()));
    return out.some((m) => ['blob-end', 'blob-error', 'error'].includes(m.type));
  }, 'the file answer');
  return out;
}

test('blob-req: the phone streams a ride file in chunks, then blob-end; it arrives whole and checked', async () => {
  const r1 = fileOf(2500);
  const copy = r1.slice();
  const a = await allowedChannel({ data: withFiles({ r1 }), hostOpts: { fileChunkBytes: 1000 } });
  const msgs = await askFile(a, { type: 'blob-req', ride: 'r1' });
  assert.deepEqual(msgs.map((m) => m.type), ['blob-chunk', 'blob-chunk', 'blob-chunk', 'blob-end']);
  const asm = createBlobAssembler({ ride: 'r1', sha256: sha256Hex(r1) });
  let out;
  for (const m of msgs) out = asm.accept(m);
  assert.equal(out.done, true);
  assert.deepEqual(out.bytes, r1);
  assert.deepEqual(r1, copy, 'the phone\'s file is not changed');
  for (const text of a.native.wire) assert.ok(text.length <= PAIRING_V2_MAX_FRAME_BYTES, 'every frame within the limit');

  // the connection stays open: another file, then the rider's data, on the same channel
  const again = await askFile(a, { type: 'blob-req', ride: 'r1', sha256: sha256Hex(r1) });
  assert.equal(again.at(-1).type, 'blob-end');
  a.conn.send(a.channel.seal({ type: 'req', since: 0, collections: ['rides'] }));
  await until(() => a.got.length, 'data answer');
  assert.equal(a.channel.open(a.got.shift()).type, 'snapshot');
  assert.equal(a.native.running, true);
});

test('blob-req: no file, a deleted ride, a different file or one over the cap get a typed blob-error; the connection stays', async () => {
  const r1 = fileOf(3000), r2 = fileOf(100, 9);
  // r2's file is still in the store, but the ride was deleted on the phone
  const data = withFiles({ r1, r2 }, { rides: async () => [rides[0]] });
  const a = await allowedChannel({ data, hostOpts: { fileMaxBytes: 2000 } });
  const answer = async (req) => (await askFile(a, req)).at(-1);
  assert.deepEqual(await answer({ type: 'blob-req', ride: 'nope' }), { type: 'blob-error', ride: 'nope', code: 'not-found' });
  assert.deepEqual(await answer({ type: 'blob-req', ride: 'r2' }), { type: 'blob-error', ride: 'r2', code: 'not-found' });
  assert.deepEqual(await answer({ type: 'blob-req', ride: 'r1' }), { type: 'blob-error', ride: 'r1', code: 'too-large' });
  assert.equal(a.native.running, true);

  // asked by hash: the phone's file for this ride is a different one now
  const d = await allowedChannel({ data: withFiles({ r1: fileOf(100) }) });
  assert.deepEqual((await askFile(d, { type: 'blob-req', ride: 'r1', sha256: sha256Hex(fileOf(5)) })).at(-1), { type: 'blob-error', ride: 'r1', code: 'not-found' });

  // a ride on the phone whose file isn't (never recorded here, or a source without files)
  const b = await allowedChannel({ data: withFiles({}) });
  assert.equal((await askFile(b, { type: 'blob-req', ride: 'r2' })).at(-1).code, 'not-found');
  const c = await allowedChannel();
  assert.equal((await askFile(c, { type: 'blob-req', ride: 'r1' })).at(-1).code, 'not-found');
});

test('blob-req: a reading failure on the phone is not-found for the computer, not a crash', async () => {
  const a = await allowedChannel({ data: withFiles({}, { rideFile: async () => { throw new Error('disk'); } }) });
  assert.equal((await askFile(a, { type: 'blob-req', ride: 'r1' })).at(-1).code, 'not-found');
  assert.equal(a.native.running, true);
});

test('blob requests that are malformed, write anything or carry a key end the connection', async () => {
  const cases = [
    [{ type: 'blob-req', ride: '' }, 'bad-message'],
    [{ type: 'blob-req', ride: 'r1', sha256: 'not-a-hash' }, 'bad-message'],
    [{ type: 'blob-req', ride: nip19.nsecEncode(riderSecret) }, 'not-allowed'],
    [{ type: 'blob-req', ride: 'r1', secretKey: 'x' }, 'not-allowed'],
    [{ type: 'blob-put', ride: 'r1', data: 'AAAA' }, 'not-allowed'],
    [{ type: 'blob-delete', ride: 'r1' }, 'not-allowed'],
  ];
  for (const [req, code] of cases) {
    const a = await allowedChannel({ data: withFiles({ r1: fileOf(10) }) });
    const out = await askFile(a, req);
    assert.deepEqual(out, [{ type: 'error', code }], JSON.stringify(req));
    await until(() => a.native.running === false, 'stopped');
  }
});

test('ride files never carry the rider\'s key', async () => {
  const a = await allowedChannel({ data: withFiles({ r1: fileOf(5000) }), hostOpts: { fileChunkBytes: 512 } });
  await askFile(a, { type: 'blob-req', ride: 'r1' });
  const wire = a.native.wire.join('\n');
  for (const form of SECRET_FORMS) assert.equal(wire.includes(form), false);
});

// ---------- Phase 4 Batch 3: the computer fetches and keeps ride files ----------

test('end to end: pair, copy the data, fetch the ride files; checked, kept read-only, deletions honoured', async () => {
  const r1 = fileOf(2500);
  const r2 = fileOf(700, 3);
  let list = rides;
  const s = await setup({
    data: withFiles({ r1, r2 }, { rides: async () => list }),
    hostOpts: { fileChunkBytes: 1000, fileMaxBytes: 2000 },
  });
  const { sync } = await s.paired;
  await until(() => s.c.statuses.some((x) => x.state === 'synced' && !x.more), 'the data copy');

  // r1 is over this phone's cap; r2 comes whole
  const out = await sync.fetchMissingFiles();
  assert.deepEqual(out, { fetched: ['r2'], failed: [{ ride: 'r1', code: 'too-large' }] });
  const kept = await s.c.replica.view.rideFile(riderPubkey, 'r2');
  assert.deepEqual(kept.bytes, r2);
  assert.equal(kept.sha256, sha256Hex(r2));
  assert.equal(await s.c.replica.view.rideFileStatus(riderPubkey, 'r1'), 'missing');
  for (const text of s.native.wire) assert.ok(text.length <= PAIRING_V2_MAX_FRAME_BYTES);
  for (const form of SECRET_FORMS) assert.equal(s.native.wire.join('\n').includes(form), false);

  // the rider deletes r2 on the phone; the next copy carries the tombstone and the file goes
  list = rides.filter((r) => r.id !== 'r2');
  sync.request(['rides']);
  await until(() => s.c.statuses.filter((x) => x.state === 'synced' && !x.more).length >= 2, 'the second copy');
  await sync.settled();
  assert.equal(await s.c.replica.view.rideFileStatus(riderPubkey, 'r2'), 'deleted');
  assert.equal(await s.c.replica.view.rideFile(riderPubkey, 'r2'), null);
  await assert.rejects(sync.fetchFile('r2'), (e) => e.code === 'not-found');

  sync.stop();
  await until(() => s.native.running === false, 'the phone stops');
});

// --- pairing the same phone again: on from where the copy was ---

/** one pairing that copies everything there is, files too, then hangs up */
async function pairOnce(opts) {
  const s = await setup(opts);
  const { sync } = await s.paired;
  await until(() => s.c.statuses.some((x) => x.state === 'synced' && !x.more), 'the data copy');
  await sync.settled();
  const files = await sync.fetchMissingFiles();
  sync.stop();
  await until(() => s.statuses.some((x) => x.state === 'done'), 'the phone stops');
  const asked = s.c.statuses.find((x) => x.state === 'syncing').since;
  return { ...s, sent: s.statuses.find((x) => x.state === 'sent').summary, asked, files };
}
const samePhone = () => { const fingerprint = toBase64Url(randomBytes(32)); return () => fakeNative({ fingerprint }); };
const ALL = { rides: 2, workouts: 1, plan: 1, ratings: 1, profile: 1 };

test('the same phone paired again goes on from its position: only what is new comes, deletions while unpaired too, no file twice', async () => {
  const phone = samePhone();
  let list = [...rides];
  const files = { r1: fileOf(900), r2: fileOf(800, 3), r3: fileOf(700, 5) };
  const data = withFiles(files, { rides: async () => list });
  const first = await pairOnce({ data, native: phone() });
  assert.deepEqual(first.sent, ALL);
  assert.equal(first.asked, 0);
  assert.deepEqual(first.files.fetched.sort(), ['r1', 'r2']);
  const kept = first.c.phones.get(riderPubkey);
  assert.ok(kept.cursor > 0);
  assert.match(kept.epoch, /^[0-9a-f]{32}$/);

  // unpaired: a new ride, one deleted
  list = [...rides.filter((r) => r.id !== 'r2'), { id: 'r3', start: 3000, name: 'Hills', tss: 70 }];
  const second = await pairOnce({ data, native: phone(), computer: first.c });
  assert.equal(second.asked, kept.cursor, 'asked from the kept position');
  assert.deepEqual(second.sent, { rides: 1 }, 'only the new ride');
  const view = first.c.replica.view;
  assert.equal(await view.isDeleted(riderPubkey, 'rides', 'r2'), true, 'the deletion arrived');
  assert.equal(await view.rideFileStatus(riderPubkey, 'r2'), 'deleted');
  assert.ok(await view.get(riderPubkey, 'rides', 'r3'));
  assert.ok(await view.get(riderPubkey, 'workouts', 'w1'), 'the rest of the copy stays');
  assert.deepEqual(second.files.fetched, ['r3'], 'r1 is here already');
  assert.equal(first.c.phones.get(riderPubkey).epoch, kept.epoch);
});

test('another phone for the same rider, a phone whose data was reset, or a revoked copy: everything again', async () => {
  const phone = samePhone();
  const data = phoneData();
  const first = await pairOnce({ data, native: phone() });
  const { epoch } = first.c.phones.get(riderPubkey);

  // another phone: another certificate
  const other = await pairOnce({ data, native: fakeNative(), computer: first.c });
  assert.equal(other.asked, 0);
  assert.deepEqual(other.sent, ALL);

  // the same phone again, then its app's data cleared: its stamps start over, with lower times
  await pairOnce({ data, native: phone(), computer: first.c });
  const reset = phoneData();
  const again = await pairOnce({ data: reset, native: phone(), computer: first.c });
  assert.ok(again.asked > 0, 'the computer asked from its position');
  assert.deepEqual(again.sent, ALL, 'the phone answered with everything');
  assert.notEqual(first.c.phones.get(riderPubkey).epoch, epoch, 'the new epoch is kept');

  // revoked: the copy was wiped, so was its position
  first.c.phones.update(riderPubkey, { revokedAt: Date.now(), cursor: 0, epoch: null });
  await first.c.replica.forget(riderPubkey);
  const revoked = await pairOnce({ data: reset, native: phone(), computer: first.c });
  assert.equal(revoked.asked, 0);
  assert.deepEqual(revoked.sent, ALL);
});

test('a revoked record never resumes, even with a position left; an epoch that is not 16 bytes of hex is refused', async () => {
  const phone = samePhone();
  const data = phoneData();
  const first = await pairOnce({ data, native: phone() });
  first.c.phones.update(riderPubkey, { revokedAt: Date.now() });
  const second = await pairOnce({ data, native: phone(), computer: first.c });
  assert.equal(second.asked, 0);
  assert.deepEqual(second.sent, ALL);
  assert.equal(first.c.phones.get(riderPubkey).revokedAt, undefined);

  const { data: d, cursor, epoch } = await data.collect(['rides']);
  const same = buildPhoneMessages({ rider: riderPubkey, since: cursor, collections: ['rides'], data: d, cursor, epoch });
  assert.equal(validatePhoneMessage(same.messages[0], { rider: riderPubkey }).epoch, epoch);
  assert.throws(() => validatePhoneMessage({ ...same.messages[0], epoch: 'nope' }, { rider: riderPubkey }), /Bad epoch/);
});
