// Phase 7 Batch 2: rides, the plan and ratings both ways between a phone and a
// computer, each with its own database, and the queue in between. The computer
// is the real training history; the phone is the real host and stores.
import 'fake-indexeddb/auto';
import test from 'node:test';
import assert from 'node:assert/strict';
import { idb, createIdbManager, DEFAULT_STORES } from '../src/storage/idb.js';
import { history, summaryFromFit } from '../src/training/history.js';
import { getWellnessDays, onWellnessSaved, upsertWellnessDay } from '../src/connectors/wellness-store.js';
import { mergeRides } from '../src/training/merge.js';
import { fit } from '../src/fit/fit.js';
import { PairingError } from '../src/daft-protocol/pairing-v2.js';
import { memoryKeyValue } from '../src/daft-backend/device-sync.js';
import { createPhoneDataSource } from '../src/daft-backend/phone-data.js';
import { createPhoneWrites } from '../src/daft-backend/phone-writes.js';
import { createPhoneQueue } from '../src/daft-backend/phone-queue.js';
import { createPhoneLayer } from '../src/daft-backend/phone-layer.js';
import { createPhoneConnection } from '../src/daft-backend/phone-connection.js';
import { createReadTools } from '../src/coach/read.js';
import { makeComputer, makePhone, pair, rider, until } from './phone-peers.mjs';

const T0 = Date.parse('2026-12-07T09:00:00Z');
const DAY = 86_400_000;
let seq = 0;

function fitBytes(startMs, seconds = 600, watts = 200) {
  const records = Array.from({ length: seconds }, (_, i) => ({ timestamp: startMs + i * 1000, power: watts, heart_rate: 140, cadence: 90, speed: 9, distance: (i + 1) * 9 }));
  const v = fit.localActivity.encode({ records, laps: [], events: [], ftp: 260 });
  return new Uint8Array(v.buffer, v.byteOffset, v.byteLength);
}
const workout = (name, seconds = 600) => ({ id: `w-${name}`, meta: { name }, intervals: [{ duration: seconds, steps: [{ duration: seconds, power: 0.8 }] }] });
const samples = (n = 600) => Array.from({ length: n }, () => ({ power: 200, heartRate: 140, cadence: 90 }));
const bytesOf = async (store, id) => { const r = await store.get('activity', id); return r?.blob ? new Uint8Array(await r.blob.arrayBuffer()) : null; };

async function peers({ scopes = ['read', 'write:rides', 'write:plan'], writes: more = {}, features, reads = {} } = {}) {
  const n = ++seq;
  const there = createIdbManager();
  await there.start(`phone-${n}`, 8, DEFAULT_STORES);
  await idb.start(`computer-${n}`, 8, DEFAULT_STORES);
  history.clearIgnoredMemory();
  const who = rider();
  const clock = { now: T0 };
  const source = createPhoneDataSource({
    rider: () => who.pubkey, kv: memoryKeyValue(), now: () => clock.now,
    read: {
      rides: async () => mergeRides(await there.read('rideSummaries'), (await there.read('externalRides')).filter((r) => r.source === 'fit')),
      workouts: () => there.read('workouts'), plan: () => there.read('plan'), ratings: () => there.read('rideRatings'), wellness: () => getWellnessDays({ rider: 'default', idb: there }),
      shoes: () => there.read('shoes'),
      bikes: () => there.read('bikes'),
      profile: () => ({ ftp: 260 }),
      ...reads,
      rideFile: async (id) => { const b = await bytesOf(there, id); return b ? { view: new DataView(b.buffer, b.byteOffset, b.byteLength) } : {}; },
    },
  });
  const writesKv = memoryKeyValue();
  const writes = { ...createPhoneWrites({ idb: there, kv: writesKv, summaryFromFit, toZwo: (w) => `<zwo ${w.meta.name}>`, isDeleted: source.isDeleted, now: () => clock.now, ...more }) };
  const phone = makePhone({ who, source, writes, ...(features ? { features } : {}) });
  const computer = makeComputer();
  const { grant } = await pair(phone, computer, { scopes });
  computer.phones.update(who.pubkey, { profile: 'me' });
  const notices = [];
  const statuses = [];
  const queueKv = memoryKeyValue();
  const link = { up: true, wrap: (t) => t };
  const start = () => {   // again, as after a restart of the app: only what was stored is left
    const queue = createPhoneQueue({ kv: queueKv, view: computer.replica.view, onNotice: (x) => notices.push(x) });
    const rideBytes = (id) => bytesOf(idb, id);
    const connection = createPhoneConnection({
      phones: computer.phones, replica: computer.replica, queue, deviceKeys: computer.deviceKeys, profile: () => 'me', rideBytes,
      connect: async () => {
        if (!link.up) throw new PairingError('unreachable', 'no phone');
        return link.wrap(phone.native.connect());
      },
      beforeSending: async () => layer.fillHealth(await getWellnessDays({ rider: 'default', idb })),
      onStatus: (s) => statuses.push(s),
    });
    const layer = createPhoneLayer({
      sharesHealth: () => (connection.linked()?.scopes ?? []).includes('write:wellness'),
      sharesShoes: () => (connection.linked()?.features ?? []).includes('shoes'),
      sharesBikes: () => (connection.linked()?.features ?? []).includes('bikes'),
      sharesNotes: () => (connection.linked()?.features ?? []).includes('notes'),
      sharesRequests: () => (connection.linked()?.features ?? []).includes('share') && (connection.linked()?.scopes ?? []).includes('share'),
      signsRequests: () => (connection.linked()?.features ?? []).includes('sign') && (connection.linked()?.scopes ?? []).includes('share'),
      studioSigns: () => (connection.linked()?.features ?? []).includes('studio-sign'),
      syncsChallenges: () => (connection.linked()?.features ?? []).includes('challenges'),
      joinsChallenges: () => (connection.linked()?.features ?? []).includes('challenge-join') && (connection.linked()?.scopes ?? []).includes('share'),
      rider: () => { const p = connection.linked(); return p && !p.revokedAt ? p.rider : null; }, view: computer.replica.view, queue, rideBytes });
    history.connect({ phone: layer, toZwo: null });
    return { queue, connection, layer };
  };
  const app = start();
  const addRide = async (id, start, name = id) => {
    const bytes = fitBytes(start);
    await there.put('activity', { id, blob: new Blob([bytes]), summary: { id, name } });
    await there.put('rideSummaries', await summaryFromFit(bytes, { id, name }, { ftp: 260, weight: 70 }));
    return bytes;
  };
  const record = async (id, start, meta = {}) => {
    await idb.put('activity', { id, blob: new Blob([fitBytes(start)]), summary: { id, name: id } });
    return history.recordRide({ id, start, name: id, ftp: 260, weight: 70, ...meta }, samples());
  };
  return {
    ...app, restart: start, who, there, phone, computer, grant, clock, link, notices, statuses, writesKv, addRide, record,
    waiting: async (q = app.queue) => (await q.items(who.pubkey)).map((i) => `${i.collection}:${i.id}:${i.state}`),
    eventsOnWire: () => phone.native.wire.length,
  };
}

test.afterEach(() => history.connect({ phone: null }));

test('a ride on the phone is in the computer\'s history, with its file, and in the AI tools', async () => {
  const p = await peers({ scopes: ['read'] });
  const bytes = await p.addRide('r1', T0, 'Tuesday hills');
  await p.connection.sync();
  assert.equal(p.statuses.at(-1).state, 'synced');
  const [s] = await history.summaries();
  assert.equal(s.name, 'Tuesday hills');
  assert.equal(s.np, 200);
  const f = await history.rideFile('r1');
  assert.deepEqual(new Uint8Array(f.view.buffer, f.view.byteOffset, f.view.byteLength), bytes);
  assert.deepEqual(await idb.getAll('rideSummaries'), [], 'nothing of the phone in the computer\'s own stores');
  assert.deepEqual(await idb.getAll('activity'), []);

  const tools = createReadTools({
    today: () => '2026-12-07', rider: () => 'me', profile: () => ({ ftp: 260, weight: 70, wprime: 20000, model: {} }), thresholds: () => ({}),
    summaries: history.summaries, planEntries: history.planEntries, wellnessDays: history.wellnessDays, rideFile: history.rideFile, intervalChoice: history.rideIntervals, library: async () => [],
  });
  assert.match(JSON.stringify(await tools.list_rides({})), /Tuesday hills/);
  assert.match(JSON.stringify(await tools.get_ride_analysis({ ride_id: 'r1' })), /Tuesday hills/);
});

test('a ride recorded while offline arrives once, with its file, after a restart', async () => {
  const p = await peers();
  p.link.up = false;
  await p.record('c1', T0);
  await p.connection.sync();
  assert.equal(p.statuses.at(-1).state, 'offline');
  assert.equal(p.statuses.at(-1).waiting, 1);
  const again = p.restart();
  p.link.up = true;
  await again.connection.sync();
  assert.deepEqual(await p.waiting(again.queue), []);
  const [s] = await p.there.getAll('rideSummaries');
  assert.equal(s.id, 'c1');
  assert.equal(s.duration, 600);
  assert.equal(s.weight, 70);
  assert.deepEqual(await bytesOf(p.there, 'c1'), await bytesOf(idb, 'c1'));
  assert.equal((await p.computer.replica.view.rideFileStatus(p.who.pubkey, 'c1')), 'missing', 'its own file isn\'t fetched back');
  assert.equal((await history.summaries()).length, 1);
  // again: nothing changes on either side
  const before = JSON.stringify([await p.there.getAll('rideSummaries'), p.computer.phones.get(p.who.pubkey).cursor]);
  await again.connection.sync();
  assert.equal(JSON.stringify([await p.there.getAll('rideSummaries'), p.computer.phones.get(p.who.pubkey).cursor]), before);
});

test('the phone works out a ride\'s numbers itself', async () => {
  const p = await peers();
  await idb.put('activity', { id: 'c1', blob: new Blob([fitBytes(T0)]), summary: {} });
  await p.layer.sendRide({ id: 'c1', start: T0, name: 'Mine', tss: 999, np: 999, ftp: 250, weight: 70 });
  await p.connection.sync();
  const s = await p.there.get('rideSummaries', 'c1');
  assert.equal(s.np, 200);
  assert.ok(s.tss < 50);
});

test('the connection is lost after the phone stored a change, before its answer: still once', async () => {
  const p = await peers();
  await p.record('c1', T0);
  await history.addPlanEntry('2026-12-10', workout('Tempo'));
  let lose = 1;
  p.link.wrap = (t) => {
    const send = t.send.bind(t);
    let frames = 0;
    // the sign-in (2 frames), the pull, then the first change: hang up once it was handled
    t.send = (m) => { send(m); if (++frames === 4 && lose-- > 0) setTimeout(() => t.close(), 20), (t.onMessage = () => {}), (t.deaf = true); };
    const on = t.onMessage.bind(t);
    t.onMessage = (cb) => on((m) => { if (!t.deaf) cb(m); });
    const onClose = t.onClose.bind(t);
    t.onClose = (cb) => { onClose(cb); t.lost = cb; };
    const close = t.close.bind(t);
    t.close = () => { close(); t.lost?.(); };
    return t;
  };
  await p.connection.sync();
  assert.equal(p.statuses.at(-1).state, 'offline');
  assert.equal((await p.there.getAll('plan')).length, 1, 'the phone has it');
  assert.ok((await p.waiting()).some((w) => w.startsWith('plan:')), 'the computer doesn\'t know');
  await p.connection.sync();
  assert.deepEqual(await p.waiting(), []);
  assert.equal((await p.there.getAll('plan')).length, 1);
  assert.equal((await p.there.getAll('rideSummaries')).length, 1);
  assert.deepEqual(p.notices, []);
});

test('the same signed change again gets the same answer and is stored once', async () => {
  const p = await peers();
  const writes = createPhoneWrites({ idb: p.there, kv: p.writesKv, summaryFromFit, now: () => p.clock.now });
  const w = { eventId: 'e'.repeat(64), device: 'd', grant: 'g', collection: 'plan', id: 'x1', op: 'put', base: 'none', sha256: null, data: { day: '2026-12-10', workout: workout('A') } };
  assert.deepEqual(await writes.apply(w, () => true), { ok: true });
  await p.there.put('plan', { ...(await p.there.get('plan', 'x1')), deleted: true });
  assert.deepEqual(await writes.apply(w, () => true), { ok: true });
  assert.equal((await p.there.get('plan', 'x1')).deleted, true, 'not back from the dead');
  // access taken away in that moment: nothing is written
  assert.equal((await writes.apply({ ...w, eventId: 'f'.repeat(64), id: 'x2' }, () => false)).code, 'revoked');
  assert.equal(await p.there.get('plan', 'x2'), undefined);
});

test('the same ride from Garmin, or recorded on both devices, counts once', async () => {
  const p = await peers();
  // on the phone: Garmin's copy of the computer's ride
  await p.there.put('externalRides', { id: 'garmin-1', source: 'garmin', start: T0 + 5000, duration: 590, day: '2026-12-07', tss: 10 });
  await p.record('c1', T0);
  // and one both recorded
  await p.addRide('r2', T0 + DAY);
  await p.record('c2', T0 + DAY + 2000);
  await p.connection.sync();
  assert.deepEqual((await p.there.getAll('rideSummaries')).map((s) => s.id).sort(), ['c1', 'r2']);
  const merged = mergeRides(await p.there.getAll('rideSummaries'), await p.there.getAll('externalRides'));
  assert.deepEqual(merged.map((s) => s.id), ['c1', 'r2'], 'the trainer\'s file is the best source');
  assert.deepEqual((await history.summaries()).map((s) => s.id), ['c1', 'c2']);
  // on the computer: Garmin's copy of a ride recorded on the phone
  await p.addRide('r3', T0 + 3 * DAY);
  await idb.put('externalRides', { id: 'garmin-3', source: 'garmin', start: T0 + 3 * DAY, duration: 600, day: '2026-12-10' });
  await p.connection.sync();
  assert.deepEqual((await history.summaries()).map((s) => s.id), ['c1', 'c2', 'r3']);
});

test('deleting: each device its own, the phone\'s is final', async () => {
  const p = await peers();
  await p.addRide('r1', T0);
  await p.addRide('r2', T0 + DAY);
  await p.record('c1', T0 - 2 * DAY);
  await p.connection.sync();
  assert.equal((await history.summaries()).length, 3);

  // a phone ride deleted on the computer: hidden here, still on the phone
  await history.deleteRide('r1');
  assert.equal((await history.summaries()).find((s) => s.id === 'r1').hidden, true);
  await p.connection.sync();
  assert.ok(await p.there.get('rideSummaries', 'r1'));

  // a computer's ride and a phone's ride deleted on the phone
  for (const id of ['c1', 'r2']) { await p.there.remove('rideSummaries', id); await p.there.remove('activity', id); }
  p.clock.now += 1000;
  await p.connection.sync();
  const left = await history.summaries();
  assert.equal(left.find((s) => s.id === 'r2'), undefined);
  assert.equal(await p.computer.replica.view.rideFile(p.who.pubkey, 'r2'), null);
  assert.equal(left.find((s) => s.id === 'c1').hidden, true);
  assert.ok(await bytesOf(idb, 'c1'), 'the computer\'s own file stays');
  await p.layer.sendRide({ id: 'c1', start: T0 - 2 * DAY, name: 'c1' });   // even when asked to
  await p.connection.sync();
  assert.equal(await p.there.get('rideSummaries', 'c1'), undefined);
  assert.deepEqual(await p.waiting(), []);
  await history.showRide('c1');
  assert.equal((await history.summaries()).find((s) => s.id === 'c1').hidden, undefined);

  // a Garmin ride deleted on the computer never reaches the phone
  await idb.put('externalRides', { id: 'garmin-9', source: 'garmin', start: T0 + 9 * DAY, duration: 600, day: '2026-12-16' });
  await history.deleteRide('garmin-9');
  assert.ok((await history.ignoredExternalIds()).has('garmin-9'));
  assert.deepEqual(await p.waiting(), []);
  // recorded here, deleted before it was sent
  await p.record('c5', T0 - 5 * DAY);
  await history.deleteRide('c5');
  await p.connection.sync();
  assert.equal(await p.there.get('rideSummaries', 'c5'), undefined);
});

test('a damaged file is refused and not kept; too many files wait for tomorrow', async () => {
  const p = await peers({ writes: { filesPerDay: 2 } });
  await idb.put('activity', { id: 'bad', blob: new Blob([new Uint8Array(500).fill(7)]), summary: {} });
  await p.layer.sendRide({ id: 'bad', start: T0, name: 'Bad' });
  await p.connection.sync();
  assert.deepEqual(await p.there.getAll('rideSummaries'), []);
  assert.deepEqual(p.notices.map((n) => [n.kind, n.name]), [['invalid', 'Bad']]);
  assert.deepEqual(await p.writesKv.get('waiting'), {});
  await p.record('c1', T0);
  await p.record('c2', T0 + DAY);
  await p.connection.sync();
  assert.deepEqual(await p.waiting(), ['rides:c2:waiting']);
  p.clock.now += DAY;
  await p.connection.sync();
  assert.deepEqual(await p.waiting(), []);
});

test('a file whose ride never came is dropped after an hour', async () => {
  const p = await peers();
  const writes = createPhoneWrites({ idb: p.there, kv: p.writesKv, summaryFromFit, now: () => p.clock.now });
  const f = { ride: 'x', sha256: 'a'.repeat(64), bytes: new Uint8Array(10) };
  await writes.storeFile(f, () => true);
  assert.equal(await writes.wantsFile({ ...f, size: 10 }), 'have');
  p.clock.now += 61 * 60 * 1000;
  assert.equal(await writes.wantsFile({ ...f, size: 10 }), 'send');
  assert.equal(await p.writesKv.get('file:x'), undefined);
});

test('the plan: added, moved and removed on the computer, and shown at once', async () => {
  const p = await peers();
  p.link.up = false;
  const e = await history.addPlanEntry('2026-12-10', workout('Tempo'));
  assert.deepEqual((await history.planEntries()).map((x) => x.day), ['2026-12-10']);
  assert.deepEqual(await idb.getAll('plan'), [], 'it belongs to the phone: the computer never sends it to intervals.icu');
  p.link.up = true;
  await p.connection.sync();
  const there = await p.there.get('plan', e.id);
  assert.equal(there.zwo, '<zwo Tempo>');
  assert.equal(there.dirty, true, 'the phone sends it to intervals.icu');
  await history.movePlanEntry(e.id, '2026-12-11');
  await history.movePlanEntry(e.id, '2026-12-12');   // only the last one is sent
  assert.equal((await p.waiting()).length, 1);
  await p.connection.sync();
  assert.equal((await p.there.get('plan', e.id)).day, '2026-12-12');
  const g = await history.addGoalEvent('2027-05-01', { name: 'Gran fondo', priority: 'A' });
  await p.connection.sync();
  assert.equal((await history.goalEvents())[0].name, 'Gran fondo');
  assert.equal((await p.there.get('plan', g.id)).kind, 'event');
  await history.removePlanEntry(e.id);
  assert.deepEqual((await history.planEntries()).map((x) => x.id), [g.id]);
  await p.connection.sync();
  assert.equal((await p.there.get('plan', e.id)).deleted, true);
  assert.deepEqual([await p.waiting(), p.notices], [[], []]);
  // added and removed before the phone heard of it: nothing to send
  const x = await history.addPlanEntry('2026-12-20', workout('X'));
  await history.removePlanEntry(x.id);
  assert.deepEqual(await p.waiting(), []);
});

test('changed on both devices: the phone\'s version stays, with a notice', async () => {
  const p = await peers();
  await p.there.put('plan', { id: 'p1', day: '2026-12-10', workout: workout('A'), rideId: null, deleted: false, updatedAt: 1, origin: 'auuki', name: 'A' });
  await p.connection.sync();
  p.link.up = false;
  await history.movePlanEntry('p1', '2026-12-11');
  await p.there.put('plan', { ...(await p.there.get('plan', 'p1')), day: '2026-12-09', updatedAt: 2 });
  p.clock.now += 1000;
  p.link.up = true;
  await p.connection.sync();
  assert.equal((await p.there.get('plan', 'p1')).day, '2026-12-09');
  assert.equal((await history.planEntries())[0].day, '2026-12-09');
  assert.deepEqual(p.notices.map((n) => [n.kind, n.name]), [['conflict', 'A']]);
  // a sync mark on the phone's record isn't a change
  await history.movePlanEntry('p1', '2026-12-15');
  await p.there.put('plan', { ...(await p.there.get('plan', 'p1')), intervalsEventId: '77', intervalsSyncedAt: 5, updatedAt: 9 });
  await p.connection.sync();
  assert.equal((await p.there.get('plan', 'p1')).day, '2026-12-15');
  assert.equal((await p.there.get('plan', 'p1')).intervalsEventId, '77');
  assert.equal(p.notices.length, 1);
});

test('ridden on the phone meanwhile, or from intervals.icu: not changed by the computer', async () => {
  const p = await peers();
  const base = { rideId: null, deleted: false, updatedAt: 1, name: 'A' };
  await p.there.put('plan', { ...base, id: 'p1', day: '2026-12-10', workout: workout('A'), rideId: 'r1' });
  await p.there.put('plan', { ...base, id: 'icu-ev-5', day: '2026-12-07', workout: workout('B'), origin: 'intervals', intervalsEventId: '5', zwo: '<their zwo>' });
  await p.connection.sync();
  await history.movePlanEntry('p1', '2026-12-11');
  await history.removePlanEntry('icu-ev-5');
  await p.connection.sync();
  assert.equal((await p.there.get('plan', 'p1')).day, '2026-12-10');
  assert.equal((await p.there.get('plan', 'icu-ev-5')).deleted, false);
  assert.equal(p.notices.length, 2);
  // but a ride on the computer may complete it
  await p.record('c1', T0, { workoutId: 'w-B' });
  await p.connection.sync();
  const done = await p.there.get('plan', 'icu-ev-5');
  assert.deepEqual([done.rideId, done.zwo, done.origin], ['c1', '<their zwo>', 'intervals']);
  assert.equal(p.notices.length, 2);
});

test('one intervals.icu event both devices fetched is one entry', async () => {
  const p = await peers();
  const e = { day: '2026-12-10', workout: workout('A'), deleted: false, rideId: null };
  await p.there.put('plan', { ...e, id: 'icu-ev-5', origin: 'intervals', intervalsEventId: '5' });
  await p.there.put('plan', { ...e, id: 'mine', origin: 'auuki' });
  await idb.put('plan', { ...e, id: 'icu-ev-5', origin: 'intervals', intervalsEventId: '5' });
  await idb.put('plan', { ...e, id: 'icu-ev-6', origin: 'intervals', intervalsEventId: '6', externalId: 'daftfit:mine' });
  await idb.put('plan', { ...e, id: 'before', origin: 'auuki' });
  await p.connection.sync();
  assert.deepEqual((await history.planEntries()).map((x) => x.id).sort(), ['before', 'icu-ev-5', 'mine']);
  // what the computer planned before stays its own
  await history.movePlanEntry('before', '2026-12-12');
  assert.equal((await idb.get('plan', 'before')).day, '2026-12-12');
  assert.deepEqual(await p.waiting(), []);
});

test('the AI tools\' changes: all of them, or none when the phone changed the plan', async () => {
  const p = await peers();
  await p.there.put('plan', { id: 'p1', day: '2026-12-10', workout: workout('A'), rideId: null, deleted: false, name: 'A' });
  await p.connection.sync();
  const revision = await history.planRevision();
  assert.equal(await history.changePlan({ revision, add: [{ id: 'n1', day: '2026-12-13', workout: workout('N') }], move: [{ id: 'p1', day: '2026-12-11' }] }), true);
  assert.equal(await history.changePlan({ revision, remove: ['p1'] }), false);
  await p.connection.sync();
  assert.deepEqual([(await p.there.get('plan', 'n1')).origin, (await p.there.get('plan', 'p1')).day], ['ai', '2026-12-11']);
});

test('ratings and notes go both ways', async () => {
  const p = await peers();
  await p.addRide('r1', T0);
  await p.there.put('rideRatings', { id: 'r1', rpe: 6, notes: 'windy' });
  await p.connection.sync();
  let [s] = await history.summaries();
  assert.deepEqual([s.rating, s.notes], [6, 'windy']);
  await history.rateRide('r1', 8);
  await p.connection.sync();
  assert.deepEqual(await p.there.get('rideRatings', 'r1'), { id: 'r1', rpe: 8, notes: 'windy', dirty: true });
  assert.deepEqual(await idb.getAll('rideRatings'), []);
  await history.rateRide('r1', null);
  await history.setRideNotes('r1', '');
  await p.connection.sync();
  [s] = await history.summaries();
  assert.deepEqual([s.rating, s.notes, await p.waiting(), p.notices], [null, null, [], []]);
  // a ride only this computer has keeps its rating here
  await idb.put('externalRides', { id: 'garmin-1', source: 'garmin', start: T0 + 5 * DAY, duration: 600, day: '2026-12-12' });
  await history.rateRide('garmin-1', 4);
  assert.deepEqual(await p.waiting(), []);
});

test('notes go to the phone for a Garmin ride too, AI notes next to the rider\'s own; deleted on the phone is deleted here', async () => {
  const p = await peers();
  await p.connection.sync();
  await idb.put('externalRides', { id: 'garmin-1', source: 'garmin', start: T0, duration: 600, day: '2026-12-07' });
  await history.rateRide('garmin-1', 4);
  await history.setRideNotes('garmin-1', 'legs fine');
  const note = await history.addAiNote('garmin-1', 'Steady pacing.');
  assert.equal((await history.addAiNote('garmin-1', 'Steady pacing.')).id, note.id);   // the same again is the same note
  await p.connection.sync();
  let there = await p.there.get('rideRatings', 'garmin-1');
  assert.deepEqual([there.rpe, there.notes, there.aiNotes], [4, 'legs fine', [note]]);
  // rated again here: the phone has this ride's rating now, so it goes there
  await history.rateRide('garmin-1', 6);
  await p.connection.sync();
  there = await p.there.get('rideRatings', 'garmin-1');
  assert.deepEqual([there.rpe, there.aiNotes.length, (await history.summaries())[0].rating], [6, 1, 6]);
  await p.there.put('rideRatings', { ...there, aiNotes: null });
  await p.connection.sync();
  const [s] = await history.summaries();
  assert.deepEqual([s.notes, s.aiNotes], ['legs fine', undefined]);
  // not a note: refused
  await p.layer.change([{ collection: 'ratings', id: 'garmin-1', record: { ...there, aiNotes: [{ id: 'x', at: 1, text: 'y'.repeat(2001) }] } }]);
  await p.connection.sync();
  assert.ok(p.notices.some((n) => n.kind === 'invalid' && n.collection === 'ratings'));
});

test('next to an older phone AI notes stay on the computer; the rider\'s own notes and rating still sync', async () => {
  const p = await peers({ features: ['shoes', 'share', 'sign', 'bikes'] });
  await p.addRide('r1', T0);
  await p.connection.sync();
  const note = await history.addAiNote('r1', 'Good.');
  assert.deepEqual(await p.waiting(), []);
  await history.setRideNotes('r1', 'mine');
  await p.connection.sync();
  const there = await p.there.get('rideRatings', 'r1');
  assert.deepEqual([there.notes, there.aiNotes], ['mine', undefined]);
  let [s] = await history.summaries();
  assert.deepEqual([s.notes, s.aiNotes], ['mine', [note]]);
  await history.removeAiNote('r1', note.id);
  [s] = await history.summaries();
  assert.equal(s.aiNotes, undefined);
});

test('notes taken away stay away, also the description from intervals.icu', async () => {
  await peers();
  await idb.put('externalRides', { id: 'icu-1', source: 'intervals', start: T0, duration: 600, day: '2026-12-07', notes: 'from icu' });
  assert.equal((await history.summaries())[0].notes, 'from icu');
  await history.setRideNotes('icu-1', '');
  assert.equal((await history.summaries())[0].notes, null);
});

test('not allowed: it waits and says so, and goes once the rider allows it', async () => {
  const p = await peers({ scopes: ['read'] });
  await p.record('c1', T0);
  await history.addPlanEntry('2026-12-10', workout('A'));
  await p.connection.sync();
  assert.deepEqual([p.statuses.at(-1).state, p.statuses.at(-1).waiting, p.statuses.at(-1).restricted], ['synced', 2, 2]);
  await p.phone.host.setScopes(p.grant.id, ['read', 'write:rides']);
  await p.connection.sync();
  assert.equal((await p.there.getAll('rideSummaries')).length, 1);
  assert.deepEqual([await p.there.getAll('plan'), p.statuses.at(-1).restricted], [[], 1]);
});

test('the computer\'s library workouts: its own only', async () => {
  const p = await peers();
  await p.there.put('workouts', { ...workout('phone'), id: 'phone' });
  await p.connection.sync();
  await p.layer.change([{ collection: 'workouts', id: 'mine', record: { ...workout('mine'), id: 'mine' } }, { collection: 'workouts', id: 'phone', record: null }]);
  await p.connection.sync();
  assert.deepEqual((await p.there.getAll('workouts')).map((w) => w.id).sort(), ['mine', 'phone']);
  assert.equal(p.notices.length, 1);
  await p.layer.change([{ collection: 'workouts', id: 'mine', record: null }]);
  await p.connection.sync();
  assert.deepEqual((await p.there.getAll('workouts')).map((w) => w.id), ['phone']);
});

const HEALTH = ['read', 'write:wellness'];
const D = '2026-12-06';
const onPhone = (p, source, metrics, day = D) => upsertWellnessDay({ rider: 'default', day, source, metrics, idb: p.there });
const onComputer = async (p, source, metrics, day = D) => {
  const heard = [];
  const off = onWellnessSaved((a, b) => heard.push(p.layer.healthSaved(a, b)));
  await upsertWellnessDay({ rider: 'default', day, source, metrics, idb });
  off();
  await Promise.all(heard);
};
const phoneDay = (p, day = D) => p.there.get('wellness', `default:${day}`);

test('health data: nothing without its own permission, the days from before once allowed, gone when taken away', async () => {
  const p = await peers({ scopes: ['read', 'write:rides', 'write:plan'] });
  await onPhone(p, 'garmin', { hrv: 61, restingHr: 47 });
  await onComputer(p, 'garmin', { hrv: 50 }, '2026-12-05');
  await p.addRide('r1', T0);
  await p.connection.sync();
  assert.deepEqual((await history.wellnessDays()).map((d) => d.day), ['2026-12-05']);
  assert.deepEqual(await p.computer.replica.view.list(p.who.pubkey, 'wellness'), []);
  assert.equal(await phoneDay(p, '2026-12-05'), undefined);
  assert.deepEqual(await p.waiting(), []);

  await p.phone.host.setScopes(p.grant.id, HEALTH);
  await p.connection.sync();
  assert.deepEqual((await history.wellnessDays()).map((d) => [d.day, d.hrv]), [['2026-12-05', 50], [D, 61]]);
  assert.equal((await phoneDay(p, '2026-12-05')).hrv, 50);
  assert.deepEqual((await idb.getAll('wellness')).map((d) => d.day), ['2026-12-05']);

  await p.phone.host.setScopes(p.grant.id, ['read']);
  await p.connection.sync();
  assert.deepEqual((await history.wellnessDays()).map((d) => d.day), ['2026-12-05']);
  assert.deepEqual(await p.computer.replica.view.list(p.who.pubkey, 'wellness'), []);
});

test('health data: each pair of sources, both ways, and the same sync twice changes nothing', async () => {
  const order = ['intervals', 'garmin', 'manual'];
  for (const a of order) {
    for (const b of order) {
      const p = await peers({ scopes: HEALTH });
      await onPhone(p, a, { hrv: 40, spo2: 97 });
      await onComputer(p, b, { hrv: 70, weight: 71 });
      await p.connection.sync();
      const wins = order.indexOf(b) > order.indexOf(a) ? 70 : 40;   // the same source: the phone's
      const there = await phoneDay(p);
      const [here] = await history.wellnessDays();
      assert.deepEqual([there.hrv, there.spo2, there.weight], [wins, 97, 71], `phone ${a}, computer ${b}`);
      assert.deepEqual([here.hrv, here.spo2, here.weight], [wins, 97, 71], `phone ${a}, computer ${b}`);
      assert.equal(there.sources.hrv, wins === 70 ? b : a);
      const { cursor } = p.computer.phones.get(p.who.pubkey);
      await p.connection.sync();
      assert.deepEqual([await p.waiting(), p.computer.phones.get(p.who.pubkey).cursor, await phoneDay(p)], [[], cursor, there]);
    }
  }
});

test('health data: a newer value from the same source arrives; typed on both, the phone\'s stays', async () => {
  const p = await peers({ scopes: HEALTH });
  await onComputer(p, 'garmin', { stress: 20 });
  await p.connection.sync();
  await onComputer(p, 'garmin', { stress: 35 });
  assert.equal((await history.wellnessDays())[0].stress, 35);
  await p.connection.sync();
  assert.equal((await phoneDay(p)).stress, 35);
  assert.deepEqual(p.notices, []);
  p.link.up = false;
  await onComputer(p, 'manual', { weight: 70 });
  await onPhone(p, 'manual', { weight: 72 });
  p.clock.now += 1000;
  p.link.up = true;
  await p.connection.sync();
  assert.equal((await phoneDay(p)).weight, 72);
  assert.equal((await history.wellnessDays())[0].weight, 72);
  assert.deepEqual(p.notices.map((n) => [n.kind, n.collection]), [['conflict', 'wellness']]);
});

test('health data: only known values from known sources', async () => {
  const p = await peers({ scopes: HEALTH });
  const writes = p.phone.host && createPhoneWrites({ idb: p.there, kv: memoryKeyValue(), summaryFromFit });
  let n = 0;
  for (const data of [{}, { hrv: -4, sources: { hrv: 'manual' } }, { hrv: 50, sources: { hrv: 'me' } }, { hrv: 50 }, { hrv: 50, note: 'x', sources: { hrv: 'manual' } }, { hrv: 50, sources: { hrv: 'constructor' } }]) {
    const r = await writes.apply({ eventId: String(n++), device: 'd', grant: 'g', collection: 'wellness', id: D, op: 'put', base: 'none', sha256: null, data }, () => true);
    assert.equal(r.code, 'invalid', JSON.stringify(data));
  }
  assert.deepEqual(await p.there.getAll('wellness'), []);
});

test('revoked: the copy and the queue go; unreachable or another rider: they stay', async () => {
  const p = await peers();
  await p.addRide('r1', T0);
  await p.connection.sync();
  await p.record('c1', T0 + DAY);
  p.link.up = false;
  await p.connection.sync();
  p.link.up = true;
  p.phone.current.pubkey = rider().pubkey;
  await p.connection.sync();
  assert.equal(p.statuses.at(-1).state, 'other-rider');
  assert.equal((await history.summaries()).length, 2);
  assert.equal((await p.waiting()).length, 1);
  p.phone.current.pubkey = p.who.pubkey;
  await p.phone.host.revoke(p.grant.id);
  assert.equal(p.phone.native.running, true, 'the last computer, and it still has to hear it');
  await p.connection.sync();
  assert.equal(p.statuses.at(-1).state, 'revoked');
  assert.deepEqual((await history.summaries()).map((s) => s.id), ['c1'], 'the computer keeps its own');
  assert.deepEqual(await p.waiting(), []);
  assert.equal(await p.there.get('rideSummaries', 'c1'), undefined);
  await until(() => !p.phone.native.running, 'nobody left to tell: the phone stops serving');
});

test('forgetting the phone removes its data from the computer, and nothing else', async () => {
  const p = await peers();
  await p.addRide('r1', T0);
  await p.connection.sync();
  await p.record('c1', T0 + DAY);
  await p.connection.forget(p.who.pubkey);
  assert.deepEqual((await history.summaries()).map((s) => s.id), ['c1']);
  assert.deepEqual([p.statuses.at(-1).state, p.statuses.at(-1).rider], ['none', null]);
  assert.equal(p.computer.phones.get(p.who.pubkey), null);
});

test('no key crosses in either direction', async () => {
  const p = await peers();
  await p.addRide('r1', T0);
  await p.there.put('plan', { id: 'p1', day: '2026-12-10', workout: workout('A'), apiKey: 'abc' });
  await p.connection.sync();
  assert.deepEqual((await history.planEntries()).map((e) => e.id), []);
  await history.setRideNotes('r1', p.who.forms[3]);
  await history.addPlanEntry('2026-12-11', { ...workout('B'), token: 'x' });
  await p.connection.sync();
  assert.deepEqual(p.notices.map((n) => n.kind), ['invalid', 'invalid']);
  assert.equal(await p.there.get('rideRatings', 'r1'), undefined);
  for (const form of p.who.forms) assert.ok(!p.phone.native.wire.some((m) => m.includes(form)));
});

test('the whole chain: pair, allow, both ways, offline, revoked in the middle of a file, paired again, forgotten', async () => {
  const p = await peers({ scopes: ['read'] });
  // both have something; the computer may only read
  const bytes = await p.addRide('r1', T0);
  await p.record('c1', T0 - DAY);
  await history.addPlanEntry('2026-12-10', workout('Tempo'));
  await p.connection.sync();
  assert.deepEqual((await history.summaries()).map((s) => s.id).sort(), ['c1', 'r1']);
  assert.deepEqual([(await p.there.getAll('plan')).length, p.statuses.at(-1).restricted], [0, 2]);
  // the rider allows it on the phone
  await p.phone.host.setScopes(p.grant.id, ['read', 'write:rides', 'write:plan']);
  await p.connection.sync();
  assert.deepEqual([(await p.there.getAll('plan')).length, p.statuses.at(-1).waiting, p.statuses.at(-1).scopes.length], [1, 0, 3]);
  assert.deepEqual(await bytesOf(p.there, 'c1'), await bytesOf(idb, 'c1'));
  const f = await history.rideFile('r1');
  assert.deepEqual(new Uint8Array(f.view.buffer, f.view.byteOffset, f.view.byteLength), bytes);
  // two rides without the phone, then it is back
  p.link.up = false;
  await p.record('c2', T0 - 2 * DAY);
  await p.record('c3', T0 - 3 * DAY);
  await p.connection.sync();
  assert.deepEqual([p.statuses.at(-1).state, p.statuses.at(-1).waiting], ['offline', 2]);
  p.link.up = true;
  await p.connection.sync();
  assert.deepEqual((await p.there.getAll('rideSummaries')).map((s) => s.id).sort(), ['c1', 'c2', 'c3', 'r1']);
  // revoked while a ride's file is on its way
  await p.record('c4', T0 - 4 * DAY);
  let revoked = null;
  p.link.wrap = (t) => {
    const send = t.send.bind(t);
    let frames = 0;
    t.send = (m) => { send(m); if (++frames === 4) revoked = p.phone.host.revoke(p.grant.id); };   // sign-in (2), the pull, the file
    return t;
  };
  await p.connection.sync();
  p.link.wrap = (t) => t;
  assert.ok(revoked, 'it got that far');
  await revoked;
  assert.equal(p.statuses.at(-1).state, 'revoked');
  assert.equal(await p.there.get('rideSummaries', 'c4'), undefined);
  assert.deepEqual((await history.summaries()).map((s) => s.id).sort(), ['c1', 'c2', 'c3', 'c4'], 'the copy is gone, its own rides stay');
  assert.deepEqual([await p.waiting(), await p.computer.replica.view.list(p.who.pubkey, 'rides')], [[], []]);
  // paired again: a new grant, reading only
  p.computer.statuses.length = 0;
  const { grant } = await pair(p.phone, p.computer);
  p.computer.phones.update(p.who.pubkey, { profile: 'me' });
  assert.notEqual(grant.id, p.grant.id);
  await p.connection.sync();
  assert.deepEqual([p.statuses.at(-1).state, p.statuses.at(-1).scopes], ['synced', ['read']]);
  assert.ok((await history.summaries()).some((s) => s.id === 'r1'));
  // forgotten on the computer
  await p.connection.forget(p.who.pubkey);
  assert.deepEqual((await history.summaries()).map((s) => s.id).sort(), ['c1', 'c2', 'c3', 'c4']);
  assert.equal((await p.there.getAll('rideSummaries')).length, 4);
  for (const form of p.who.forms) assert.ok(!p.phone.native.wire.some((m) => m.includes(form)));
});

test('the computer remembers one address at home and one over Tailscale', async () => {
  const p = await peers();
  const hosts = () => p.computer.phones.get(p.who.pubkey).pin.hosts;
  const at = async (...list) => { await until(() => !p.phone.host.connected, 'hung up'); p.phone.native.hosts = list; await p.phone.host.serve(); await p.connection.sync(); return hosts(); };
  assert.deepEqual(await at('192.168.1.20', '100.64.0.9'), ['192.168.1.20', '100.64.0.9']);
  assert.deepEqual(await at('192.168.1.33'), ['192.168.1.33', '100.64.0.9']);
  assert.deepEqual(await at('100.64.0.9'), ['100.64.0.9', '192.168.1.33']);
});

test('forgetting another profile\'s phone leaves this one alone', async () => {
  const p = await peers();
  await p.connection.sync();
  await p.connection.forget('b'.repeat(64));
  assert.deepEqual([p.statuses.at(-1).state, p.statuses.at(-1).rider], ['synced', p.who.pubkey]);
});

// --- Phase 8 Batch 2: shoes ---

const runOn = (id, day, metres) => ({ id, sport: 'run', start: Date.parse(`${day}T07:00:00Z`), duration: 1800, distance: metres, day });

test('shoes go both ways; the shoe of a run is the phone\'s rating; the phone\'s version wins', async () => {
  const p = await peers();
  await p.there.put('rideSummaries', runOn('run1', '2026-12-06', 6000));
  await p.there.put('shoes', { id: 's1', name: 'Daily', startMeters: 0, retireMeters: 700000, isDefault: true, defaults: [{ from: '2026-12-01', to: null }], addedAt: '2026-12-01' });
  await p.connection.sync();
  assert.deepEqual(p.computer.phones.get(p.who.pubkey).features, ['shoes', 'share', 'sign', 'bikes', 'notes', 'challenges', 'studio-sign', 'challenge-join']);
  let report = await history.shoeReport();
  assert.deepEqual(report.map((r) => [r.shoe.id, r.metres, r.runs]), [['s1', 6000, 1]]);

  const race = await history.addShoe({ name: 'Race', startMeters: 50000 });
  assert.deepEqual(await p.waiting(), [`shoes:${race}:waiting`]);
  await history.setRunShoe('run1', race);
  report = await history.shoeReport();
  assert.deepEqual(report.map((r) => [r.shoe.name, r.metres]).sort(), [['Daily', 0], ['Race', 56000]]);
  await p.connection.sync();
  assert.equal((await p.there.get('shoes', race)).name, 'Race');
  assert.equal((await p.there.get('rideRatings', 'run1')).shoeId, race);
  assert.deepEqual(await p.waiting(), []);

  // changed on both: the phone's stays, and the computer says so
  await p.there.put('shoes', { ...(await p.there.get('shoes', 's1')), name: 'Daily (phone)', updatedAt: T0 + 1 });
  await history.editShoe('s1', { name: 'Daily (computer)' });
  await p.connection.sync();
  await p.connection.sync();
  assert.equal((await p.there.get('shoes', 's1')).name, 'Daily (phone)');
  assert.equal((await history.shoes()).find((s) => s.id === 's1').name, 'Daily (phone)');
  assert.ok(p.notices.some((n) => n.kind === 'conflict'));
});

test('a shoe can\'t be deleted from a computer, and needs write:rides', async () => {
  const p = await peers({ scopes: ['read'] });
  await p.connection.sync();
  await history.addShoe({ name: 'Trail' });
  await p.connection.sync();
  assert.deepEqual((await p.waiting()).map((w) => w.split(':').at(-1)), ['restricted']);
  assert.deepEqual(await p.there.getAll('shoes'), []);
});

test('next to an older phone that doesn\'t know shoes, the rest syncs and shoes stay on the computer', async () => {
  const p = await peers({ features: [] });
  await p.there.put('rideSummaries', runOn('run1', '2026-12-06', 8000));
  await p.there.put('shoes', { id: 'x', name: 'Phone only', defaults: [], addedAt: '2026-12-01' });
  await p.connection.sync();
  assert.deepEqual(p.computer.phones.get(p.who.pubkey).features, []);
  assert.deepEqual(await p.computer.replica.view.list(p.who.pubkey, 'shoes'), []);
  const id = await history.addShoe({ name: 'Local', isDefault: true, olderRuns: true });
  await history.setRunShoe('run1', id);
  assert.deepEqual(await p.waiting(), []);
  assert.equal((await idb.get('rideRatings', 'run1')).shoeId, id);
  const [r] = await history.shoeReport();
  assert.deepEqual([r.shoe.name, r.metres], ['Local', 8000]);
  await history.rateRide('run1', 7);
  await p.connection.sync();
  assert.deepEqual((await p.there.get('rideRatings', 'run1')).rpe, 7);
  assert.equal((await p.there.get('rideRatings', 'run1')).shoeId, undefined);
});

// --- Phase 8c Batch 2: bikes ---

const rideOn = (id, day, metres, o = {}) => ({ id, sport: 'cycling', subSport: 'road', source: 'garmin', start: Date.parse(`${day}T07:00:00Z`), duration: 3600, distance: metres, day, ...o });

test('bikes go both ways; the bike of a ride is the phone\'s rating; Log service is a put; the phone\'s version wins', async () => {
  const p = await peers();
  await p.there.put('rideSummaries', rideOn('ride1', '2026-12-06', 40000, { source: undefined, subSport: 'road' }));
  await p.there.put('bikes', { id: 'b1', name: 'Canyon', type: 'road', isDefault: true, startDate: '2026-01-01', initialKm: 100, serviceKm: 500, servicedAt: null,
    defaults: [{ from: '2026-01-01', to: null }], retiredAt: null, addedAt: '2026-01-01' });
  await p.connection.sync();
  let report = await history.bikeReport();
  assert.deepEqual(report.map((r) => [r.bike.id, r.km, r.rides]), [['b1', 140, 1]]);

  const gravel = await history.addBike({ name: 'Gravel', type: 'gravel', startDate: '2026-06-01', initialKm: 0 });
  assert.deepEqual(await p.waiting(), [`bikes:${gravel}:waiting`]);
  await history.setRideBike('ride1', gravel);
  report = await history.bikeReport();
  assert.deepEqual(report.map((r) => [r.bike.name, r.km]).sort(), [['Canyon', 100], ['Gravel', 40]]);
  await history.logService('b1');
  await p.connection.sync();
  assert.equal((await p.there.get('bikes', gravel)).name, 'Gravel');
  assert.equal((await p.there.get('rideRatings', 'ride1')).bikeId, gravel);
  assert.ok((await p.there.get('bikes', 'b1')).servicedAt > 0);
  assert.deepEqual(await p.waiting(), []);

  // changed on both: the phone's stays
  await p.there.put('bikes', { ...(await p.there.get('bikes', 'b1')), name: 'Canyon (phone)', updatedAt: T0 + 1 });
  await history.editBike('b1', { name: 'Canyon (computer)' });
  await p.connection.sync();
  await p.connection.sync();
  assert.equal((await history.bikes()).find((b) => b.id === 'b1').name, 'Canyon (phone)');
  assert.ok(p.notices.some((n) => n.kind === 'conflict' && n.collection === 'bikes'));
});

test('a bike can\'t be deleted from a computer, needs write:rides, and a bad one is refused', async () => {
  const p = await peers({ scopes: ['read'] });
  await p.connection.sync();
  await history.addBike({ name: 'Trainer', type: 'indoor' });
  await p.connection.sync();
  assert.deepEqual((await p.waiting()).map((w) => w.split(':').at(-1)), ['restricted']);
  assert.deepEqual(await p.there.getAll('bikes'), []);

  const q = await peers();
  await q.connection.sync();
  await q.layer.change([{ collection: 'bikes', id: 'x', record: { name: 'Tandem', type: 'tandem' } }]);
  await q.layer.change([{ collection: 'bikes', id: 'y', record: null }]);
  await q.connection.sync();
  assert.deepEqual(await q.there.getAll('bikes'), []);
  assert.ok(q.notices.filter((n) => n.kind === 'invalid' && n.collection === 'bikes').length >= 1);
});

test('a bike named like a key never leaves the phone', async () => {
  const p = await peers();
  await p.there.put('bikes', { id: 'k', name: p.who.forms[3], type: 'road', defaults: [], addedAt: '2026-12-01' });
  await p.connection.sync();
  assert.deepEqual(await p.computer.replica.view.list(p.who.pubkey, 'bikes'), [], 'the phone skips it');
  await history.addBike({ name: `My ${p.who.forms[3]}`.slice(0, 100), type: 'road' });
  await p.connection.sync();
  assert.deepEqual(await p.there.getAll('bikes').then((l) => l.filter((b) => b.id !== 'k')), [], 'the phone refuses it');
  assert.ok(p.notices.some((n) => n.kind === 'invalid' && n.collection === 'bikes'));
});

test('next to an older phone that doesn\'t know bikes, bikes stay on the computer and the rest syncs', async () => {
  const p = await peers({ features: ['shoes', 'share', 'sign'] });
  await p.there.put('rideSummaries', rideOn('garmin-1', '2026-12-06', 30000, { source: undefined }));
  await p.there.put('bikes', { id: 'x', name: 'Phone only', type: 'road', defaults: [], addedAt: '2026-12-01' });
  await p.connection.sync();
  assert.deepEqual(await p.computer.replica.view.list(p.who.pubkey, 'bikes'), []);
  const id = await history.addBike({ name: 'Local', type: 'road', startDate: '2026-01-01', isDefault: true });
  await history.setRideBike('garmin-1', id);
  assert.deepEqual(await p.waiting(), []);
  assert.equal((await idb.get('rideRatings', 'garmin-1')).bikeId, id);
  const [r] = await history.bikeReport();
  assert.deepEqual([r.bike.name, r.km], ['Local', 30]);
  await history.rateRide('garmin-1', 6);
  await p.connection.sync();
  assert.equal((await p.there.get('rideRatings', 'garmin-1'))?.bikeId, undefined);
});

// --- Phase 9 Batch 4: a computer asks the phone to share one of its rides ---

test('share requests: the computer asks, the phone keeps it for the rider to confirm; nothing is signed on the computer', async () => {
  const p = await peers({ scopes: ['read', 'share'] });
  await p.addRide('r1', T0, 'Climb');
  await p.connection.sync();
  assert.equal(p.layer.canAskToShare(), true);
  await p.layer.askToShare({ rideId: 'r1', audience: 'public', withFile: true });
  await p.layer.askToShare({ rideId: 'r1', audience: 'circle', circle: 'c'.repeat(32), withFile: false });
  await p.connection.sync();
  const asked = await p.writesKv.get('share-requests');
  assert.deepEqual(asked.map((r) => [r.rideId, r.audience, r.circle ?? null, r.withFile]), [['r1', 'public', null, true], ['r1', 'circle', 'c'.repeat(32), false]]);
  assert.equal(asked[0].device, p.computer.deviceKeys.ensure().pubkey);
  assert.deepEqual(await p.waiting(), [], 'the queue is empty once the phone took them');

  // the same ride and audience again: one request, the newest
  await p.layer.askToShare({ rideId: 'r1', audience: 'public', withFile: false });
  await p.connection.sync();
  const again = await p.writesKv.get('share-requests');
  assert.equal(again.length, 2);
  assert.equal(again.find((r) => r.audience === 'public').withFile, false);

  // a ride the phone doesn't have is refused, with a notice
  await p.layer.askToShare({ rideId: 'nowhere', audience: 'public', withFile: false });
  await p.connection.sync();
  assert.equal((await p.writesKv.get('share-requests')).length, 2);
  assert.ok(p.notices.some((n) => n.kind === 'deleted' && n.collection === 'share-requests'));
});

test('share requests need the share permission, and an older phone is never asked', async () => {
  const p = await peers({ scopes: ['read', 'write:rides'] });
  await p.addRide('r1', T0);
  await p.connection.sync();
  assert.equal(p.layer.canAskToShare(), false);
  await assert.rejects(p.layer.askToShare({ rideId: 'r1', audience: 'public', withFile: false }), /does not take share requests/);

  const old = await peers({ scopes: ['read', 'share'], features: ['shoes'] });
  await old.connection.sync();
  assert.equal(old.layer.canAskToShare(), false);
});


// --- Phase 9b Batch 2: a computer asks the phone to sign a challenge, an award or a witness mark ---

test('sign requests: kept on the phone for the rider to confirm; they wait while the phone is offline', async () => {
  const p = await peers({ scopes: ['read', 'share'] });
  await p.addRide('r1', T0, 'Climb');
  await p.connection.sync();
  assert.equal(p.layer.canAskToSign(), true);
  const coordinate = `30009:${'a'.repeat(64)}:daft.fit:challenge:${'1'.repeat(16)}`;
  const rules = { id: '2'.repeat(16), title: 'Steady hour', tier: 'bronze', sport: 'cycling', minDurationS: 3600 };

  p.link.up = false;
  await p.layer.askToSign({ type: 'challenge', rules });
  await p.layer.askToSign({ type: 'claim', coordinate, rideId: 'r1' });
  await p.layer.askToSign({ type: 'witness', circle: 'c'.repeat(32), post: 'd'.repeat(32) });
  await p.connection.sync();
  assert.equal(p.statuses.at(-1).state, 'offline');
  assert.equal((await p.waiting()).length, 3, 'queued on the computer while the phone is away');

  p.link.up = true;
  await p.connection.sync();
  const asked = await p.writesKv.get('sign-requests');
  assert.deepEqual(asked.map((r) => r.type), ['challenge', 'claim', 'witness']);
  assert.deepEqual(asked[0].rules, rules);
  assert.equal(asked[1].rideId, 'r1');
  assert.equal(asked[2].device, p.computer.deviceKeys.ensure().pubkey);
  assert.deepEqual(await p.waiting(), []);

  // refused: a claim for a ride the phone doesn't have, bad rules, extra fields
  await p.layer.askToSign({ type: 'claim', coordinate, rideId: 'nowhere' });
  await p.layer.askToSign({ type: 'challenge', rules: { ...rules, tier: 'platinum' } });
  await p.layer.askToSign({ type: 'witness', circle: 'c'.repeat(32), post: 'd'.repeat(32), proof: 'x' });
  await p.connection.sync();
  assert.equal((await p.writesKv.get('sign-requests')).length, 3);
  assert.ok(p.notices.some((n) => n.kind === 'deleted' && n.collection === 'sign-requests'));
  assert.ok(p.notices.some((n) => n.kind === 'invalid' && n.collection === 'sign-requests'));
});

test('sign requests need the share permission and a phone that signs', async () => {
  const p = await peers({ scopes: ['read', 'write:rides'] });
  await p.connection.sync();
  assert.equal(p.layer.canAskToSign(), false);
  await assert.rejects(p.layer.askToSign({ type: 'witness', circle: 'c'.repeat(32), post: 'd'.repeat(32) }), /does not sign/);
  const old = await peers({ scopes: ['read', 'share'], features: ['shoes', 'share'] });
  await old.connection.sync();
  assert.equal(old.layer.canAskToSign(), false);
});


// --- Challenge Studio Slice 3: the phone signs for the computer's Studio ---

test('Studio: the phone\'s challenges, organisers and circle names reach the computer, read-only and without keys', async () => {
  const { createChallenges } = await import('../src/daft-backend/challenges.js');
  const { buildChallengeV2Template } = await import('../src/daft-protocol/challenges.js');
  const { finalizeEvent, generateSecretKey } = await import('nostr-tools/pure');
  const event = finalizeEvent(buildChallengeV2Template({
    id: '1'.repeat(16), title: 'Spring km', sport: 'cycling',
    spec: { v: 2, gv: 2, block: { kind: 'totals', metric: 'distance_m', medals: { gold: 100000 } } },
  }, 1_765_300_000), generateSecretKey());
  const coordinate = `30009:${event.pubkey}:daft.fit:challenge:${'1'.repeat(16)}`;
  const p = await peers({
    scopes: ['read', 'share'],
    reads: {
      challenges: () => [[`d:${coordinate}`, { event, joinedAt: 1_765_000_000_000 }]],
      clubs: () => [{ pubkey: 'c'.repeat(64), name: 'Sunday Club' }],
      circleDirectory: () => [{ id: 'd'.repeat(32), name: 'Crew', canPostChallenges: true, epochKey: 'never sent' }],
    },
  });
  await p.connection.sync();
  assert.equal(p.layer.syncsChallenges(), true);
  assert.equal(p.layer.canAskStudio(), true);
  assert.deepEqual(await p.layer.circleDirectory(), [{ id: 'd'.repeat(32), name: 'Crew', canPostChallenges: true }]);
  assert.deepEqual(await p.layer.clubs(), [{ pubkey: 'c'.repeat(64), name: 'Sunday Club' }]);
  const records = await p.layer.challengeRecords();
  assert.doesNotMatch(JSON.stringify(records), /never sent/);

  const mem = () => { const m = new Map(); return { getItem: (k) => m.get(k) ?? null, setItem: (k, v) => m.set(k, String(v)) }; };
  const desk = createChallenges({ storage: mem(), sharing: { publish: async () => { throw new Error('the computer never signs'); }, query: async () => [] },
    clubs: { trustOf: () => 'personal' }, getPubkey: () => p.who.pubkey, getKnownPeers: () => new Set() });
  assert.equal(desk.adoptReplica(records), 1);
  assert.equal(desk.isJoined(coordinate), true);
  assert.equal(desk.adoptReplica(records), 0, 'once');

  // an older phone app: nothing of it is asked for
  const old = await peers({ scopes: ['read', 'share'], features: ['shoes', 'share', 'sign'], reads: { challenges: () => [[`d:${coordinate}`, { event, joinedAt: null }]] } });
  await old.connection.sync();
  assert.deepEqual(await old.layer.challengeRecords(), []);
  await assert.rejects(old.layer.askToSign({ type: 'trophy-case', awardIds: ['e'.repeat(64)] }), /Update the app/);
});

test('Studio: one bundle, one request; the phone refuses a changed file; trophies and claims wait for the rider', async () => {
  const { studioBundle } = await import('../src/daft-backend/studio-bundle.js');
  const p = await peers({ scopes: ['read', 'share'] });
  await p.addRide('r1', T0, 'Climb');
  await p.connection.sync();
  const seg = new TextEncoder().encode('_p~iF~ps|U_ulLnnqC_mqNvxq`@');
  const input = { id: '5'.repeat(16), title: 'Col', sport: 'cycling',
    spec: { v: 2, gv: 2, block: { kind: 'segment', lengthM: 1200, startBearingDeg: 10, finishBearingDeg: 20, gateM: 25, corridorM: 30, minCoveragePct: 90, medals: { gold: 300 } } } };
  const bundle = studioBundle({ input, assetBytes: seg, circles: ['d'.repeat(32)], noteText: 'Sunday' });
  await p.layer.askToSign({ type: 'studio-publish', bundle });
  const changed = structuredClone(studioBundle({ input: { ...input, id: '6'.repeat(16) }, assetBytes: seg }));
  changed.assets[0].base64 = btoa('other bytes');
  await p.layer.askToSign({ type: 'studio-publish', bundle: changed });
  await p.layer.askToSign({ type: 'trophy-case', awardIds: ['e'.repeat(64)] });
  const coordinate = `30009:${'a'.repeat(64)}:daft.fit:challenge:${'1'.repeat(16)}`;
  await p.layer.askToSign({ type: 'block-claim', coordinate, rideIds: ['r1'] });
  await p.layer.askToSign({ type: 'quest-claim', coordinate, partAwardIds: [] });
  await p.layer.askToSign({ type: 'challenge-withdraw', coordinate });
  await p.layer.askToSign({ type: 'challenge-withdraw', coordinate: 'not a challenge' });
  await p.connection.sync();
  const asked = await p.writesKv.get('sign-requests');
  assert.deepEqual(asked.map((r) => r.type), ['studio-publish', 'trophy-case', 'quest-claim', 'challenge-withdraw'], 'two claims for one challenge: only the newer waits');
  assert.equal(asked[0].bundle.assets.length, 1);
  assert.ok(p.notices.some((n) => n.kind === 'invalid' && n.collection === 'sign-requests'), 'the changed file was refused');
});

test('two-way challenge join & leave sync: joining or leaving on either computer or phone keeps both devices aligned (LWW, offline coalescing)', async () => {
  const { createChallenges } = await import('../src/daft-backend/challenges.js');
  const { buildChallengeV2Template } = await import('../src/daft-protocol/challenges.js');
  const { finalizeEvent, generateSecretKey } = await import('nostr-tools/pure');

  const mem = () => { const m = new Map(); return { getItem: (k) => m.get(k) ?? null, setItem: (k, v) => m.set(k, String(v)) }; };
  const noopSharing = { publish: async () => { throw new Error('offline'); }, query: async () => [] };
  let clockMs = 1_765_500_000_000;
  const phoneChallenges = createChallenges({
    storage: mem(),
    sharing: noopSharing,
    clubs: { trustOf: () => 'personal' },
    getPubkey: () => 'a'.repeat(64),
    now: () => (clockMs += 1000),
  });
  const deskChallenges = createChallenges({
    storage: mem(),
    sharing: noopSharing,
    clubs: { trustOf: () => 'personal' },
    getPubkey: () => 'a'.repeat(64),
    now: () => (clockMs += 1000),
  });

  const orgSk = generateSecretKey();
  const ev1 = finalizeEvent(buildChallengeV2Template({
    id: 'a'.repeat(16), title: 'Hill Week', sport: 'cycling',
    spec: { v: 2, gv: 2, block: { kind: 'totals', metric: 'climb_m', medals: { bronze: 2000 } } },
  }, 1_765_400_000), orgSk);
  const ev2 = finalizeEvent(buildChallengeV2Template({
    id: 'b'.repeat(16), title: 'Base Run', sport: 'running',
    spec: { v: 2, gv: 2, block: { kind: 'totals', metric: 'distance_m', medals: { bronze: 30000 } } },
  }, 1_765_400_010), orgSk);
  const c1 = `30009:${ev1.pubkey}:daft.fit:challenge:${'a'.repeat(16)}`;
  const c2 = `30009:${ev2.pubkey}:daft.fit:challenge:${'b'.repeat(16)}`;

  // Phone initially has ev1 joined
  phoneChallenges.keepDefinition(ev1, { join: true });
  const p = await peers({
    scopes: ['read', 'share'],
    reads: { challenges: () => phoneChallenges.replicaRecords() },
    writes: { challenges: phoneChallenges },
  });

  await p.connection.sync();
  deskChallenges.adoptReplica(await p.layer.challengeRecords());
  assert.equal(deskChallenges.isJoined(c1), true, 'phone join reached computer');

  // 1. Computer leaves c1 and joins c2 (a challenge the phone had not seen yet) -> syncs to phone!
  const left1 = deskChallenges.leaveChallenge(c1);
  await p.layer.syncChallengeJoin(c1, { leftAt: left1 });
  deskChallenges.keepDefinition(ev2);
  const joined2 = deskChallenges.joinChallenge(c2);
  await p.layer.syncChallengeJoin(c2, { event: ev2, joinedAt: joined2 });

  await p.connection.sync();
  assert.equal(phoneChallenges.isJoined(c1), false, 'leave on computer propagated to phone');
  assert.equal(phoneChallenges.isJoined(c2), true, 'join + new definition on computer propagated to phone');
  assert.deepEqual(await p.waiting(), [], 'accepted challenge membership writes clear from queue');

  // 2. Phone leaves c2 -> syncs back to computer via adoptReplica!
  phoneChallenges.leaveChallenge(c2);
  await p.connection.sync();
  deskChallenges.adoptReplica(await p.layer.challengeRecords());
  assert.equal(deskChallenges.isJoined(c2), false, 'leave on phone propagated to computer');

  // 3. Offline coalescing on computer: join then leave c1 while phone is unreachable -> only final leave lands
  p.link.up = false;
  const reJoin = deskChallenges.joinChallenge(c1);
  await p.layer.syncChallengeJoin(c1, { event: ev1, joinedAt: reJoin });
  const reLeave = deskChallenges.leaveChallenge(c1);
  await p.layer.syncChallengeJoin(c1, { leftAt: reLeave });
  assert.equal((await p.waiting()).length, 1, 'rapid join+leave coalesces into 1 queued item');
  p.link.up = true;
  await p.connection.sync();
  assert.equal(phoneChallenges.isJoined(c1), false);
});

