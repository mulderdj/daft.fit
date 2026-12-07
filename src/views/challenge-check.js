// @ts-check
//
// <challenge-check ride="id">: on a ride's page, the challenges it completes
// (Phase 9b), graded on this device from the ride's own file, with Claim.
// Shows nothing when the rider has no challenges or the ride completes none.

import { t, onLocaleChange } from '../i18n/index.js';
import { emblemSvg } from './emblem.js';
import { completedBy, claimFor } from './challenge-actions.js';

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
      ${this._done.map(({ challenge, graded, claimed }) => {
        const p = graded.proof;
        const metric = proofHeadline(challenge.rules, p);
        return `<div class="ch-done__row">${emblemSvg(challenge.rules, { size: 40 })}
          <div class="ch-done__text"><b>${esc(t('ch.done.completed'))}</b><span>${esc(challenge.rules.title)} · ${esc(metric)}</span></div>
          ${claimed ? `<span class="ch-tag">${esc(t('ch.done.claimed'))}</span>`
            : `<button type="button" class="btn" data-claim="${esc(challenge.coordinate)}">${esc(t('ch.done.claim'))}</button>`}</div>`;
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

customElements.define('challenge-check', ChallengeCheck);
/**
 * The one number that best shows a ride met a challenge: what the challenge
 * asks for first, else the ride time.
 * @param {any} rules @param {any} p
 */
function proofHeadline(rules, p) {
  if (rules?.minDistanceM && p.distance_m != null) return t('ch.unit.km', { n: (p.distance_m / 1000).toFixed(1) });
  if (rules?.minClimbM && p.climb_m != null) return t('ch.unit.m', { n: p.climb_m });
  if (rules?.minSessions && p.sessions != null) return t('ch.goal.sessions', { n: p.sessions, days: rules.windowDays });
  if (rules?.minCompliancePct && p.compliance_pct !== null) return t('ch.metric.compliance', { pct: p.compliance_pct });
  return t('ch.unit.min', { n: Math.round(p.duration_s / 60) });
}

export { ChallengeCheck, proofHeadline };
