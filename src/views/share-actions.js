// @ts-check
//
// Sharing a ride (Phase 9), for the Share dialog and for a request a paired
// computer sent the phone. Everything goes through share-posts.js or
// share-circles.js, which redact first.
//
// On a computer, a ride copied from the phone is the phone's: it is never
// signed here. The computer asks the phone (share scope), and the phone shares
// it once the rider says yes there.
//

import { history } from '../training/history.js';
import { readRide } from '../training/fit-records.js';
import { platform } from '../platform/index.js';

/** @typedef {{audience: 'public' | 'circle', circle?: string, withFile: boolean, categories?: Record<string, boolean>}} ShareChoice categories: for this ride only */

const backend = () => import('../daft-backend/index.js');

/**
 * A ride's summary and its 1 s samples, from this device's own history.
 * @param {string} id
 * @returns {Promise<{summary: Record<string, any>, samples: any[], workout?: any, ftp?: number | null} | null>}
 */
async function loadRide(id) {
  const summary = (await history.summaries()).find((s) => s.id === id);
  if (!summary) return null;
  const file = await history.rideFile(id).catch(() => null);
  const read = file?.view ? readRide(file.view) : null;
  return { summary, samples: read?.samples ?? [], workout: read?.workout ?? null, ftp: read?.ftp ?? null };
}

/** Whether this ride lives on the rider's phone, seen from a computer. @param {string} id */
async function isPhoneRide(id) {
  if (!platform.desktop) return false;
  const { phoneRideSummary } = await import('./analysis/phone-ride.js');
  return (await phoneRideSummary(id).catch(() => null)) !== null;
}

/**
 * Shares a ride of this device: redacted, signed here, sent to the rider's relays.
 * @param {{summary: Record<string, any>, samples: any[], workout?: any, ftp?: number | null}} ride @param {ShareChoice} choice
 */
async function shareHere({ summary, samples, workout = null, ftp = null }, choice) {
  const { sharePosts, shareCircles, challenges } = await backend();
  const { rideToShare } = await import('../daft-backend/share-posts.js');
  const args = { rideId: String(summary.id), ride: rideToShare(summary), samples, withFile: choice.withFile, ...(choice.categories ? { categories: choice.categories } : {}) };
  if (choice.audience === 'public') return sharePosts.sharePublic(args);
  if (!choice.circle) throw new Error('Pick a circle');
  // Phase 9b: a challenge claimed for this ride goes with it, so circle members can witness it
  const award = challenges.awards().find((a) => a.rideId === String(summary.id));
  const claim = award ? { coordinate: award.coordinate, proof: award.proofJson } : undefined;
  return shareCircles.share({ ...args, circle: choice.circle, claim, workout, ftp: ftp ?? undefined });
}

/**
 * Shares a ride: here, or for a phone ride on a computer, by asking the phone.
 * @param {string} id @param {ShareChoice} choice @param {{summary: Record<string, any>, samples: any[]} | null} [ride] already loaded
 * @returns {Promise<'shared' | 'waiting' | 'asked'>} waiting: signed, in the outbox; asked: the phone will ask the rider
 */
async function shareRide(id, choice, ride = null) {
  if (await isPhoneRide(id)) {
    const { phoneLayer } = await import('../daft-backend/phone-sync.js');
    const { categories, ...ask } = choice;   // the phone uses the circle's own switches
    await phoneLayer.askToShare({ rideId: id, ...ask });
    return 'asked';
  }
  const loaded = ride ?? await loadRide(id);
  if (!loaded) throw new Error('This ride is not on this device');
  const res = await shareHere(loaded, choice);
  return res.waiting ? 'waiting' : 'shared';
}

/** Whether a computer can ask its phone to share. */
async function canAskPhone() {
  if (!platform.desktop) return false;
  const { phoneLayer } = await import('../daft-backend/phone-sync.js');
  return phoneLayer.canAskToShare();
}

export { loadRide, isPhoneRide, shareRide, shareHere, canAskPhone };
