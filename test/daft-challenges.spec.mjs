// Phase 9b Batch 1: challenge definitions, awards, proofs, witnesses and the
// compact form for QR codes.
import test from 'node:test';
import assert from 'node:assert/strict';
import { readdirSync, readFileSync, statSync } from 'node:fs';
import { join } from 'node:path';
import { finalizeEvent, generateSecretKey, getPublicKey } from 'nostr-tools/pure';
import {
  buildAwardTemplate, buildChallengeTemplate, canonicalProof, checkRules, decodeChallenge, encodeChallenge,
  parseAward, parseChallenge, parseProof, signWitness, verifyWitness,
} from '../src/daft-protocol/challenges.js';

const T = 1_796_000_000;
const RULES = {
  id: '0123456789abcdef', title: 'Col de la Croix-de-Fer — 90 min', description: 'Stay steady and on target.',
  tier: 'gold', sport: 'cycling', minDurationS: 5400, minCompliancePct: 85, maxDriftTenths: 50,
  unlocks: 'fedcba9876543210', emblem: { shape: 'hexagon', color: '#d4a017' },
  steps: [{ durationS: 600, pct: 60 }, { durationS: 1200, pct: 90 }, { durationS: 300, pct: 50 }],
};
const PROOF = { v: 1, fit_sha256_prefix: 'a4f9c12e8b03', completed_at: '2026-12-07T10:42:00Z', duration_s: 5400, compliance_pct: 93, cardiac_drift_pct: 3.4, min_w_bal_pct: 28 };

const club = generateSecretKey();
const signed = (rules = RULES, sk = club) => finalizeEvent(buildChallengeTemplate(rules, T), sk);

test('definitions: built in one order, read back, and refused when off', () => {
  const ev = signed();
  const c = parseChallenge(ev);
  assert.equal(c.issuer, getPublicKey(club));
  assert.equal(c.coordinate, `30009:${getPublicKey(club)}:daft.fit:challenge:0123456789abcdef`);
  assert.deepEqual(c.rules, RULES);
  assert.deepEqual(ev.tags.find((t) => t[0] === 'max_drift_pct'), ['max_drift_pct', '5']);
  assert.deepEqual(parseChallenge(signed({ ...RULES, maxDriftTenths: 45 })).rules.maxDriftTenths, 45);

  for (const bad of [{ tier: 'platinum' }, { sport: 'swimming' }, { minCompliancePct: 120 }, { minDurationS: 10 }, { title: '' },
    { title: 'x'.repeat(65) }, { title: 'x'.repeat(33) }, { minDistanceM: 500 }, { minSessions: 3 }, { unlocks: RULES.id }, { emblem: { shape: 'heart', color: '#ffffff' } },
    { steps: [{ durationS: 5, pct: 90 }] }]) {
    assert.throws(() => checkRules({ ...RULES, ...bad }), undefined, JSON.stringify(bad));
  }
  assert.throws(() => checkRules({ id: RULES.id, title: 'Nothing', tier: 'bronze', sport: 'running' }), /at least one goal/);

  // a changed tag breaks the signature; an extra tag isn't ours
  assert.equal(parseChallenge({ ...ev, tags: ev.tags.map((t) => (t[0] === 'min_compliance_pct' ? [t[0], '50'] : t)) }), null);
  const extra = finalizeEvent({ ...buildChallengeTemplate(RULES, T), tags: [...ev.tags, ['image', 'https://x.test/a.png']] }, club);
  assert.equal(parseChallenge(extra), null);
});

test('a checked definition is remembered by its whole content: a tampered copy is still refused', () => {
  const ev = signed();
  assert.ok(parseChallenge(ev));
  assert.ok(parseChallenge({ ...ev }), 'the same event again');
  // same id and signature, other content: each field is part of what was checked
  const sig = ev.sig;
  const badSig = (sig[0] === '0' ? '1' : '0') + sig.slice(1);
  for (const t of [
    { ...ev, tags: ev.tags.map((x) => (x[0] === 'min_compliance_pct' ? [x[0], '50'] : x)) },
    { ...ev, content: `${ev.content} ` },
    { ...ev, created_at: ev.created_at + 1 },
    { ...ev, sig: badSig },
    { ...ev, pubkey: getPublicKey(generateSecretKey()) },
  ]) assert.equal(parseChallenge(t), null);
  assert.ok(parseChallenge(ev), 'the original still reads');
});

test('proofs: one exact string; anything else is refused', () => {
  const json = canonicalProof({ min_w_bal_pct: 28, v: 1, cardiac_drift_pct: 3.4, compliance_pct: 93, duration_s: 5400, completed_at: '2026-12-07T10:42:00Z', fit_sha256_prefix: 'a4f9c12e8b03' });
  assert.equal(json, '{"v":1,"fit_sha256_prefix":"a4f9c12e8b03","completed_at":"2026-12-07T10:42:00Z","duration_s":5400,"compliance_pct":93,"cardiac_drift_pct":3.4,"min_w_bal_pct":28}');
  assert.deepEqual(parseProof(json), PROOF);
  assert.equal(parseProof(json.replace('93', '93.0')), null);
  assert.equal(parseProof(json.replace('{"v":1,', '{"v":1, ')), null);
  for (const bad of [{ fit_sha256_prefix: 'a4f9' }, { compliance_pct: 101 }, { cardiac_drift_pct: 3.45 }, { lat: 45.1 }, { completed_at: '2026-12-07' }]) {
    assert.throws(() => canonicalProof({ ...PROOF, ...bad }), undefined, JSON.stringify(bad));
  }
});

test('awards: signed by the athlete; a changed proof fails; witnesses sign the proof, not the event', () => {
  const athlete = generateSecretKey(), a = getPublicKey(athlete);
  const coordinate = parseChallenge(signed()).coordinate;
  const proofJson = canonicalProof(PROOF);
  const w1 = generateSecretKey(), w2 = generateSecretKey();
  const witnesses = [w1, w2].map((sk) => ({ pubkey: getPublicKey(sk), sig: signWitness(sk, a, coordinate, proofJson) }));
  const ev = finalizeEvent(buildAwardTemplate({ athlete: a, coordinate, proof: PROOF, witnesses, createdAt: T }), athlete);
  const award = parseAward(ev);
  assert.equal(award.athlete, a);
  assert.equal(award.witnesses.length, 2);
  assert.ok(!ev.tags.some((t) => t[0] === 'proof_sig'), 'no proof_sig: the event signature covers the proof');

  // the same witness signatures still hold when the award is published again without them, or with them added later
  const bare = parseAward(finalizeEvent(buildAwardTemplate({ athlete: a, coordinate, proof: PROOF, createdAt: T }), athlete));
  assert.ok(witnesses.every((w) => verifyWitness(w, a, coordinate, bare.proofJson)));

  // a changed proof: the event no longer verifies, and the witnesses don't cover it
  const changed = { ...ev, tags: ev.tags.map((t) => (t[0] === 'proof' ? [t[0], t[1].replace('"compliance_pct":93', '"compliance_pct":99')] : t)) };
  assert.equal(parseAward(changed), null);
  assert.equal(verifyWitness(witnesses[0], a, coordinate, changed.tags.find((t) => t[0] === 'proof')[1]), false);

  // a witness can't be the athlete; a bad witness tag is dropped, not fatal
  assert.equal(verifyWitness({ pubkey: a, sig: signWitness(athlete, a, coordinate, proofJson) }, a, coordinate, proofJson), false);
  const t = buildAwardTemplate({ athlete: a, coordinate, proof: PROOF, createdAt: T });
  t.tags.push(['witness', getPublicKey(w1), '00'.repeat(64)]);
  assert.equal(parseAward(finalizeEvent(t, athlete)).witnesses.length, 0);
  assert.throws(() => buildAwardTemplate({ athlete: a, coordinate, proof: PROOF, witnesses: [{ pubkey: getPublicKey(w1), sig: '00'.repeat(64) }], createdAt: T }), /Bad witness/);

  // an award claiming someone else
  const other = finalizeEvent(buildAwardTemplate({ athlete: getPublicKey(w1), coordinate, proof: PROOF, createdAt: T }), athlete);
  assert.equal(parseAward(other), null);
});

test('compact form: rebuilds the exact signed definition, small enough for a QR code, tamper refused', () => {
  const ev = signed();
  const data = encodeChallenge(ev);
  const back = decodeChallenge(data);
  assert.equal(back.event.id, ev.id);
  assert.equal(back.event.sig, ev.sig);
  assert.deepEqual(back.rules, RULES);
  const link = `daftfit://c?${Buffer.from(data).toString('base64url')}`;
  assert.ok(link.length <= 520, `link is ${link.length} bytes`);

  for (const i of [5, 40, 101, 110, data.length - 1]) {
    const t = Uint8Array.from(data);
    t[i] ^= 1;
    assert.equal(decodeChallenge(t), null, `byte ${i}`);
  }
  assert.equal(decodeChallenge(data.subarray(0, 50)), null);

  const minimal = signed({ id: 'aaaaaaaaaaaaaaaa', title: 'Steady hour', tier: 'bronze', sport: 'running', minDurationS: 3600 });
  assert.equal(decodeChallenge(encodeChallenge(minimal)).event.id, minimal.id);
});

test('no built-in curator or club keys anywhere in the app', () => {
  const hits = [];
  const walk = (dir) => {
    for (const name of readdirSync(dir)) {
      const p = join(dir, name);
      if (statSync(p).isDirectory()) walk(p);
      else if (/\.(js|ts|mjs)$/.test(name) && /['"`][0-9a-f]{64}['"`]/.test(readFileSync(p, 'utf8'))) hits.push(p);
    }
  };
  walk('src');
  assert.deepEqual(hits, []);
});

test('v2 definitions: canonical JSON spec, scale & limits validation, <8 KB cap, and dual inline/pointer QR', async () => {
  const {
    buildChallengeV2Template, checkSpecV2, encodePolyline, decodePolyline,
    inviteLink, readInviteLink, CHALLENGE_LINK, CHALLENGE_POINTER_LINK,
  } = await import('../src/daft-protocol/challenges.js');
  const { readCircleNote } = await import('../src/daft-protocol/circles.js');
  const { assertNoSecrets } = await import('../src/daft-protocol/device-sync.js');

  const totalsSpec = {
    v: 2,
    gv: 2,
    env: 'outdoor',
    window: { kind: 'dates', from: '2026-03-01', to: '2026-03-31', countEarlierInWindow: true },
    limits: { minDurationS: 1800, maxAvgHrPctLthr: 90 },
    block: { kind: 'totals', metric: 'distance_m', medals: { bronze: 200_000, silver: 400_000, gold: 600_000 }, minSessionS: 1800 },
  };
  const ev = finalizeEvent(buildChallengeV2Template({
    id: '1122334455667788',
    title: 'March Base Miles',
    sport: 'cycling',
    emblem: { shape: 'shield', color: '#27ae60' },
    spec: totalsSpec,
  }, T), club);
  assertNoSecrets(ev);
  const parsed = parseChallenge(ev);
  assert.equal(parsed.version, 2);
  assert.equal(parsed.graderVersion, 2);
  assert.equal(parsed.rules.tier, 'gold');
  assert.deepEqual(parsed.spec, totalsSpec);

  // Simple v2 fits inline offline QR (`daftfit://challenge?...`) and round-trips byte-exact
  const inlineQr = inviteLink(ev);
  assert.ok(inlineQr.startsWith(CHALLENGE_LINK), inlineQr);
  assert.ok(inlineQr.length <= 520);
  const decodedInline = readInviteLink(inlineQr);
  assert.equal(decodedInline.type, 'challenge');
  assert.equal(decodedInline.challenge.event.id, ev.id);

  // Rich segment v2 (>520 B inline) automatically uses content-pinned pointer QR (`daftfit://cp?...`)
  const segPts = Array.from({ length: 140 }, (_, i) => ({ lat: 45.05 + i * 0.0005, lon: 6.02 + Math.sin(i * 0.2) * 0.0006 }));
  const poly = encodePolyline(segPts);
  assert.equal(decodePolyline(poly).length, 140);
  const segEv = finalizeEvent(buildChallengeV2Template({
    id: '8877665544332211',
    title: 'Alpe Climb',
    description: 'Elapsed time from the bottom hairpin to the summit line.',
    sport: 'cycling',
    spec: {
      v: 2,
      gv: 2,
      block: {
        kind: 'segment',
        polyline: poly,
        lengthM: 7800,
        startBearingDeg: 35,
        finishBearingDeg: 40,
        gateM: 25,
        corridorM: 40,
        minCoveragePct: 90,
        medals: { bronze: 3600, silver: 3000, gold: 2600 },
      },
    },
  }, T), club);
  assertNoSecrets(segEv);
  const ptrQr = inviteLink(segEv, { relayHint: 'wss://relay.daft.test' });
  assert.ok(ptrQr.startsWith(CHALLENGE_POINTER_LINK), ptrQr);
  assert.ok(ptrQr.length <= 260, `pointer QR is compact: ${ptrQr.length} chars`);
  const decodedPtr = readInviteLink(ptrQr);
  assert.equal(decodedPtr.type, 'challenge-pointer');
  assert.equal(decodedPtr.pointer.eventId, segEv.id);
  assert.equal(decodedPtr.pointer.coordinate, parseChallenge(segEv).coordinate);
  assert.equal(decodedPtr.pointer.blockKind, 'segment');

  // Scale validation: top-level scale and personal scale on totals/segment are rejected
  assert.throws(() => checkSpecV2({ ...totalsSpec, scale: 'personal' }), /Unknown spec field: scale/);
  assert.throws(() => checkSpecV2({ ...totalsSpec, block: { ...totalsSpec.block, scale: 'personal' } }), /Unknown totals field: scale/);
  // Reversed medal thresholds rejected
  assert.throws(() => checkSpecV2({ ...totalsSpec, block: { ...totalsSpec.block, medals: { bronze: 500, silver: 300 } } }), /out of order/);
  // Segment medals require lowerIsBetter (bronze > silver > gold)
  assert.throws(() => checkSpecV2({
    v: 2, gv: 2,
    block: { kind: 'segment', polyline: poly, lengthM: 1000, startBearingDeg: 0, finishBearingDeg: 0, gateM: 25, corridorM: 40, minCoveragePct: 90, medals: { bronze: 600, gold: 900 } },
  }), /out of order/);
  // a segment may carry its elevation profile: whole metres, 2..120 of them
  const segBlock = { kind: 'segment', polyline: poly, lengthM: 1000, startBearingDeg: 0, finishBearingDeg: 0, gateM: 25, corridorM: 40, minCoveragePct: 90, medals: { gold: 300 } };
  assert.deepEqual(checkSpecV2({ v: 2, gv: 2, block: { ...segBlock, elevation: [210, 250, 305] } }).block.elevation, [210, 250, 305]);
  for (const elevation of [[200], Array(121).fill(1), [200, 200.5], [200, 9001], 'x']) {
    assert.throws(() => checkSpecV2({ v: 2, gv: 2, block: { ...segBlock, elevation } }), /Bad segment elevation/);
  }

  // CircleNote accepts v2 challenge + encrypted asset metadata
  const blobEv = finalizeEvent(buildChallengeV2Template({
    id: '9988776655443322',
    title: 'Long Mountain Pass',
    sport: 'cycling',
    blob: { sha256: 'a'.repeat(64), kind: 'segment' },
    spec: {
      v: 2, gv: 2,
      block: { kind: 'segment', lengthM: 22_000, startBearingDeg: 10, finishBearingDeg: 25, gateM: 25, corridorM: 40, minCoveragePct: 90, medals: { gold: 3600 } },
    },
  }, T), club);
  const note = readCircleNote({
    type: 'challenge',
    text: 'Try this climb!',
    photo: null,
    challenge: blobEv,
    asset: { sha256: 'b'.repeat(64), key: Buffer.alloc(32, 7).toString('base64') },
  });
  assert.ok(note);
  assert.equal(note.asset.plainSha256, 'a'.repeat(64));
});

test('local auto-awarding vs explicit publish: ride grades locally without outbound kind 8; confirm publishes and upgrades send kind 5', async () => {
  const { createChallenges } = await import('../src/daft-backend/challenges.js');
  const { createClubs } = await import('../src/daft-backend/clubs.js');
  const { assertNoSecrets } = await import('../src/daft-protocol/device-sync.js');

  const riderSk = generateSecretKey();
  const riderPk = getPublicKey(riderSk);
  const published = [];
  const relayed = new Map();
  const mem = () => {
    const m = new Map();
    return {
      getItem: (k) => m.get(k) ?? null,
      setItem: (k, v) => { assertNoSecrets(v); m.set(k, String(v)); },
    };
  };
  const sharing = {
    async publish(template) {
      assertNoSecrets(template);
      const event = finalizeEvent(template, riderSk);
      published.push(event);
      relayed.set(event.id, event);
      return { event };
    },
    async query() { return [...relayed.values()]; },
  };
  const clubs = createClubs({ storage: mem(), sharing, getPubkey: () => riderPk });
  let clock = 1_765_300_000_000;
  const ch = createChallenges({
    storage: mem(),
    sharing,
    clubs,
    getPubkey: () => riderPk,
    now: () => (clock += 2000),
  });

  const created = await ch.createV2({
    title: 'Weekly Volume',
    sport: 'cycling',
    spec: {
      v: 2,
      gv: 2,
      block: { kind: 'totals', metric: 'distance_m', medals: { bronze: 50_000, silver: 100_000, gold: 150_000 } },
    },
  });
  assert.equal(published.filter((e) => e.kind === 8).length, 0);

  const mkRide = (km, idx) => ({
    rideId: `r${idx}`,
    ride: {
      start: clock + idx * 3600_000,
      sport: 'cycling',
      pauses: [],
      samples: Array.from({ length: 1800 }, (_, t) => ({ t, distance: (t / 1799) * km * 1000, power: 210, heartRate: 142 })),
    },
    fitBytes: new TextEncoder().encode(`fit-vol-${idx}`),
  });

  // 1. Auto-grading 60 km earns Bronze LOCALLY without publishing any kind 8 event!
  const step1 = await ch.autoGradeRides([mkRide(60, 1)]);
  assert.equal(step1.newlyEarned.length, 1);
  assert.equal(step1.newlyEarned[0].medal, 'bronze');
  assert.equal(published.filter((e) => e.kind === 8).length, 0, 'no silent outbound kind 8');
  assert.equal(ch.earned()[0].publishedEventId, null);

  // 2. Explicit rider confirmation signs and publishes the Bronze kind 8 award
  const bronzeAward = await ch.publishAward(created.coordinate);
  assert.equal(bronzeAward.proof.medal, 'bronze');
  assert.equal(published.filter((e) => e.kind === 8).length, 1);
  assert.equal(ch.earned()[0].publishedEventId, bronzeAward.id);

  // 3. Adding a 100 km ride upgrades local completion to Gold (still unpublished until confirmed!)
  const step2 = await ch.autoGradeRides([mkRide(60, 1), mkRide(100, 2)]);
  assert.equal(step2.newlyEarned.length, 1);
  assert.equal(step2.newlyEarned[0].medal, 'gold');
  assert.equal(step2.newlyEarned[0].upgradedFrom, 'bronze');
  assert.equal(published.filter((e) => e.kind === 8).length, 1, 'upgrade waits for confirmation');

  // 4. Confirming the upgrade publishes Gold kind 8 AND NIP-09 kind 5 deletion for Bronze!
  const goldAward = await ch.publishAward(created.coordinate);
  assert.equal(goldAward.proof.medal, 'gold');
  assert.equal(published.filter((e) => e.kind === 8).length, 2);
  const deletions = published.filter((e) => e.kind === 5);
  assert.equal(deletions.length, 1);
  assert.deepEqual(deletions[0].tags.find((t) => t[0] === 'e'), ['e', bronzeAward.id]);
});

test('quest: joining joins the stages; stage medals roll up locally; the next stage is offered', async () => {
  const { createChallenges } = await import('../src/daft-backend/challenges.js');
  const { createClubs } = await import('../src/daft-backend/clubs.js');
  const { assertNoSecrets } = await import('../src/daft-protocol/device-sync.js');
  const { workoutStepsSha256 } = await import('../src/daft-protocol/challenges.js');

  const sk = generateSecretKey();
  const pk = getPublicKey(sk);
  const published = [];
  const mem = () => {
    const m = new Map();
    return { getItem: (k) => m.get(k) ?? null, setItem: (k, v) => { assertNoSecrets(v); m.set(k, String(v)); } };
  };
  const sharing = {
    async publish(template) { assertNoSecrets(template); const event = finalizeEvent(template, sk); published.push(event); return { event }; },
    async query() { return []; },
  };
  let clock = 1_765_300_000_000;
  const ch = createChallenges({ storage: mem(), sharing, clubs: createClubs({ storage: mem(), sharing, getPubkey: () => pk }), getPubkey: () => pk, now: () => (clock += 1000) });

  const steps = [{ d: 300, from: 60 }, { d: 240, from: 120 }, { d: 300, from: 60 }];
  const stage = (id, title) => ch.createV2({
    id, title, sport: 'cycling',
    spec: { v: 2, gv: 2, block: { kind: 'workout', scale: 'personal', targetType: 'power', steps, workoutSha256: workoutStepsSha256(steps), medals: { bronze: 50, gold: 90 } } },
  });
  const one = await stage('1111111111111111', 'Stage one');
  const two = await stage('2222222222222222', 'Stage two');
  ch.leaveChallenge(one.coordinate);
  ch.leaveChallenge(two.coordinate);
  const quest = await ch.createV2({
    id: '3333333333333333', title: 'Two stages', sport: 'cycling',
    spec: { v: 2, gv: 2, block: { kind: 'quest', mode: 'ordered', parts: [one.coordinate, two.coordinate], medalRule: 'lowest' } },
  });
  assert.ok(ch.isJoined(one.coordinate) && ch.isJoined(two.coordinate), 'stages joined with the quest');
  // the ride's challenge card grades a workout goal with its own steps
  assert.deepEqual(await ch.assetsOf(one), {});
  assert.equal(await ch.assetsOf(quest).then(() => 'ok', () => 'threw'), 'ok');
  // posted to a circle, the quest goes with its stages, signed as they are
  const { questChildren } = await import('../src/daft-backend/sign-requests.js');
  const kids = questChildren(ch, quest);
  assert.deepEqual(kids.map((e) => e.id), [one.event.id, two.event.id]);
  assert.deepEqual(questChildren(ch, one), []);
  // on a member's device the quest can come first and its stages later: they are joined as they arrive
  const member = createChallenges({ storage: mem(), sharing, clubs: createClubs({ storage: mem(), sharing, getPubkey: () => pk }), getPubkey: () => pk, now: () => (clock += 1000) });
  member.keepDefinition(quest.event, { join: true });
  member.keepDefinition(one.event);
  member.keepDefinition(two.event);
  assert.ok(member.isJoined(one.coordinate) && member.isJoined(two.coordinate), 'late stages joined with the quest');
  member.leaveChallenge(two.coordinate);
  member.keepDefinition(two.event);
  assert.equal(member.isJoined(two.coordinate), false, 'a stage left stays left');
  assert.deepEqual(ch.questStages()[0].next.map((x) => x.coordinate), [one.coordinate]);

  // ride the workout (250 W FTP: 150 / 300 / 150 W)
  const intervals = steps.map((st) => ({ duration: st.d, steps: [{ duration: st.d, power: Math.round((st.from / 100) * 250) }] }));
  const ride = (n) => {
    const samples = [];
    for (const iv of intervals) for (let i = 0; i < iv.duration; i++) samples.push({ t: samples.length, power: iv.steps[0].power, heartRate: 140, speed: 9 });
    return { rideId: `w${n}`, ride: { start: clock + 10_000 + n, sport: 'cycling', samples, pauses: [], laps: [], workout: { meta: {}, intervals } }, fitBytes: new TextEncoder().encode(`w${n}`), athlete: { ftp: 250 } };
  };
  const first = await ch.autoGradeRides([ride(1)]);
  // both stages are the same workout, so one ride earns both; the quest follows from them
  const coords = first.newlyEarned.map((e) => e.coordinate);
  assert.ok(coords.includes(one.coordinate) && coords.includes(two.coordinate) && coords.includes(quest.coordinate), coords.join());
  assert.equal(ch.earned().find((e) => e.coordinate === quest.coordinate).medal, 'gold');
  assert.equal(ch.questStages()[0].next.length, 0);
  assert.equal(published.filter((e) => e.kind === 8).length, 0, 'nothing published without the rider');
});

test('phone signer: a Studio bundle publishes every challenge and posts the last one after one yes; a claim is graded again first', async () => {
  const { createChallenges } = await import('../src/daft-backend/challenges.js');
  const { createClubs } = await import('../src/daft-backend/clubs.js');
  const { createSignRequests } = await import('../src/daft-backend/sign-requests.js');
  const { studioBundle } = await import('../src/daft-backend/studio-bundle.js');
  const { assertNoSecrets } = await import('../src/daft-protocol/device-sync.js');

  const sk = generateSecretKey();
  const pk = getPublicKey(sk);
  const published = [];
  const mem = () => { const m = new Map(); return { getItem: (k) => m.get(k) ?? null, setItem: (k, v) => { assertNoSecrets(v); m.set(k, String(v)); } }; };
  const sharing = { async publish(t) { assertNoSecrets(t); const event = finalizeEvent(t, sk); published.push(event); return { event }; }, async query() { return []; } };
  let clock = 1_765_300_000_000;
  const ch = createChallenges({ storage: mem(), sharing, clubs: createClubs({ storage: mem(), sharing, getPubkey: () => pk }), getPubkey: () => pk, now: () => (clock += 1000) });
  const posts = [];
  const dropped = [];
  const rides = new Map();
  const signer = createSignRequests({
    challenges: ch, circles: { post: async (p) => { posts.push(p); } }, witnessing: {},
    loadRide: async (id) => rides.get(id) ?? null, athlete: () => ({ ftp: 250 }), drop: async (id) => { dropped.push(id); },
  });

  const totals = { id: '7'.repeat(16), title: 'Ten km', sport: 'cycling', spec: { v: 2, gv: 2, block: { kind: 'totals', metric: 'distance_m', medals: { gold: 10_000 } } } };
  const bundle = studioBundle({ input: totals, circles: ['d'.repeat(32)], noteText: 'Go' });
  await signer.decline({ id: 'no1' });
  assert.equal(published.length, 0, 'declining signs nothing');
  const res = await signer.confirm({ id: 'yes1', type: 'studio-publish', bundle });
  assert.equal(res.published, 1);
  assert.equal(published.filter((e) => e.kind === 30009).length, 1);
  assert.equal(posts.length, 1);
  assert.equal(posts[0].text, 'Go');
  assert.deepEqual(dropped, ['no1', 'yes1']);

  // a block claim: the phone's own rides, not the computer's numbers
  const coordinate = res.challenge.coordinate;
  const short = { ride: { start: clock + 5000, sport: 'cycling', pauses: [], samples: Array.from({ length: 1301 }, (_, t) => ({ t, distance: t * 4, power: 200 })) }, bytes: new TextEncoder().encode('short') };
  rides.set('s1', short);
  const miss = await signer.confirm({ id: 'c1', type: 'block-claim', coordinate, rideIds: ['s1', 'gone'] });
  assert.equal(miss.passed, false);
  assert.equal(published.filter((e) => e.kind === 8).length, 0);
  rides.set('s2', { ...short, ride: { ...short.ride, start: clock + 10_000 }, bytes: new TextEncoder().encode('more') });
  const hit = await signer.confirm({ id: 'c2', type: 'block-claim', coordinate, rideIds: ['s1', 's2'] });
  assert.equal(hit.passed, true);
  assert.equal(hit.award.proof.medal, 'gold');
  assert.equal(published.filter((e) => e.kind === 8).length, 1);

  // an older challenge over several sessions: one ride never stands in for the block
  const block = await ch.create({ id: '8'.repeat(16), title: 'Three rides', tier: 'silver', sport: 'cycling', minDistanceM: 5000, minSessions: 3, windowDays: 14 });
  const one = await signer.confirm({ id: 'c3', type: 'claim', coordinate: block.coordinate, rideId: 's2' });
  assert.equal(one.passed, false);
  assert.deepEqual(one.reasons, ['sessions']);
  assert.equal(published.filter((e) => e.kind === 8).length, 1, 'no award from one ride');
});

test('phone signer: rides are graded again with the thresholds kept from their own day', async () => {
  const { createSignRequests } = await import('../src/daft-backend/sign-requests.js');
  const seen = [];
  const summary = { id: 'r1', day: '2026-03-01', lthr: 160, runningPace: 250 };
  const signer = createSignRequests({
    challenges: { claimRegraded: async (_c, entries) => { seen.push(...entries); return { passed: false, reasons: ['x'] }; } },
    circles: {}, witnessing: {}, drop: async () => {},
    loadRide: async (id) => ({ ride: { start: 1 }, bytes: new Uint8Array([1]), summary: { ...summary, id } }),
    athlete: (s) => ({ ftp: 250, lthr: s?.lthr ?? null, runningPace: s?.runningPace ?? null }),
  });
  await signer.confirm({ id: 'q', type: 'block-claim', coordinate: 'c', rideIds: ['r1'] });
  assert.equal(seen[0].summary.lthr, 160);
  assert.deepEqual([seen[0].athlete.lthr, seen[0].athlete.runningPace], [160, 250]);
});

test('edit: signed again under the same id, the newer kept everywhere; medals earned before are marked as under the earlier rules', async () => {
  const { createChallenges } = await import('../src/daft-backend/challenges.js');
  const { createClubs } = await import('../src/daft-backend/clubs.js');
  const sk = generateSecretKey();
  const pk = getPublicKey(sk);
  const mem = () => { const m = new Map(); return { getItem: (k) => m.get(k) ?? null, setItem: (k, v) => m.set(k, String(v)) }; };
  const sharing = { async publish(t) { return { event: finalizeEvent(t, sk) }; }, async query() { return []; } };
  let clock = 1_765_300_000_000;
  const make = () => createChallenges({ storage: mem(), sharing, clubs: createClubs({ storage: mem(), sharing, getPubkey: () => pk }), getPubkey: () => pk, now: () => (clock += 1000) });
  const ch = make(), member = make();
  const spec = (gold) => ({ v: 2, gv: 2, block: { kind: 'totals', metric: 'distance_m', medals: { gold } } });
  const first = await ch.createV2({ id: '6'.repeat(16), title: 'Ten', sport: 'cycling', spec: spec(10_000) });
  member.keepDefinition(first.event, { join: true });
  const ride = { start: clock + 5000, sport: 'cycling', pauses: [], samples: Array.from({ length: 1301 }, (_, t) => ({ t, distance: t * 8, power: 200 })) };
  await member.autoGradeRides([{ rideId: 'r', ride, fitBytes: new TextEncoder().encode('ride'), athlete: {} }]);
  assert.equal(member.earned()[0].earlierRules, false);

  clock += 60_000;
  const second = await ch.createV2({ id: '6'.repeat(16), title: 'Twenty', sport: 'cycling', spec: spec(20_000) });
  assert.equal(second.coordinate, first.coordinate, 'the same challenge');
  assert.deepEqual(ch.definitions().map((c) => c.rules.title), ['Twenty'], 'replaced, not added');
  // a member's app keeps the newer one, joined still; the medal stays, marked
  member.keepDefinition(second.event);
  member.keepDefinition(first.event);
  assert.equal(member.definition(first.coordinate).rules.title, 'Twenty', 'an older copy never comes back');
  assert.equal(member.isJoined(first.coordinate), true);
  const [medal] = member.earned();
  assert.deepEqual([medal.medal, medal.earlierRules], ['gold', true]);
});

test('withdraw: only the organiser; a deletion is published, the copy goes for good, medals stay; remove is local', async () => {
  const { createChallenges } = await import('../src/daft-backend/challenges.js');
  const { createClubs } = await import('../src/daft-backend/clubs.js');
  const { createSignRequests } = await import('../src/daft-backend/sign-requests.js');
  const { assertNoSecrets } = await import('../src/daft-protocol/device-sync.js');
  const sk = generateSecretKey();
  const pk = getPublicKey(sk);
  const published = [];
  const mem = () => { const m = new Map(); return { getItem: (k) => m.get(k) ?? null, setItem: (k, v) => { assertNoSecrets(v); m.set(k, String(v)); } }; };
  const sharing = { async publish(t) { assertNoSecrets(t); const event = finalizeEvent(t, sk); published.push(event); return { event }; }, async query() { return []; } };
  let clock = 1_765_300_000_000;
  const ch = createChallenges({ storage: mem(), sharing, clubs: createClubs({ storage: mem(), sharing, getPubkey: () => pk }), getPubkey: () => pk, now: () => (clock += 1000) });
  const mine = await ch.createV2({ id: '5'.repeat(16), title: 'Mine', sport: 'cycling', spec: { v: 2, gv: 2, block: { kind: 'totals', metric: 'distance_m', medals: { gold: 10_000 } } } });
  ch.joinChallenge(mine.coordinate);
  const ride = { start: clock + 5000, sport: 'cycling', pauses: [], samples: Array.from({ length: 1301 }, (_, t) => ({ t, distance: t * 8, power: 200 })) };
  await ch.autoGradeRides([{ rideId: 'r', ride, fitBytes: new TextEncoder().encode('ride'), athlete: {} }]);
  assert.equal(ch.earned().find((e) => e.coordinate === mine.coordinate)?.medal, 'gold');
  const other = finalizeEvent(buildChallengeTemplate(RULES, T), club);
  const theirs = ch.keepDefinition(other);

  await assert.rejects(() => ch.withdraw(theirs.coordinate), /Only the organiser/);

  // through the phone: the rider's yes withdraws it and takes back only their own posts of it
  const takenBack = [];
  const notes = [
    { circle: 'c1', post: 'p1', challenge: mine.event, mine: true },
    { circle: 'c1', post: 'p2', challenge: mine.event, mine: false },
    { circle: 'c1', post: 'p3', challenge: other, mine: true },
  ];
  const signer = createSignRequests({
    challenges: ch, witnessing: {}, loadRide: async () => null, athlete: () => ({}), drop: async () => {},
    circles: { notes: () => notes, isMine: (n) => n.mine, takeBack: async (n) => { takenBack.push(n.post); } },
  });
  await signer.confirm({ id: 'w', type: 'challenge-withdraw', coordinate: mine.coordinate });
  const del = published.filter((e) => e.kind === 5).at(-1);
  assert.deepEqual(del.tags.find((t) => t[0] === 'a'), ['a', mine.coordinate]);
  assert.deepEqual(del.tags.find((t) => t[0] === 'e'), ['e', mine.event.id]);
  assert.deepEqual(takenBack, ['p1']);
  assert.equal(ch.definition(mine.coordinate), null);
  assert.equal(ch.isJoined(mine.coordinate), false);
  assert.equal(ch.earned().find((e) => e.coordinate === mine.coordinate)?.medal, 'gold', 'medals stay');
  assert.throws(() => ch.keepDefinition(mine.event), /withdrawn/, 'never comes back');

  // remove: someone else's, off this device only; it can be kept again later
  const before = published.length;
  ch.forget(theirs.coordinate);
  assert.equal(ch.definition(theirs.coordinate), null);
  assert.equal(published.length, before, 'nothing published');
  assert.ok(ch.keepDefinition(other));
});

test('leaderboard: members\' published medals only, each one\'s best, fastest first for a segment', async () => {
  const { createChallenges } = await import('../src/daft-backend/challenges.js');
  const { createClubs } = await import('../src/daft-backend/clubs.js');
  const { buildAwardTemplate, buildChallengeV2Template } = await import('../src/daft-protocol/challenges.js');
  const org = generateSecretKey();
  const line = '_p~iF~ps|U_ulLnnqC_mqNvxq`@';
  const ev = finalizeEvent(buildChallengeV2Template({ id: '4'.repeat(16), title: 'Col', sport: 'cycling', spec: { v: 2, gv: 2,
    block: { kind: 'segment', polyline: line, lengthM: 1200, startBearingDeg: 10, finishBearingDeg: 20, gateM: 25, corridorM: 40, minCoveragePct: 90, medals: { bronze: 600, silver: 480, gold: 360 } } } }, T), org);
  const coordinate = parseChallenge(ev).coordinate;
  const [ann, bob, cy, eve] = [1, 2, 3, 4].map(() => generateSecretKey());
  const award = (sk, medal, time, day) => finalizeEvent(buildAwardTemplate({ athlete: getPublicKey(sk), coordinate, createdAt: T + day, proof: {
    v: 2, gv: 2, medal, fit_sha256_prefix: 'abcdefabcdef', completed_at: `2026-12-0${day}T10:00:00Z`, duration_s: Math.round(time), compliance_pct: null,
    cardiac_drift_pct: null, min_w_bal_pct: null, segment_time_s: time, start_offset_s: 10, finish_offset_s: 10 + time, coverage_pct: 100 } }), sk);
  const relay = [award(ann, 'silver', 452.5, 1), award(ann, 'gold', 351, 3), award(bob, 'gold', 340.2, 2), award(cy, 'bronze', 590, 1), award(eve, 'gold', 300, 1)];
  let asked = null;
  const sharing = { async publish() { throw new Error('read-only'); }, async query(f) { asked = f; return relay.filter((e) => f[0].authors.includes(e.pubkey)); } };
  const mem = () => { const m = new Map(); return { getItem: (k) => m.get(k) ?? null, setItem: (k, v) => m.set(k, String(v)) }; };
  const pk = getPublicKey(generateSecretKey());
  const ch = createChallenges({ storage: mem(), sharing, clubs: createClubs({ storage: mem(), sharing, getPubkey: () => pk }), getPubkey: () => pk });
  const members = [ann, bob, cy].map(getPublicKey);
  const rows = await ch.standings(coordinate, members, { spec: parseChallenge(ev).spec });
  assert.deepEqual(asked[0]['#a'], [coordinate]);
  assert.deepEqual(rows.map((r) => [r.athlete, r.medal, r.value]), [
    [getPublicKey(bob), 'gold', 340.2], [getPublicKey(ann), 'gold', 351], [getPublicKey(cy), 'bronze', 590],
  ], 'eve is not in the circle; ann counts once, with her best');
});

test('QR pointer relayHint requires wss://, permitting ws:// only on loopback', async () => {
  const { encodeChallengePointer, decodeChallengePointer, pointerInviteLink, readInviteLink } = await import('../src/daft-protocol/challenges.js');
  const sk = generateSecretKey();
  const ev = finalizeEvent(buildChallengeTemplate({ id: 'a1b2c3d4e5f60718', title: 'Hint check', tier: 'gold', sport: 'cycling', minDurationS: 1800 }, T), sk);
  assert.throws(() => pointerInviteLink(ev, { relayHint: 'ws://evil.example' }), /Bad relay hint/);
  assert.throws(() => encodeChallengePointer(ev, { relayHint: 'ws://192.168.1.50:7777' }), /Bad relay hint/);
  const okWss = readInviteLink(pointerInviteLink(ev, { relayHint: 'wss://relay.daft.test' }));
  assert.equal(okWss.pointer.relayHint, 'wss://relay.daft.test');
  const okLoop = readInviteLink(pointerInviteLink(ev, { relayHint: 'ws://127.0.0.1:7777' }));
  assert.equal(okLoop.pointer.relayHint, 'ws://127.0.0.1:7777');

  // Manually craft binary pointer containing ws://evil.host:7777 and verify decode rejects it
  const validBin = encodeChallengePointer(ev, { relayHint: 'ws://localhost:7777' });
  const evilBin = new Uint8Array(validBin);
  const pos = evilBin.length - 'Hint check'.length - 'ws://localhost:7777'.length;
  evilBin.set(new TextEncoder().encode('ws://evil.host:7777'), pos);
  assert.equal(decodeChallengePointer(evilBin), null);
});

test('verified cache: 100 definitions x 200 awards renders in < 50 ms and invalidates on edit or rider switch', async () => {
  const { createChallenges } = await import('../src/daft-backend/challenges.js');
  const { createClubs } = await import('../src/daft-backend/clubs.js');
  const { buildAwardTemplate, buildChallengeTemplate } = await import('../src/daft-protocol/challenges.js');
  let activeMap = new Map();
  const storage = {
    getItem: (k) => activeMap.get(k) ?? null,
    setItem: (k, v) => activeMap.set(k, String(v)),
  };
  let pk = getPublicKey(generateSecretKey());
  const sharing = { async publish() { throw new Error('offline'); }, async query() { return []; } };
  const ch = createChallenges({
    storage,
    sharing,
    clubs: createClubs({ storage, sharing, getPubkey: () => pk }),
    getPubkey: () => pk,
  });

  const orgSk = generateSecretKey();
  const athleteSk = generateSecretKey();
  const athletePk = getPublicKey(athleteSk);
  const coords = [];
  const defs = [];
  for (let i = 0; i < 100; i++) {
    const id = i.toString(16).padStart(16, '0');
    const ev = finalizeEvent(buildChallengeTemplate({ id, title: `Def ${i}`, tier: 'bronze', sport: 'cycling', minDurationS: 1800 }, T + i), orgSk);
    defs.push(ev);
    coords.push(`30009:${getPublicKey(orgSk)}:daft.fit:challenge:${id}`);
  }
  const awardEvs = [];
  for (let j = 0; j < 200; j++) {
    const coord = coords[j % 100];
    const proof = { ...PROOF, fit_sha256_prefix: j.toString(16).padStart(12, '0'), duration_s: 1800 + j };
    awardEvs.push(finalizeEvent(buildAwardTemplate({ athlete: athletePk, coordinate: coord, proof, createdAt: T + j }), athleteSk));
  }
  storage.setItem('daftfit:challenges.v1', JSON.stringify({
    definitions: defs,
    awards: awardEvs,
    rides: {},
    joined: {},
    earned: {},
    trophyPick: [],
  }));

  // First call warms both the verified-event cache and the snapshot index
  const warm = ch.awards();
  assert.equal(warm.length, 200);
  const t0 = performance.now();
  const listed = ch.awards();
  const elapsedMs = performance.now() - t0;
  assert.equal(listed.length, 200);
  assert.ok(listed.every((a) => a.challenge?.coordinate === a.coordinate));
  assert.ok(elapsedMs < 50, `Expected ch.awards() < 50 ms, got ${elapsedMs.toFixed(2)} ms`);

  // Definition edit via keepDefinition() updates snapshot immediately
  const edited = finalizeEvent(
    buildChallengeTemplate({ id: defs[0].tags.find((t) => t[0] === 'd')[1].split(':').at(-1), title: 'Def 0 Edited', tier: 'gold', sport: 'cycling', minDurationS: 1800 }, T + 9999),
    orgSk,
  );
  ch.keepDefinition(edited);
  assert.equal(ch.definition(coords[0])?.rules.title, 'Def 0 Edited');
  assert.equal(ch.awards().find((a) => a.coordinate === coords[0])?.challenge?.rules.title, 'Def 0 Edited');

  // External rider storage switch invalidates snapshot automatically
  const rider2Map = new Map();
  const org2Sk = generateSecretKey();
  const r2Def = finalizeEvent(buildChallengeTemplate({ id: 'ffffffffffffffff', title: 'Rider 2 Def', tier: 'silver', sport: 'running', minDurationS: 1200 }, T + 50), org2Sk);
  rider2Map.set('daftfit:challenges.v1', JSON.stringify({ definitions: [r2Def], awards: [], rides: {}, joined: {}, earned: {}, trophyPick: [] }));
  activeMap = rider2Map;
  pk = getPublicKey(generateSecretKey());
  assert.equal(ch.definitions().length, 1);
  assert.equal(ch.definitions()[0].rules.title, 'Rider 2 Def');
  assert.equal(ch.awards().length, 0);
});

test('own efforts: kept per ride when graded, newest first, best by the challenge\'s direction, kept across restarts, gone on forget', async () => {
  const { createChallenges } = await import('../src/daft-backend/challenges.js');
  const { createClubs } = await import('../src/daft-backend/clubs.js');
  const sk = generateSecretKey();
  const pk = getPublicKey(sk);
  const m = new Map();
  const storage = { getItem: (k) => m.get(k) ?? null, setItem: (k, v) => m.set(k, String(v)) };
  const sharing = { async publish(t) { return { event: finalizeEvent(t, sk) }; }, async query() { return []; } };
  let clock = 1_765_300_000_000;
  const make = () => createChallenges({ storage, sharing, clubs: createClubs({ storage: { getItem: () => null, setItem: () => {} }, sharing, getPubkey: () => pk }), getPubkey: () => pk, now: () => (clock += 1000) });
  const ch = make();
  const made = await ch.createV2({ id: '7'.repeat(16), title: 'Best minute', sport: 'cycling',
    spec: { v: 2, gv: 2, block: { kind: 'best_effort', scale: 'absolute', metric: 'power_w', targetWindow: 60, medals: { gold: 400 } } } });
  const coord = made.coordinate;
  assert.deepEqual(ch.efforts(coord), { kind: 'best_effort', metric: 'power_w', lowerIsBetter: false, list: [], best: null }, 'empty before any ride');
  ch.joinChallenge(coord);

  const ride = (id, watts, at, sport = 'cycling') => ({
    rideId: id, summary: { day: '2026-01-0' + id.slice(1) },
    ride: { start: at, sport, pauses: [], samples: Array.from({ length: 300 }, (_, t) => ({ t, distance: t * 8, power: watts, heartRate: 140 })) },
    fitBytes: new TextEncoder().encode(`fit-${id}-${watts}`), athlete: {},
  });
  await ch.autoGradeRides([ride('r1', 250, clock + 10_000), ride('r2', 280, clock + 20_000), ride('r3', 999, clock + 30_000, 'running')]);
  let e = ch.efforts(coord);
  assert.deepEqual(e.list.map((x) => [x.rideId, x.value, x.day]), [['r2', 280, '2026-01-02'], ['r1', 250, '2026-01-01']], 'newest first; another sport is not an effort');
  assert.equal(e.best.rideId, 'r2');

  // the same ride graded again: one entry, its newest value
  await ch.autoGradeRides([ride('r1', 300, clock)]);
  e = ch.efforts(coord);
  assert.equal(e.list.length, 2);
  assert.equal(e.list.find((x) => x.rideId === 'r1').value, 300);
  assert.equal(e.best.rideId, 'r1');

  // earlier rides: logged, never earned
  const earnedBefore = JSON.stringify(ch.earned());
  assert.equal(await ch.scanEfforts(coord, [ride('r4', 500, clock - 400 * 86_400_000)]), 1);
  assert.equal(JSON.stringify(ch.earned()), earnedBefore, 'a scan earns nothing');
  assert.equal(ch.efforts(coord).best.rideId, 'r4');
  assert.equal(ch.efforts(coord).list.at(-1).rideId, 'r4', 'the oldest last');

  // kept with the rest of the state
  assert.deepEqual(make().efforts(coord), ch.efforts(coord));

  // a segment: lower is better
  const seg = await ch.createV2({ id: '8'.repeat(16), title: 'Col', sport: 'cycling', spec: { v: 2, gv: 2,
    block: { kind: 'segment', polyline: '_p~iF~ps|U_ulLnnqC_mqNvxq`@', lengthM: 1200, startBearingDeg: 10, finishBearingDeg: 20, gateM: 25, corridorM: 40, minCoveragePct: 90, medals: { gold: 360 } } } });
  assert.equal(ch.efforts(seg.coordinate).lowerIsBetter, true);
  const totals = await ch.createV2({ id: '9'.repeat(16), title: 'Km', sport: 'cycling', spec: { v: 2, gv: 2, block: { kind: 'totals', metric: 'distance_m', medals: { gold: 10_000 } } } });
  assert.equal(ch.efforts(totals.coordinate), null, 'only one-ride challenges');

  // forgotten: the log goes too
  ch.forget(coord);
  assert.equal(JSON.parse(m.get('daftfit:challenges.v1')).efforts[coord], undefined);
});

test('own efforts: an edit of the effort itself starts the log again, a new title keeps it; a damaged log or full storage never stops a medal', async () => {
  const { createChallenges } = await import('../src/daft-backend/challenges.js');
  const { createClubs } = await import('../src/daft-backend/clubs.js');
  const sk = generateSecretKey();
  const pk = getPublicKey(sk);
  const m = new Map();
  let fullFor = '';
  const storage = { getItem: (k) => m.get(k) ?? null, setItem: (k, v) => { if (fullFor && JSON.parse(v).efforts?.[fullFor]) throw new Error('QuotaExceededError'); m.set(k, String(v)); } };
  const sharing = { async publish(t) { return { event: finalizeEvent(t, sk) }; }, async query() { return []; } };
  let clock = 1_765_300_000_000;
  const ch = createChallenges({ storage, sharing, clubs: createClubs({ storage: { getItem: () => null, setItem: () => {} }, sharing, getPubkey: () => pk }), getPubkey: () => pk, now: () => (clock += 1000) });
  const spec = (window) => ({ v: 2, gv: 2, block: { kind: 'best_effort', scale: 'absolute', metric: 'power_w', targetWindow: window, medals: { gold: 400 } } });
  const made = await ch.createV2({ id: 'a'.repeat(16), title: 'Best minute', sport: 'cycling', spec: spec(60) });
  const coord = made.coordinate;
  ch.joinChallenge(coord);
  const ride = (id, watts) => ({
    rideId: id, summary: {},
    ride: { start: clock + 10_000, sport: 'cycling', pauses: [], samples: Array.from({ length: 400 }, (_, t) => ({ t, distance: t * 8, power: watts, heartRate: 140 })) },
    fitBytes: new TextEncoder().encode(`fit-${id}-${watts}`), athlete: {},
  });
  await ch.autoGradeRides([ride('r1', 250)]);
  assert.equal(ch.efforts(coord).list.length, 1);

  clock += 60_000;
  await ch.createV2({ id: 'a'.repeat(16), title: 'Best minute!', sport: 'cycling', spec: spec(60) });
  assert.equal(ch.efforts(coord).list.length, 1, 'a new title: the same effort');
  clock += 60_000;
  await ch.createV2({ id: 'a'.repeat(16), title: 'Best minute!', sport: 'cycling', spec: spec(300) });
  assert.deepEqual(ch.efforts(coord).list, [], 'another effort: earlier values no longer compare');

  // a damaged log: read as empty, grading goes on
  const s = JSON.parse(m.get('daftfit:challenges.v1'));
  s.efforts = { [coord]: 'junk' };
  m.set('daftfit:challenges.v1', JSON.stringify(s));
  assert.deepEqual(ch.efforts(coord).list, []);
  const { newlyEarned } = await ch.autoGradeRides([ride('r2', 450)]);
  assert.deepEqual(newlyEarned.map((e) => e.medal), ['gold']);
  assert.equal(ch.efforts(coord).list[0].rideId, 'r2');

  // no room for the log: the medal is still earned
  const other = await ch.createV2({ id: 'b'.repeat(16), title: 'Five', sport: 'cycling', spec: spec(300) });
  ch.joinChallenge(other.coordinate);
  fullFor = other.coordinate;
  const res = await ch.autoGradeRides([ride('r3', 450)]);
  fullFor = '';
  assert.ok(res.newlyEarned.some((e) => e.coordinate === other.coordinate), 'the medal, without the log');
  assert.deepEqual(ch.efforts(other.coordinate).list, []);
});
