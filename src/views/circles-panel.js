// @ts-check
//
// <circles-panel>: Training circles (Phase 9), on You > Circles & clubs:
// invites, the circles with their members, new circle, join by link, and the
// rider's DAFT.fit ID to give to a circle's owner. What is shared, the
// servers and the backup are in Settings (<sharing-settings>,
// <account-backup>); requests from a computer in <phone-requests>.
//

import { daftBackend, shareCircles } from '../daft-backend/index.js';
import { circleInviteUrl, parseCircleInviteUrl } from '../daft-protocol/circles.js';
import { t, onLocaleChange } from '../i18n/index.js';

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

const short = (/** @type {string} */ pk) => `${pk.slice(0, 8)}…${pk.slice(-4)}`;

class CirclesPanel extends HTMLElement {
  connectedCallback() {
    this.abortController = new AbortController();
    const signal = { signal: this.abortController.signal };
    this._inviteOutput = '';
    this._flash = '';

    this.addEventListener('click', (e) => this.onClick(e), signal);
    this.addEventListener('submit', (e) => this.onSubmit(e), signal);
    this._offLocale = onLocaleChange(() => this.render());
    this.render();
  }

  disconnectedCallback() {
    this.abortController?.abort();
    this._offLocale?.();
    this._offLocale = null;
  }

  /** @param {string} text */
  say(text) {
    this._flash = text;
    this.render();
  }

  /** @param {() => Promise<unknown>} fn @param {string} [done] */
  async run(fn, done) {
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
    const btn = /** @type {Element} */ (e.target).closest('[data-daft-act]');
    if (!btn) return;
    const act = btn.getAttribute('data-daft-act');
    const arg = btn.getAttribute('data-arg') ?? '';
    const [circle, who] = arg.split(':');

    switch (act) {
      case 'copy-pubkey': {
        const pk = daftBackend.identity.ensureIdentity().pubkey;
        await navigator.clipboard?.writeText(pk).catch(() => {});
        return this.say(t('rider.copiedPubkey'));
      }
      case 'circle-link': {
        this._inviteOutput = circleInviteUrl(shareCircles.inviteLink(circle));
        await navigator.clipboard?.writeText(this._inviteOutput).catch(() => {});
        return this.say(t('share.linkCopied'));
      }
      case 'circle-approve': return this.run(() => shareCircles.approve(circle, who), t('share.approved'));
      case 'circle-remove': return this.run(() => shareCircles.remove(circle, who), t('share.removed'));
      case 'circle-leave': return this.run(() => shareCircles.leave(circle), t('share.left'));
      case 'invite-accept': {
        const inv = shareCircles.invites().find((i) => i.circle === circle);
        return inv ? this.run(() => shareCircles.accept(inv), t('share.asked')) : undefined;
      }
      case 'invite-decline': shareCircles.decline(circle); return this.render();
      case 'circles-sync': return this.run(() => shareCircles.sync(), t('share.checked'));
    }
  }

  /** @param {Event} e */
  async onSubmit(e) {
    e.preventDefault();
    const form = /** @type {HTMLFormElement} */ (e.target);
    const kind = form.getAttribute('data-daft-form');
    const fd = new FormData(form);

    if (kind === 'circle-new') {
      const name = String(fd.get('name') || '').trim();
      return this.run(() => shareCircles.create({ name, mutual: fd.get('mutual') === 'on' }), t('share.circleMade'));
    }

    if (kind === 'circle-join') {
      const inv = parseCircleInviteUrl(fd.get('link'));
      if (!inv) return this.say(t('share.linkBad'));
      return this.run(() => shareCircles.accept(inv), t('share.asked'));
    }

    if (kind === 'circle-invite') {
      const pk = String(fd.get('pubkey') || '').trim().toLowerCase();
      return this.run(() => shareCircles.invite(String(form.getAttribute('data-arg')), pk), t('share.invited'));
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
      return `<li class="rm--circle">
        <b>${esc(c.name)}</b> · ${esc(t(`share.circleStatus.${c.status}`))} · ${esc(t('share.members', { n: members.length }))}
        ${owner ? `<button type="button" class="btn rm--btn rm--quiet btn--quiet" data-daft-act="circle-link" data-arg="${esc(c.id)}">${esc(t('share.copyLink'))}</button>` : ''}
        ${!owner && c.status !== 'removed' ? `<button type="button" class="btn rm--btn rm--quiet btn--quiet" data-daft-act="circle-leave" data-arg="${esc(c.id)}">${esc(t('share.leave'))}</button>` : ''}
        ${owner && pending.length ? `<ul>${pending.map((/** @type {any} */ m) => `<li>${esc(t('share.waiting', { who: short(m.pubkey) }))}
          <button type="button" class="btn rm--btn" data-daft-act="circle-approve" data-arg="${esc(c.id)}:${esc(m.pubkey)}">${esc(t('share.approve'))}</button>
          <button type="button" class="btn rm--btn rm--quiet btn--quiet" data-daft-act="circle-remove" data-arg="${esc(c.id)}:${esc(m.pubkey)}">${esc(t('share.decline'))}</button></li>`).join('')}</ul>` : ''}
        ${owner ? `<ul>${members.filter((/** @type {any} */ m) => m.pubkey !== me).map((/** @type {any} */ m) => `<li>${esc(short(m.pubkey))}
          <button type="button" class="btn rm--btn rm--quiet btn--quiet" data-daft-act="circle-remove" data-arg="${esc(c.id)}:${esc(m.pubkey)}">${esc(t('share.remove'))}</button></li>`).join('')}</ul>
          <form class="rm--form rm--inline" data-daft-form="circle-invite" data-arg="${esc(c.id)}">
            <input class="input" name="pubkey" placeholder="${esc(t('share.inviteKey'))}" pattern="[0-9a-fA-F]{64}" required>
            <button type="submit" class="btn rm--btn">${esc(t('share.invite'))}</button>
          </form>` : ''}
      </li>`;
    };
    return `
        <h4 class="rm--h">${esc(t('share.circlesTitle'))}</h4>
        ${invites.length ? `<ul class="rm--list">${invites.map((i) => `<li>${esc(t('share.invitedTo', { name: i.name || short(i.circle) }))}
          <button type="button" class="btn rm--btn" data-daft-act="invite-accept" data-arg="${esc(i.circle)}">${esc(t('share.join'))}</button>
          <button type="button" class="btn rm--btn rm--quiet btn--quiet" data-daft-act="invite-decline" data-arg="${esc(i.circle)}">${esc(t('share.decline'))}</button></li>`).join('')}</ul>` : ''}
        <ul class="rm--list">${circles.map(circle).join('')}</ul>
        ${this._inviteOutput ? `<input class="input" readonly value="${esc(this._inviteOutput)}" aria-label="${esc(t('share.copyLink'))}">` : ''}
        <form class="rm--form rm--inline" data-daft-form="circle-new">
          <input class="input" name="name" maxlength="60" placeholder="${esc(t('share.circleName'))}" required>
          <label class="rm--check"><input type="checkbox" name="mutual" checked> <span>${esc(t('share.mutual'))}</span></label>
          <button type="submit" class="btn rm--btn">${esc(t('share.newCircle'))}</button>
        </form>
        <form class="rm--form rm--inline" data-daft-form="circle-join">
          <input class="input" name="link" placeholder="daftfit://circle?…" required aria-label="${esc(t('share.joinLink'))}">
          <button type="submit" class="btn rm--btn">${esc(t('share.join'))}</button>
        </form>
        <button type="button" class="btn rm--btn rm--quiet btn--quiet" data-daft-act="circles-sync">${esc(t('share.check'))}</button>`;
  }

  render() {
    const id = daftBackend.identity.ensureIdentity();
    this.innerHTML = `
      <div class="daft-box">
        ${this._flash ? `<p class="rm--note" role="status"><b>${esc(this._flash)}</b></p>` : ''}
        ${this.circlesHtml()}
        <p class="rm--note">
          ${esc(t('rider.daftPubkey'))} <code>${esc(id.pubkey.slice(0, 16))}…${esc(id.pubkey.slice(-8))}</code>
          <button type="button" class="btn rm--btn rm--quiet btn--quiet" data-daft-act="copy-pubkey">${esc(t('rider.copyFullHex'))}</button>
        </p>
      </div>
    `;
  }
}

if (!customElements.get('circles-panel')) {
  customElements.define('circles-panel', CirclesPanel);
}

export { CirclesPanel };
