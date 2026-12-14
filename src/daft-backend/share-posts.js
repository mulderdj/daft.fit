// @ts-check
//
// Public posts and the feed (Phase 9 Batch 2), on top of the sharing
// controller (sharing.js).
//
// Every post starts with redactForShare: Private shares nothing, and only
// what the audience's switches allow goes into the post or its .fit. The .fit
// is written fresh by our own FIT codec from the redacted samples, never the
// original file. A post keeps a random id of its own; the app's ride id
// stays on the device.
//

import { bytesToHex } from '@noble/hashes/utils.js';
import { normalizeShareSettings, redactForShare, shareSwitches } from '../daft-protocol/share-privacy.js';
import { buildWorkoutRecord, parseWorkoutRecord } from '../daft-protocol/workout-record.js';
import { WORKOUT_RECORD_KIND } from '../daft-protocol/share-endpoints.js';
import { assertNoSecrets } from '../daft-protocol/device-sync.js';
import { verifySignedEvent } from '../daft-protocol/nostr.js';
import { localActivity } from '../fit/local-activity.js';

/** @typedef {import('../daft-protocol/share-privacy.js').ShareSettings} ShareSettings */
/** @typedef {import('../daft-protocol/share-privacy.js').RideToShare} RideToShare */
/** @typedef {import('../daft-protocol/share-privacy.js').SampleToShare} SampleToShare */
/** @typedef {import('../daft-protocol/share-privacy.js').RedactedRide} RedactedRide */
/** @typedef {import('../daft-protocol/workout-record.js').WorkoutPost} WorkoutPost */
/** @typedef {{rideId: string, eventId: string, dTag: string, fileSha256: string | null, at: number}} PublishedPost */
/** @typedef {{getItem: (k: string) => string | null, setItem: (k: string, v: string) => void}} KV */

const SETTINGS_KEY = 'daftfit:share:settings.v1';
const POSTS_KEY = 'daftfit:share:posts.v1';
const DELETION_KIND = 5;

/**
 * The app's ride summary (training/summary.js) as a ride to share.
 * @param {Record<string, any>} s
 * @returns {RideToShare}
 */
/**
 * @param {Record<string, any>} s a ride summary
 * @param {{laps?: any[], pauses?: any[], thresholds?: any, gear?: string | null}} [more] from its file and the rider's profile
 */
export function rideToShare(s, more = {}) {
  return {
    laps: more.laps ?? [],
    pauses: more.pauses ?? [],
    thresholds: more.thresholds ?? null,
    gear: more.gear ?? null,
    sport: s.sport ?? 'cycling',
    name: s.name ?? '',
    startMs: Number(s.start),
    durationS: Number(s.duration) || 0,
    distanceM: s.distance ?? null,
    elevationGainM: s.ascent ?? s.elevationGain ?? null,
    avgPowerW: s.avgPower ?? null,
    normalizedPowerW: s.np ?? null,
    avgHrBpm: s.avgHr ?? null,
    maxHrBpm: s.maxHr ?? null,
    tss: s.tss ?? null,
    notes: typeof s.notes === 'string' ? s.notes : null,
  };
}

/**
 * The redacted samples as a .fit: our codec, timestamps from the ride's
 * start, only the fields redaction kept. A circle copy may also carry the
 * workout's steps and the FTP they were set from, so members can re-grade
 * a challenge (Phase 9b); never without power, which they describe.
 * Pauses go in as timer stops (no records inside them), laps as laps, so the
 * file reads back with the ride's own moving time and laps.
 * @param {RedactedRide} ride
 * @param {{workout?: any, ftp?: number}} [extra]
 * @returns {Uint8Array}
 */
/** a sample's name where the .fit writer calls it otherwise @type {Record<string, string>} */
const FIT_NAME = { smo2: 'saturatedHemoglobinPercent', thb: 'totalHemoglobinConc' };
/** a shared sport where FIT names it otherwise @type {Record<string, string>} */
const FIT_SPORT = { skiing: 'cross_country_skiing', multisport: 'generic', other: 'generic' };

export function redactedFit(ride, extra = {}) {
  const start = ride.summary.startMs;
  const at = (/** @type {number} */ t) => start + t * 1000;
  const pauses = ride.pauses ?? [];
  const paused = (/** @type {number} */ t) => pauses.some((p) => t >= p.start && t < p.end);
  const records = ride.samples.filter((s) => !paused(s.t)).map((s) => {
    /** @type {Record<string, any>} */
    const r = { timestamp: at(s.t) };
    for (const [k, v] of Object.entries(s)) if (k !== 't' && v != null) r[FIT_NAME[k] ?? k] = v;
    return r;
  });
  const end = ride.samples.length ? ride.samples[ride.samples.length - 1].t + 1 : 0;
  const events = pauses.length ? [{ timestamp: at(0), event: 'timer', type: 'start' },
    ...pauses.flatMap((p) => [{ timestamp: at(p.start), event: 'timer', type: 'stop_all' }, { timestamp: at(p.end), event: 'timer', type: 'start' }]),
    { timestamp: at(end), event: 'timer', type: 'stop_all' }] : [];
  const laps = (ride.laps ?? []).map((l) => ({ start_time: at(l.start), timestamp: at(l.end), ...(l.trigger ? { lap_trigger: l.trigger } : {}) }));
  // the workout goes along for runs too (pace targets), so a circle partner can grade it again
  const view = localActivity.encode({ records, sport: FIT_SPORT[ride.summary.sport] ?? ride.summary.sport, events, laps,
    ...(extra.workout ? { workout: extra.workout } : {}), ...(extra.ftp > 0 ? { ftp: extra.ftp } : {}) });
  return new Uint8Array(view.buffer, view.byteOffset, view.byteLength).slice();
}

/**
 * @param {{
 *   sharing: ReturnType<typeof import('./sharing.js').createSharingController>,
 *   storage: KV,
 *   getFollows?: () => string[],
 *   now?: () => number,
 *   randomId?: () => string,
 * }} options
 */
export function createSharePosts({ sharing, storage, getFollows = () => [], now = Date.now, randomId }) {
  const newId = randomId ?? (() => bytesToHex(globalThis.crypto.getRandomValues(new Uint8Array(16))));

  /** @returns {ShareSettings} */
  /** What the rider stored, as is. @returns {any} */
  function stored() {
    try { return JSON.parse(storage.getItem(SETTINGS_KEY) ?? 'null'); } catch { return null; }
  }
  const hasRelays = () => (sharing.getEndpoints?.().relays?.length ?? 0) > 0;

  /**
   * The share settings. Who new shares go to: Mutual follows by default, but
   * only once the rider has a relay; without one, Private. A choice the rider
   * made counts (audienceChosen), except Mutual or Public without a relay.
   */
  function getSettings() {
    const raw = stored();
    const s = normalizeShareSettings(raw);
    if (!raw?.audienceChosen) s.defaultAudience = hasRelays() ? 'mutual' : 'private';
    else if (!hasRelays() && s.defaultAudience !== 'private') s.defaultAudience = 'private';
    return s;
  }

  /** @param {unknown} value audienceChosen: true when the rider picked who new shares go to */
  function setSettings(value) {
    const s = normalizeShareSettings(value);
    const chosen = Boolean(/** @type {any} */ (value)?.audienceChosen || stored()?.audienceChosen);
    storage.setItem(SETTINGS_KEY, JSON.stringify(chosen ? { ...s, audienceChosen: true } : s));
    return getSettings();
  }

  /** @returns {PublishedPost[]} */
  function posts() {
    try {
      const v = JSON.parse(storage.getItem(POSTS_KEY) ?? '[]');
      return Array.isArray(v) ? v : [];
    } catch { return []; }
  }

  /** @param {PublishedPost[]} list */
  function savePosts(list) {
    assertNoSecrets(list);
    storage.setItem(POSTS_KEY, JSON.stringify(list));
  }

  /**
   * What the rider would share, without sharing it: for the preview.
   * @param {RideToShare} ride @param {SampleToShare[]} samples @param {'private' | 'circle' | 'public'} audience
   */
  function preview(ride, samples, audience) {
    return redactForShare(ride, samples, audience, getSettings());
  }

  /**
   * Shares a ride publicly: redacts, optionally uploads a fresh .fit, signs a
   * kind 1301 and puts it in the outbox. Sharing the same ride again replaces
   * the post (the old one is deleted).
   * @param {{rideId: string, ride: RideToShare, samples?: SampleToShare[], withFile?: boolean, categories?: Partial<import('../daft-protocol/share-privacy.js').CategorySwitches>}} args categories: for this ride only
   */
  async function sharePublic({ rideId, ride, samples = [], withFile = false, categories }) {
    const s = getSettings();
    const redacted = redactForShare(ride, samples, 'public', categories ? { ...s, categories: { ...s.categories, public: shareSwitches(categories, s.categories.public) } } : s);
    if (!redacted) throw new Error('Nothing to share');
    let file = null;
    if (withFile && redacted.samples.length > 0) {
      const [stored] = await sharing.uploadBlob(redactedFit(redacted));
      file = stored;
    }
    const before = posts().find((p) => p.rideId === rideId);
    const dTag = before?.dTag ?? newId();
    const template = buildWorkoutRecord(redacted, { dTag, file, nowS: Math.floor(now() / 1000) });
    const result = await sharing.publish(template);
    const entry = { rideId, eventId: result.event.id, dTag, fileSha256: file?.sha256 ?? null, at: now() };
    savePosts([...posts().filter((p) => p.rideId !== rideId), entry]);
    if (before) await removeFromRelays(before, entry.fileSha256);
    return { ...result, redacted, file };
  }

  /** @param {PublishedPost} post @param {string | null} [keepFile] */
  async function removeFromRelays(post, keepFile = null) {
    sharing.outbox.drop(post.eventId);   // never sent: nothing to take back from relays but the copy in the outbox
    await sharing.publish({
      kind: DELETION_KIND,
      created_at: Math.floor(now() / 1000),
      tags: [['e', post.eventId], ['k', String(WORKOUT_RECORD_KIND)]],
      content: 'Deleted by the rider',
    });
    if (post.fileSha256 && post.fileSha256 !== keepFile) await sharing.removeBlob(post.fileSha256).catch(() => false);
  }

  /**
   * Takes a shared ride back: a NIP-09 deletion to the rider's relays and
   * the .fit deleted on their Blossom servers. Relays and others may keep
   * copies; the screen says so.
   * @param {string} rideId
   */
  async function unshare(rideId) {
    const post = posts().find((p) => p.rideId === rideId);
    if (!post) return false;
    await removeFromRelays(post);
    savePosts(posts().filter((p) => p.rideId !== rideId));
    return true;
  }

  /**
   * Public posts from the riders this rider follows (and their own), newest
   * first, without those their author deleted.
   * @param {{limit?: number, until?: number, includeOwn?: string}} [options] includeOwn: the rider's pubkey
   * @returns {Promise<WorkoutPost[]>}
   */
  async function feed({ limit = 50, until, includeOwn } = {}) {
    const authors = [...new Set([...getFollows(), ...(includeOwn ? [includeOwn] : [])])].filter((p) => /^[0-9a-f]{64}$/.test(p));
    if (authors.length === 0) return [];
    const allowed = new Set(authors);
    /** @type {import('nostr-tools/filter').Filter} */
    const filter = { kinds: [WORKOUT_RECORD_KIND], authors, limit };
    if (until) filter.until = until;
    const rawEvents = await sharing.query([filter]);
    const posts = rawEvents
      .map(parseWorkoutRecord)
      .filter((p) => p !== null && allowed.has(p.pubkey));
    const ids = posts.map((p) => p.id);
    const deletions = ids.length ? await sharing.query([{ kinds: [DELETION_KIND], authors, '#e': ids }]) : [];
    const gone = new Set();
    const byId = new Map(posts.map((p) => [p.id, p]));
    for (const d of deletions) {
      const vd = verifySignedEvent(d);
      if (!vd || vd.kind !== DELETION_KIND || !allowed.has(vd.pubkey)) continue;
      for (const t of vd.tags) {
        const target = byId.get(t[1]);
        if (t[0] === 'e' && target && target.pubkey === vd.pubkey) gone.add(t[1]);
      }
    }
    return posts
      .filter((p) => !gone.has(p.id))
      .sort((a, b) => b.createdAt - a.createdAt)
      .slice(0, limit);
  }

  return { getSettings, setSettings, preview, sharePublic, unshare, feed, posts };
}
