// @ts-check
//
// <daft-panel>: Sovereign Nostr + Blossom identity, NIP-49 ncryptsec
// backup/restore, and #invite= links. Pairing another device is
// <phone-connect> / <computer-connect> (pairing v2: the rider's key never
// leaves the phone); the old QR login that copied the key is gone.
//

import { xf } from '../functions.js';
import { daftBackend } from '../daft-backend/index.js';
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

class DaftPanel extends HTMLElement {
  connectedCallback() {
    this.abortController = new AbortController();
    const signal = { signal: this.abortController.signal };
    this._backupOutput = '';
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

  /** @param {Event} e */
  async onClick(e) {
    const btn = /** @type {Element} */ (e.target).closest('[data-daft-act]');
    if (!btn) return;
    const act = btn.getAttribute('data-daft-act');

    if (act === 'copy-pubkey') {
      const pk = daftBackend.identity.ensureIdentity().pubkey;
      await navigator.clipboard?.writeText(pk).catch(() => {});
      this._flash = t('rider.copiedPubkey');
      this.render();
      return;
    }

    if (act === 'rotate-epoch') {
      const ep = daftBackend.rotateEpoch();
      this._flash = t('rider.rotatedEpoch', { epoch: ep.epochId });
      this.render();
      return;
    }
  }

  /** @param {Event} e */
  async onSubmit(e) {
    e.preventDefault();
    const form = /** @type {HTMLFormElement} */ (e.target);
    const kind = form.getAttribute('data-daft-form');
    const fd = new FormData(form);

    if (kind === 'endpoints') {
      const relayLines = String(fd.get('relays') || '')
        .split(/[\n,]+/)
        .map((s) => s.trim())
        .filter(Boolean);
      const blossomUrl = String(fd.get('blossomUrl') || '').trim();
      const useGiftWrapGrants = fd.get('useGiftWrapGrants') === 'on';
      daftBackend.setEndpoints({ relays: relayLines, blossomUrl, useGiftWrapGrants });
      this._flash = t('rider.savedEndpoints');
      this.render();
      return;
    }

    if (kind === 'backup-export') {
      try {
        const pw = String(fd.get('backupPassword') || '');
        this._backupOutput = daftBackend.identity.exportBackup(pw, 16);
        this._flash = t('rider.backupGenerated');
      } catch (err) {
        this._flash = err instanceof Error ? err.message : String(err);
      }
      this.render();
      return;
    }

    if (kind === 'backup-import') {
      try {
        const ncryptsec = String(fd.get('ncryptsec') || '').trim();
        const pw = String(fd.get('restorePassword') || '');
        const restored = daftBackend.identity.importBackup(ncryptsec, pw);
        this._flash = t('rider.restoredIdentity', { pubkey: restored.pubkey.slice(0, 12) });
      } catch (err) {
        this._flash = err instanceof Error ? err.message : String(err);
      }
      this.render();
      return;
    }

    if (kind === 'invite') {
      const clubName = String(fd.get('clubName') || '').trim() || 'daft.fit Riders';
      const baseUrl = window.location.origin + window.location.pathname;
      this._inviteOutput = daftBackend.createInviteUrl({ baseUrl, clubName });
      this._flash = t('rider.inviteCreated');
      this.render();
    }
  }

  render() {
    const id = daftBackend.identity.ensureIdentity();
    const ep = daftBackend.getEndpoints();
    const epoch = daftBackend.getCurrentEpoch();

    this.innerHTML = `
      <div class="daft-box">
        ${this._flash ? `<p class="rm--note" role="status"><b>${esc(this._flash)}</b></p>` : ''}

        <p class="rm--note">
          ${esc(t('rider.daftPubkey'))} <code>${esc(id.pubkey.slice(0, 16))}…${esc(id.pubkey.slice(-8))}</code>
          <button type="button" class="btn rm--btn rm--quiet btn--quiet" data-daft-act="copy-pubkey">${esc(t('rider.copyFullHex'))}</button>
        </p>

        <h4 class="rm--h">${esc(t('rider.relaysBlossom'))}</h4>
        <form class="rm--form" data-daft-form="endpoints">
          <label class="field">${esc(t('rider.nostrRelaysLabel'))}
            <textarea class="input" name="relays" rows="2">${esc(ep.relays.join('\n'))}</textarea>
          </label>
          <label class="field">${esc(t('rider.blossomUrlLabel'))}
            <input class="input" name="blossomUrl" type="url" value="${esc(ep.blossomUrl)}" required>
          </label>
          <label class="field" style="display:flex;align-items:center;gap:0.5rem;">
            <input type="checkbox" name="useGiftWrapGrants" ${ep.useGiftWrapGrants ? 'checked' : ''}>
            <span>${esc(t('rider.giftWrapLabel'))}</span>
          </label>
          <div class="rm--buttons">
            <button type="submit" class="btn rm--btn">${esc(t('rider.saveEndpoints'))}</button>
            <button type="button" class="btn rm--btn" data-daft-act="rotate-epoch">${esc(t('rider.rotateEpoch', { epoch: epoch ? epoch.epochId.slice(0, 10) : t('rider.none') }))}</button>
          </div>
        </form>

        <h4 class="rm--h">${esc(t('rider.backupRecoverTitle'))}</h4>
        <p class="rm--note">${esc(t('rider.backupRecoverNote'))}</p>
        <form class="rm--form rm--inline" data-daft-form="backup-export">
          <input class="input" name="backupPassword" type="password" minlength="8" placeholder="${esc(t('rider.backupPassphrasePlaceholder'))}" required>
          <button type="submit" class="btn rm--btn">${esc(t('rider.backupBtn'))}</button>
        </form>
        ${this._backupOutput ? `<textarea class="input" rows="2" readonly style="margin-top:0.4rem;">${esc(this._backupOutput)}</textarea>` : ''}
        <form class="rm--form" data-daft-form="backup-import" style="margin-top:0.5rem;">
          <input class="input" name="ncryptsec" placeholder="ncryptsec1..." required>
          <input class="input" name="restorePassword" type="password" placeholder="${esc(t('rider.passphrase'))}" required>
          <button type="submit" class="btn rm--btn">${esc(t('rider.recoverAccount'))}</button>
        </form>

        <h4 class="rm--h">Pilot Onboarding Invite</h4>
        <form class="rm--form rm--inline" data-daft-form="invite">
          <input class="input" name="clubName" placeholder="Club / Group name" value="daft.fit Riders">
          <button type="submit" class="btn rm--btn">Create #invite= Link</button>
        </form>
        ${this._inviteOutput ? `<input class="input" readonly value="${esc(this._inviteOutput)}" style="margin-top:0.4rem;">` : ''}
      </div>
    `;
  }
}

if (!customElements.get('daft-panel')) {
  customElements.define('daft-panel', DaftPanel);
}

export { DaftPanel };
