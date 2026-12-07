// @ts-check
//
// Witnessing a circle partner's award (Phase 9b Batch 2).
//
// Verify is offered only when the partner shared the ride in the circle with
// its encrypted .fit, and this device decrypts that file, re-grades it against
// the challenge, and gets a passing result that matches the partner's claim.
// Without the file there is nothing to check, so there is no Verify.
//
// The circle copy is the redacted file, not the one the partner graded, so its
// fingerprint differs and the W'bal floor (from the partner's CP and W') can't
// be recomputed. What is checked: the challenge passes on the copy, and its
// duration, compliance, drift and end time match the claim.

import { parseProof, signWitness } from '../daft-protocol/challenges.js';
import { gradeRide } from './challenge-grader.js';

const DURATION_SLACK_S = 60;
const DURATION_SLACK = 0.02;
const COMPLIANCE_SLACK = 2;
const DRIFT_SLACK = 0.5;
const END_SLACK_S = 120;

/** @typedef {'ok' | 'no-claim' | 'no-file' | 'own-ride' | 'unknown-challenge' | 'file-unavailable' | 'did-not-pass' | 'does-not-match'} CheckResult */

/**
 * Whether the re-graded copy matches what the athlete claimed.
 * @param {import('../daft-protocol/challenges.js').Proof} claimed @param {import('../daft-protocol/challenges.js').Proof} found
 */
function matches(claimed, found) {
  const near = (/** @type {number | null} */ a, /** @type {number | null} */ b, /** @type {number} */ slack) =>
    a === null || (b !== null && Math.abs(a - b) <= slack);
  return Math.abs(claimed.duration_s - found.duration_s) <= Math.max(DURATION_SLACK_S, claimed.duration_s * DURATION_SLACK)
    && near(claimed.compliance_pct, found.compliance_pct, COMPLIANCE_SLACK)
    && near(claimed.cardiac_drift_pct, found.cardiac_drift_pct, DRIFT_SLACK)
    && Math.abs(Date.parse(claimed.completed_at) - Date.parse(found.completed_at)) <= END_SLACK_S * 1000
    && (claimed.distance_m == null || (found.distance_m != null && Math.abs(claimed.distance_m - found.distance_m) <= Math.max(100, claimed.distance_m * 0.02)))
    && (claimed.climb_m == null || (found.climb_m != null && Math.abs(claimed.climb_m - found.climb_m) <= Math.max(20, claimed.climb_m * 0.1)))
    && (claimed.sessions === undefined);
}

/**
 * @param {{circles: any, challenges: any, getSecretKey: () => Uint8Array | null, getPubkey: () => string,
 *   readRide: (view: DataView) => any}} deps
 */
function createWitnessing({ circles, challenges, getSecretKey, getPubkey, readRide }) {
  /** @type {Map<string, CheckResult>} */
  const checked = new Map();
  /** @param {any} post */
  const keyOf = (post) => `${post.circle}:${post.post}:${post.createdAt}`;

  /**
   * Re-grades a circle post's claim on this device.
   * @param {any} post an opened circle post (circles.feed)
   * @returns {Promise<CheckResult>}
   */
  async function check(post) {
    const claim = post?.payload?.claim;
    if (!claim) return 'no-claim';
    if (post.author === getPubkey()) return 'own-ride';
    if (!post.payload.file) return 'no-file';
    const claimed = parseProof(claim.proof);
    const challenge = challenges.definition(claim.coordinate);
    if (!claimed || !challenge) return 'unknown-challenge';
    if (claimed.sessions !== undefined) return 'does-not-match';   // a block: one post can't show every session
    let bytes;
    try { bytes = await circles.fetchFile(post.payload.file); } catch { return 'file-unavailable'; }
    const ride = readRide(new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength));
    const graded = gradeRide({ ride, fitBytes: bytes, rules: challenge.rules, athlete: { ftp: ride.ftp ?? 0 } });
    const result = !graded.pass ? 'did-not-pass' : matches(claimed, graded.proof) ? 'ok' : 'does-not-match';
    checked.set(keyOf(post), result);
    return result;
  }

  /** What the circle feed shows: Verify only after a passing re-grade. @param {any} post */
  const canVerify = (post) => checked.get(keyOf(post)) === 'ok';

  /**
   * Signs the partner's claim and sends it to them inside the circle. Checks
   * again first, so nothing is signed on a stale or failed re-grade.
   * @param {any} post
   */
  async function verify(post) {
    const result = await check(post);
    if (result !== 'ok') throw new Error(`Can't verify this ride (${result})`);
    const sk = getSecretKey();
    if (!sk) throw new Error('This device has no rider key: verify from your phone');
    const { coordinate, proof } = post.payload.claim;
    const sig = signWitness(sk, post.author, coordinate, proof);
    await circles.sendWitness(post.circle, post.author, { coordinate, proof, sig });
    return { coordinate, proof, sig };
  }

  return { check, canVerify, verify };
}

export { createWitnessing, matches };
