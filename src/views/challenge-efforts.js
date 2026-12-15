// @ts-check
//
// <challenge-efforts data-coordinate="…">: the rider's own efforts on a
// one-ride challenge (a segment, a best effort, a workout), to compare with
// themselves: a small trend over the dates, the best marked, and each effort
// with its gap to the best. "Find earlier efforts" looks through the rides of
// the last 12 months on this device. Local only; never publishes.

import { t, dateLocale } from '../i18n/index.js';
import { challenges as challengeStore } from '../daft-backend/index.js';
import { formatBlockValue } from './challenge-studio.js';
import { findEarlierEfforts } from './challenge-actions.js';
import { openRide } from './analysis/open-ride.js';

/** @param {unknown} s */
const esc = (s) => String(s ?? '').replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' })[c] ?? c);

/** @typedef {{rideId: string, start: number, value: number, day?: string}} Effort */

/** @param {Effort} e */
function dateOf(e) {
  const at = e.start > 0 ? new Date(e.start) : e.day ? new Date(`${e.day}T12:00:00`) : null;
  return at && Number.isFinite(at.getTime())
    ? at.toLocaleDateString(dateLocale(), { day: 'numeric', month: 'short', year: 'numeric' })
    : '';
}

/**
 * The trend: value over the dates, the better up, the best marked.
 * @param {Effort[]} list newest first @param {Effort | null} best @param {boolean} lowerIsBetter
 */
function trendSvg(list, best, lowerIsBetter) {
  const pts = [...list].sort((a, b) => a.start - b.start);
  if (!pts.length) return '';
  const W = 300, H = 72, P = 6;
  const t0 = pts[0].start, t1 = pts[pts.length - 1].start;
  const vals = pts.map((e) => e.value);
  const lo = Math.min(...vals), hi = Math.max(...vals);
  const x = (/** @type {Effort} */ e) => (t1 > t0 ? P + ((e.start - t0) / (t1 - t0)) * (W - 2 * P) : W / 2);
  const y = (/** @type {Effort} */ e) => {
    if (hi === lo) return H / 2;
    const share = (e.value - lo) / (hi - lo);
    return P + (lowerIsBetter ? share : 1 - share) * (H - 2 * P);
  };
  const r1 = (/** @type {number} */ n) => Math.round(n * 10) / 10;
  const line = pts.length > 1 ? `<polyline class="ch-eff__line" fill="none" stroke="currentColor" stroke-width="1.5" points="${pts.map((e) => `${r1(x(e))},${r1(y(e))}`).join(' ')}"/>` : '';
  const dots = pts.map((e) => `<circle class="ch-eff__dot${e === best ? ' ch-eff__dot--best' : ''}" cx="${r1(x(e))}" cy="${r1(y(e))}" r="${e === best ? 4.5 : 2.5}"/>`).join('');
  return `<svg class="ch-eff__trend" viewBox="0 0 ${W} ${H}" preserveAspectRatio="none" role="img" aria-label="${esc(t('ch.eff.trend'))}">${line}${dots}</svg>`;
}

class ChallengeEfforts extends HTMLElement {
  _scanning = false;

  connectedCallback() {
    this.addEventListener('click', this);
    this.render();
  }

  disconnectedCallback() { this.removeEventListener('click', this); }

  /** @param {string} [status] */
  render(status = '') {
    const coordinate = this.dataset.coordinate ?? '';
    const e = coordinate ? challengeStore.efforts?.(coordinate) ?? null : null;
    if (!e) { this.innerHTML = ''; return; }
    const fmt = (/** @type {number} */ v) => formatBlockValue(e.kind, e.metric, v);
    const best = e.list.find((x) => e.best && x.rideId === e.best.rideId) ?? null;
    const rows = e.list.map((x) => {
      const diff = best && x !== best ? Math.abs(x.value - best.value) : 0;
      // a gap too small to show reads as equal, never as "+0:00" or "−0 W"
      const gap = diff > 0 && fmt(diff) !== fmt(Number.EPSILON) ? diff : 0;
      const gapText = x === best ? `<span class="ch-tag">${esc(t('ch.eff.pb'))}</span>`
        : gap > 0 ? `<span class="ch-eff__gap">${esc(t('ch.eff.gap', { gap: `${e.lowerIsBetter ? '+' : '−'}${fmt(gap)}` }))}</span>`
        : `<span class="ch-eff__gap">${esc(t('ch.eff.same'))}</span>`;
      return `<li><button type="button" class="ch-eff__row" data-ride="${esc(x.rideId)}" aria-label="${esc(t('ch.eff.open', { date: dateOf(x) }))}">
          <span class="ch-eff__date">${esc(dateOf(x))}</span>
          <span class="ch-eff__value">${esc(fmt(x.value))}</span>
          ${gapText}
        </button></li>`;
    }).join('');
    this.innerHTML = `<h5 class="rm--h">${esc(t('ch.eff.title'))}</h5>
      ${e.list.length ? `${trendSvg(e.list, best, e.lowerIsBetter)}<ol class="ch-eff">${rows}</ol>`
        : `<p class="rm--note">${esc(t('ch.eff.none'))}</p>`}
      <div class="ch-actions ch-actions--start">
        <button type="button" class="btn rm--btn rm--quiet btn--quiet" data-eff="scan"${this._scanning ? ' disabled' : ''}>${esc(t('ch.eff.scan'))}</button>
        <span class="rm--note" data-eff-status aria-live="polite">${esc(status)}</span>
      </div>`;
  }

  /** @param {Event} ev */
  handleEvent(ev) {
    const target = /** @type {HTMLElement | null} */ (ev.target instanceof Element ? ev.target : null);
    const row = /** @type {HTMLElement | null} */ (target?.closest('[data-ride]') ?? null);
    if (row?.dataset.ride) { openRide(row.dataset.ride, 'you'); return; }
    if (target?.closest('[data-eff="scan"]')) this.scan();
  }

  async scan() {
    if (this._scanning) return;
    this._scanning = true;
    const coordinate = this.dataset.coordinate ?? '';
    this.render(t('ch.eff.scanning', { done: 0, total: 0 }));
    let found = 0;
    try {
      found = await findEarlierEfforts(coordinate, {
        onProgress: (done, total) => {
          const s = this.querySelector('[data-eff-status]');
          if (s) s.textContent = t('ch.eff.scanning', { done, total });
        },
      });
    } catch { found = 0; }
    this._scanning = false;
    this.render(t('ch.eff.scanDone', { n: found }));
  }
}

if (!customElements.get('challenge-efforts')) customElements.define('challenge-efforts', ChallengeEfforts);

export { trendSvg };
