// Phase 9b Batch 2: invites (QR capacity, offline join), witnessing in a
// circle gated on the encrypted .fit and a passing re-grade, 2-witness
// promotion, and the phone carrying out a computer's sign requests.
import test from 'node:test';
import assert from 'node:assert/strict';
import { finalizeEvent, generateSecretKey, getPublicKey } from 'nostr-tools/pure';
import jsQR from 'jsqr';
import { createSharingController } from '../src/daft-backend/sharing.js';
import { createSharePosts, rideToShare } from '../src/daft-backend/share-posts.js';
import { createShareCircles } from '../src/daft-backend/share-circles.js';
import { createClubs } from '../src/daft-backend/clubs.js';
import { createChallenges } from '../src/daft-backend/challenges.js';
import { createWitnessing } from '../src/daft-backend/witness.js';
import { createSignRequests } from '../src/daft-backend/sign-requests.js';
import { gradeRide, gradeRideV2 } from '../src/daft-backend/challenge-grader.js';
import { qrMatrix } from '../src/daft-backend/qr-code.js';
import { localActivity } from '../src/fit/local-activity.js';
import { readRide } from '../src/training/fit-records.js';
import { buildChallengeTemplate, canonicalProof, encodePolyline, inviteLink, readInviteLink, workoutStepsSha256 } from '../src/daft-protocol/challenges.js';
import { wrapCircleMessage } from '../src/daft-protocol/circles.js';
import { createFakeRelays, createFakeBlossom, memoryStorage } from './share-fakes.mjs';

const RELAY = 'wss://relay.mine.test';
const BLOSSOM = 'https://blossom.mine.test';
const START = Date.UTC(2026, 11, 7, 9, 0, 0);
const FTP = 250;
const RULES = { title: 'Threshold reps', tier: 'silver', sport: 'cycling', minDurationS: 1800, minCompliancePct: 85 };

// a synthetic .fit: 5 min easy, 4 × (4 min at 300 W, 2 min easy), 5 min easy, with the workout in the file
function syntheticFit({ watts = () => 300 } = {}) {
  const intervals = [{ duration: 300, steps: [{ duration: 300, power: 150 }] }];
  for (let r = 0; r < 4; r++) intervals.push({ duration: 240, steps: [{ duration: 240, power: 300 }] }, { duration: 120, steps: [{ duration: 120, power: 150 }] });
  intervals.push({ duration: 300, steps: [{ duration: 300, power: 150 }] });
  const records = [];
  let rep = -1;
  for (const iv of intervals) {
    const work = iv.steps[0].power === 300;
    if (work) rep++;
    for (let i = 0; i < iv.duration; i++) {
      const t = records.length;
      records.push({ timestamp: START + t * 1000, power: work ? watts(rep) : 150, heartRate: 140 + (work ? 20 : 0), cadence: 90, speed: 9, distance: t * 9, lat: 45.19, lon: 5.72 });
    }
  }
  const view = localActivity.encode({ records, sport: 'cycling', ftp: FTP, workout: { meta: { name: 'Reps' }, intervals } });
  const bytes = new Uint8Array(view.buffer, view.byteOffset, view.byteLength).slice();
  return { bytes, ride: readRide(new DataView(bytes.buffer)) };
}

function world() {
  const net = createFakeRelays();
  const store = createFakeBlossom();
  const people = [];
  function person() {
    const sk = generateSecretKey(), pk = getPublicKey(sk);
    const storage = memoryStorage();
    const sharing = createSharingController({ storage, getSecretKey: () => sk, WebSocketImpl: net.WebSocketImpl, fetchImpl: store.fetchImpl });
    sharing.setEndpoints({ relays: [RELAY], blossom: [BLOSSOM] });
    const posts = createSharePosts({ sharing, storage });
    const extraPeers = new Set();
    const p = { sk, pk, storage, sharing, extraPeers };
    p.clubs = createClubs({ storage, sharing, getSecretKey: () => sk, getPubkey: () => pk });
    p.circles = createShareCircles({ sharing, storage, getSecretKey: () => sk, getPubkey: () => pk, getSettings: posts.getSettings,
      onWitness: (m) => p.challenges.takeWitness(m) });
    p.challenges = createChallenges({ storage, sharing, clubs: p.clubs, getPubkey: () => pk,
      getKnownPeers: () => new Set([...p.circles.peers(), ...extraPeers]) });
    p.witnessing = createWitnessing({ circles: p.circles, challenges: p.challenges, getSecretKey: () => sk, getPubkey: () => pk, readRide });
    people.push(p);
    return p;
  }
  return { net, store, person, close: () => Promise.all(people.map((p) => p.sharing.close())) };
}

/** Ana owns a circle with Ben and Cleo (no mutual approval, for brevity). */
async function circleOfThree(w) {
  const ana = w.person(), ben = w.person(), cleo = w.person();
  const circle = await ana.circles.create({ name: 'Tuesday crew', mutual: false });
  for (const p of [ben, cleo]) {
    await ana.circles.invite(circle.id, p.pk);
    await p.circles.sync();
    await p.circles.accept(p.circles.invites()[0]);
    await ana.circles.sync();
  }
  for (const p of [ben, cleo]) await p.circles.sync();
  return { ana, ben, cleo, circle };
}

/** Ana grades and claims a ride, then shares it in the circle with its claim. */
async function claimAndShare({ ana, circle, def, fit = syntheticFit(), withFile = true, proofEdit = (j) => j, rideId = 'r1' }) {
  const graded = gradeRide({ ride: fit.ride, fitBytes: fit.bytes, rules: def.rules, athlete: { ftp: FTP } });
  assert.ok(graded.pass, `graded: ${graded.reasons}`);
  const award = await ana.challenges.claim({ coordinate: def.coordinate, graded });
  const summary = rideToShare({ start: START, name: 'Reps', sport: 'cycling', duration: fit.ride.samples.length, avgPower: 220 });
  await ana.circles.share({ circle: circle.id, rideId, ride: summary, samples: fit.ride.samples, withFile,
    claim: { coordinate: def.coordinate, proof: proofEdit(award.proofJson) }, workout: fit.ride.workout, ftp: FTP });
  return award;
}

test('QR: invite links up to 520 bytes render and scan back exactly; longer is refused', () => {
  const decode = (text, scale) => {
    const m = qrMatrix(text);
    const margin = 4, n = (m.length + margin * 2) * scale;
    const px = new Uint8ClampedArray(n * n * 4).fill(255);
    for (let r = 0; r < m.length; r++) for (let c = 0; c < m.length; c++) if (m[r][c]) {
      for (let y = 0; y < scale; y++) for (let x = 0; x < scale; x++) {
        const i = (((r + margin) * scale + y) * n + (c + margin) * scale + x) * 4;
        px[i] = px[i + 1] = px[i + 2] = 0;
      }
    }
    return { version: (m.length - 17) / 4, data: jsQR(px, n, n)?.data };
  };
  for (const len of [150, 271, 272, 400, 461, 520]) {
    const text = `daftfit://challenge?${'Ab9_-'.repeat(120)}`.slice(0, len);
    for (const scale of [3, 6]) assert.equal(decode(text, scale).data, text, `${len} bytes at ${scale}px`);
  }
  assert.equal(decode('x'.repeat(272), 4).version, 11, 'past the old 271-byte cap');
  assert.throws(() => qrMatrix('x'.repeat(521)), /Too long/);

  // the longest challenge the builder allows fits, and scans back to the signed event
  const club = generateSecretKey();
  const big = finalizeEvent(buildChallengeTemplate({ id: '0123456789abcdef', title: 'é'.repeat(32), description: 'ü'.repeat(60), tier: 'signature',
    sport: 'multisport', minDurationS: 86_400, minDistanceM: 1_000_000, minClimbM: 20_000, minSessions: 60, windowDays: 365, minCompliancePct: 100, maxDriftTenths: 500,
    unlocks: 'fedcba9876543210', emblem: { shape: 'chevron', color: '#123abc' }, steps: Array.from({ length: 16 }, () => ({ durationS: 7200, pct: 200 })) }, 1_796_000_000), club);
  const link = inviteLink(big);
  assert.ok(link.length <= 520, `${link.length} bytes`);
  assert.equal(readInviteLink(decode(link, 4).data).challenge.event.id, big.id);
});

test('offline join: a club card and a challenge from their links, checked on a fresh copy', async () => {
  const w = world();
  const club = w.person(), ana = w.person();
  const { event: card, link: clubLink } = await club.challenges.createClub({ name: 'Grenoble CC', emblem: { shape: 'shield', color: '#0055aa' } });
  const def = await club.challenges.create({ ...RULES, id: 'aaaaaaaaaaaaaaaa' });
  const challengeLink = inviteLink(def.event);

  ana.sharing.setEndpoints({ relays: ['wss://down.mine.test'], blossom: [] });   // nothing answers
  const preview = ana.challenges.openInvite(clubLink);
  assert.deepEqual([preview.type, preview.club.card.name, preview.club.issuer], ['club', 'Grenoble CC', club.pk]);
  assert.equal(ana.clubs.list().length, 0, 'a preview changes nothing');
  const joined = await ana.challenges.acceptInvite(clubLink);
  assert.deepEqual(joined.challenges, []);
  assert.ok(ana.clubs.isClub(club.pk));
  assert.equal(ana.clubs.list()[0].name, 'Grenoble CC');
  const got = await ana.challenges.acceptInvite(challengeLink);
  assert.equal(got.challenge.coordinate, def.coordinate);
  assert.equal(ana.challenges.definition(def.coordinate).rules.minCompliancePct, 85);

  // a tampered link fails its signature, even right after a good copy of the same event was verified
  const data = challengeLink.slice('daftfit://challenge?'.length);
  const bytes = Buffer.from(data, 'base64url');
  bytes[bytes.length - 1] ^= 1;
  assert.equal(readInviteLink(`daftfit://challenge?${bytes.toString('base64url')}`), null);
  assert.equal(readInviteLink(clubLink.replace('club?', 'challenge?')), null);
  await assert.rejects(ana.challenges.acceptInvite('daftfit://club?AAAA'), /not valid/);
  assert.equal(card.kind, 30078);
  await w.close();
});

test('Verify: offered only with the encrypted .fit and a passing re-grade; 2 known witnesses make it Circle Verified', async () => {
  const w = world();
  const { ana, ben, cleo, circle } = await circleOfThree(w);
  const def = await ana.challenges.create(RULES);
  for (const p of [ben, cleo]) p.challenges.keepDefinition(def.event);
  const award = await claimAndShare({ ana, circle, def });

  const [post] = await ben.circles.feed(circle.id);
  assert.ok(post.payload.claim && post.payload.file);
  assert.equal(ben.witnessing.canVerify(post), false, 'nothing offered before the re-grade');
  assert.equal(await ben.witnessing.check(post), 'ok');
  assert.equal(ben.witnessing.canVerify(post), true);
  assert.equal(await ana.witnessing.check((await ana.circles.feed(circle.id))[0]), 'own-ride');

  await ben.witnessing.verify(post);
  await ana.circles.sync();
  let mine = ana.challenges.awards({ athlete: ana.pk });
  assert.equal(mine.length, 1, 'the older copy is replaced, not kept beside');
  assert.deepEqual(mine[0].witnesses.map((x) => x.pubkey), [ben.pk]);
  assert.equal(mine[0].trust, 'personal', 'one witness is not enough');
  assert.notEqual(mine[0].id, award.id);

  await cleo.witnessing.verify((await cleo.circles.feed(circle.id))[0]);
  await ana.circles.sync();
  mine = ana.challenges.awards({ athlete: ana.pk });
  assert.deepEqual(mine[0].witnesses.map((x) => x.pubkey).sort(), [ben.pk, cleo.pk].sort());
  assert.equal(mine[0].trust, 'peer_witnessed');
  assert.equal(mine[0].proofJson, award.proofJson, 'the proof never changes');

  // a viewer outside the circle: Circle Verified only once they know both witnesses
  const dana = w.person();
  dana.challenges.keepDefinition(def.event);
  const seen = dana.challenges.keepAward(mine[0].event);
  const trust = () => dana.challenges.awards().find((a) => a.id === seen.id).trust;
  assert.equal(trust(), 'personal');
  dana.extraPeers.add(ben.pk);
  dana.extraPeers.add(cleo.pk);
  assert.equal(trust(), 'peer_witnessed');

  // the older award was deleted on the relay
  const deletions = w.net.wire.map((m) => JSON.parse(m)).filter((m) => m[0] === 'EVENT' && m[1]?.kind === 5 && m[1].pubkey === ana.pk);
  assert.ok(deletions.some((d) => d[1].tags.some((t) => t[0] === 'e' && t[1] === award.id)));
  await w.close();
});

test('no Verify without the file, when the copy fails the challenge, or when the claim was changed', async () => {
  const w = world();
  const { ana, ben, circle } = await circleOfThree(w);
  const def = await ana.challenges.create(RULES);
  ben.challenges.keepDefinition(def.event);

  await claimAndShare({ ana, circle, def, withFile: false, rideId: 'nofile' });
  let [post] = await ben.circles.feed(circle.id);
  assert.equal(await ben.witnessing.check(post), 'no-file');
  assert.equal(ben.witnessing.canVerify(post), false);
  await assert.rejects(ben.witnessing.verify(post), /no-file/);

  await claimAndShare({ ana, circle, def, rideId: 'changed', proofEdit: (j) => j.replace(/"duration_s":\d+/, '"duration_s":9999') });
  post = (await ben.circles.feed(circle.id)).find((p) => p.payload.file);
  assert.equal(await ben.witnessing.check(post), 'does-not-match');

  // the circle gets no power or heart rate: the copy can't pass a compliance goal
  ana.circles.setCategories(circle.id, { powerHr: false });
  await claimAndShare({ ana, circle, def, rideId: 'nopower' });
  post = (await ben.circles.feed(circle.id)).find((p) => p.payload.file && !p.payload.file.sha256.startsWith(post.payload.file.sha256));
  assert.equal(await ben.witnessing.check(post), 'did-not-pass');

  // a challenge Ben doesn't have
  const other = w.person();
  const unknown = await other.challenges.create({ ...RULES, id: 'bbbbbbbbbbbbbbbb' });
  ana.challenges.keepDefinition(unknown.event);
  ana.circles.setCategories(circle.id, null);
  await claimAndShare({ ana, circle, def: unknown, rideId: 'unknown' });
  post = (await ben.circles.feed(circle.id)).find((p) => p.payload.claim.coordinate === unknown.coordinate);
  assert.equal(await ben.witnessing.check(post), 'unknown-challenge');
  await w.close();
});

test('witness marks from outside the circle, or that do not check out, are ignored', async () => {
  const w = world();
  const { ana, ben, circle } = await circleOfThree(w);
  const def = await ana.challenges.create(RULES);
  const award = await claimAndShare({ ana, circle, def });
  const outsider = generateSecretKey();
  const { signWitness } = await import('../src/daft-protocol/challenges.js');
  const sig = signWitness(outsider, ana.pk, def.coordinate, award.proofJson);
  await ana.sharing.publishSigned(wrapCircleMessage({ t: 'witness', circle: circle.id, coordinate: def.coordinate, proof: award.proofJson, sig }, outsider, ana.pk, Math.floor(Date.now() / 1000)));
  // Ben's mark over a different proof
  const bad = signWitness(ben.sk, ana.pk, def.coordinate, award.proofJson.replace('"v":1', '"v":2'));
  await ben.sharing.publishSigned(wrapCircleMessage({ t: 'witness', circle: circle.id, coordinate: def.coordinate, proof: award.proofJson, sig: bad }, ben.sk, ana.pk, Math.floor(Date.now() / 1000)));
  await ana.circles.sync();
  assert.deepEqual(ana.challenges.awards({ athlete: ana.pk })[0].witnesses, []);
  await w.close();
});

test('the phone carries out a computer\'s request only after the rider confirms, grading its own copy', async () => {
  const w = world();
  const { ana, ben, circle } = await circleOfThree(w);
  const def = await ana.challenges.create(RULES);
  ben.challenges.keepDefinition(def.event);
  const fit = syntheticFit();
  const dropped = [];
  const phone = (p, rides) => createSignRequests({ challenges: p.challenges, circles: p.circles, witnessing: p.witnessing,
    loadRide: async (id) => rides[id] ?? null, athlete: () => ({ ftp: FTP }), drop: async (id) => { dropped.push(id); } });

  // claim: the phone grades its own copy; a ride that misses the goal is not claimed
  const anaPhone = phone(ana, { good: fit, short: syntheticFit({ watts: (r) => (r < 2 ? 330 : 300) }) });
  const missed = await anaPhone.confirm({ id: 'q1', type: 'claim', coordinate: def.coordinate, rideId: 'short' });
  assert.deepEqual([missed.passed, missed.reasons], [false, ['compliance']]);
  const claimed = await anaPhone.confirm({ id: 'q2', type: 'claim', coordinate: def.coordinate, rideId: 'good' });
  assert.equal(claimed.award.athlete, ana.pk);
  await assert.rejects(anaPhone.confirm({ id: 'q3', type: 'claim', coordinate: def.coordinate, rideId: 'gone' }), /does not have that ride/);

  // challenge: published under the rider's key
  const made = await anaPhone.confirm({ id: 'q4', type: 'challenge', rules: { ...RULES, id: 'cccccccccccccccc', title: 'From the laptop' } });
  assert.equal(made.challenge.issuer, ana.pk);

  // witness: the phone re-grades the circle's file before signing
  await ana.circles.share({ circle: circle.id, rideId: 'good', ride: rideToShare({ start: START, name: 'Reps', sport: 'cycling', duration: 2040 }),
    samples: fit.ride.samples, withFile: true, claim: { coordinate: def.coordinate, proof: claimed.award.proofJson }, workout: fit.ride.workout, ftp: FTP });
  const [post] = await ben.circles.feed(circle.id);
  const benPhone = phone(ben, {});
  const marked = await benPhone.confirm({ id: 'q5', type: 'witness', circle: circle.id, post: post.post });
  assert.equal(marked.mark.proof, claimed.award.proofJson);
  await ana.circles.sync();
  assert.deepEqual(ana.challenges.awards({ athlete: ana.pk }).find((a) => a.coordinate === def.coordinate).witnesses.map((x) => x.pubkey), [ben.pk]);

  await benPhone.decline({ id: 'q6' });
  assert.deepEqual(dropped, ['q1', 'q2', 'q4', 'q5', 'q6'], 'answered requests are dropped; a failed one stays');
  assert.doesNotMatch(JSON.stringify(w.net.wire), /45\.19|5\.72/, 'GPS is off for circles: no position left the device');
  await w.close();
});

test('Verify (Studio v2): segment, best_effort, and workout re-grade; tampered metrics, totals/quests, and version mismatch fail', async () => {
  const { segmentFromTrack } = await import('../src/daft-backend/segment-matcher.js');
  const w = world();
  const { ana, ben, circle } = await circleOfThree(w);

  // Build a cycling ride matching both a 1 km straight segment (past default 500 m privacy trim) and a structured power workout
  const pts = Array.from({ length: 41 }, (_, i) => ({ lat: 45.1 + (600 + i * 25) / 111_195, lon: 5.7 }));
  const seg = segmentFromTrack(pts);
  const steps = [{ d: 60, from: 60 }, { d: 120, from: 120 }, { d: 120, from: 60 }];
  const intervals = steps.map((st) => ({ duration: st.d, steps: [{ duration: st.d, power: Math.round((st.from / 100) * FTP) }] }));
  const records = [];
  for (const iv of intervals) {
    for (let i = 0; i < iv.duration; i++) {
      const t = records.length;
      records.push({
        timestamp: START + t * 1000,
        power: iv.steps[0].power,
        heartRate: 145,
        cadence: 90,
        speed: 10,
        distance: t * 10,
        lat: 45.1 + (t * 10) / 111_195,
        lon: 5.7,
      });
    }
  }
  const view = localActivity.encode({ records, sport: 'cycling', ftp: FTP, workout: { meta: { name: 'V2' }, intervals } });
  const bytes = new Uint8Array(view.buffer, view.byteOffset, view.byteLength).slice();
  const ride = readRide(new DataView(bytes.buffer));

  const segDef = await ana.challenges.createV2({
    id: 'd1d1d1d1d1d1d1d1', title: 'Climb V2', sport: 'cycling',
    spec: {
      v: 2, gv: 2,
      block: {
        kind: 'segment', polyline: seg.polyline, lengthM: seg.lengthM,
        startBearingDeg: seg.startBearingDeg, finishBearingDeg: seg.finishBearingDeg,
        gateM: seg.gateM, corridorM: seg.corridorM, minCoveragePct: seg.minCoveragePct,
        medals: { bronze: 150, silver: 120, gold: 105 },
      },
    },
  });
  const effortDef = await ana.challenges.createV2({
    id: 'e2e2e2e2e2e2e2e2', title: 'Peak 2m Power', sport: 'cycling',
    spec: { v: 2, gv: 2, block: { kind: 'best_effort', scale: 'absolute', metric: 'power_w', targetWindow: 120, medals: { bronze: 250, silver: 280, gold: 295 } } },
  });
  const workDef = await ana.challenges.createV2({
    id: 'f3f3f3f3f3f3f3f3', title: 'Workout V2', sport: 'cycling',
    spec: { v: 2, gv: 2, block: { kind: 'workout', scale: 'personal', targetType: 'power', steps, workoutSha256: workoutStepsSha256(steps), medals: { bronze: 70, silver: 85, gold: 95 } } },
  });
  const totalsDef = await ana.challenges.createV2({
    id: 'a4a4a4a4a4a4a4a4', title: 'Totals V2', sport: 'cycling',
    spec: { v: 2, gv: 2, block: { kind: 'totals', metric: 'distance_m', medals: { gold: 1000 } } },
  });
  const questDef = await ana.challenges.createV2({
    id: 'b5b5b5b5b5b5b5b5', title: 'Quest V2', sport: 'cycling',
    spec: { v: 2, gv: 2, block: { kind: 'quest', mode: 'all', parts: [effortDef.coordinate, workDef.coordinate], medalRule: 'lowest' } },
  });
  for (const def of [segDef, effortDef, workDef, totalsDef, questDef]) ben.challenges.keepDefinition(def.event);

  ana.circles.setCategories(circle.id, { gps: true, powerHr: true });
  const summary = rideToShare({ start: START, name: 'V2 ride', sport: 'cycling', duration: ride.samples.length, avgPower: 225 });
  const seenPosts = new Set();
  const shareClaim = async (def, proofObj, { withFile = true, rid = def.coordinate, samples = ride.samples, workout = ride.workout } = {}) => {
    const proof = canonicalProof(proofObj);
    await ana.circles.share({ circle: circle.id, rideId: rid, ride: summary, samples, withFile, claim: { coordinate: def.coordinate, proof }, workout, ftp: FTP });
    const feed = await ben.circles.feed(circle.id);
    const post = feed.find((p) => !seenPosts.has(p.post) && p.payload.claim?.proof === proof && p.payload.claim?.coordinate === def.coordinate);
    if (post) seenPosts.add(post.post);
    return post;
  };

  // Valid segment, best_effort, and workout claims pass and can be verified
  const gSeg = gradeRideV2({ ride, fitBytes: bytes, sport: 'cycling', spec: segDef.spec, athlete: { ftp: FTP } });
  const gEffort = gradeRideV2({ ride, fitBytes: bytes, sport: 'cycling', spec: effortDef.spec, athlete: { ftp: FTP } });
  const gWork = gradeRideV2({ ride, fitBytes: bytes, sport: 'cycling', spec: workDef.spec, athlete: { ftp: FTP } });
  assert.ok(gSeg.pass && gEffort.pass && gWork.pass);

  for (const [def, g] of [[segDef, gSeg], [effortDef, gEffort], [workDef, gWork]]) {
    const post = await shareClaim(def, g.proof, { rid: `ok-${def.coordinate}` });
    assert.equal(await ben.witnessing.check(post), 'ok', `valid ${def.spec.block.kind}`);
    await ben.witnessing.verify(post);
  }

  // Tampered medal, segment_time_s, best_value, omitted v2 field, v1 proof against v2 def
  assert.equal(await ben.witnessing.check(await shareClaim(segDef, { ...gSeg.proof, medal: 'silver' }, { rid: 'bad-medal' })), 'does-not-match');
  assert.equal(await ben.witnessing.check(await shareClaim(segDef, { ...gSeg.proof, segment_time_s: gSeg.proof.segment_time_s - 25 }, { rid: 'bad-seg' })), 'does-not-match');
  assert.equal(await ben.witnessing.check(await shareClaim(effortDef, { ...gEffort.proof, best_value: gEffort.proof.best_value + 40 }, { rid: 'bad-effort' })), 'does-not-match');
  const { best_value: _omitted, ...noBest } = gEffort.proof;
  assert.equal(await ben.witnessing.check(await shareClaim(effortDef, noBest, { rid: 'omit-v2' })), 'does-not-match');
  const v1Proof = { v: 1, fit_sha256_prefix: gWork.proof.fit_sha256_prefix, completed_at: gWork.proof.completed_at, duration_s: gWork.proof.duration_s, compliance_pct: 100, cardiac_drift_pct: null, min_w_bal_pct: null };
  assert.equal(await ben.witnessing.check(await shareClaim(workDef, v1Proof, { rid: 'v1-on-v2' })), 'does-not-match');

  // Trivial/failing ride returns did-not-pass (e.g., GPS stripped for segment)
  ana.circles.setCategories(circle.id, { gps: false, powerHr: true });
  assert.equal(await ben.witnessing.check(await shareClaim(segDef, gSeg.proof, { rid: 'nogps-seg' })), 'did-not-pass');

  // Totals and Quests span multiple rides and are rejected for single-post witnessing
  const totalsProof = { v: 2, gv: 2, medal: 'gold', fit_sha256_prefix: gEffort.proof.fit_sha256_prefix, completed_at: gEffort.proof.completed_at, duration_s: 240, compliance_pct: null, cardiac_drift_pct: null, min_w_bal_pct: null, total_value: 2400 };
  assert.equal(await ben.witnessing.check(await shareClaim(totalsDef, totalsProof, { rid: 'totals' })), 'does-not-match');
  assert.equal(await ben.witnessing.check(await shareClaim(questDef, gEffort.proof, { rid: 'quest' })), 'does-not-match');

  await w.close();
});

