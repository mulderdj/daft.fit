// Phase 7 Batch 1: what a paired computer may do, signing in again without a
// code, the gate, and taking access away.
import test from 'node:test';
import assert from 'node:assert/strict';
import { finalizeEvent, generateSecretKey, getPublicKey } from 'nostr-tools/pure';
import * as nip19 from 'nostr-tools/nip19';
import { authorizeDevice, fromBase64Url, GRANT_SCOPES, normalizeScopes } from '../src/daft-protocol/pairing-v2.js';
import { createBlobPut, createComputerSignIn, createPhoneSignIn, createWriteEvent, readOk, readWriteEvent, WRITE_COLLECTIONS } from '../src/daft-protocol/device-relay.js';
import { blobMessages, sha256Hex } from '../src/daft-protocol/blob-sync.js';
import { createPhoneDataSource } from '../src/daft-backend/phone-data.js';
import { createPhoneGrantStore, GRANTS_KEY } from '../src/daft-backend/phone-grants.js';
import { memoryKeyValue } from '../src/daft-backend/device-sync.js';
import { fakeNative, makeComputer, makePhone, memoryStorage, pair, rider, signIn, until } from './phone-peers.mjs';

const ALL = [...GRANT_SCOPES];
const file = Uint8Array.from({ length: 5000 }, (_, i) => (i * 31) & 0xff);

function dataFor(who, overrides = {}) {
  let clock = 1_000_000;
  return createPhoneDataSource({
    rider: () => who.pubkey, kv: memoryKeyValue(), now: () => clock++,
    read: {
      rides: async () => [{ id: 'r1', start: 1000, name: 'Tuesday' }], workouts: async () => [], plan: async () => [{ id: 'p1', day: '2026-12-08' }],
      ratings: async () => [], profile: async () => ({ ftp: 260 }), rideFile: async () => ({ view: new DataView(file.buffer) }), ...overrides,
    },
  });
}

/** a phone that records what got past the gate */
function setup({ overrides, ...opts } = {}) {
  const who = rider();
  const stored = { writes: [], files: [] };
  const phone = makePhone({
    who, source: dataFor(who, overrides), fileChunkBytes: 1000,
    writes: {
      apply: async (w, allowed) => { if (!allowed()) return { ok: false, code: 'revoked' }; stored.writes.push(w); return { ok: true }; },
      storeFile: async (f, allowed) => { if (!allowed()) throw new Error('no'); stored.files.push(f); },
    },
    ...opts,
  });
  return { phone, computer: makeComputer(), stored };
}

/** a signed-in computer that can send anything: {ask(msg) -> answers, conn} */
async function rawSession(phone, computer) {
  const record = computer.phones.get(phone.who.pubkey);
  const secret = computer.deviceKeys.ensure().secretKey;
  const conn = phone.native.connect();
  const got = [];
  let closed = false;
  conn.onMessage((m) => got.push(m));
  conn.onClose(() => { closed = true; });
  conn.send(['AUTH']);
  await until(() => got.length, 'challenge');
  const s = createComputerSignIn({ message: got.shift(), fingerprint: fromBase64Url(record.pin.fingerprint, 32), grantId: record.grantId, rider: phone.who.pubkey, deviceSecretKey: secret });
  conn.send(s.reply);
  await until(() => got.length, 'welcome');
  const { channel, welcome } = s.open(got.shift());
  return {
    conn, channel, welcome, secret, grantId: record.grantId, got, isClosed: () => closed,
    send: (m) => conn.send(channel.seal(m)),
    next: async (label = 'answer') => { await until(() => got.length || closed, label); return got.length ? channel.open(got.shift()) : null; },
    async write(o) { this.send(['EVENT', createWriteEvent({ grantId: record.grantId, deviceSecretKey: secret, ...o })]); return readOk(await this.next()); },
  };
}

test('scopes: read is always there, unknown ones never are', () => {
  assert.deepEqual(normalizeScopes(undefined), ['read']);
  assert.deepEqual(normalizeScopes(['write:plan', 'admin', 'write:rides', 'write:plan']), ['read', 'write:rides', 'write:plan']);
});

test('the permission table: each scope lets through its own data and nothing else', () => {
  const device = 'a'.repeat(64);
  const allowed = { rides: 'write:rides', ratings: 'write:rides', plan: 'write:plan', workouts: 'write:plan', wellness: 'write:wellness', shoes: 'write:rides', bikes: 'write:rides', 'share-requests': 'share', 'sign-requests': 'share' };
  const grant = (scopes) => new Map([[device, { id: 'b'.repeat(32), device, name: 'x', scope: 'read', scopes, rider: 'c'.repeat(64), issuedAt: 1 }]]);
  for (const scope of GRANT_SCOPES) {
    const g = grant([scope]);
    for (const collection of [...WRITE_COLLECTIONS, 'profile', 'settings', 'constructor', undefined]) {
      for (const op of ['put', 'delete']) {
        const want = allowed[collection] === scope && Object.hasOwn(allowed, String(collection)) && (op === 'put' || ['plan', 'workouts'].includes(collection));
        assert.equal(authorizeDevice(g, device, 'EVENT', { collection, op }).ok, want, `${scope} ${collection} ${op}`);
      }
    }
    assert.equal(authorizeDevice(g, device, 'BLOB_PUT').ok, scope === 'write:rides');
    assert.equal(authorizeDevice(g, device, 'BLOB_DELETE').ok, false);
    assert.equal(authorizeDevice(g, device, 'REQ', { collection: 'rides' }).ok, true);
    assert.equal(authorizeDevice(g, device, 'REQ', { collection: 'wellness' }).ok, scope === 'write:wellness', 'health data needs its own yes, also to read');
  }
  const revoked = grant(ALL);
  revoked.get(device).revokedAt = 5;
  for (const verb of ['AUTH', 'REQ', 'EVENT', 'BLOB_GET', 'BLOB_PUT']) assert.equal(authorizeDevice(revoked, device, verb, { collection: 'plan' }).code, 'revoked');
});

test('grant store: no secrets, revoked for good, unreadable allows nobody', () => {
  const storage = memoryStorage();
  const g = createPhoneGrantStore(storage, { now: () => 1000 });
  const grant = { id: 'b'.repeat(32), device: 'a'.repeat(64), name: 'Laptop', scope: 'read', scopes: ['read'], rider: 'c'.repeat(64), issuedAt: 1 };
  g.add(grant);
  assert.throws(() => g.add({ ...grant, id: 'd'.repeat(32), apiKey: 'x' }));
  assert.throws(() => g.add({ ...grant, id: 'd'.repeat(32), name: nip19.nsecEncode(generateSecretKey()) }));
  assert.deepEqual(g.setScopes(grant.id, ['write:plan']).scopes, ['read', 'write:plan']);
  g.revoke(grant.id);
  assert.equal(g.active(grant.id), null);
  assert.equal(g.setScopes(grant.id, ALL), null, 'can\'t be turned on again');
  assert.equal(createPhoneGrantStore(storage).get(grant.id).revokedAt, 1000, 'kept after a restart');
  // the same computer again: the earlier grant ends
  g.add({ ...grant, id: '1'.repeat(32) });
  g.add({ ...grant, id: '2'.repeat(32) });
  assert.equal(g.active('1'.repeat(32)), null);
  assert.ok(g.active('2'.repeat(32)));
  storage.setItem(GRANTS_KEY, '{broken');
  assert.equal(g.active('2'.repeat(32)), null);
  // storage full: revoked all the same
  const full = { getItem: storage.getItem, setItem: () => { throw new Error('quota'); } };
  storage.setItem(GRANTS_KEY, JSON.stringify([grant]));
  const f = createPhoneGrantStore(full);
  assert.throws(() => f.revoke(grant.id));
  assert.equal(f.active(grant.id), null);
});

test('log: 200 lines, the same thing again is one line', () => {
  const g = createPhoneGrantStore(memoryStorage());
  for (let i = 0; i < 1000; i++) g.log({ grant: '', name: '', action: 'access', code: 'not-allowed' });
  assert.equal(g.entries().length, 1);
  assert.equal(g.entries()[0].count, 1000);
  for (let i = 0; i < 300; i++) g.log({ grant: 'x', name: 'x', action: 'change', collection: i % 2 ? 'plan' : 'rides', code: 'ok' });
  assert.equal(g.entries().length, 200);
});

test('a paired computer connects again without a code, from where it was, on the same port', async () => {
  const { phone, computer } = setup();
  const { grant } = await pair(phone, computer);
  assert.equal(phone.native.running, true, 'keeps serving');
  assert.equal(phone.native.awakeNow, false, 'but lets the screen go off');
  const port = phone.port;
  const cursor = computer.phones.get(phone.who.pubkey).cursor;
  assert.ok(cursor > 0);

  phone.native.hosts = ['192.168.1.77'];   // the app was closed and opened; another address
  await phone.host.stop();
  assert.equal(await phone.host.serve(), true);
  assert.equal(phone.port, port);
  const { sync, scopes } = await signIn(phone, computer);
  assert.deepEqual(scopes, ['read']);
  assert.equal(phone.host.connected, grant.id);
  assert.deepEqual(computer.phones.get(phone.who.pubkey).pin.hosts, ['192.168.1.77'], 'the new address is kept');
  sync.request();
  await until(() => computer.statuses.filter((s) => s.state === 'synced').length >= 2, 'synced');
  assert.equal(computer.statuses.find((s) => s.state === 'syncing' && s.since === cursor)?.since, cursor);
  assert.ok(phone.grants.get(grant.id).lastSyncAt);
  sync.stop();
  await until(() => phone.host.connected === null, 'gone');
  assert.equal(phone.native.running, true);
  for (const form of phone.who.forms) assert.equal(phone.native.wire.join('\n').includes(form), false);
});

test('the port is taken: another one, which the computer hears with the next code', async () => {
  const taken = new Set([45555]);
  const { phone, computer } = setup({ native: fakeNative({ takenPorts: taken }) });
  phone.port = 45555;
  await pair(phone, computer);
  assert.notEqual(phone.port, 45555);
  assert.equal(computer.phones.get(phone.who.pubkey).pin.port, phone.port);
});

test('Android is only asked about the local network after a tap, never by the app itself', async () => {
  const { phone, computer } = setup();
  const { start } = phone.native;
  const asked = [];
  let allowed = true;
  phone.native.start = async (o) => {
    asked.push(o.ask);
    if (!allowed) throw Object.assign(new Error('no'), { code: 'local-network-denied' });
    return start(o);
  };
  await pair(phone, computer);
  assert.deepEqual(asked.splice(0), [true], 'Connect a computer');

  allowed = false;   // updated to a version that needs it
  assert.equal(await phone.host.serve(), false);
  assert.deepEqual(asked.splice(0), [false], 'at start, or back on screen');
  assert.deepEqual(phone.statuses.at(-1), { state: 'offline', code: 'local-network-denied' });
  assert.equal(phone.host.offline, 'local-network-denied');

  allowed = true;
  assert.equal(await phone.host.serve({ ask: true }), true);
  assert.deepEqual(asked, [true], 'Allow local network');
  assert.equal(phone.host.offline, null);
});

test('no computer has access: the phone doesn\'t serve', async () => {
  const { phone, computer } = setup();
  assert.equal(await phone.host.serve(), false);
  assert.equal(phone.native.running, false);
  const { grant } = await pair(phone, computer);
  await phone.host.revoke(grant.id);
  assert.equal(phone.native.running, true, 'the last one is gone, but doesn\'t know it yet');
  await assert.rejects(signIn(phone, computer), (e) => e.code === 'revoked');
  await until(() => !phone.native.running, 'told: the phone stops serving');
});

test('signing in: wrong key, challenge, certificate or grant, and a used challenge', () => {
  const fingerprint = new Uint8Array(32).fill(7);
  const device = generateSecretKey();
  const who = rider();
  const grant = { id: 'b'.repeat(32), device: getPublicKey(device), name: 'x', scope: 'read', scopes: ['read'], rider: who.pubkey, issuedAt: 1, revokedAt: null };
  const ctx = (g = grant) => ({ grant: (id) => (id === g.id ? g : null), rider: who.pubkey });
  const answer = (message, o = {}) => createComputerSignIn({ message, fingerprint, grantId: grant.id, rider: who.pubkey, deviceSecretKey: device, ...o }).reply;
  const code = (fn) => { try { fn(); } catch (e) { return e.code; } return 'ok'; };
  const attempt = (o, g) => { const p = createPhoneSignIn({ fingerprint }); return code(() => p.accept(answer(p.message, o), ctx(g))); };
  assert.equal(attempt(), 'ok');
  assert.equal(attempt({ deviceSecretKey: generateSecretKey() }), 'not-allowed');
  assert.equal(attempt({ grantId: 'e'.repeat(32) }), 'not-allowed');
  assert.equal(attempt({ fingerprint: new Uint8Array(32).fill(8) }), 'proof-rejected', 'meant for another phone');
  assert.equal(attempt({}, { ...grant, revokedAt: 1 }), 'revoked');
  assert.equal(attempt({}, { ...grant, rider: 'd'.repeat(64) }), 'other-rider');
  const p = createPhoneSignIn({ fingerprint });
  const other = createPhoneSignIn({ fingerprint });
  assert.equal(code(() => p.accept(answer(other.message), ctx())), 'proof-rejected', 'another challenge');
  assert.equal(code(() => p.accept(answer(p.message), ctx())), 'used', 'one try per challenge');
  // someone who doesn't own the grant never learns it was revoked
  const q = createPhoneSignIn({ fingerprint });
  assert.equal(code(() => q.accept(answer(q.message, { deviceSecretKey: generateSecretKey() }), ctx({ ...grant, revokedAt: 1 }))), 'not-allowed');
  // an altered event
  const r = createPhoneSignIn({ fingerprint });
  const [, event] = answer(r.message);
  assert.equal(code(() => r.accept(['AUTH', { ...event, created_at: event.created_at + 1 }], ctx())), 'proof-rejected');
});

test('a connection that never signs in makes way', async () => {
  // short, but long enough for the pairing's own hello under load (the app waits 10 s)
  const { phone, computer } = setup({ signInMs: 300 });
  await pair(phone, computer);
  const conn = phone.native.connect();
  let closed = false;
  conn.onClose(() => { closed = true; });
  await new Promise((r) => setTimeout(r, 100));
  assert.equal(closed, false, 'not before its time');
  await until(() => closed, 'cut off');
});

test('a code on the screen stays when a computer that came back leaves', async () => {
  const { phone, computer } = setup();
  await pair(phone, computer);
  await phone.host.start();
  const { sync } = await signIn(phone, computer);
  const from = phone.statuses.length;
  sync.stop();
  await until(() => phone.statuses.slice(from).some((s) => s.state === 'disconnected'), 'left');
  assert.equal(phone.statuses.slice(from).some((s) => ['done', 'failed'].includes(s.state)), false);
  // the code still works for another computer
  const other = makeComputer();
  await phone.host.cancel();
  await pair(phone, other);
  assert.equal(phone.grants.list(phone.who.pubkey).filter((g) => !g.revokedAt).length, 2);
});

test('the gate: every scope against every collection, over the wire', async () => {
  for (const scope of GRANT_SCOPES) {
    const { phone, computer, stored } = setup();
    await pair(phone, computer, { scopes: [scope] });
    const s = await rawSession(phone, computer);
    for (const collection of WRITE_COLLECTIONS) {
      for (const op of ['put', 'delete']) {
        const before = stored.writes.length;
        const r = await s.write({ collection, id: 'x1', op, data: { name: 'x' } });
        const want = authorizeDevice(new Map([['d', { scopes: [scope] }]]), 'd', 'EVENT', { collection, op }).ok;
        assert.equal(r.ok, want, `${scope} ${collection} ${op}`);
        if (!want) assert.equal(r.code, 'restricted');
        assert.equal(stored.writes.length, before + (want ? 1 : 0));
      }
    }
    const put = createBlobPut({ ride: 'x1', sha256: sha256Hex(file), size: file.length, grantId: s.grantId, deviceSecretKey: s.secret });
    s.send(put);
    const r = await s.next();
    assert.equal(r.type, scope === 'write:rides' ? 'blob-ready' : 'blob-error', scope);
    if (r.type === 'blob-error') assert.equal(r.code, 'restricted');
    assert.equal(s.isClosed(), false, 'a refusal doesn\'t end the connection');
    const log = phone.grants.entries();
    assert.ok(log.some((e) => e.code === 'restricted' && e.action === 'change'));
    assert.equal(JSON.stringify(log).includes('x1'), false, 'no ids in the log');
  }
});

test('the gate: forged, foreign and secret-carrying changes', async () => {
  const { phone, computer, stored } = setup();
  await pair(phone, computer, { scopes: ALL });
  const s = await rawSession(phone, computer);
  const good = createWriteEvent({ collection: 'plan', id: 'p9', data: { name: 'x' }, grantId: s.grantId, deviceSecretKey: s.secret });
  const send = async (event) => { s.send(['EVENT', event]); return readOk(await s.next()); };
  assert.equal((await send({ ...good, content: '{"name":"y"}' })).code, 'invalid', 'altered');
  assert.equal((await send(createWriteEvent({ collection: 'plan', id: 'p9', data: {}, grantId: s.grantId, deviceSecretKey: generateSecretKey() }))).code, 'invalid', 'another key');
  assert.equal((await send(createWriteEvent({ collection: 'plan', id: 'p9', data: {}, grantId: 'f'.repeat(32), deviceSecretKey: s.secret }))).code, 'revoked', 'an earlier pairing');
  for (const data of [{ apiKey: 'x' }, { token: 'x' }, { note: `Bearer ${'a'.repeat(30)}` }, { note: nip19.nsecEncode(generateSecretKey()) }, { deep: [{ nsec: 1 }] }, { note: `dft_${'a'.repeat(43)}` }]) {
    const event = finalizeEvent({ kind: 30078, created_at: 1, content: JSON.stringify(data), tags: [['d', 'daftfit:plan:p9'], ['grant', s.grantId], ['op', 'put'], ['base', 'none'], ['-']] }, s.secret);
    assert.ok(readWriteEvent(event));
    assert.equal((await send(event)).code, 'invalid', JSON.stringify(data).slice(0, 20));
  }
  assert.equal(stored.writes.length, 0);
  assert.equal((await send(good)).ok, true);
  // anything the protocol doesn't know still ends the connection
  s.send({ type: 'set-scopes', scopes: ALL });
  assert.deepEqual(await s.next(), { type: 'error', code: 'not-allowed' });
});

test('readWriteEvent: unknown collections, extra or repeated tags, odd ids', () => {
  const key = generateSecretKey();
  const ev = (tags, content = '{}') => finalizeEvent({ kind: 30078, created_at: 1, content, tags }, key);
  const base = [['d', 'daftfit:plan:p'], ['grant', 'b'.repeat(32)], ['op', 'put'], ['base', 'none'], ['-']];
  assert.ok(readWriteEvent(ev(base)));
  const swap = (name, value) => base.map((t) => (t[0] === name ? [name, value] : t));
  for (const tags of [swap('d', 'daftfit:profile:self'), swap('d', 'daftfit:plan:'), swap('d', 'other:plan:p'), swap('op', 'wipe'), swap('base', 'x'), swap('grant', 'x'),
    [...base, ['op', 'put']], [...base, ['p', 'x']], [...base, ['x', 'a'.repeat(64)]], base.slice(0, 4)]) assert.equal(readWriteEvent(ev(tags)), null, JSON.stringify(tags));
  for (const content of ['', '[]', '"x"', 'null', '{']) assert.equal(readWriteEvent(ev(base, content)), null, content);
});

test('files: in parts, checked, stored once; a wrong hash and a withdrawn permission', async () => {
  const { phone, computer, stored } = setup();
  const { grant } = await pair(phone, computer, { scopes: ALL });
  const s = await rawSession(phone, computer);
  const put = (bytes, hash = sha256Hex(bytes)) => s.send(createBlobPut({ ride: 'x1', sha256: hash, size: bytes.length, grantId: s.grantId, deviceSecretKey: s.secret }));
  put(file);
  assert.equal((await s.next()).type, 'blob-ready');
  for (const m of blobMessages({ ride: 'x1', bytes: file, chunkBytes: 1000 })) s.send(m);
  assert.deepEqual(await s.next(), { type: 'blob-stored', ride: 'x1', sha256: sha256Hex(file) });
  assert.deepEqual(stored.files[0].bytes, file);
  // another file than announced
  put(file.slice(0, 900));
  await s.next();
  for (const m of blobMessages({ ride: 'x1', bytes: file, chunkBytes: 1000 })) s.send(m);
  assert.equal((await s.next()).type, 'blob-error');
  assert.equal(s.isClosed(), false);
  // the rider turns it off half-way
  put(file);
  let m = await s.next();
  assert.equal(m.type, 'blob-ready');
  const parts = [...blobMessages({ ride: 'x1', bytes: file, chunkBytes: 1000 })];
  s.send(parts[0]);
  await phone.host.setScopes(grant.id, ['read']);
  m = await s.next();
  assert.equal(m.type, 'welcome', 'the computer hears what changed');
  assert.deepEqual(m.grant.scopes, ['read']);
  for (const p of parts.slice(1)) s.send(p);
  assert.equal((await s.next()).code, 'restricted');
  assert.equal(stored.files.length, 1);
  // signed for one file, sent for another
  s.send({ ...createBlobPut({ ride: 'x1', sha256: 'a'.repeat(64), size: 5, grantId: s.grantId, deviceSecretKey: s.secret }), sha256: 'b'.repeat(64) });
  assert.equal((await s.next()).code, 'not-allowed');
});

test('revoking an idle computer: cut off, told why, and stays out', async () => {
  const { phone, computer } = setup();
  const { grant } = await pair(phone, computer, { scopes: ALL });
  const s = await rawSession(phone, computer);
  await phone.host.revoke(grant.id);
  assert.deepEqual(await s.next(), { type: 'error', code: 'revoked' });
  await until(() => s.isClosed(), 'cut off');
  assert.equal(phone.host.connected, null);
  const other = makeComputer();
  await pair(phone, other);   // the phone serves again, for someone else
  await assert.rejects(signIn(phone, computer), (e) => e.code === 'revoked');
});

test('revoking while a change is on its way, or being stored', async () => {
  let release;
  const hold = new Promise((r) => { release = r; });
  const stored = [];
  const { phone, computer } = setup({ writes: { apply: async (w, allowed) => { await hold; if (!allowed()) return { ok: false, code: 'revoked' }; stored.push(w); return { ok: true }; } } });
  const { grant } = await pair(phone, computer, { scopes: ALL });
  const s = await rawSession(phone, computer);
  const event = (id) => createWriteEvent({ collection: 'plan', id, data: {}, grantId: s.grantId, deviceSecretKey: s.secret });
  s.send(['EVENT', event('a')]);
  s.send(['EVENT', event('b')]);
  await new Promise((r) => setTimeout(r, 10));
  await phone.host.revoke(grant.id);
  release();
  await until(() => s.isClosed(), 'cut off');
  await new Promise((r) => setTimeout(r, 10));
  assert.equal(stored.length, 0);
});

test('revoking in the middle of a file the phone is sending', async () => {
  const big = new Uint8Array(200_000).fill(3);
  const { phone, computer } = setup({ overrides: { rideFile: async () => ({ view: new DataView(big.buffer) }) } });
  const { grant } = await pair(phone, computer);
  const s = await rawSession(phone, computer);
  s.send({ type: 'blob-req', ride: 'r1' });
  await until(() => s.got.length >= 3, 'under way');
  await phone.host.revoke(grant.id);
  await until(() => s.isClosed(), 'cut off');
  assert.ok(s.got.length < 150, `${s.got.length} of 200 parts`);
  const sent = phone.native.wire.length;
  await new Promise((r) => setTimeout(r, 10));
  assert.equal(phone.native.wire.length, sent, 'nothing after it');
});

test('paired again: what was signed for the earlier pairing stays refused, whatever its time', async () => {
  const { phone, computer, stored } = setup();
  const first = await pair(phone, computer, { scopes: ALL });
  const old = await rawSession(phone, computer);
  const backdated = finalizeEvent({ kind: 30078, created_at: 1, content: '{}', tags: [['d', 'daftfit:plan:p9'], ['grant', first.grant.id], ['op', 'put'], ['base', 'none'], ['-']] }, old.secret);
  await phone.host.revoke(first.grant.id);
  const second = await pair(phone, computer, { scopes: ALL });
  assert.notEqual(second.grant.id, first.grant.id);
  const s = await rawSession(phone, computer);
  s.send(['EVENT', backdated]);
  assert.equal(readOk(await s.next()).code, 'revoked');
  assert.equal(stored.writes.length, 0);
});

test('another rider on the phone: not the same as revoked', async () => {
  const { phone, computer } = setup();
  await pair(phone, computer);
  phone.current.pubkey = rider().pubkey;
  await assert.rejects(signIn(phone, computer), (e) => e.code === 'other-rider');
});

test('a second computer while one is connected hears busy', async () => {
  const { phone, computer } = setup();
  const other = makeComputer();
  await pair(phone, other);
  await pair(phone, computer);
  await signIn(phone, computer);
  await assert.rejects(signIn(phone, other), (e) => e.code === 'busy');
});

test('a failed read on the phone deletes nothing on the computer', async () => {
  let rides = async () => [{ id: 'r1', start: 1 }, { id: 'r2', start: 2 }];
  const { phone, computer } = setup({ overrides: { rides: () => rides() } });
  await pair(phone, computer);
  const count = async () => (await computer.replica.view.list(phone.who.pubkey, 'rides')).length;
  assert.equal(await count(), 2);
  const good = rides;
  for (const broken of [async () => { throw new Error('disk'); }, async () => []]) {
    rides = broken;
    const { sync } = await signIn(phone, computer);
    const from = computer.statuses.length;
    sync.request();
    await until(() => computer.statuses.slice(from).some((s) => ['synced', 'failed'].includes(s.state)), 'an answer');
    sync.stop();
    await until(() => phone.host.connected === null, 'gone');
    assert.equal(await count(), 2);
  }
  rides = async () => (await good()).slice(0, 1);   // one really deleted
  const { sync } = await signIn(phone, computer);
  const from = computer.statuses.length;
  sync.request();
  await until(() => computer.statuses.slice(from).some((s) => s.state === 'synced'), 'synced');
  assert.equal(await count(), 1);
});
