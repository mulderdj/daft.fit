// @ts-check
//
// <challenge-studio>: 4-step Challenge Studio (Slice 1: Period Totals, GPS
// Segment with offline SVG track preview, per-ride limits, Bronze/Silver/Gold
// thresholds, "Test on your rides" dry-run calibration, multi-circle publish
// and dual offline/pointer Invite QR).
//
// Zero jargon on primary screens, zero external map tile requests, zero emojis,
// clean at 412 px mobile and desktop split-pane.

import { printQrElement, exportQrSvg } from './qr-print.js';
import {
  CHALLENGE_POINTER_LINK,
  DESCRIPTION_V2_MAX_BYTES,
  EMBLEMS,
  TITLE_MAX_CHARS,
  TOTAL_METRICS,
  checkSpecV2,
  decodePolyline,
  inviteLink,
  workoutStepsSha256,
} from '../daft-protocol/challenges.js';
import { shareCircles, daftBackend, challenges as challengeStore } from '../daft-backend/index.js';
import { newChallengeId } from '../daft-backend/challenges.js';
import { renderQrSvg } from '../daft-backend/qr-code.js';
import { segmentFromTrack, matchSegment } from '../daft-backend/segment-matcher.js';
import { localCourse } from '../fit/local-course.js';
import { readRide } from '../training/fit-records.js';
import { today, addDays } from '../training/dates.js';
import { routeFile } from '../workouts/route-file.js';
import { zwo } from '../workouts/zwo.js';
import { toZwo } from '../workouts/formats.js';
import { t, onLocaleChange } from '../i18n/index.js';
import { emblemSvg } from './emblem.js';
import { dryRunDraft, publishStudioChallenge, editStudioChallenge, studioCircles, cropCandidates, activityTrack, segmentRides } from './challenge-actions.js';
import { offeredSports } from '../sports-choice.js';
import { trackOf, cropTrack, elevationSamples } from '../daft-backend/segment-crop.js';
import { elevationProfileSvg } from './charts/elevation-profile.js';
import './charts/route-map.js';

/** @param {unknown} s */
const esc = (s) => String(s ?? '').replace(/[&<>"']/g, (c) => /** @type {Record<string, string>} */ ({
  '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;',
})[c] ?? c);

const utf8Len = (/** @type {string} */ s) => new TextEncoder().encode(s).length;
const COLORS = ['#d4a017', '#e4572e', '#2e86de', '#27ae60', '#8e44ad', '#ecf0f1'];
const MEDALS = /** @type {const} */ (['bronze', 'silver', 'gold']);
/** The worm's half width: from tight to forgiving (tree cover, deep valleys), and new segments' default. */
const WORM_MIN_M = 10, WORM_MAX_M = 40, WORM_DEFAULT_M = 20;

/**
 * Which points of a ride are out of the worm: further than radiusM from the segment's line.
 * @param {Array<{lat: number, lon: number}>} points @param {Array<{lat: number, lon: number}>} line @param {number} radiusM
 */
function outOfWorm(points, line, radiusM) {
  if (line.length < 2) return points.map(() => true);
  const o = line[0], k = Math.cos((o.lat * Math.PI) / 180);
  const xy = (/** @type {{lat: number, lon: number}} */ p) => ({ x: (p.lon - o.lon) * 111_195 * k, y: (p.lat - o.lat) * 111_195 });
  const segs = line.map(xy);
  return points.map((p) => {
    const q = xy(p);
    let best = Infinity;
    for (let i = 1; i < segs.length && best > radiusM; i++) {
      const a = segs[i - 1], b = segs[i];
      const dx = b.x - a.x, dy = b.y - a.y, len2 = dx * dx + dy * dy || 1;
      const f = Math.max(0, Math.min(1, ((q.x - a.x) * dx + (q.y - a.y) * dy) / len2));
      best = Math.min(best, Math.hypot(q.x - (a.x + f * dx), q.y - (a.y + f * dy)));
    }
    return best > radiusM;
  });
}

/** A ride's stretch along a segment: from where it comes nearest the start to nearest the finish. @param {Array<{lat: number, lon: number}>} samples @param {Array<{lat: number, lon: number}>} line */
function stretchNear(samples, line) {
  const k = Math.cos((line[0].lat * Math.PI) / 180);
  const d = (/** @type {{lat: number, lon: number}} */ p, /** @type {{lat: number, lon: number}} */ q) => Math.hypot((p.lat - q.lat) * 111_195, (p.lon - q.lon) * 111_195 * k);
  const nearest = (/** @type {{lat: number, lon: number}} */ q, from = 0) => {
    let at = from, best = Infinity;
    for (let i = from; i < samples.length; i++) { const v = d(samples[i], q); if (v < best) { best = v; at = i; } }
    return at;
  };
  const i = nearest(line[0]), j = nearest(line[line.length - 1], i);
  return samples.slice(i, j + 1);
}
const SEMICIRCLE_TO_DEG = 180 / 2147483648;
const CYCLE_EFFORTS = ['power_w', 'power_wkg', 'power_pct_ftp'];
const RUN_EFFORTS = ['run_distance_s', 'run_gap_pct_cs'];
/** Inline steps above this many bytes travel as a separate file. */
const INLINE_STEPS_MAX = 4096;

/**
 * A workout file (as the app reads it: intervals of steps, power as a share
 * of FTP or in watts) as challenge steps: one per interval, a ramp as its
 * first and last power; very short intervals join the one before.
 * @param {{intervals: Array<{duration: number, steps?: Array<{duration: number, power?: number}>}>}} parsed
 * @param {{pace?: boolean}} [opts] pace: a running workout, its shares are of threshold pace
 * @returns {{steps: Array<{d: number, from: number, to?: number, unit?: 'w'}>, scale: 'personal' | 'absolute'}}
 */
function stepsFromWorkout(parsed, { pace = false } = {}) {
  const intervals = (parsed?.intervals ?? []).filter((iv) => Number(iv?.duration) > 0);
  const powers = intervals.flatMap((iv) => (iv.steps ?? []).map((st) => Number(st.power))).filter((v) => Number.isFinite(v) && v > 0);
  if (!powers.length) throw new Error(t('ch.studio.workoutNoPower'));
  const watts = Math.max(...powers) > 5;
  // a run's workout: the same shares, of threshold pace; a run in watts has no pace to follow
  if (pace && watts) throw new Error(t('ch.studio.workoutNoPace'));
  const conv = (/** @type {number} */ v) => (watts ? Math.round(v) : Math.round(v * 100));
  /** @type {Array<{d: number, from: number, to?: number, unit?: 'w'}>} */
  const steps = [];
  for (const iv of intervals) {
    const ps = (iv.steps ?? []).map((st) => Number(st.power)).filter((v) => Number.isFinite(v) && v > 0);
    const d = Math.round(iv.duration);
    if (!ps.length) continue;
    if (d < 5 && steps.length) { steps[steps.length - 1].d += d; continue; }
    const from = conv(ps[0]);
    const to = conv(ps[ps.length - 1]);
    steps.push({ d: Math.max(5, d), from, ...(to !== from ? { to } : {}), ...(watts ? { unit: /** @type {const} */ ('w') } : {}) });
  }
  if (!steps.length) throw new Error(t('ch.studio.workoutNoPower'));
  return { steps, scale: watts ? 'absolute' : 'personal' };
}

/**
 * Offline bar profile of challenge steps (height = target).
 * @param {ReadonlyArray<{d: number, from: number, to?: number}>} steps @param {string} [label]
 */
function renderWorkoutSvg(steps, label = '') {
  if (!steps?.length) return '';
  const W = 240, H = 72;
  const total = steps.reduce((a, st) => a + st.d, 0);
  const top = Math.max(...steps.map((st) => Math.max(st.from, st.to ?? st.from)));
  let x = 0;
  const bars = steps.map((st) => {
    const w = (st.d / total) * W;
    const h0 = (st.from / top) * (H - 4), h1 = ((st.to ?? st.from) / top) * (H - 4);
    const pts = `${x.toFixed(1)},${H} ${x.toFixed(1)},${(H - h0).toFixed(1)} ${(x + w).toFixed(1)},${(H - h1).toFixed(1)} ${(x + w).toFixed(1)},${H}`;
    x += w;
    return `<polygon points="${pts}" fill="var(--accent, #2e86de)" opacity="${(0.45 + 0.55 * (Math.max(st.from, st.to ?? st.from) / top)).toFixed(2)}"/>`;
  }).join('');
  const aria = label ? `role="img" aria-label="${esc(label)}"` : 'aria-hidden="true"';
  return `<svg class="cs-seg-svg cs-wo-svg" viewBox="0 0 ${W} ${H}" width="${W}" height="${H}" ${aria}>${bars}</svg>`;
}

/** @param {number} s seconds -> "12:30" or "12:30.4" */
function formatElapsedS(s) {
  if (!Number.isFinite(s) || s <= 0) return '';
  const mins = Math.floor(s / 60);
  const rem = Math.round((s - mins * 60) * 10) / 10;
  const whole = Math.floor(rem);
  const tenths = Math.round((rem - whole) * 10);
  const secStr = String(whole).padStart(2, '0') + (tenths ? `.${tenths}` : '');
  return `${mins}:${secStr}`;
}

/** Parses "12:30", "12:30.5", or raw seconds "750" into seconds. @param {string} raw @returns {number | undefined} */
function parseElapsedInput(raw) {
  const s = String(raw ?? '').trim();
  if (!s) return undefined;
  const mmss = /^(\d{1,3}):([0-5]\d(?:\.\d)?)$/.exec(s);
  if (mmss) return Math.round((Number(mmss[1]) * 60 + Number(mmss[2])) * 10) / 10;
  const n = Number(s);
  return Number.isFinite(n) && n > 0 ? Math.round(n * 10) / 10 : NaN;
}

/**
 * Formats a metric value in human units for summaries, dry-run, and progress bars.
 * @param {string} blockKind
 * @param {string | undefined} metric
 * @param {number | null | undefined} raw
 */
function formatBlockValue(blockKind, metric, raw) {
  if (raw === null || raw === undefined || !Number.isFinite(raw)) return '–';
  if (blockKind === 'segment') return formatElapsedS(raw);
  if (blockKind === 'workout') return t('ch.unit.pct', { n: Math.round(raw) });
  if (blockKind === 'best_effort') {
    switch (metric) {
      case 'power_w': return t('ch.unit.w', { n: Math.round(raw) });
      case 'power_wkg': return t('ch.unit.wkg', { n: raw.toFixed(2) });
      case 'run_distance_s': return formatElapsedS(raw);
      default: return t('ch.unit.pct', { n: Math.round(raw) });
    }
  }
  switch (metric) {
    case 'distance_m': return t('ch.unit.km', { n: (raw / 1000).toFixed(raw % 1000 === 0 ? 0 : 1) });
    case 'duration_s': return t('ch.unit.min', { n: Math.round(raw / 60) });
    case 'climb_m': return t('ch.unit.m', { n: Math.round(raw) });
    case 'work_kj': return t('ch.goal.work', { kj: Math.round(raw) });
    case 'tss': return t('ch.goal.tss', { tss: Math.round(raw) });
    case 'streak_days': return t('ch.unit.days', { n: Math.round(raw) });
    default: return String(Math.round(raw));
  }
}

/** At most ~600 points, for drawing a whole activity. @template T @param {ReadonlyArray<T>} pts @returns {T[]} */
function thinned(pts) {
  const step = Math.max(1, Math.ceil(pts.length / 600));
  return pts.filter((_, i) => i % step === 0 || i === pts.length - 1);
}

/**
 * Pure offline SVG preview of a segment track (no map tiles, zero network calls).
 * @param {ReadonlyArray<{lat: number, lon: number}>} points
 * @param {string} [label]
 * @param {ReadonlyArray<{lat: number, lon: number}> | null} [context] the whole activity, drawn faintly behind
 */
function renderSegmentSvg(points, label = '', context = null) {
  if (!points || points.length < 2) return '';
  const frame = context && context.length >= 2 ? context : points;   // the whole activity, when cropping
  const midLat = frame[Math.floor(frame.length / 2)].lat;
  const cos0 = Math.cos((midLat * Math.PI) / 180);
  const xy = points.map((p) => ({ x: p.lon * cos0, y: -p.lat }));
  const frameXY = frame === points ? xy : thinned(frame).map((p) => ({ x: p.lon * cos0, y: -p.lat }));
  let minX = Infinity, maxX = -Infinity, minY = Infinity, maxY = -Infinity;
  for (const p of frameXY) {
    if (p.x < minX) minX = p.x;
    if (p.x > maxX) maxX = p.x;
    if (p.y < minY) minY = p.y;
    if (p.y > maxY) maxY = p.y;
  }
  const W = 240, H = 132, PAD = 18;
  const spanX = Math.max(1e-6, maxX - minX);
  const spanY = Math.max(1e-6, maxY - minY);
  const scale = Math.min((W - 2 * PAD) / spanX, (H - 2 * PAD) / spanY);
  const offX = (W - spanX * scale) / 2;
  const offY = (H - spanY * scale) / 2;
  const mapPt = (/** @type {{x: number, y: number}} */ p) => ({
    x: Math.round((offX + (p.x - minX) * scale) * 10) / 10,
    y: Math.round((offY + (p.y - minY) * scale) * 10) / 10,
  });
  const mapped = xy.map(mapPt);
  const d = mapped.map((p, i) => `${i === 0 ? 'M' : 'L'}${p.x} ${p.y}`).join(' ');
  const ctx = frame === points ? '' : frameXY.map(mapPt).map((p, i) => `${i === 0 ? 'M' : 'L'}${p.x} ${p.y}`).join(' ');
  const start = mapped[0];
  const finish = mapped[mapped.length - 1];
  const midIdx = Math.floor(mapped.length / 2);
  const mA = mapped[Math.max(0, midIdx - 1)], mB = mapped[Math.min(mapped.length - 1, midIdx + 1)];
  const ang = (Math.atan2(mB.y - mA.y, mB.x - mA.x) * 180) / Math.PI;
  const midPt = mapped[midIdx];
  const aria = label ? `role="img" aria-label="${esc(label)}"` : 'aria-hidden="true"';

  return `<svg class="cs-seg-svg" viewBox="0 0 ${W} ${H}" width="${W}" height="${H}" ${aria}>
    <rect x="0.5" y="0.5" width="${W - 1}" height="${H - 1}" rx="8" fill="var(--surface-2, #1b1f24)" stroke="var(--line, #2d333b)"/>
    ${ctx ? `<path d="${ctx}" fill="none" stroke="var(--text-muted, #8b949e)" stroke-opacity="0.45" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"/>` : ''}
    <path d="${d}" fill="none" stroke="var(--accent, #2e86de)" stroke-width="3" stroke-linecap="round" stroke-linejoin="round"/>
    <g transform="translate(${midPt.x} ${midPt.y}) rotate(${ang.toFixed(1)})">
      <path d="M-4 -4 L4 0 L-4 4" fill="none" stroke="var(--text, #fff)" stroke-width="2" stroke-linecap="round"/>
    </g>
    <circle cx="${start.x}" cy="${start.y}" r="5" fill="#27ae60" stroke="#fff" stroke-width="1.5"/>
    <rect x="${finish.x - 4.5}" y="${finish.y - 4.5}" width="9" height="9" rx="1.5" fill="#e4572e" stroke="#fff" stroke-width="1.5"/>
  </svg>`;
}

/**
 * Extracts [{lat, lon}] from a .gpx, .tcx, or .fit File / Blob, and the track
 * measured along the way with its altitude (null when the file has none).
 * @param {File} file
 */
async function readTrackFromFile(file) {
  const read = await readPointsFromFile(file);
  const track = read.alts ? trackOf(read.points.map((p, i) => ({ ...p, altitude: read.alts?.[i] }))) : null;
  return { points: read.points, name: read.name, track: track && elevationSamples(track) ? track : null };
}

/**
 * Altitudes only when the file carries them: a course without altitude reads as
 * flat zero, so a profile that never moves is no profile.
 * @param {Array<number | undefined>} alts
 */
function realAlts(alts) {
  const first = alts.find(Number.isFinite);
  return alts.some((a) => Number.isFinite(a) && a !== first) ? alts : null;
}

/** Course points as positions plus their altitudes. @param {Array<{lat: any, lon: any, alt?: any}>} pts */
function splitAlts(pts) {
  return {
    points: /** @type {Array<{lat: number, lon: number}>} */ (pts.map((p) => ({ lat: p.lat, lon: p.lon }))),
    alts: realAlts(pts.map((p) => (Number.isFinite(p.alt) ? p.alt : undefined))),
  };
}

/** @param {File} file @returns {Promise<{points: Array<{lat: number, lon: number}>, name: string, alts: Array<number | undefined> | null}>} */
async function readPointsFromFile(file) {
  const name = String(file?.name ?? '');
  if (/\.fit$/i.test(name)) {
    const buf = await file.arrayBuffer();
    const view = new DataView(buf);
    const ride = readRide(view);
    const ridePts = (ride.samples ?? [])
      .filter((s) => Number.isFinite(s?.lat) && Number.isFinite(s?.lon) && !(s.lat === 0 && s.lon === 0))
      .map((s) => ({ lat: /** @type {number} */ (s.lat), lon: /** @type {number} */ (s.lon), alt: s.altitude }));
    if (ridePts.length >= 2) return { ...splitAlts(ridePts), name: name.replace(/\.fit$/i, '') };
    const course = localCourse.decode(view, name);
    const toDeg = (/** @type {any} */ x) => (typeof x === 'number' && Number.isFinite(x) ? (Math.abs(x) <= 180 ? x : x * SEMICIRCLE_TO_DEG) : null);
    const coursePts = (course.points ?? [])
      .map((p) => ({ lat: toDeg(p.position_lat), lon: toDeg(p.position_long), alt: p.y }))
      .filter((p) => p.lat !== null && p.lon !== null && !(p.lat === 0 && p.lon === 0));
    return { ...splitAlts(coursePts), name: course.meta?.name ?? name };
  }
  const text = await file.text();
  const course = routeFile.parse(text, name);
  const toDeg = (/** @type {any} */ x) => (typeof x === 'number' && Number.isFinite(x) ? (Math.abs(x) <= 180 ? x : x * SEMICIRCLE_TO_DEG) : null);
  const pts = (course.points ?? [])
    .map((p) => ({ lat: toDeg(p.position_lat), lon: toDeg(p.position_long), alt: p.y }))
    .filter((p) => p.lat !== null && p.lon !== null && !(p.lat === 0 && p.lon === 0));
  return { ...splitAlts(pts), name: course.meta?.name ?? name };
}

/** Human summary line for a v2 spec. @param {any} spec */
function v2GoalsText(spec) {
  if (!spec?.block) return '';
  const parts = [];
  const b = spec.block;
  if (b.kind === 'segment') {
    parts.push(t('ch.goal.segment', { km: (b.lengthM / 1000).toFixed(1) }));
  } else if (b.kind === 'totals') {
    parts.push(t(`ch.studio.metric.${b.metric}`));
  } else if (b.kind === 'best_effort') {
    parts.push(t(`ch.studio.effort.${b.metric}`), b.metric === 'run_distance_s'
      ? t('ch.unit.km', { n: String(b.targetWindow / 1000) })
      : t('ch.unit.min', { n: String(Math.round((b.targetWindow / 60) * 10) / 10) }));
  } else if (b.kind === 'workout') {
    parts.push(t('ch.goal.workout', { n: b.steps?.length ?? '' }).trim());
  } else if (b.kind === 'quest') {
    parts.push(t(`ch.studio.quest.mode.${b.mode}`, { n: b.minParts ?? b.parts.length, of: b.parts.length }));
  }
  if (b.medals) {
    const mList = (['gold', 'silver', 'bronze', 'signature']).filter((k) => b.medals[k] !== undefined)
      .map((k) => `${t(`ch.tier.${k}`)} ${formatBlockValue(b.kind, b.metric, b.medals[k])}`);
    if (mList.length) parts.push(t('ch.goal.medals', { list: mList.join(' / ') }));
  }
  if (spec.env && spec.env !== 'any') parts.push(t(`ch.studio.env.${spec.env}`));
  if (spec.window?.kind === 'dates') parts.push(`${spec.window.from} – ${spec.window.to}`);
  if (spec.window?.kind === 'rolling') parts.push(t('ch.unit.days', { n: spec.window.days }));
  return parts.join(' · ');
}

function defaultStudioState() {
  const from = today();
  const to = addDays(from, 29);
  return {
    step: 1,
    blockKind: /** @type {'totals' | 'segment' | 'best_effort' | 'workout' | 'quest'} */ ('totals'),
    effortMetric: 'power_w',
    effortWindow: '5',
    /** @type {{steps: any[], scale: 'personal' | 'absolute', name: string, pace?: boolean} | null} */
    workout: null,
    minCompletedPct: '85',
    questMode: /** @type {'all' | 'any' | 'ordered'} */ ('all'),
    /** @type {string[]} */
    questParts: [],
    questSameRide: false,
    questMinParts: '1',
    questRule: /** @type {'lowest' | 'fixed'} */ ('lowest'),
    questFixed: 'gold',
    id: newChallengeId(),
    title: '',
    description: '',
    // the rider's own sport, when they chose one in Settings
    sport: /** @type {'cycling' | 'running' | 'multisport'} */ (offeredSports()[0]),
    env: /** @type {'any' | 'indoor' | 'outdoor'} */ ('any'),
    emblem: { shape: /** @type {any} */ ('hexagon'), color: COLORS[0] },
    metric: /** @type {any} */ ('distance_m'),
    medalsInput: { bronze: '100', silver: '250', gold: '500' },
    minSessionMin: '',
    windowMode: /** @type {'none' | 'dates' | 'rolling'} */ ('dates'),
    windowFrom: from,
    windowTo: to,
    windowDays: '28',
    // rides inside the window from before joining count, unless the organiser says otherwise
    countEarlier: true,
    limits: { minDurationMin: '', maxAvgHrBpm: '', maxAvgHrPctLthr: '', maxDriftPct: '', minWbalPct: '' },
    /** @type {ReturnType<typeof segmentFromTrack> | null} */
    segment: null,
    /** the worm: how far to each side of the segment a pass may go (metres) */
    wormM: WORM_DEFAULT_M,
    /** @type {Array<{id: string, name: string, day: string, km: number, sport: string}> | null} activities to crop from */
    cropList: null,
    /** @type {{id: string, track: import('../daft-backend/segment-crop.js').TrackPoint[], from: number, to: number} | null} */
    crop: null,
    /** @type {import('../daft-backend/segment-crop.js').TrackPoint[] | null} an uploaded file's track, when it has altitude */
    uploadTrack: null,
    /** @type {any} */
    dryRun: null,
    dryRunning: false,
    /** @type {string[]} */
    selectedCircles: [],
    circleNote: '',
    /** @type {any} */
    published: null,
    /** @type {string | null} the coordinate of the rider's own challenge being edited */
    editing: null,
    error: '',
  };
}

/**
 * The Studio filled in from one of the rider's challenges, to edit it: its
 * rules, goals and medals as the Studio's fields hold them.
 * @param {any} c a parsed v2 challenge @param {string | null} [assetText] its segment line or workout steps, when kept apart
 */
function stateFromChallenge(c, assetText = null) {
  const s = defaultStudioState();
  const spec = c.spec, b = spec.block, r = c.rules;
  s.editing = c.coordinate;
  s.id = r.id;
  s.title = r.title ?? '';
  s.description = r.description ?? '';
  s.sport = r.sport ?? s.sport;
  if (r.emblem) s.emblem = { ...r.emblem };
  s.env = spec.env ?? 'any';
  const w = spec.window;
  s.windowMode = w?.kind === 'dates' ? 'dates' : w?.kind === 'rolling' ? 'rolling' : 'none';
  if (w?.kind === 'dates') { s.windowFrom = w.from; s.windowTo = w.to; }
  if (w?.kind === 'rolling') s.windowDays = String(w.days);
  s.countEarlier = w?.countEarlierInWindow === true;
  const lim = spec.limits ?? {};
  const num = (/** @type {number | undefined} */ v, k = 1) => (v === undefined ? '' : String(Math.round((v / k) * 10) / 10));
  s.limits = { minDurationMin: num(lim.minDurationS, 60), maxAvgHrBpm: num(lim.maxAvgHrBpm), maxAvgHrPctLthr: num(lim.maxAvgHrPctLthr),
    maxDriftPct: num(lim.maxDriftTenths, 10), minWbalPct: num(lim.minWbalPct) };
  s.blockKind = b.kind;
  const elapsed = b.kind === 'segment' || (b.kind === 'best_effort' && b.metric === 'run_distance_s');
  const mult = b.kind === 'totals' ? (b.metric === 'distance_m' ? 1000 : b.metric === 'duration_s' ? 60 : 1) : 1;
  if (b.medals) {
    s.medalsInput = /** @type {any} */ (Object.fromEntries(MEDALS.map((k) => [k, b.medals[k] === undefined ? ''
      : elapsed ? formatElapsedS(b.medals[k]) : String(Math.round((b.medals[k] / mult) * 1000) / 1000)])));
  }
  if (b.kind === 'totals') {
    s.metric = b.metric;
    s.minSessionMin = num(b.minSessionS, 60);
  } else if (b.kind === 'segment') {
    const polyline = b.polyline ?? assetText ?? '';
    s.wormM = b.corridorM;
    s.segment = /** @type {any} */ ({
      points: polyline ? decodePolyline(polyline) : [], polyline, inline: !!b.polyline,
      assetBytes: b.polyline ? null : new TextEncoder().encode(polyline),
      lengthM: b.lengthM, startBearingDeg: b.startBearingDeg, finishBearingDeg: b.finishBearingDeg,
      gateM: b.gateM, corridorM: b.corridorM, minCoveragePct: b.minCoveragePct,
      ...(b.elevation ? { elevation: [...b.elevation] } : {}),
    });
  } else if (b.kind === 'best_effort') {
    s.effortMetric = b.metric;
    s.effortWindow = String(b.metric === 'run_distance_s' ? b.targetWindow / 1000 : Math.round((b.targetWindow / 60) * 100) / 100);
  } else if (b.kind === 'workout') {
    const steps = b.steps ?? (assetText ? JSON.parse(assetText) : null);
    s.workout = steps ? { steps, scale: b.scale, name: r.title, pace: b.targetType === 'pace' } : null;
    s.minCompletedPct = b.minCompletedPct === undefined ? '' : String(b.minCompletedPct);
  } else if (b.kind === 'quest') {
    s.questMode = b.mode;
    s.questParts = [...b.parts];
    s.questSameRide = b.sameRide === true;
    s.questMinParts = String(b.minParts ?? 1);
    s.questRule = b.medalRule;
    s.questFixed = b.fixedTier ?? 'gold';
  }
  s.step = 2;
  return s;
}

class ChallengeStudio extends HTMLElement {
  connectedCallback() {
    this.abort = new AbortController();
    const signal = { signal: this.abort.signal };
    this._s = defaultStudioState();
    if (this.dataset.circle) this._s.selectedCircles = [this.dataset.circle];
    if (this.dataset.edit) this.loadEdit(this.dataset.edit);
    /** @type {Array<{id: string, name: string}> | null} the phone's circles, when the phone signs for this computer */
    this._phoneCircles = null;
    if (typeof studioCircles === 'function') {
      studioCircles().then((list) => { this._phoneCircles = list; if (this._s.step === 4) this.render(); }, () => {});
    }
    this.addEventListener('click', (e) => this.onClick(e), signal);
    this.addEventListener('input', (e) => this.onInput(e), signal);
    this.addEventListener('change', (e) => this.onChange(e), signal);
    this.addEventListener('submit', (e) => this.onSubmit(e), signal);
    this._offLocale = onLocaleChange(() => this.render());
    this.render();
  }

  disconnectedCallback() {
    this.abort?.abort();
    this._offLocale?.();
  }

  /** Fills the Studio in from the rider's challenge, to edit it. @param {string} coordinate */
  async loadEdit(coordinate) {
    const c = challengeStore.definition(coordinate);
    if (!c?.spec) { this._s.error = t('ch.edit.missing'); this.render(); return; }
    const text = c.blob ? await challengeStore.getAsset(c.blob.sha256).catch(() => null) : null;
    if (c.blob && !text) { this._s.error = t('ch.edit.missing'); this.render(); return; }
    this._s = stateFromChallenge(c, text);
    this.render();
  }

  /** Converts UI inputs into raw protocol medal numbers. */
  parsedMedals() {
    const s = this._s;
    if (s.blockKind === 'quest') return {};
    const elapsed = s.blockKind === 'segment' || (s.blockKind === 'best_effort' && s.effortMetric === 'run_distance_s');
    /** @type {Record<string, number>} */
    const out = {};
    for (const k of MEDALS) {
      const raw = String(s.medalsInput[k] ?? '').trim();
      if (!raw) continue;
      if (s.blockKind === 'best_effort' && !elapsed) {
        const n = Number(raw.replace(',', '.'));
        if (!Number.isFinite(n) || n <= 0) return null;
        out[k] = s.effortMetric === 'power_wkg' ? Math.round(n * 100) / 100 : Math.round(n * 10) / 10;
      } else if (s.blockKind === 'workout') {
        const n = Math.round(Number(raw));
        if (!Number.isFinite(n) || n < 1 || n > 100) return null;
        out[k] = n;
      } else if (elapsed) {
        const sec = parseElapsedInput(raw);
        if (sec === undefined) continue;
        if (!Number.isFinite(sec) || sec <= 0) return null;
        out[k] = sec;
      } else {
        const n = Number(raw);
        if (!Number.isFinite(n) || n <= 0) return null;
        const mult = s.metric === 'distance_m' ? 1000 : s.metric === 'duration_s' ? 60 : 1;
        out[k] = Math.round(n * mult);
      }
    }
    return Object.keys(out).length ? out : null;
  }

  /** Builds and validates ChallengeSpecV2 from current state; returns {spec, blob, assetBytes} or {error}. */
  buildSpec() {
    const s = this._s;
    const medals = this.parsedMedals();
    if (!medals) return { error: t('ch.studio.badMedals') };

    /** @type {any} */
    let window;
    if (s.windowMode === 'dates') {
      window = { kind: 'dates', from: s.windowFrom, to: s.windowTo, ...(s.countEarlier ? { countEarlierInWindow: true } : {}) };
    } else if (s.windowMode === 'rolling') {
      const days = Math.round(Number(s.windowDays));
      window = { kind: 'rolling', days, ...(s.countEarlier ? { countEarlierInWindow: true } : {}) };
    }

    /** @type {Record<string, number>} */
    const lim = {};
    if (s.limits.minDurationMin.trim()) lim.minDurationS = Math.round(Number(s.limits.minDurationMin) * 60);
    if (s.limits.maxAvgHrBpm.trim()) lim.maxAvgHrBpm = Math.round(Number(s.limits.maxAvgHrBpm));
    if (s.limits.maxAvgHrPctLthr.trim()) lim.maxAvgHrPctLthr = Math.round(Number(s.limits.maxAvgHrPctLthr));
    if (s.limits.maxDriftPct.trim()) lim.maxDriftTenths = Math.round(Number(s.limits.maxDriftPct) * 10);
    if (s.limits.minWbalPct.trim() && s.sport !== 'running') lim.minWbalPct = Math.round(Number(s.limits.minWbalPct));

    /** @type {any} */
    let block;
    /** @type {any} */
    let blob;
    /** @type {Uint8Array | null} */
    let assetBytes = null;

    if (s.blockKind === 'segment') {
      if (!s.segment) return { error: t('ch.studio.segmentNeedFile') };
      block = {
        kind: 'segment',
        ...(s.segment.inline ? { polyline: s.segment.polyline } : {}),
        lengthM: s.segment.lengthM,
        startBearingDeg: s.segment.startBearingDeg,
        finishBearingDeg: s.segment.finishBearingDeg,
        // the start and finish lines as wide as the worm: one shape
        gateM: Math.round(s.wormM),
        corridorM: Math.round(s.wormM),
        minCoveragePct: s.segment.minCoveragePct,
        // a cropped stretch, or an uploaded file with altitude, carries its profile so members see the climb too
        ...(() => {
          const pts = s.crop ? cropTrack(s.crop.track, s.crop.from, s.crop.to).points : s.uploadTrack;
          const e = pts ? elevationSamples(pts) : /** @type {any} */ (s.segment).elevation ?? null;
          return e ? { elevation: e } : {};
        })(),
        medals,
      };
      if (!s.segment.inline && s.segment.assetBytes) {
        assetBytes = s.segment.assetBytes;
        // placeholder valid 64-hex for dry-run checkSpecV2; createV2 replaces with exact sha256(assetBytes)
        blob = { sha256: '0'.repeat(64), kind: 'segment' };
      }
    } else if (s.blockKind === 'best_effort') {
      const n = Number(String(s.effortWindow).replace(',', '.'));
      if (!(n > 0)) return { error: t('ch.studio.effortBadWindow') };
      const personal = s.effortMetric === 'power_pct_ftp' || s.effortMetric === 'run_gap_pct_cs';
      block = {
        kind: 'best_effort',
        scale: personal ? 'personal' : 'absolute',
        metric: s.effortMetric,
        targetWindow: Math.round(s.effortMetric === 'run_distance_s' ? n * 1000 : n * 60),
        medals,
      };
    } else if (s.blockKind === 'workout') {
      if (!s.workout) return { error: t('ch.studio.workoutNeedFile') };
      const steps = s.workout.steps;
      const json = JSON.stringify(steps);
      const inline = utf8Len(json) <= INLINE_STEPS_MAX;
      block = {
        kind: 'workout',
        scale: s.workout.scale,
        targetType: s.workout.pace ? 'pace' : 'power',
        ...(inline ? { steps } : {}),
        workoutSha256: workoutStepsSha256(steps),
        medals,
        ...(s.minCompletedPct.trim() ? { minCompletedPct: Math.round(Number(s.minCompletedPct)) } : {}),
      };
      if (!inline) {
        assetBytes = new TextEncoder().encode(json);
        blob = { sha256: '0'.repeat(64), kind: 'workout' };
      }
    } else if (s.blockKind === 'quest') {
      if (s.questParts.length < 2) return { error: t('ch.studio.questNeedParts') };
      block = {
        kind: 'quest',
        mode: s.questMode,
        ...(s.questMode === 'all' && s.questSameRide ? { sameRide: true } : {}),
        ...(s.questMode === 'any' ? { minParts: Math.min(s.questParts.length, Math.max(1, Math.round(Number(s.questMinParts) || 1))) } : {}),
        parts: [...s.questParts],
        medalRule: s.questRule,
        ...(s.questRule === 'fixed' ? { fixedTier: s.questFixed } : {}),
      };
    } else {
      const minSess = s.minSessionMin.trim() ? Math.round(Number(s.minSessionMin) * 60) : undefined;
      block = {
        kind: 'totals',
        metric: s.metric,
        medals,
        ...(minSess !== undefined ? { minSessionS: minSess } : {}),
      };
    }

    const quest = s.blockKind === 'quest';
    /** @type {any} */
    const spec = {
      v: 2,
      gv: 2,
      ...(!quest && s.env !== 'any' ? { env: s.env } : {}),
      ...(!quest && window ? { window } : {}),
      ...(!quest && Object.keys(lim).length ? { limits: lim } : {}),
      block,
    };

    try {
      const checked = checkSpecV2(spec, blob);
      return { spec: checked, blob, assetBytes, error: '' };
    } catch {
      return { error: t('ch.studio.badMedals') };
    }
  }

  step3Problem() {
    const s = this._s;
    if (!s.title.trim()) return t('ch.build.needName');
    if ([...s.title.trim()].length > TITLE_MAX_CHARS) return t('ch.build.nameTooLong', { n: TITLE_MAX_CHARS });
    if (s.description.trim() && utf8Len(s.description.trim()) > DESCRIPTION_V2_MAX_BYTES) return t('ch.build.descTooLong');
    return this.buildSpec().error;
  }

  render() {
    const s = this._s;
    const steps = [t('ch.studio.step1'), t('ch.studio.step2'), t('ch.studio.step3'), t('ch.studio.step4')];
    const head = `<div class="cs-head">
        <h4 class="rm--h">${esc(t(s.editing ? 'ch.edit.title' : 'ch.studio.title'))}</h4>
        <ol class="ch-steps">${steps.map((label, idx) => `<li${idx + 1 === s.step ? ' aria-current="step"' : ''}>${esc(label)}</li>`).join('')}</ol>
      </div>
      ${s.error ? `<p class="rm--flash" role="alert">${esc(s.error)}</p>` : ''}`;

    if (s.step === 1) {
      this.innerHTML = `${head}
        <div class="ch-templates">
          <button type="button" class="ch-template" data-cs="pick-block" data-arg="totals">
            <b>${esc(t('ch.studio.block.totals'))}</b>
            <small>${esc(t('ch.studio.block.totalsNote'))}</small>
          </button>
          <button type="button" class="ch-template" data-cs="pick-block" data-arg="segment">
            <b>${esc(t('ch.studio.block.segment'))}</b>
            <small>${esc(t('ch.studio.block.segmentNote'))}</small>
          </button>
          <button type="button" class="ch-template" data-cs="pick-block" data-arg="best_effort">
            <b>${esc(t('ch.studio.block.best_effort'))}</b>
            <small>${esc(t('ch.studio.block.best_effortNote'))}</small>
          </button>
          <button type="button" class="ch-template" data-cs="pick-block" data-arg="workout">
            <b>${esc(t('ch.studio.block.workout'))}</b>
            <small>${esc(t('ch.studio.block.workoutNote'))}</small>
          </button>
          <button type="button" class="ch-template" data-cs="pick-block" data-arg="quest">
            <b>${esc(t('ch.studio.block.quest'))}</b>
            <small>${esc(t('ch.studio.block.questNote'))}</small>
          </button>
          <button type="button" class="ch-template" data-cs="classic">
            <b>${esc(t('ch.studio.block.classic'))}</b>
            <small>${esc(t('ch.studio.block.classicNote'))}</small>
          </button>
        </div>
        <div class="ch-actions">
          <button type="button" class="btn rm--btn rm--quiet btn--quiet" data-cs="close">${esc(t('ch.build.cancel'))}</button>
        </div>`;
      return;
    }

    if (s.step === 2) {
      this.innerHTML = `${head}${this.step2Html()}`;
      this.syncSegmentMap();
      return;
    }

    if (s.step === 3) {
      this.innerHTML = `${head}${this.step3Html()}`;
      return;
    }

    this.innerHTML = `${head}${this.step4Html()}`;
  }

  /** "Or crop one of my activities": the list, then two sliders along the chosen one. */
  cropHtml() {
    const s = this._s;
    if (s.cropList === null) {
      s.cropList = [];
      cropCandidates().then((list) => { s.cropList = list; if (s.step === 2 && s.blockKind === 'segment') this.render(); }).catch(() => {});
    }
    if (!s.cropList.length && !s.crop) return '';
    const c = s.crop;
    const total = c && c.track.length ? Math.floor(c.track[c.track.length - 1].d) : 0;
    const km = (/** @type {number} */ m) => t('ch.studio.cropAt', { km: (m / 1000).toFixed(2) });
    return `<label class="field">${esc(t('ch.studio.cropFrom'))}
        <select class="input" name="cropFrom">
          <option value="">${esc(t('ch.studio.cropPick'))}</option>
          ${s.cropList.map((a) => `<option value="${esc(a.id)}" ${c?.id === a.id ? 'selected' : ''}>${esc(`${a.day} · ${a.name} · ${a.km} km`)}</option>`).join('')}
        </select>
      </label>
      ${c && total < 50 ? `<p class="rm--note" role="status">${esc(t('ch.studio.cropNoGps'))}</p>` : ''}
      ${c && total >= 50 ? `<div class="cs-crop">
        <label class="field"><span>${esc(t('ch.studio.cropStart'))} <output data-cs-crop-out="from">${esc(km(c.from))}</output></span>
          <input type="range" name="cropStart" min="0" max="${total}" step="10" value="${Math.round(c.from)}">
        </label>
        <label class="field"><span>${esc(t('ch.studio.cropFinish'))} <output data-cs-crop-out="to">${esc(km(c.to))}</output></span>
          <input type="range" name="cropEnd" min="0" max="${total}" step="10" value="${Math.round(c.to)}">
        </label>
      </div>` : ''}`;
  }

  /** The segment on a map you can zoom (full screen), then its elevation profile and figures. */
  segmentPreviewHtml() {
    const s = this._s;
    if (!s.segment) return '';
    return `<div class="cs-segment-preview">
      <route-map class="cs-map"></route-map>
      <div data-cs-seg-figs>${this.segmentFiguresHtml()}</div>
      <label class="field cs-worm"><span>${esc(t('ch.studio.worm'))} <output data-cs-worm-out>${esc(t('ch.studio.wormM', { n: s.wormM }))}</output></span>
        <input type="range" name="wormM" min="${WORM_MIN_M}" max="${WORM_MAX_M}" step="1" value="${s.wormM}">
      </label>
      <small class="rm--note">${esc(t('ch.studio.wormNote'))}</small>
      <div data-cs-tries>${this.triesHtml()}</div>
    </div>`;
  }

  /** The elevation profile (with a crop: the whole activity, the stretch in colour) and the figures line. */
  segmentFiguresHtml() {
    const s = this._s;
    if (!s.segment) return '';
    const c = s.crop;
    const cut = c ? cropTrack(c.track, c.from, c.to) : null;
    const line = cut
      ? t('ch.studio.cropInfo', { km: (cut.lengthM / 1000).toFixed(2), climb: cut.climbM, time: cut.elapsedS === null ? '–' : formatElapsedS(cut.elapsedS) })
      : t('ch.studio.segmentSummary', { km: (s.segment.lengthM / 1000).toFixed(2), start: s.segment.startBearingDeg, finish: s.segment.finishBearingDeg });
    const profile = c ? elevationProfileSvg(c.track, { from: c.from, to: c.to, label: t('ch.studio.profile') })
      : s.uploadTrack ? elevationProfileSvg(s.uploadTrack, { label: t('ch.studio.profile') }) : '';
    return `${profile}<small class="rm--note">${esc(line)}</small>`;
  }

  /** Puts the segment (and, when cropping, the whole activity under it) on the map, in its worm; the ride being tested over it. */
  syncSegmentMap() {
    const s = this._s;
    const map = /** @type {any} */ (this.querySelector('route-map.cs-map'));
    if (!map || !s.segment) return;
    const c = s.crop;
    const line = c ? cropTrack(c.track, c.from, c.to).points : s.segment.points;
    map.setCourse?.(c ? thinned(c.track) : [], { muted: true });
    map.setTrack?.({ points: line });
    map.setWorm?.({ points: line, radiusM: s.wormM });
    // its heights, for the chart full screen (a crop's points carry their own)
    map.setProfile?.(c ? null : s.uploadTrack ? elevationSamples(s.uploadTrack) : /** @type {any} */ (s.segment).elevation ?? null);
    const shown = this._tries?.list?.[this._tries.shown ?? -1];
    if (shown) {
      const part = stretchNear(shown.samples, line);
      const out = outOfWorm(part, line, s.wormM);
      map.setRidden?.(part.map((p, i) => ({ lat: p.lat, lon: p.lon, out: out[i] })));
    } else map.setRidden?.(null);
  }

  /** The organiser's own rides here, each tried against the worm as it is now. */
  triesHtml() {
    const s = this._s;
    const tr = this._tries;
    if (!tr) return `<button type="button" class="btn rm--btn rm--quiet btn--quiet" data-cs="tries">${esc(t('ch.studio.triesBtn'))}</button>`;
    if (tr.loading) return `<p class="rm--note" role="status">${esc(t('ch.studio.triesLoading'))}</p>`;
    if (!tr.list.length) return `<p class="rm--note" role="status">${esc(t('ch.studio.triesNone'))}</p>`;
    const seg = s.segment ? { ...s.segment, corridorM: s.wormM, gateM: s.wormM } : null;
    const rows = tr.list.map((r, i) => {
      const m = seg ? matchSegment(seg, r.samples) : null;
      const said = !m ? '' : m.matched && m.best ? t('ch.studio.tryPass', { time: formatElapsedS(m.best.elapsedS), pct: m.best.coveragePct })
        : m.reason === 'missed-start' ? t('ch.studio.tryNoStart')
        : m.reason === 'off-course' && m.leftAtM !== null && m.leftAtM !== undefined ? t('ch.studio.tryLeft', { km: (m.leftAtM / 1000).toFixed(2), pct: m.coveragePct ?? 0 })
        : t('ch.studio.tryNoFinish');
      return `<li><button type="button" class="cs-try${m?.matched ? ' is-pass' : ' is-miss'}" data-cs="try" data-arg="${i}" aria-pressed="${tr.shown === i}">
        <span>${esc([r.day, r.name].filter(Boolean).join(' · '))}</span><b>${esc(said)}</b></button></li>`;
    }).join('');
    const passed = tr.list.filter((r) => seg && matchSegment(seg, r.samples).matched).length;
    return `<p class="rm--note" role="status">${esc(t('ch.studio.triesSum', { n: passed, of: tr.list.length }))}</p><ul class="cs-tries list-reset">${rows}</ul>`;
  }

  /** Finds the organiser's rides that pass here, once. */
  async loadTries() {
    const s = this._s;
    if (!s.segment) return;
    this._tries = { loading: true, list: [], shown: null };
    this.refreshTries();
    const line = s.crop ? cropTrack(s.crop.track, s.crop.from, s.crop.to).points : s.segment.points;
    const list = await segmentRides(line).catch(() => []);
    this._tries = { loading: false, list, shown: list.length ? 0 : null };
    this.refreshTries();
    this.syncSegmentMap();
  }

  /** The test's list, in place (the slider keeps its focus). */
  refreshTries() {
    const box = this.querySelector('[data-cs-tries]');
    if (box) box.innerHTML = this.triesHtml();
  }

  /** The cropped stretch as the segment; false when it is too short. */
  applyCrop() {
    const s = this._s;
    if (this._tries) this._tries = null;
    const c = s.crop;
    if (!c) return false;
    try {
      s.segment = segmentFromTrack(cropTrack(c.track, c.from, c.to).points);
      s.error = '';
    } catch (err) {
      s.segment = null;
      s.error = err instanceof Error ? err.message : String(err);
    }
    s.dryRun = null;
    return Boolean(s.segment);
  }

  step2Html() {
    const s = this._s;
    const isSeg = s.blockKind === 'segment';
    const kind = s.blockKind;
    const quest = kind === 'quest';
    const lowerMedals = isSeg || (kind === 'best_effort' && s.effortMetric === 'run_distance_s');
    const built = this.buildSpec();
    const editor = isSeg ? null : kind === 'best_effort' ? this.effortHtml() : kind === 'workout' ? this.workoutHtml() : quest ? this.questHtml() : null;
    return `<form class="rm--form ch-form cs-form" data-cs-form="step2">
      <fieldset class="rm--choices"><legend>${esc(t('ch.build.sport'))}</legend>
        ${(['cycling', 'running', 'multisport']).map((sp) => `
          <label class="rm--check" data-sport-only="${sp}"><input type="radio" name="sport" value="${sp}" ${s.sport === sp ? 'checked' : ''}> <span>${esc(t(`ch.sport.${sp}`))}</span></label>`).join('')}
      </fieldset>

      ${quest ? '' : `<label class="field">${esc(t('ch.studio.env'))}
        <select class="input" name="env">
          ${(['any', 'outdoor', 'indoor']).map((env) => `<option value="${env}" ${s.env === env ? 'selected' : ''}>${esc(t(`ch.studio.env.${env}`))}</option>`).join('')}
        </select>
      </label>`}

      ${isSeg ? `<div class="cs-segment-box">
        <label class="field">${esc(t('ch.studio.segmentFile'))}
          <input class="input" type="file" name="segmentFile" accept=".gpx,.tcx,.fit,application/gpx+xml,application/octet-stream">
        </label>
        ${this.cropHtml()}
        <div data-cs-seg-preview>${this.segmentPreviewHtml()}</div>
      </div>` : editor !== null ? editor : `<label class="field">${esc(t('ch.studio.metric'))}
        <select class="input" name="metric">
          ${TOTAL_METRICS.map((m) => `<option value="${m}" ${s.metric === m ? 'selected' : ''}>${esc(t(`ch.studio.metric.${m}`))}</option>`).join('')}
        </select>
      </label>
      <label class="field">${esc(t('ch.studio.minSessionMin'))}
        <input class="input" type="number" name="minSessionMin" min="1" max="1440" value="${esc(s.minSessionMin)}">
      </label>`}

      ${quest ? '' : `<fieldset class="cs-medals"><legend>${esc(t('ch.studio.medalsTitle'))}</legend>
        <p class="rm--note">${esc(t(lowerMedals ? 'ch.studio.medalsHintLower' : kind === 'workout' ? 'ch.studio.medalsHintWorkout' : 'ch.studio.medalsHintHigher'))}</p>
        <div class="cs-medal-grid">
          ${MEDALS.map((m) => `<label class="field"><span>${esc(t(`ch.tier.${m}`))}</span>
            <input class="input" name="medal_${m}" value="${esc(s.medalsInput[m])}" placeholder="${lowerMedals ? '12:30' : ''}">
          </label>`).join('')}
        </div>
      </fieldset>`}

      ${quest ? '' : `<label class="field">${esc(t('ch.studio.window'))}
        <select class="input" name="windowMode">
          ${(['none', 'dates', 'rolling']).map((wm) => `<option value="${wm}" ${s.windowMode === wm ? 'selected' : ''}>${esc(t(`ch.studio.window.${wm}`))}</option>`).join('')}
        </select>
      </label>
      ${s.windowMode === 'dates' ? `<div class="cs-two-col">
        <label class="field">${esc(t('ch.studio.windowFrom'))}<input class="input" type="date" name="windowFrom" value="${esc(s.windowFrom)}"></label>
        <label class="field">${esc(t('ch.studio.windowTo'))}<input class="input" type="date" name="windowTo" value="${esc(s.windowTo)}"></label>
      </div>` : s.windowMode === 'rolling' ? `<label class="field">${esc(t('ch.studio.windowDays'))}
        <input class="input" type="number" name="windowDays" min="1" max="365" value="${esc(s.windowDays)}">
      </label>` : ''}
      ${s.windowMode !== 'none' ? `<label class="rm--check"><input type="checkbox" name="countEarlier" ${s.countEarlier ? 'checked' : ''}>
        <span>${esc(t('ch.studio.countEarlier'))}</span></label>` : ''}

      <details class="ch-details"><summary>${esc(t('ch.studio.limitsTitle'))}</summary>
        <div class="cs-limits-grid">
          <label class="field">${esc(t('ch.studio.limitDuration'))}<input class="input" type="number" name="lim_minDurationMin" min="1" max="1440" value="${esc(s.limits.minDurationMin)}"></label>
          <label class="field">${esc(t('ch.studio.limitHrBpm'))}<input class="input" type="number" name="lim_maxAvgHrBpm" min="60" max="230" value="${esc(s.limits.maxAvgHrBpm)}"></label>
          <label class="field">${esc(t('ch.studio.limitHrPct'))}<input class="input" type="number" name="lim_maxAvgHrPctLthr" min="50" max="120" value="${esc(s.limits.maxAvgHrPctLthr)}"></label>
          <label class="field">${esc(t('ch.studio.limitDrift'))}<input class="input" type="number" step="0.5" name="lim_maxDriftPct" min="0" max="50" value="${esc(s.limits.maxDriftPct)}"></label>
          ${s.sport !== 'running' ? `<label class="field">${esc(t('ch.studio.limitWbal'))}<input class="input" type="number" name="lim_minWbalPct" min="0" max="100" value="${esc(s.limits.minWbalPct)}"></label>` : ''}
        </div>
      </details>`}

      ${this.paceGoal() ? `<p class="rm--note">${esc(t('ch.studio.paceNote'))}</p>` : ''}
      ${built.error ? `<p class="rm--note" role="status">${esc(built.error)}</p>` : ''}
      <div class="ch-actions">
        <button type="button" class="btn rm--btn rm--quiet btn--quiet" data-cs="back-1">${esc(t('ch.build.back'))}</button>
        <button type="submit" class="btn rm--btn" ${built.error ? 'disabled' : ''}>${esc(t('ch.studio.next'))}</button>
      </div>
    </form>`;
  }

  /** Whether the goal is a running best (treadmill and trail runs don't count). */
  paceGoal() {
    const s = this._s;
    return s.blockKind === 'best_effort' && RUN_EFFORTS.includes(s.effortMetric);
  }

  /** Metrics offered for the chosen sport. */
  effortMetrics() {
    const sp = this._s.sport;
    return sp === 'cycling' ? CYCLE_EFFORTS : sp === 'running' ? RUN_EFFORTS : [...CYCLE_EFFORTS, ...RUN_EFFORTS];
  }

  effortHtml() {
    const s = this._s;
    const dist = s.effortMetric === 'run_distance_s';
    return `<label class="field">${esc(t('ch.studio.metric'))}
        <select class="input" name="effortMetric">
          ${this.effortMetrics().map((m) => `<option value="${m}" ${s.effortMetric === m ? 'selected' : ''}>${esc(t(`ch.studio.effort.${m}`))}</option>`).join('')}
        </select>
      </label>
      <label class="field">${esc(t(dist ? 'ch.studio.effortKm' : 'ch.studio.effortMin'))}
        <input class="input" type="number" step="any" min="0" name="effortWindow" value="${esc(s.effortWindow)}">
      </label>`;
  }

  workoutHtml() {
    const s = this._s;
    return `<div class="cs-segment-box">
        <label class="field">${esc(t('ch.studio.workoutFile'))}
          <input class="input" type="file" name="workoutFile" accept=".zwo,.mrc,.erg,.txt">
        </label>
        ${s.workout ? `<div class="cs-segment-preview">
          ${renderWorkoutSvg(s.workout.steps, s.workout.name || t('ch.studio.block.workout'))}
          <small class="rm--note">${esc(t('ch.studio.workoutSummary', {
            n: s.workout.steps.length,
            min: Math.round(s.workout.steps.reduce((a, st) => a + st.d, 0) / 60),
          }))} · ${esc(t(s.workout.pace ? 'ch.studio.workoutPace' : s.workout.scale === 'personal' ? 'ch.studio.workoutPersonal' : 'ch.studio.workoutWatts'))}</small>
        </div>` : ''}
      </div>
      <label class="field">${esc(t('ch.studio.minCompleted'))}
        <input class="input" type="number" min="50" max="100" name="minCompletedPct" value="${esc(s.minCompletedPct)}">
      </label>`;
  }

  /** Challenges the organiser can put in a quest (kept here, not quests). */
  questCandidates() {
    try {
      return challengeStore.definitions().filter((c) => !(c.version === 2 && c.spec?.block.kind === 'quest'));
    } catch {
      return [];
    }
  }

  questHtml() {
    const s = this._s;
    const all = this.questCandidates();
    const byCoord = new Map(all.map((c) => [c.coordinate, c]));
    const chosen = s.questParts;
    const rest = all.filter((c) => !chosen.includes(c.coordinate));
    return `<label class="field">${esc(t('ch.studio.questMode'))}
        <select class="input" name="questMode">
          ${(['all', 'ordered', 'any']).map((m) => `<option value="${m}" ${s.questMode === m ? 'selected' : ''}>${esc(t(`ch.studio.questMode.${m}`))}</option>`).join('')}
        </select>
      </label>
      ${s.questMode === 'any' ? `<label class="field">${esc(t('ch.studio.questMinParts'))}
        <input class="input" type="number" min="1" max="12" name="questMinParts" value="${esc(s.questMinParts)}">
      </label>` : ''}
      ${s.questMode === 'all' ? `<label class="rm--check"><input type="checkbox" name="questSameRide" ${s.questSameRide ? 'checked' : ''}>
        <span>${esc(t('ch.studio.questSameRide'))}</span></label>` : ''}
      <fieldset class="rm--choices cs-quest"><legend>${esc(t('ch.studio.questParts'))}</legend>
        ${chosen.length ? `<ol class="cs-quest-list">${chosen.map((coord, i) => `<li>
          <span>${esc(byCoord.get(coord)?.rules.title ?? t('ch.build.untitled'))}</span>
          <span class="cs-quest-btns">
            <button type="button" class="btn rm--btn rm--quiet btn--quiet" data-cs="part-up" data-arg="${i}" ${i === 0 ? 'disabled' : ''} aria-label="${esc(t('ch.studio.questUp'))}">↑</button>
            <button type="button" class="btn rm--btn rm--quiet btn--quiet" data-cs="part-down" data-arg="${i}" ${i === chosen.length - 1 ? 'disabled' : ''} aria-label="${esc(t('ch.studio.questDown'))}">↓</button>
            <button type="button" class="btn rm--btn rm--quiet btn--quiet" data-cs="part-remove" data-arg="${i}">${esc(t('ch.studio.questRemove'))}</button>
          </span>
        </li>`).join('')}</ol>` : ''}
        ${rest.length ? `<label class="field">${esc(t('ch.studio.questAdd'))}
          <select class="input" name="questAdd">
            <option value="">${esc(t('ch.studio.questPick'))}</option>
            ${rest.map((c) => `<option value="${esc(c.coordinate)}">${esc(c.rules.title)}</option>`).join('')}
          </select>
        </label>` : chosen.length ? '' : `<p class="rm--note">${esc(t('ch.studio.questNone'))}</p>`}
      </fieldset>
      <label class="field">${esc(t('ch.studio.questRule'))}
        <select class="input" name="questRule">
          <option value="lowest" ${s.questRule === 'lowest' ? 'selected' : ''}>${esc(t('ch.studio.questRule.lowest'))}</option>
          ${MEDALS.map((m) => `<option value="fixed:${m}" ${s.questRule === 'fixed' && s.questFixed === m ? 'selected' : ''}>${esc(t('ch.studio.questRule.fixed', { medal: t(`ch.tier.${m}`) }))}</option>`).join('')}
        </select>
      </label>`;
  }

  dryRunHtml(spec) {
    const s = this._s;
    let status = '';
    if (s.dryRunning) {
      status = `<p class="rm--note">${esc(t('ch.studio.dryRunRunning'))}</p>`;
    } else if (s.dryRun) {
      const dr = s.dryRun;
      if (!dr.totalChecked) {
        status = `<p class="rm--note">${esc(t('ch.studio.dryRunEmpty'))}</p>`;
      } else if (dr.kind === 'quest') {
        status = `<p class="rm--note">${esc(dr.medal
          ? t('ch.studio.dryRunQuestPass', { medal: t(`ch.tier.${dr.medal}`) })
          : t('ch.studio.dryRunQuestMiss', { done: dr.done, of: dr.of }))}</p>`;
      } else if (dr.kind === 'totals') {
        const val = formatBlockValue('totals', spec?.block?.metric, dr.value);
        status = `<p class="rm--note">${esc(dr.passed && dr.medal
          ? t('ch.studio.dryRunTotalsPass', { medal: t(`ch.tier.${dr.medal}`), value: val, n: dr.qualifyingSessions })
          : t('ch.studio.dryRunTotalsMiss', { value: val, n: dr.qualifyingSessions }))}</p>`;
      } else {
        status = `<p class="rm--note">${esc(dr.bestHit
          ? t('ch.studio.dryRunRidePass', {
            medal: t(`ch.tier.${dr.bestHit.medal}`),
            day: dr.bestHit.day,
            value: formatBlockValue(spec?.block?.kind ?? 'segment', spec?.block?.metric, dr.bestHit.value),
            passed: dr.passedCount,
            total: dr.totalChecked,
          })
          : t('ch.studio.dryRunRideMiss', { total: dr.totalChecked }))}</p>`;
      }
    }
    return `<section class="cs-dryrun">
      <b>${esc(t('ch.studio.dryRunTitle'))}</b>
      ${status}
      <button type="button" class="btn rm--btn rm--quiet btn--quiet" data-cs="dry-run" ${s.dryRunning ? 'disabled' : ''}>${esc(t('ch.studio.dryRunBtn'))}</button>
    </section>`;
  }

  step3Html() {
    const s = this._s;
    const built = this.buildSpec();
    const spec = built.spec;
    const blockMedals = spec?.block && spec.block.kind !== 'quest' ? spec.block.medals : null;
    const rimTier = blockMedals?.gold !== undefined
      ? 'gold'
      : blockMedals?.silver !== undefined
        ? 'silver'
        : (spec?.block?.kind === 'quest' && spec.block.fixedTier) ? spec.block.fixedTier : 'bronze';
    const problem = this.step3Problem();
    return `<div class="ch-designer">
      <div class="ch-preview" data-cs-preview>
        ${emblemSvg({ tier: rimTier, emblem: s.emblem }, { size: 96, label: s.title })}
        <b>${esc(s.title.trim() || t('ch.build.untitled'))}</b>
        <small>${esc(v2GoalsText(spec))}</small>
        ${s.blockKind === 'segment' && s.segment ? renderSegmentSvg(s.segment.points, s.title) : ''}
        ${this.dryRunHtml(spec)}
      </div>
      <form class="rm--form ch-form" data-cs-form="step3">
        <label class="field">${esc(t('ch.build.name'))}
          <input class="input" name="title" maxlength="${TITLE_MAX_CHARS}" value="${esc(s.title)}" required>
        </label>
        <label class="field">${esc(t('ch.build.description'))}
          <textarea class="input" name="description" rows="2" maxlength="${DESCRIPTION_V2_MAX_BYTES}">${esc(s.description)}</textarea>
        </label>
        <fieldset class="rm--choices ch-shapes"><legend>${esc(t('ch.build.emblem'))}</legend>
          ${EMBLEMS.map((sh) => `<label class="ch-shape"><input type="radio" name="shape" value="${sh}" ${s.emblem.shape === sh ? 'checked' : ''} aria-label="${esc(t(`ch.shape.${sh}`))}">${emblemSvg({ tier: rimTier, emblem: { shape: sh, color: s.emblem.color } }, { size: 36 })}</label>`).join('')}
        </fieldset>
        <fieldset class="rm--choices ch-colors"><legend>${esc(t('ch.build.color'))}</legend>
          ${COLORS.map((c, i) => `<label class="ch-color" style="--c:${c}"><input type="radio" name="color" value="${c}" ${s.emblem.color === c ? 'checked' : ''} aria-label="${esc(t('ch.build.colorN', { n: i + 1 }))}"></label>`).join('')}
        </fieldset>
        ${problem ? `<p class="rm--note" role="status">${esc(problem)}</p>` : ''}
        <div class="ch-actions">
          <button type="button" class="btn rm--btn rm--quiet btn--quiet" data-cs="back-2">${esc(t('ch.build.back'))}</button>
          <button type="submit" class="btn rm--btn" ${problem ? 'disabled' : ''}>${esc(t('ch.studio.next'))}</button>
        </div>
      </form>
    </div>`;
  }

  step4Html() {
    const s = this._s;
    if (s.published?.state === 'asked') {
      return `<p class="rm--note" role="status">${esc(t('ch.studio.askedPhone'))}</p>
        <div class="ch-actions">
          <button type="button" class="btn rm--btn" data-cs="close">${esc(t('ch.build.done'))}</button>
        </div>`;
    }
    if (s.published?.state === 'edited') {
      return `<p class="rm--note" role="status">${esc(t('ch.edit.saved', { n: s.published.circles }))}</p>
        <div class="ch-actions">
          <button type="button" class="btn rm--btn" data-cs="close">${esc(t('ch.build.done'))}</button>
        </div>`;
    }
    if (s.editing) {
      return `<form class="rm--form ch-form" data-cs-form="step4">
        <p class="rm--note">${esc(t('ch.edit.note'))}</p>
        <div class="ch-actions">
          <button type="button" class="btn rm--btn rm--quiet btn--quiet" data-cs="back-3">${esc(t('ch.build.back'))}</button>
          <button type="submit" class="btn rm--btn">${esc(t('ch.edit.save'))}</button>
        </div>
      </form>`;
    }
    if (s.published) {
      const ch = s.published.challenge;
      const link = inviteLink(ch.event);
      const isPointer = link.startsWith(CHALLENGE_POINTER_LINK);
      return `<p class="rm--note">${esc(t('ch.build.published'))}</p>
        <p class="rm--note">${esc(t(isPointer ? 'ch.studio.qrPointer' : 'ch.studio.qrOffline'))}</p>
        <div class="ch-qr">
          <div class="ch-qr__code">${renderQrSvg(link, { moduleSize: 4, margin: 4, label: t('ch.qr.label', { name: ch.rules.title }) })}</div>
          <div class="ch-qr__actions">
            <b>${esc(ch.rules.title)}</b>
            <button type="button" class="btn rm--btn" data-cs="copy" data-arg="${esc(link)}">${esc(t('ch.qr.copy'))}</button>
            <button type="button" class="btn rm--btn rm--quiet btn--quiet" data-cs="print">${esc(t('ch.qr.print'))}</button>
            <button type="button" class="btn rm--btn rm--quiet btn--quiet" data-cs="save-qr">${esc(t('ch.qr.saveSvg'))}</button>
          </div>
        </div>
        <div class="ch-actions">
          <button type="button" class="btn rm--btn" data-cs="close">${esc(t('ch.build.done'))}</button>
        </div>`;
    }

    const me = daftBackend.identity.publicKey?.() ?? '';
    const postableCircles = this._phoneCircles ?? shareCircles.list()
      .filter((c) => c.status === 'active' && me && shareCircles.may(c.id, me, 'challenges'));
    const chosen = new Set(s.selectedCircles);

    return `<form class="rm--form ch-form" data-cs-form="step4">
      <fieldset class="rm--choices"><legend>${esc(t('ch.studio.circlesTitle'))}</legend>
        ${postableCircles.length ? postableCircles.map((c) => `
          <label class="rm--check">
            <input type="checkbox" name="circle" value="${esc(c.id)}" ${chosen.has(c.id) ? 'checked' : ''}>
            <span>${esc(c.name)}</span>
          </label>`).join('') : `<p class="rm--note">${esc(t('ch.studio.circlesNone'))}</p>`}
      </fieldset>
      ${postableCircles.length ? `<label class="field">${esc(t('ch.studio.circleNote'))}
        <textarea class="input" name="circleNote" rows="2" maxlength="1000">${esc(s.circleNote)}</textarea>
      </label>` : ''}
      <div class="ch-actions">
        <button type="button" class="btn rm--btn rm--quiet btn--quiet" data-cs="back-3">${esc(t('ch.build.back'))}</button>
        <button type="submit" class="btn rm--btn">${esc(t('ch.build.publish'))}</button>
      </div>
    </form>`;
  }

  /** @param {Event} e */
  onClick(e) {
    const btn = /** @type {HTMLElement | null} */ (/** @type {HTMLElement} */ (e.target).closest('[data-cs]'));
    if (!btn) return;
    const act = btn.dataset.cs;
    const arg = btn.dataset.arg ?? '';
    const s = this._s;
    switch (act) {
      case 'pick-block':
        s.blockKind = /** @type {any} */ (['segment', 'best_effort', 'workout', 'quest'].includes(arg) ? arg : 'totals');
        s.medalsInput = s.blockKind === 'segment'
          ? { bronze: '15:00', silver: '13:30', gold: '12:00' }
          : s.blockKind === 'best_effort' ? { bronze: '250', silver: '300', gold: '350' }
            : s.blockKind === 'workout' ? { bronze: '70', silver: '85', gold: '95' }
              : { bronze: '100', silver: '250', gold: '500' };
        if (s.blockKind === 'best_effort') { s.effortMetric = this.effortMetrics()[0]; s.effortWindow = '5'; }
        s.windowMode = s.blockKind === 'totals' ? 'dates' : 'none';
        s.dryRun = null;
        s.error = '';
        s.step = 2;
        this.render();
        return;
      case 'classic':
        this.dispatchEvent(new CustomEvent('studio:classic', { bubbles: true }));
        return;
      case 'close':
        this.dispatchEvent(new CustomEvent('studio:close', { bubbles: true }));
        return;
      case 'back-1': s.step = 1; s.error = ''; this.render(); return;
      case 'back-2': s.step = 2; s.error = ''; this.render(); return;
      case 'back-3': s.step = 3; s.error = ''; this.render(); return;
      case 'dry-run': this.runDryRun(); return;
      case 'tries': this.loadTries(); return;
      case 'try':
        if (this._tries) this._tries.shown = this._tries.shown === Number(arg) ? null : Number(arg);
        this.refreshTries();
        this.syncSegmentMap();
        return;
      case 'part-up':
      case 'part-down': {
        const i = Number(arg), j = act === 'part-up' ? i - 1 : i + 1;
        const list = [...s.questParts];
        if (j < 0 || j >= list.length) return;
        [list[i], list[j]] = [list[j], list[i]];
        s.questParts = list;
        s.dryRun = null;
        this.render();
        return;
      }
      case 'part-remove':
        s.questParts = s.questParts.filter((_, i) => i !== Number(arg));
        s.dryRun = null;
        this.render();
        return;
      case 'copy':
        navigator.clipboard?.writeText(arg).then(
          () => { s.error = t('ch.qr.copied'); this.render(); },
          () => { s.error = arg; this.render(); },
        );
        return;
      case 'print': {
        const qr = btn.closest('.ch-qr');
        printQrElement(qr, qr?.querySelector('b')?.textContent ?? '');
        return;
      }
      case 'save-qr': {
        const qr = btn.closest('.ch-qr');
        exportQrSvg(qr, qr?.querySelector('b')?.textContent ?? '');
        return;
      }
    }
  }

  async runDryRun() {
    const s = this._s;
    const built = this.buildSpec();
    if (built.error || !built.spec) { s.error = built.error; this.render(); return; }
    s.dryRunning = true;
    s.error = '';
    this.render();
    try {
      s.dryRun = await dryRunDraft({
        sport: s.sport,
        spec: built.spec,
        assets: s.blockKind === 'segment' && s.segment ? { segmentPoints: s.segment.points, segmentPolyline: s.segment.polyline }
          : s.blockKind === 'workout' && s.workout ? { workoutSteps: s.workout.steps } : {},
      });
    } catch (err) {
      s.error = err instanceof Error ? err.message : String(err);
    } finally {
      s.dryRunning = false;
      this.render();
    }
  }

  /** @param {Event} e */
  onInput(e) {
    const el = /** @type {HTMLInputElement} */ (e.target);
    const s = this._s;
    const name = el.name;
    if (!name) return;
    if (name === 'wormM') {
      // in place: the worm widens or narrows on the map, the test follows
      s.wormM = Math.max(WORM_MIN_M, Math.min(WORM_MAX_M, Math.round(Number(el.value) || WORM_DEFAULT_M)));
      s.dryRun = null;
      const out = this.querySelector('[data-cs-worm-out]');
      if (out) out.textContent = t('ch.studio.wormM', { n: s.wormM });
      this.refreshTries();
      this.syncSegmentMap();
      return;
    }
    if ((name === 'cropStart' || name === 'cropEnd') && s.crop) {
      // in place, so the slider keeps focus under the keyboard
      const v = Number(el.value);
      if (name === 'cropStart') { s.crop.from = v; if (s.crop.to < v + 50) s.crop.to = v + 50; }
      else { s.crop.to = v; if (s.crop.from > v - 50) s.crop.from = Math.max(0, v - 50); }
      this.applyCrop();
      const km = (/** @type {number} */ m) => t('ch.studio.cropAt', { km: (m / 1000).toFixed(2) });
      for (const k of /** @type {const} */ (['from', 'to'])) {
        const out = this.querySelector(`[data-cs-crop-out="${k}"]`);
        if (out) out.textContent = km(s.crop[k]);
        const other = /** @type {HTMLInputElement | null} */ (this.querySelector(`input[name="${k === 'from' ? 'cropStart' : 'cropEnd'}"]`));
        if (other && other !== el) other.value = String(Math.round(s.crop[k]));
      }
      // the map stays (no reload of its background); its track, the profile and figures follow
      const pv = this.querySelector('[data-cs-seg-preview]');
      const figs = this.querySelector('[data-cs-seg-figs]');
      if (figs && s.segment) figs.innerHTML = this.segmentFiguresHtml();
      else if (pv) pv.innerHTML = this.segmentPreviewHtml();
      this.syncSegmentMap();
    }
    if (name === 'title' || name === 'description' || name === 'circleNote' || name === 'minSessionMin' || name === 'windowFrom' || name === 'windowTo' || name === 'windowDays'
      || name === 'effortWindow' || name === 'minCompletedPct' || name === 'questMinParts') {
      s[name] = el.value;
    } else if (name.startsWith('medal_')) {
      const m = /** @type {'bronze' | 'silver' | 'gold'} */ (name.slice(6));
      s.medalsInput[m] = el.value;
    } else if (name.startsWith('lim_')) {
      const k = /** @type {keyof typeof s.limits} */ (name.slice(4));
      s.limits[k] = el.value;
    }
    if (s.step === 2) {
      const btn = /** @type {HTMLButtonElement | null} */ (this.querySelector('[data-cs-form="step2"] [type="submit"]'));
      if (btn) btn.disabled = Boolean(this.buildSpec().error);
    } else if (s.step === 3 && (name === 'title' || name === 'description')) {
      const btn = /** @type {HTMLButtonElement | null} */ (this.querySelector('[data-cs-form="step3"] [type="submit"]'));
      if (btn) btn.disabled = Boolean(this.step3Problem());
      const titleNode = this.querySelector('[data-cs-preview] > b');
      if (titleNode) titleNode.textContent = s.title.trim() || t('ch.build.untitled');
    }
  }

  /** @param {Event} e */
  async onChange(e) {
    const el = /** @type {HTMLInputElement} */ (e.target);
    const s = this._s;
    const name = el.name;
    if (name === 'cropFrom') {
      const id = el.value;
      s.crop = null;
      s.segment = null;
      s.uploadTrack = null;
      if (id) {
        const track = await activityTrack(id).catch(() => []);
        const total = track.length ? track[track.length - 1].d : 0;
        // a first stretch to move from: the first 2 km, or all of a shorter one
        s.crop = { id, track, from: 0, to: Math.min(total, 2000) };
        // the activity's name as a first title, unless the rider typed one of their own
        const names = new Set((s.cropList ?? []).map((x) => x.name.slice(0, TITLE_MAX_CHARS)));
        const a = s.cropList?.find((x) => x.id === id);
        if (total >= 50 && this.applyCrop() && a?.name && (!s.title.trim() || names.has(s.title))) s.title = a.name.slice(0, TITLE_MAX_CHARS);
      }
      this.render();
      return;
    }
    if (name === 'segmentFile' && el.files?.[0]) {
      s.crop = null;
      s.uploadTrack = null;
      try {
        const { points, name: trackName, track } = await readTrackFromFile(el.files[0]);
        s.segment = segmentFromTrack(points);
        s.uploadTrack = track;
        if (!s.title.trim() && trackName) s.title = trackName.slice(0, TITLE_MAX_CHARS);
        s.error = '';
      } catch (err) {
        s.segment = null;
        s.error = err instanceof Error ? err.message : String(err);
      }
      this.render();
      return;
    }
    if (name === 'workoutFile' && el.files?.[0]) {
      const file = el.files[0];
      try {
        const parsed = zwo.readToInterval(toZwo(await file.text(), file.name));
        const pace = s.sport === 'running';
        const { steps, scale } = stepsFromWorkout(parsed, { pace });
        const name = String(parsed?.meta?.name ?? '').trim() || file.name.replace(/\.[^.]+$/, '');
        s.workout = { steps, scale, name, pace };
        if (!s.title.trim() && name) s.title = name.slice(0, TITLE_MAX_CHARS);
        s.error = '';
      } catch (err) {
        s.workout = null;
        s.error = err instanceof Error && err.message ? err.message : t('ch.studio.workoutNoPower');
      }
      s.dryRun = null;
      this.render();
      return;
    }
    if (name === 'effortMetric') {
      s.effortMetric = el.value;
      s.effortWindow = '5';
      s.medalsInput = el.value === 'run_distance_s' ? { bronze: '25:00', silver: '22:30', gold: '20:00' }
        : el.value === 'power_wkg' ? { bronze: '3', silver: '3.5', gold: '4' }
          : el.value === 'power_w' ? { bronze: '250', silver: '300', gold: '350' }
            : { bronze: '100', silver: '105', gold: '110' };
      s.dryRun = null; this.render(); return;
    }
    if (name === 'questMode') { s.questMode = /** @type {any} */ (el.value); s.dryRun = null; this.render(); return; }
    if (name === 'questSameRide') { s.questSameRide = el.checked; s.dryRun = null; this.render(); return; }
    if (name === 'questRule') {
      const [rule, tier] = el.value.split(':');
      s.questRule = rule === 'fixed' ? 'fixed' : 'lowest';
      if (tier) s.questFixed = tier;
      this.render(); return;
    }
    if (name === 'questAdd' && el.value) {
      if (s.questParts.length < 12 && !s.questParts.includes(el.value)) s.questParts = [...s.questParts, el.value];
      s.dryRun = null; this.render(); return;
    }
    if (name === 'sport') {
      s.sport = /** @type {any} */ (el.value);
      if (s.workout && s.workout.pace !== (s.sport === 'running')) s.workout = null;   // a power file is no run, and back
      if (s.blockKind === 'best_effort' && !this.effortMetrics().includes(s.effortMetric)) {
        s.effortMetric = this.effortMetrics()[0];
        s.medalsInput = s.effortMetric === 'run_distance_s' ? { bronze: '25:00', silver: '22:30', gold: '20:00' } : { bronze: '250', silver: '300', gold: '350' };
      }
      s.dryRun = null; this.render(); return;
    }
    if (name === 'env') { s.env = /** @type {any} */ (el.value); s.dryRun = null; this.render(); return; }
    if (name === 'metric') { s.metric = el.value; s.dryRun = null; this.render(); return; }
    if (name === 'windowMode') { s.windowMode = /** @type {any} */ (el.value); s.dryRun = null; this.render(); return; }
    if (name === 'countEarlier') { s.countEarlier = el.checked; s.dryRun = null; this.render(); return; }
    if (name === 'shape') { s.emblem = { ...s.emblem, shape: el.value }; this.render(); return; }
    if (name === 'color') { s.emblem = { ...s.emblem, color: el.value }; this.render(); return; }
    if (name === 'circle') {
      const set = new Set(s.selectedCircles);
      if (el.checked) set.add(el.value); else set.delete(el.value);
      s.selectedCircles = [...set];
    }
  }

  /** @param {Event} e */
  async onSubmit(e) {
    const form = /** @type {HTMLFormElement} */ (e.target);
    e.preventDefault();
    const s = this._s;
    const which = form.dataset.csForm;
    if (which === 'step2') {
      const built = this.buildSpec();
      if (built.error) { s.error = built.error; this.render(); return; }
      s.error = '';
      s.step = 3;
      this.render();
      this.runDryRun();
      return;
    }
    if (which === 'step3') {
      const problem = this.step3Problem();
      if (problem) { s.error = problem; this.render(); return; }
      s.error = '';
      s.step = 4;
      this.render();
      return;
    }
    if (which === 'step4') {
      const built = this.buildSpec();
      if (built.error || !built.spec) { s.error = built.error; this.render(); return; }
      try {
        s.error = '';
        const input = {
          id: s.id,
          title: s.title.trim(),
          ...(s.description.trim() ? { description: s.description.trim() } : {}),
          sport: s.sport,
          emblem: s.emblem,
          spec: built.spec,
        };
        if (s.editing) {
          s.published = await editStudioChallenge(input, { assetBytes: built.assetBytes ?? null });
          this.render();
          return;
        }
        s.published = await publishStudioChallenge(
          input,
          {
            assetBytes: built.assetBytes ?? null,
            circles: s.selectedCircles,
            noteText: s.circleNote.trim(),
          },
        );
      } catch (err) {
        s.error = err instanceof Error ? err.message : String(err);
      }
      this.render();
    }
  }
}

if (!customElements.get('challenge-studio')) customElements.define('challenge-studio', ChallengeStudio);

export { ChallengeStudio, stateFromChallenge, outOfWorm, renderSegmentSvg, renderWorkoutSvg, stepsFromWorkout, v2GoalsText, formatBlockValue, formatElapsedS, parseElapsedInput };
