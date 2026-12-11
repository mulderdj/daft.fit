// @ts-check
//
// <challenge-standings data-circle="…" data-event="…signed challenge…">: the
// challenge's leaderboard inside one circle — the medals its members chose to
// publish, each member's best, best first. Shown only in the circle; built from
// that circle's members only. Read-only. data-top="3": the first three only, for
// the feed's tile, and nothing at all while nobody has a medal.

import { t } from '../i18n/index.js';
import { parseChallenge } from '../daft-protocol/challenges.js';
import { challenges as challengeStore, shareCircles } from '../daft-backend/index.js';
import { formatBlockValue } from './challenge-studio.js';

/** @param {unknown} s */
const esc = (s) => String(s ?? '').replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' })[c] ?? c);

/** The name a member posts under in the circle, else a short code. @param {string} circle @param {string} pk */
function nameIn(circle, pk) {
  const posts = [...(shareCircles.rides?.() ?? []), ...(shareCircles.notes?.() ?? [])]
    .filter((/** @type {any} */ p) => p.author === pk && p.circle === circle && p.by)
    .sort((/** @type {any} */ a, /** @type {any} */ b) => (b.createdAt ?? 0) - (a.createdAt ?? 0));
  return posts[0]?.by ?? `${pk.slice(0, 8)}…${pk.slice(-4)}`;
}

class ChallengeStandings extends HTMLElement {
  connectedCallback() { this.load(); }

  async load() {
    /** @type {any} */
    let c = null;
    try { c = parseChallenge(JSON.parse(this.dataset.event ?? 'null')); } catch { c = null; }
    const circle = this.dataset.circle ?? '';
    const members = (shareCircles.get?.(circle)?.members ?? [])
      .filter((/** @type {any} */ m) => m.status === 'member').map((/** @type {any} */ m) => m.pubkey);
    if (!c || !members.length) { this.innerHTML = ''; return; }
    const top = Number(this.dataset.top) || 0;
    this.innerHTML = top ? '' : `<h5 class="rm--h">${esc(t('ch.board.title'))}</h5><p class="rm--note">${esc(t('ch.board.loading'))}</p>`;
    const all = await challengeStore.standings(c.coordinate, members, { spec: c.spec, tier: c.rules.tier }).catch(() => []);
    const rows = top ? all.slice(0, top) : all;
    if (top && !rows.length) { this.innerHTML = ''; return; }
    const b = c.spec?.block;
    const kind = b?.kind ?? 'classic';
    const metric = b?.kind === 'totals' || b?.kind === 'best_effort' ? b.metric : undefined;
    this.innerHTML = `<h5 class="rm--h">${esc(t('ch.board.title'))}</h5>
      ${rows.length ? `<ol class="ch-board">${rows.map((r, i) => `<li>
          <span class="ch-board__rank">${i + 1}</span>
          <span class="ch-board__who">${esc(nameIn(circle, r.athlete))}</span>
          <span class="ch-board__medal">${esc(r.medal ? t(`ch.tier.${r.medal}`) : '')}</span>
          <span class="ch-board__value">${esc(r.value !== null && kind !== 'quest' && kind !== 'classic' ? formatBlockValue(kind, metric, r.value) : '')}</span>
        </li>`).join('')}</ol>`
        : `<p class="rm--note">${esc(t('ch.board.none'))}</p>`}
      ${top ? '' : `<p class="rm--note">${esc(t('ch.board.note'))}</p>`}`;
  }
}

if (!customElements.get('challenge-standings')) customElements.define('challenge-standings', ChallengeStandings);

export { nameIn };
