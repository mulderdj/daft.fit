// Phase 4 Batch 3: the computer's ride files. A phone that misbehaves is
// played by the test over a real pairing v2 channel; the honest phone is
// covered end to end in daft-phone-host.spec.mjs.
import test from 'node:test';
import assert from 'node:assert/strict';
import { generateSecretKey, getPublicKey } from 'nostr-tools/pure';
import * as nip19 from 'nostr-tools/nip19';
import { randomBytes } from '@noble/hashes/utils.js';
import { createSecureChannel } from '../src/daft-protocol/pairing-v2.js';
import { BlobError, blobErrorMessage, blobMessages, sha256Hex } from '../src/daft-protocol/blob-sync.js';
import { createDeviceSync, createPairedPhoneStore, createReplicaStore, memoryKeyValue } from '../src/daft-backend/device-sync.js';

const rider = getPublicKey(generateSecretKey());
const device = getPublicKey(generateSecretKey());
const tick = () => new Promise((r) => setImmediate(r));
const fileOf = (n, seed = 3) => Uint8Array.from({ length: n }, (_, i) => (i * 17 + seed) & 0xff);

function memoryStorage() {
  const m = new Map();
  return { getItem: (k) => (m.has(k) ? m.get(k) : null), setItem: (k, v) => m.set(k, String(v)), removeItem: (k) => m.delete(k) };
}

const snapshot = (records, tombstones = [], cursor = 10) => ({
  type: 'changes', rider, cursor,
  collections: { rides: { records: records.map((id) => ({ id, updatedAt: cursor, data: { name: id } })), tombstones: tombstones.map((id) => ({ id, deletedAt: cursor })) } },
});

/** a computer with rides r1 and r2 in its copy, and the phone's end of the channel for the test to play */
async function computer({ rides = ['r1', 'r2'] } = {}) {
  const a = randomBytes(32), b = randomBytes(32), th = randomBytes(32);
  const phone = createSecureChannel(a, b, th);
  const channel = createSecureChannel(b, a, th);
  const kv = memoryKeyValue();
  const replica = createReplicaStore({ kv });
  await replica.apply(rider, snapshot(rides));
  const phones = createPairedPhoneStore(memoryStorage());
  phones.save({ rider, device, name: 'Laptop', scope: 'read', cursor: 10 });
  const sent = [];
  const statuses = [];
  let deliver = () => {};
  let closed = false;
  const transport = {
    send: (f) => sent.push(phone.open(f)),
    close: () => { closed = true; },
    onMessage: (cb) => { deliver = cb; },
    onClose: () => {},
  };
  const sync = createDeviceSync({ channel, transport, rider, phones, replica, onStatus: (s) => statuses.push(s) });
  /** the phone sends these messages */
  const say = async (...msgs) => {
    for (const m of msgs) deliver(phone.seal(m));
    await sync.settled();
    await tick();
  };
  /** a frame exactly as given (e.g. damaged) */
  const raw = async (frame) => {
    deliver(frame);
    await sync.settled();
    await tick();
  };
  return { sync, replica, kv, sent, statuses, say, raw, phone, isClosed: () => closed };
}

const wire = (ride, bytes, chunkBytes = 100) => [...blobMessages({ ride, bytes, chunkBytes })];
const codeOf = async (p) => { try { await p; return 'resolved'; } catch (e) { return e instanceof BlobError ? e.code : `${e?.name}:${e?.code}`; } };

test('a file that hashes to its blob-end is kept read-only, keyed by ride, with its hash', async () => {
  const c = await computer();
  const bytes = fileOf(250);
  const p = c.sync.fetchFile('r1');
  await tick();
  assert.deepEqual(c.sent, [{ type: 'blob-req', ride: 'r1' }]);
  await c.say(...wire('r1', bytes));
  assert.deepEqual(await p, { ride: 'r1', sha256: sha256Hex(bytes), size: 250 });
  const got = await c.replica.view.rideFile(rider, 'r1');
  assert.deepEqual(got.bytes, bytes);
  assert.equal(got.sha256, sha256Hex(bytes));
  assert.equal(await c.replica.view.rideFileStatus(rider, 'r1'), 'available');
  assert.equal(await c.replica.view.rideFileStatus(rider, 'r2'), 'missing');
  // what the view hands out is a copy: changing it changes nothing stored
  got.bytes.fill(0);
  assert.deepEqual((await c.replica.view.rideFile(rider, 'r1')).bytes, bytes);
});

test('hash mismatch: a file whose bytes don\'t match is refused and nothing is written', async () => {
  const c = await computer();
  const msgs = wire('r1', fileOf(250));
  msgs[1] = { ...msgs[1], data: wire('r1', fileOf(250, 9))[1].data };   // same size, other bytes
  const p = codeOf(c.sync.fetchFile('r1'));
  await tick();
  await c.say(...msgs);
  assert.equal(await p, 'hash-mismatch');
  assert.equal(await c.replica.view.rideFile(rider, 'r1'), null);
  assert.equal(await c.replica.view.rideFileStatus(rider, 'r1'), 'missing');
  assert.equal(c.sync.stopped, false, 'the connection stays for the next file');
});

test('a file refused half-way: its remaining chunks are let through, then the next file comes', async () => {
  const c = await computer();
  const wanted = fileOf(300);
  const other = fileOf(300, 5);
  const p1 = codeOf(c.sync.fetchFile('r1', { sha256: sha256Hex(wanted) }));
  const p2 = c.sync.fetchFile('r2');
  await tick();
  // the phone has a different r1 than the one asked for: refused at the first chunk
  await c.say(...wire('r1', other));
  assert.equal(await p1, 'hash-mismatch');
  await tick();
  assert.deepEqual(c.sent.map((m) => m.ride), ['r1', 'r2'], 'r2 asked for only after r1\'s chunks are through');
  await c.say(...wire('r2', other));
  assert.equal((await p2).ride, 'r2');
  assert.equal(await c.replica.view.rideFile(rider, 'r1'), null);
});

test('not-found and too-large from the phone: typed, nothing written, the connection stays', async () => {
  const c = await computer();
  const p1 = codeOf(c.sync.fetchFile('r1'));
  await tick();
  await c.say(blobErrorMessage('r1', 'not-found'));
  assert.equal(await p1, 'not-found');
  const p2 = codeOf(c.sync.fetchFile('r2'));
  await tick();
  await c.say(blobErrorMessage('r2', 'too-large'));
  assert.equal(await p2, 'too-large');
  assert.equal(c.sync.stopped, false);
  assert.equal(await c.replica.view.rideFileStatus(rider, 'r1'), 'missing');

  // the computer's own cap, whatever the phone says
  const big = new Uint8Array(17 * 1024 * 1024);
  await assert.rejects(c.replica.putRideFile(rider, 'r1', { sha256: sha256Hex(big), bytes: big }), (e) => e.code === 'too-large');
});

test('chunks nobody asked for, or a tampered frame, end the connection; files waiting fail with it', async () => {
  const c = await computer();
  await c.say(...wire('r1', fileOf(50)));
  assert.equal(c.sync.stopped, true);
  assert.equal(c.statuses.at(-1).state, 'failed');
  assert.equal(c.statuses.at(-1).code, 'bad-message');

  const d = await computer();
  const p = codeOf(d.sync.fetchFile('r1'));
  const waiting = codeOf(d.sync.fetchFile('r2'));
  await tick();
  const f = d.phone.seal(wire('r1', fileOf(50))[0]);
  await d.raw({ ...f, ct: f.ct.slice(0, 5) + (f.ct[5] === 'A' ? 'B' : 'A') + f.ct.slice(6) });
  assert.equal(await p, 'PairingError:tampered');
  assert.equal(await waiting, 'PairingError:tampered');
  assert.equal(d.isClosed(), true);
  assert.equal(await d.replica.view.rideFileStatus(rider, 'r1'), 'missing');
});

test('deletions are final: a deleted ride\'s file goes, is never kept again and never asked for', async () => {
  const c = await computer();
  const bytes = fileOf(120);
  const p = c.sync.fetchFile('r1');
  await tick();
  await c.say(...wire('r1', bytes));
  await p;
  assert.equal(await c.replica.view.rideFileStatus(rider, 'r1'), 'available');

  // the phone deleted r1: the sync's next answer carries the tombstone
  await c.say(snapshot([], ['r1'], 20));
  assert.equal(await c.replica.view.rideFileStatus(rider, 'r1'), 'deleted');
  assert.equal(await c.replica.view.rideFile(rider, 'r1'), null);
  assert.equal(await c.kv.get(`${rider}:file:r1`), undefined, 'the bytes are gone, not just hidden');
  assert.equal('r1' in ((await c.kv.get(`${rider}:files`)) ?? {}), false);

  // never kept again, never asked for
  await assert.rejects(c.replica.putRideFile(rider, 'r1', { sha256: sha256Hex(bytes), bytes }), (e) => e.code === 'not-found');
  const before = c.sent.length;
  assert.equal(await codeOf(c.sync.fetchFile('r1')), 'not-found');
  assert.equal(c.sent.length, before, 'no request for a deleted ride');
});

test('only rides in the copy get files; forgetting a rider drops their files', async () => {
  const c = await computer({ rides: ['r1'] });
  const bytes = fileOf(64);
  await assert.rejects(c.replica.putRideFile(rider, 'zz', { sha256: sha256Hex(bytes), bytes }), (e) => e.code === 'not-found');
  await c.replica.putRideFile(rider, 'r1', { sha256: sha256Hex(bytes), bytes });
  assert.equal(await c.replica.view.rideFileStatus(rider, 'r1'), 'available');
  await c.replica.forget(rider);
  assert.equal(await c.kv.get(`${rider}:file:r1`), undefined);
  assert.equal(await c.kv.get(`${rider}:files`), undefined);
});

test('a damaged stored copy is not handed out', async () => {
  const c = await computer({ rides: ['r1'] });
  const bytes = fileOf(64);
  await c.replica.putRideFile(rider, 'r1', { sha256: sha256Hex(bytes), bytes });
  const rec = await c.kv.get(`${rider}:file:r1`);
  rec.bytes[0] ^= 1;
  await c.kv.set(`${rider}:file:r1`, rec);
  assert.equal(await c.replica.view.rideFile(rider, 'r1'), null);
});

test('no key ever names or fills a stored file', async () => {
  const c = await computer({ rides: ['r1'] });
  const nsec = nip19.nsecEncode(generateSecretKey());
  const bytes = fileOf(10);
  await assert.rejects(c.replica.putRideFile(rider, nsec, { sha256: sha256Hex(bytes), bytes }), (e) => e.code === 'not-allowed');
  assert.equal(await codeOf(c.sync.fetchFile(nsec)), 'not-allowed');
  assert.equal(c.sent.length, 0);
});

test('fetchMissingFiles asks for each missing file in turn and reports what failed', async () => {
  const c = await computer();
  const run = c.sync.fetchMissingFiles();
  const r2 = fileOf(90);
  // newest first: both have the same time, so by id
  for (let i = 0; i < 20 && c.sent.length < 1; i++) await tick();
  const first = c.sent.at(-1).ride;
  if (first === 'r1') await c.say(blobErrorMessage('r1', 'not-found'));
  else await c.say(...wire('r2', r2));
  for (let i = 0; i < 20 && c.sent.length < 2; i++) await tick();
  if (first === 'r1') await c.say(...wire('r2', r2));
  else await c.say(blobErrorMessage('r1', 'not-found'));
  const out = await run;
  assert.deepEqual(out, { fetched: ['r2'], failed: [{ ride: 'r1', code: 'not-found' }] });
  assert.deepEqual(c.statuses.at(-1), { state: 'files', fetched: ['r2'], failed: [{ ride: 'r1', code: 'not-found' }] });

  // nothing missing any more but r1, which the phone doesn't have: asked again next time
  const again = c.sync.fetchMissingFiles({ limit: 1 });
  for (let i = 0; i < 20 && c.sent.length < 3; i++) await tick();
  assert.equal(c.sent.at(-1).ride, 'r1');
  await c.say(blobErrorMessage('r1', 'not-found'));
  assert.deepEqual((await again).failed, [{ ride: 'r1', code: 'not-found' }]);
});

test('stop() fails the files still waiting', async () => {
  const c = await computer();
  const p = codeOf(c.sync.fetchFile('r1'));
  await tick();
  c.sync.stop();
  assert.equal(await p, 'PairingError:closed');
  assert.equal(await codeOf(c.sync.fetchFile('r2')), 'PairingError:closed');
});
