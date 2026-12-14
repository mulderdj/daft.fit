// @ts-check
//
// <circles-panel>: Training circles (Phase 9), on You > Circles & clubs:
// invites, the circles with their members, new circle, join by link, and the
// rider's DAFT.fit ID to give to a circle's owner. What is shared, the
// servers and the backup are in Settings (<sharing-settings>,
// <account-backup>); requests from a computer in <phone-requests>.
//

import { daftBackend, shareCircles, sharing, peerRelays, follows } from '../daft-backend/index.js';
import { circleInviteUrl, parseCircleInviteUrl } from '../daft-protocol/circles.js';
import { t, onLocaleChange } from '../i18n/index.js';
import { xf } from '../functions.js';
import { takePendingDeepLink } from '../daft-backend/deep-links.js';
import { GROUPS } from './share-switches.js';
import { vaultBannerHtml, handleVaultBannerClick } from './vault-banner.js';
import { isPinned, notifiesFor, setCirclePref } from '../live-share.js';

/** @param {unknown} s */
function esc(s) {
  return String(s ?? '').replace(/[&<>"']/g, (c) => /** @type {Record<string, string>} */ ({
    '&': '&amp;',
    '<': '&lt;',
    '>': '&gt;',
    '"': '&quot;',
    "'": '&#39;',
  })[c] ?? c);
}

// What a circle sees: the switches, and two ways to set them at once. Distance,
// time and climbing always go along. The ride file carries the map and charts.
const RULES = /** @type {const} */ ([['announce', 'share.ruleAnnounce'], ['rides', 'share.ruleRides'], ['challenges', 'share.ruleChallenges']]);
const PRESETS = {
  coach: { power: true, hr: true, load: true, gps: true, file: true, notes: true, plan: true,
    cadence: true, speed: true, elevation: true, laps: true, dynamics: true, sensors: true, thresholds: true, gear: true },
  buddies: { power: false, hr: false, load: false, gps: true, file: true, notes: false,
    cadence: true, speed: true, elevation: true, laps: true, dynamics: false, sensors: false, thresholds: false, gear: true },
};

const short = (/** @type {string} */ pk) => `${pk.slice(0, 8)}…${pk.slice(-4)}`;

class CirclesPanel extends HTMLElement {
  connectedCallback() {
    this.abortController = new AbortController();
    const signal = { signal: this.abortController.signal };
    this._inviteOutput = '';
    this._inviteFor = '';
    this._flash = '';
    this._at = '';   // where the message goes: a circle's id, or 'new', 'join', 'sync', 'id'

    this.addEventListener('click', (e) => this.onClick(e), signal);
    this.addEventListener('submit', (e) => this.onSubmit(e), signal);
    this.addEventListener('change', (e) => this.onChange(e), signal);
    /** circles whose "What this circle sees" is open */
    this._open = new Set();
    this.addEventListener('toggle', (e) => {
      const id = /** @type {Element} */ (e.target).getAttribute?.('data-circle-sees');
      if (id) { if (/** @type {HTMLDetailsElement} */ (e.target).open) this._open.add(id); else this._open.delete(id); }
    }, { capture: true, ...signal });
    xf.sub('daft:identity', () => { this.render(); this.check(); }, signal);
    xf.sub('daft:vault-state', () => this.renderUnlessTyping(), signal);
    xf.sub('circles:changed', () => this.renderUnlessTyping(), signal);
    // A circle deep link only pre-fills the join field; joining needs an explicit tap.
    /** @type {string} */ this._pendingJoinLink = takePendingDeepLink('circle') ?? '';
    xf.sub('daft:deeplink', (/** @type {any} */ d) => {
      if (d?.kind !== 'circle' || !d.url) return;
      takePendingDeepLink('circle');
      this._pendingJoinLink = d.url;
      this.render();
    }, signal);
    this._offLocale = onLocaleChange(() => this.render());
    this.render();
    this.check();
  }

  /** Looks for invites and changes when the panel opens; quiet when there is nothing new. */
  async check() {
    if (!this.pubkey()) return;   // still starting: 'daft:identity' comes back here
    const fresh = await shareCircles.sync().catch(() => 0);
    if (fresh && this.isConnected) this.renderUnlessTyping();
  }

  /** not over something the rider is typing */
  renderUnlessTyping() {
    const typing = [...this.querySelectorAll('input[name]:not([type="checkbox"])')].some((i) => /** @type {HTMLInputElement} */ (i).value);
    if (!typing) this.render();
  }

  /** the rider's DAFT.fit ID; '' until their key is opened */
  pubkey() {
    try { return daftBackend.identity.ensureIdentity().pubkey; } catch { return ''; }
  }

  disconnectedCallback() {
    this.abortController?.abort();
    this._offLocale?.();
    this._offLocale = null;
  }

  /** @param {string} at @param {string} text */
  say(at, text) {
    this._at = at;
    this._flash = text;
    this.render();
  }

  /** @param {string} at */
  noteHtml(at) {
    return this._flash && this._at === at ? `<p class="rm--note" role="status"><b>${esc(this._flash)}</b></p>` : '';
  }

  /** @param {string} at @param {() => unknown} fn @param {string} [done] */
  async run(at, fn, done) {
    this._at = at;
    this._flash = '';
    try {
      await fn();
      if (done) this._flash = done;
    } catch (err) {
      this._flash = err instanceof Error ? err.message : String(err);
    }
    this.render();
  }

  /** @param {Event} e */
  async onClick(e) {
    if (await handleVaultBannerClick(e)) { this.render(); return; }
    const btn = /** @type {Element} */ (e.target).closest('[data-daft-act]');
    if (!btn) return;
    const act = btn.getAttribute('data-daft-act');
    const arg = btn.getAttribute('data-arg') ?? '';
    const [circle, who] = arg.split(':');

    switch (act) {
      case 'copy-pubkey': {
        const pk = daftBackend.identity.ensureIdentity().pubkey;
        await navigator.clipboard?.writeText(pk).catch(() => {});
        return this.say('id', t('rider.copiedPubkey'));
      }
      case 'circle-link': return this.run(circle, async () => {
        this._inviteOutput = '';
        this._inviteOutput = circleInviteUrl({ ...shareCircles.inviteLink(circle), relays: sharing.getEndpoints().relays });
        this._inviteFor = circle;
        await navigator.clipboard?.writeText(this._inviteOutput).catch(() => {});
      }, t('share.linkCopied'));
      case 'circle-approve': return this.run(circle, () => shareCircles.approve(circle, who), t('share.approved'));
      case 'circle-remove': return this.run(circle, () => shareCircles.remove(circle, who), t('share.removed'));
      case 'circle-leave': return this.run('sync', () => shareCircles.leave(circle), t('share.left'));
      case 'invite-accept': {
        const inv = shareCircles.invites().find((i) => i.circle === circle);
        return inv ? this.run(circle, () => shareCircles.accept(inv), t('share.asked')) : undefined;
      }
      case 'invite-decline': shareCircles.decline(circle); return this.render();
      case 'circle-admin': return this.run(circle, () => shareCircles.setAdmin(circle, who, btn.getAttribute('data-on') === '1'));
      case 'circle-preset': return this.run(circle, () => shareCircles.setCategories(circle, PRESETS[/** @type {'coach' | 'buddies'} */ (who)] ?? null));
      case 'circles-sync': return this.run('sync', () => shareCircles.sync(), t('share.checked'));
      case 'follow': {
        await follows.follow(circle, { label: btn.getAttribute('data-name') ?? '' }).catch(() => {});
        xf.dispatch('follows:changed', Date.now());
        xf.dispatch('ui:toast', { text: t('follow.followed'), duration: 2000 });
        return this.render();
      }
    }
  }

  /** a switch of what a circle sees @param {Event} e */
  onChange(e) {
    const el = /** @type {HTMLInputElement} */ (e.target);
    const rule = el.getAttribute?.('data-circle-rule');
    if (rule) {
      const [id, what] = rule.split(':');
      this.run(id, () => shareCircles.setRules(id, { [what]: el.value }));
      return;
    }
    const local = el.getAttribute?.('data-circle-local');
    if (local) {
      const [id, what] = local.split(':');
      setCirclePref(id, { [what]: el.checked });
      return;
    }
    const sw = el.getAttribute?.('data-circle-cat');
    if (!sw) return;
    const [circle, cat] = sw.split(':');
    this.run(circle, () => shareCircles.setCategories(circle, { [cat]: el.checked }));
  }

  /** @param {Event} e */
  async onSubmit(e) {
    e.preventDefault();
    const form = /** @type {HTMLFormElement} */ (e.target);
    const kind = form.getAttribute('data-daft-form');
    const fd = new FormData(form);

    if (kind === 'circle-new') {
      const name = String(fd.get('name') || '').trim();
      return this.run('new', () => shareCircles.create({ name, mutual: fd.get('mutual') === 'on' }), t('share.circleMade'));
    }

    if (kind === 'circle-join') {
      const inv = parseCircleInviteUrl(fd.get('link'));
      if (!inv) return this.say('join', t('share.linkBad'));
      // the owner's relays, so the request reaches them
      peerRelays.learn(inv.owner, inv.relays);
      return this.run('join', () => shareCircles.accept(inv), t('share.asked'));
    }

    if (kind === 'circle-invite') {
      const pk = String(fd.get('pubkey') || '').trim().toLowerCase();
      const id = String(form.getAttribute('data-arg'));
      return this.run(id, () => shareCircles.invite(id, pk), t('share.invited'));
    }
  }

  circlesHtml() {
    const me = daftBackend.identity.publicKey();
    const circles = shareCircles.list().filter((c) => c.status !== 'left');
    const invites = shareCircles.invites();
    const circle = (/** @type {any} */ c) => {
      const members = c.members.filter((/** @type {any} */ m) => m.status === 'member');
      const pending = c.members.filter((/** @type {any} */ m) => m.status === 'pending');
      const owner = c.role === 'owner';
      const admins = shareCircles.adminsOf?.(c.id) ?? [];
      return `<li class="rm--circle">
        <b>${esc(c.name)}</b> · ${esc(t(`share.circleStatus.${c.status}`))} · ${esc(t('share.members', { n: members.length }))}
        ${owner ? `<button type="button" class="btn rm--btn rm--quiet btn--quiet" data-daft-act="circle-link" data-arg="${esc(c.id)}">${esc(t('share.copyLink'))}</button>` : ''}
        ${!owner && c.status !== 'removed' ? `<button type="button" class="btn rm--btn rm--quiet btn--quiet" data-daft-act="circle-leave" data-arg="${esc(c.id)}">${esc(t('share.leave'))}</button>` : ''}
        ${owner && pending.length ? `<ul>${pending.map((/** @type {any} */ m) => `<li>${esc(t('share.waiting', { who: short(m.pubkey) }))}
          <button type="button" class="btn rm--btn" data-daft-act="circle-approve" data-arg="${esc(c.id)}:${esc(m.pubkey)}">${esc(t('share.approve'))}</button>
          <button type="button" class="btn rm--btn rm--quiet btn--quiet" data-daft-act="circle-remove" data-arg="${esc(c.id)}:${esc(m.pubkey)}">${esc(t('share.decline'))}</button></li>`).join('')}</ul>` : ''}
        ${owner ? `<ul>${members.filter((/** @type {any} */ m) => m.pubkey !== me).map((/** @type {any} */ m) => `<li>${esc(short(m.pubkey))}
          ${admins.includes(m.pubkey) ? `<span class="rm--tag">${esc(t('share.admin'))}</span>` : ''}
          <button type="button" class="btn rm--btn rm--quiet btn--quiet" data-daft-act="circle-admin" data-arg="${esc(c.id)}:${esc(m.pubkey)}" data-on="${admins.includes(m.pubkey) ? '0' : '1'}">${esc(t(admins.includes(m.pubkey) ? 'share.unAdmin' : 'share.makeAdmin'))}</button>
          <button type="button" class="btn rm--btn rm--quiet btn--quiet" data-daft-act="circle-remove" data-arg="${esc(c.id)}:${esc(m.pubkey)}">${esc(t('share.remove'))}</button></li>`).join('')}</ul>
          <form class="rm--form rm--inline" data-daft-form="circle-invite" data-arg="${esc(c.id)}">
            <input class="input" name="pubkey" placeholder="${esc(t('share.inviteKey'))}" pattern="[0-9a-fA-F]{64}" required>
            <button type="submit" class="btn rm--btn">${esc(t('share.invite'))}</button>
          </form>` : ''}
        ${c.status === 'active' ? this.followHtml(c) : ''}
        ${c.status === 'active' ? this.seesHtml(c) : ''}
        ${c.status === 'active' ? this.liveHtml(c) : ''}
        ${c.status === 'active' ? this.rulesHtml(c, owner, admins.includes(me)) : ''}
        ${this.noteHtml(c.id)}
        ${this._inviteOutput && this._inviteFor === c.id ? `<input class="input" readonly value="${esc(this._inviteOutput)}" aria-label="${esc(t('share.copyLink'))}">` : ''}
      </li>`;
    };
    return `
        <h4 class="rm--h">${esc(t('share.circlesTitle'))}</h4>
        ${invites.length ? `<ul class="rm--list">${invites.map((i) => `<li>${esc(t('share.invitedTo', { name: i.name || short(i.circle) }))}
          <button type="button" class="btn rm--btn" data-daft-act="invite-accept" data-arg="${esc(i.circle)}">${esc(t('share.join'))}</button>
          <button type="button" class="btn rm--btn rm--quiet btn--quiet" data-daft-act="invite-decline" data-arg="${esc(i.circle)}">${esc(t('share.decline'))}</button></li>`).join('')}</ul>` : ''}
        <ul class="rm--list">${circles.map(circle).join('')}</ul>
        <form class="rm--form rm--inline" data-daft-form="circle-new">
          <input class="input" name="name" maxlength="60" placeholder="${esc(t('share.circleName'))}" required>
          <label class="rm--check"><input type="checkbox" name="mutual" checked> <span>${esc(t('share.mutual'))}</span></label>
          <button type="submit" class="btn rm--btn">${esc(t('share.newCircle'))}</button>
        </form>
        ${this.noteHtml('new')}
        <form class="rm--form rm--inline" data-daft-form="circle-join">
          <input class="input" name="link" value="${esc(this._pendingJoinLink ?? '')}" placeholder="daftfit://circle?…" required aria-label="${esc(t('share.joinLink'))}">
          <button type="submit" class="btn rm--btn">${esc(t('share.join'))}</button>
        </form>
        ${this.noteHtml('join')}
        <button type="button" class="btn rm--btn rm--quiet btn--quiet" data-daft-act="circles-sync">${esc(t('share.check'))}</button>
        ${this.noteHtml('sync')}`;
  }

  /** Who may post what: the owner sets it, members read it. @param {any} c @param {boolean} owner @param {boolean} admin */
  rulesHtml(c, owner, admin) {
    const rules = shareCircles.rulesOf?.(c.id);
    if (!rules) return '';
    const id = esc(c.id);
    const who = (/** @type {string} */ v) => t(v === 'all' ? 'share.whoAll' : 'share.whoAdmins');
    return `<details class="rm--sees" data-circle-sees="${id}:rules" ${this._open.has(`${c.id}:rules`) ? 'open' : ''}>
      <summary>${esc(t('share.whoPosts'))}</summary>
      <p class="rm--note">${esc(t(owner ? 'share.rulesNote' : 'share.rulesByOwner'))}${!owner && admin ? ` ${esc(t('share.youAdmin'))}` : ''}</p>
      ${RULES.map(([what, label]) => owner
        ? `<label class="rm--rule"><span>${esc(t(label))}</span> <select class="input" data-circle-rule="${id}:${what}">
            ${['admins', 'all'].map((v) => `<option value="${v}" ${rules[what] === v ? 'selected' : ''}>${esc(who(v))}</option>`).join('')}</select></label>`
        : `<p class="rm--rule"><span>${esc(t(label))}</span> <b>${esc(who(rules[what]))}</b></p>`).join('')}
      ${owner
        ? `<label class="rm--rule"><span>${esc(t('share.ruleLive'))}</span> <select class="input" data-circle-rule="${id}:live">
            ${['normal', 'coach'].map((v) => `<option value="${v}" ${(rules.live ?? 'normal') === v ? 'selected' : ''}>${esc(t(v === 'coach' ? 'share.liveCoach' : 'share.liveNormal'))}</option>`).join('')}</select></label>`
        : `<p class="rm--rule"><span>${esc(t('share.ruleLive'))}</span> <b>${esc(t(rules.live === 'coach' ? 'share.liveCoach' : 'share.liveNormal'))}</b></p>`}
    </details>`;
  }

  /** The members, with Follow for those not followed yet (their public rides then show on Feed). @param {any} c */
  followHtml(c) {
    /** @type {{pubkey: string, name: string}[]} */
    let list = [];
    try { list = shareCircles.memberNames(c.id); } catch { return ''; }
    if (!list.length) return '';
    const followed = new Set(daftBackend.getFollows().map((/** @type {{pubkey: string}} */ f) => f.pubkey));
    const id = esc(c.id);
    return `<details class="rm--sees" data-circle-sees="${id}:members" ${this._open.has(`${c.id}:members`) ? 'open' : ''}>
      <summary>${esc(t('follow.members'))}</summary>
      <ul class="rm--list">${list.map((m) => `<li>${esc(m.name || short(m.pubkey))}
        ${followed.has(m.pubkey)
          ? `<span class="rm--tag">${esc(t('follow.following'))}</span>`
          : `<button type="button" class="btn rm--btn rm--quiet btn--quiet" data-daft-act="follow" data-arg="${esc(m.pubkey)}" data-name="${esc(m.name || '')}">${esc(t('follow.follow'))}</button>`}</li>`).join('')}</ul>
    </details>`;
  }

  /** Pin and live notifications: on this device only, never sent to members. @param {any} c */
  liveHtml(c) {
    const id = esc(c.id);
    return `<div class="rm--circle-prefs">
      <label class="rm--check"><input type="checkbox" data-circle-local="${id}:pinned" ${isPinned(c.id) ? 'checked' : ''}> <span>${esc(t('circles.pin'))}</span></label>
      <label class="rm--check"><input type="checkbox" data-circle-local="${id}:notify" ${notifiesFor(c.id) ? 'checked' : ''}> <span>${esc(t('beacon.notifyToggle'))}</span></label>
    </div>`;
  }

  /** What this circle sees: for the rider's own rides. @param {any} c */
  seesHtml(c) {
    const now = shareCircles.categoriesOf?.(c.id);
    if (!now) return '';
    const id = esc(c.id);
    const check = (/** @type {string} */ cat, /** @type {string} */ label) =>
      `<label class="rm--check"><input type="checkbox" data-circle-cat="${id}:${cat}" ${now[cat] ? 'checked' : ''}> <span>${esc(t(label))}</span></label>`;
    return `<details class="rm--sees" data-circle-sees="${id}" ${this._open.has(c.id) ? 'open' : ''}>
      <summary>${esc(t('share.circleSees'))}</summary>
      <p class="rm--note">${esc(t(c.categories ? 'share.circleOwn' : 'share.circleDefault'))} ${esc(t('share.catsNote'))}</p>
      ${check('file', 'share.catFile')}
      ${GROUPS.map((g) => `<p class="rm--group-title">${esc(t(g.label))}</p>${g.cats.map(([cat, label]) => check(cat, label)).join('')}`).join('')}
      <div class="cluster">
        <button type="button" class="btn rm--btn" data-daft-act="circle-preset" data-arg="${id}:coach">${esc(t('share.presetCoach'))}</button>
        <button type="button" class="btn rm--btn" data-daft-act="circle-preset" data-arg="${id}:buddies">${esc(t('share.presetBuddies'))}</button>
        ${c.categories ? `<button type="button" class="btn rm--btn rm--quiet btn--quiet" data-daft-act="circle-preset" data-arg="${id}:default">${esc(t('share.useDefault'))}</button>` : ''}
      </div>
    </details>`;
  }

  render() {
    const pubkey = this.pubkey();
    this.innerHTML = `
      <div class="daft-box">
        ${vaultBannerHtml()}
        ${this.circlesHtml()}
        ${pubkey ? `<p class="rm--note">
          ${esc(t('rider.daftPubkey'))} <code>${esc(pubkey.slice(0, 16))}…${esc(pubkey.slice(-8))}</code>
          <button type="button" class="btn rm--btn rm--quiet btn--quiet" data-daft-act="copy-pubkey">${esc(t('rider.copyFullHex'))}</button>
        </p>` : ''}
        ${this.noteHtml('id')}
      </div>
    `;
  }
}

if (!customElements.get('circles-panel')) {
  customElements.define('circles-panel', CirclesPanel);
}

export { CirclesPanel };
