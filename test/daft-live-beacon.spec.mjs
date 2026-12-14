// Phase 9c Batch 1: the live beacon's protocol. Circle tag and key derivation,
// the phone's binding of a session key, building and opening an update, and
// every way an update is refused: wrong epoch, wrong or expired binding, a
// binding not signed by a member, a replayed seq; the privacy rules (zones,
// start trim, switches) and timing (stale points, intervals).
import test from 'node:test';
import assert from 'node:assert/strict';
import { finalizeEvent, generateSecretKey, getPublicKey } from 'nostr-tools/pure';
import {
  newBeaconId, newSessionKey, liveCircleTag, liveConversationKey, liveBindingTemplate, readLiveBinding,
  redactLivePoint, endedLivePoint, buildLiveEvent, signLiveEvent, openLiveEvent,
  isLiveStale, isLiveShown, isLiveSendable, liveIntervalS, LIVE_D_PREFIX, LIVE_EXPIRE_S, LIVE_ENDED_EXPIRE_S,
} from '../src/daft-protocol/live-beacon.js';
import { newEpochKey, newEpochId, newCircleId } from '../src/daft-protocol/circles.js';

const NOW_S = 1_765_000_000;
const NOW_MS = NOW_S * 1000;
const HOME = { lat: 52.09, lon: 5.12, radiusM: 500 };
const RULES = { zones: [HOME], trimM: 300, gps: true, powerHr: true };

function setup() {
  const rider = generateSecretKey();
  const riderPk = getPublicKey(rider);
  const member = getPublicKey(generateSecretKey());
  const circle = newCircleId(), epoch = newEpochId(), key = newEpochKey();
  const beacon = newBeaconId();
  const session = newSessionKey();
  const binding = finalizeEvent(liveBindingTemplate({ beacon, session: session.pubkey, circle, epoch, nowS: NOW_S }), rider);
  const members = [riderPk, member];
  const circleFor = (tag) => (tag === liveCircleTag(key) ? { circle, epoch, key, members } : null);
  const point = (over = {}) => ({ ...redactLivePoint({ t: NOW_MS, lat: 52.2, lon: 5.3, speed: 8.4, power: 240, hr: 150, cadence: 90, dist: 5000, elapsed: 900, sport: 'cycling' }, RULES), seq: 1, ...over });
  const event = (p = point(), opts = {}) => signLiveEvent(buildLiveEvent({ beacon, epochKey: opts.key ?? key, binding: opts.binding ?? binding, point: p, nowS: NOW_S }), opts.secret ?? session.secret);
  return { rider, riderPk, circle, epoch, key, beacon, session, binding, members, circleFor, point, event };
}

test('the circle tag and the conversation key come from the epoch key, change with it, and differ per beacon', () => {
  const k1 = newEpochKey(), k2 = newEpochKey();
  assert.match(liveCircleTag(k1), /^[0-9a-f]{32}$/);
  assert.equal(liveCircleTag(k1), liveCircleTag(k1));
  assert.notEqual(liveCircleTag(k1), liveCircleTag(k2));
  const b1 = newBeaconId(), b2 = newBeaconId();
  assert.equal(liveConversationKey(k1, b1).length, 32);
  assert.notDeepEqual(liveConversationKey(k1, b1), liveConversationKey(k1, b2));
  assert.notDeepEqual(liveConversationKey(k1, b1), liveConversationKey(k2, b1));
  assert.throws(() => liveConversationKey(k1, 'nope'));
});

test('a member opens an update: position, numbers and the rider behind the session key', () => {
  const s = setup();
  const ev = s.event();
  assert.equal(ev.pubkey, s.session.pubkey);
  assert.notEqual(ev.pubkey, s.riderPk);
  assert.equal(ev.tags.find((t) => t[0] === 'd')[1], `${LIVE_D_PREFIX}${s.beacon}`);
  assert.equal(Number(ev.tags.find((t) => t[0] === 'expiration')[1]), NOW_S + LIVE_EXPIRE_S);
  // nothing readable on the relay: no circle id, no rider, no place
  const raw = JSON.stringify(ev);
  for (const secret of [s.circle, s.riderPk, '52.2', s.key]) assert.equal(raw.includes(secret), false);

  const opened = openLiveEvent(ev, { circleFor: s.circleFor, nowS: NOW_S });
  assert.equal(opened.rider, s.riderPk);
  assert.equal(opened.circle, s.circle);
  assert.deepEqual(opened.point.pos, { lat: 52.2, lon: 5.3 });
  assert.equal(opened.point.power, 240);
  assert.equal(opened.point.status, 'live');
});

test('refused: a key from another epoch, a tag we do not hold, a tampered event', () => {
  const s = setup();
  assert.equal(openLiveEvent(s.event(s.point(), { key: newEpochKey() }), { circleFor: s.circleFor, nowS: NOW_S }), null);
  const other = { ...s, circleFor: () => null };
  assert.equal(openLiveEvent(s.event(), { circleFor: other.circleFor, nowS: NOW_S }), null);
  const ev = s.event();
  assert.equal(openLiveEvent({ ...ev, content: ev.content.slice(0, -4) + 'AAAA' }, { circleFor: s.circleFor, nowS: NOW_S }), null);
});

test('refused: a binding for another session, beacon or epoch, one expired, one not signed by a member', () => {
  const s = setup();
  const sign = (over, by = s.rider) => finalizeEvent(liveBindingTemplate({ beacon: s.beacon, session: s.session.pubkey, circle: s.circle, epoch: s.epoch, nowS: NOW_S, ...over }), by);
  const open = (binding) => openLiveEvent(s.event(s.point(), { binding }), { circleFor: s.circleFor, nowS: NOW_S });

  assert.equal(open(sign({ session: getPublicKey(generateSecretKey()) })), null);
  assert.equal(open(sign({ beacon: newBeaconId() })), null);
  assert.equal(open(sign({ epoch: newEpochId() })), null);
  assert.equal(open(sign({ nowS: NOW_S - 13 * 3600 })), null);
  assert.equal(open(sign({}, generateSecretKey())), null);
  // an update signed by anyone but the bound session key
  assert.equal(openLiveEvent(s.event(s.point(), { secret: generateSecretKey() }), { circleFor: s.circleFor, nowS: NOW_S }), null);
  // the binding checks on its own
  assert.equal(readLiveBinding(s.binding, { beacon: s.beacon, circle: s.circle, epoch: s.epoch, members: s.members, nowS: NOW_S }).rider, s.riderPk);
  assert.equal(readLiveBinding(s.binding, { beacon: s.beacon, circle: s.circle, epoch: s.epoch, members: [], nowS: NOW_S }), null);
});

test('a replayed or older seq is ignored', () => {
  const s = setup();
  const lastSeq = () => 5;
  assert.equal(openLiveEvent(s.event(s.point({ seq: 5 })), { circleFor: s.circleFor, lastSeq, nowS: NOW_S }), null);
  assert.equal(openLiveEvent(s.event(s.point({ seq: 4 })), { circleFor: s.circleFor, lastSeq, nowS: NOW_S }), null);
  assert.equal(openLiveEvent(s.event(s.point({ seq: 6 })), { circleFor: s.circleFor, lastSeq, nowS: NOW_S }).point.seq, 6);
});

test('privacy: a zone hides the place but not the ride; the start is trimmed; switches off send nothing of theirs', () => {
  const base = { t: NOW_MS, speed: 8, power: 250, hr: 150, cadence: 90, dist: 5000, elapsed: 600, sport: 'cycling' };
  const inZone = redactLivePoint({ ...base, lat: 52.0905, lon: 5.1205 }, RULES);
  assert.equal(inZone.status, 'hidden');
  assert.equal(inZone.pos, null);
  assert.equal(inZone.power, 250);

  const atStart = redactLivePoint({ ...base, lat: 52.3, lon: 5.4, dist: 120 }, RULES);
  assert.equal(atStart.status, 'hidden');
  assert.equal(atStart.pos, null);

  const noGps = redactLivePoint({ ...base, lat: 52.3, lon: 5.4 }, { ...RULES, gps: false });
  assert.equal(noGps.status, 'live');
  assert.equal(noGps.pos, null);

  const noPower = redactLivePoint({ ...base, lat: 52.3, lon: 5.4 }, { ...RULES, powerHr: false });
  assert.deepEqual([noPower.power, noPower.hr, noPower.cadence], [null, null, null]);
  assert.equal(noPower.speed, 8);

  // indoors: no fix, numbers only
  const indoor = redactLivePoint({ ...base }, RULES);
  assert.equal(indoor.status, 'live');
  assert.equal(indoor.pos, null);

  // positions to 5 decimals (about 1 m)
  assert.deepEqual(redactLivePoint({ ...base, lat: 52.123456789, lon: 5.987654321 }, RULES).pos, { lat: 52.12346, lon: 5.98765 });
});

test('a hidden or ended point that still carries a place is refused by members', () => {
  const s = setup();
  assert.equal(openLiveEvent(s.event({ ...s.point(), status: 'hidden' }), { circleFor: s.circleFor, nowS: NOW_S }), null);
  const ended = s.event(endedLivePoint(2, NOW_MS));
  assert.equal(Number(ended.tags.find((t) => t[0] === 'expiration')[1]), NOW_S + LIVE_ENDED_EXPIRE_S);
  const opened = openLiveEvent(ended, { circleFor: s.circleFor, nowS: NOW_S });
  assert.equal(opened.point.status, 'ended');
  assert.equal(opened.point.pos, null);
});

test('no secret goes out: a payload carrying a private key is refused before encryption', () => {
  const s = setup();
  const bad = { ...s.point(), note: 'nsec1' + 'q'.repeat(58) };
  assert.throws(() => buildLiveEvent({ beacon: s.beacon, epochKey: s.key, binding: s.binding, point: bad, nowS: NOW_S }));
});

test('timing: stale after 60 s, hidden after 10 min, never sent when older than 60 s; 15, 30 or 60 s between updates', () => {
  assert.equal(isLiveStale({ t: NOW_MS - 59_000 }, NOW_MS), false);
  assert.equal(isLiveStale({ t: NOW_MS - 61_000 }, NOW_MS), true);
  assert.equal(isLiveShown({ t: NOW_MS - 9 * 60_000 }, NOW_MS), true);
  assert.equal(isLiveShown({ t: NOW_MS - 11 * 60_000 }, NOW_MS), false);
  assert.equal(isLiveSendable({ t: NOW_MS - 61_000 }, NOW_MS), false);
  assert.equal(liveIntervalS({}), 15);
  assert.equal(liveIntervalS({ background: true }), 30);
  assert.equal(liveIntervalS({ battery: 0.25 }), 30);
  assert.equal(liveIntervalS({ refused: true }), 30);
  assert.equal(liveIntervalS({ battery: 0.1 }), 60);
  assert.equal(liveIntervalS({ stillS: 150 }), 60);
});

test('coach data: cadence, climb, zones and the workout step go only with their switches, and come back as sent', () => {
  const s = setup();
  const sample = { t: NOW_MS, lat: 52.2, lon: 5.3, speed: 8, power: 300, hr: 160, cadence: 92, dist: 5000, elapsed: 900, sport: 'cycling',
    climb: 240, hrZone: 4, powerZone: 5, step: { i: 4, n: 8, left: 80, target: { power: 300, speed: null, cadence: 90, hr: null } } };
  const off = redactLivePoint(sample, { ...RULES, cadence: false });
  assert.deepEqual([off.cadence, off.climb, off.zones, off.step], [null, null, null, null]);
  const on = redactLivePoint(sample, { ...RULES, cadence: true, elevation: true, thresholds: true, plan: true });
  assert.equal(on.cadence, 92);
  assert.equal(on.climb, 240);
  assert.deepEqual(on.zones, { hr: 4, power: 5 });
  assert.deepEqual(on.step, { i: 4, n: 8, left: 80, target: { power: 300, speed: null, cadence: 90, hr: null } });
  // zones need power and heart rate shared too
  assert.equal(redactLivePoint(sample, { ...RULES, powerHr: false, thresholds: true }).zones, null);
  // a step that makes no sense is dropped
  assert.equal(redactLivePoint({ ...sample, step: { i: 9, n: 8 } }, { ...RULES, plan: true }).step, null);

  const opened = openLiveEvent(s.event({ ...on, seq: 1 }), { circleFor: s.circleFor, nowS: NOW_S });
  assert.deepEqual(opened.point.step, on.step);
  assert.deepEqual(opened.point.zones, on.zones);
  assert.equal(opened.point.climb, 240);
});

test('a coached circle gets an update every 5 s in the foreground, never on a low battery or in the background', () => {
  assert.equal(liveIntervalS({ coach: true }), 5);
  assert.equal(liveIntervalS({ coach: true, background: true }), 30);
  assert.equal(liveIntervalS({ coach: true, battery: 0.1 }), 60);
});
