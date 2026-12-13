// Phase 9b Batch 1: the Clubs list, the three ways an award counts, claiming
// over a relay, removing a club, the Trophy Case, quest stages and secrets.
import test from 'node:test';
import assert from 'node:assert/strict';
import { finalizeEvent, generateSecretKey, getPublicKey } from 'nostr-tools/pure';
import { bytesToHex } from 'nostr-tools/utils';
import { createSharingController } from '../src/daft-backend/sharing.js';
import { createClubs } from '../src/daft-backend/clubs.js';
import { createChallenges, stageWorkout } from '../src/daft-backend/challenges.js';
import { gradeRide } from '../src/daft-backend/challenge-grader.js';
import { canonicalProof, signWitness } from '../src/daft-protocol/challenges.js';
import { createFakeRelays, createFakeBlossom, memoryStorage } from './share-fakes.mjs';

const RELAY = 'wss://relay.mine.test';
const START = Date.UTC(2026, 11, 7, 9, 0, 0);
const STAGE1 = { id: '1111111111111111', title: 'Base: stage 1', tier: 'bronze', sport: 'cycling', minDurationS: 1800, unlocks: '2222222222222222' };
const STAGE2 = { id: '2222222222222222', title: 'Base: stage 2', tier: 'silver', sport: 'cycling', minDurationS: 2700, steps: [{ durationS: 600, pct: 60 }, { durationS: 1200, pct: 88 }] };
const ride = () => ({ start: START, sport: 'cycling', laps: [], pauses: [], workout: null,
  samples: Array.from({ length: 2000 }, (_, t) => ({ t, power: 200, heartRate: 140, lat: 45.2, lon: 5.7 })) });

function world() {
  const net = createFakeRelays();
  const store = createFakeBlossom();
  const people = [];
  function person(storage = memoryStorage(), sk = generateSecretKey()) {
    const sharing = createSharingController({ storage, getSecretKey: () => sk, WebSocketImpl: net.WebSocketImpl, fetchImpl: store.fetchImpl });
    sharing.setEndpoints({ relays: [RELAY], blossom: [] });
    const pk = getPublicKey(sk);
    const peers = new Set();
    const clubs = createClubs({ storage, sharing, getSecretKey: () => sk, getPubkey: () => pk });
    const challenges = createChallenges({ storage, sharing, clubs, getPubkey: () => pk, getKnownPeers: () => peers });
    const p = { sk, pk, storage, sharing, clubs, challenges, peers };
    people.push(p);
    return p;
  }
  return { net, person, close: () => Promise.all(people.map((p) => p.sharing.close())) };
}

test('a club challenge: picked up, graded, claimed; counts as club only while the rider follows the club', async () => {
  const w = world();
  const club = w.person(), ana = w.person();
  const def = await club.challenges.create(STAGE1);
  assert.equal(def.issuer, club.pk);

  // Ana picks it up from the club's servers (a QR code does the same offline)
  const got = await ana.challenges.fetchFrom(club.pk);
  assert.equal(got.length, 1);
  const graded = gradeRide({ ride: ride(), fitBytes: new TextEncoder().encode('fit'), rules: got[0].rules, athlete: { ftp: 250 } });
  const award = await ana.challenges.claim({ coordinate: def.coordinate, graded });
  assert.equal(award.athlete, ana.pk);

  const onRelay = w.net.wire.map((m) => JSON.parse(m)).filter((m) => m[0] === 'EVENT' && m[1]?.kind === 8);
  assert.ok(onRelay.length >= 1, 'the award went to the relay');
  assert.doesNotMatch(JSON.stringify(onRelay), /45\.2|"lat"|"lon"/);

  assert.equal(ana.challenges.awards()[0].trust, 'personal', 'no clubs yet');
  ana.clubs.subscribe({ pubkey: club.pk, name: 'Grenoble CC' });
  assert.equal(ana.challenges.awards()[0].trust, 'curated');
  ana.clubs.unsubscribe(club.pk);
  assert.equal(ana.challenges.awards()[0].trust, 'personal', 'removing the club downgrades at once');
  assert.equal(ana.challenges.awards().length, 1, 'nothing is deleted');

  await assert.rejects(ana.challenges.claim({ coordinate: def.coordinate, graded: { ...graded, pass: false } }), /does not meet/);
  await w.close();
});

test('circle consensus: 2 witnesses the viewer knows; one, or strangers, are not enough', async () => {
  const w = world();
  const ana = w.person(), viewer = w.person();
  const def = await ana.challenges.create({ ...STAGE1, id: '3333333333333333', unlocks: undefined });
  const graded = gradeRide({ ride: ride(), fitBytes: new TextEncoder().encode('fit'), rules: def.rules, athlete: { ftp: 250 } });
  const own = await ana.challenges.claim({ coordinate: def.coordinate, graded });
  const json = canonicalProof(graded.proof);
  const peers = [generateSecretKey(), generateSecretKey(), generateSecretKey()];
  const sig = (sk) => ({ pubkey: getPublicKey(sk), sig: signWitness(sk, ana.pk, def.coordinate, json) });
  const withWitnesses = (list) => {
    const t = own.event;
    return finalizeEvent({ kind: 8, created_at: t.created_at + 1, content: '', tags: [...t.tags, ...list.map((x) => ['witness', x.pubkey, x.sig])] }, ana.sk);
  };
  viewer.challenges.keepDefinition(def.event);
  const two = viewer.challenges.keepAward(withWitnesses([sig(peers[0]), sig(peers[1])]));
  assert.equal(two.witnesses.length, 2);
  const trustOf = () => viewer.challenges.awards({ athlete: ana.pk }).find((a) => a.id === two.id).trust;
  assert.equal(trustOf(), 'personal', 'the viewer knows neither witness');
  viewer.peers.add(getPublicKey(peers[0]));
  assert.equal(trustOf(), 'personal', 'one known witness');
  viewer.peers.add(getPublicKey(peers[1]));
  assert.equal(trustOf(), 'peer_witnessed');
  // the club tier wins over witnesses; removing the club falls back to witnessed, not personal
  viewer.clubs.subscribe({ pubkey: ana.pk });
  assert.equal(trustOf(), 'curated');
  viewer.clubs.unsubscribe(ana.pk);
  assert.equal(trustOf(), 'peer_witnessed');
  await w.close();
});

test('the clubs list syncs only when asked, encrypted; another device of the rider reads it', async () => {
  const w = world();
  const sk = generateSecretKey();
  const phone = w.person(memoryStorage(), sk);
  const club = bytesToHex(generateSecretKey()).slice(0, 64);
  const clubPk = getPublicKey(generateSecretKey());
  phone.clubs.subscribe({ pubkey: clubPk, name: 'Vercors Trail' });
  assert.equal(await phone.clubs.push(), null, 'sync is off by default');
  phone.clubs.setSync(true);
  await phone.clubs.push();
  const wire = JSON.stringify(w.net.wire);
  assert.ok(!wire.includes(clubPk), 'relays never see which clubs');
  assert.ok(!wire.includes('Vercors'));
  assert.ok(!wire.includes(club));

  const laptop = w.person(memoryStorage(), sk);
  laptop.clubs.setSync(true);
  const list = await laptop.clubs.pull();
  assert.deepEqual(list.map((c) => [c.pubkey, c.name]), [[clubPk, 'Vercors Trail']]);
  await w.close();
});

test('Trophy Case takes club awards only; quest stages unlock with their workout at the rider\'s FTP', async () => {
  const w = world();
  const club = w.person(), ana = w.person();
  const s1 = await club.challenges.create(STAGE1);
  const s2 = await club.challenges.create(STAGE2);
  for (const e of [s1.event, s2.event]) ana.challenges.keepDefinition(e);
  const graded = gradeRide({ ride: ride(), fitBytes: new TextEncoder().encode('fit'), rules: s1.rules, athlete: { ftp: 250 } });
  const award = await ana.challenges.claim({ coordinate: s1.coordinate, graded });

  await assert.rejects(ana.challenges.publishTrophyCase([award.id]), /Only club challenges/);
  ana.clubs.subscribe({ pubkey: club.pk });
  const { event } = await ana.challenges.publishTrophyCase([award.id]);
  assert.equal(event.kind, 10008);
  assert.deepEqual(event.tags, [['d', 'profile_badges'], ['a', s1.coordinate], ['e', award.id]]);

  const [unlocked] = ana.challenges.unlockedStages();
  assert.equal(unlocked.nextId, STAGE2.id);
  assert.equal(unlocked.stage.coordinate, s2.coordinate);
  const workout = stageWorkout(unlocked.stage, 280);
  assert.deepEqual(workout.intervals.map((i) => i.steps[0].power), [168, 246]);
  assert.equal(stageWorkout(s1, 280), null, 'a stage without steps has no workout');
  await w.close();
});

test('secrets: nothing with a key in it is signed or stored', async () => {
  const w = world();
  const ana = w.person();
  const nsecLike = 'nsec1' + 'q'.repeat(58);
  await assert.rejects(ana.sharing.publish({ kind: 1, created_at: 1, tags: [], content: nsecLike }), /private key/);
  await assert.rejects(ana.sharing.publishSigned(finalizeEvent({ kind: 1, created_at: 1, tags: [['t', 'Bearer abcdefghijklmnopqrstuvwxyz012345']], content: '' }, ana.sk)), /private key/);
  assert.throws(() => ana.clubs.subscribe({ pubkey: getPublicKey(generateSecretKey()), name: nsecLike }), /private key/);
  await ana.challenges.create({ ...STAGE1, id: '4444444444444444', title: 'Plain title', unlocks: undefined });
  const stored = JSON.stringify([...ana.storage.map.values()]);
  assert.ok(!stored.includes(bytesToHex(ana.sk)));
  await w.close();
});

test("a circle's owner and admins count as organisers the rider follows; never the rider themselves", () => {
  const me = 'a'.repeat(64), owner = 'b'.repeat(64), stranger = 'c'.repeat(64);
  let leaders = new Map([[owner, 'Sunday crew'], [me, 'My circle']]);
  const clubs = createClubs({ storage: memoryStorage(), sharing: null, getPubkey: () => me, getCircleLeaders: () => leaders });
  assert.equal(clubs.isClub(owner), true);
  assert.equal(clubs.nameOf(owner), 'Sunday crew');
  assert.equal(clubs.isClub(me), false, 'nobody vouches for their own challenges');
  assert.equal(clubs.isClub(stranger), false);
  const award = { issuer: owner, athlete: me, witnesses: [] };
  assert.equal(clubs.trustOf(award), 'curated');
  leaders = new Map();   // left the circle, or no longer an admin
  assert.equal(clubs.trustOf(award), 'personal');
  assert.deepEqual(clubs.list(), [], 'circle leaders are not added to the followed list');
});

test('clubs.pull ignores wrong kind, wrong d tag, wrong pubkey, and verifiedSymbol-forged events', async () => {
  const { verifyEvent } = await import('nostr-tools/pure');
  const { sealForSelf } = await import('../src/daft-protocol/circles.js');
  const { CLUBS_LIST_D, FOLLOW_SET_KIND } = await import('../src/daft-protocol/challenges.js');
  const sk = generateSecretKey(), pk = getPublicKey(sk);
  const attackerSk = generateSecretKey();
  const forgedClub = getPublicKey(generateSecretKey());
  const content = sealForSelf([['p', forgedClub, 'Fake Club']], sk);

  const goodLike = finalizeEvent({ kind: FOLLOW_SET_KIND, created_at: 100, tags: [['d', CLUBS_LIST_D]], content }, sk);
  assert.equal(verifyEvent(goodLike), true);
  const forgedTimestamp = { ...goodLike, created_at: 999 }; // tampered after verifyEvent
  const wrongD = finalizeEvent({ kind: FOLLOW_SET_KIND, created_at: 200, tags: [['d', 'other']], content }, sk);
  const wrongKind = finalizeEvent({ kind: 30001, created_at: 300, tags: [['d', CLUBS_LIST_D]], content }, sk);
  const wrongPubkey = finalizeEvent({ kind: FOLLOW_SET_KIND, created_at: 400, tags: [['d', CLUBS_LIST_D]], content }, attackerSk);

  const clubs = createClubs({
    storage: memoryStorage(),
    sharing: { async query() { return [forgedTimestamp, wrongD, wrongKind, wrongPubkey]; } },
    getSecretKey: () => sk,
    getPubkey: () => pk,
  });
  clubs.setSync(true);
  assert.deepEqual(await clubs.pull(), []);
});

