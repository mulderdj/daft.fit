// @ts-check
//
// <connected-computers>: Account, in the Android app. The computers the rider
// allowed: whether each is connected, what it may do (changed only here), and
// Revoke. The gate itself is in phone-host.js and phone-grants.js.
//

import { xf } from '../functions.js';
import { onLocaleChange, t } from '../i18n/index.js';
import { confirmAction } from './confirm.js';
import { SCOPES, kind, when } from './phone-sync-copy.js';
import { esc } from './training/format.js';

const LOG_LINES = 30;

/**
 * @typedef {import('../daft-backend/phone-grants.js').StoredGrant} StoredGrant
 * @typedef {import('../daft-backend/phone-grants.js').LogEntry} LogEntry
 * @typedef {{
 *   grants(): StoredGrant[], connected(): string | null, log(): LogEntry[],
 *   offline(): string | null, allowNetwork(): Promise<boolean>,
 *   setScopes(id: string, scopes: string[]): Promise<unknown>, revoke(id: string): Promise<void>,
 * }} Computers
 */

/** @returns {Promise<Computers>} */
async function appComputers() {
  const { phoneGrants, phoneHost, riderPubkey } = await import('../daft-backend/phone-service.js');
  const host = phoneHost();
  return {
    grants: () => phoneGrants.list(riderPubkey()),
    connected: () => host.connected,
    log: () => phoneGrants.entries(),
    offline: () => host.offline,
    allowNetwork: () => host.serve({ ask: true }),
    setScopes: (id, scopes) => host.setScopes(id, scopes),
    revoke: (id) => host.revoke(id),
  };
}

/** @param {LogEntry} e */
function logText(e) {
  const ok = e.code === 'ok';
  if (e.op === 'revoke') return t('computers.logRevoked');
  if (e.action === 'access') return t(ok ? 'computers.logSignIn' : 'computers.logSignInRefused');
  if (e.action === 'file') return t(ok ? 'computers.logFile' : 'computers.logFileRefused');
  return t(ok ? 'computers.logChange' : 'computers.logChangeRefused', { what: kind(e.collection) });
}

class ConnectedComputers extends HTMLElement {
  constructor() {
    super();
    /** @type {Computers | null} set before connecting to replace the app's own (tests) */
    this.computers = null;
    this._say = '';
    this._asking = false;    // Android's question is open
    this._failed = false;    // Allow didn't help: say why, until the phone serves
    this._logOpen = false;
    /** @type {AbortController | null} */
    this._abort = null;
    /** @type {(() => void) | null} */
    this._unsubLocale = null;
  }

  async connectedCallback() {
    this._abort = new AbortController();
    const signal = { signal: this._abort.signal };
    this.addEventListener('click', (e) => this._onClick(e), signal);
    this.addEventListener('change', (e) => this._onChange(e), signal);
    xf.sub('phone-host:status', () => this.render(), signal);
    this._unsubLocale = onLocaleChange(() => this.render());
    try { this.computers ??= await appComputers(); } catch (e) { console.error(':connected-computers', e); }
    this.render();
  }

  disconnectedCallback() {
    this._abort?.abort();
    this._unsubLocale?.();
    this._unsubLocale = null;
  }

  _active() { return (this.computers?.grants() ?? []).filter((g) => !g.revokedAt); }

  /** @param {Event} e */
  async _onChange(e) {
    const box = /** @type {HTMLInputElement} */ (e.target);
    const scope = box.dataset.scope;
    const grant = this._active().find((g) => g.id === box.dataset.grant);
    if (!scope) return;
    e.stopPropagation();
    this._say = '';
    if (grant) {
      const scopes = grant.scopes.filter((s) => s !== scope);
      try {
        await this.computers?.setScopes(grant.id, box.checked ? [...scopes, scope] : scopes);
      } catch (err) {
        console.error(':connected-computers', err);
        this._say = t('computers.failed');
      }
    }
    this.render();   // what is stored, not what was tapped
  }

  /** @param {Event} e */
  async _onClick(e) {
    if (/** @type {Element} */ (e.target).closest('[data-allow-network]')) { e.stopPropagation(); await this._allowNetwork(); return; }
    const btn = /** @type {HTMLElement | null} */ (/** @type {Element} */ (e.target).closest('[data-revoke]'));
    const grant = btn && this._active().find((g) => g.id === btn.dataset.revoke);
    if (!grant) return;
    e.stopPropagation();
    const ok = await confirmAction({
      title: t('computers.revokeTitle', { name: grant.name }), message: t('computers.revokeMessage'),
      confirmLabel: t('computers.revoke'), danger: true,
    });
    if (!ok) return;
    try {
      await this.computers?.revoke(grant.id);
      this._say = t('computers.revoked', { name: grant.name });
    } catch (err) {
      console.error(':connected-computers', err);
      this._say = t('computers.revokeNotSaved');   // it is cut off, until a restart
    }
    this.render();
  }

  /** Android 17+: the rider asks for it here, the app never by itself */
  async _allowNetwork() {
    if (this._asking) return;   // a second tap would ask again right after a no
    this._asking = true;
    this._failed = false;
    this._say = '';
    try {
      this._failed = !await this.computers?.allowNetwork();
    } catch (err) {
      console.error(':connected-computers', err);
      this._say = t('computers.failed');
    }
    this._asking = false;
    this.render();
  }

  /** @param {StoredGrant} g */
  _row(g) {
    const now = this.computers?.connected() === g.id;
    const seen = now ? t('computers.connected') : g.lastSeenAt ? t('computers.lastSeen', { when: when(g.lastSeenAt) }) : t('computers.notSeen');
    const synced = g.lastSyncAt ? t('phoneSync.lastSync', { when: when(g.lastSyncAt) }) : t('phoneSync.notSynced');
    return `
      <div class="rm--service rm--computer" data-computer="${esc(g.id)}">
        <div class="rm--svc-body">
          <b>${esc(g.name)}</b>
          <small data-seen>${esc(seen)} · ${esc(synced)}</small>
        </div>
        <div class="rm--svc-actions">
          <button type="button" class="btn rm--btn rm--quiet btn--quiet" data-revoke="${esc(g.id)}" aria-label="${esc(t('computers.revoke'))} ${esc(g.name)}">${esc(t('computers.revoke'))}</button>
        </div>
        <div class="rm--switches">
          ${SCOPES.map(([scope, label]) => `
          <label class="rm--check rm--small"><input type="checkbox" data-grant="${esc(g.id)}" data-scope="${scope}"${scope === 'read' ? ' checked disabled' : g.scopes.includes(/** @type {any} */ (scope)) ? ' checked' : ''}> <span>${esc(t(label))}</span></label>`).join('')}
        </div>
      </div>`;
  }

  render() {
    if (!this.computers || !this.isConnected) return;
    const all = this.computers.grants();
    const active = this._active();
    const offline = this.computers.offline();
    const blocked = active.length > 0 && offline === 'local-network-denied';
    if (!offline || !active.length) this._failed = false;
    // another rider's computers are not this rider's business; '' is a computer that couldn't sign in
    const mine = new Set(['', ...all.map((g) => g.id)]);
    const log = all.length ? this.computers.log().filter((e) => mine.has(e.grant)).slice(0, LOG_LINES) : [];
    const held = /** @type {HTMLElement | null} */ (this.contains(document.activeElement) ? document.activeElement : null);
    const focus = held?.hasAttribute('data-allow-network') ? '[data-allow-network]' : held?.dataset.scope ? `[data-grant="${held.dataset.grant}"][data-scope="${held.dataset.scope}"]` : held?.dataset.revoke ? `[data-revoke="${held.dataset.revoke}"]` : '';
    this._logOpen = this.querySelector('details')?.open ?? this._logOpen;
    this.innerHTML = `
      <h3 class="rm--h">${esc(t('computers.title'))}</h3>
      <p class="rm--note">${esc(t(active.length ? 'computers.note' : 'computers.none'))}</p>
      ${blocked ? `
      <p class="rm--note" data-blocked>${esc(t('computers.blocked'))}</p>
      <button type="button" class="btn rm--btn" data-allow-network>${esc(t('computers.allowNetwork'))}</button>` : ''}
      <p class="rm--note" role="status" data-say>${esc(this._say || (this._failed ? t(`pch.err.${offline}.detail`) : ''))}</p>
      <div class="rm--ai">${active.map((g) => this._row(g)).join('')}</div>
      ${log.length ? `
      <details class="rm--log"${this._logOpen ? ' open' : ''}>
        <summary>${esc(t('computers.log'))}</summary>
        <ul class="list-reset">${log.map((e) => `
          <li><span>${esc(e.name || t('computers.unknown'))}: ${esc(logText(e))}${e.count > 1 ? ` (${e.count})` : ''}</span> <small>${esc(when(e.at))}</small></li>`).join('')}
        </ul>
      </details>` : ''}`;
    if (focus) /** @type {HTMLElement | null} */ (this.querySelector(focus))?.focus();
  }
}

if (!customElements.get('connected-computers')) customElements.define('connected-computers', ConnectedComputers);

export { ConnectedComputers };
