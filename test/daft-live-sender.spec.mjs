// Phase 9c Batch 2: sending a live beacon and following a circle's beacons,
// through real sharing controllers on fake relays. One point waits at a time;
// a stale one is dropped, never sent later; updates skip the outbox; a new
// epoch re-binds; stop sends "ended" and wipes the session secret; switches
// and zones apply; followers keep a trail and drop beacons gone quiet.
import test from 'node:test';
import assert from 'node:assert/strict';
import { generateSecretKey, getPublicKey } from 'nostr-tools/pure';
import { createSharingController } from '../src/daft-backend/sharing.js';
import { createLiveBeacon } from '../src/daft-backend/live-beacon.js';
import { newEpochKey, newEpochId, newCircleId } from '../src/daft-protocol/circles.js';
import { createFakeRelays, memoryStorage } from './share-fakes.mjs';

const RELAY = 'wss://relay.mine.test';
const T0 = Date.UTC(2026, 11, 14, 9, 0, 0);
const ALL_ON = { gps: true, power: true, hr: true };

function world({ refuse } = {}) {
  const net = createFakeRelays({ refuse });
  let clock = T0;
  const circle = newCircleId();
  const k = { circle, epoch: newEpochId(), key: newEpochKey(), members: [], coach: false };
  let cats = { ...ALL_ON };
  const people = [];
  function person() {
    const sk = generateSecretKey();
    const pk = getPublicKey(sk);
    k.members.push(pk);
    const storage = memoryStorage();
    const sharing = createSharingController({ storage, getSecretKey: () => sk, WebSocketImpl: net.WebSocketImpl, now: () => clock });
    sharing.setEndpoints({ relays: [RELAY], blossom: [] });
    const circles = { liveKeyOf: (id) => (id === circle ? { ...k } : null), liveKeys: () => [{ ...k }], categoriesOf: () => cats };
    const changes = [];
    const timers = [];
    const beacon = createLiveBeacon({
      sharing, circles, getSecretKey: () => sk, getPubkey: () => pk,
      getSettings: () => ({ zones: [{ lat: 52.09, lon: 5.12, radiusM: 500 }], trimM: 300 }),
      now: () => clock, setTimer: (fn, ms) => { timers.push(ms); return 0; }, clearTimer: () => {}, onChange: (w) => changes.push(w),
    });
    const p = { sk, pk, sharing, beacon, changes, storage, timers };
    people.push(p);
    return p;
  }
  return {
    net, circle, k, person,
    advance: (ms) => { clock += ms; },
    now: () => clock,
    setCats: (c) => { cats = c; },
    setCoach: (on) => { k.coach = on; },
    newEpoch: () => { k.epoch = newEpochId(); k.key = newEpochKey(); },
    stored: () => net.stored.get(RELAY) ?? [],
    close: () => Promise.all(people.map((p) => p.sharing.close())),
  };
}

const sample = (w, over = {}) => ({ t: w.now(), lat: 52.2, lon: 5.3, speed: 8, power: 230, hr: 148, cadence: 88, dist: 4000, elapsed: 600, sport: 'cycling', ...over });

test('a member follows a rider live: position, numbers, trail; the rider never sees their own', async () => {
  const w = world();
  const ann = w.person(), bob = w.person();
  ann.beacon.start(w.circle);
  ann.beacon.push(sample(w));
  await ann.beacon.tick();
  w.advance(15_000);
  ann.beacon.push(sample(w, { lat: 52.201, dist: 4120 }));
  await ann.beacon.tick();

  const went = [];
  bob.beacon.follow({ onWentLive: (o) => went.push(o) });
  bob.beacon.unfollow();
  await bob.beacon.poll();
  const [b] = bob.beacon.liveIn(w.circle);
  assert.equal(b.rider, ann.pk);
  assert.equal(b.point.seq, 2);
  assert.deepEqual(b.point.pos, { lat: 52.201, lon: 5.3 });
  assert.equal(b.point.power, 230);
  assert.ok(b.trail.length >= 1);
  assert.equal(went[0]?.rider, ann.pk);

  await ann.beacon.poll();
  assert.equal(ann.beacon.liveIn().length, 0);
  // no outbox: nothing waits to be sent again later
  assert.equal(ann.sharing.outbox.list().length, 0);
  await w.close();
});

test('one point waits at a time; one older than 60 s is dropped, not sent', async () => {
  const w = world();
  const ann = w.person();
  ann.beacon.start(w.circle);
  ann.beacon.push(sample(w, { power: 100 }));
  ann.beacon.push(sample(w, { power: 200 }));
  await ann.beacon.tick();
  assert.equal(w.stored().length, 1);
  await ann.beacon.tick();          // nothing waiting
  assert.equal(w.stored().length, 1);
  ann.beacon.push(sample(w));
  w.advance(61_000);
  await ann.beacon.tick();
  assert.equal(w.stored().length, 1);
  await w.close();
});

test('updates are signed by the session key, never the rider key, and carry an expiration', async () => {
  const w = world();
  const ann = w.person();
  ann.beacon.start(w.circle);
  ann.beacon.push(sample(w));
  await ann.beacon.tick();
  const [ev] = w.stored();
  assert.notEqual(ev.pubkey, ann.pk);
  assert.equal(JSON.stringify(ev).includes(ann.pk), false);
  assert.ok(Number(ev.tags.find((t) => t[0] === 'expiration')[1]) > Math.floor(w.now() / 1000));
  await w.close();
});

test('stop sends "ended" and wipes the session secret; a new epoch re-binds under the new key', async () => {
  const w = world();
  const ann = w.person(), bob = w.person();
  ann.beacon.start(w.circle);
  ann.beacon.push(sample(w));
  await ann.beacon.tick();
  w.newEpoch();
  w.advance(15_000);
  ann.beacon.push(sample(w));
  await ann.beacon.tick();
  await bob.beacon.poll();
  assert.equal(bob.beacon.liveIn()[0].point.seq, 2);   // the old-epoch update is unreadable now

  await ann.beacon.stop();
  assert.equal(ann.beacon.sending(), null);
  await bob.beacon.poll();
  const b = bob.beacon.liveIn()[0];
  assert.equal(b.point.status, 'ended');
  assert.equal(b.point.pos, null);
  await w.close();
});

test('the circle switches and privacy zones apply to what is sent', async () => {
  const w = world();
  const ann = w.person(), bob = w.person();
  w.setCats({ gps: false, power: false, hr: false });
  ann.beacon.start(w.circle);
  ann.beacon.push(sample(w));
  await ann.beacon.tick();
  await bob.beacon.poll();
  let p = bob.beacon.liveIn()[0].point;
  assert.deepEqual([p.pos, p.power, p.hr], [null, null, null]);
  assert.equal(p.speed, 8);

  w.setCats({ ...ALL_ON });
  w.advance(15_000);
  ann.beacon.push(sample(w, { lat: 52.0901, lon: 5.1201 }));
  await ann.beacon.tick();
  assert.deepEqual(ann.beacon.sending(), { circle: w.circle, hidden: true });
  await bob.beacon.poll();
  p = bob.beacon.liveIn()[0].point;
  assert.equal(p.status, 'hidden');
  assert.equal(p.pos, null);
  await w.close();
});

test('a beacon with nothing new for 10 minutes is no longer shown', async () => {
  const w = world();
  const ann = w.person(), bob = w.person();
  ann.beacon.start(w.circle);
  ann.beacon.push(sample(w));
  await ann.beacon.tick();
  await bob.beacon.poll();
  assert.equal(bob.beacon.liveIn().length, 1);
  w.advance(11 * 60_000);
  await bob.beacon.poll();
  assert.equal(bob.beacon.liveIn().length, 0);
  await w.close();
});

test('start refuses a circle without a current key', async () => {
  const w = world();
  const ann = w.person();
  assert.throws(() => ann.beacon.start('not-a-circle'));
  await w.close();
});

test('coach: a coached circle sends every 5 s, with the step and zones the switches allow; the coach keeps 10 minutes of power and heart rate', async () => {
  const w = world();
  const ann = w.person(), coach = w.person();
  w.setCoach(true);
  w.setCats({ ...ALL_ON, cadence: true, elevation: true, thresholds: true, plan: true });
  ann.beacon.start(w.circle);
  const step = { i: 2, n: 5, left: 120, target: { power: 250, speed: null, cadence: null, hr: null } };
  for (let i = 0; i < 3; i++) {
    ann.beacon.push(sample(w, { power: 240 + i, powerZone: 4, hrZone: 3, climb: 50 + i, step }));
    await ann.beacon.tick();
    w.advance(5_000);
  }
  assert.equal(ann.timers.at(-1), 5_000);
  await coach.beacon.poll();
  const b = coach.beacon.liveIn()[0];
  assert.deepEqual(b.point.step, step);
  assert.deepEqual(b.point.zones, { hr: 3, power: 4 });
  assert.equal(b.point.climb, 52);
  assert.ok(b.history.length >= 1);
  assert.equal(b.history.at(-1).power, 242);
  await w.close();
});
