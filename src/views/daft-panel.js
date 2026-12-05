// @ts-check
//
// <daft-panel>: Sovereign Nostr + Blossom identity, NIP-49 ncryptsec
// backup/restore, and #invite= links. Pairing another device is
// <phone-connect> / <computer-connect> (pairing v2: the rider's key never
// leaves the phone); the old QR login that copied the key is gone.
//

import { xf } from '../functions.js';
import { daftBackend } from '../daft-backend/index.js';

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
    this.render();
  }

  disconnectedCallback() {
    this.abortController?.abort();
  }

  /** @param {Event} e */
  async onClick(e) {
    const btn = /** @type {Element} */ (e.target).closest('[data-daft-act]');
    if (!btn) return;
    const act = btn.getAttribute('data-daft-act');

    if (act === 'copy-pubkey') {
      const pk = daftBackend.identity.ensureIdentity().pubkey;
      await navigator.clipboard?.writeText(pk).catch(() => {});
      this._flash = 'Copied 64-char hex pubkey.';
      this.render();
      return;
    }

    if (act === 'rotate-epoch') {
      const ep = daftBackend.rotateEpoch();
      this._flash = `Rotated follower epoch (${ep.epochId}).`;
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
      this._flash = 'Saved Nostr relays & Blossom endpoint.';
      this.render();
      return;
    }

    if (kind === 'backup-export') {
      try {
        const pw = String(fd.get('backupPassword') || '');
        this._backupOutput = daftBackend.identity.exportBackup(pw, 16);
        this._flash = 'Encrypted NIP-49 ncryptsec backup generated.';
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
        this._flash = `Restored identity ${restored.pubkey.slice(0, 12)}…`;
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
      this._flash = 'Created one-tap #invite= onboarding link.';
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
          Sovereign Nostr pubkey: <code>${esc(id.pubkey.slice(0, 16))}…${esc(id.pubkey.slice(-8))}</code>
          <button type="button" class="btn rm--btn rm--quiet btn--quiet" data-daft-act="copy-pubkey">Copy full hex</button>
        </p>

        <h4 class="rm--h">Relays &amp; Blossom Endpoint</h4>
        <form class="rm--form" data-daft-form="endpoints">
          <label class="field">Nostr Relays (one wss:// URL per line)
            <textarea class="input" name="relays" rows="2">${esc(ep.relays.join('\n'))}</textarea>
          </label>
          <label class="field">Blossom Blob Server URL
            <input class="input" name="blossomUrl" type="url" value="${esc(ep.blossomUrl)}" required>
          </label>
          <label class="field" style="display:flex;align-items:center;gap:0.5rem;">
            <input type="checkbox" name="useGiftWrapGrants" ${ep.useGiftWrapGrants ? 'checked' : ''}>
            <span>Use NIP-59 gift-wrapped key grants (uncheck for strict pubkey-allowlisted relays)</span>
          </label>
          <div class="rm--buttons">
            <button type="submit" class="btn rm--btn">Save Endpoints</button>
            <button type="button" class="btn rm--btn" data-daft-act="rotate-epoch">Rotate Epoch (${esc(epoch ? epoch.epochId.slice(0, 10) : 'none')})</button>
          </div>
        </form>

        <h4 class="rm--h">Backup &amp; Recover Account</h4>
        <p class="rm--note">Your account key is kept only on this device. Back it up with a passphrase to recover this account on another device.</p>
        <form class="rm--form rm--inline" data-daft-form="backup-export">
          <input class="input" name="backupPassword" type="password" minlength="8" placeholder="Backup passphrase (min 8 chars)" required>
          <button type="submit" class="btn rm--btn">Backup</button>
        </form>
        ${this._backupOutput ? `<textarea class="input" rows="2" readonly style="margin-top:0.4rem;">${esc(this._backupOutput)}</textarea>` : ''}
        <form class="rm--form" data-daft-form="backup-import" style="margin-top:0.5rem;">
          <input class="input" name="ncryptsec" placeholder="ncryptsec1..." required>
          <input class="input" name="restorePassword" type="password" placeholder="Passphrase" required>
          <button type="submit" class="btn rm--btn">Recover Account</button>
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
