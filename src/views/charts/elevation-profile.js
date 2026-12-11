// @ts-check
//
// An elevation profile as an inline SVG string: the whole activity's altitude
// over distance, muted, with a chosen stretch over it in the accent colour.
// Pure and offline; used by the Challenge Studio and a challenge's details.

import { t } from '../../i18n/index.js';

/** @param {string} s */
const esc = (s) => String(s).replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' })[c] ?? c);

/**
 * @param {ReadonlyArray<{d: number, alt: number | null}>} track distance along (m) and altitude (m)
 * @param {{from?: number, to?: number, label?: string}} [opts] the stretch to show, in m along the track
 * @returns {string} '' when the track has no altitude
 */
function elevationProfileSvg(track, { from = null, to = null, label = '' } = {}) {
  const pts = track.filter((p) => Number.isFinite(p.alt));
  if (pts.length < 2) return '';
  const step = Math.max(1, Math.ceil(pts.length / 400));
  const thin = pts.filter((_, i) => i % step === 0 || i === pts.length - 1);
  const W = 320, H = 96, L = 34, R = 6, T = 8, B = 18;
  const d0 = thin[0].d, d1 = thin[thin.length - 1].d;
  let lo = Infinity, hi = -Infinity;
  for (const p of thin) { lo = Math.min(lo, /** @type {number} */ (p.alt)); hi = Math.max(hi, /** @type {number} */ (p.alt)); }
  if (hi - lo < 20) { const mid = (hi + lo) / 2; lo = mid - 10; hi = mid + 10; }
  const x = (/** @type {number} */ d) => Math.round((L + ((d - d0) / Math.max(1, d1 - d0)) * (W - L - R)) * 10) / 10;
  const y = (/** @type {number} */ a) => Math.round((T + (1 - (a - lo) / (hi - lo)) * (H - T - B)) * 10) / 10;
  const area = (/** @type {typeof thin} */ ps) => ps.length < 2 ? ''
    : `M${x(ps[0].d)} ${H - B} ${ps.map((p) => `L${x(p.d)} ${y(/** @type {number} */ (p.alt))}`).join(' ')} L${x(ps[ps.length - 1].d)} ${H - B} Z`;
  const part = from !== null && to !== null ? pts.filter((p) => p.d >= /** @type {number} */ (from) && p.d <= /** @type {number} */ (to)) : [];
  const partThin = part.filter((_, i) => i % Math.max(1, Math.ceil(part.length / 300)) === 0 || i === part.length - 1);
  const km = (/** @type {number} */ m) => `${(m / 1000).toFixed(m >= 10_000 ? 0 : 1)}`;
  const aria = label ? `role="img" aria-label="${esc(label)}"` : 'aria-hidden="true"';
  return `<svg class="elev-svg" viewBox="0 0 ${W} ${H}" width="100%" preserveAspectRatio="none" ${aria}>
    <path d="${area(thin)}" fill="var(--text-muted, #8b949e)" fill-opacity="0.22" stroke="var(--text-muted, #8b949e)" stroke-opacity="0.6" stroke-width="1"/>
    ${partThin.length >= 2 ? `<path d="${area(partThin)}" fill="var(--chart-accent, var(--accent, #2e86de))" fill-opacity="0.45" stroke="var(--chart-accent, var(--accent, #2e86de))" stroke-width="1.5"/>` : ''}
    <text x="${L - 4}" y="${T + 8}" text-anchor="end" font-size="10" fill="currentColor">${Math.round(hi)} m</text>
    <text x="${L - 4}" y="${H - B}" text-anchor="end" font-size="10" fill="currentColor">${Math.round(lo)} m</text>
    <text x="${L}" y="${H - 4}" font-size="10" fill="currentColor">${km(d0)}</text>
    <text x="${W - R}" y="${H - 4}" text-anchor="end" font-size="10" fill="currentColor">${esc(t('ch.studio.cropAt', { km: km(d1) }))}</text>
  </svg>`;
}

export { elevationProfileSvg };
