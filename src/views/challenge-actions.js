// @ts-check
//
// Challenges seen from the screens (Phase 9b Batch 3): grading this device's
// rides, claiming, publishing a challenge and witnessing. On a computer paired
// with the rider's phone, signing is the phone's: these ask it (share
// permission, phone feature `sign`) and the rider confirms there.

import { db } from '../db.js';
import { history } from '../training/history.js';
import { readRide } from '../training/fit-records.js';
import { rideWorkout } from '../analysis/ride-workout.js';
import { platform } from '../platform/index.js';

const backend = () => import('../daft-backend/index.js');

/** The rider's FTP, CP and W' in use now, for grading. */
async function athleteNow() {
  const { modelNow } = await import('../training/rider-model-wiring.js');
  const { session } = await import('./training-dashboard.js');
  const model = await modelNow().catch(() => null);
  const eff = model?.effective ?? { cp: db.ftp, wprime: session.wprime, source: 'settings' };
  return { ftp: db.ftp, cp: eff.cp ?? db.ftp, wprime: eff.wprime };
}

/**
 * A ride of this device, read for grading: its file, and the workout it
 * followed (from the file, else from the plan or library).
 * @param {string} id
 * @returns {Promise<{ride: any, bytes: Uint8Array, summary: any} | null>}
 */
async function loadForGrading(id) {
  const summary = (await history.summaries()).find((s) => s.id === id);
  const file = summary ? await history.rideFile(id).catch(() => null) : null;
  if (!summary || !file?.view) return null;
  const v = file.view;
  const bytes = new Uint8Array(v.buffer, v.byteOffset, v.byteLength).slice();
  const ride = readRide(v);
  if (!ride.workout) {
    const entries = await history.planEntries().catch(() => []);
    ride.workout = rideWorkout(summary, entries, db.workouts ?? []) ?? null;
  }
  return { ride, bytes, summary };
}

/** The phone layer when this is a computer that asks its phone to sign. */
async function signingPhone() {
  if (!platform.desktop) return null;
  const { phoneLayer } = await import('../daft-backend/phone-sync.js');
  return phoneLayer.canAskToSign() ? phoneLayer : null;
}

/**
 * The challenges this ride completes and hasn't claimed yet.
 * @param {string} id
 */
async function completedBy(id) {
  const { challenges } = await backend();
  const { gradeRide } = await import('../daft-backend/challenge-grader.js');
  const defs = challenges.definitions().filter((c) => c.rules.minSessions === undefined);
  if (!defs.length) return [];
  const loaded = await loadForGrading(id);
  if (!loaded) return [];
  const athlete = await athleteNow();
  const claimed = new Set(challenges.awards().filter((a) => a.rideId === id).map((a) => a.coordinate));
  return defs.map((challenge) => ({ challenge, graded: gradeRide({ ride: loaded.ride, fitBytes: loaded.bytes, rules: challenge.rules, athlete }) }))
    .filter((x) => x.graded.pass)
    .map((x) => ({ ...x, claimed: claimed.has(x.challenge.coordinate) }));
}

/**
 * Claims a completed challenge for a ride: signed here, or asked of the phone.
 * @param {string} id @param {string} coordinate
 * @returns {Promise<'claimed' | 'asked'>}
 */
async function claimFor(id, coordinate) {
  const phone = await signingPhone();
  if (phone) { await phone.askToSign({ type: 'claim', coordinate, rideId: id }); return 'asked'; }
  const { challenges } = await backend();
  const done = (await completedBy(id)).find((x) => x.challenge.coordinate === coordinate);
  if (!done) throw new Error('This ride does not meet the challenge');
  await challenges.claim({ coordinate, graded: done.graded, rideId: id });
  return 'claimed';
}

/**
 * Publishes a challenge: here, or asked of the phone.
 * @param {any} rules
 * @returns {Promise<{state: 'published', challenge: any} | {state: 'asked'}>}
 */
async function publishChallenge(rules) {
  const phone = await signingPhone();
  if (phone) { await phone.askToSign({ type: 'challenge', rules }); return { state: 'asked' }; }
  const { challenges } = await backend();
  return { state: 'published', challenge: await challenges.create(rules) };
}

/**
 * Witnesses a circle partner's ride: here, after a passing re-grade, or
 * asked of the phone (which re-grades it there).
 * @param {any} post
 * @returns {Promise<'verified' | 'asked'>}
 */
async function verifyPost(post) {
  const phone = await signingPhone();
  if (phone) { await phone.askToSign({ type: 'witness', circle: post.circle, post: post.post }); return 'asked'; }
  const { witnessing } = await backend();
  await witnessing.verify(post);
  return 'verified';
}

/** Carries out a computer's request on the phone, once the rider says yes. */
async function signRequestsHere() {
  const { challenges, shareCircles, witnessing } = await backend();
  const { dropSignRequest } = await import('../daft-backend/phone-service.js');
  const { createSignRequests } = await import('../daft-backend/sign-requests.js');
  const athlete = await athleteNow();
  return createSignRequests({ challenges, circles: shareCircles, witnessing, loadRide: loadForGrading, athlete: () => athlete, drop: dropSignRequest });
}

export { athleteNow, loadForGrading, completedBy, claimFor, publishChallenge, verifyPost, signRequestsHere, signingPhone };
