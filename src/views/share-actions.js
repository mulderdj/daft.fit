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
import { rideSource } from './analysis/ride-source.js';
import { platform } from '../platform/index.js';

/** @typedef {{audience: 'public' | 'circle', circle?: string, withFile: boolean, categories?: Record<string, boolean>, photos?: Array<{bytes: Uint8Array, w: number, h: number}>}} ShareChoice categories: for this ride only; photos: with it, in a circle */
/** @typedef {{summary: Record<string, any>, samples: any[], laps?: any[], pauses?: any[], workout?: any, ftp?: number | null, thresholds?: any, gear?: string | null}} LoadedRide */

const backend = () => import('../daft-backend/index.js');

/**
 * A ride's summary and its 1 s samples, from this device's own history.
 * @param {string} id
 * With its laps and pauses, the thresholds it was ridden at and the bike or
 * shoes: what the share switches may let go along.
 * @returns {Promise<LoadedRide | null>}
 */
async function loadRide(id) {
  const own = (await history.summaries()).find((s) => s.id === id);
  if (!own) return null;
  const file = await history.rideFile(id).catch(() => null);
  const read = file?.view ? readRide(file.view) : null;
  // a synced ride's summary may not say its sport: its file does (as the ride page reads it)
  const summary = own.sport || !read?.sport ? own : { ...own, sport: read.sport };
  const ctx = await rideSource.context(summary).catch(() => null);
  const ftp = summary.ftp > 0 ? summary.ftp : read?.ftp ?? ctx?.ftp ?? null;
  const thresholds = { ftpW: ftp, cpW: ctx?.cp, wPrimeJ: ctx?.wprime, lthrBpm: ctx?.lthr, paceSPerKm: ctx?.runningPace };
  return { summary, samples: read?.samples ?? [], laps: read?.laps ?? [], pauses: read?.pauses ?? [], workout: read?.workout ?? null,
    ftp: read?.ftp ?? null, thresholds, gear: await gearOf(id, summary).catch(() => null) };
}

/** the bike or shoes of a ride, by name @param {string} id @param {Record<string, any>} summary */
async function gearOf(id, summary) {
  if (/run|walk|hik/.test(String(summary.sport ?? ''))) {
    const s = await rideSource.shoes(id);
    return s.shoes.find((x) => x.id === s.counts)?.name ?? null;
  }
  const b = await rideSource.bikes(id);
  return b.bikes.find((x) => x.id === b.counts)?.name ?? null;
}

/** Whether this ride lives on the rider's phone, seen from a computer. @param {string} id */
async function isPhoneRide(id) {
  if (!platform.desktop) return false;
  const { phoneRideSummary } = await import('./analysis/phone-ride.js');
  return (await phoneRideSummary(id).catch(() => null)) !== null;
}

/**
 * Shares a ride of this device: redacted, signed here, sent to the rider's relays.
 * @param {LoadedRide} ride @param {ShareChoice} choice
 */
async function shareHere({ summary, samples, workout = null, ftp = null, laps, pauses, thresholds, gear }, choice) {
  const { sharePosts, shareCircles, challenges } = await backend();
  const { rideToShare } = await import('../daft-backend/share-posts.js');
  const args = { rideId: String(summary.id), ride: rideToShare(summary, { laps, pauses, thresholds, gear }), samples, withFile: choice.withFile, ...(choice.categories ? { categories: choice.categories } : {}) };
  if (choice.audience === 'public') return sharePosts.sharePublic(args);
  if (!choice.circle) throw new Error('Pick a circle');
  // Phase 9b: a challenge claimed for this ride goes with it, so circle members can witness it
  const award = challenges.awards().find((a) => a.rideId === String(summary.id));
  const claim = award ? { coordinate: award.coordinate, proof: award.proofJson } : undefined;
  // mutual follows: their hidden circle gets its first key (or catches up) before the ride goes
  if (choice.circle === shareCircles.mutualId?.()) await shareCircles.reconcileMutual();
  return shareCircles.share({ ...args, circle: choice.circle, claim, workout, ftp: ftp ?? undefined, ...(choice.photos?.length ? { photos: choice.photos } : {}) });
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

/** at most this many rides at once: a follower's app keeps the newest 50 per circle */
const EARLIER_MAX = 50;

/**
 * Shares the rider's earlier rides of this device, newest first, with the
 * mutual followers or publicly, each with that audience's own switches.
 * Rides already shared with it are skipped; one that fails doesn't stop the rest.
 * @param {{audience: 'mutual' | 'public', days?: number | null, onProgress?: (done: number, total: number) => void, now?: number, gapMs?: number}} opts days: null for all; gapMs: between rides, gentle on the relays
 * @param {{sharePosts: any, shareCircles: any, share: typeof shareHere}} [deps] for tests
 * @returns {Promise<{shared: number, skipped: number, failed: number}>}
 */
async function shareEarlier({ audience, days = null, onProgress = () => {}, now = Date.now(), gapMs = 1500 }, deps) {
  const { sharePosts, shareCircles } = deps ?? await backend();
  const share = deps?.share ?? shareHere;
  const circle = audience === 'mutual' ? shareCircles.mutualId?.() : null;
  if (audience === 'mutual' && !circle) throw new Error('No mutual followers yet');
  if (circle) await shareCircles.reconcileMutual();
  const done = new Set(circle
    ? shareCircles.posts().filter((p) => p.circle === circle).map((p) => p.rideId)
    : sharePosts.posts().map((p) => p.rideId));
  const from = days ? now - days * 86_400_000 : 0;
  const all = (await history.summaries())
    .filter((s) => (s.timestamp ?? 0) >= from)
    .sort((a, b) => (b.timestamp ?? 0) - (a.timestamp ?? 0));
  const todo = all.filter((s) => !done.has(String(s.id))).slice(0, EARLIER_MAX);
  const cats = circle ? shareCircles.categoriesOf(circle) : sharePosts.getSettings().categories.public;
  /** @type {ShareChoice} */
  const choice = circle ? { audience: 'circle', circle, withFile: !!cats.file } : { audience: 'public', withFile: !!cats.file };
  let shared = 0, failed = 0;
  onProgress(0, todo.length);
  for (const s of todo) {
    if (shared + failed > 0 && gapMs > 0) await new Promise((r) => setTimeout(r, gapMs));
    try {
      const ride = await loadRide(String(s.id));
      if (!ride) throw new Error('Not on this device');
      await share(ride, choice);
      shared++;
    } catch { failed++; }
    onProgress(shared + failed, todo.length);
  }
  return { shared, skipped: all.filter((s) => done.has(String(s.id))).length, failed };
}

export { loadRide, isPhoneRide, shareRide, shareHere, canAskPhone, shareEarlier, EARLIER_MAX };
