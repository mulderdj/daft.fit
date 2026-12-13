// Phase 9 Batch 2: share settings, the one redact step, public NIP-101e
// posts with an optional fresh .fit, the feed, and taking a post back.
import test from 'node:test';
import assert from 'node:assert/strict';
import { generateSecretKey, getPublicKey, finalizeEvent } from 'nostr-tools/pure';
import { bytesToHex } from 'nostr-tools/utils';
import {
  defaultShareSettings,
  normalizeShareSettings,
  redactForShare,
  haversineM,
} from '../src/daft-protocol/share-privacy.js';
import { buildWorkoutRecord, parseWorkoutRecord, hms } from '../src/daft-protocol/workout-record.js';
import { createSharingController } from '../src/daft-backend/sharing.js';
import { createSharePosts, rideToShare, redactedFit } from '../src/daft-backend/share-posts.js';
import { readRide } from '../src/training/fit-records.js';
import { createFakeRelays, createFakeBlossom, memoryStorage } from './share-fakes.mjs';

const RELAY = 'wss://relay.mine.test';
const BLOSSOM = 'https://blossom.mine.test';
const START = Date.UTC(2026, 11, 7, 9, 0, 0);

// 30 min eastwards from home at ~8.3 m/s (≈15 km), one fix a second
function track({ seconds = 1800, lat = 45.0, lon = 5.0 } = {}) {
  const dLon = 8.3 / (111_320 * Math.cos(lat * Math.PI / 180));
  return Array.from({ length: seconds }, (_, t) => ({
    t, power: 200 + (t % 7), heartRate: 140, cadence: 90, speed: 8.3, distance: t * 8.3,
    altitude: 300 + t / 100, lat, lon: lon + t * dLon, smo2: 60, temperature: 18,
  }));
}
const RIDE = {
  id: 'fit-1796634000000', start: START, name: 'Morning loop', sport: 'cycling', duration: 1800,
  distance: 14940, ascent: 18, avgPower: 203, np: 210, avgHr: 140, maxHr: 151, tss: 38,
};

function setup({ follows = [] } = {}) {
  const sk = generateSecretKey();
  const storage = memoryStorage();
  const net = createFakeRelays();
  const store = createFakeBlossom();
  const sharing = createSharingController({ storage, getSecretKey: () => sk, WebSocketImpl: net.WebSocketImpl, fetchImpl: store.fetchImpl });
  sharing.setEndpoints({ relays: [RELAY], blossom: [BLOSSOM] });
  const posts = createSharePosts({ sharing, storage, getFollows: () => follows });
  return { sk, storage, net, store, sharing, posts };
}

test('settings: private by default; circles get power, heart rate, TSS and the file, public the summary; GPS and notes off', () => {
  const d = defaultShareSettings();
  assert.equal(d.defaultAudience, 'private');
  assert.deepEqual(d.categories.circle, { power: true, hr: true, load: true, gps: false, file: true, notes: false, wellness: false, plan: false,
    cadence: true, speed: true, elevation: false, laps: true, dynamics: true, sensors: false, thresholds: false, gear: false });
  assert.deepEqual(d.categories.public, { power: false, hr: false, load: false, gps: false, file: false, notes: false, wellness: false, plan: false,
    cadence: true, speed: true, elevation: false, laps: false, dynamics: false, sensors: false, thresholds: false, gear: false });
  // the one switch of an older version still counts
  const old = normalizeShareSettings({ categories: { circle: { powerHr: false, gps: true }, public: { powerHr: true } } }).categories;
  assert.deepEqual([old.circle.power, old.circle.hr, old.circle.load, old.circle.gps, old.public.power, old.public.load], [false, false, false, true, true, true]);
  assert.equal(d.trimM, 300);
  assert.deepEqual(normalizeShareSettings({ defaultAudience: 'everyone', trimM: 99999, categories: { public: { gps: 'yes' } } }), { ...d, trimM: 2000 });
  const z = normalizeShareSettings({ zones: [{ lat: 45, lon: 5, radiusM: 10 }, { lat: 200, lon: 5, radiusM: 500 }] }).zones;
  assert.deepEqual(z, [{ lat: 45, lon: 5, radiusM: 100 }], 'tiny zones grow to 100 m, impossible ones are dropped');
});

test('redact: Private shares nothing; Public by default has no power, heart rate, position or altitude', () => {
  const ride = rideToShare(RIDE);
  assert.equal(redactForShare(ride, track(), 'private', defaultShareSettings()), null);
  const r = redactForShare(ride, track(), 'public', defaultShareSettings());
  assert.equal(r.hasRoute, false);
  assert.deepEqual(Object.keys(r.summary).sort(), ['distanceM', 'durationS', 'elevationGainM', 'name', 'sport', 'startMs']);
  for (const s of r.samples) assert.deepEqual(Object.keys(s).sort(), ['cadence', 'distance', 'speed', 't']);

  const c = redactForShare(ride, track(), 'circle', defaultShareSettings());
  assert.equal(c.summary.avgPowerW, 203);
  assert.ok('power' in c.samples[0] && 'heartRate' in c.samples[0]);
  assert.ok(!('lat' in c.samples[0]) && !('smo2' in c.samples[0]) && !('temperature' in c.samples[0]));
  assert.equal(c.summary.notes, undefined, 'notes only when switched on');
});

test('redact: power, heart rate and TSS each have their own switch; notes go to a circle only', () => {
  const ride = { ...rideToShare(RIDE), tss: 80, notes: '  Windy. ' };
  const s = defaultShareSettings();
  const only = (cats, audience = 'circle') => redactForShare(ride, track(), audience, { ...s, categories: { ...s.categories, [audience]: { ...s.categories[audience], ...cats } } });
  const hr = only({ power: false, load: false });
  assert.deepEqual([hr.summary.avgPowerW, hr.summary.normalizedPowerW, hr.summary.tss, typeof hr.summary.avgHrBpm], [undefined, undefined, undefined, 'number']);
  assert.ok(!('power' in hr.samples[0]) && 'heartRate' in hr.samples[0]);
  const power = only({ hr: false, load: false });
  assert.ok('power' in power.samples[0] && !('heartRate' in power.samples[0]));
  assert.equal(only({ notes: true }).summary.notes, 'Windy.');
  assert.equal(only({ notes: true }, 'public').summary.notes, undefined);
});

test('redact: with GPS on, the first and last 300 m and privacy zones are cut', () => {
  const samples = track();
  const settings = normalizeShareSettings({
    categories: { public: { gps: true } },
    zones: [{ lat: samples[900].lat, lon: samples[900].lon, radiusM: 200 }],
  });
  const r = redactForShare(rideToShare(RIDE), samples, 'public', settings);
  assert.equal(r.hasRoute, true);
  const kept = r.samples.map((s, i) => ('lat' in s ? i : -1)).filter((i) => i >= 0);
  const first = kept[0], last = kept[kept.length - 1];
  const fromStart = haversineM(samples[0].lat, samples[0].lon, samples[first].lat, samples[first].lon);
  const fromEnd = haversineM(samples[1799].lat, samples[1799].lon, samples[last].lat, samples[last].lon);
  assert.ok(fromStart >= 300 && fromStart < 320, `start trimmed at ${fromStart} m`);
  assert.ok(fromEnd >= 300 && fromEnd < 320, `finish trimmed at ${fromEnd} m`);
  for (const i of kept) {
    assert.ok(haversineM(samples[900].lat, samples[900].lon, samples[i].lat, samples[i].lon) > 200, 'a point inside the zone kept');
  }
  assert.ok(!('altitude' in r.samples[0]), 'altitude goes with the hidden position');
  assert.ok('altitude' in r.samples[first]);

  const short = redactForShare(rideToShare(RIDE), track({ seconds: 60 }), 'public', settings);
  assert.equal(short.hasRoute, false, 'a ride shorter than the trim shows no route at all');
});

test('workout record: NIP-101e tags from a public redaction, read back by us and from another app', () => {
  const r = redactForShare(rideToShare(RIDE), [], 'public', defaultShareSettings());
  const sha = 'a'.repeat(64);
  const tpl = buildWorkoutRecord(r, { dTag: 'x1', nowS: 1, file: { url: `${BLOSSOM}/${sha}`, sha256: sha, size: 10 } });
  const tag = (n) => tpl.tags.find((t) => t[0] === n);
  assert.equal(tpl.kind, 1301);
  assert.deepEqual(tag('exercise'), ['exercise', 'cycling']);
  assert.deepEqual(tag('distance'), ['distance', '14.94', 'km']);
  assert.deepEqual(tag('duration'), ['duration', '00:30:00']);
  assert.equal(tag('avg_power'), undefined, 'no power on a default public post');
  assert.ok(!JSON.stringify(tpl).includes(RIDE.id), 'the app ride id stays on the device');

  const sk = generateSecretKey();
  const back = parseWorkoutRecord(finalizeEvent(tpl, sk));
  assert.equal(back.distanceM, 14940);
  assert.equal(back.durationS, 1800);
  assert.deepEqual(back.file, { url: `${BLOSSOM}/${sha}`, sha256: sha, size: 10 });

  const runstr = parseWorkoutRecord(finalizeEvent({ kind: 1301, created_at: 1, content: '5k', tags: [
    ['exercise', 'running'], ['distance', '5.2', 'km'], ['duration', '00:30:45'], ['avg_pace', '05:39', 'min/km'], ['team', 'hrf'],
  ] }, sk));
  assert.equal(runstr.exercise, 'running');
  assert.equal(runstr.distanceM, 5200);
  assert.equal(runstr.durationS, 1845);

  const circle = redactForShare(rideToShare(RIDE), [], 'circle', defaultShareSettings());
  assert.throws(() => buildWorkoutRecord(circle, { dTag: 'x', nowS: 1 }), /Public/);
  assert.equal(hms(3725), '01:02:05');
});

test('share publicly with a fresh .fit, share again to replace, take it back', async () => {
  const { sk, storage, net, store, posts } = setup();
  const res = await posts.sharePublic({ rideId: RIDE.id, ride: rideToShare(RIDE), samples: track(), withFile: true });
  assert.equal(res.sent, 1);
  const onRelay = net.stored.get(RELAY);
  assert.equal(onRelay.length, 1);
  assert.equal(onRelay[0].kind, 1301);

  // the .fit holds only what Public may see: no power, heart rate or position
  const file = parseWorkoutRecord(onRelay[0]).file;
  assert.ok(store.blobs.has(file.sha256));
  const blob = store.blobs.get(file.sha256);
  const read = readRide(new DataView(blob.buffer, blob.byteOffset, blob.byteLength));
  assert.equal(read.samples.length, 1800);
  assert.ok(read.samples.every((s) => s.power === null && s.heartRate === null && s.lat === null));
  assert.ok(read.samples.some((s) => s.speed > 8));

  // again, with power on: one new post, the old one deleted
  posts.setSettings({ categories: { public: { powerHr: true } } });
  const again = await posts.sharePublic({ rideId: RIDE.id, ride: rideToShare(RIDE), samples: track(), withFile: false });
  const kinds = net.stored.get(RELAY).map((e) => e.kind);
  assert.deepEqual(kinds, [1301, 1301, 5]);
  assert.deepEqual(net.stored.get(RELAY)[2].tags[0], ['e', res.event.id]);
  assert.equal(again.event.tags.find((t) => t[0] === 'avg_power')[1], '203');
  assert.equal(again.event.tags.find((t) => t[0] === 'd')[1], res.event.tags.find((t) => t[0] === 'd')[1]);
  assert.equal(store.blobs.size, 0, 'the old .fit is deleted with its post');

  assert.equal(await posts.unshare(RIDE.id), true);
  assert.deepEqual(net.stored.get(RELAY).at(-1).tags[0], ['e', again.event.id]);
  assert.deepEqual(posts.posts(), []);

  const text = JSON.stringify([[...storage.map], net.wire, store.wire]);
  assert.ok(!text.includes(bytesToHex(sk)), 'the rider key leaked');
});

test('feed: followed riders and self, newest first, deleted posts left out', async () => {
  const alice = setup();
  const alicePk = getPublicKey(alice.sk);
  await alice.posts.sharePublic({ rideId: 'a1', ride: rideToShare({ ...RIDE, name: 'First' }), samples: [] });
  await alice.posts.sharePublic({ rideId: 'a2', ride: rideToShare({ ...RIDE, start: START + 86_400_000, name: 'Second' }), samples: [] });
  await alice.posts.unshare('a1');

  // the reader uses the same relay (shared fake network)
  const bobSk = generateSecretKey();
  const bob = createSharingController({ storage: memoryStorage(), getSecretKey: () => bobSk, WebSocketImpl: alice.net.WebSocketImpl, fetchImpl: alice.store.fetchImpl });
  bob.setEndpoints({ relays: [RELAY] });
  const bobPosts = createSharePosts({ sharing: bob, storage: memoryStorage(), getFollows: () => [alicePk] });
  const feed = await bobPosts.feed();
  assert.deepEqual(feed.map((p) => p.title), ['Second']);
  assert.equal(feed[0].pubkey, alicePk);

  const nobody = createSharePosts({ sharing: bob, storage: memoryStorage(), getFollows: () => [] });
  assert.deepEqual(await nobody.feed(), []);
  await bob.close();
  await alice.sharing.close();
});

test('redact: each stream of the file has its own switch; thresholds and gear only with theirs', () => {
  const ride = rideToShare(RIDE, {
    laps: [{ start: 0, end: 600, trigger: 'manual' }, { start: 600, end: 1800 }], pauses: [{ start: 900, end: 960 }],
    thresholds: { ftpW: 250, cpW: 240, wPrimeJ: 20000, lthrBpm: 165, paceSPerKm: 999999 }, gear: 'Grey gravel bike',
  });
  const s = defaultShareSettings();
  const as = (cats) => redactForShare(ride, track(), 'circle', { ...s, categories: { ...s.categories, circle: { ...s.categories.circle, ...cats } } });
  const def = as({});
  assert.equal(def.summary.thresholds, undefined, 'thresholds are off by default');
  assert.equal(def.summary.gear, undefined, 'and so is the bike');
  assert.equal(def.laps.length, 2, 'laps go to circles by default');
  assert.deepEqual(def.pauses, [{ start: 900, end: 960 }]);
  assert.ok(!('altitude' in def.samples[0]), 'elevation is off by default');

  const all = as({ thresholds: true, gear: true, sensors: true, elevation: true });
  assert.deepEqual(all.summary.thresholds, { ftpW: 250, cpW: 240, wPrimeJ: 20000, lthrBpm: 165 }, 'an impossible pace is dropped');
  assert.equal(all.summary.gear, 'Grey gravel bike');
  assert.deepEqual([all.samples[5].smo2, all.samples[5].temperature, all.samples[5].altitude], [60, 18, 300.05]);
  assert.ok(!('lat' in all.samples[5]), 'elevation without the route');

  const noPower = as({ thresholds: true, power: false });
  assert.deepEqual(noPower.summary.thresholds, { lthrBpm: 165 }, 'no FTP without power');
  const bare = as({ cadence: false, speed: false, laps: false });
  assert.deepEqual(Object.keys(bare.samples[0]).sort(), ['heartRate', 'power', 't']);
  assert.deepEqual(bare.laps, []);
  // with the route on, altitude is cut where the position is
  const route = as({ gps: true, elevation: true });
  assert.ok(!('altitude' in route.samples[0]) && 'altitude' in route.samples[900]);
});

test('the shared file carries pauses, laps and the extra streams, and reads back with them', () => {
  const ride = rideToShare(RIDE, { laps: [{ start: 0, end: 600, trigger: 'manual' }, { start: 600, end: 1800 }], pauses: [{ start: 900, end: 960 }] });
  const s = defaultShareSettings();
  const r = redactForShare(ride, track(), 'circle', { ...s, categories: { ...s.categories, circle: { ...s.categories.circle, sensors: true } } });
  const back = readRide(new DataView(redactedFit(r).buffer));
  assert.deepEqual(back.pauses.map((p) => [p.start, p.end]), [[900, 960]]);
  assert.equal(back.laps.length, 2);
  assert.equal(back.laps[0].trigger, 'manual');
  assert.equal(back.samples[100].smo2, 60);
  assert.equal(back.samples[100].temperature, 18);
  assert.equal(back.samples[100].cadence, 90);
});

test('a shared run stays a run: the app\'s "run" and Garmin\'s names go to their sport, in the summary and the file', async () => {
  const { shareSport } = await import('../src/daft-protocol/share-privacy.js');
  assert.deepEqual(['run', 'trail_running', 'Treadmill Running', 'virtual_ride', 'walk', 'open_water_swimming', '', 'yoga'].map(shareSport),
    ['running', 'running', 'running', 'cycling', 'walking', 'swimming', 'cycling', 'other']);
  const s = defaultShareSettings();
  const run = redactForShare(rideToShare({ ...RIDE, sport: 'run' }), track().map((x) => ({ ...x, cadence: 85 })), 'circle', s);
  assert.equal(run.summary.sport, 'running');
  const back = readRide(new DataView(redactedFit(run).buffer));
  assert.equal(back.sport, 'running', 'the file says running too');
  assert.equal(back.samples[10].cadence, 85, 'cadence stays in the file\'s own unit (strides a minute)');
  const other = redactForShare(rideToShare({ ...RIDE, sport: 'yoga' }), track(), 'circle', s);
  assert.equal(readRide(new DataView(redactedFit(other).buffer)).samples.length > 0, true, 'a sport FIT has no name for still encodes');
});

test('a shared run keeps its workout (pace targets), so a circle partner can grade it again', () => {
  const s = defaultShareSettings();
  const run = redactForShare(rideToShare({ ...RIDE, sport: 'run' }), track().map((x) => ({ ...x, power: null })), 'circle', s);
  const workout = { meta: { name: 'Track reps' }, intervals: [{ duration: 600, steps: [{ duration: 600, power: 0.75 }] }, { duration: 300, steps: [{ duration: 300, power: 1.05 }] }] };
  const back = readRide(new DataView(redactedFit(run, { workout }).buffer));
  assert.equal(back.sport, 'running');
  assert.deepEqual(back.workout?.intervals.map((i) => i.duration), [600, 300]);
});

test('feed and parser reject unsigned/forged events, tampered verifiedSymbol events, unsafe imeta URLs, and unfollowed deletions', async () => {
  const { verifyEvent } = await import('nostr-tools/pure');
  const aliceSk = generateSecretKey();
  const alicePk = getPublicKey(aliceSk);
  const strangerSk = generateSecretKey();
  const strangerPk = getPublicKey(strangerSk);
  const sha = 'b'.repeat(64);
  const validEv = finalizeEvent({
    kind: 1301,
    created_at: 1_765_000_000,
    content: 'Alice ride',
    tags: [['d', 'r1'], ['title', 'Alice ride'], ['exercise', 'cycling'], ['imeta', `url https://blossom.mine.test/${sha}`, 'm application/vnd.ant.fit', `x ${sha}`, 'size 10']],
  }, aliceSk);
  assert.equal(verifyEvent(validEv), true);

  // Tampered event carrying cached verifiedSymbol must still fail parseWorkoutRecord
  const tampered = { ...validEv, tags: [['d', 'r1'], ['title', 'Tampered'], ['exercise', 'cycling']] };
  assert.equal(parseWorkoutRecord(tampered), null);
  assert.equal(parseWorkoutRecord({ ...validEv, sig: '0'.repeat(128) }), null);

  // Unsafe imeta URLs are ignored (file comes back null), while https and loopback http pass
  const httpEvilEv = finalizeEvent({
    kind: 1301, created_at: 1_765_000_001, content: 'x',
    tags: [['title', 'Bad URL'], ['exercise', 'cycling'], ['imeta', 'url http://evil.example/blob', 'm application/vnd.ant.fit', `x ${sha}`, 'size 10']],
  }, aliceSk);
  assert.equal(parseWorkoutRecord(httpEvilEv).file, null);

  const localHttpEv = finalizeEvent({
    kind: 1301, created_at: 1_765_000_002, content: 'x',
    tags: [['title', 'Local'], ['exercise', 'cycling'], ['imeta', `url http://127.0.0.1:8080/${sha}`, 'm application/vnd.ant.fit', `x ${sha}`, 'size 10']],
  }, aliceSk);
  assert.equal(parseWorkoutRecord(localHttpEv).file.url, `http://127.0.0.1:8080/${sha}`);

  // Hostile relay returning unfollowed pubkey, wrong kind, forged event, and forged deletion
  const strangerEv = finalizeEvent({ kind: 1301, created_at: 1_765_000_010, content: 'stranger', tags: [['title', 'Stranger']] }, strangerSk);
  const wrongKindEv = finalizeEvent({ kind: 1, created_at: 1_765_000_011, content: 'note', tags: [['title', 'Note']] }, aliceSk);
  const forgedDel = { ...finalizeEvent({ kind: 5, created_at: 1_765_000_020, content: '', tags: [['e', validEv.id]] }, aliceSk), created_at: 1_765_000_999 };
  const strangerDel = finalizeEvent({ kind: 5, created_at: 1_765_000_021, content: '', tags: [['e', validEv.id]] }, strangerSk);

  const maliciousSharing = {
    async query(filters) {
      if (filters[0].kinds.includes(1301)) return [validEv, tampered, strangerEv, wrongKindEv];
      if (filters[0].kinds.includes(5)) return [forgedDel, strangerDel];
      return [];
    },
  };
  const posts = createSharePosts({ sharing: maliciousSharing, storage: memoryStorage(), getFollows: () => [alicePk] });
  const list = await posts.feed();
  assert.deepEqual(list.map((p) => p.title), ['Alice ride']);
  assert.equal(strangerPk !== alicePk, true);
});

