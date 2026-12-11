// @ts-check
//
// <challenge-check ride="id">: on a ride's page, the challenges it completes
// (Phase 9b + Challenge Studio Slice 1), graded locally on this device from the
// ride's own file. Shows the earned medal (and any upgrade), clearly
// distinguishing local unpublished completions from published awards (kind 8).

import { t, onLocaleChange } from '../i18n/index.js';
import { emblemSvg } from './emblem.js';
import { completedBy, claimFor } from './challenge-actions.js';
import { formatBlockValue, formatElapsedS } from './challenge-studio.js';

/** @param {unknown} s */
const esc = (s) => String(s ?? '').replace(/[&<>"']/g, (c) => /** @type {Record<string, string>} */ ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' })[c] ?? c);

class ChallengeCheck extends HTMLElement {
  connectedCallback() {
    /** @type {any[]} */ this._done = [];
    this._note = '';
    this._off = onLocaleChange(() => this.render());
    this.addEventListener('click', (e) => this.onClick(e));
    this.load();
  }

  disconnectedCallback() { this._off?.(); }

  async load() {
    const id = this.getAttribute('ride');
    if (!id) return;
    this._done = await completedBy(id).catch(() => []);
    this.render();
  }

  render() {
    if (!this._done.length) { this.innerHTML = ''; return; }
    this.innerHTML = `<section class="card ch-done" aria-label="${esc(t('ch.done.title'))}">
      ${this._done.map(({ challenge, medal, upgradedFrom, best, graded, claimed }) => {
        const p = graded.proof;
        const earnedMedal = medal ?? p?.medal ?? challenge.rules.tier;
        const metric = proofHeadline(challenge, p);
        const headline = upgradedFrom
          ? t('ch.done.upgraded', { from: t(`ch.tier.${upgradedFrom}`), to: t(`ch.tier.${earnedMedal}`) })
          : best ? t('ch.done.belowBest', { medal: t(`ch.tier.${earnedMedal}`), best: t(`ch.tier.${best}`) })
          : claimed ? t('ch.done.completed') : t('ch.done.earnedLocal', { medal: t(`ch.tier.${earnedMedal}`) });
        return `<div class="ch-done__row">${emblemSvg({ tier: earnedMedal, emblem: challenge.rules.emblem }, { size: 40 })}
          <div class="ch-done__text"><b>${esc(headline)}</b><span>${esc(challenge.rules.title)} · ${esc(metric)}</span></div>
          ${claimed ? `<span class="ch-tag">${esc(t('ch.done.published'))}</span>`
            : `<button type="button" class="btn rm--btn" data-claim="${esc(challenge.coordinate)}">${esc(t('ch.done.publishAward'))}</button>`}</div>`;
      }).join('')}
      ${this._note ? `<p class="rm--note" role="status">${esc(this._note)}</p>` : ''}
    </section>`;
  }

  /** @param {Event} e */
  async onClick(e) {
    const b = /** @type {HTMLElement | null} */ (/** @type {HTMLElement} */ (e.target).closest('[data-claim]'));
    const id = this.getAttribute('ride');
    if (!b || !id) return;
    try {
      const how = await claimFor(id, b.dataset.claim ?? '');
      this._note = how === 'asked' ? t('ch.done.asked') : '';
      await this.load();
    } catch (err) {
      this._note = err instanceof Error ? err.message : String(err);
      this.render();
    }
  }
}

if (!customElements.get('challenge-check')) customElements.define('challenge-check', ChallengeCheck);

/**
 * The one number that best shows a ride met a challenge.
 * @param {any} challengeOrRules @param {any} p
 */
function proofHeadline(challengeOrRules, p) {
  const spec = challengeOrRules?.spec ?? null;
  const rules = challengeOrRules?.rules ?? challengeOrRules;
  if (p?.segment_time_s !== undefined) return formatElapsedS(p.segment_time_s);
  if (p?.total_value !== undefined && spec?.block?.kind === 'totals') {
    return formatBlockValue('totals', spec.block.metric, p.total_value);
  }
  if (rules?.minDistanceM && p?.distance_m != null) return t('ch.unit.km', { n: (p.distance_m / 1000).toFixed(1) });
  if (rules?.minClimbM && p?.climb_m != null) return t('ch.unit.m', { n: p.climb_m });
  if (rules?.minSessions && p?.sessions != null) return t('ch.goal.sessions', { n: p.sessions, days: rules.windowDays });
  if (rules?.minCompliancePct && p?.compliance_pct !== null) return t('ch.metric.compliance', { pct: p.compliance_pct });
  return t('ch.unit.min', { n: Math.round((p?.duration_s ?? 0) / 60) });
}

export { ChallengeCheck, proofHeadline };
