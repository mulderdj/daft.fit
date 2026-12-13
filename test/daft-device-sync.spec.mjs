import test from 'node:test';
import assert from 'node:assert/strict';
import 'fake-indexeddb/auto';
import { readFileSync } from 'node:fs';
import { generateSecretKey, getPublicKey } from 'nostr-tools/pure';
import { bytesToHex } from 'nostr-tools/utils';
import * as nip19 from 'nostr-tools/nip19';
import { randomBytes } from '@noble/hashes/utils.js';
import { createComputerPairing, createPhonePairing, encodePairingLinkV2, parsePairingLinkV2, toBase64Url } from '../src/daft-protocol/pairing-v2.js';
import { emptyCollection, mergeCollection, syncFailure, SYNC_COLLECTIONS } from '../src/daft-protocol/device-sync.js';
import {
  DEVICE_KEY,
  PHONES_KEY,
  createDeviceKeyStore,
  createPairedPhoneStore,
  createReplicaStore,
  idbKeyValue,
  memoryKeyValue,
  pairWithPhone,
} from '../src/daft-backend/device-sync.js';
import { createKeyVault } from '../src/storage/key-vault.js';

const NOW = Math.floor(Date.now() / 1000);
const riderSecret = generateSecretKey();
const riderPubkey = getPublicKey(riderSecret);
const SECRET_FORMS = [bytesToHex(riderSecret), toBase64Url(riderSecret), Buffer.from(riderSecret).toString('base64'), nip19.nsecEncode(riderSecret)];

const tick = () => new Promise((r) => setImmediate(r));
async function until(cond, label = 'condition') {
  for (let i = 0; i < 200; i++) { if (cond()) return; await tick(); }
  assert.fail(`timed out waiting for ${label}`);
}

function memoryStorage() {
  const m = new Map();
  return { getItem: (k) => (m.has(k) ? m.get(k) : null), setItem: (k, v) => m.set(k, String(v)), removeItem: (k) => m.delete(k), dump: () => [...m.entries()] };
}

/** two transport ends; everything crosses as JSON text and is recorded */
function wirePair() {
  const wire = [];
  const end = () => ({ onMsg: () => {}, onCls: () => {}, closed: false });
  const a = end(), b = end();
  const make = (self, other) => ({
    send(m) {
      if (self.closed) throw new Error('closed');
      const text = JSON.stringify(m);
      wire.push(text);
      setImmediate(() => !other.closed && other.onMsg(JSON.parse(text)));
    },
    close() {
      if (self.closed) return;
      self.closed = true;
      // like a WebSocket: what was sent before close still arrives, then the close
      setImmediate(() => { if (!other.closed) { other.closed = true; other.onCls(); } });
    },
    onMessage(cb) { self.onMsg = cb; },
    onClose(cb) { self.onCls = cb; },
  });
  return { computer: make(a, b), phone: make(b, a), wire };
}

const snapshot = (collections, cursor = 10) => ({ type: 'snapshot', rider: riderPubkey, cursor, collections });

/** the rider's phone: the real phone side of pairing v2, serving `responses` in turn */
function mockPhone(transport, { responses = [snapshot({ rides: { records: [{ id: 'r1', updatedAt: 100, data: { name: 'Tuesday', tss: 62 } }] } })], approve = true } = {}) {
  const pairing = createPhonePairing({ certificateFingerprint: randomBytes(32), hosts: ['192.168.1.20'], port: 48731, riderPubkey, now: NOW });
  const phone = { pairing, channel: null, requests: [], helloSeen: 0 };
  transport.onMessage((msg) => {
    if (msg.type === 'hello') {
      phone.helloSeen++;
      try {
        pairing.receiveHello(msg, NOW + 1);
        if (!approve) { pairing.deny(); transport.send({ type: 'error', code: 'not-allowed' }); return; }
        const { channel, frame } = pairing.approve(NOW + 2);
        phone.channel = channel;
        transport.send(frame);
      } catch (e) {
        transport.send({ type: 'error', code: e.code });
      }
      return;
    }
    const req = phone.channel.open(msg);
    phone.requests.push(req);
    if (req.type === 'req' && responses.length) transport.send(phone.channel.seal(responses.shift()));
  });
  phone.push = (m) => transport.send(phone.channel.seal(m));
  return phone;
}

function computerSide() {
  const storage = memoryStorage();
  const kv = memoryKeyValue();
  return {
    storage, kv,
    deviceKeys: createDeviceKeyStore(storage),
    phones: createPairedPhoneStore(storage),
    replica: createReplicaStore({ kv }),
    statuses: [],
  };
}

async function pairedSetup(phoneOpts) {
  const { computer, phone: phoneEnd, wire } = wirePair();
  const phone = mockPhone(phoneEnd, phoneOpts);
  const c = computerSide();
  const { grant, sync } = await pairWithPhone({
    uri: phone.pairing.uri, deviceKeys: c.deviceKeys, deviceName: 'Laptop', transport: computer,
    phones: c.phones, replica: c.replica, onStatus: (s) => c.statuses.push(s), now: NOW,
  });
  return { ...c, phone, grant, sync, wire, computer, wirePhone: phoneEnd };
}

test('pairs, then copies the rider\'s data read-only; the rider\'s secret is nowhere', async () => {
  const s = await pairedSetup();
  await until(() => s.statuses.some((x) => x.state === 'synced'), 'synced');
  assert.deepEqual(s.statuses.map((x) => x.state), ['confirm-code', 'paired', 'syncing', 'synced']);
  assert.match(s.statuses[0].code, /^\d{6}$/);
  assert.equal(s.grant.scope, 'read');
  assert.equal(s.grant.rider, riderPubkey);
  assert.equal(s.grant.device, s.deviceKeys.pubkey());
  assert.notEqual(s.grant.device, riderPubkey);

  assert.deepEqual((await s.replica.view.list(riderPubkey, 'rides')).map((r) => r.data.name), ['Tuesday']);
  const rec = s.phones.get(riderPubkey);
  assert.equal(rec.cursor, 10);
  assert.deepEqual(rec.pin.hosts, ['192.168.1.20']);
  assert.equal(rec.pin.fingerprint, toBase64Url(s.phone.pairing.link.fingerprint));
  assert.deepEqual(s.phone.requests, [{ type: 'req', since: 0, collections: Object.keys(SYNC_COLLECTIONS).filter((c) => c !== 'wellness') }]);

  const everything = JSON.stringify([s.wire, s.storage.dump(), await s.kv.get(`${riderPubkey}:rides`), s.statuses]);
  for (const form of SECRET_FORMS) assert.ok(!everything.includes(form), 'rider secret found');
});

test('the next request asks only for what changed since the last sync', async () => {
  const s = await pairedSetup({ responses: [snapshot({}, 10), { ...snapshot({ rides: { records: [{ id: 'r2', updatedAt: 5, data: {} }] } }, 11), type: 'changes' }] });
  await until(() => s.phones.get(riderPubkey).cursor === 10, 'first sync');
  s.sync.request(['rides']);
  await until(() => s.phones.get(riderPubkey).cursor === 11, 'second sync');
  assert.deepEqual(s.phone.requests[1], { type: 'req', since: 10, collections: ['rides'] });
});

test('read-only: the computer can\'t publish, edit or delete as the rider', async () => {
  const s = await pairedSetup();
  await until(() => s.statuses.some((x) => x.state === 'synced'));
  for (const msg of [{ type: 'event', kind: 1301 }, { type: 'put', collection: 'rides' }, { type: 'delete', id: 'r1' }, { type: 'grant' }, { type: 'blob-put', ride: 'r1', data: 'AAAA' }, { type: 'blob-delete', ride: 'r1' }, null]) {
    assert.throws(() => s.sync.send(msg), (e) => e.code === 'not-allowed', JSON.stringify(msg));
  }
  // reads only (ride files are written by the sync alone, through replica.putRideFile)
  assert.deepEqual(Object.keys(s.replica.view).sort(), ['deletedIds', 'get', 'isDeleted', 'list', 'rideFile', 'rideFileStatus']);
  assert.ok(Object.isFrozen(s.replica.view));
  assert.throws(() => s.phones.save({ ...s.phones.get(riderPubkey), scope: 'full' }), (e) => e.code === 'not-allowed');
  assert.throws(() => s.phones.update(riderPubkey, { secretKeyHex: bytesToHex(riderSecret) }), (e) => e.code === 'not-allowed');
  // the copy handed to app code is a copy
  const [r] = await s.replica.view.list(riderPubkey, 'rides');
  r.data.name = 'changed';
  assert.equal((await s.replica.view.get(riderPubkey, 'rides', 'r1')).data.name, 'Tuesday');
});

test('a phone that ever sent a key is refused, and nothing it sent is kept', async () => {
  for (const data of [{ secretKeyHex: bytesToHex(riderSecret) }, { note: nip19.nsecEncode(riderSecret) }, { backup: { ncryptsec: 'x' } }]) {
    const s = await pairedSetup({ responses: [snapshot({ rides: { records: [{ id: 'bad', updatedAt: 1, data }] } })] });
    await until(() => s.statuses.some((x) => x.state === 'failed'), 'failed');
    assert.equal(s.statuses.at(-1).code, 'not-allowed');
    assert.deepEqual(await s.replica.view.list(riderPubkey, 'rides'), []);
    assert.equal(s.phones.get(riderPubkey).cursor, 0);
  }
});

test('deletions are final, newer edits win, ties settle the same everywhere', () => {
  const rule = SYNC_COLLECTIONS.rides;
  const st = emptyCollection();
  mergeCollection(st, { records: [{ id: 'a', updatedAt: 100, data: { v: 1 } }], tombstones: [] }, rule);
  assert.deepEqual(mergeCollection(st, { records: [{ id: 'a', updatedAt: 50, data: { v: 0 } }], tombstones: [] }, rule).upserted, []);
  mergeCollection(st, { records: [{ id: 'a', updatedAt: 200, data: { v: 2 } }], tombstones: [] }, rule);
  assert.equal(st.records.get('a').data.v, 2);

  // a deletion older than the record still deletes it, and no later edit brings it back
  assert.deepEqual(mergeCollection(st, { records: [], tombstones: [{ id: 'a', deletedAt: 10 }] }, rule).deleted, ['a']);
  mergeCollection(st, { records: [{ id: 'a', updatedAt: 9_999_999, data: { v: 3 } }], tombstones: [] }, rule);
  assert.equal(st.records.has('a'), false);
  // record and its tombstone in one batch: deleted
  mergeCollection(st, { records: [{ id: 'b', updatedAt: 5, data: {} }], tombstones: [{ id: 'b', deletedAt: 1 }] }, rule);
  assert.equal(st.records.has('b'), false);

  // equal timestamps: same winner whichever arrives first
  const x = { id: 'c', updatedAt: 7, data: { v: 'x' } }, y = { id: 'c', updatedAt: 7, data: { v: 'y' } };
  const s1 = emptyCollection(), s2 = emptyCollection();
  mergeCollection(s1, { records: [x], tombstones: [] }, rule); mergeCollection(s1, { records: [y], tombstones: [] }, rule);
  mergeCollection(s2, { records: [y], tombstones: [] }, rule); mergeCollection(s2, { records: [x], tombstones: [] }, rule);
  assert.deepEqual(s1.records.get('c'), s2.records.get('c'));

  // the profile is never deleted
  assert.throws(() => mergeCollection(emptyCollection(), { records: [], tombstones: [{ id: 'self', deletedAt: 1 }] }, SYNC_COLLECTIONS.profile), (e) => e.code === 'bad-message');
});

test('deletion over the wire stays final in the stored copy', async () => {
  const s = await pairedSetup({ responses: [snapshot({ rides: { records: [{ id: 'r1', updatedAt: 100, data: {} }] } }, 1)] });
  await until(() => s.phones.get(riderPubkey).cursor === 1);
  s.phone.push({ type: 'changes', rider: riderPubkey, cursor: 2, collections: { rides: { records: [], tombstones: [{ id: 'r1', deletedAt: 50 }] } } });
  await until(() => s.phones.get(riderPubkey).cursor === 2);
  s.phone.push({ type: 'changes', rider: riderPubkey, cursor: 3, collections: { rides: { records: [{ id: 'r1', updatedAt: 10_000, data: { back: true } }] } } });
  await until(() => s.phones.get(riderPubkey).cursor === 3);
  assert.equal(await s.replica.view.get(riderPubkey, 'rides', 'r1'), null);
  assert.equal(await s.replica.view.isDeleted(riderPubkey, 'rides', 'r1'), true);
  // and in a fresh store over the same storage
  const again = createReplicaStore({ kv: s.kv });
  assert.equal(await again.view.isDeleted(riderPubkey, 'rides', 'r1'), true);
});

async function failureOf(run) {
  const statuses = [];
  await assert.rejects(run((s) => statuses.push(s)));
  await until(() => statuses.some((x) => x.state === 'failed'));
  return statuses.at(-1).code;
}

test('pairing failures reach the screens as their codes', async () => {
  const base = (uri, transport, onStatus, extra = {}) => {
    const c = computerSide();
    return pairWithPhone({ uri, deviceKeys: c.deviceKeys, deviceName: 'Laptop', transport, phones: c.phones, replica: c.replica, onStatus, now: NOW, ...extra });
  };

  let w = wirePair(); let ph = mockPhone(w.phone);
  assert.equal(await failureOf((on) => base(ph.pairing.uri, w.computer, on, { now: NOW + 600 })), 'expired');

  w = wirePair(); ph = mockPhone(w.phone);
  const v1 = 'daftfit://pair?v=1&pk=' + 'a'.repeat(64) + '&nonce=' + 'b'.repeat(32) + '&relay=wss%3A%2F%2Fr.example&mode=readonly&exp=' + (NOW + 100);
  assert.equal(await failureOf((on) => base(v1, w.computer, on)), 'unsupported-version');

  // the code was already used by another computer
  w = wirePair(); ph = mockPhone(w.phone);
  ph.pairing.receiveHello(createComputerPairing({ uri: ph.pairing.uri, deviceSecretKey: generateSecretKey(), deviceName: 'Other', now: NOW }).hello, NOW + 1);
  assert.equal(await failureOf((on) => base(ph.pairing.uri, w.computer, on)), 'used');

  // a computer that read a different link (e.g. an edited token) is refused by the phone
  w = wirePair(); ph = mockPhone(w.phone);
  const forged = encodePairingLinkV2({ ...parsePairingLinkV2(ph.pairing.uri, { now: NOW }), token: randomBytes(16) });
  assert.equal(await failureOf((on) => base(forged, w.computer, on)), 'proof-rejected');

  // the rider tapped Don't allow
  w = wirePair(); ph = mockPhone(w.phone, { approve: false });
  assert.equal(await failureOf((on) => base(ph.pairing.uri, w.computer, on)), 'not-allowed');

  // nobody answers on the phone
  w = wirePair();
  const silent = createPhonePairing({ certificateFingerprint: randomBytes(32), hosts: ['192.168.1.20'], port: 48731, riderPubkey, now: NOW });
  assert.equal(await failureOf((on) => base(silent.uri, w.computer, on, { approvalTimeoutMs: 20 })), 'expired');

  // the phone hangs up before approving
  w = wirePair(); ph = mockPhone(w.phone);
  w.phone.onMessage(() => w.phone.close());
  assert.equal(await failureOf((on) => base(ph.pairing.uri, w.computer, on)), 'closed');
});

test('sync failures reach the screens as their codes and close the connection', async () => {
  // tampered
  let s = await pairedSetup({ responses: [] });
  const frame = s.phone.channel.seal(snapshot({}));
  const ct = Buffer.from(frame.ct, 'base64url'); ct[3] ^= 1;
  await sendRaw(s, { ...frame, ct: ct.toString('base64url') });
  await until(() => s.statuses.at(-1).state === 'failed');
  assert.equal(s.statuses.at(-1).code, 'tampered');
  assert.equal(s.sync.stopped, true);

  // replayed
  s = await pairedSetup({ responses: [] });
  const f = s.phone.channel.seal(snapshot({}, 1));
  await sendRaw(s, f); await sendRaw(s, f);
  await until(() => s.statuses.at(-1).state === 'failed');
  assert.equal(s.statuses.at(-1).code, 'out-of-order');

  // data for another rider
  s = await pairedSetup({ responses: [] });
  s.phone.push({ ...snapshot({}), rider: getPublicKey(generateSecretKey()) });
  await until(() => s.statuses.at(-1).state === 'failed');
  assert.equal(s.statuses.at(-1).code, 'bad-message');

  // the phone stops the sync with a reason
  s = await pairedSetup({ responses: [] });
  s.phone.push({ type: 'error', code: 'not-allowed' });
  await until(() => s.statuses.at(-1).state === 'failed');
  assert.equal(s.statuses.at(-1).code, 'not-allowed');

  // the phone disappears
  s = await pairedSetup({ responses: [] });
  s.wirePhone.close();
  await until(() => s.statuses.at(-1).state === 'failed');
  assert.equal(s.statuses.at(-1).code, 'closed');

  assert.deepEqual(syncFailure(new Error('boom')), { code: 'unknown', message: 'boom' });
});

// send a raw frame from the phone end (bypassing the phone's own channel)
async function sendRaw(s, frame) { s.wirePhone.send(frame); await tick(); await tick(); }

test('stop() closes politely', async () => {
  const s = await pairedSetup();
  await until(() => s.statuses.some((x) => x.state === 'synced'));
  s.sync.stop();
  assert.equal(s.statuses.at(-1).state, 'stopped');
  await until(() => s.phone.requests.some((r) => r.type === 'close'), 'close request');
  assert.throws(() => s.sync.request(), (e) => e.code === 'closed');
});

test('the device key is this computer\'s own, stable, and sealed at rest in a key vault', async () => {
  const base = memoryStorage();
  const sealer = { kind: 'test', seal: async (t) => Buffer.from(t).toString('base64').split('').reverse().join(''), open: async (d) => Buffer.from(d.split('').reverse().join(''), 'base64').toString() };
  const vault = createKeyVault(base, { isSecret: (k) => k === DEVICE_KEY, sealers: [sealer] });
  const keys = createDeviceKeyStore(vault);
  assert.throws(() => keys.ensure(), /plain-write-forbidden|setSecret/);
  assert.equal(base.getItem(DEVICE_KEY), null);
  const a = await keys.ensureAsync();
  assert.equal(keys.ensure().pubkey, a.pubkey);
  assert.notEqual(a.pubkey, riderPubkey);
  const stored = JSON.parse(base.getItem(DEVICE_KEY));
  assert.ok(stored.sealed, 'sealed at rest immediately without intermediate plaintext write');
  assert.equal(stored.secretKeyHex, undefined);
  assert.equal(stored.pubkey, a.pubkey);
  // reopened by a fresh vault, the same key
  const vault2 = createKeyVault(base, { isSecret: (k) => k === DEVICE_KEY, sealers: [sealer] });
  assert.equal(await vault2.open(DEVICE_KEY), 'opened');
  assert.equal(createDeviceKeyStore(vault2).ensure().pubkey, a.pubkey);
  // a damaged record never yields a key that doesn't match its pubkey
  const s = memoryStorage();
  s.setItem(DEVICE_KEY, JSON.stringify({ pubkey: riderPubkey, secretKeyHex: bytesToHex(generateSecretKey()) }));
  assert.notEqual(createDeviceKeyStore(s).ensure().pubkey, riderPubkey);
});

test('the replica persists in IndexedDB', async () => {
  const kv = idbKeyValue(`replica-test-${Date.now()}`);
  const r1 = createReplicaStore({ kv });
  await r1.apply(riderPubkey, snapshot({ workouts: { records: [{ id: 'w1', updatedAt: 1, data: { name: 'Sweet spot' } }] }, profile: { records: [{ id: 'self', updatedAt: 1, data: { ftp: 250 } }] } }));
  const r2 = createReplicaStore({ kv });
  assert.equal((await r2.view.get(riderPubkey, 'workouts', 'w1')).data.name, 'Sweet spot');
  assert.equal((await r2.view.get(riderPubkey, 'profile', 'self')).data.ftp, 250);
  await r2.forget(riderPubkey);
  assert.deepEqual(await createReplicaStore({ kv }).view.list(riderPubkey, 'workouts'), []);
});

test('the sync layer has no route to the rider\'s account key', () => {
  const src = readFileSync(new URL('../src/daft-backend/device-sync.js', import.meta.url), 'utf8');
  assert.ok(!/identity\.v1['"]|nostr:identity|backend\.js|key-vault|riders\.js/.test(src.replace(/daftfit:device:identity\.v1/, '')),
    'device-sync.js must not touch the rider identity, the backend controller or the vault directly');
  assert.ok(!PHONES_KEY.includes('identity'));
});
