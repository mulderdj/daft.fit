// @ts-check
//
// Grades rides against a challenge on the rider's own device, from the .fit
// itself (Phase 9b Batch 1 + Challenge Studio Slice 1). Pure and versioned:
//   - gv = 1 (frozen Phase 9b): gradeRide() and gradeBlock()
//   - gv = 2 (Challenge Studio): version-dispatched per-block graders with
//     earned Bronze/Silver/Gold/Signature medals, per-ride limits (frozen LTHR
//     fail-closed), despiked elevation gain, GPS segment matching (elapsed time
//     with stops included), and cumulative period totals.
//
// A proof carries no position, device or key: only a 48-bit fingerprint of
// the file(s), when the ride ended, and the measured numbers.

import { sha256 } from '@noble/hashes/sha2.js';
import { bytesToHex } from '@noble/hashes/utils.js';
import { intervalsFromSteps } from '../analysis/intervals.js';
import { plannedVsActual } from '../analysis/ride.js';
import { analyseRun, isOnFoot } from '../analysis/run.js';
import { SessionStats } from '../analytics.js';
import { localDay, daysBetween } from '../training/dates.js';
import { isWhere, paceComparable } from '../training/sports.js';
import { decouplingOf } from '../training/summary.js';
import { canonicalProof, GRADER_V2, PROOF_V2, PROOF_VERSION } from '../daft-protocol/challenges.js';
import { matchSegment } from './segment-matcher.js';

const ON_TARGET_PCT = 5;
const DAY_S = 86_400;
const SPIKE_WINDOW = 15;
const SPIKE_M = 8;

/** @typedef {import('../daft-protocol/challenges.js').ChallengeRules} ChallengeRules */
/** @typedef {import('../daft-protocol/challenges.js').ChallengeSpecV2} ChallengeSpecV2 */
/** @typedef {import('../daft-protocol/challenges.js').MedalThresholds} MedalThresholds */
/** @typedef {import('../daft-protocol/challenges.js').Tier} Tier */
/** @typedef {import('../daft-protocol/challenges.js').Proof} Proof */
/** @typedef {{ftp?: number, cp?: number | null, wprime?: number, weight?: number, lthr?: number | null, runningPace?: number | null}} Athlete */
/** @typedef {{pass: boolean, reasons: string[], proof: Proof, fitSha256: string}} Graded */

const MEDAL_ORDER = /** @type {const} */ (['bronze', 'silver', 'gold', 'signature']);

/** @param {Tier | null | undefined} medal */
function medalRankOf(medal) {
  return medal ? MEDAL_ORDER.indexOf(medal) : -1;
}

/**
 * Highest medal earned for `value` against `medals`, or null.
 * @param {MedalThresholds} medals
 * @param {number | null | undefined} value
 * @param {{lowerIsBetter?: boolean}} [opts]
 * @returns {Tier | null}
 */
function earnedMedalOf(medals, value, { lowerIsBetter = false } = {}) {
  if (value === null || value === undefined || !Number.isFinite(value)) return null;
  const meets = (/** @type {number | undefined} */ target) =>
    target !== undefined && (lowerIsBetter ? value <= target : value >= target);
  if (medals.signature !== undefined) return meets(medals.signature) ? 'signature' : null;
  if (meets(medals.gold)) return 'gold';
  if (meets(medals.silver)) return 'silver';
  if (meets(medals.bronze)) return 'bronze';
  return null;
}

/**
 * Next un-earned medal threshold above `earned`, for progress bars.
 * @param {MedalThresholds} medals
 * @param {Tier | null} earned
 * @returns {{medal: Tier, target: number} | null}
 */
function nextMedalTargetOf(medals, earned) {
  if (medals.signature !== undefined) {
    return earned === 'signature' ? null : { medal: 'signature', target: medals.signature };
  }
  const order = /** @type {const} */ (['bronze', 'silver', 'gold']);
  const startIdx = earned ? order.indexOf(/** @type {'bronze' | 'silver' | 'gold'} */ (earned)) + 1 : 0;
  for (let i = Math.max(0, startIdx); i < order.length; i++) {
    const m = order[i];
    if (medals[m] !== undefined) return { medal: m, target: /** @type {number} */ (medals[m]) };
  }
  return null;
}

/** @param {any} ride */
function sportOf(ride) {
  if (isOnFoot(ride.sport)) return 'running';
  return 'cycling';
}

/** @param {any[]} samples @param {{start: number, end: number}[]} pauses */
function activeOf(samples, pauses) {
  return samples.filter((_, t) => !pauses.some((p) => t >= p.start && t < p.end));
}

/** @param {any} ride @param {number} ftp */
function complianceOf(ride, ftp) {
  if (!ride.workout?.intervals?.length || !(ftp > 0)) return null;
  const { intervals } = intervalsFromSteps(ride.workout, ride.samples, { ftp, pauses: ride.pauses ?? [], laps: ride.laps ?? [] });
  const reps = plannedVsActual(intervals, ride.samples);
  const planned = reps.reduce((s, r) => s + r.planned, 0);
  if (!(planned > 0)) return null;
  const on = reps.filter((r) => r.status === 'done' && r.diffPct !== null && Math.abs(r.diffPct) <= ON_TARGET_PCT)
    .reduce((s, r) => s + Math.min(r.duration, r.planned), 0);
  return Math.round((on / planned) * 100);
}

/**
 * gv=2 workout scores against a given workout (the challenge's own, not the
 * one in the file): compliance as v1 (share of planned work time within ±5 %
 * of target) and the share of planned work time ridden at all.
 * @param {any} ride @param {any} workout @param {number} ftp
 * @returns {{compliance: number | null, completed: number | null}}
 */
function workoutScoresOf(ride, workout, ftp) {
  if (!workout?.intervals?.length) return { compliance: null, completed: null };
  const { intervals } = intervalsFromSteps(workout, ride.samples, { ftp, pauses: ride.pauses ?? [], laps: ride.laps ?? [] });
  const reps = plannedVsActual(intervals, ride.samples);
  const planned = reps.reduce((sum, r) => sum + r.planned, 0);
  if (!(planned > 0)) return { compliance: null, completed: null };
  const on = reps.filter((r) => r.status === 'done' && r.diffPct !== null && Math.abs(r.diffPct) <= ON_TARGET_PCT)
    .reduce((sum, r) => sum + Math.min(r.duration, r.planned), 0);
  const ridden = reps.reduce((sum, r) => sum + Math.min(Math.max(0, r.duration), r.planned), 0);
  return { compliance: Math.round((on / planned) * 100), completed: Math.round((ridden / planned) * 100) };
}

/**
 * A v2 workout's steps in the app's workout shape: %FTP steps at `ftp`, watt
 * steps as they are; a ramp is ridden as two halves (its start, then its end).
 * @param {ReadonlyArray<{d: number, from: number, to?: number, unit?: string}>} steps
 * @param {number} ftp @param {{name?: string, description?: string}} [meta]
 */
function workoutFromSteps(steps, ftp, meta = {}) {
  const watts = (/** @type {number} */ v, /** @type {string} */ unit) => (unit === 'w' ? Math.round(v) : Math.round((v / 100) * ftp));
  return {
    meta: { name: meta.name ?? '', description: meta.description ?? '' },
    intervals: steps.map((st) => {
      const unit = st.unit ?? 'pct';
      const pFrom = watts(st.from, unit);
      const pTo = st.to !== undefined ? watts(st.to, unit) : pFrom;
      return {
        duration: st.d,
        steps: pFrom === pTo
          ? [{ duration: st.d, power: pFrom }]
          : [{ duration: Math.floor(st.d / 2), power: pFrom }, { duration: st.d - Math.floor(st.d / 2), power: pTo }],
      };
    }),
  };
}

/**
 * Whether the ride followed this workout: the file's own workout has the same
 * intervals, each within 1 s. (The file keeps watts, so the durations are what
 * can be compared across FTP changes.)
 * @param {any} ride @param {{intervals: Array<{duration: number}>}} expected
 */
function followedWorkout(ride, expected) {
  const got = ride.workout?.intervals;
  if (!Array.isArray(got) || got.length !== expected.intervals.length) return false;
  return got.every((iv, i) => Math.abs(Number(iv?.duration) - expected.intervals[i].duration) <= 1);
}

/**
 * gv=2 running pace workout: the challenge's steps laid over the run from
 * its first moving second (pauses left out), each step's flat-adjusted pace
 * against its target. The harder steps count (those above the easiest
 * target; all when every step is the same): on target within ±5 %, the
 * share of their time ridden at all as the completed share.
 * @param {any} ride @param {ReadonlyArray<{d: number, from: number, to?: number, unit?: string}>} steps
 * @param {number | null} thresholdSpeed metres per second at threshold pace (for % steps)
 * @returns {{compliance: number | null, completed: number | null}}
 */
function paceScoresOf(ride, steps, thresholdSpeed) {
  const samples = ride.samples ?? [];
  const run = analyseRun(samples, { pauses: ride.pauses ?? [] });
  const gap = run?.series?.gap;
  if (!gap) return { compliance: null, completed: null };
  const pauses = ride.pauses ?? [];
  const idx = samples.map((/** @type {any} */ x, /** @type {number} */ i) => i)
    .filter((/** @type {number} */ i) => !pauses.some((/** @type {any} */ p) => (samples[i].t ?? i) >= p.start && (samples[i].t ?? i) < p.end));
  const first = idx.findIndex((/** @type {number} */ i) => Number.isFinite(gap[i]));
  if (first < 0) return { compliance: null, completed: null };
  const timeline = idx.slice(first);
  const speedOf = (/** @type {number} */ v, /** @type {string | undefined} */ unit) => (unit === 'spk' ? 1000 / v : thresholdSpeed ? (v / 100) * thresholdSpeed : NaN);
  const targets = steps.map((st) => (speedOf(st.from, st.unit) + speedOf(st.to ?? st.from, st.unit)) / 2);
  if (targets.some((v) => !Number.isFinite(v) || v <= 0)) return { compliance: null, completed: null };
  const easiest = Math.min(...targets);
  const counts = targets.map((v) => v > easiest * 1.0001 || targets.every((x) => Math.abs(x - easiest) < 1e-9));
  let pos = 0, planned = 0, ridden = 0, on = 0;
  steps.forEach((st, k) => {
    const window = timeline.slice(pos, pos + st.d);
    pos += st.d;
    if (!counts[k]) return;
    const vals = window.map((/** @type {number} */ i) => gap[i]).filter((/** @type {any} */ v) => Number.isFinite(v));
    const done = Math.min(st.d, vals.length);
    planned += st.d;
    ridden += done;
    const mean = vals.length ? vals.reduce((/** @type {number} */ a, /** @type {number} */ b) => a + b, 0) / vals.length : NaN;
    if (done >= st.d * 0.5 && Math.abs(mean / targets[k] - 1) * 100 <= ON_TARGET_PCT) on += done;
  });
  if (!(planned > 0)) return { compliance: null, completed: null };
  return { compliance: Math.round((on / planned) * 100), completed: Math.round((ridden / planned) * 100) };
}

/** Best mean of `values` over `window` consecutive seconds (missing counts as 0). @param {Array<number | null | undefined>} values @param {number} window */
function bestMeanOver(values, window) {
  if (values.length < window) return null;
  let sum = 0, best = -Infinity;
  for (let i = 0; i < values.length; i++) {
    sum += Number.isFinite(values[i]) ? /** @type {number} */ (values[i]) : 0;
    if (i >= window) sum -= Number.isFinite(values[i - window]) ? /** @type {number} */ (values[i - window]) : 0;
    if (i >= window - 1 && sum > best) best = sum;
  }
  return Number.isFinite(best) ? best / window : null;
}

/**
 * Fastest time over `metres`, from one sample per second (pauses removed):
 * the file's distance, else speed summed; the start interpolated between
 * samples, so the time has tenths.
 * @param {any[]} active @param {number} metres
 */
function fastestOver(active, metres) {
  const fromFile = active.map((x) => x?.distance);
  const dist = fromFile.filter((x) => Number.isFinite(x)).length > active.length / 2
    ? (() => { let last = 0; return fromFile.map((x) => (Number.isFinite(x) ? (last = x) : last)); })()
    : (() => { let d = 0; return active.map((x) => (d += Number.isFinite(x?.speed) && x.speed > 0 ? x.speed : 0)); })();
  let best = null, i = 0;
  for (let j = 1; j < dist.length; j++) {
    if (dist[j] - dist[0] < metres) continue;
    while (i + 1 < j && dist[j] - dist[i + 1] >= metres) i++;
    const startAt = dist[j] - metres;
    const span = dist[i + 1] - dist[i];
    const frac = span > 0 ? Math.min(1, Math.max(0, (startAt - dist[i]) / span)) : 0;
    const t = j - (i + frac);
    if (best === null || t < best) best = t;
  }
  return best === null ? null : Math.round(best * 10) / 10;
}

/** @param {any[]} active @param {number} cp @param {number} wprime */
function minWbalPct(active, cp, wprime) {
  if (!(cp > 0) || !(wprime > 0) || !active.some((s) => s.power > 0)) return null;
  let wbal = wprime, low = wprime;
  for (const s of active) {
    const p = s.power > 0 ? s.power : 0;
    if (p < cp) wbal += (cp - p) * Math.min(1, (wprime - wbal) / wprime);
    else wbal -= p - cp;
    if (wbal < low) low = wbal;
  }
  return Math.max(0, Math.min(100, Math.round((low / wprime) * 100)));
}

/** Metres covered: the file's distance, else speed summed. @param {any[]} active */
function distanceOf(active) {
  const d = active.map((s) => s.distance).filter((x) => Number.isFinite(x));
  if (d.length > 1) return Math.round(Math.max(...d) - Math.min(...d));
  const sum = active.reduce((m, s) => m + (Number.isFinite(s.speed) && s.speed > 0 ? s.speed : 0), 0);
  return sum > 0 ? Math.round(sum) : null;
}

/** Frozen gv=1 climb: rises between raw 10 s altitude readings. @param {any[]} active */
function climbOf(active) {
  const alt = active.filter((_, i) => i % 10 === 0).map((s) => s.altitude).filter((x) => Number.isFinite(x));
  if (alt.length < 2) return null;
  let up = 0;
  for (let i = 1; i < alt.length; i++) if (alt[i] > alt[i - 1]) up += alt[i] - alt[i - 1];
  return Math.round(up);
}

/**
 * gv=2 climb: replaces >8 m barometric/GPS spikes with the 15 s median before
 * summing 10 s rises.
 * @param {any[]} active
 */
function despikedClimbOf(active) {
  const half = Math.floor(SPIKE_WINDOW / 2);
  const smoothed = active.map((s, i) => {
    if (!Number.isFinite(s?.altitude)) return null;
    const xs = [];
    for (let k = Math.max(0, i - half); k <= Math.min(active.length - 1, i + half); k++) {
      if (Number.isFinite(active[k]?.altitude)) xs.push(active[k].altitude);
    }
    if (xs.length < 3) return s.altitude;
    xs.sort((a, b) => a - b);
    const m = xs[Math.floor(xs.length / 2)];
    return Math.abs(s.altitude - m) <= SPIKE_M ? s.altitude : m;
  });
  const alt = smoothed.filter((_, i) => i % 10 === 0).filter((x) => x !== null);
  if (alt.length < 2) return null;
  let up = 0;
  for (let i = 1; i < alt.length; i++) if (alt[i] > alt[i - 1]) up += alt[i] - alt[i - 1];
  return Math.round(up);
}

/** @param {any[]} active */
function avgHrOf(active) {
  const hrs = active.map((s) => s?.heartRate).filter((h) => Number.isFinite(h) && h > 0);
  if (!hrs.length) return null;
  return Math.round(hrs.reduce((a, b) => a + b, 0) / hrs.length);
}

/** @param {any[]} active */
function workKjOf(active) {
  let joules = 0, hasPower = false;
  for (const s of active) {
    if (Number.isFinite(s?.power) && s.power > 0) {
      hasPower = true;
      joules += s.power;
    }
  }
  return hasPower ? Math.round(joules / 1000) : 0;
}

/** @param {any[]} active @param {any} ride @param {Athlete} athlete @param {any} [summary] */
function rideTssOf(active, ride, athlete, summary) {
  if (Number.isFinite(summary?.tss) && summary.tss > 0) return Math.round(summary.tss);
  const onFoot = sportOf(ride) === 'running';
  if (onFoot) {
    const pace = athlete.runningPace ?? summary?.runningPace ?? null;
    const thresholdSpeed = pace && pace > 0 ? 1000 / pace : null;
    const run = analyseRun(ride.samples ?? [], { pauses: ride.pauses ?? [], thresholdSpeed });
    return Number.isFinite(run?.rtss) ? Math.round(/** @type {number} */ (run.rtss)) : 0;
  }
  const ftp = athlete.ftp ?? ride.ftp ?? summary?.ftp ?? 0;
  if (!(ftp > 0) || !active.some((s) => s.power > 0)) return 0;
  const stats = new SessionStats({ ftp, weight: athlete.weight ?? summary?.weight ?? 75 });
  for (const s of active) stats.push({ power: s.power ?? 0, heartRate: s.heartRate ?? 0, cadence: s.cadence ?? 0 });
  const sum = stats.summary();
  return Number.isFinite(sum.tss) ? Math.round(sum.tss) : 0;
}

/** @param {Uint8Array} bytes */
const sha256Hex = (bytes) => bytesToHex(sha256(bytes));

/** @param {number} ms */
const isoSeconds = (ms) => new Date(Math.floor(ms / 1000) * 1000).toISOString().replace('.000Z', 'Z');

// ==================== Frozen gv = 1 (Phase 9b) ====================

/**
 * One ride against one v1 challenge's per-session goals.
 * @param {{ride: any, fitBytes: Uint8Array, rules: ChallengeRules, athlete?: Athlete}} input
 * @returns {Graded}
 */
function gradeRide({ ride, fitBytes, rules, athlete = {} }) {
  const pauses = ride.pauses ?? [];
  const active = activeOf(ride.samples ?? [], pauses);
  const sport = sportOf(ride);
  const ftp = athlete.ftp ?? ride.ftp ?? 0;
  const onFoot = sport === 'running';
  const drift = onFoot
    ? analyseRun(ride.samples ?? [], { pauses })?.decoupling ?? null
    : (active.some((s) => s.power > 0) && active.some((s) => s.heartRate > 0) ? decouplingOf(active) : null);
  const fitSha256 = sha256Hex(fitBytes);
  /** @type {Proof} */
  const proof = {
    v: PROOF_VERSION,
    fit_sha256_prefix: fitSha256.slice(0, 12),
    completed_at: isoSeconds((ride.start ?? 0) + (ride.samples?.length ?? 0) * 1000),
    duration_s: active.length,
    compliance_pct: onFoot ? null : complianceOf(ride, ftp),
    cardiac_drift_pct: typeof drift === 'number' && Number.isFinite(drift) ? Math.round(drift * 10) / 10 : null,
    min_w_bal_pct: onFoot ? null : minWbalPct(active, athlete.cp ?? ftp, athlete.wprime ?? 0),
    ...(rules.minDistanceM !== undefined ? { distance_m: distanceOf(active) } : {}),
    ...(rules.minClimbM !== undefined ? { climb_m: climbOf(active) } : {}),
  };
  canonicalProof(proof);
  const reasons = [];
  if (rules.sport !== 'multisport' && rules.sport !== sport) reasons.push('sport');
  if (rules.minDurationS !== undefined && proof.duration_s < rules.minDurationS) reasons.push('duration');
  if (rules.minDistanceM !== undefined && !((proof.distance_m ?? 0) >= rules.minDistanceM)) reasons.push('distance');
  if (rules.minClimbM !== undefined && !((proof.climb_m ?? 0) >= rules.minClimbM)) reasons.push('climb');
  if (rules.minCompliancePct !== undefined && (proof.compliance_pct === null || proof.compliance_pct < rules.minCompliancePct)) reasons.push('compliance');
  if (rules.maxDriftTenths !== undefined && (proof.cardiac_drift_pct === null || proof.cardiac_drift_pct * 10 > rules.maxDriftTenths)) reasons.push('drift');
  return { pass: reasons.length === 0, reasons, proof, fitSha256 };
}

/**
 * Frozen gv = 1 block of sessions: the latest qualifying ride and those before
 * it inside the window. Passes with enough of them; the proof sums the block.
 * @param {ChallengeRules} rules @param {Graded[]} graded
 * @returns {{pass: boolean, reasons: string[], proof: Proof | null, sessions: number}}
 */
function gradeBlock(rules, graded) {
  if (rules.minSessions === undefined || rules.windowDays === undefined) throw new Error('Not a block challenge');
  const good = graded.filter((g) => g.pass).sort((a, b) => Date.parse(a.proof.completed_at) - Date.parse(b.proof.completed_at));
  if (!good.length) return { pass: false, reasons: ['sessions'], proof: null, sessions: 0 };
  const last = Date.parse(good[good.length - 1].proof.completed_at);
  const inWindow = [...new Map(good.filter((g) => last - Date.parse(g.proof.completed_at) < rules.windowDays * DAY_S * 1000)
    .map((g) => [g.fitSha256, g])).values()];
  const n = inWindow.length;
  if (n < rules.minSessions) return { pass: false, reasons: ['sessions'], proof: null, sessions: n };
  const all = (/** @type {(p: Proof) => number | null} */ f) => (inWindow.some((g) => f(g.proof) === null) ? null : inWindow.map((g) => /** @type {number} */ (f(g.proof))));
  const comp = all((p) => p.compliance_pct), drift = all((p) => p.cardiac_drift_pct), wbal = all((p) => p.min_w_bal_pct);
  /** @type {Proof} */
  const proof = {
    v: PROOF_VERSION,
    fit_sha256_prefix: sha256Hex(new TextEncoder().encode(inWindow.map((g) => g.fitSha256).sort().join('\n'))).slice(0, 12),
    completed_at: good[good.length - 1].proof.completed_at,
    duration_s: inWindow.reduce((s, g) => s + g.proof.duration_s, 0),
    compliance_pct: comp && Math.min(...comp),
    cardiac_drift_pct: drift && Math.max(...drift),
    min_w_bal_pct: wbal && Math.min(...wbal),
    ...(rules.minDistanceM !== undefined ? { distance_m: inWindow.reduce((m, g) => m + (g.proof.distance_m ?? 0), 0) } : {}),
    ...(rules.minClimbM !== undefined ? { climb_m: inWindow.reduce((m, g) => m + (g.proof.climb_m ?? 0), 0) } : {}),
    sessions: n,
  };
  canonicalProof(proof);
  return { pass: true, reasons: [], proof, sessions: n };
}

// ==================== Challenge Studio gv = 2 ====================

/**
 * Checks sport, env, date window, joinedAt cutoff, and per-ride limits on one ride.
 * @param {{
 *   ride: any, fitBytes: Uint8Array, sport: 'cycling' | 'running' | 'multisport',
 *   spec: ChallengeSpecV2, athlete?: Athlete, summary?: any, joinedAt?: number | null,
 * }} input
 */
function evaluateRideBaseV2({ ride, fitBytes, sport: ruleSport, spec, athlete = {}, summary = null, joinedAt = null }) {
  const pauses = ride.pauses ?? [];
  const active = activeOf(ride.samples ?? [], pauses);
  const rideSport = sportOf(ride);
  const onFoot = rideSport === 'running';
  const ftp = athlete.ftp ?? ride.ftp ?? summary?.ftp ?? 0;
  const lthr = athlete.lthr ?? summary?.lthr ?? null;
  const startMs = Number(ride.start ?? summary?.start ?? 0);
  const endMs = startMs + (ride.samples?.length ?? summary?.duration ?? 0) * 1000;
  const day = summary?.day ?? localDay(startMs);
  const fitSha256 = sha256Hex(fitBytes);

  const driftRaw = onFoot
    ? analyseRun(ride.samples ?? [], { pauses })?.decoupling ?? null
    : (active.some((s) => s.power > 0) && active.some((s) => s.heartRate > 0) ? decouplingOf(active) : null);
  const cardiacDriftPct = typeof driftRaw === 'number' && Number.isFinite(driftRaw) ? Math.round(driftRaw * 10) / 10 : null;
  const minWbal = onFoot ? null : minWbalPct(active, athlete.cp ?? ftp, athlete.wprime ?? 0);
  const avgHr = avgHrOf(active);

  const reasons = [];
  if (ruleSport !== 'multisport' && ruleSport !== rideSport) reasons.push('sport');
  if (spec.env && spec.env !== 'any') {
    const whereMeta = {
      sport: ride.sport ?? summary?.sport ?? rideSport,
      subSport: ride.subSport ?? summary?.subSport ?? null,
      source: summary?.source,
      id: summary?.id,
    };
    if (!isWhere(whereMeta, spec.env)) reasons.push('env');
  }
  // a challenge with dates counts every ride inside them, whenever the rider
  // joined; a rolling or open one counts from joining, unless it says otherwise
  const countEarlier = spec.window?.countEarlierInWindow === true || spec.window?.kind === 'dates';
  if (Number.isFinite(joinedAt) && joinedAt !== null && !countEarlier && startMs < joinedAt) {
    reasons.push('before-join');
  }
  if (spec.window?.kind === 'dates' && (day < spec.window.from || day > spec.window.to)) {
    reasons.push('window');
  }

  const lim = spec.limits;
  if (lim) {
    if (lim.minDurationS !== undefined && active.length < lim.minDurationS) reasons.push('duration');
    if (lim.maxAvgHrBpm !== undefined && (avgHr === null || avgHr > lim.maxAvgHrBpm)) reasons.push('hr');
    if (lim.maxAvgHrPctLthr !== undefined) {
      // Locked rule: fail closed if frozen ride-date LTHR is unset or HR missing
      if (!(typeof lthr === 'number' && Number.isFinite(lthr) && lthr > 0)) reasons.push('lthr');
      else if (avgHr === null || avgHr > (lim.maxAvgHrPctLthr / 100) * lthr) reasons.push('hr');
    }
    if (lim.maxDriftTenths !== undefined && (cardiacDriftPct === null || cardiacDriftPct * 10 > lim.maxDriftTenths)) {
      reasons.push('drift');
    }
    if (lim.minWbalPct !== undefined && (minWbal === null || minWbal < lim.minWbalPct)) {
      reasons.push('wbal');
    }
  }

  return {
    reasons,
    active,
    rideSport,
    onFoot,
    ftp,
    lthr,
    startMs,
    endMs,
    day,
    fitSha256,
    completedAt: isoSeconds(endMs),
    cardiacDriftPct,
    minWbal,
    avgHr,
    hasHrLimit: Boolean(lim && (lim.maxAvgHrBpm !== undefined || lim.maxAvgHrPctLthr !== undefined)),
  };
}

/**
 * Grades a single ride against a single-ride v2 block (`segment` in Slice 1;
 * `best_effort` and `workout` added in Slice 2).
 * @param {{
 *   ride: any, fitBytes: Uint8Array, sport: 'cycling' | 'running' | 'multisport',
 *   spec: ChallengeSpecV2, athlete?: Athlete, summary?: any, joinedAt?: number | null,
 *   assets?: {segmentPolyline?: string, segmentPoints?: Array<{lat: number, lon: number}>, workoutSteps?: Array<{d: number, from: number, to?: number, unit?: string}>}
 * }} input
 */
function gradeRideV2({ ride, fitBytes, sport, spec, athlete = {}, summary = null, joinedAt = null, assets = {} }) {
  const base = evaluateRideBaseV2({ ride, fitBytes, sport, spec, athlete, summary, joinedAt });
  const block = spec.block;

  if (block.kind === 'segment') {
    const segInput = {
      ...block,
      polyline: block.polyline ?? assets.segmentPolyline,
      points: assets.segmentPoints,
    };
    const match = matchSegment(segInput, ride.samples ?? []);
    const reasons = [...base.reasons];
    if (!match.matched || !match.best) reasons.push(match.reason ?? 'segment');
    const value = match.best?.elapsedS ?? null;
    const medal = reasons.length === 0 ? earnedMedalOf(block.medals, value, { lowerIsBetter: true }) : null;
    if (reasons.length === 0 && !medal) reasons.push('medals');
    const next = nextMedalTargetOf(block.medals, medal);
    if (!medal || !match.best) {
      return { pass: false, medal: null, value, next, reasons, proof: null, fitSha256: base.fitSha256 };
    }
    /** @type {Proof} */
    const proof = {
      v: PROOF_V2,
      gv: GRADER_V2,
      medal,
      fit_sha256_prefix: base.fitSha256.slice(0, 12),
      completed_at: base.completedAt,
      duration_s: base.active.length,
      compliance_pct: null,
      cardiac_drift_pct: base.cardiacDriftPct,
      min_w_bal_pct: base.minWbal,
      segment_time_s: match.best.elapsedS,
      start_offset_s: match.best.startOffsetS,
      finish_offset_s: match.best.finishOffsetS,
      coverage_pct: match.best.coveragePct,
      ...(base.hasHrLimit && base.avgHr !== null ? { avg_hr_bpm: base.avgHr } : {}),
    };
    canonicalProof(proof);
    return { pass: true, medal, value, next, reasons: [], proof, fitSha256: base.fitSha256 };
  }

  // thresholds as they were on the ride's day: the file's FTP, else the one
  // kept with the ride, else today's
  const frozenFtp = ride.ftp ?? summary?.ftp ?? athlete.ftp ?? 0;

  if (block.kind === 'best_effort') {
    const reasons = [...base.reasons];
    let value = null;
    const m = block.metric;
    if (m === 'power_w' || m === 'power_wkg' || m === 'power_pct_ftp') {
      const watts = base.active.some((x) => x?.power > 0) ? bestMeanOver(base.active.map((x) => x?.power), block.targetWindow) : null;
      if (watts === null) reasons.push('power');
      else if (m === 'power_w') value = Math.round(watts * 10) / 10;
      else if (m === 'power_wkg') {
        const kg = summary?.weight ?? athlete.weight ?? null;
        if (!(kg > 0)) reasons.push('weight');
        else value = Math.round((watts / kg) * 100) / 100;
      } else if (!(frozenFtp > 0)) reasons.push('ftp');
      else value = Math.round((watts / frozenFtp) * 1000) / 10;
    } else if (!paceComparable({ sport: summary?.sport ?? ride.sport, subSport: summary?.subSport ?? ride.subSport })) {
      reasons.push('pace-not-comparable');   // treadmill and trail runs: their pace doesn't compare
    } else if (m === 'run_distance_s') {
      value = fastestOver(base.active, block.targetWindow);
      if (value === null) reasons.push('distance');
    } else {
      const pace = summary?.runningPace ?? athlete.runningPace ?? null;
      const gaps = analyseRun(ride.samples ?? [], { pauses: ride.pauses ?? [] })?.series?.gap ?? null;
      const gap = gaps ? bestMeanOver(gaps, block.targetWindow) : null;
      if (!(pace > 0)) reasons.push('threshold');
      else if (gap === null || !(gap > 0)) reasons.push('pace');
      else value = Math.round((gap / (1000 / pace)) * 1000) / 10;
    }
    const lowerIsBetter = m === 'run_distance_s';
    const medal = reasons.length === 0 ? earnedMedalOf(block.medals, value, { lowerIsBetter }) : null;
    if (reasons.length === 0 && !medal) reasons.push('medals');
    const next = nextMedalTargetOf(block.medals, medal);
    if (!medal || value === null) return { pass: false, medal: null, value, next, reasons, proof: null, fitSha256: base.fitSha256 };
    /** @type {Proof} */
    const proof = {
      v: PROOF_V2,
      gv: GRADER_V2,
      medal,
      fit_sha256_prefix: base.fitSha256.slice(0, 12),
      completed_at: base.completedAt,
      duration_s: base.active.length,
      compliance_pct: null,
      cardiac_drift_pct: base.cardiacDriftPct,
      min_w_bal_pct: base.minWbal,
      best_value: value,
      ...(base.hasHrLimit && base.avgHr !== null ? { avg_hr_bpm: base.avgHr } : {}),
    };
    canonicalProof(proof);
    return { pass: true, medal, value, next, reasons: [], proof, fitSha256: base.fitSha256 };
  }

  if (block.kind === 'workout') {
    const reasons = [...base.reasons];
    const steps = block.steps ?? assets.workoutSteps ?? null;
    let scores = { compliance: /** @type {number | null} */ (null), completed: /** @type {number | null} */ (null) };
    if (!steps?.length) reasons.push('workout-file');
    else if (block.targetType === 'pace') {
      const pace = summary?.runningPace ?? athlete.runningPace ?? null;
      // flat-adjusted pace outdoors; on a treadmill or a flat run that is the steady speed itself
      if (sportOf(ride) !== 'running') reasons.push('sport');
      else if (block.scale === 'personal' && !(pace > 0)) reasons.push('threshold');
      else {
        scores = paceScoresOf(ride, steps, pace > 0 ? 1000 / pace : null);
        if (scores.completed === null || scores.completed < (block.minCompletedPct ?? 85)) reasons.push('completed');
      }
    }
    else if (block.scale === 'personal' && !(frozenFtp > 0)) reasons.push('ftp');
    else {
      const expected = workoutFromSteps(steps, frozenFtp);
      if (!followedWorkout(ride, expected)) reasons.push('workout');
      else {
        scores = workoutScoresOf(ride, expected, frozenFtp);
        if (scores.completed === null || scores.completed < (block.minCompletedPct ?? 85)) reasons.push('completed');
      }
    }
    const value = scores.compliance;
    const medal = reasons.length === 0 ? earnedMedalOf(block.medals, value) : null;
    if (reasons.length === 0 && !medal) reasons.push('medals');
    const next = nextMedalTargetOf(block.medals, medal);
    if (!medal || value === null) return { pass: false, medal: null, value, next, reasons, proof: null, fitSha256: base.fitSha256 };
    /** @type {Proof} */
    const proof = {
      v: PROOF_V2,
      gv: GRADER_V2,
      medal,
      fit_sha256_prefix: base.fitSha256.slice(0, 12),
      completed_at: base.completedAt,
      duration_s: base.active.length,
      compliance_pct: value,
      cardiac_drift_pct: base.cardiacDriftPct,
      min_w_bal_pct: base.minWbal,
      completed_pct: /** @type {number} */ (scores.completed),
      ...(base.hasHrLimit && base.avgHr !== null ? { avg_hr_bpm: base.avgHr } : {}),
    };
    canonicalProof(proof);
    return { pass: true, medal, value, next, reasons: [], proof, fitSha256: base.fitSha256 };
  }

  throw new Error(`Unsupported single-ride block in gradeRideV2: ${block.kind}`);
}

/**
 * A quest from the medals earned on its parts (never from rides directly):
 *   all       every part earned
 *   any       at least `minParts` parts earned (the best ones count)
 *   ordered   every part earned, each no earlier than the one before it
 *   sameRide  (with all) every part earned on the same file
 * The medal is the lowest of the counted parts, or the quest's fixed tier.
 * @param {{spec: ChallengeSpecV2, parts: Array<{coordinate: string, medal: Tier | null, proof: Proof | null}>}} input
 */
function gradeQuestV2({ spec, parts }) {
  if (spec.block.kind !== 'quest') throw new Error('Not a quest');
  const block = spec.block;
  const byCoord = new Map(parts.map((x) => [x.coordinate, x]));
  const earnedParts = block.parts.map((c) => byCoord.get(c)).filter((x) => x?.medal && x.proof);
  const need = block.mode === 'any' ? /** @type {number} */ (block.minParts) : block.parts.length;
  const progress = { done: earnedParts.length, of: need };
  const fail = (/** @type {string} */ reason) => ({ pass: false, medal: null, value: earnedParts.length, next: null, reasons: [reason], proof: null, progress });
  if (earnedParts.length < need) return fail('parts');

  let counted = /** @type {Array<{coordinate: string, medal: Tier, proof: Proof}>} */ (earnedParts);
  if (block.mode === 'any') counted = [...counted].sort((a, b) => medalRankOf(b.medal) - medalRankOf(a.medal)).slice(0, need);
  if (block.mode === 'ordered') {
    const times = block.parts.map((c) => Date.parse(/** @type {Proof} */ (byCoord.get(c)?.proof).completed_at));
    if (times.some((t, i) => i > 0 && t < times[i - 1])) return fail('order');
  }
  if (block.sameRide && new Set(counted.map((x) => x.proof.fit_sha256_prefix)).size !== 1) return fail('same-ride');

  const medal = block.medalRule === 'fixed'
    ? /** @type {Tier} */ (block.fixedTier)
    : counted.reduce((low, x) => (medalRankOf(x.medal) < medalRankOf(low) ? x.medal : low), counted[0].medal);
  const prefixes = counted.map((x) => x.proof.fit_sha256_prefix);
  const last = counted.reduce((a, x) => (Date.parse(x.proof.completed_at) > Date.parse(a.proof.completed_at) ? x : a), counted[0]);
  /** @type {Proof} */
  const proof = {
    v: PROOF_V2,
    gv: GRADER_V2,
    medal,
    fit_sha256_prefix: block.sameRide ? prefixes[0] : sha256Hex(new TextEncoder().encode([...prefixes].sort().join('\n'))).slice(0, 12),
    completed_at: last.proof.completed_at,
    duration_s: block.sameRide ? last.proof.duration_s : counted.reduce((sum, x) => sum + x.proof.duration_s, 0),
    compliance_pct: null,
    cardiac_drift_pct: null,
    min_w_bal_pct: null,
    sessions: block.sameRide ? 1 : counted.length,
    session_hashes: [...new Set(prefixes)].slice(0, 60),
  };
  canonicalProof(proof);
  return { pass: true, medal, value: counted.length, next: null, reasons: [], proof, progress };
}

/** @param {string[]} days sorted YYYY-MM-DD */
function longestStreakDays(days) {
  const uniq = [...new Set(days)].sort();
  if (!uniq.length) return { count: 0, days: /** @type {string[]} */ ([]) };
  let bestStart = 0, bestLen = 1, curStart = 0, curLen = 1;
  for (let i = 1; i < uniq.length; i++) {
    if (daysBetween(uniq[i - 1], uniq[i]) === 1) {
      curLen++;
      if (curLen >= bestLen) { bestLen = curLen; bestStart = curStart; }
    } else {
      curStart = i;
      curLen = 1;
    }
  }
  return { count: bestLen, days: uniq.slice(bestStart, bestStart + bestLen) };
}

/**
 * Grades a cumulative `totals` v2 challenge across a set of rides.
 * Supports fixed date windows (`dates`), sliding `rolling` windows (filtered by
 * `ride.start >= joinedAt` unless `countEarlierInWindow: true`), and open windows.
 *
 * @param {{
 *   sport: 'cycling' | 'running' | 'multisport',
 *   spec: ChallengeSpecV2,
 *   entries: Array<{rideId?: string, ride: any, fitBytes: Uint8Array, athlete?: Athlete, summary?: any}>,
 *   joinedAt?: number | null,
 * }} input
 */
function gradeTotalsV2({ sport, spec, entries, joinedAt = null }) {
  if (spec.block.kind !== 'totals') throw new Error('Not a totals challenge');
  const block = spec.block;

  // Evaluate each session once and deduplicate by fitSha256
  const qualified = [];
  const seenHashes = new Set();
  for (const item of entries) {
    const base = evaluateRideBaseV2({
      ride: item.ride,
      fitBytes: item.fitBytes,
      sport,
      spec,
      athlete: item.athlete,
      summary: item.summary,
      joinedAt,
    });
    if (base.reasons.length > 0) continue;
    if (block.minSessionS !== undefined && base.active.length < block.minSessionS) continue;
    if (seenHashes.has(base.fitSha256)) continue;
    seenHashes.add(base.fitSha256);

    const distanceM = distanceOf(base.active) ?? (Number.isFinite(item.summary?.distance) ? Math.round(item.summary.distance) : 0);
    const climbM = despikedClimbOf(base.active) ?? 0;
    const workKj = workKjOf(base.active) || (Number.isFinite(item.summary?.kj) ? Math.round(item.summary.kj) : 0);
    const tss = rideTssOf(base.active, item.ride, item.athlete ?? {}, item.summary);
    qualified.push({
      ...base,
      rideId: item.rideId ?? item.summary?.id ?? null,
      distanceM,
      climbM,
      workKj,
      tss,
    });
  }

  qualified.sort((a, b) => a.endMs - b.endMs);

  /** @param {typeof qualified} slice */
  const scoreWindow = (slice) => {
    if (!slice.length) return { value: 0, used: /** @type {typeof qualified} */ ([]) };
    if (block.metric === 'streak_days') {
      const streak = longestStreakDays(slice.map((s) => s.day));
      const daySet = new Set(streak.days);
      return { value: streak.count, used: slice.filter((s) => daySet.has(s.day)) };
    }
    let total = 0;
    for (const s of slice) {
      if (block.metric === 'distance_m') total += s.distanceM;
      else if (block.metric === 'duration_s') total += s.active.length;
      else if (block.metric === 'climb_m') total += s.climbM;
      else if (block.metric === 'work_kj') total += s.workKj;
      else if (block.metric === 'tss') total += s.tss;
      else if (block.metric === 'sessions') total += 1;
    }
    return { value: Math.round(total), used: slice };
  };

  let best = { value: 0, used: /** @type {typeof qualified} */ ([]) };
  if (spec.window?.kind === 'rolling') {
    const spanMs = spec.window.days * DAY_S * 1000;
    for (const anchor of qualified) {
      const slice = qualified.filter((q) => q.endMs <= anchor.endMs && anchor.endMs - q.endMs < spanMs);
      const scored = scoreWindow(slice);
      if (scored.value >= best.value) best = scored;
    }
  } else {
    best = scoreWindow(qualified);
  }

  const medal = earnedMedalOf(block.medals, best.value, { lowerIsBetter: false });
  const next = nextMedalTargetOf(block.medals, medal);
  if (!medal || !best.used.length) {
    return {
      pass: false,
      medal: null,
      value: best.value,
      next,
      reasons: [qualified.length === 0 ? 'no-qualifying-rides' : 'medals'],
      proof: null,
      rideIds: best.used.map((u) => u.rideId).filter(Boolean),
    };
  }

  const used = best.used;
  const last = used[used.length - 1];
  const combinedHash = used.length === 1
    ? used[0].fitSha256.slice(0, 12)
    : sha256Hex(new TextEncoder().encode(used.map((u) => u.fitSha256).sort().join('\n'))).slice(0, 12);
  const drifts = used.some((u) => u.cardiacDriftPct === null) ? null : Math.max(...used.map((u) => /** @type {number} */ (u.cardiacDriftPct)));
  const wbals = used.some((u) => u.minWbal === null) ? null : Math.min(...used.map((u) => /** @type {number} */ (u.minWbal)));
  const avgHrs = used.some((u) => u.avgHr === null) ? null : Math.round(used.reduce((a, u) => a + /** @type {number} */ (u.avgHr), 0) / used.length);

  /** @type {Proof} */
  const proof = {
    v: PROOF_V2,
    gv: GRADER_V2,
    medal,
    fit_sha256_prefix: combinedHash,
    completed_at: last.completedAt,
    duration_s: Math.min(60 * 86_400, used.reduce((s, u) => s + u.active.length, 0)),   // the proof's own limits
    compliance_pct: null,
    cardiac_drift_pct: drifts,
    min_w_bal_pct: wbals,
    ...(block.metric === 'distance_m' ? { distance_m: best.value } : {}),
    ...(block.metric === 'climb_m' ? { climb_m: best.value } : {}),
    sessions: Math.min(365, used.length),
    total_value: best.value,
    ...(used[0].hasHrLimit && avgHrs !== null ? { avg_hr_bpm: avgHrs } : {}),
    session_hashes: used.slice(0, 60).map((u) => u.fitSha256.slice(0, 12)),
  };
  canonicalProof(proof);

  return {
    pass: true,
    medal,
    value: best.value,
    next,
    reasons: [],
    proof,
    rideIds: used.map((u) => u.rideId).filter(Boolean),
  };
}

export {
  gradeRide,
  gradeBlock,
  gradeRideV2,
  gradeTotalsV2,
  gradeQuestV2,
  workoutFromSteps,
  evaluateRideBaseV2,
  earnedMedalOf,
  nextMedalTargetOf,
  medalRankOf,
  despikedClimbOf,
  ON_TARGET_PCT,
};
