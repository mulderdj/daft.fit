// Phase 9b Batch 1: grading a ride against a challenge from the .fit, on the
// rider's device: compliance, drift, W'bal floor, blocks of sessions.
import test from 'node:test';
import assert from 'node:assert/strict';
import { gradeBlock, gradeRide } from '../src/daft-backend/challenge-grader.js';
import { canonicalProof } from '../src/daft-protocol/challenges.js';

const START = Date.UTC(2026, 11, 7, 9, 0, 0);
const FTP = 250;
const RULES = { id: '0123456789abcdef', title: 'Threshold', tier: 'silver', sport: 'cycling' };
const fit = (n = 1) => new TextEncoder().encode(`synthetic fit ${n}`);

// a workout: 5 min easy, then reps × 4 min at 300 W with 2 min easy, 5 min easy
function workoutRide({ reps = 4, rideWatts = () => 300, hr = () => 150, sport = 'cycling', start = START } = {}) {
  const intervals = [{ duration: 300, steps: [{ duration: 300, power: 150 }] }];
  for (let r = 0; r < reps; r++) intervals.push({ duration: 240, steps: [{ duration: 240, power: 300 }] }, { duration: 120, steps: [{ duration: 120, power: 150 }] });
  intervals.push({ duration: 300, steps: [{ duration: 300, power: 150 }] });
  const samples = [];
  let rep = -1;
  for (const iv of intervals) {
    const work = iv.steps[0].power === 300;
    if (work) rep++;
    for (let i = 0; i < iv.duration; i++) {
      const t = samples.length;
      samples.push({ t, power: work ? rideWatts(rep) : 150, heartRate: hr(t), cadence: 90, speed: 9, lat: 45.1, lon: 5.7 });
    }
  }
  return { start, sport, samples, laps: [], pauses: [], workout: { meta: { name: 'w' }, intervals } };
}

// steady riding for the drift tests: 60 min at 200 W, heart rate from hr(t)
const steadyRide = (hr, { seconds = 3600, power = 200 } = {}) => ({
  start: START, sport: 'cycling', laps: [], pauses: [], workout: null,
  samples: Array.from({ length: seconds }, (_, t) => ({ t, power, heartRate: hr(t, seconds), speed: 9 })),
});

test('compliance: time-weighted share of work ridden within ±5 % of target', () => {
  const all = gradeRide({ ride: workoutRide(), fitBytes: fit(), rules: { ...RULES, minCompliancePct: 85 }, athlete: { ftp: FTP } });
  assert.equal(all.proof.compliance_pct, 100);
  assert.ok(all.pass);

  // edges: 5 % over counts, 6 % over doesn't
  assert.equal(gradeRide({ ride: workoutRide({ rideWatts: () => 315 }), fitBytes: fit(), rules: RULES, athlete: { ftp: FTP } }).proof.compliance_pct, 100);
  // one of four reps 10 % over: 75 %
  const one = gradeRide({ ride: workoutRide({ rideWatts: (r) => (r === 2 ? 330 : 300) }), fitBytes: fit(), rules: { ...RULES, minCompliancePct: 85 }, athlete: { ftp: FTP } });
  assert.equal(one.proof.compliance_pct, 75);
  assert.deepEqual(one.reasons, ['compliance']);
  assert.equal(gradeRide({ ride: workoutRide({ rideWatts: (r) => (r === 2 ? 318 : 300) }), fitBytes: fit(), rules: RULES, athlete: { ftp: FTP } }).proof.compliance_pct, 75);

  // no workout: no compliance, so a compliance goal fails
  const free = gradeRide({ ride: steadyRide(() => 140), fitBytes: fit(), rules: { ...RULES, minCompliancePct: 50 }, athlete: { ftp: FTP } });
  assert.equal(free.proof.compliance_pct, null);
  assert.deepEqual(free.reasons, ['compliance']);
});

test('drift: power per heartbeat, second half against first; at the limit passes', () => {
  const rules = { ...RULES, maxDriftTenths: 50 };
  const hrUp = (to) => (t, n) => (t < 600 + (n - 600) / 2 ? 140 : to);
  const ok = gradeRide({ ride: steadyRide(hrUp(147)), fitBytes: fit(), rules, athlete: { ftp: FTP } });
  assert.equal(ok.proof.cardiac_drift_pct, 4.8);
  assert.ok(ok.pass);
  const high = gradeRide({ ride: steadyRide(hrUp(150)), fitBytes: fit(), rules, athlete: { ftp: FTP } });
  assert.equal(high.proof.cardiac_drift_pct, 6.7);
  assert.deepEqual(high.reasons, ['drift']);
  // too short to tell: a drift goal fails rather than passing on nothing
  const short = gradeRide({ ride: steadyRide(() => 140, { seconds: 1800 }), fitBytes: fit(), rules, athlete: { ftp: FTP } });
  assert.equal(short.proof.cardiac_drift_pct, null);
  assert.deepEqual(short.reasons, ['drift']);
});

test("W'bal floor: lowest W'bal as a share of W', against CP", () => {
  const samples = [...Array.from({ length: 300 }, () => 150), ...Array.from({ length: 60 }, () => 450), ...Array.from({ length: 300 }, () => 150)]
    .map((power, t) => ({ t, power, heartRate: 150 }));
  const g = gradeRide({ ride: { start: START, sport: 'cycling', samples, laps: [], pauses: [] }, fitBytes: fit(), rules: { ...RULES, minDurationS: 60 }, athlete: { ftp: FTP, cp: 250, wprime: 20_000 } });
  assert.equal(g.proof.min_w_bal_pct, 40);
  assert.equal(gradeRide({ ride: { start: START, sport: 'cycling', samples, laps: [], pauses: [] }, fitBytes: fit(), rules: { ...RULES, minDurationS: 60 }, athlete: { ftp: FTP } }).proof.min_w_bal_pct, null);
});

test('duration and sport; paused time does not count; runs have no compliance or W\'bal', () => {
  const ride = steadyRide(() => 140, { seconds: 4000 });
  ride.pauses = [{ start: 1000, end: 1600 }];
  const g = gradeRide({ ride, fitBytes: fit(), rules: { ...RULES, minDurationS: 3600 }, athlete: { ftp: FTP } });
  assert.equal(g.proof.duration_s, 3400);
  assert.deepEqual(g.reasons, ['duration']);

  const run = { ...steadyRide(() => 150), sport: 'running' };
  const r = gradeRide({ ride: run, fitBytes: fit(), rules: { ...RULES, minDurationS: 600 }, athlete: { ftp: FTP, cp: 250, wprime: 20000 } });
  assert.deepEqual(r.reasons, ['sport']);
  assert.equal(r.proof.compliance_pct, null);
  assert.equal(r.proof.min_w_bal_pct, null);
  assert.ok(gradeRide({ ride: run, fitBytes: fit(), rules: { ...RULES, sport: 'multisport', minDurationS: 600 }, athlete: { ftp: FTP } }).pass);
});

test('the same file gives the same proof; the proof holds no position, device or key', () => {
  const a = gradeRide({ ride: workoutRide(), fitBytes: fit(7), rules: RULES, athlete: { ftp: FTP, cp: 260, wprime: 18000 } });
  const b = gradeRide({ ride: workoutRide(), fitBytes: fit(7), rules: RULES, athlete: { ftp: FTP, cp: 260, wprime: 18000 } });
  assert.equal(canonicalProof(a.proof), canonicalProof(b.proof));
  assert.equal(a.proof.fit_sha256_prefix, a.fitSha256.slice(0, 12));
  assert.equal(a.proof.completed_at, '2026-12-07T09:34:00Z');
  assert.notEqual(gradeRide({ ride: workoutRide(), fitBytes: fit(8), rules: RULES, athlete: { ftp: FTP } }).proof.fit_sha256_prefix, a.proof.fit_sha256_prefix);
  assert.doesNotMatch(canonicalProof(a.proof), /45\.1|5\.7|lat|lon|serial|device/);
});

test('blocks: enough qualifying sessions inside the window; the same file counts once', () => {
  const rules = { ...RULES, minDurationS: 1800, minSessions: 3, windowDays: 7 };
  const day = (d, n) => gradeRide({ ride: workoutRide({ start: START + d * 86_400_000 }), fitBytes: fit(n), rules, athlete: { ftp: FTP } });
  const three = [day(0, 1), day(2, 2), day(5, 3)];
  const ok = gradeBlock(rules, three);
  assert.ok(ok.pass);
  assert.equal(ok.proof.sessions, 3);
  assert.equal(ok.proof.duration_s, three.reduce((s, g) => s + g.proof.duration_s, 0));
  assert.equal(ok.proof.completed_at, three[2].proof.completed_at);
  assert.deepEqual(gradeBlock(rules, [...three].reverse()).proof, ok.proof);

  assert.equal(gradeBlock(rules, [day(0, 1), day(2, 2), day(9, 3)]).pass, false, 'one outside the window');
  assert.equal(gradeBlock(rules, [day(0, 1), day(2, 1), day(5, 3)]).sessions, 2, 'the same file twice');
  const short = gradeRide({ ride: steadyRide(() => 140, { seconds: 600 }), fitBytes: fit(9), rules, athlete: { ftp: FTP } });
  assert.equal(gradeBlock(rules, [day(0, 1), short, day(5, 3)]).pass, false, 'a session that misses the per-session goal');
});

test('distance and climb goals: from the file, only in the proof when the challenge asks', () => {
  const samples = Array.from({ length: 3600 }, (_, t) => ({ t, power: 200, heartRate: 140, distance: t * 10, altitude: 200 + Math.floor(t / 10) * 2 - (t % 600 < 10 ? 0 : 0) }));
  const ride = { start: START, sport: 'cycling', samples, laps: [], pauses: [] };
  const g = gradeRide({ ride, fitBytes: fit(), rules: { ...RULES, minDistanceM: 30_000, minClimbM: 500 }, athlete: { ftp: FTP } });
  assert.equal(g.proof.distance_m, 35_990);
  assert.equal(g.proof.climb_m, 718);
  assert.ok(g.pass);
  assert.deepEqual(gradeRide({ ride, fitBytes: fit(), rules: { ...RULES, minDistanceM: 40_000, minClimbM: 800 }, athlete: { ftp: FTP } }).reasons, ['distance', 'climb']);
  const plain = gradeRide({ ride, fitBytes: fit(), rules: { ...RULES, minDurationS: 600 }, athlete: { ftp: FTP } });
  assert.ok(!('distance_m' in plain.proof) && !('climb_m' in plain.proof));
});

test('gv=2 totals, despiked climb, countEarlierInWindow, and sliding rolling windows filtered by joinedAt', async () => {
  const { gradeTotalsV2, despikedClimbOf } = await import('../src/daft-backend/challenge-grader.js');
  const { dryRunChallenge } = await import('../src/daft-backend/challenges.js');

  // Barometric spike (+45 m for 1 sample) is ignored by despikedClimbOf (gv=2)
  const spiked = Array.from({ length: 601 }, (_, t) => ({
    t,
    altitude: 100 + t * 0.2 + (t === 200 ? 45 : 0),
  }));
  assert.equal(despikedClimbOf(spiked), 120);

  const mkEntry = (dayStr, km, idx) => {
    const startMs = Date.parse(`${dayStr}T09:00:00Z`);
    return {
      rideId: `e${idx}`,
      day: dayStr,
      ride: {
        start: startMs,
        sport: 'cycling',
        pauses: [],
        samples: Array.from({ length: 1800 }, (_, t) => ({ t, distance: (t / 1799) * km * 1000, power: 200, heartRate: 140 })),
      },
      fitBytes: fit(100 + idx),
      summary: { id: `e${idx}`, start: startMs, day: dayStr, tss: 60 },
      athlete: { ftp: 250, lthr: 170 },
    };
  };

  const entries = [
    mkEntry('2026-03-02', 80, 1),
    mkEntry('2026-03-10', 90, 2),
    mkEntry('2026-03-11', 90, 3),
    mkEntry('2026-03-12', 90, 4),
  ];
  const joinedMidMarch = Date.parse('2026-03-05T00:00:00Z');

  // Dates: every ride inside them counts, joined or not -> March 2 ride (80 km) included -> 350 km -> Gold (340 km)
  const specDefault = {
    v: 2,
    gv: 2,
    window: { kind: 'dates', from: '2026-03-01', to: '2026-03-31' },
    block: { kind: 'totals', metric: 'distance_m', medals: { bronze: 100_000, silver: 250_000, gold: 340_000 } },
  };
  const resAfterJoin = gradeTotalsV2({ sport: 'cycling', spec: specDefault, entries, joinedAt: joinedMidMarch });
  assert.equal(resAfterJoin.medal, 'gold');
  assert.equal(resAfterJoin.value, 350_000);

  // No window: counts from joining -> March 2 ride excluded -> 270 km -> Silver (250 km)
  const { window: _w, ...specOpen } = specDefault;
  const resOpen = gradeTotalsV2({ sport: 'cycling', spec: specOpen, entries, joinedAt: joinedMidMarch });
  assert.equal(resOpen.medal, 'silver');
  assert.equal(resOpen.value, 270_000);

  // countEarlierInWindow = true (as before) -> 350 km -> Gold
  const specCountEarlier = {
    ...specDefault,
    window: { ...specDefault.window, countEarlierInWindow: true },
  };
  const resWithEarlier = gradeTotalsV2({ sport: 'cycling', spec: specCountEarlier, entries, joinedAt: joinedMidMarch });
  assert.equal(resWithEarlier.medal, 'gold');
  assert.equal(resWithEarlier.value, 350_000);

  // Streak days: March 10, 11, 12 = 3-day streak
  const streakSpec = {
    v: 2,
    gv: 2,
    window: { kind: 'rolling', days: 14 },
    block: { kind: 'totals', metric: 'streak_days', medals: { bronze: 2, gold: 3 } },
  };
  const streakRes = gradeTotalsV2({ sport: 'cycling', spec: streakSpec, entries, joinedAt: joinedMidMarch });
  assert.equal(streakRes.medal, 'gold');
  assert.equal(streakRes.value, 3);

  // Dry-run calibration reports cumulative medal & session count ignoring joinedAt
  const dr = dryRunChallenge({ sport: 'cycling', spec: specDefault, entries });
  assert.equal(dr.kind, 'totals');
  assert.equal(dr.medal, 'gold');
  assert.equal(dr.qualifyingSessions, 4);
});

test('gv=2 per-ride limits and segment grading: maxAvgHrPctLthr fails closed when frozen LTHR is unset', async () => {
  const { gradeRideV2 } = await import('../src/daft-backend/challenge-grader.js');
  const { segmentFromTrack } = await import('../src/daft-backend/segment-matcher.js');

  const pts = Array.from({ length: 41 }, (_, i) => ({ lat: 45.1 + (i * 25) / 111_195, lon: 5.7 }));
  const seg = segmentFromTrack(pts);
  const samples = Array.from({ length: 130 }, (_, t) => ({
    t,
    lat: 45.1 + (-40 + t * 10) / 111_195,
    lon: 5.7,
    power: 240,
    heartRate: 150,
  }));
  const ride = { start: START, sport: 'cycling', samples, pauses: [], laps: [] };
  const spec = {
    v: 2,
    gv: 2,
    limits: { maxAvgHrPctLthr: 90 },
    block: {
      kind: 'segment',
      polyline: seg.polyline,
      lengthM: seg.lengthM,
      startBearingDeg: seg.startBearingDeg,
      finishBearingDeg: seg.finishBearingDeg,
      gateM: seg.gateM,
      corridorM: seg.corridorM,
      minCoveragePct: seg.minCoveragePct,
      medals: { bronze: 150, silver: 120, gold: 105 },
    },
  };

  // Unset LTHR -> MUST fail closed with reason 'lthr'
  const noLthr = gradeRideV2({ ride, fitBytes: fit(201), sport: 'cycling', spec, athlete: { ftp: 250, lthr: null } });
  assert.equal(noLthr.pass, false);
  assert.ok(noLthr.reasons.includes('lthr'));

  // LTHR = 160 -> 90% = 144 bpm < 150 bpm -> fails with 'hr'
  const tooHighHr = gradeRideV2({ ride, fitBytes: fit(201), sport: 'cycling', spec, athlete: { ftp: 250, lthr: 160 } });
  assert.equal(tooHighHr.pass, false);
  assert.ok(tooHighHr.reasons.includes('hr'));

  // LTHR = 170 -> 90% = 153 bpm >= 150 bpm -> passes and earns Gold (~100s <= 105s)
  const ok = gradeRideV2({ ride, fitBytes: fit(201), sport: 'cycling', spec, athlete: { ftp: 250, lthr: 170 } });
  assert.equal(ok.pass, true);
  assert.equal(ok.medal, 'gold');
  assert.equal(ok.proof.avg_hr_bpm, 150);
  assert.equal(ok.proof.segment_time_s, 100);
});

// ==================== Slice 2: best effort, workout, quest (gv = 2) ====================

import { gradeRideV2, gradeQuestV2 } from '../src/daft-backend/challenge-grader.js';
import { workoutStepsSha256 } from '../src/daft-protocol/challenges.js';

/** the workoutRide above as %FTP steps at FTP 250 (150 W = 60 %, 300 W = 120 %) */
function workoutSteps(reps = 4) {
  const steps = [{ d: 300, from: 60 }];
  for (let r = 0; r < reps; r++) steps.push({ d: 240, from: 120 }, { d: 120, from: 60 });
  steps.push({ d: 300, from: 60 });
  return steps;
}
const workoutSpec = (steps = workoutSteps(), extra = {}) => ({
  v: 2, gv: 2,
  block: { kind: 'workout', scale: 'personal', targetType: 'power', steps, workoutSha256: workoutStepsSha256(steps), medals: { bronze: 80, silver: 90, gold: 95 }, ...extra },
});
const v2 = (ride, spec, athlete = { ftp: FTP }, summary = null) =>
  gradeRideV2({ ride, fitBytes: fit(), sport: ride.sport === 'running' ? 'running' : 'cycling', spec, athlete, summary });

test('workout: the challenge\'s own steps, ridden on target, earn gold with a completed share', () => {
  const g = v2(workoutRide(), workoutSpec());
  assert.equal(g.pass, true, g.reasons.join());
  assert.equal(g.medal, 'gold');
  assert.equal(g.proof.compliance_pct, 100);
  assert.equal(g.proof.completed_pct, 100);
  assert.equal(g.proof.gv, 2);
  canonicalProof(g.proof);
});

test('workout: more than 16 steps grade the same way', () => {
  const steps = workoutSteps(8);
  assert.ok(steps.length > 16);
  const g = v2(workoutRide({ reps: 8 }), workoutSpec(steps));
  assert.equal(g.medal, 'gold');
});

test('workout: reps 10 % under target earn no medal', () => {
  const g = v2(workoutRide({ rideWatts: () => 270 }), workoutSpec());
  assert.equal(g.pass, false);
  assert.deepEqual(g.reasons, ['medals']);
  assert.equal(g.value, 0);
});

test('workout: a ride that followed a different workout does not count', () => {
  const g = v2(workoutRide({ reps: 3 }), workoutSpec());
  assert.deepEqual(g.reasons, ['workout']);
});

test('workout: stopping after half the reps falls short of the completed share', () => {
  const ride = workoutRide();
  ride.samples = ride.samples.slice(0, 300 + 2 * 360);
  const g = v2(ride, workoutSpec());
  assert.ok(g.reasons.includes('completed'), g.reasons.join());
});

/** a flat run: 10 min easy at 3 m/s, then reps × 3 min at `fast` with 2 min at 3 m/s */
function intervalRun({ reps = 4, fast = () => 4.5, sub = undefined } = {}) {
  const speeds = [...Array(600).fill(3)];
  for (let r = 0; r < reps; r++) speeds.push(...Array(180).fill(fast(r)), ...Array(120).fill(3));
  let d = 0;
  return { start: START, sport: 'running', ...(sub ? { subSport: sub } : {}), laps: [], pauses: [], workout: null,
    samples: speeds.map((v, t) => ({ t, speed: v, distance: (d += v), altitude: 100, heartRate: 150 })) };
}
// threshold pace 240 s/km = 4.17 m/s; 4.5 m/s = 108 %
const paceSteps = (reps = 4) => {
  const steps = [{ d: 600, from: 72 }];
  for (let r = 0; r < reps; r++) steps.push({ d: 180, from: 108 }, { d: 120, from: 72 });
  return steps;
};
const paceSpec = (steps = paceSteps(), extra = {}) => ({
  v: 2, gv: 2, block: { kind: 'workout', scale: 'personal', targetType: 'pace', steps, workoutSha256: workoutStepsSha256(steps), medals: { bronze: 50, gold: 90 }, ...extra },
});

test('pace workout: reps at the target pace (flat-adjusted) earn gold; only the harder steps count', () => {
  const g = v2(intervalRun(), paceSpec(), {}, { runningPace: 240 });
  assert.equal(g.pass, true, g.reasons.join());
  assert.equal(g.medal, 'gold');
  assert.equal(g.proof.completed_pct, 100);
});

test('pace workout: reps 10 % slow miss; s/km steps work without a threshold', () => {
  const slow = v2(intervalRun({ fast: () => 4.05 }), paceSpec(), {}, { runningPace: 240 });
  assert.equal(slow.medal, null);
  assert.equal(slow.value, 0);
  const abs = [{ d: 600, from: 333, unit: 'spk' }, { d: 180, from: 222, unit: 'spk' }];
  const g = v2(intervalRun({ reps: 1 }), { v: 2, gv: 2, block: { kind: 'workout', scale: 'absolute', targetType: 'pace', steps: abs, workoutSha256: workoutStepsSha256(abs), medals: { gold: 90 } } }, {}, {});
  assert.equal(g.medal, 'gold', g.reasons.join());
});

test('pace goals: no threshold fails closed; a treadmill workout counts, a treadmill best does not; a ride is not a run', () => {
  assert.deepEqual(v2(intervalRun(), paceSpec(), {}, {}).reasons, ['threshold']);
  assert.equal(v2(intervalRun({ sub: 'treadmill' }), paceSpec(), {}, { runningPace: 240 }).medal, 'gold');
  assert.deepEqual(v2(runRide(), effortSpec('run_distance_s', { gold: 240 }, 1000), {}, { runningPace: 240, subSport: 'treadmill' }).reasons, ['pace-not-comparable']);
  assert.deepEqual(v2(runRide(), effortSpec('run_distance_s', { gold: 240 }, 1000), {}, { runningPace: 240, subSport: 'trail' }).reasons, ['pace-not-comparable']);
  assert.deepEqual(v2(workoutRide(), paceSpec(), {}, { runningPace: 240 }).reasons, ['sport']);
});

/** an hour at 200 W with five minutes at 350 W in the middle */
const effortRide = (extra = {}) => ({
  start: START, sport: 'cycling', laps: [], pauses: [], workout: null, ...extra,
  samples: Array.from({ length: 3600 }, (_, t) => ({ t, power: t >= 1800 && t < 2100 ? 350 : 200, heartRate: 140, speed: 9 })),
});
const effortSpec = (metric, medals, targetWindow = 300) => ({
  v: 2, gv: 2,
  block: { kind: 'best_effort', scale: metric === 'power_pct_ftp' || metric === 'run_gap_pct_cs' ? 'personal' : 'absolute', metric, targetWindow, medals },
});

test('best effort: best 5 min power in watts', () => {
  const g = v2(effortRide(), effortSpec('power_w', { bronze: 300, silver: 340, gold: 360 }));
  assert.equal(g.value, 350);
  assert.equal(g.medal, 'silver');
  assert.equal(g.proof.best_value, 350);
});

test('best effort: % of FTP uses the FTP of the ride\'s day, not today\'s', () => {
  const g = v2(effortRide({ ftp: 280 }), effortSpec('power_pct_ftp', { gold: 130 }), { ftp: 250 });
  assert.equal(g.value, 125);
  assert.equal(g.medal, null);
  const today = v2(effortRide(), effortSpec('power_pct_ftp', { gold: 130 }), { ftp: 250 });
  assert.equal(today.value, 140);
  assert.equal(today.medal, 'gold');
});

test('best effort: W/kg without a weight fails closed', () => {
  const g = v2(effortRide(), effortSpec('power_wkg', { gold: 4 }), { ftp: 250 });
  assert.deepEqual(g.reasons, ['weight']);
  const kg = v2(effortRide(), effortSpec('power_wkg', { gold: 4 }), { ftp: 250, weight: 70 });
  assert.equal(kg.value, 5);
  assert.equal(kg.medal, 'gold');
});

test('best effort: two-decimal W/kg that floats cannot hold exactly (4.35) still build and grade', () => {
  const g = v2(effortRide(), effortSpec('power_wkg', { silver: 4.15, gold: 4.35 }), { ftp: 250, weight: 350 / 4.35 });
  assert.equal(g.value, 4.35);
  assert.equal(g.medal, 'gold', g.reasons.join());
  assert.equal(g.proof.best_value, 4.35);
});

/** a flat run at 4 m/s (4:10 /km), distance from the watch */
const runRide = (seconds = 1500) => ({
  start: START, sport: 'running', laps: [], pauses: [], workout: null,
  samples: Array.from({ length: seconds }, (_, t) => ({ t, speed: 4, distance: t * 4, heartRate: 150, altitude: 200 })),
});

test('best effort: fastest 1 km on foot, lower is better', () => {
  const g = v2(runRide(), effortSpec('run_distance_s', { bronze: 300, silver: 270, gold: 240 }, 1000));
  assert.equal(g.value, 250);
  assert.equal(g.medal, 'silver');
});

test('best effort: grade-adjusted pace as a share of threshold pace', () => {
  const g = v2(runRide(), effortSpec('run_gap_pct_cs', { gold: 95 }, 600), {}, { runningPace: 250 });
  assert.ok(g.value > 95 && g.value <= 101, String(g.value));
  assert.equal(g.medal, 'gold');
  const none = v2(runRide(), effortSpec('run_gap_pct_cs', { gold: 95 }, 600), {}, {});
  assert.deepEqual(none.reasons, ['threshold']);
});

// quests roll up their parts' medals
const P = (n) => `30009:${'a'.repeat(64)}:daft.fit:challenge:${String(n).repeat(16)}`;
const proofAt = (iso, prefix = 'aaaaaaaaaaaa') => ({ v: 2, gv: 2, medal: 'gold', fit_sha256_prefix: prefix, completed_at: iso, duration_s: 600, compliance_pct: null, cardiac_drift_pct: null, min_w_bal_pct: null });
const questSpec = (block) => ({ v: 2, gv: 2, block: { kind: 'quest', medalRule: 'lowest', parts: [P(1), P(2), P(3)], ...block } });

test('quest all: every part earned, medal is the lowest of them', () => {
  const parts = [
    { coordinate: P(1), medal: 'gold', proof: proofAt('2026-12-01T10:00:00Z', '111111111111') },
    { coordinate: P(2), medal: 'bronze', proof: proofAt('2026-12-02T10:00:00Z', '222222222222') },
    { coordinate: P(3), medal: 'silver', proof: proofAt('2026-12-03T10:00:00Z', '333333333333') },
  ];
  const g = gradeQuestV2({ spec: questSpec({ mode: 'all' }), parts });
  assert.equal(g.medal, 'bronze');
  assert.equal(g.proof.sessions, 3);
  assert.equal(g.proof.session_hashes.length, 3);
  canonicalProof(g.proof);
  const missing = gradeQuestV2({ spec: questSpec({ mode: 'all' }), parts: parts.slice(0, 2) });
  assert.deepEqual(missing.reasons, ['parts']);
  assert.deepEqual(missing.progress, { done: 2, of: 3 });
});

test('quest any: the best N parts count', () => {
  const parts = [
    { coordinate: P(1), medal: 'gold', proof: proofAt('2026-12-01T10:00:00Z') },
    { coordinate: P(3), medal: 'bronze', proof: proofAt('2026-12-03T10:00:00Z') },
  ];
  assert.equal(gradeQuestV2({ spec: questSpec({ mode: 'any', minParts: 1 }), parts }).medal, 'gold');
  assert.equal(gradeQuestV2({ spec: questSpec({ mode: 'any', minParts: 2 }), parts }).medal, 'bronze');
});

test('quest ordered: parts out of order do not complete it', () => {
  const at = ['2026-12-01T10:00:00Z', '2026-12-03T10:00:00Z', '2026-12-02T10:00:00Z'];
  const parts = [1, 2, 3].map((n, i) => ({ coordinate: P(n), medal: 'gold', proof: proofAt(at[i]) }));
  assert.deepEqual(gradeQuestV2({ spec: questSpec({ mode: 'ordered' }), parts }).reasons, ['order']);
  parts[2].proof = proofAt('2026-12-04T10:00:00Z');
  assert.equal(gradeQuestV2({ spec: questSpec({ mode: 'ordered' }), parts }).pass, true);
});

test('quest sameRide: every part on one file; fixed medal', () => {
  const same = [1, 2, 3].map((n) => ({ coordinate: P(n), medal: 'silver', proof: proofAt('2026-12-01T10:00:00Z', 'abcdefabcdef') }));
  const g = gradeQuestV2({ spec: questSpec({ mode: 'all', sameRide: true, medalRule: 'fixed', fixedTier: 'gold' }), parts: same });
  assert.equal(g.medal, 'gold');
  assert.equal(g.proof.fit_sha256_prefix, 'abcdefabcdef');
  assert.equal(g.proof.sessions, 1);
  same[1].proof = proofAt('2026-12-01T10:00:00Z', '999999999999');
  assert.deepEqual(gradeQuestV2({ spec: questSpec({ mode: 'all', sameRide: true }), parts: same }).reasons, ['same-ride']);
});
