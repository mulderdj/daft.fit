// @ts-check
//
// Grades a ride against a challenge, on the rider's own device, from the .fit
// itself (Phase 9b Batch 1). Pure: the same file and settings always give the
// same result and the same proof.
//
//   compliance  time-weighted share of the workout's work intervals ridden
//               within ±5 % of target (only for a ride that followed a
//               workout with power targets; null otherwise)
//   drift       aerobic decoupling: power per heartbeat (or grade-adjusted
//               pace per heartbeat on foot), second half against the first
//   W'bal floor the lowest W'bal as a share of W', against CP (or FTP)
//
// A proof carries no position, device or key: only a 48-bit fingerprint of
// the file, when the ride ended, and the numbers above.

import { sha256 } from '@noble/hashes/sha2.js';
import { bytesToHex } from '@noble/hashes/utils.js';
import { intervalsFromSteps } from '../analysis/intervals.js';
import { plannedVsActual } from '../analysis/ride.js';
import { analyseRun, isOnFoot } from '../analysis/run.js';
import { decouplingOf } from '../training/summary.js';
import { canonicalProof, PROOF_VERSION } from '../daft-protocol/challenges.js';

const ON_TARGET_PCT = 5;
const DAY_S = 86_400;

/** @typedef {import('../daft-protocol/challenges.js').ChallengeRules} ChallengeRules */
/** @typedef {import('../daft-protocol/challenges.js').Proof} Proof */
/** @typedef {{ftp?: number, cp?: number | null, wprime?: number}} Athlete */
/** @typedef {{pass: boolean, reasons: string[], proof: Proof, fitSha256: string}} Graded */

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

/** Metres climbed: rises between 10 s altitude readings. @param {any[]} active */
function climbOf(active) {
  const alt = active.filter((_, i) => i % 10 === 0).map((s) => s.altitude).filter((x) => Number.isFinite(x));
  if (alt.length < 2) return null;
  let up = 0;
  for (let i = 1; i < alt.length; i++) if (alt[i] > alt[i - 1]) up += alt[i] - alt[i - 1];
  return Math.round(up);
}

/** @param {Uint8Array} bytes */
const sha256Hex = (bytes) => bytesToHex(sha256(bytes));

/** @param {number} ms */
const isoSeconds = (ms) => new Date(Math.floor(ms / 1000) * 1000).toISOString().replace('.000Z', 'Z');

/**
 * One ride against one challenge's per-session goals.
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
    ? analyseRun(ride.samples ?? [], { pauses }).decoupling ?? null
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
 * A block of sessions: the latest qualifying ride and those before it inside
 * the window. Passes with enough of them; the proof sums the block.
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

export { gradeRide, gradeBlock, ON_TARGET_PCT };
