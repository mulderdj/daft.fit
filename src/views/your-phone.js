// @ts-check
//
// <your-phone>: Account, in the desktop app. The phone this profile is
// connected to: in step or not, what waits, what the phone allows (changed on
// the phone only), Sync now and Forget phone. Nothing without a phone.
//

import { desktopBridge } from '../daft-backend/phone-link.js';
import { xf } from '../functions.js';
import { onLocaleChange, t } from '../i18n/index.js';
import { confirmAction } from './confirm.js';
import { SCOPES, count, noticeText, when } from './phone-sync-copy.js';
import { esc } from './training/format.js';

/**
 * @typedef {import('../daft-backend/phone-connection.js').PhoneStatus} PhoneStatus
 * @typedef {import('../daft-backend/phone-queue.js').Notice} Notice
 * @typedef {{
 *   status(): Promise<PhoneStatus>, sync(): Promise<void>, forget(rider: string): Promise<void>,
 *   notices(rider: string): Promise<Notice[]>, clearNotices(rider: string): Promise<unknown>,
 * }} Phone
 */

/** @returns {Promise<Phone | null>} */
async function appPhone() {
  if (!desktopBridge()) return null;
  const { phoneConnection, phoneQueue } = await import('../daft-backend/phone-sync.js');
  return {
    status: phoneConnection.status, sync: phoneConnection.sync, forget: phoneConnection.forget,
    notices: phoneQueue.notices, clearNotices: phoneQueue.clearNotices,
  };
}

/** what is going on, and what to do about it @param {PhoneStatus} s @returns {string[]} */
function statusLines(s) {
  const waiting = s.waiting - s.restricted;
  const lines = [s.state === 'synced' && s.waiting ? '' : t(`yourPhone.state.${s.state}`)];
  if (s.state === 'revoked') return lines;
  if (waiting > 0) lines.push(count('yourPhone.waiting', waiting));
  if (s.restricted > 0) lines.push(count('yourPhone.restricted', s.restricted));
  return lines.filter(Boolean);
}

class YourPhone extends HTMLElement {
  constructor() {
    super();
    /** @type {Phone | null} set before connecting to replace the app's own (tests) */
    this.phone = null;
    /** @type {PhoneStatus | null} */
    this._status = null;
    /** @type {Notice[]} */
    this._notices = [];
    this._say = '';
    /** @type {AbortController | null} */
    this._abort = null;
    /** @type {(() => void) | null} */
    this._unsubLocale = null;
  }

  async connectedCallback() {
    this._abort = new AbortController();
    const signal = { signal: this._abort.signal };
    this.addEventListener('click', (e) => this._onClick(e), signal);
    xf.sub('phone-sync:status', () => this._load(), signal);
    xf.sub('phone-sync:notice', () => this._load(), signal);
    this._unsubLocale = onLocaleChange(() => this.render());
    try { this.phone ??= await appPhone(); } catch (e) { console.error(':your-phone', e); }
    await this._load();
  }

  disconnectedCallback() {
    this._abort?.abort();
    this._unsubLocale?.();
    this._unsubLocale = null;
  }

  async _load() {
    if (!this.phone) return;
    try {
      const status = await this.phone.status();
      this._notices = status.rider ? await this.phone.notices(status.rider) : [];
      this._status = status;
    } catch (e) {
      console.error(':your-phone', e);
    }
    this.render();
  }

  /** @param {Event} e */
  async _onClick(e) {
    const btn = /** @type {HTMLElement | null} */ (/** @type {Element} */ (e.target).closest('[data-yp-act]'));
    const rider = this._status?.rider;
    if (!btn || !rider || !this.phone) return;
    e.stopPropagation();
    const act = btn.dataset.ypAct;
    this._say = '';
    try {
      if (act === 'sync') await this.phone.sync();
      if (act === 'clear') await this.phone.clearNotices(rider);
      if (act === 'forget') {
        const waiting = this._status?.waiting ?? 0;
        const ok = await confirmAction({
          title: t('yourPhone.forgetTitle'),
          message: [t('yourPhone.forgetMessage'), waiting ? count('yourPhone.forgetWaiting', waiting) : ''].filter(Boolean).join(' '),
          confirmLabel: t('yourPhone.forget'), danger: true,
        });
        if (!ok) return;
        await this.phone.forget(rider);
      }
    } catch (err) {
      console.error(':your-phone', err);
      this._say = t('computers.failed');
    }
    await this._load();
  }

  render() {
    if (!this.isConnected) return;
    const s = this._status;
    this.hidden = !s?.rider;
    if (!s?.rider) { this.innerHTML = ''; return; }
    const mismatch = s.state === 'cert-mismatch';
    const usable = s.state !== 'revoked' && s.state !== 'pair-again' && !mismatch;
    const held = /** @type {HTMLElement | null} */ (this.contains(document.activeElement) ? document.activeElement : null)?.dataset.ypAct;
    this.innerHTML = `
      <h3 class="rm--h">${esc(t('yourPhone.title'))}</h3>
      <div role="${mismatch ? 'alert' : 'status'}"${mismatch ? ' class="rm--vault-banner"' : ''} data-yp-state="${esc(s.state)}">
        ${mismatch ? `<div class="rm--vault-head"><svg aria-hidden="true"><use href="#icon-lock"></use></svg><span>${esc(t('yourPhone.title'))}</span></div>` : ''}
        ${statusLines(s).map((l) => `<p class="rm--note">${esc(l)}</p>`).join('')}
        ${this._say ? `<p class="rm--note">${esc(this._say)}</p>` : ''}
      </div>
      <p class="rm--note" data-yp-last>${esc(s.lastSyncAt ? t('phoneSync.lastSync', { when: when(s.lastSyncAt) }) : t('phoneSync.notSynced'))}</p>
      ${usable ? `
      <dl class="pc--facts rm--allowed" data-yp-scopes>
        ${SCOPES.map(([scope, label]) => `<dt>${esc(t(label))}</dt><dd>${esc(t(scope === 'read' || s.scopes.includes(scope) ? 'yourPhone.on' : 'yourPhone.off'))}</dd>`).join('')}
      </dl>
      <p class="rm--note">${esc(t('yourPhone.scopesNote'))}</p>` : ''}
      ${this._notices.length ? `
      <div class="rm--log" data-yp-notices>
        <b>${esc(t('yourPhone.notices'))}</b>
        <ul class="list-reset">${[...this._notices].reverse().map((n) => `<li><span>${esc(noticeText(n))}</span> <small>${esc(when(n.at))}</small></li>`).join('')}</ul>
        <button type="button" class="btn rm--btn btn--quiet" data-yp-act="clear">${esc(t('yourPhone.clear'))}</button>
      </div>` : ''}
      <div class="rm--buttons">
        ${usable ? `<button type="button" class="btn rm--btn" data-yp-act="sync"${s.state === 'syncing' ? ' aria-disabled="true"' : ''}>${esc(t('yourPhone.sync'))}</button>` : ''}
        <button type="button" class="btn rm--btn btn--quiet" data-yp-act="forget">${esc(t('yourPhone.forget'))}</button>
      </div>`;
    if (held) /** @type {HTMLElement | null} */ (this.querySelector(`[data-yp-act="${held}"]`))?.focus();
  }
}

if (!customElements.get('your-phone')) customElements.define('your-phone', YourPhone);

export { YourPhone };
