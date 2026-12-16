// @ts-check
//
// Challenges seen from the screens (Phase 9b + Challenge Studio Slice 1):
// automatic local grading on this device's rides, explicit phone-confirmed
// award publishing, dry-run calibration against historical .fit files,
// Studio v2 publishing, and circle witnessing.

import { xf } from '../functions.js';
import { db } from '../db.js';
import { history } from '../training/history.js';
import { riders } from '../riders.js';
import { countable } from '../training/merge.js';
import { currentModel } from '../training/rider-model.js';
import { modelSettings } from '../training/rider-model-settings.js';
import { readRide } from '../training/fit-records.js';
import { familyOf } from '../training/sports.js';
import { rideWorkout } from '../analysis/ride-workout.js';
import { platform } from '../platform/index.js';
import { studioBundle } from '../daft-backend/studio-bundle.js';
import { t } from '../i18n/index.js';

const backend = () => import('../daft-backend/index.js');

const MAX_DECODED_CACHE = 80;
/** @type {Map<string, {ride: any, bytes: Uint8Array}>} */
const decodedCache = new Map();

/** The rider's FTP, CP and W' in use now, for grading. */
async function athleteNow() {
  const { modelNow } = await import('../training/rider-model-wiring.js');
  const { session } = await import('./training-dashboard.js');
  const model = await modelNow().catch(() => null);
  const eff = model?.effective ?? { cp: db.ftp, wprime: session.wprime, source: 'settings' };
  return { ftp: db.ftp, weight: db.weight, cp: eff.cp ?? db.ftp, wprime: eff.wprime };
}

/**
 * Resolves frozen ride-date thresholds (FTP, LTHR, runningPace, weight, CP/W'
 * as of summary.day) so later threshold edits never rewrite historical grades.
 * @param {any} summary
 * @param {any[]} allCountable
 * @param {{ftp?: number, weight?: number, cp?: number | null, wprime?: number}} fallback
 */
function athleteForSummary(summary, allCountable, fallback) {
  const ftp = summary?.ftp > 0 ? summary.ftp : (fallback.ftp ?? 0);
  const weight = summary?.weight > 0 ? summary.weight : (fallback.weight ?? 75);
  let cp = fallback.cp ?? ftp;
  let wprime = fallback.wprime ?? 0;
  if (summary?.day && allCountable.length) {
    try {
      const m = currentModel({
        summaries: allCountable.filter((s) => !s.day || s.day <= summary.day),
        today: summary.day,
        ftp,
        typedWprime: wprime || 20_000,
        settings: modelSettings.get(),
      });
      if (m?.effective) {
        cp = m.effective.cp ?? cp;
        wprime = m.effective.wprime ?? wprime;
      }
    } catch { /* fallback to current */ }
  }
  return {
    ftp,
    weight,
    cp,
    wprime,
    lthr: summary?.lthr > 0 ? summary.lthr : null,
    runningPace: summary?.runningPace > 0 ? summary.runningPace : null,
  };
}

/**
 * A ride's file when it isn't on this device yet: copied from the rider's
 * phone, or fetched from Garmin (while `budget` lasts), whose rides come in
 * as summaries first and their files a few at a time.
 * @param {string} id @param {{left: number} | null} budget
 * @returns {Promise<{view?: DataView} | null>}
 */
async function fileFromElsewhere(id, budget) {
  const { phoneRideFile } = await import('./analysis/phone-ride.js');
  const fromPhone = await phoneRideFile(id).catch(() => null);
  if (fromPhone?.view) return fromPhone;
  if (!budget || budget.left <= 0) return null;
  budget.left -= 1;
  const { connectors } = await import('../connectors/index.js');
  const got = await connectors.ensureRideFile(id).catch(() => ({ stored: false }));
  return got.stored ? history.rideFile(id).catch(() => null) : null;
}

/**
 * A ride of this device, read for grading: its file (cached), and the workout
 * it followed (from the file, else from the plan or library).
 * @param {string} id
 * @param {any} [knownSummary]
 * @param {{budget?: {left: number} | null}} [opts] budget: how many missing Garmin files may still be fetched
 * @returns {Promise<{ride: any, bytes: Uint8Array, summary: any} | null>}
 */
async function loadForGrading(id, knownSummary = null, { budget = null } = {}) {
  const summary = knownSummary ?? (await history.summaries()).find((s) => String(s.id) === String(id));
  if (!summary) return null;
  const key = String(summary.id);
  let cached = decodedCache.get(key);
  if (!cached) {
    let file = await history.rideFile(summary.id).catch(() => null);
    if (!file?.view) file = await fileFromElsewhere(summary.id, budget);
    if (!file?.view) return null;
    const v = file.view;
    const bytes = new Uint8Array(v.buffer, v.byteOffset, v.byteLength).slice();
    const ride = readRide(v);
    if (!ride.workout) {
      const entries = await history.planEntries().catch(() => []);
      ride.workout = rideWorkout(summary, entries, db.workouts ?? []) ?? null;
    }
    if (!ride.sport && summary.sport) ride.sport = summary.sport;
    if (!ride.subSport && summary.subSport) ride.subSport = summary.subSport;
    cached = { ride, bytes };
    decodedCache.set(key, cached);
    if (decodedCache.size > MAX_DECODED_CACHE) {
      const oldest = decodedCache.keys().next().value;
      if (oldest !== undefined) decodedCache.delete(oldest);
    }
  }
  return { ride: cached.ride, bytes: cached.bytes, summary };
}

/**
 * Loads historical ride entries pre-filtered by sport and date window, for
 * dry-run calibration and automatic local grading.
 * @param {{sport?: 'cycling' | 'running' | 'multisport', window?: any, maxRides?: number}} [filter]
 */
/**
 * The rides to grade, newest first. `downloads`: how many missing Garmin files
 * may be fetched (rides from `since` on), so imported rides count too.
 * `from`: rides that started earlier are left out (those without a start stay).
 * `picked`: gradingCandidates already worked out.
 * @param {{sport?: string, window?: any, maxRides?: number, downloads?: number, since?: number, from?: number, picked?: any}} [opts]
 */
async function loadEntriesForGrading({ sport = 'multisport', window: win = null, maxRides = 120, downloads = 0, since = 0, from = 0, picked = null } = {}) {
  const { allCountable, baseAthlete, candidates } = picked ?? await gradingCandidates({ sport, window: win, maxRides, from });

  const entries = [];
  const budget = { left: downloads };
  for (const s of candidates) {
    // a file read and decoded is a long task on a phone: let taps through between them
    await new Promise((r) => setTimeout(r, 0));
    const loaded = await loadForGrading(s.id, s, { budget: Number(s.start ?? 0) >= since ? budget : null });
    if (!loaded) continue;
    entries.push({
      rideId: String(s.id),
      name: s.name ?? '',
      day: s.day ?? '',
      ride: loaded.ride,
      fitBytes: loaded.bytes,
      summary: s,
      athlete: athleteForSummary(s, allCountable, baseAthlete),
    });
  }
  return entries;
}

/**
 * The rides loadEntriesForGrading reads, before any file is: the summaries
 * they are picked from, the rider now and the picked rides, newest first.
 * @param {{sport?: string, window?: any, maxRides?: number, from?: number}} [opts]
 */
async function gradingCandidates({ sport = 'multisport', window: win = null, maxRides = 120, from = 0 } = {}) {
  const all = (await history.summaries().catch(() => [])).filter((s) => !s.hidden && !s.unreadable);
  const allCountable = countable(all);
  const baseAthlete = await athleteNow();

  const kept = all
    .filter((s) => {
      if (sport !== 'multisport') {
        const fam = familyOf(s);
        if (sport === 'cycling' && fam !== 'cycling') return false;
        if (sport === 'running' && fam !== 'running') return false;
      }
      if (win?.kind === 'dates' && s.day && (s.day < win.from || s.day > win.to)) return false;
      return true;
    })
    .sort((a, b) => (b.start ?? 0) - (a.start ?? 0));
  const counting = from > 0 ? kept.filter((s) => !(Number(s.start) > 0 && Number(s.start) < from)) : kept;
  // the newest earlier ride when none can count: the grader gives no progress
  // at all (not a zero) for no rides, so a just-joined challenge would show no bar
  const candidates = (counting.length ? counting : kept.slice(0, 1)).slice(0, maxRides);
  return { all, allCountable, baseAthlete, candidates };
}

/**
 * This device's activities a segment can be cropped from: outdoor rides and runs with a GPS
 * track, newest first.
 * @returns {Promise<Array<{id: string, name: string, day: string, km: number, sport: string}>>}
 */
async function cropCandidates() {
  const all = (await history.summaries().catch(() => [])).filter((s) => !s.hidden && !s.unreadable);
  const candidates = all
    .filter((s) => {
      const fam = familyOf(s);
      if (fam !== 'cycling' && fam !== 'running') return false;
      if (/virtual|indoor|trainer|treadmill/i.test(`${s.sport ?? ''} ${s.subSport ?? ''}`)) return false;
      return Number(s.distance) >= 500;
    })
    .sort((a, b) => (b.start ?? 0) - (a.start ?? 0))
    .slice(0, 40);
  // only those with a GPS track: known once the file is read, then remembered
  const out = [];
  for (const s of candidates) {
    const id = String(s.id);
    if (!gpsKnown.has(id)) {
      const loaded = await loadForGrading(id, s).catch(() => null);
      gpsKnown.set(id, Boolean(loaded?.ride.samples?.some((x) => Number.isFinite(x?.lat) && Number.isFinite(x?.lon) && !(x.lat === 0 && x.lon === 0))));
    }
    if (gpsKnown.get(id)) out.push({ id, name: String(s.name ?? ''), day: String(s.day ?? ''), km: Math.round(Number(s.distance) / 100) / 10, sport: familyOf(s) });
  }
  return out;
}
/** @type {Map<string, boolean>} whether a ride's file has GPS */
const gpsKnown = new Map();

/** An activity's GPS track, measured along the way; empty without GPS. @param {string} id */
async function activityTrack(id) {
  const loaded = await loadForGrading(id);
  if (!loaded) return [];
  const { trackOf } = await import('../daft-backend/segment-crop.js');
  return trackOf(loaded.ride.samples ?? []);
}

/**
 * The organiser withdraws their own challenge: a deletion is published and their circle
 * posts of it taken back. Members keep the medals they earned. On a paired computer
 * the phone signs; the computer lets go of its copy now, and gets it back from the
 * phone if the rider says no there.
 * @param {string} coordinate
 * @returns {Promise<'withdrawn' | 'asked'>}
 */
async function withdrawChallenge(coordinate) {
  const { challenges, shareCircles } = await backend();
  const phone = await signingPhone();
  if (phone) {
    await phone.askToSign({ type: 'challenge-withdraw', coordinate });
    challenges.forget(coordinate);
    xf.dispatch('challenges:changed', Date.now());
    return 'asked';
  }
  const { retractPosts } = await import('../daft-backend/sign-requests.js');
  await challenges.withdraw(coordinate);
  await retractPosts(shareCircles, coordinate);
  xf.dispatch('challenges:changed', Date.now());
  xf.dispatch('circles:changed', Date.now());
  return 'withdrawn';
}

/** Takes someone else's challenge off this device (one not joined). @param {string} coordinate */
async function forgetChallenge(coordinate) {
  const { challenges } = await backend();
  if (challenges.isJoined(coordinate)) throw new Error('Leave the challenge first');
  challenges.forget(coordinate);
  xf.dispatch('challenges:changed', Date.now());
}

/** The phone layer when this is a computer that asks its phone to sign. */
async function signingPhone() {
  if (!platform.desktop) return null;
  const { phoneLayer } = await import('../daft-backend/phone-sync.js');
  return phoneLayer.canAskToSign() ? phoneLayer : null;
}

/**
 * The challenges this ride completes (both v1 and Studio v2, including Totals
 * or Block completions finished by this ride). Grades locally and records
 * local completions without publishing any outbound Nostr event.
 * @param {string} id
 */
async function completedBy(id) {
  const { challenges } = await backend();
  const { gradeRide, gradeRideV2, medalRankOf } = await import('../daft-backend/challenge-grader.js');
  /**
   * What this ride's medal is beside the rider's best for the challenge: an upgrade only when
   * this ride made it (and the medals differ), the best when it is higher than this ride's.
   * @param {any} e the earned record @param {any} medal this ride's
   */
  const against = (e, medal) => ({
    upgradedFrom: e && e.rideIds.includes(String(id)) && e.medal === medal && e.upgradedFrom && e.upgradedFrom !== medal ? e.upgradedFrom : null,
    best: e && medalRankOf(e.medal) > medalRankOf(medal) ? e.medal : null,
  });
  const defs = challenges.definitions();
  if (!defs.length) return [];
  const allSummaries = await history.summaries().catch(() => []);
  const summary = allSummaries.find((s) => String(s.id) === String(id));
  const loaded = await loadForGrading(id, summary);
  if (!loaded) return [];
  const athlete = athleteForSummary(loaded.summary, countable(allSummaries), await athleteNow());

  // Ensure joined multi-ride totals/blocks are up to date first
  if (challenges.joinedChallenges().some((j) => j.challenge.spec?.block.kind === 'totals' || j.challenge.rules.minSessions !== undefined)) {
    const entries = await loadEntriesForGrading({ maxRides: 90, from: gradingFrom(challenges.joinedChallenges()) });
    xf.dispatch('challenges:graded', await challenges.autoGradeRides(entries));
  }

  const publishedCoords = new Set(
    challenges.awards().filter((a) => a.rideId === String(id)).map((a) => a.coordinate),
  );
  const earnedByCoord = new Map(challenges.earned().map((e) => [e.coordinate, e]));
  const out = [];

  for (const challenge of defs) {
    if (challenge.version === 2 && challenge.spec) {
      if (challenge.spec.block.kind === 'totals' || challenge.spec.block.kind === 'quest') {
        const e = earnedByCoord.get(challenge.coordinate);
        if (e && e.rideIds.includes(String(id))) {
          out.push({
            challenge,
            medal: e.medal,
            ...against(e, e.medal),
            graded: { pass: true, proof: e.proof, medal: e.medal },
            claimed: Boolean(e.publishedEventId) || publishedCoords.has(challenge.coordinate),
          });
        }
        continue;
      }
      {
        // one ride's goal (segment, best effort, workout): graded on this ride, with its line or steps
        const assets = await challenges.assetsOf(challenge);
        if (!assets) continue;
        const jAt = challenges.joinedAt(challenge.coordinate);
        const g = gradeRideV2({
          ride: loaded.ride,
          fitBytes: loaded.bytes,
          sport: challenge.rules.sport,
          spec: challenge.spec,
          athlete,
          summary: loaded.summary,
          joinedAt: jAt,
          assets,
        });
        if (g.pass && g.medal && g.proof) {
          if (challenges.isJoined(challenge.coordinate)) {
            challenges.recordEarned({ coordinate: challenge.coordinate, medal: g.medal, proof: g.proof, rideIds: [String(id)] });
          }
          const e = challenges.earned().find((x) => x.coordinate === challenge.coordinate);
          out.push({
            challenge,
            medal: g.medal,
            ...against(e, g.medal),
            graded: g,
            claimed: Boolean(e?.publishedEventId) || publishedCoords.has(challenge.coordinate),
          });
        }
      }
      continue;
    }

    if (challenge.rules.minSessions !== undefined) {
      const e = earnedByCoord.get(challenge.coordinate);
      if (e && e.rideIds.includes(String(id))) {
        out.push({
          challenge,
          medal: e.medal,
          upgradedFrom: null,
          graded: { pass: true, proof: e.proof },
          claimed: Boolean(e.publishedEventId) || publishedCoords.has(challenge.coordinate),
        });
      }
      continue;
    }

    const graded = gradeRide({ ride: loaded.ride, fitBytes: loaded.bytes, rules: challenge.rules, athlete });
    if (graded.pass) {
      if (challenges.isJoined(challenge.coordinate)) {
        challenges.recordEarned({ coordinate: challenge.coordinate, medal: challenge.rules.tier, proof: graded.proof, rideIds: [String(id)] });
      }
      const e = challenges.earned().find((x) => x.coordinate === challenge.coordinate);
      out.push({
        challenge,
        medal: challenge.rules.tier,
        upgradedFrom: null,
        graded,
        claimed: Boolean(e?.publishedEventId) || publishedCoords.has(challenge.coordinate),
      });
    }
  }
  return out;
}

/**
 * Explicitly publishes an earned award (kind 8) after user confirmation, or
 * queues a confirmation request on the paired phone.
 * @param {string} id rideId (or primary rideId)
 * @param {string} coordinate
 * @returns {Promise<'claimed' | 'asked'>}
 */
async function claimFor(id, coordinate) {
  const phone = await signingPhone();
  if (phone) {
    // the same request as from the Trophies tab: a block or quest goes with all its rides
    const { challenges } = await backend();
    const earned = challenges.earned().find((/** @type {any} */ e) => e.coordinate === coordinate);
    await phone.askToSign(claimRequestFor(earned ?? { coordinate, rideIds: [String(id)] }, challenges));
    return 'asked';
  }
  const { challenges } = await backend();
  const existingEarned = challenges.earned().find((e) => e.coordinate === coordinate);
  if (existingEarned) {
    await challenges.publishAward(coordinate);
    xf.dispatch('challenges:changed', Date.now());
    return 'claimed';
  }
  const done = (await completedBy(id)).find((x) => x.challenge.coordinate === coordinate);
  if (!done) throw new Error('This ride does not meet the challenge');
  await challenges.claim({ coordinate, graded: done.graded, rideId: id });
  xf.dispatch('challenges:changed', Date.now());
  return 'claimed';
}

/**
 * Explicitly publishes a local earned completion from the Active / Trophy tab.
 * @param {string} coordinate
 * @returns {Promise<'claimed' | 'asked'>}
 */
async function publishEarnedAward(coordinate) {
  const { challenges } = await backend();
  const item = challenges.earned().find((e) => e.coordinate === coordinate);
  if (!item) throw new Error('No earned completion to publish');
  const phone = await signingPhone();
  if (phone) {
    await phone.askToSign(claimRequestFor(item, challenges));
    return 'asked';
  }
  await challenges.publishAward(coordinate);
  xf.dispatch('challenges:changed', Date.now());
  return 'claimed';
}

/**
 * Publishes a v1 challenge: here, or asked of the phone.
 * @param {any} rules
 * @returns {Promise<{state: 'published', challenge: any} | {state: 'asked'}>}
 */
async function publishChallenge(rules) {
  const phone = await signingPhone();
  if (phone) { await phone.askToSign({ type: 'challenge', rules }); return { state: 'asked' }; }
  const { challenges } = await backend();
  const challenge = await challenges.create(rules);
  xf.dispatch('challenges:changed', Date.now());
  return { state: 'published', challenge };
}

/**
 * Publishes a v2 Studio challenge and optionally posts it to selected circles.
 * @param {any} input
 * @param {{assetBytes?: Uint8Array | null, circles?: string[], noteText?: string}} [opts]
 */
async function publishStudioChallenge(input, opts = {}) {
  const phone = await signingPhone();
  if (phone) {
    // one request, one yes on the phone: it signs, publishes and posts
    const bundle = studioBundle({ input, assetBytes: opts.assetBytes ?? null, circles: opts.circles ?? [], noteText: opts.noteText ?? '' });
    await phone.askToSign({ type: 'studio-publish', bundle });
    return { state: /** @type {const} */ ('asked'), challenge: null };
  }
  const { challenges, shareCircles } = await backend();
  const challenge = await challenges.createV2(input, { assetBytes: opts.assetBytes ?? null });
  const { questChildren } = await import('../daft-backend/sign-requests.js');
  const challengeChildren = questChildren(challenges, challenge);   // a quest goes with its stages
  for (const circleId of opts.circles ?? []) {
    await shareCircles.post({
      circle: circleId,
      text: opts.noteText ?? '',
      challenge: challenge.event,
      challengeAsset: opts.assetBytes ?? null,
      ...(challengeChildren.length ? { challengeChildren } : {}),
    });
  }
  xf.dispatch('challenges:changed', Date.now());
  if ((opts.circles ?? []).length) xf.dispatch('circles:changed', Date.now());
  return { state: /** @type {const} */ ('published'), challenge };
}

/**
 * The rider's recent rides that pass near both ends of a segment, with their
 * GPS, to test a worm on in the Studio.
 * @param {Array<{lat: number, lon: number}>} segmentPoints
 * @param {{maxRides?: number, nearM?: number}} [opts]
 * @returns {Promise<Array<{id: string, name: string, day: string, samples: Array<{t: number, lat: number, lon: number}>}>>}
 */
async function segmentRides(segmentPoints, { maxRides = 60, nearM = 150 } = {}) {
  const a = segmentPoints[0], b = segmentPoints[segmentPoints.length - 1];
  if (!a || !b) return [];
  const k = Math.cos((a.lat * Math.PI) / 180);
  const near = (/** @type {{lat: number, lon: number}} */ p, /** @type {{lat: number, lon: number}} */ q) =>
    Math.hypot((p.lat - q.lat) * 111_195, (p.lon - q.lon) * 111_195 * k) <= nearM;
  const entries = await loadEntriesForGrading({ maxRides });
  const out = [];
  for (const e of entries) {
    const samples = (e.ride?.samples ?? []).filter((/** @type {any} */ x) => Number.isFinite(x?.lat) && Number.isFinite(x?.lon) && !(x.lat === 0 && x.lon === 0));
    if (samples.some((/** @type {any} */ x) => near(x, a)) && samples.some((/** @type {any} */ x) => near(x, b))) {
      out.push({ id: e.rideId, name: e.name || e.summary?.name || '', day: e.day || e.summary?.day || '', samples: samples.map((/** @type {any} */ x) => ({ t: x.t, lat: x.lat, lon: x.lon })) });
    }
  }
  return out;
}

/**
 * Saves an edit of the rider's own Studio challenge: signed again under the
 * same id (members' apps keep the newer one), and sent again in every circle
 * post of the rider's that carries it, so members get it with a notice.
 * Medals earned before stay, marked as earned under the earlier rules.
 * Signed here only: a computer the phone signs for edits on the phone.
 * @param {any} input the Studio's challenge, with the id it had
 * @param {{assetBytes?: Uint8Array | null}} [opts]
 */
async function editStudioChallenge(input, opts = {}) {
  if (await signingPhone()) throw new Error(t('ch.edit.onPhone'));
  const { challenges, shareCircles } = await backend();
  const challenge = await challenges.createV2(input, { assetBytes: opts.assetBytes ?? null });
  let sent = 0;
  for (const n of shareCircles.notes()) {
    if (n.type !== 'challenge' || !shareCircles.isMine(n) || !n.challenge) continue;
    if (n.challenge.tags?.find((/** @type {string[]} */ x) => x[0] === 'd')?.[1] !== challenge.event.tags.find((/** @type {string[]} */ x) => x[0] === 'd')?.[1]) continue;
    await shareCircles.edit(n, { challenge: challenge.event, challengeAsset: opts.assetBytes ?? null });
    sent += 1;
  }
  xf.dispatch('challenges:changed', Date.now());
  if (sent) xf.dispatch('circles:changed', Date.now());
  return { state: /** @type {const} */ ('edited'), challenge, circles: sent };
}

/**
 * Dry-run calibration against the organizer's historical rides on this device.
 * @param {{sport: 'cycling' | 'running' | 'multisport', spec: any, assets?: any}} draft
 */
async function dryRunDraft({ sport, spec, assets = {} }) {
  const { challenges } = await backend();
  if (spec?.block?.kind === 'quest') {
    const mine = new Map(challenges.earned().map((e) => [e.coordinate, e]));
    const parts = spec.block.parts.map((/** @type {string} */ coordinate) => ({
      coordinate, medal: mine.get(coordinate)?.medal ?? null, proof: mine.get(coordinate)?.proof ?? null,
    }));
    return challenges.dryRun({ sport, spec, parts });
  }
  const entries = await loadEntriesForGrading({ sport, window: spec?.window ?? null, maxRides: 80 });
  return challenges.dryRun({ sport, spec, entries, assets });
}

/**
 * What to ask the phone for a medal earned here: a quest from its stages, a
 * block of rides (totals, sessions) from those rides, else the one ride. The
 * phone grades again from its own copy before it signs.
 * @param {any} item an earned completion @param {any} challenges
 */
function claimRequestFor(item, challenges) {
  const c = item.challenge ?? challenges.definition(item.coordinate);
  const kind = c?.version === 2 ? c.spec?.block.kind : null;
  if (kind === 'quest') {
    const mine = challenges.earned();
    const ids = c.spec.block.parts.map((/** @type {string} */ p) => mine.find((/** @type {any} */ e) => e.coordinate === p)?.publishedEventId).filter(Boolean);
    return { type: 'quest-claim', coordinate: item.coordinate, partAwardIds: ids };
  }
  if (kind === 'totals' || (c?.version !== 2 && c?.rules?.minSessions !== undefined)) {
    return { type: 'block-claim', coordinate: item.coordinate, rideIds: item.rideIds.slice(-120) };
  }
  const rideId = item.rideIds[item.rideIds.length - 1] ?? '';
  if (!rideId) throw new Error('No ride to claim with');
  return c?.version === 2 ? { type: 'block-claim', coordinate: item.coordinate, rideIds: [rideId] } : { type: 'claim', coordinate: item.coordinate, rideId };
}

/** Publishes the Trophy Case: on the paired phone when there is one. @param {string[]} awardIds */
async function publishTrophies(awardIds) {
  const { challenges } = await backend();
  challenges.setTrophySelection(awardIds);
  const phone = await signingPhone();
  if (phone) { await phone.askToSign({ type: 'trophy-case', awardIds: [...awardIds] }); return 'asked'; }
  await challenges.publishTrophyCase([...awardIds]);
  return 'published';
}

/** The circles a Studio challenge can be posted to: the phone's, when it signs for this computer. */
async function studioCircles() {
  const phone = await signingPhone();
  if (phone?.syncsChallenges?.()) {
    return (await phone.circleDirectory()).filter((/** @type {any} */ c) => c.canPostChallenges).map((/** @type {any} */ c) => ({ id: c.id, name: c.name }));
  }
  return null;
}

/** Takes in the phone's challenges, awards and joined dates (read-only copy). */
async function adoptPhoneChallenges() {
  if (!platform.desktop) return 0;
  const { phoneLayer } = await import('../daft-backend/phone-sync.js');
  if (!phoneLayer.syncsChallenges()) return 0;
  const { challenges } = await backend();
  const added = challenges.adoptReplica(await phoneLayer.challengeRecords());
  if (added) xf.dispatch('challenges:changed', Date.now());
  return added;
}

/**
 * The earliest ride any of these joined challenges could count: its first day
 * when it has dates, its days back when rolling, else when the rider joined.
 * @param {Array<{challenge: any, joinedAt: number}>} joined
 */
function countsSince(joined) {
  const at = joined.map(({ challenge: c, joinedAt }) => {
    const w = c.spec?.window;
    if (w?.kind === 'dates') return Date.parse(`${w.from}T00:00:00`);
    if (w?.kind === 'rolling') return Date.now() - w.days * 86_400_000;
    return Number(joinedAt) || Date.now();
  }).filter(Number.isFinite);
  return at.length ? Math.min(...at) : Date.now();
}

/**
 * The earliest ride start (ms) that can change autoGradeRides for these joined
 * challenges; 0 when any of them may use rides of any date. Earlier rides are
 * turned away by the grader itself: a v1 challenge grades only rides from its
 * joinedAt on (challenges.js gradeChallenge), a totals challenge only rides
 * that pass evaluateRideBaseV2 ('before-join' unless countEarlierInWindow,
 * 'window' outside its dates). A one-ride v2 challenge (segment, best effort,
 * workout) keeps the best value of every ride it is given, also before
 * joining, so it needs them all. Quests grade from medals, not rides.
 * A day early, for a ride's day in its own time zone and a summary's start
 * that differs a little from its file's.
 * @param {Array<{challenge: any, joinedAt: any}>} joined
 */
function gradingFrom(joined) {
  const bounds = [];
  for (const { challenge: c, joinedAt } of joined) {
    const jAt = Number.isFinite(joinedAt) ? Number(joinedAt) : null;
    if (c?.version === 2 && c.spec) {
      const kind = c.spec.block?.kind;
      if (kind === 'quest') continue;
      if (kind !== 'totals') return 0;
      const w = c.spec.window;
      let b = w?.countEarlierInWindow === true ? null : jAt;
      const first = w?.kind === 'dates' ? Date.parse(`${w.from}T00:00:00`) : NaN;
      if (Number.isFinite(first)) b = Math.max(b ?? first, first);
      if (b === null) return 0;
      bounds.push(b);
    } else {
      if (jAt === null) return 0;
      bounds.push(jAt);
    }
  }
  return bounds.length ? Math.max(0, Math.min(...bounds) - 86_400_000) : 0;
}

/**
 * Looks for the rider's earlier efforts on a one-ride challenge: each ride of the
 * last `days` with its file on this device, one at a time so the screen stays
 * responsive. Grades only; nothing is earned or published.
 * @param {string} coordinate
 * @param {{days?: number, onProgress?: (done: number, total: number) => void}} [opts]
 * @returns {Promise<number>} how many rides had an effort
 */
async function findEarlierEfforts(coordinate, { days = 365, onProgress = () => {} } = {}) {
  const { challenges } = await backend();
  const c = challenges.definition(coordinate);
  if (!c || !challenges.efforts(coordinate)) return 0;
  const since = Date.now() - days * 86_400_000;
  const sport = c.rules.sport;
  const all = (await history.summaries().catch(() => [])).filter((s) => !s.hidden && !s.unreadable);
  const allCountable = countable(all);
  const baseAthlete = await athleteNow();
  const rides = all
    .filter((s) => Number(s.start ?? 0) >= since && (sport === 'multisport' || familyOf(s) === sport))
    .sort((a, b) => (b.start ?? 0) - (a.start ?? 0));
  let found = 0;
  for (let i = 0; i < rides.length; i++) {
    onProgress(i, rides.length);
    const s = rides[i];
    const loaded = await loadForGrading(String(s.id), s).catch(() => null);
    if (loaded) {
      const entry = { rideId: String(s.id), day: s.day ?? '', ride: loaded.ride, fitBytes: loaded.bytes, summary: s, athlete: athleteForSummary(s, allCountable, baseAthlete) };
      found += (await challenges.scanEfforts(coordinate, [entry]).catch(() => 0)) ?? 0;
    }
    // let the screen breathe between rides
    await new Promise((r) => setTimeout(r, 0));
  }
  onProgress(rides.length, rides.length);
  return found;
}

/**
 * Re-evaluates all joined challenges locally and returns active progress map.
 */
/** @type {{key: string, res: any, at: number} | null} the last grading, kept while the rides, the challenges and the day are the same */
let lastGraded = null;

/** What grading depends on now: null when that isn't known. @param {any} challenges */
function gradingKey(challenges) {
  const rides = history.changeKey?.();
  if (rides == null) return null;
  let joined = '';
  // medals too: one-ride grading (completedBy) records them without a ride
  // changing, and quests and the next targets follow from them
  try { joined = JSON.stringify([challenges.joinedChallenges(), (challenges.earned?.() ?? []).map((/** @type {any} */ e) => [e.coordinate, e.medal])]); } catch { return null; }
  return `${rides}|${new Date().toDateString()}|${joined}`;
}

async function refreshActiveProgress() {
  await adoptPhoneChallenges().catch(() => 0);
  const { challenges } = await backend();
  if (!challenges.joinedChallenges().length) return { newlyEarned: [], progress: {} };
  // reading and grading a hundred ride files again for the same answer is
  // what made every tab slow: the same rides and challenges give the same progress
  const before = gradingKey(challenges);
  if (before !== null && lastGraded?.key === before && Date.now() - lastGraded.at < (history.changeKeyLasts ?? 0)) {
    return { ...lastGraded.res, newlyEarned: [] };
  }
  const joined = challenges.joinedChallenges();
  const picked = await gradingCandidates({ maxRides: 100, from: gradingFrom(joined) });
  // the same after the app starts again: no file read at all
  const base = await gradingBase(picked, joined);
  const kept = keptGrading(base, challenges);
  if (kept) {
    lastGraded = before !== null ? { key: before, res: kept, at: Date.now() } : null;
    return { ...kept, newlyEarned: [] };
  }
  const since = countsSince(joined);
  const entries = await loadEntriesForGrading({ downloads: 10, since, picked });
  const res = await challenges.autoGradeRides(entries);
  // medals and bests for the notifications (notify/sources.js)
  xf.dispatch('challenges:graded', res);
  if (res.newlyEarned.length) xf.dispatch('challenges:changed', Date.now());
  await installQuestStages(challenges).catch(() => 0);
  // kept under the key after its own writes (grades, medals), unless something
  // else was announced meanwhile (the first part of the key counts those)
  const after = gradingKey(challenges);
  const announced = (/** @type {string | null} */ k) => k?.split(':')[0];
  lastGraded = before !== null && after !== null && announced(after) === announced(before) ? { key: after, res, at: Date.now() } : null;
  // not with a file missing that may be downloaded next time, nor with a
  // challenge left ungraded (its segment or workout not here yet)
  const read = new Set(entries.map((e) => e.rideId));
  const fetchable = picked.candidates.some((/** @type {any} */ s) => !read.has(String(s.id)) && Number(s.start ?? 0) >= since);
  const allGraded = joined.every(({ challenge: c }) => (c.version === 2 && c.spec?.block?.kind === 'quest') || res.progress?.[c.coordinate]);
  if (!fetchable && allGraded) keepGrading(base, challenges, res);
  else keepGrading(null, challenges, res);
  return res;
}

const KEPT_GRADING = 'daft:challenge-grading';

/** A short hash of a text (cyrb53). @param {string} text */
function hashOf(text) {
  let h1 = 0xdeadbeef, h2 = 0x41c6ce57;
  for (let i = 0; i < text.length; i++) {
    const ch = text.charCodeAt(i);
    h1 = Math.imul(h1 ^ ch, 2654435761);
    h2 = Math.imul(h2 ^ ch, 1597334677);
  }
  h1 = Math.imul(h1 ^ (h1 >>> 16), 2246822507) ^ Math.imul(h2 ^ (h2 >>> 13), 3266489909);
  h2 = Math.imul(h2 ^ (h2 >>> 16), 2246822507) ^ Math.imul(h1 ^ (h1 >>> 13), 3266489909);
  return (4294967296 * (2097151 & h2) + (h1 >>> 0)).toString(36);
}

/** Raise when grading changes within one app version: a grading kept from before is then not used. */
const GRADING_VERSION = 1;

/**
 * What a grading follows from, except the medals (its own grading adds
 * those): the app, the rider, the day, the joined challenges, the rider's
 * thresholds and model settings, every summary (the rides picked, and the CP
 * and W' of their day), the plan and the workouts (a ride's workout when its
 * file has none). A ride's file doesn't change under its id. Null when not known.
 * @param {any} picked gradingCandidates @param {any[]} joined
 */
async function gradingBase(picked, joined) {
  const rider = riders.current?.()?.id;
  if (!rider || history.changeKey?.() == null) return null;
  try {
    const plan = await history.planEntries().catch(() => null);
    return hashOf(JSON.stringify([
      GRADING_VERSION, typeof __DAFT_APP_VERSION__ === 'string' ? __DAFT_APP_VERSION__ : '',
      rider, new Date().toDateString(), joined, picked.baseAthlete, modelSettings.get(),
      picked.candidates.map((/** @type {any} */ s) => s.id), picked.all, plan,
      // without their ids: the library's own get new ones every start
      (db.workouts ?? []).map((/** @type {any} */ { id, ...w }) => w),
    ]));
  } catch { return null; }
}

/** gradingBase with the medals now. @param {string | null} base @param {any} challenges */
function durableGradingKey(base, challenges) {
  if (!base) return null;
  try {
    const medals = (challenges.earned?.() ?? []).map((/** @type {any} */ e) => [e.coordinate, e.medal]);
    return `${base}:${hashOf(JSON.stringify(medals))}`;
  } catch { return null; }
}

/** The grading kept from before (also an earlier start) when nothing it follows from changed. @param {string | null} base @param {any} challenges */
function keptGrading(base, challenges) {
  const key = durableGradingKey(base, challenges);
  if (!key) return null;
  try {
    const kept = JSON.parse(globalThis.localStorage?.getItem(KEPT_GRADING) ?? 'null');
    return kept?.key === key && kept.res?.progress ? kept.res : null;
  } catch { return null; }
}

/** Keeps this grading, or forgets the one kept (base null). @param {string | null} base @param {any} challenges @param {any} res */
function keepGrading(base, challenges, res) {
  const key = durableGradingKey(base, challenges);
  try {
    if (key) globalThis.localStorage?.setItem(KEPT_GRADING, JSON.stringify({ key, res: { progress: res.progress } }));
    else globalThis.localStorage?.removeItem(KEPT_GRADING);
  } catch { /* storage full: graded again next time */ }
}

/**
 * A challenge workout's steps as a library workout: power as a share of FTP
 * (watt steps divided by the rider's FTP), a ramp as two halves, so a ride of
 * it has the intervals the grader expects.
 * @param {Array<{d: number, from: number, to?: number, unit?: string}>} steps
 * @param {number} ftp @param {{id: string, name: string, description?: string}} meta
 */
function libraryWorkoutOf(steps, ftp, meta) {
  const share = (/** @type {number} */ v, /** @type {string | undefined} */ unit) =>
    Math.round((unit === 'w' ? v / ftp : v / 100) * 100) / 100;
  return {
    id: meta.id,
    meta: { name: meta.name, description: meta.description ?? '', category: 'challenge' },
    intervals: steps.map((st) => {
      const from = share(st.from, st.unit);
      const to = st.to !== undefined ? share(st.to, st.unit) : from;
      const half = Math.floor(st.d / 2);
      return {
        duration: st.d,
        steps: from === to ? [{ duration: st.d, power: from }] : [{ duration: half, power: from }, { duration: st.d - half, power: to }],
      };
    }),
  };
}

/**
 * Puts the workout of each quest stage the rider can ride next into the
 * workout library (once; never replaces one already there).
 * @param {any} challenges
 * @returns {Promise<number>} how many were added
 */
async function installQuestStages(challenges) {
  const ftp = Number(db.ftp) > 0 ? Number(db.ftp) : 0;
  if (!ftp) return 0;
  const have = new Set((db.workouts ?? []).map((/** @type {any} */ w) => String(w.id)));
  let added = 0;
  for (const q of challenges.questStages()) {
    for (const part of q.next) {
      const c = part.challenge;
      const block = c?.version === 2 ? c.spec?.block : null;
      if (block?.kind !== 'workout' || block.targetType !== 'power') continue;
      const id = `challenge-${c.issuer.slice(0, 8)}-${c.rules.id}`;
      if (have.has(id)) continue;
      let steps = block.steps;
      if (!steps && c.blob?.kind === 'workout') {
        try { steps = JSON.parse((await challenges.getAsset(c.blob.sha256)) ?? 'null'); } catch { steps = null; }
      }
      if (!Array.isArray(steps) || !steps.length) continue;
      xf.dispatch('ui:workout:save', libraryWorkoutOf(steps, ftp, { id, name: c.rules.title, description: c.rules.description }));
      have.add(id);
      added++;
    }
  }
  return added;
}

let autoGradeStarted = false;
/** @type {any} */
let autoGradeTimer = null;

/**
 * Hooks automatic local grading to ride saves and syncs (debounced, never
 * signs or publishes outbound Nostr events).
 */
function startAutoChallengeGrading() {
  if (autoGradeStarted) return;
  autoGradeStarted = true;
  const schedule = () => {
    if (autoGradeTimer) clearTimeout(autoGradeTimer);
    autoGradeTimer = setTimeout(() => {
      autoGradeTimer = null;
      refreshActiveProgress().catch(() => {});
    }, 400);
  };
  xf.sub('training:changed', schedule);
  xf.sub('activity:received', schedule);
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
  const base = await athleteNow();
  const allCountable = countable((await history.summaries().catch(() => [])).filter((s) => !s.hidden && !s.unreadable));
  return createSignRequests({
    challenges, circles: shareCircles, witnessing, loadRide: loadForGrading, drop: dropSignRequest,
    // thresholds kept from the ride's own day, as on the computer
    athlete: (summary) => (summary ? athleteForSummary(summary, allCountable, base) : base),
  });
}

export {
  segmentRides,
  editStudioChallenge,
  withdrawChallenge,
  forgetChallenge,
  cropCandidates,
  activityTrack,
  athleteNow,
  athleteForSummary,
  loadForGrading,
  loadEntriesForGrading,
  gradingFrom,
  completedBy,
  claimFor,
  publishEarnedAward,
  publishChallenge,
  publishStudioChallenge,
  dryRunDraft,
  refreshActiveProgress,
  findEarlierEfforts,
  startAutoChallengeGrading,
  verifyPost,
  signRequestsHere,
  signingPhone,
  libraryWorkoutOf,
  installQuestStages,
  claimRequestFor,
  publishTrophies,
  studioCircles,
  adoptPhoneChallenges,
};
