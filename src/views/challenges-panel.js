// @ts-check
//
// <challenges-panel>: Active challenges, Challenge Studio, Clubs & Organisers,
// Verify in Training Circles, and the Trophy Case (Phase 9b + Challenge Studio
// Slice 1).
//
//   section="challenges"   You > Challenges & Trophy Case
//   section="clubs"        You > Circles & clubs: Verify in Training Circles
//   (no section)           all of it
//
// Plain words on every line: zero Nostr/crypto jargon, zero emojis, clean 412 px
// mobile layout. Local completions are checked automatically; outbound Nostr
// awards (kind 8) are published only on explicit rider confirmation.

import { xf } from '../functions.js';
import jsQR from 'jsqr';
import { challenges, clubs, shareCircles, witnessing, daftBackend } from '../daft-backend/index.js';
import { inviteLink, TITLE_MAX_CHARS, DESCRIPTION_MAX_BYTES, EMBLEMS, checkRules } from '../daft-protocol/challenges.js';
import { renderQrSvg } from '../daft-backend/qr-code.js';
import { t, onLocaleChange } from '../i18n/index.js';
import { emblemSvg } from './emblem.js';
import { proofHeadline } from './challenge-check.js';
import { publishChallenge, publishEarnedAward, publishTrophies, refreshActiveProgress, verifyPost, withdrawChallenge, forgetChallenge } from './challenge-actions.js';
import { newChallengeId } from '../daft-backend/challenges.js';
import { formatBlockValue, v2GoalsText } from './challenge-studio.js';
import { allowsSport, offeredSports } from '../sports-choice.js';
import './challenge-studio.js';
import './challenge-details.js';
import './challenge-efforts.js';
import { printQrElement, exportQrSvg } from './qr-print.js';
import { takePendingDeepLink } from '../daft-backend/deep-links.js';
import { vaultBannerHtml, handleVaultBannerClick } from './vault-banner.js';

/** @param {unknown} s */
const esc = (s) => String(s ?? '').replace(/[&<>"']/g, (c) => /** @type {Record<string, string>} */ ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' })[c] ?? c);
const short = (/** @type {string} */ pk) => `${pk.slice(0, 8)}…${pk.slice(-4)}`;
const TABS = /** @type {const} */ (['active', 'trophies', 'join']);

/**
 * What to call someone: the name they post under in a shared circle, else
 * the organiser's name, else a short code.
 * @param {string} pk
 */
function memberName(pk) {
  try {
    let best = null;
    for (const x of [...shareCircles.rides(), ...shareCircles.notes()]) {
      if (x.author === pk && x.by && (!best || x.createdAt > best.createdAt)) best = x;
    }
    if (best) return best.by;
  } catch { /* circles not open yet */ }
  return clubs.nameOf(pk) || short(pk);
}
const COLORS = ['#d4a017', '#e4572e', '#2e86de', '#27ae60', '#8e44ad', '#ecf0f1'];
const TIERS = /** @type {const} */ (['bronze', 'silver', 'gold']);
const TROPHY_MAX = 4;
const SCAN_EVERY_MS = 250;

/** Goal templates for the classic 1-goal offline builder. */
const TEMPLATES = {
  distance: { sport: 'cycling', goals: { minDistanceM: 60_000, minClimbM: 800 } },
  pacing: { sport: 'cycling', goals: { minDurationS: 5400, minCompliancePct: 85, maxDriftTenths: 50 } },
  block: { sport: 'cycling', goals: { minSessions: 4, windowDays: 28, minDurationS: 3600 } },
};
const SLIDERS = {
  minDistanceM: [10_000, 300_000, 5_000],
  minClimbM: [0, 5_000, 100],
  minDurationS: [1_200, 14_400, 300],
  minCompliancePct: [60, 100, 1],
  maxDriftTenths: [20, 100, 5],
  minSessions: [2, 30, 1],
  windowDays: [7, 84, 7],
};

/** What a challenge asks, in one line (supports both v1 rules and v2 challenges). @param {any} cOrRules */
function goalsText(cOrRules) {
  if (!cOrRules) return '';
  if (cOrRules.spec) return v2GoalsText(cOrRules.spec);
  if (cOrRules.block) return v2GoalsText(cOrRules);
  const r = cOrRules.rules ?? cOrRules;
  const parts = [];
  if (r.minDistanceM) parts.push(t('ch.goal.distance', { km: Math.round(r.minDistanceM / 1000) }));
  if (r.minClimbM) parts.push(t('ch.goal.climb', { m: r.minClimbM }));
  if (r.minDurationS) parts.push(t('ch.goal.duration', { min: Math.round(r.minDurationS / 60) }));
  if (r.minCompliancePct) parts.push(t('ch.goal.compliance', { pct: r.minCompliancePct }));
  if (r.maxDriftTenths !== undefined) parts.push(t('ch.goal.drift', { pct: (r.maxDriftTenths / 10).toLocaleString() }));
  if (r.minSessions) parts.push(t('ch.goal.sessions', { n: r.minSessions, days: r.windowDays }));
  return parts.join(' · ');
}

/** A slider's value as shown. @param {string} key @param {number} v */
function sliderText(key, v) {
  switch (key) {
    case 'minDistanceM': return t('ch.unit.km', { n: Math.round(v / 1000) });
    case 'minClimbM': return v ? t('ch.unit.m', { n: v }) : t('ch.none');
    case 'minDurationS': return t('ch.unit.min', { n: Math.round(v / 60) });
    case 'minCompliancePct': return t('ch.unit.pct', { n: v });
    case 'maxDriftTenths': return t('ch.unit.pct', { n: (v / 10).toLocaleString() });
    case 'windowDays': return t('ch.unit.days', { n: v });
    default: return String(v);
  }
}

const bytes = (/** @type {string} */ s) => new TextEncoder().encode(s).length;

class ChallengesPanel extends HTMLElement {
  connectedCallback() {
    this.abort = new AbortController();
    const signal = { signal: this.abort.signal };
    this._flash = '';
    /** @type {any} */ this._preview = null;
    this._previewLink = '';
    /** @type {string | null} */ this._qrFor = null;
    /** @type {string | null} the challenge whose details are open */ this._detailsFor = null;
    /** @type {string | null} the challenge asked to be withdrawn, waiting for a yes */ this._withdrawAsk = null;
    /** @type {any} */ this._builder = null;
    this._studio = false;
    /** @type {typeof TABS[number]} */ this._tab = 'active';
    /** @type {Record<string, any>} */ this._progress = {};
    /** @type {any[] | null} */ this._circlePosts = null;
    this._verified = new Set();
    /** @type {any} */ this._clubCard = null;
    this.addEventListener('click', (e) => this.onClick(e), signal);
    this.addEventListener('submit', (e) => this.onSubmit(e), signal);
    this.addEventListener('input', (e) => this.onInput(e), signal);
    this.addEventListener('change', (e) => this.onInput(e), signal);
    this.addEventListener('studio:close', () => { this._studio = false; this.refreshProgress(); this.render(); }, signal);
    this.addEventListener('studio:classic', () => { this._studio = false; this._builder = { step: 1 }; this.render(); }, signal);
    xf.sub('challenges:changed', () => this.render(), signal);
    xf.sub('daft:vault-state', () => this.render(), signal);
    const stopIfScanning = () => { if (this._scanning || this._stream) this.stopScan(); };
    document.addEventListener('visibilitychange', () => { if (document.hidden) stopIfScanning(); }, signal);
    window.addEventListener('pagehide', stopIfScanning, signal);
    xf.sub('db:page', stopIfScanning, signal);
    // Deep links only open a preview; joining always needs an explicit tap.
    const onDeepLink = (/** @type {any} */ d) => {
      if (d?.kind !== 'challenge' || !d.url) return;
      takePendingDeepLink('challenge');
      this._tab = 'join';
      this.open(d.url);
    };
    xf.sub('daft:deeplink', onDeepLink, signal);
    this._offLocale = onLocaleChange(() => this.render());
    this.render();
    const pending = takePendingDeepLink('challenge');
    if (pending) onDeepLink({ kind: 'challenge', url: pending });
    if (this.getAttribute('section') !== 'clubs') this.refreshProgress();
  }

  disconnectedCallback() {
    this.abort?.abort();
    this._offLocale?.();
    this.stopScan();
  }

  async refreshProgress() {
    try {
      const res = await refreshActiveProgress();
      this._progress = res.progress ?? {};
      if (!this._studio && !this._builder) this.render();
    } catch { /* ignore when db not open */ }
  }

  /** @param {string} text */
  say(text) { this._flash = text; this.render(); }

  /** @param {() => Promise<string | void>} fn */
  async run(fn) {
    try {
      const done = await fn();
      if (done) this._flash = done;
    } catch (err) {
      this._flash = err instanceof Error ? err.message : String(err);
    }
    this.render();
  }

  render() {
    if (this._studio) {
      if (!this.querySelector('challenge-studio')) {
        this.innerHTML = `${this.flashHtml()}<challenge-studio${this._editing ? ` data-edit="${esc(this._editing)}"` : ''}></challenge-studio>`;
      }
      return;
    }
    if (this._builder) { this.innerHTML = this.flashHtml() + this.builderHtml(); return; }
    const section = this.getAttribute('section');
    const challengesPart = section !== 'clubs';
    const clubsPart = section !== 'challenges';
    const tab = this._tab;
    const body = tab === 'trophies' ? this.trophyHtml()
      : tab === 'join' ? this.joinHtml() + this.challengesHtml() + this.clubsHtml()
        : this.activeHtml();
    this.innerHTML = `${vaultBannerHtml()}${this.flashHtml()}
      ${challengesPart ? `<div class="ch-tabs" role="tablist">${TABS.map((k) => `<button type="button" role="tab" class="ch-tab" data-ch="tab" data-arg="${k}" aria-selected="${k === tab}">${esc(t(`ch.tab.${k}`))}</button>`).join('')}</div>
        <div role="tabpanel">${body}</div>` : ''}
      ${clubsPart ? this.circlesHtml() : ''}`;
  }

  flashHtml() {
    return this._flash ? `<p class="rm--flash" role="status">${esc(this._flash)}</p>` : '';
  }

  // ---------- active challenges & progress ----------

  activeHtml() {
    const joined = challenges.joinedChallenges?.() ?? [];
    const earnedMap = new Map((challenges.earned?.() ?? []).map((e) => [e.coordinate, e]));
    const quests = new Map((challenges.questStages?.() ?? []).map((q) => [q.quest.coordinate, q]));
    return `<div class="ch-head-row">
        <h4 class="rm--h">${esc(t('ch.active.title'))}</h4>
        <button type="button" class="btn rm--btn" data-ch="studio">${esc(t('ch.studio.open'))}</button>
      </div>
      <p class="rm--note">${esc(t('ch.active.note'))}</p>
      ${joined.length ? `<div class="ch-active-grid">${joined.map(({ challenge: c }) => {
        const earn = earnedMap.get(c.coordinate) ?? null;
        const prog = this._progress[c.coordinate] ?? null;
        const medal = earn?.medal ?? prog?.medal ?? null;
        const rimTier = medal ?? c.rules.tier;
        const blockKind = c.spec?.block?.kind ?? 'classic';
        const metric = c.spec?.block?.kind === 'totals' || c.spec?.block?.kind === 'best_effort' ? c.spec.block.metric : undefined;
        const quest = quests.get(c.coordinate) ?? null;
        let bar = '';
        let targetNote = '';
        if (prog?.next && blockKind === 'totals') {
          const val = Number(prog.value ?? 0);
          const pct = Math.max(0, Math.min(100, Math.round((val / Math.max(1, prog.next.target)) * 100)));
          bar = `<div class="sp-bar ch-bar" role="progressbar" aria-valuenow="${pct}" aria-valuemin="0" aria-valuemax="100"><i style="width:${pct}%"></i></div>`;
          targetNote = `${formatBlockValue('totals', metric, val)} · ${t('ch.active.target', {
            medal: t(`ch.tier.${prog.next.medal}`),
            target: formatBlockValue('totals', metric, prog.next.target),
          })}`;
        } else if (prog?.next && (blockKind === 'segment' || blockKind === 'best_effort' || blockKind === 'workout')) {
          targetNote = `${prog.value !== null && prog.value !== undefined ? `${t('ch.active.best', { value: formatBlockValue(blockKind, metric, prog.value) })} · ` : ''}${t('ch.active.target', {
            medal: t(`ch.tier.${prog.next.medal}`),
            target: formatBlockValue(blockKind, metric, prog.next.target),
          })}`;
        }
        const next = new Set((quest?.next ?? []).map((/** @type {any} */ x) => x.coordinate));
        const stages = quest ? `<ol class="ch-stages">${quest.parts.map((/** @type {any} */ x) => `<li${x.medal ? ' class="is-done"' : next.has(x.coordinate) ? ' class="is-next"' : ''}>
            <span>${esc(x.challenge?.rules.title ?? t('ch.unknownChallenge'))}</span>
            <small>${esc(x.medal ? t(`ch.tier.${x.medal}`) : next.has(x.coordinate) ? t('ch.stage.next') : t('ch.stage.locked'))}</small>
          </li>`).join('')}</ol>` : '';
        return `<article class="ch-trophy ch-active-card">
          <div class="ch-trophy__head">
            ${emblemSvg({ tier: rimTier, emblem: c.rules.emblem }, { size: 44, label: c.rules.title })}
            <div>
              <b>${esc(c.rules.title)}</b>
              <small>${esc(goalsText(c))}</small>
              ${targetNote ? `<small>${esc(targetNote)}</small>` : ''}
              ${earn ? `<span class="ch-tag">${esc(earn.publishedEventId ? `${t(`ch.tier.${earn.medal}`)} · ${t('ch.done.published')}` : t('ch.done.earnedLocal', { medal: t(`ch.tier.${earn.medal}`) }))}</span>` : ''}
              ${earn?.earlierRules ? `<span class="ch-tag ch-tag--quiet">${esc(t('ch.earlierRules'))}</span>` : ''}
            </div>
          </div>
          ${bar}${stages}
          <div class="ch-actions ch-active-actions">
            ${earn && !earn.publishedEventId ? `<button type="button" class="btn rm--btn" data-ch="publish-earned" data-arg="${esc(c.coordinate)}">${esc(t('ch.done.publishAward'))}</button>` : ''}
            <button type="button" class="btn rm--btn rm--quiet btn--quiet" data-ch="details" data-arg="${esc(c.coordinate)}" aria-expanded="${this._detailsFor === c.coordinate}">${esc(t(this._detailsFor === c.coordinate ? 'ch.det.hide' : 'ch.det.show'))}</button>
            <button type="button" class="btn rm--btn rm--quiet btn--quiet" data-ch="qr" data-arg="${esc(c.coordinate)}">${esc(t('ch.qr.show'))}</button>
            <button type="button" class="btn rm--btn rm--quiet btn--quiet" data-ch="leave" data-arg="${esc(c.coordinate)}">${esc(t('ch.active.leave'))}</button>
          </div>
          ${this._detailsFor === c.coordinate ? `<challenge-details data-event="${esc(JSON.stringify(c.event))}" data-by="${esc(memberName(c.issuer))}"></challenge-details>
            <challenge-efforts data-coordinate="${esc(c.coordinate)}"></challenge-efforts>` : ''}
          ${this._qrFor === c.coordinate ? this.qrHtml(inviteLink(c.event), c.rules.title) : ''}
        </article>`;
      }).join('')}</div>` : `<p class="rm--note">${esc(t('ch.active.none'))}</p>`}`;
  }

  // ---------- join a club or add a challenge ----------

  joinHtml() {
    const p = this._preview;
    let card = '';
    if (p?.type === 'club') {
      const known = challenges.definitions().filter((c) => c.issuer === p.club.issuer);
      card = `<div class="ch-card ch-join">
        ${emblemSvg({ tier: 'silver', emblem: p.club.card.emblem }, { size: 56, label: p.club.card.name })}
        <div class="ch-card__body"><b>${esc(p.club.card.name)}</b><span class="rm--note">${esc(t('ch.join.club'))}</span>
          ${known.length ? `<ul class="ch-mini">${known.map((c) => `<li>${esc(c.rules.title)}</li>`).join('')}</ul>` : `<span class="rm--note">${esc(t('ch.join.challengesLater'))}</span>`}</div>
        <button type="button" class="btn rm--btn" data-ch="join-yes">${esc(clubs.isClub(p.club.issuer) ? t('ch.join.joined') : t('ch.join.joinClub'))}</button>
      </div>`;
    } else if (p?.type === 'challenge') {
      const c = p.challenge;
      const r = c.rules;
      card = `<div class="ch-card ch-join">
        ${emblemSvg(r, { size: 56, label: r.title })}
        <div class="ch-card__body"><b>${esc(r.title)}</b><span class="rm--note">${esc(t(`ch.tier.${r.tier}`))} · ${esc(goalsText(c))}</span>
          <span class="rm--note">${esc(clubs.isClub(c.issuer) ? t('ch.join.fromYourClub') : t('ch.join.notFromClub'))}</span></div>
        <button type="button" class="btn rm--btn" data-ch="join-yes">${esc(t('ch.join.addChallenge'))}</button>
      </div>`;
    } else if (p?.type === 'challenge-pointer') {
      const ptr = p.pointer;
      card = `<div class="ch-card ch-join">
        ${emblemSvg({ tier: 'gold' }, { size: 56, label: ptr.title })}
        <div class="ch-card__body"><b>${esc(ptr.title)}</b><span class="rm--note">${esc(t(`ch.sport.${ptr.sport}`))}</span>
          <span class="rm--note">${esc(t('ch.join.pointerNote'))}</span></div>
        <button type="button" class="btn rm--btn" data-ch="join-yes">${esc(t('ch.join.addChallenge'))}</button>
      </div>`;
    }
    return `<h4 class="rm--h">${esc(t('ch.join.title'))}</h4>
      <p class="rm--note">${esc(t('ch.join.note'))}</p>
      ${this._scanning ? `<video class="ch-scan" playsinline muted></video>
        <button type="button" class="btn rm--btn rm--quiet btn--quiet" data-ch="scan-stop">${esc(t('ch.join.stopScan'))}</button>` : ''}
      <form class="rm--form rm--inline" data-ch-form="open">
        <input class="input" name="link" required placeholder="${esc(t('ch.join.placeholder'))}" aria-label="${esc(t('ch.join.placeholder'))}" value="${esc(this._previewLink)}">
        <button type="submit" class="btn rm--btn">${esc(t('ch.join.open'))}</button>
      </form>
      ${this._scanning ? '' : `<button type="button" class="btn rm--btn rm--quiet btn--quiet" data-ch="scan">${esc(t('ch.join.scan'))}</button>`}
      ${card}`;
  }

  async startScan() {
    const media = globalThis.navigator?.mediaDevices;
    if (!media?.getUserMedia) return this.say(t('ch.join.noCamera'));
    try {
      this._stream = await media.getUserMedia({ video: { facingMode: 'environment' }, audio: false });
    } catch {
      return this.say(t('ch.join.noCamera'));
    }
    if (!this.isConnected || document.hidden) {
      for (const tr of this._stream?.getTracks?.() ?? []) tr.stop();
      this._stream = null;
      return;
    }
    this._scanning = true;
    this.render();
    const video = /** @type {HTMLVideoElement | null} */ (this.querySelector('video.ch-scan'));
    if (!video) return this.stopScan();
    video.srcObject = this._stream;
    await video.play().catch(() => {});
    const canvas = document.createElement('canvas');
    const ctx = canvas.getContext('2d', { willReadFrequently: true });
    this._scanTimer = setInterval(() => {
      if (!ctx || video.readyState < 2 || !video.videoWidth) return;
      canvas.width = video.videoWidth;
      canvas.height = video.videoHeight;
      ctx.drawImage(video, 0, 0);
      const img = ctx.getImageData(0, 0, canvas.width, canvas.height);
      const hit = jsQR(img.data, img.width, img.height, { inversionAttempts: 'attemptBoth' });
      if (hit?.data?.startsWith('daftfit://')) { this.stopScan(); this.open(hit.data); }
    }, SCAN_EVERY_MS);
  }

  stopScan() {
    if (this._scanTimer) clearInterval(this._scanTimer);
    this._scanTimer = null;
    const video = /** @type {HTMLVideoElement | null} */ (this.querySelector('video.ch-scan'));
    if (video) video.srcObject = null;
    for (const tr of this._stream?.getTracks?.() ?? []) tr.stop();
    this._stream = null;
    if (this._scanning) { this._scanning = false; this.render(); }
  }

  /** @param {string} link */
  open(link) {
    this._previewLink = link.trim();
    this._preview = challenges.openInvite(this._previewLink);
    this._flash = this._preview ? '' : t('ch.join.invalid');
    this.render();
  }

  // ---------- clubs ----------

  clubsHtml() {
    const list = clubs.list();
    const card = this._clubCard;
    return `<h4 class="rm--h">${esc(t('ch.clubs.title'))}</h4>
      ${list.length ? `<ul class="rm--list">${list.map((c) => `<li class="ch-row"><span><b>${esc(c.name || t('ch.clubs.unnamed'))}</b></span>
        <button type="button" class="btn rm--btn rm--quiet btn--quiet" data-ch="club-remove" data-arg="${esc(c.pubkey)}">${esc(t('ch.clubs.remove'))}</button></li>`).join('')}</ul>
        <p class="rm--note">${esc(t('ch.clubs.removeNote'))}</p>` : `<p class="rm--note">${esc(t('ch.clubs.none'))}</p>`}
      <details class="ch-details"><summary>${esc(t('ch.clubs.runOne'))}</summary>
        <form class="rm--form" data-ch-form="club-card">
          <input class="input" name="name" required maxlength="${TITLE_MAX_CHARS}" placeholder="${esc(t('ch.clubs.name'))}" aria-label="${esc(t('ch.clubs.name'))}">
          <button type="submit" class="btn rm--btn">${esc(t('ch.clubs.makeQr'))}</button>
        </form>
        ${card ? this.qrHtml(card.link, card.name) : ''}
      </details>`;
  }

  /** @param {string} link @param {string} name */
  qrHtml(link, name) {
    return `<div class="ch-qr">
      <div class="ch-qr__code">${renderQrSvg(link, { moduleSize: 4, margin: 4, label: t('ch.qr.label', { name }) })}</div>
      <div class="ch-qr__actions">
        <b>${esc(name)}</b>
        <button type="button" class="btn rm--btn" data-ch="copy" data-arg="${esc(link)}">${esc(t('ch.qr.copy'))}</button>
        <button type="button" class="btn rm--btn rm--quiet btn--quiet" data-ch="print">${esc(t('ch.qr.print'))}</button>
        <button type="button" class="btn rm--btn rm--quiet btn--quiet" data-ch="save-qr">${esc(t('ch.qr.saveSvg'))}</button>
      </div>
    </div>`;
  }

  // ---------- challenges ----------

  challengesHtml() {
    const defs = challenges.definitions();
    const me = daftBackend.identity.publicKey?.() ?? '';
    return `<h4 class="rm--h">${esc(t('ch.list.title'))}</h4>
      ${defs.length ? `<ul class="rm--list">${defs.map((c) => {
        const joined = challenges.isJoined?.(c.coordinate) ?? false;
        return `<li class="ch-row">
        ${emblemSvg(c.rules, { size: 36 })}
        <span class="ch-row__text"><b>${esc(c.rules.title)}</b><small>${esc(t(`ch.tier.${c.rules.tier}`))} · ${esc(goalsText(c))}</small>
          <small>${esc(c.issuer === me ? t('ch.list.yours') : clubs.isClub(c.issuer) ? t('ch.list.club', { name: clubs.nameOf(c.issuer) }) : t('ch.list.other'))}</small></span>
        ${joined ? '' : `<button type="button" class="btn rm--btn" data-ch="join-def" data-arg="${esc(c.coordinate)}">${esc(t('ch.active.join'))}</button>`}
        <button type="button" class="btn rm--btn rm--quiet btn--quiet" data-ch="details" data-arg="${esc(c.coordinate)}" aria-expanded="${this._detailsFor === c.coordinate}">${esc(t(this._detailsFor === c.coordinate ? 'ch.det.hide' : 'ch.det.show'))}</button>
        <button type="button" class="btn rm--btn rm--quiet btn--quiet" data-ch="qr" data-arg="${esc(c.coordinate)}">${esc(t('ch.qr.show'))}</button>
        ${c.issuer === me && c.spec ? `<button type="button" class="btn rm--btn rm--quiet btn--quiet" data-ch="edit" data-arg="${esc(c.coordinate)}">${esc(t('ch.edit.open'))}</button>` : ''}
        ${c.issuer === me ? `<button type="button" class="btn rm--btn rm--quiet btn--quiet" data-ch="withdraw-ask" data-arg="${esc(c.coordinate)}">${esc(t('ch.withdraw'))}</button>`
          : joined ? '' : `<button type="button" class="btn rm--btn rm--quiet btn--quiet" data-ch="forget" data-arg="${esc(c.coordinate)}">${esc(t('ch.forget'))}</button>`}
        ${this._withdrawAsk === c.coordinate ? `<div class="ch-confirm" role="alertdialog" aria-label="${esc(t('ch.withdraw'))}">
          <p>${esc(t('ch.withdrawAsk'))}</p>
          <div class="ch-actions"><button type="button" class="btn rm--btn" data-ch="withdraw" data-arg="${esc(c.coordinate)}">${esc(t('ch.withdrawYes'))}</button>
          <button type="button" class="btn rm--btn rm--quiet btn--quiet" data-ch="withdraw-no">${esc(t('ch.cancel'))}</button></div></div>` : ''}
        ${this._detailsFor === c.coordinate ? `<challenge-details data-event="${esc(JSON.stringify(c.event))}" data-by="${esc(memberName(c.issuer))}"></challenge-details>
            <challenge-efforts data-coordinate="${esc(c.coordinate)}"></challenge-efforts>` : ''}
        ${this._qrFor === c.coordinate ? this.qrHtml(inviteLink(c.event), c.rules.title) : ''}</li>`;
      }).join('')}</ul>` : `<p class="rm--note">${esc(t('ch.list.none'))}</p>`}
      <div class="ch-actions ch-actions--start">
        <button type="button" class="btn rm--btn" data-ch="studio">${esc(t('ch.build.new'))}</button>
      </div>`;
  }

  // ---------- classic 3-step builder ----------

  builderHtml() {
    const b = this._builder;
    const steps = [t('ch.build.step1'), t('ch.build.step2'), t('ch.build.step3')];
    const head = `<h4 class="rm--h">${esc(t('ch.build.title'))}</h4>
      <ol class="ch-steps">${steps.map((s, i) => `<li${i + 1 === b.step ? ' aria-current="step"' : ''}>${esc(s)}</li>`).join('')}</ol>`;
    if (b.step === 1) {
      return `${head}<div class="ch-templates">${Object.keys(TEMPLATES).map((k) => `
        <button type="button" class="ch-template" data-ch="template" data-arg="${k}">
          <b>${esc(t(`ch.tpl.${k}`))}</b><small>${esc(t(`ch.tpl.${k}Note`))}</small></button>`).join('')}</div>
        <button type="button" class="btn rm--btn rm--quiet btn--quiet" data-ch="build-cancel">${esc(t('ch.build.cancel'))}</button>`;
    }
    if (b.step === 2) {
      const r = b.rules;
      const problem = this.builderProblem();
      return `${head}
        <div class="ch-designer">
          <div class="ch-preview" data-ch-preview>${emblemSvg(r, { size: 96, label: r.title })}<b>${esc(r.title || t('ch.build.untitled'))}</b><small>${esc(goalsText(r))}</small></div>
          <form class="rm--form ch-form" data-ch-form="design">
            <label class="field">${esc(t('ch.build.name'))}<input class="input" name="title" maxlength="${TITLE_MAX_CHARS}" value="${esc(r.title)}" required></label>
            <label class="field">${esc(t('ch.build.description'))}<textarea class="input" name="description" rows="2" maxlength="${DESCRIPTION_MAX_BYTES}">${esc(r.description ?? '')}</textarea></label>
            <fieldset class="rm--choices"><legend>${esc(t('ch.build.sport'))}</legend>
              ${['cycling', 'running'].map((sp) => `<label class="rm--check" data-sport-only="${sp}"><input type="radio" name="sport" value="${sp}" ${r.sport === sp ? 'checked' : ''}> <span>${esc(t(`ch.sport.${sp}`))}</span></label>`).join('')}</fieldset>
            <fieldset class="rm--choices"><legend>${esc(t('ch.build.rim'))}</legend>
              ${TIERS.map((tier) => `<label class="rm--check"><input type="radio" name="tier" value="${tier}" ${r.tier === tier ? 'checked' : ''}> <span>${esc(t(`ch.tier.${tier}`))}</span></label>`).join('')}</fieldset>
            <fieldset class="rm--choices ch-shapes"><legend>${esc(t('ch.build.emblem'))}</legend>
              ${EMBLEMS.map((sh) => `<label class="ch-shape"><input type="radio" name="shape" value="${sh}" ${r.emblem.shape === sh ? 'checked' : ''} aria-label="${esc(t(`ch.shape.${sh}`))}">${emblemSvg({ tier: r.tier, emblem: { shape: sh, color: r.emblem.color } }, { size: 36 })}</label>`).join('')}
            </fieldset>
            <fieldset class="rm--choices ch-colors"><legend>${esc(t('ch.build.color'))}</legend>
              ${COLORS.map((c, i) => `<label class="ch-color" style="--c:${c}"><input type="radio" name="color" value="${c}" ${r.emblem.color === c ? 'checked' : ''} aria-label="${esc(t('ch.build.colorN', { n: i + 1 }))}"></label>`).join('')}</fieldset>
            ${Object.keys(b.goals).filter((k) => !(r.sport === 'running' && k === 'minCompliancePct')).map((k) => {
              const [min, max, step] = SLIDERS[/** @type {keyof typeof SLIDERS} */ (k)];
              return `<label class="field ch-slider"><span>${esc(t(`ch.slider.${k}`))} <b data-ch-val="${k}">${esc(sliderText(k, b.goals[k]))}</b></span>
                <input type="range" name="${k}" min="${min}" max="${max}" step="${step}" value="${b.goals[k]}"></label>`;
            }).join('')}
            ${problem ? `<p class="rm--note" role="alert">${esc(problem)}</p>` : ''}
            <div class="ch-actions">
              <button type="button" class="btn rm--btn rm--quiet btn--quiet" data-ch="build-back">${esc(t('ch.build.back'))}</button>
              <button type="submit" class="btn rm--btn" ${problem ? 'disabled' : ''}>${esc(t('ch.build.publish'))}</button>
            </div>
          </form>
        </div>`;
    }
    const done = b.result;
    return `${head}
      ${done.state === 'asked' ? `<p class="rm--note">${esc(t('ch.build.askedPhone'))}</p>` : `<p class="rm--note">${esc(t('ch.build.published'))}</p>${this.qrHtml(inviteLink(done.challenge.event), done.challenge.rules.title)}`}
      <button type="button" class="btn rm--btn" data-ch="build-cancel">${esc(t('ch.build.done'))}</button>`;
  }

  builderRules() {
    const b = this._builder;
    const goals = { ...b.goals };
    if (b.rules.sport === 'running') delete goals.minCompliancePct;
    if (goals.minClimbM === 0) delete goals.minClimbM;
    return { ...b.rules, ...(b.rules.description ? {} : { description: undefined }), ...goals };
  }

  builderProblem() {
    const r = this._builder.rules;
    if (!r.title.trim()) return t('ch.build.needName');
    if ([...r.title].length > TITLE_MAX_CHARS) return t('ch.build.nameTooLong', { n: TITLE_MAX_CHARS });
    if (r.description && bytes(r.description) > DESCRIPTION_MAX_BYTES) return t('ch.build.descTooLong');
    try { checkRules(this.cleanRules()); } catch { return t('ch.build.checkGoals'); }
    return '';
  }

  cleanRules() {
    const r = this.builderRules();
    /** @type {any} */
    const out = {};
    for (const [k, v] of Object.entries(r)) if (v !== undefined && v !== '') out[k] = v;
    out.title = String(out.title).trim();
    if (out.description) out.description = String(out.description).trim();
    if (!out.description) delete out.description;
    return out;
  }

  // ---------- Training Circles: Verify ----------

  circlesHtml() {
    const posts = this._circlePosts;
    const status = (/** @type {any} */ x) => {
      if (this._verified.has(x.key)) return `<span class="ch-tag">${esc(t('ch.verify.done'))}</span>`;
      if (x.result === 'ok') return `<button type="button" class="btn rm--btn" data-ch="verify" data-arg="${esc(x.key)}">${esc(t('ch.verify.button'))}</button>`;
      return `<span class="rm--note">${esc(t(`ch.verify.${x.result}`))}</span>`;
    };
    return `<h4 class="rm--h">${esc(t('ch.verify.title'))}</h4>
      <p class="rm--note">${esc(t('ch.verify.note'))}</p>
      ${posts === null ? `<button type="button" class="btn rm--btn rm--quiet btn--quiet" data-ch="circles-check">${esc(t('ch.verify.check'))}</button>`
        : posts.length ? `<ul class="rm--list">${posts.map((x) => `<li class="ch-row">
          <span class="ch-row__text"><b>${esc(challenges.definition(x.post.payload.claim.coordinate)?.rules.title ?? t('ch.unknownChallenge'))}</b>
          <small>${esc(t('ch.verify.by', { who: x.post.payload?.by || memberName(x.post.author), circle: shareCircles.get(x.post.circle)?.name ?? '' }))}</small></span>
          ${status(x)}</li>`).join('')}</ul>` : `<p class="rm--note">${esc(t('ch.verify.none'))}</p>`}`;
  }

  async checkCircles() {
    const me = daftBackend.identity.publicKey?.() ?? '';
    const out = [];
    for (const c of shareCircles.list().filter((x) => x.status === 'active')) {
      for (const post of await shareCircles.feed(c.id).catch(() => [])) {
        if (!post.payload?.claim || post.author === me) continue;
        out.push({ key: `${post.circle}:${post.post}`, post, result: await witnessing.check(post) });
      }
    }
    this._circlePosts = out;
  }

  // ---------- Trophy Case ----------

  trophyHtml() {
    const me = daftBackend.identity.publicKey?.() ?? '';
    const mine = challenges.awards({ athlete: me });
    const localUnpublished = (challenges.earned?.() ?? []).filter((e) => !e.publishedEventId);
    const groups = [['curated', 'ch.trophy.club'], ['peer_witnessed', 'ch.trophy.circle'], ['personal', 'ch.trophy.personal']];
    const shown = new Set(challenges.trophySelection?.() ?? this._trophyPick ?? []);
    if (!mine.length && !localUnpublished.length) {
      return `<h4 class="rm--h">${esc(t('ch.trophy.title'))}</h4><p class="rm--note">${esc(t('ch.trophy.none'))}</p>`;
    }
    return `<h4 class="rm--h">${esc(t('ch.trophy.title'))}</h4>
      ${groups.map(([trust, label]) => {
        const list = mine.filter((a) => a.trust === trust);
        const locals = trust === 'personal' ? localUnpublished : [];
        if (!list.length && !locals.length) return '';
        return `<h5 class="ch-sub">${esc(t(label))}</h5>
          <div class="ch-trophies">
            ${list.map((a) => this.awardHtml(a, trust === 'curated', shown.has(a.id))).join('')}
            ${locals.map((e) => this.localEarnedHtml(e)).join('')}
          </div>
          ${trust === 'curated' && list.length ? `<p class="rm--note">${esc(t('ch.trophy.pickNote', { n: TROPHY_MAX }))}</p>
            <button type="button" class="btn rm--btn" data-ch="trophy-publish" ${shown.size ? '' : 'disabled'}>${esc(t('ch.trophy.publish'))}</button>` : ''}`;
      }).join('')}`;
  }

  /** @param {any} e */
  localEarnedHtml(e) {
    const c = e.challenge;
    const title = c?.rules?.title ?? t('ch.unknownChallenge');
    const day = e.proof?.completed_at?.slice(0, 10) ?? '';
    const metric = proofHeadline(c ?? { tier: e.medal }, e.proof);
    return `<article class="ch-trophy">
      <div class="ch-trophy__head">
        ${emblemSvg({ tier: e.medal, emblem: c?.rules?.emblem }, { size: 48, label: title })}
        <div>
          <b>${esc(title)}</b>
          <small>${esc(t(`ch.tier.${e.medal}`))} · ${esc(day)} · ${esc(metric)}</small>
          <span class="ch-tag ch-tag--quiet">${esc(t('ch.done.earnedLocal', { medal: t(`ch.tier.${e.medal}`) }))}</span>
          ${e.earlierRules ? `<span class="ch-tag ch-tag--quiet">${esc(t('ch.earlierRules'))}</span>` : ''}
        </div>
        <button type="button" class="btn rm--btn" data-ch="publish-earned" data-arg="${esc(e.coordinate)}">${esc(t('ch.done.publishAward'))}</button>
      </div>
    </article>`;
  }

  /** @param {any} a @param {boolean} pickable @param {boolean} picked */
  awardHtml(a, pickable, picked) {
    const r = a.challenge?.rules ?? { title: t('ch.unknownChallenge'), tier: 'bronze' };
    const p = a.proof;
    const medal = p.medal ?? r.tier;
    const day = p.completed_at.slice(0, 10);
    const metric = proofHeadline(a.challenge ?? r, p);
    const row = (/** @type {string} */ k, /** @type {unknown} */ v) => (v === null || v === undefined ? '' : `<dt>${esc(t(k))}</dt><dd>${esc(v)}</dd>`);
    const clubName = clubs.nameOf(a.issuer) || undefined;
    return `<article class="ch-trophy">
      <div class="ch-trophy__head">${emblemSvg({ tier: medal, emblem: r.emblem }, { size: 48, label: r.title })}
        <div><b>${esc(r.title)}</b><small>${esc(t(`ch.tier.${medal}`))} · ${esc(day)} · ${esc(metric)}</small>
        ${a.earlierRules ? `<span class="ch-tag ch-tag--quiet">${esc(t('ch.earlierRules'))}</span>` : ''}
        ${a.trust === 'peer_witnessed' ? `<span class="ch-tag">${esc(t('ch.trophy.circleVerified', { n: a.witnesses.length }))}</span>` : a.trust === 'personal' ? `<span class="ch-tag ch-tag--quiet">${esc(t('ch.trophy.personalTag'))}</span>` : ''}</div>
        ${pickable ? `<label class="rm--check rm--small"><input type="checkbox" data-ch-pick="${esc(a.id)}" ${picked ? 'checked' : ''}> <span>${esc(t('ch.trophy.show'))}</span></label>` : ''}
      </div>
      <details class="ch-details"><summary>${esc(t('ch.details.title'))}</summary>
        <dl class="ch-dl">
          ${row('ch.details.duration', t('ch.unit.min', { n: Math.round(p.duration_s / 60) }))}
          ${row('ch.details.compliance', p.compliance_pct !== null ? t('ch.unit.pct', { n: p.compliance_pct }) : null)}
          ${row('ch.details.drift', p.cardiac_drift_pct !== null ? t('ch.unit.pct', { n: p.cardiac_drift_pct.toLocaleString() }) : null)}
          ${row('ch.details.wbal', p.min_w_bal_pct !== null ? t('ch.unit.pct', { n: p.min_w_bal_pct }) : null)}
          ${row('ch.details.distance', p.distance_m != null ? t('ch.unit.km', { n: (p.distance_m / 1000).toFixed(1) }) : null)}
          ${row('ch.details.climb', p.climb_m != null ? t('ch.unit.m', { n: p.climb_m }) : null)}
          ${row('ch.details.sessions', p.sessions ?? null)}
          ${row('ch.details.file', p.fit_sha256_prefix)}
          ${row('ch.details.club', a.trust === 'curated' ? t('ch.details.clubYes', { name: clubName || '' }) : t('ch.details.clubNo'))}
          ${row('ch.details.signed', t('ch.details.signedOk'))}
          ${row('ch.details.witnesses', a.witnesses.length ? a.witnesses.map((w) => memberName(w.pubkey)).join(', ') : t('ch.details.noWitnesses'))}
        </dl>
      </details>
    </article>`;
  }

  // ---------- events ----------

  /** @param {Event} e */
  onClick(e) {
    if (/** @type {HTMLElement} */ (e.target).closest?.('[data-vault-act]')) {
      handleVaultBannerClick(e).then(() => this.render());
      return;
    }
    const b = /** @type {HTMLElement | null} */ (/** @type {HTMLElement} */ (e.target).closest('[data-ch]'));
    if (!b) return;
    const arg = b.dataset.arg ?? '';
    switch (b.dataset.ch) {
      case 'tab': this._tab = /** @type {any} */ (TABS.includes(/** @type {any} */ (arg)) ? arg : 'active'); this._flash = ''; this.render(); return;
      case 'scan': this.startScan(); return;
      case 'scan-stop': this.stopScan(); return;
      case 'join-yes': this.run(async () => {
        const res = await challenges.acceptInvite(this._previewLink);
        this._preview = challenges.openInvite(this._previewLink);
        await this.refreshProgress();
        return res.type === 'club' ? t('ch.join.joinedNote', { name: res.club.card.name }) : t('ch.join.added');
      }); return;
      case 'join-def':
        challenges.joinChallenge(arg);
        this.refreshProgress();
        this.render();
        return;
      case 'leave':
        challenges.leaveChallenge(arg);
        this.render();
        return;
      case 'publish-earned':
        this.run(async () => {
          const how = await publishEarnedAward(arg);
          return how === 'asked' ? t('ch.done.asked') : t('ch.done.published');
        });
        return;
      case 'club-remove': clubs.unsubscribe(arg); this.say(t('ch.clubs.removed')); return;
      case 'qr': this._qrFor = this._qrFor === arg ? null : arg; this.render(); return;
      case 'details': this._detailsFor = this._detailsFor === arg ? null : arg; this.render(); return;
      case 'withdraw-ask': this._withdrawAsk = arg; this.render(); return;
      case 'withdraw-no': this._withdrawAsk = null; this.render(); return;
      case 'withdraw':
        this._withdrawAsk = null;
        withdrawChallenge(arg).then((how) => { this.say(t(how === 'asked' ? 'ch.withdrawAsked' : 'ch.withdrawn')); this.render(); }, (e) => this.say(e?.message ?? String(e)));
        return;
      case 'forget':
        forgetChallenge(arg).then(() => { this.say(t('ch.forgotten')); this.render(); }, (e) => this.say(e?.message ?? String(e)));
        return;
      case 'copy': navigator.clipboard?.writeText(arg).then(() => this.say(t('ch.qr.copied')), () => this.say(arg)); return;
      case 'print': this.printQr(b); return;
      case 'save-qr': exportQrSvg(b.closest('.ch-qr'), b.closest('.ch-qr')?.querySelector('b')?.textContent ?? ''); return;
      case 'studio': this._studio = true; this._editing = null; this._builder = null; this._flash = ''; this.render(); return;
      case 'edit': this._studio = true; this._editing = arg; this._builder = null; this._flash = ''; this.render(); return;
      case 'build': this._builder = { step: 1 }; this._studio = false; this._flash = ''; this.render(); return;
      case 'build-cancel': this._builder = null; this.render(); return;
      case 'build-back': this._builder.step = 1; this.render(); return;
      case 'template': {
        const tpl = TEMPLATES[/** @type {keyof typeof TEMPLATES} */ (arg)];
        this._builder = {
          step: 2,
          template: arg,
          goals: { ...tpl.goals },
          rules: { id: newChallengeId(), title: '', description: '', tier: 'bronze', sport: allowsSport(tpl.sport) ? tpl.sport : offeredSports()[0], emblem: { shape: 'hexagon', color: COLORS[0] } },
        };
        this.render();
        return;
      }
      case 'verify': {
        const x = this._circlePosts?.find((p) => p.key === arg);
        if (!x) return;
        this.run(async () => { const how = await verifyPost(x.post); this._verified.add(x.key); return how === 'asked' ? t('ch.verify.asked') : t('ch.verify.sent'); });
        return;
      }
      case 'circles-check': this.run(async () => { await this.checkCircles(); }); return;
      case 'trophy-publish': this.run(async () => {
        const ids = challenges.trophySelection?.() ?? this._trophyPick ?? [];
        const how = await publishTrophies([...ids]);
        return how === 'asked' ? t('ch.done.asked') : t('ch.trophy.published');
      }); return;
    }
  }

  /** @param {HTMLElement} b */
  printQr(b) {
    const qr = b.closest('.ch-qr');
    printQrElement(qr, qr?.querySelector('b')?.textContent ?? '');
  }

  /** @param {Event} e */
  onInput(e) {
    const el = /** @type {HTMLInputElement} */ (e.target);
    if (el.dataset.chPick) {
      const picked = new Set(challenges.trophySelection?.() ?? this._trophyPick ?? []);
      if (el.checked && picked.size >= TROPHY_MAX) { el.checked = false; this.say(t('ch.trophy.max', { n: TROPHY_MAX })); return; }
      if (el.checked) picked.add(el.dataset.chPick); else picked.delete(el.dataset.chPick);
      this._trophyPick = [...picked];
      challenges.setTrophySelection?.(this._trophyPick);
      const btn = /** @type {HTMLButtonElement | null} */ (this.querySelector('[data-ch="trophy-publish"]'));
      if (btn) btn.disabled = picked.size === 0;
      return;
    }
    const form = el.closest('[data-ch-form="design"]');
    if (!form || !this._builder) return;
    const b = this._builder;
    const name = el.name;
    if (name === 'title' || name === 'description') b.rules[name] = el.value;
    else if (name === 'sport' || name === 'tier') b.rules[name] = el.value;
    else if (name === 'shape') b.rules.emblem = { ...b.rules.emblem, shape: el.value };
    else if (name === 'color') b.rules.emblem = { ...b.rules.emblem, color: el.value };
    else if (name in b.goals) {
      b.goals[name] = Number(el.value);
      const out = this.querySelector(`[data-ch-val="${name}"]`);
      if (out) out.textContent = sliderText(name, b.goals[name]);
    }
    if (e.type === 'change' && ['sport', 'tier', 'shape', 'color'].includes(name)) { this.render(); return; }
    const preview = this.querySelector('[data-ch-preview]');
    if (preview) preview.innerHTML = `${emblemSvg(b.rules, { size: 96, label: b.rules.title })}<b>${esc(b.rules.title || t('ch.build.untitled'))}</b><small>${esc(goalsText(this.builderRules()))}</small>`;
    const submit = /** @type {HTMLButtonElement | null} */ (this.querySelector('[data-ch-form="design"] [type="submit"]'));
    if (submit) submit.disabled = !!this.builderProblem();
  }

  /** @param {Event} e */
  onSubmit(e) {
    const form = /** @type {HTMLFormElement} */ (e.target);
    e.preventDefault();
    const fd = new FormData(form);
    switch (form.dataset.chForm) {
      case 'open': this.open(String(fd.get('link') ?? '')); return;
      case 'club-card': this.run(async () => {
        const name = String(fd.get('name') ?? '').trim();
        const { link } = await challenges.createClub({ name });
        this._clubCard = { link, name };
      }); return;
      case 'design': {
        if (this.builderProblem()) return;
        const rules = this.cleanRules();
        this.run(async () => {
          const result = await publishChallenge(rules);
          this._builder = { ...this._builder, step: 3, result };
        });
      }
    }
  }
}

if (!customElements.get('challenges-panel')) customElements.define('challenges-panel', ChallengesPanel);
export { ChallengesPanel, goalsText };
