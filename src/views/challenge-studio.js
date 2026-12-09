// @ts-check
//
// <challenge-studio>: 4-step Challenge Studio (Slice 1: Period Totals, GPS
// Segment with offline SVG track preview, per-ride limits, Bronze/Silver/Gold
// thresholds, "Test on your rides" dry-run calibration, multi-circle publish
// and dual offline/pointer Invite QR).
//
// Zero jargon on primary screens, zero external map tile requests, zero emojis,
// clean at 412 px mobile and desktop split-pane.

import {
  CHALLENGE_POINTER_LINK,
  DESCRIPTION_V2_MAX_BYTES,
  EMBLEMS,
  TITLE_MAX_CHARS,
  TOTAL_METRICS,
  checkSpecV2,
  inviteLink,
} from '../daft-protocol/challenges.js';
import { shareCircles, daftBackend } from '../daft-backend/index.js';
import { newChallengeId } from '../daft-backend/challenges.js';
import { renderQrSvg } from '../daft-backend/qr-code.js';
import { segmentFromTrack } from '../daft-backend/segment-matcher.js';
import { localCourse } from '../fit/local-course.js';
import { readRide } from '../training/fit-records.js';
import { today, addDays } from '../training/dates.js';
import { routeFile } from '../workouts/route-file.js';
import { t, onLocaleChange } from '../i18n/index.js';
import { emblemSvg } from './emblem.js';
import { dryRunDraft, publishStudioChallenge } from './challenge-actions.js';

/** @param {unknown} s */
const esc = (s) => String(s ?? '').replace(/[&<>"']/g, (c) => /** @type {Record<string, string>} */ ({
  '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;',
})[c] ?? c);

const utf8Len = (/** @type {string} */ s) => new TextEncoder().encode(s).length;
const COLORS = ['#d4a017', '#e4572e', '#2e86de', '#27ae60', '#8e44ad', '#ecf0f1'];
const MEDALS = /** @type {const} */ (['bronze', 'silver', 'gold']);
const SEMICIRCLE_TO_DEG = 180 / 2147483648;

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

/**
 * Pure offline SVG preview of a segment track (no map tiles, zero network calls).
 * @param {ReadonlyArray<{lat: number, lon: number}>} points
 * @param {string} [label]
 */
function renderSegmentSvg(points, label = '') {
  if (!points || points.length < 2) return '';
  const midLat = points[Math.floor(points.length / 2)].lat;
  const cos0 = Math.cos((midLat * Math.PI) / 180);
  const xy = points.map((p) => ({ x: p.lon * cos0, y: -p.lat }));
  let minX = Infinity, maxX = -Infinity, minY = Infinity, maxY = -Infinity;
  for (const p of xy) {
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
  const start = mapped[0];
  const finish = mapped[mapped.length - 1];
  const midIdx = Math.floor(mapped.length / 2);
  const mA = mapped[Math.max(0, midIdx - 1)], mB = mapped[Math.min(mapped.length - 1, midIdx + 1)];
  const ang = (Math.atan2(mB.y - mA.y, mB.x - mA.x) * 180) / Math.PI;
  const midPt = mapped[midIdx];
  const aria = label ? `role="img" aria-label="${esc(label)}"` : 'aria-hidden="true"';

  return `<svg class="cs-seg-svg" viewBox="0 0 ${W} ${H}" width="${W}" height="${H}" ${aria}>
    <rect x="0.5" y="0.5" width="${W - 1}" height="${H - 1}" rx="8" fill="var(--surface-2, #1b1f24)" stroke="var(--line, #2d333b)"/>
    <path d="${d}" fill="none" stroke="var(--accent, #2e86de)" stroke-width="3" stroke-linecap="round" stroke-linejoin="round"/>
    <g transform="translate(${midPt.x} ${midPt.y}) rotate(${ang.toFixed(1)})">
      <path d="M-4 -4 L4 0 L-4 4" fill="none" stroke="var(--text, #fff)" stroke-width="2" stroke-linecap="round"/>
    </g>
    <circle cx="${start.x}" cy="${start.y}" r="5" fill="#27ae60" stroke="#fff" stroke-width="1.5"/>
    <rect x="${finish.x - 4.5}" y="${finish.y - 4.5}" width="9" height="9" rx="1.5" fill="#e4572e" stroke="#fff" stroke-width="1.5"/>
  </svg>`;
}

/**
 * Extracts [{lat, lon}] from a .gpx, .tcx, or .fit File / Blob.
 * @param {File} file
 */
async function readTrackFromFile(file) {
  const name = String(file?.name ?? '');
  if (/\.fit$/i.test(name)) {
    const buf = await file.arrayBuffer();
    const view = new DataView(buf);
    const ride = readRide(view);
    const ridePts = (ride.samples ?? [])
      .filter((s) => Number.isFinite(s?.lat) && Number.isFinite(s?.lon) && !(s.lat === 0 && s.lon === 0))
      .map((s) => ({ lat: /** @type {number} */ (s.lat), lon: /** @type {number} */ (s.lon) }));
    if (ridePts.length >= 2) return { points: ridePts, name: name.replace(/\.fit$/i, '') };
    const course = localCourse.decode(view, name);
    const toDeg = (/** @type {any} */ x) => (typeof x === 'number' && Number.isFinite(x) ? (Math.abs(x) <= 180 ? x : x * SEMICIRCLE_TO_DEG) : null);
    const coursePts = (course.points ?? [])
      .map((p) => ({ lat: toDeg(p.position_lat), lon: toDeg(p.position_long) }))
      .filter((p) => p.lat !== null && p.lon !== null && !(p.lat === 0 && p.lon === 0));
    return { points: /** @type {Array<{lat: number, lon: number}>} */ (coursePts), name: course.meta?.name ?? name };
  }
  const text = await file.text();
  const course = routeFile.parse(text, name);
  const toDeg = (/** @type {any} */ x) => (typeof x === 'number' && Number.isFinite(x) ? (Math.abs(x) <= 180 ? x : x * SEMICIRCLE_TO_DEG) : null);
  const pts = (course.points ?? [])
    .map((p) => ({ lat: toDeg(p.position_lat), lon: toDeg(p.position_long) }))
    .filter((p) => p.lat !== null && p.lon !== null && !(p.lat === 0 && p.lon === 0));
  return { points: /** @type {Array<{lat: number, lon: number}>} */ (pts), name: course.meta?.name ?? name };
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
    blockKind: /** @type {'totals' | 'segment'} */ ('totals'),
    id: newChallengeId(),
    title: '',
    description: '',
    sport: /** @type {'cycling' | 'running' | 'multisport'} */ ('cycling'),
    env: /** @type {'any' | 'indoor' | 'outdoor'} */ ('any'),
    emblem: { shape: /** @type {any} */ ('hexagon'), color: COLORS[0] },
    metric: /** @type {any} */ ('distance_m'),
    medalsInput: { bronze: '100', silver: '250', gold: '500' },
    minSessionMin: '',
    windowMode: /** @type {'none' | 'dates' | 'rolling'} */ ('dates'),
    windowFrom: from,
    windowTo: to,
    windowDays: '28',
    countEarlier: false,
    limits: { minDurationMin: '', maxAvgHrBpm: '', maxAvgHrPctLthr: '', maxDriftPct: '', minWbalPct: '' },
    /** @type {ReturnType<typeof segmentFromTrack> | null} */
    segment: null,
    /** @type {any} */
    dryRun: null,
    dryRunning: false,
    /** @type {string[]} */
    selectedCircles: [],
    circleNote: '',
    /** @type {any} */
    published: null,
    error: '',
  };
}

class ChallengeStudio extends HTMLElement {
  connectedCallback() {
    this.abort = new AbortController();
    const signal = { signal: this.abort.signal };
    this._s = defaultStudioState();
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

  /** Converts UI inputs into raw protocol medal numbers. */
  parsedMedals() {
    const s = this._s;
    /** @type {Record<string, number>} */
    const out = {};
    for (const k of MEDALS) {
      const raw = String(s.medalsInput[k] ?? '').trim();
      if (!raw) continue;
      if (s.blockKind === 'segment') {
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
        gateM: s.segment.gateM,
        corridorM: s.segment.corridorM,
        minCoveragePct: s.segment.minCoveragePct,
        medals,
      };
      if (!s.segment.inline && s.segment.assetBytes) {
        assetBytes = s.segment.assetBytes;
        // placeholder valid 64-hex for dry-run checkSpecV2; createV2 replaces with exact sha256(assetBytes)
        blob = { sha256: '0'.repeat(64), kind: 'segment' };
      }
    } else {
      const minSess = s.minSessionMin.trim() ? Math.round(Number(s.minSessionMin) * 60) : undefined;
      block = {
        kind: 'totals',
        metric: s.metric,
        medals,
        ...(minSess !== undefined ? { minSessionS: minSess } : {}),
      };
    }

    /** @type {any} */
    const spec = {
      v: 2,
      gv: 2,
      ...(s.env !== 'any' ? { env: s.env } : {}),
      ...(window ? { window } : {}),
      ...(Object.keys(lim).length ? { limits: lim } : {}),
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
        <h4 class="rm--h">${esc(t('ch.studio.title'))}</h4>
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
      return;
    }

    if (s.step === 3) {
      this.innerHTML = `${head}${this.step3Html()}`;
      return;
    }

    this.innerHTML = `${head}${this.step4Html()}`;
  }

  step2Html() {
    const s = this._s;
    const isSeg = s.blockKind === 'segment';
    const built = this.buildSpec();
    return `<form class="rm--form ch-form cs-form" data-cs-form="step2">
      <fieldset class="rm--choices"><legend>${esc(t('ch.build.sport'))}</legend>
        ${(['cycling', 'running', 'multisport']).map((sp) => `
          <label class="rm--check"><input type="radio" name="sport" value="${sp}" ${s.sport === sp ? 'checked' : ''}> <span>${esc(t(`ch.sport.${sp}`))}</span></label>`).join('')}
      </fieldset>

      <label class="field">${esc(t('ch.studio.env'))}
        <select class="input" name="env">
          ${(['any', 'outdoor', 'indoor']).map((env) => `<option value="${env}" ${s.env === env ? 'selected' : ''}>${esc(t(`ch.studio.env.${env}`))}</option>`).join('')}
        </select>
      </label>

      ${isSeg ? `<div class="cs-segment-box">
        <label class="field">${esc(t('ch.studio.segmentFile'))}
          <input class="input" type="file" name="segmentFile" accept=".gpx,.tcx,.fit,application/gpx+xml,application/octet-stream">
        </label>
        ${s.segment ? `<div class="cs-segment-preview">
          ${renderSegmentSvg(s.segment.points, s.title || t('ch.studio.block.segment'))}
          <small class="rm--note">${esc(t('ch.studio.segmentSummary', {
            km: (s.segment.lengthM / 1000).toFixed(2),
            start: s.segment.startBearingDeg,
            finish: s.segment.finishBearingDeg,
          }))}</small>
        </div>` : ''}
      </div>` : `<label class="field">${esc(t('ch.studio.metric'))}
        <select class="input" name="metric">
          ${TOTAL_METRICS.map((m) => `<option value="${m}" ${s.metric === m ? 'selected' : ''}>${esc(t(`ch.studio.metric.${m}`))}</option>`).join('')}
        </select>
      </label>
      <label class="field">${esc(t('ch.studio.minSessionMin'))}
        <input class="input" type="number" name="minSessionMin" min="1" max="1440" value="${esc(s.minSessionMin)}">
      </label>`}

      <fieldset class="cs-medals"><legend>${esc(t('ch.studio.medalsTitle'))}</legend>
        <p class="rm--note">${esc(t(isSeg ? 'ch.studio.medalsHintLower' : 'ch.studio.medalsHintHigher'))}</p>
        <div class="cs-medal-grid">
          ${MEDALS.map((m) => `<label class="field"><span>${esc(t(`ch.tier.${m}`))}</span>
            <input class="input" name="medal_${m}" value="${esc(s.medalsInput[m])}" placeholder="${isSeg ? '12:30' : ''}">
          </label>`).join('')}
        </div>
      </fieldset>

      <label class="field">${esc(t('ch.studio.window'))}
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
      </details>

      ${built.error ? `<p class="rm--note" role="status">${esc(built.error)}</p>` : ''}
      <div class="ch-actions">
        <button type="button" class="btn rm--btn rm--quiet btn--quiet" data-cs="back-1">${esc(t('ch.build.back'))}</button>
        <button type="submit" class="btn rm--btn" ${built.error ? 'disabled' : ''}>${esc(t('ch.studio.next'))}</button>
      </div>
    </form>`;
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
          </div>
        </div>
        <div class="ch-actions">
          <button type="button" class="btn rm--btn" data-cs="close">${esc(t('ch.build.done'))}</button>
        </div>`;
    }

    const me = daftBackend.identity.publicKey?.() ?? '';
    const postableCircles = shareCircles.list()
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
        s.blockKind = arg === 'segment' ? 'segment' : 'totals';
        s.medalsInput = s.blockKind === 'segment'
          ? { bronze: '15:00', silver: '13:30', gold: '12:00' }
          : { bronze: '100', silver: '250', gold: '500' };
        s.windowMode = s.blockKind === 'segment' ? 'none' : 'dates';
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
      case 'copy':
        navigator.clipboard?.writeText(arg).then(
          () => { s.error = t('ch.qr.copied'); this.render(); },
          () => { s.error = arg; this.render(); },
        );
        return;
      case 'print': {
        const qr = btn.closest('.ch-qr');
        const w = window.open('', '_blank', 'noopener=no');
        if (!qr || !w) return;
        w.document.write(`<!doctype html><title>${esc(t('ch.qr.print'))}</title><body style="margin:0;display:grid;place-items:center;min-height:100vh;font:600 20px system-ui">${qr.querySelector('.ch-qr__code')?.innerHTML ?? ''}<p>${esc(qr.querySelector('b')?.textContent ?? '')}</p></body>`);
        w.document.close();
        w.print();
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
        assets: s.segment ? { segmentPoints: s.segment.points, segmentPolyline: s.segment.polyline } : {},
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
    if (name === 'title' || name === 'description' || name === 'circleNote' || name === 'minSessionMin' || name === 'windowFrom' || name === 'windowTo' || name === 'windowDays') {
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
    if (name === 'segmentFile' && el.files?.[0]) {
      try {
        const { points, name: trackName } = await readTrackFromFile(el.files[0]);
        s.segment = segmentFromTrack(points);
        if (!s.title.trim() && trackName) s.title = trackName.slice(0, TITLE_MAX_CHARS);
        s.error = '';
      } catch (err) {
        s.segment = null;
        s.error = err instanceof Error ? err.message : String(err);
      }
      this.render();
      return;
    }
    if (name === 'sport') { s.sport = /** @type {any} */ (el.value); s.dryRun = null; this.render(); return; }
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
        s.published = await publishStudioChallenge(
          {
            id: s.id,
            title: s.title.trim(),
            ...(s.description.trim() ? { description: s.description.trim() } : {}),
            sport: s.sport,
            emblem: s.emblem,
            spec: built.spec,
          },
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

export { ChallengeStudio, renderSegmentSvg, v2GoalsText, formatBlockValue, formatElapsedS, parseElapsedInput };
