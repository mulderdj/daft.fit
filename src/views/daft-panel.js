// @ts-check
//
// <daft-panel>: Sovereign Nostr + Blossom identity, QR Login (scan from Android
// to log into Web/Desktop), NIP-49 ncryptsec backup/restore, and #invite= links.
//

import { xf } from '../functions.js';
import { daftBackend } from '../daft-backend/index.js';
import { renderQrSvg } from '../daft-backend/qr-code.js';
import {
  startQrPairingHost,
  submitQrPairingFromScanner,
} from '../daft-backend/pairing.js';

function esc(s) {
  return String(s ?? '').replace(/[&<>"']/g, (c) => ({
    '&': '&amp;',
    '<': '&lt;',
    '>': '&gt;',
    '"': '&quot;',
    "'": '&#39;',
  }[c]));
}

class DaftPanel extends HTMLElement {
  connectedCallback() {
    this.abortController = new AbortController();
    const signal = { signal: this.abortController.signal };
    this._pairingHost = null;
    this._pairingUri = '';
    this._pairingStatus = '';
    this._scanStream = null;
    this._scanTimer = null;
    this._scanning = false;
    this._backupOutput = '';
    this._inviteOutput = '';
    this._flash = '';

    this.addEventListener('click', (e) => this.onClick(e), signal);
    this.addEventListener('submit', (e) => this.onSubmit(e), signal);
    // an older (v1) pairing link given to <phone-connect>: handled here, as before
    xf.sub('daft:pair-legacy', (d) => { if (d?.uri) this.completeScannedUri(d.uri); }, signal);
    this.render();
  }

  disconnectedCallback() {
    this.stopQrHost();
    this.stopCameraScan();
    this.abortController?.abort();
  }

  stopQrHost() {
    if (this._pairingHost) {
      this._pairingHost.cancel();
      this._pairingHost = null;
    }
    this._pairingUri = '';
  }

  stopCameraScan() {
    this._scanning = false;
    if (this._scanTimer) {
      clearInterval(this._scanTimer);
      this._scanTimer = null;
    }
    if (this._scanStream) {
      for (const track of this._scanStream.getTracks()) track.stop();
      this._scanStream = null;
    }
  }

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

    if (act === 'start-qr-login') {
      this.stopQrHost();
      const mode = btn.getAttribute('data-mode') === 'readonly' ? 'readonly' : 'full';
      const relayUrl = daftBackend.getEndpoints().relays[0];
      try {
        this._pairingStatus = `Waiting for Android scan via ${relayUrl}…`;
        this._pairingHost = startQrPairingHost({
          controller: daftBackend,
          relayUrl,
          mode,
          onPaired: (res) => {
            this._pairingHost = null;
            this._pairingUri = '';
            this._pairingStatus = '';
            this._flash = `Logged in via QR (${res.mode}) as ${res.pubkey.slice(0, 12)}…`;
            xf.dispatch('daft:identity:changed', res);
            this.render();
          },
          onError: (err) => {
            this._pairingStatus = err.message;
            this.render();
          },
        });
        this._pairingUri = this._pairingHost.session.uri;
      } catch (err) {
        this._pairingStatus = err instanceof Error ? err.message : String(err);
      }
      this.render();
      return;
    }

    if (act === 'cancel-qr-login') {
      this.stopQrHost();
      this._pairingStatus = '';
      this.render();
      return;
    }

    if (act === 'start-camera-scan') {
      await this.startCameraScan();
      return;
    }

    if (act === 'stop-camera-scan') {
      this.stopCameraScan();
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

  async startCameraScan() {
    this.stopCameraScan();
    if (!navigator.mediaDevices?.getUserMedia) {
      this._flash = 'Camera API unavailable; paste the daftfit://pair URI below.';
      this.render();
      return;
    }
    try {
      this._scanStream = await navigator.mediaDevices.getUserMedia({
        video: { facingMode: 'environment' },
        audio: false,
      });
      this._scanning = true;
      this.render();

      const video = /** @type {HTMLVideoElement | null} */ (this.querySelector('video[data-daft-video]'));
      if (video) {
        video.srcObject = this._scanStream;
        await video.play().catch(() => {});
      }

      if ('BarcodeDetector' in window) {
        // @ts-ignore
        const detector = new window.BarcodeDetector({ formats: ['qr_code'] });
        this._scanTimer = setInterval(async () => {
          if (!video || video.readyState < 2) return;
          try {
            const codes = await detector.detect(video);
            const hit = codes.find((c) => String(c.rawValue || '').startsWith('daftfit://pair?'));
            if (hit) {
              this.stopCameraScan();
              await this.completeScannedUri(hit.rawValue);
            }
          } catch {
            // Continue scanning frames
          }
        }, 350);
      } else {
        this._flash = 'Live camera preview active; if auto-detect is unsupported on this WebView, paste the pairing URI below.';
      }
    } catch (err) {
      this.stopCameraScan();
      this._flash = `Camera error: ${err instanceof Error ? err.message : String(err)}`;
      this.render();
    }
  }

  async completeScannedUri(uri) {
    try {
      this._flash = 'Confirming QR login over relay…';
      this.render();
      const res = await submitQrPairingFromScanner({
        uri,
        controller: daftBackend,
      });
      this._flash = `Approved ${res.challenge.mode} login on ${res.challenge.relayUrl}.`;
    } catch (err) {
      this._flash = err instanceof Error ? err.message : String(err);
    }
    this.render();
  }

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

    if (kind === 'pair-uri') {
      const uri = String(fd.get('pairUri') || '').trim();
      if (uri) await this.completeScannedUri(uri);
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
    const qrSvg = this._pairingUri ? renderQrSvg(this._pairingUri, { moduleSize: 4, margin: 3 }) : '';

    this.innerHTML = `
      <div class="daft-box">
        ${this._flash ? `<p class="rm--note" role="status"><b>${esc(this._flash)}</b></p>` : ''}

        <p class="rm--note">
          Sovereign Nostr pubkey: <code>${esc(id.pubkey.slice(0, 16))}…${esc(id.pubkey.slice(-8))}</code>
          <button type="button" class="btn rm--btn rm--quiet btn--quiet" data-daft-act="copy-pubkey">Copy full hex</button>
        </p>

        <h4 class="rm--h">QR Login (Android &harr; Web / Desktop)</h4>
        <p class="rm--note">
          Show a one-time NIP-44 pairing QR on Web or Desktop, then shoot it from your Android phone to log in as the same rider without typing keys.
        </p>
        <div class="rm--buttons">
          <button type="button" class="btn rm--btn btn--primary" data-daft-act="start-qr-login" data-mode="full">Show Login QR (Full Device)</button>
          <button type="button" class="btn rm--btn" data-daft-act="start-qr-login" data-mode="readonly">Show Watch-Only QR</button>
          <button type="button" class="btn rm--btn" data-daft-act="start-camera-scan">Scan QR with Camera</button>
          ${this._pairingUri ? `<button type="button" class="btn rm--btn rm--quiet" data-daft-act="cancel-qr-login">Cancel QR</button>` : ''}
        </div>

        ${this._pairingUri ? `
          <div style="margin:0.75rem 0;padding:0.75rem;background:#fff;color:#111;border-radius:8px;display:inline-block;">
            ${qrSvg}
            <div style="font-size:12px;margin-top:0.4rem;max-width:260px;word-break:break-all;">
              ${esc(this._pairingStatus)}
            </div>
          </div>
        ` : (this._pairingStatus ? `<p class="rm--note">${esc(this._pairingStatus)}</p>` : '')}

        ${this._scanning ? `
          <div style="margin:0.75rem 0;">
            <video data-daft-video playsinline muted style="width:100%;max-width:320px;border-radius:8px;background:#000;"></video>
            <div><button type="button" class="btn rm--btn" data-daft-act="stop-camera-scan">Close Camera</button></div>
          </div>
        ` : ''}

        <form class="rm--form rm--inline" data-daft-form="pair-uri" style="margin-top:0.5rem;">
          <input class="input" name="pairUri" placeholder="daftfit://pair?v=1&pk=..." aria-label="Pairing URI">
          <button type="submit" class="btn rm--btn">Approve URI</button>
        </form>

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
