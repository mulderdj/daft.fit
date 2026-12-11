// @ts-check
//
// <challenge-details data-event="…signed challenge…" [data-by="organiser"]>:
// what a challenge is about, for anyone who sees it — the goal and medals,
// when and where it counts, the limits on each ride, a segment on a map with
// its elevation profile, a workout's steps, a quest's stages. Reads only the
// signed definition (and files kept on this device); never publishes.

import { t } from '../i18n/index.js';
import { parseChallenge, decodePolyline } from '../daft-protocol/challenges.js';
import { sha256 } from '@noble/hashes/sha2.js';
import { bytesToHex } from '@noble/hashes/utils.js';
import { challenges as challengeStore, shareCircles } from '../daft-backend/index.js';
import { v2GoalsText, formatBlockValue, renderWorkoutSvg } from './challenge-studio.js';
import { elevationProfileSvg } from './charts/elevation-profile.js';
import './charts/route-map.js';

/** @param {unknown} s */
const esc = (s) => String(s ?? '').replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' })[c] ?? c);
const MEDALS = /** @type {const} */ (['bronze', 'silver', 'gold']);

/** Climb over the segment's profile, with a little hysteresis. @param {number[]} e */
function climbOf(e) {
  let climb = 0, base = e[0];
  for (const m of e) {
    if (base - m >= 3) base = m;
    else if (m - base >= 3) { climb += m - base; base = m; }
  }
  return Math.round(climb);
}

/**
 * The rows of a challenge's details, as HTML (the map is filled in after).
 * @param {any} c a parsed challenge
 * @param {{by?: string, steps?: any[] | null, stageTitle?: (coordinate: string) => string | null}} [extra]
 */
function detailsHtml(c, { by = '', steps = null, stageTitle = () => null } = {}) {
  /** @type {Array<[string, string]>} */
  const rows = [];
  const spec = c.spec;
  const b = spec?.block;
  rows.push([t('ch.det.goal'), spec ? v2GoalsText(spec) : '']);
  if (b && b.medals) {
    const metric = b.kind === 'totals' || b.kind === 'best_effort' ? b.metric : undefined;
    const m = MEDALS.filter((k) => b.medals[k] !== undefined).map((k) => `${t(`ch.tier.${k}`)} ${formatBlockValue(b.kind, metric, b.medals[k])}`);
    if (m.length) rows.push([t('ch.det.medals'), m.join(' · ')]);
  } else if (!spec) {
    rows.push([t('ch.det.medals'), t(`ch.tier.${c.rules.tier}`)]);
  }
  const w = spec?.window;
  rows.push([t('ch.det.when'), !w ? t('ch.det.open')
    : w.kind === 'dates' ? t('ch.det.dates', { from: w.from, to: w.to })
    : t('ch.det.rolling', { n: w.days })]);
  rows.push([t('ch.det.where'), `${t(`ch.sport.${c.rules.sport}`)}${spec?.env && spec.env !== 'any' ? ` · ${t(`ch.studio.env.${spec.env}`)}` : ''}`]);
  const lim = spec?.limits ?? {};
  const l = [];
  if (lim.minDurationS) l.push(`${t('ch.studio.limitDuration')}: ${Math.round(lim.minDurationS / 60)}`);
  if (lim.maxAvgHrBpm) l.push(`${t('ch.studio.limitHrBpm')}: ${lim.maxAvgHrBpm}`);
  if (lim.maxAvgHrPctLthr) l.push(`${t('ch.studio.limitHrPct')}: ${lim.maxAvgHrPctLthr}`);
  if (lim.maxDriftTenths !== undefined) l.push(`${t('ch.studio.limitDrift')}: ${(lim.maxDriftTenths / 10).toLocaleString()}`);
  if (lim.minWbalPct) l.push(`${t('ch.studio.limitWbal')}: ${lim.minWbalPct}`);
  if (l.length) rows.push([t('ch.det.limits'), l.join(' · ')]);
  if (b?.kind === 'segment' && Array.isArray(b.elevation)) rows.push([t('ch.det.climb'), t('ch.det.climbM', { m: climbOf(b.elevation) })]);
  if (by) rows.push([t('ch.det.by'), by]);

  let visual = '';
  if (b?.kind === 'segment') {
    const e = Array.isArray(b.elevation) ? b.elevation : null;
    const profile = e ? elevationProfileSvg(e.map((alt, i) => ({ d: (b.lengthM * i) / (e.length - 1), alt })), { label: t('ch.studio.profile') }) : '';
    visual = `<route-map class="cs-map" data-det-map></route-map>${profile}`;
  } else if (b?.kind === 'workout' && steps?.length) {
    visual = renderWorkoutSvg(steps, t('ch.det.steps'));
  } else if (b?.kind === 'quest') {
    visual = `<ol class="ch-stages">${b.parts.map((/** @type {string} */ p) => `<li><span>${esc(stageTitle(p) ?? t('ch.unknownChallenge'))}</span></li>`).join('')}</ol>`;
  }
  return `${c.rules.description ? `<p class="ch-det-desc">${esc(c.rules.description)}</p>` : ''}
    ${visual}
    <dl class="ch-det">${rows.filter(([, v]) => v).map(([k, v]) => `<dt>${esc(k)}</dt><dd>${esc(v)}</dd>`).join('')}</dl>`;
}

class ChallengeDetails extends HTMLElement {
  connectedCallback() { this.load(); }

  async load() {
    /** @type {any} */
    let c = null;
    try { c = parseChallenge(JSON.parse(this.dataset.event ?? 'null')); } catch { c = null; }
    if (!c) { this.innerHTML = ''; return; }
    const assets = await challengeStore.assetsOf?.(c).catch(() => null) ?? null;
    const steps = c.spec?.block?.kind === 'workout' ? (c.spec.block.steps ?? assets?.workoutSteps ?? null) : null;
    this.innerHTML = detailsHtml(c, {
      by: this.dataset.by ?? '',
      steps,
      stageTitle: (p) => challengeStore.definition?.(p)?.rules.title ?? null,
    });
    const map = /** @type {any} */ (this.querySelector('[data-det-map]'));
    const line = c.spec?.block?.polyline ?? assets?.segmentPolyline ?? (map ? await this.circleLine(c) : null);
    if (map && line) {
      try {
        const points = decodePolyline(line);
        map.setTrack?.({ points });
        // the worm a pass must stay in
        if (c.spec?.block?.corridorM) map.setWorm?.({ points, radiusM: c.spec.block.corridorM });
        map.setProfile?.(c.spec?.block?.elevation ?? null);
      } catch { map.remove(); }
    } else map?.remove();
  }

  /**
   * A segment's line from the circle post's encrypted file (data-asset), for looking
   * before joining: read, checked against the signed definition, not kept.
   * @param {any} c @returns {Promise<string | null>}
   */
  async circleLine(c) {
    try {
      const a = JSON.parse(this.dataset.asset ?? 'null');
      if (!a?.sha256 || !a.key || c.blob?.kind !== 'segment') return null;
      const bytes = await shareCircles.fetchFile({ sha256: a.sha256, key: a.key });
      return bytesToHex(sha256(bytes)) === c.blob.sha256 ? new TextDecoder().decode(bytes) : null;
    } catch { return null; }
  }
}

if (!customElements.get('challenge-details')) customElements.define('challenge-details', ChallengeDetails);

export { detailsHtml, climbOf };
