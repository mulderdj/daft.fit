// @ts-check
//
// <challenges-panel>: Clubs, Challenges, the builder, Verify in Training
// Circles and the Trophy Case (Phase 9b Batch 3).
//
// Plain words on every line: clubs, challenges, Invite QR, DAFT.fit ID. No
// keys, event kinds or server names. A club counts only because the rider
// added it; removing it never deletes a ride.

import { xf } from '../functions.js';
import jsQR from 'jsqr';
import { challenges, clubs, shareCircles, witnessing, daftBackend } from '../daft-backend/index.js';
import { inviteLink, TITLE_MAX_CHARS, DESCRIPTION_MAX_BYTES, EMBLEMS, checkRules } from '../daft-protocol/challenges.js';
import { renderQrSvg } from '../daft-backend/qr-code.js';
import { platform } from '../platform/index.js';
import { t, onLocaleChange } from '../i18n/index.js';
import { emblemSvg } from './emblem.js';
import { proofHeadline } from './challenge-check.js';
import { publishChallenge, verifyPost, signRequestsHere } from './challenge-actions.js';
import { newChallengeId } from '../daft-backend/challenges.js';

/** @param {unknown} s */
const esc = (s) => String(s ?? '').replace(/[&<>"']/g, (c) => /** @type {Record<string, string>} */ ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' })[c] ?? c);
const short = (/** @type {string} */ pk) => `${pk.slice(0, 8)}…${pk.slice(-4)}`;
const COLORS = ['#d4a017', '#e4572e', '#2e86de', '#27ae60', '#8e44ad', '#ecf0f1'];
const TIERS = /** @type {const} */ (['bronze', 'silver', 'gold']);
const TROPHY_MAX = 4;
const SCAN_EVERY_MS = 250;

/** Goal templates: the sliders each one shows. */
const TEMPLATES = {
  distance: { sport: 'cycling', goals: { minDistanceM: 60_000, minClimbM: 800 } },
  pacing: { sport: 'cycling', goals: { minDurationS: 5400, minCompliancePct: 85, maxDriftTenths: 50 } },
  block: { sport: 'cycling', goals: { minSessions: 4, windowDays: 28, minDurationS: 3600 } },
};
/** slider: [min, max, step, unit scale] */
const SLIDERS = {
  minDistanceM: [10_000, 300_000, 5_000],
  minClimbM: [0, 5_000, 100],
  minDurationS: [1_200, 14_400, 300],
  minCompliancePct: [60, 100, 1],
  maxDriftTenths: [20, 100, 5],
  minSessions: [2, 30, 1],
  windowDays: [7, 84, 7],
};

/** What a challenge asks, in one line. @param {any} r */
function goalsText(r) {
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
    /** @type {any} */ this._builder = null;
    /** @type {any[] | null} */ this._circlePosts = null;
    this._verified = new Set();
    /** @type {any[]} */ this._requests = [];
    /** @type {any} */ this._clubCard = null;
    this.addEventListener('click', (e) => this.onClick(e), signal);
    this.addEventListener('submit', (e) => this.onSubmit(e), signal);
    this.addEventListener('input', (e) => this.onInput(e), signal);
    this.addEventListener('change', (e) => this.onInput(e), signal);
    xf.sub('challenges:changed', () => this.render(), signal);
    xf.sub('sign:requested', () => this.loadRequests(), signal);
    this._offLocale = onLocaleChange(() => this.render());
    this.render();
    this.loadRequests();
  }

  disconnectedCallback() {
    this.abort?.abort();
    this._offLocale?.();
    this.stopScan();
  }

  async loadRequests() {
    if (!platform.android) return;
    const { signRequests } = await import('../daft-backend/phone-service.js');
    this._requests = await signRequests().catch(() => []);
    this.render();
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
    if (this._builder) { this.innerHTML = this.flashHtml() + this.builderHtml(); return; }
    this.innerHTML = `${this.flashHtml()}
      ${this.requestsHtml()}
      ${this.joinHtml()}
      ${this.clubsHtml()}
      ${this.challengesHtml()}
      ${this.circlesHtml()}
      ${this.trophyHtml()}`;
  }

  flashHtml() {
    return this._flash ? `<p class="rm--flash" role="status">${esc(this._flash)}</p>` : '';
  }

  // ---------- requests from a paired computer (phone) ----------

  requestsHtml() {
    if (!platform.android || !this._requests.length) return '';
    const what = (/** @type {any} */ r) => r.type === 'challenge' ? t('ch.req.challenge', { title: r.rules?.title ?? '' })
      : r.type === 'claim' ? t('ch.req.claim', { title: challenges.definition(r.coordinate)?.rules.title ?? t('ch.unknownChallenge') })
      : t('ch.req.witness');
    return `<h4 class="rm--h">${esc(t('ch.req.title'))}</h4>
      <ul class="rm--list">${this._requests.map((r) => `<li>${esc(what(r))}
        <button type="button" class="btn rm--btn" data-ch="req-yes" data-arg="${esc(r.id)}">${esc(t('ch.req.confirm'))}</button>
        <button type="button" class="btn rm--btn rm--quiet btn--quiet" data-ch="req-no" data-arg="${esc(r.id)}">${esc(t('ch.req.decline'))}</button></li>`).join('')}</ul>`;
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
      const r = p.challenge.rules;
      card = `<div class="ch-card ch-join">
        ${emblemSvg(r, { size: 56, label: r.title })}
        <div class="ch-card__body"><b>${esc(r.title)}</b><span class="rm--note">${esc(t(`ch.tier.${r.tier}`))} · ${esc(goalsText(r))}</span>
          <span class="rm--note">${esc(clubs.isClub(p.challenge.issuer) ? t('ch.join.fromYourClub') : t('ch.join.notFromClub'))}</span></div>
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
      </div>
    </div>`;
  }

  // ---------- challenges ----------

  challengesHtml() {
    const defs = challenges.definitions();
    const me = daftBackend.identity.publicKey?.() ?? '';
    return `<h4 class="rm--h">${esc(t('ch.list.title'))}</h4>
      ${defs.length ? `<ul class="rm--list">${defs.map((c) => `<li class="ch-row">
        ${emblemSvg(c.rules, { size: 36 })}
        <span class="ch-row__text"><b>${esc(c.rules.title)}</b><small>${esc(t(`ch.tier.${c.rules.tier}`))} · ${esc(goalsText(c.rules))}</small>
          <small>${esc(c.issuer === me ? t('ch.list.yours') : clubs.isClub(c.issuer) ? t('ch.list.club', { name: clubs.list().find((x) => x.pubkey === c.issuer)?.name || '' }) : t('ch.list.other'))}</small></span>
        <button type="button" class="btn rm--btn rm--quiet btn--quiet" data-ch="qr" data-arg="${esc(c.coordinate)}">${esc(t('ch.qr.show'))}</button>
        ${this._qrFor === c.coordinate ? this.qrHtml(inviteLink(c.event), c.rules.title) : ''}</li>`).join('')}</ul>` : `<p class="rm--note">${esc(t('ch.list.none'))}</p>`}
      <button type="button" class="btn rm--btn" data-ch="build">${esc(t('ch.build.new'))}</button>`;
  }

  // ---------- builder ----------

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
              ${['cycling', 'running'].map((sp) => `<label class="rm--check"><input type="radio" name="sport" value="${sp}" ${r.sport === sp ? 'checked' : ''}> <span>${esc(t(`ch.sport.${sp}`))}</span></label>`).join('')}</fieldset>
            <fieldset class="rm--choices"><legend>${esc(t('ch.build.rim'))}</legend>
              ${TIERS.map((tier) => `<label class="rm--check"><input type="radio" name="tier" value="${tier}" ${r.tier === tier ? 'checked' : ''}> <span>${esc(t(`ch.tier.${tier}`))}</span></label>`).join('')}</fieldset>
            <fieldset class="rm--choices ch-shapes"><legend>${esc(t('ch.build.emblem'))}</legend>
              ${EMBLEMS.map((sh) => `<label class="ch-shape"><input type="radio" name="shape" value="${sh}" ${r.emblem.shape === sh ? 'checked' : ''} aria-label="${esc(t(`ch.shape.${sh}`))}">${emblemSvg({ tier: r.tier, emblem: { shape: sh, color: r.emblem.color } }, { size: 36 })}</label>`).join('')}</fieldset>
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

  /** The rules as the builder has them now. */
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
          <small>${esc(t('ch.verify.by', { who: short(x.post.author), circle: shareCircles.get(x.post.circle)?.name ?? '' }))}</small></span>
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
    const groups = [['curated', 'ch.trophy.club'], ['peer_witnessed', 'ch.trophy.circle'], ['personal', 'ch.trophy.personal']];
    const shown = new Set(this._trophyPick ?? []);
    return `<h4 class="rm--h">${esc(t('ch.trophy.title'))}</h4>
      ${mine.length ? groups.map(([trust, label]) => {
        const list = mine.filter((a) => a.trust === trust);
        if (!list.length) return '';
        return `<h5 class="ch-sub">${esc(t(label))}</h5><div class="ch-trophies">${list.map((a) => this.awardHtml(a, trust === 'curated', shown.has(a.id))).join('')}</div>
          ${trust === 'curated' ? `<p class="rm--note">${esc(t('ch.trophy.pickNote', { n: TROPHY_MAX }))}</p>
            <button type="button" class="btn rm--btn" data-ch="trophy-publish" ${shown.size ? '' : 'disabled'}>${esc(t('ch.trophy.publish'))}</button>` : ''}`;
      }).join('') : `<p class="rm--note">${esc(t('ch.trophy.none'))}</p>`}`;
  }

  /** @param {any} a @param {boolean} pickable @param {boolean} picked */
  awardHtml(a, pickable, picked) {
    const r = a.challenge?.rules ?? { title: t('ch.unknownChallenge'), tier: 'bronze' };
    const p = a.proof;
    const day = p.completed_at.slice(0, 10);
    const metric = proofHeadline(a.challenge?.rules, p);
    const row = (/** @type {string} */ k, /** @type {unknown} */ v) => (v === null || v === undefined ? '' : `<dt>${esc(t(k))}</dt><dd>${esc(v)}</dd>`);
    const clubName = clubs.list().find((c) => c.pubkey === a.issuer)?.name;
    return `<article class="ch-trophy">
      <div class="ch-trophy__head">${emblemSvg(r, { size: 48, label: r.title })}
        <div><b>${esc(r.title)}</b><small>${esc(t(`ch.tier.${r.tier}`))} · ${esc(day)} · ${esc(metric)}</small>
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
          ${row('ch.details.witnesses', a.witnesses.length ? a.witnesses.map((w) => short(w.pubkey)).join(', ') : t('ch.details.noWitnesses'))}
        </dl>
      </details>
    </article>`;
  }

  // ---------- events ----------

  /** @param {Event} e */
  onClick(e) {
    const b = /** @type {HTMLElement | null} */ (/** @type {HTMLElement} */ (e.target).closest('[data-ch]'));
    if (!b) return;
    const arg = b.dataset.arg ?? '';
    switch (b.dataset.ch) {
      case 'scan': this.startScan(); return;
      case 'scan-stop': this.stopScan(); return;
      case 'join-yes': this.run(async () => {
        const res = await challenges.acceptInvite(this._previewLink);
        this._preview = challenges.openInvite(this._previewLink);
        return res.type === 'club' ? t('ch.join.joinedNote', { name: res.club.card.name }) : t('ch.join.added');
      }); return;
      case 'club-remove': clubs.unsubscribe(arg); this.say(t('ch.clubs.removed')); return;
      case 'qr': this._qrFor = this._qrFor === arg ? null : arg; this.render(); return;
      case 'copy': navigator.clipboard?.writeText(arg).then(() => this.say(t('ch.qr.copied')), () => this.say(arg)); return;
      case 'print': this.printQr(b); return;
      case 'build': this._builder = { step: 1 }; this._flash = ''; this.render(); return;
      case 'build-cancel': this._builder = null; this.render(); return;
      case 'build-back': this._builder.step = 1; this.render(); return;
      case 'template': {
        const tpl = TEMPLATES[/** @type {keyof typeof TEMPLATES} */ (arg)];
        this._builder = { step: 2, template: arg, goals: { ...tpl.goals },
          rules: { id: newChallengeId(), title: '', description: '', tier: 'bronze', sport: tpl.sport, emblem: { shape: 'hexagon', color: COLORS[0] } } };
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
      case 'trophy-publish': this.run(async () => { await challenges.publishTrophyCase([...(this._trophyPick ?? [])]); return t('ch.trophy.published'); }); return;
      case 'req-yes': this.run(async () => {
        const req = this._requests.find((r) => r.id === arg);
        const res = await (await signRequestsHere()).confirm(req);
        await this.loadRequests();
        return res.type === 'claim' && !res.passed ? t('ch.req.notMet') : t('ch.req.done');
      }); return;
      case 'req-no': this.run(async () => {
        await (await signRequestsHere()).decline({ id: arg });
        await this.loadRequests();
      }); return;
    }
  }

  /** @param {HTMLElement} b */
  printQr(b) {
    const qr = b.closest('.ch-qr');
    const w = window.open('', '_blank', 'noopener=no');
    if (!qr || !w) return;
    w.document.write(`<!doctype html><title>${esc(t('ch.qr.print'))}</title><body style="margin:0;display:grid;place-items:center;min-height:100vh;font:600 20px system-ui">${qr.querySelector('.ch-qr__code')?.innerHTML ?? ''}<p>${esc(qr.querySelector('b')?.textContent ?? '')}</p></body>`);
    w.document.close();
    w.print();
  }

  /** @param {Event} e */
  onInput(e) {
    const el = /** @type {HTMLInputElement} */ (e.target);
    if (el.dataset.chPick) {
      const picked = new Set(this._trophyPick ?? []);
      if (el.checked && picked.size >= TROPHY_MAX) { el.checked = false; this.say(t('ch.trophy.max', { n: TROPHY_MAX })); return; }
      if (el.checked) picked.add(el.dataset.chPick); else picked.delete(el.dataset.chPick);
      this._trophyPick = [...picked];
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
    // re-render only on a choice that changes the form; typing and sliding keep focus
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

customElements.define('challenges-panel', ChallengesPanel);
export { ChallengesPanel, goalsText };
