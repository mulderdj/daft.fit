// @ts-check
//
// <phone-connect>: "Connect to your phone", the computer's side of pairing.
//
//   start      Scan the code / Paste link, and the phones already connected
//   scan       the camera, read with jsQR (Apache-2.0)
//   paste      a box for the link
//   preview    "Connect to this phone?": its ID, address, what this computer
//              may do. Nothing connects before the rider taps Connect, also
//              for daftfit://pair links the OS opens the app with.
//   connecting / code / copying / done
//              copying: the rider's data, then the rides' files (.fit) the
//              computer doesn't have yet, one at a time, before hanging up
//   error      what happened and what to do, for every failure code
//
// The work is done by src/daft-backend/phone-link.js and device-sync.js; the
// words are in phone-connect-copy.js.
//

import jsQR from 'jsqr';
import { xf } from '../functions.js';
import { riders } from '../riders.js';
import { deviceKeys, pairedPhones, replica } from '../daft-backend/index.js';
import { connectToPhone, desktopBridge, onPairingLinks, readPairingLink } from '../daft-backend/phone-link.js';
import { takePendingDeepLink } from '../daft-backend/deep-links.js';
import { t } from '../i18n/index.js';
import { COPY, ago, copiedSummary, errorCopy, filesProgress, filesSummary, mergeChanged, spacedCode, timeLeft } from './phone-connect-copy.js';

const SCAN_EVERY_MS = 250;

/** @param {unknown} s */
function esc(s) {
  return String(s ?? '').replace(/[&<>"']/g, (c) => /** @type {Record<string, string>} */ ({
    '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;',
  })[c]);
}

/** what the phone shows next to "Allow …?" */
function deviceName() {
  const nav = /** @type {any} */ (globalThis.navigator ?? {});
  const p = String(nav.userAgentData?.platform || nav.platform || '');
  const os = /win/i.test(p) ? 'Windows' : /mac/i.test(p) ? 'Mac' : /linux/i.test(p) ? 'Linux' : '';
  return os ? t('pc.deviceOn', { os }) : t('pc.deviceAny');
}

/** "Phone AB12 CD34" from a stored pin's fingerprint (base64url) @param {string} fp */
function phoneLabel(fp) {
  try {
    const bin = atob(String(fp).replace(/-/g, '+').replace(/_/g, '/'));
    const hex = Array.from(bin.slice(0, 4), (c) => c.charCodeAt(0).toString(16).padStart(2, '0')).join('').toUpperCase();
    return t('pc.phoneId2', { id: `${hex.slice(0, 4)} ${hex.slice(4)}` });
  } catch {
    return t('pc.phone');
  }
}

class PhoneConnect extends HTMLElement {
  constructor() {
    super();
    /** @type {any} set before connecting to replace the app's stores (tests) */
    this.stores = null;
    /** @type {any} set before connecting to replace the desktop bridge (tests); null: none */
    this.bridge = undefined;
    /** @type {{screen: string, [k: string]: any}} */
    this.view = { screen: 'start' };
    /** @type {Record<string, {upserted: string[]}> | null} a copy in parts, added up */
    this.copied = null;
  }

  connectedCallback() {
    this.ac = new AbortController();
    const signal = { signal: this.ac.signal };
    this.stores ??= { deviceKeys, phones: pairedPhones, replica };
    if (this.bridge === undefined) this.bridge = desktopBridge();
    this.view = { screen: 'start' };
    this.addEventListener('click', (e) => this.onClick(e), signal);
    this.addEventListener('submit', (e) => this.onSubmit(e), signal);
    this.stopLinks = onPairingLinks((r) => this.showLink(r), this.bridge);
    const stopIfScanning = () => {
      if (this.view.screen === 'scan' || this.stream || this.scanTimer) this.go({ screen: 'start' });
    };
    document.addEventListener('visibilitychange', () => { if (document.hidden) stopIfScanning(); }, signal);
    window.addEventListener('pagehide', stopIfScanning, signal);
    xf.sub('db:page', stopIfScanning, signal);
    // A pair deep link only previews; connecting needs an explicit tap.
    xf.sub('daft:deeplink', (/** @type {any} */ d) => {
      if (d?.kind !== 'pair' || !d.url) return;
      takePendingDeepLink('pair');
      this.showLink(readPairingLink(d.url));
    }, signal);
    this.render();
    const pendingPair = takePendingDeepLink('pair');
    if (pendingPair) this.showLink(readPairingLink(pendingPair));
  }

  disconnectedCallback() {
    this.stopScan();
    this.pairing?.abort();
    this.sync?.stop();
    this.stopLinks?.();
    this.ac?.abort();
  }

  /** @param {{screen: string, [k: string]: any}} view */
  go(view) {
    if (view.screen !== 'scan') this.stopScan();
    this.view = view;
    this.render();
  }

  /** a link from the paste box, the camera or the OS: always a preview first @param {ReturnType<typeof readPairingLink>} r */
  showLink(r) {
    if (r.ok) {
      this.go({ screen: 'preview', uri: r.uri, preview: r.preview });
      return;
    }
    // an older (v1) link too: unsupported-version, explained like any failure
    this.go({ screen: 'error', code: /** @type {{code: string}} */ (r).code });
  }

  /** @param {Event} e */
  onClick(e) {
    const btn = /** @type {HTMLElement | null} */ (/** @type {Element} */ (e.target).closest('[data-pc-act]'));
    if (!btn) return;
    const act = btn.dataset.pcAct;
    if (act === 'scan') this.startScan();
    else if (act === 'paste') this.go({ screen: 'paste' });
    else if (act === 'connect') this.connect();
    else if (act === 'stop-files') this.sync?.stop();   // what arrived stays; the summary follows
    else if (act === 'cancel' || act === 'retry' || act === 'done') {
      this.pairing?.abort();
      this.pairing = null;
      this.sync?.stop();
      this.go({ screen: 'start' });
    } else if (act === 'forget') {
      const rider = String(btn.dataset.rider ?? '');
      this.stores.phones.forget(rider);
      this.stores.replica.forget(rider).catch(() => {});
      xf.dispatch('phone-sync:forget', rider);
      this.render();
    }
  }

  /** @param {Event} e */
  onSubmit(e) {
    const form = /** @type {HTMLFormElement} */ (e.target);
    if (form.dataset.pcForm !== 'paste') return;
    e.preventDefault();
    this.showLink(readPairingLink(String(new FormData(form).get('link') ?? '')));
  }

  connect() {
    if (this.view.screen !== 'preview') return;
    const uri = this.view.uri;
    const ctl = new AbortController();
    this.pairing = ctl;
    this.go({ screen: 'connecting' });
    this.syncReady = connectToPhone({
      uri,
      deviceName: deviceName(),
      stores: this.stores,
      profile: riders.current().id,
      bridge: this.bridge,
      signal: ctl.signal,
      onStatus: (s) => { if (this.pairing === ctl) this.onStatus(s); },
    }).then(({ sync }) => {
      this.sync = sync;
      if (this.view.screen === 'done') sync.stop();
      return sync;
    }).catch(() => null);   // failures are reported through onStatus
  }

  /**
   * The data is copied: now the rides' files this computer doesn't have,
   * then hang up. A file that can't come is counted, not fatal; if the
   * connection ends half-way, what arrived stays and the summary says so.
   */
  async copyFiles() {
    const summary = copiedSummary(this.copied ?? {});
    this.copied = null;
    this.go({ screen: 'copying', files: true, done: 0, total: 0 });
    const sync = this.syncReady ? await this.syncReady : this.sync;
    /** @type {{fetched: string[], failed: Array<{ride: string, code: string}>} | null} */
    let files = null;
    if (sync && !sync.stopped) {
      try { files = await sync.fetchMissingFiles(); } catch { files = null; }
    }
    sync?.stop();   // one copy per code: the phone stops serving anyway
    this.pairing = null;
    xf.dispatch('phone-sync:paired');
    if (this.view.screen !== 'copying') return;   // the rider left meanwhile
    this.go({ screen: 'done', summary, files: filesSummary(files) });
  }

  /** @param {{state: string, [k: string]: any}} s */
  onStatus(s) {
    switch (s.state) {
      case 'connecting': this.go({ screen: 'connecting' }); break;
      case 'confirm-code': this.go({ screen: 'code', code: s.code }); break;
      case 'paired':
      case 'syncing': if (this.view.screen !== 'copying') this.go({ screen: 'copying' }); break;
      case 'synced':
        // a large copy arrives in parts: add them up, finish on the last
        this.copied = mergeChanged(this.copied, s.changed);
        if (s.more || this.view.files) break;
        this.copyFiles();
        break;
      case 'file-progress':
        if (this.view.screen === 'copying' && this.view.files) this.go({ screen: 'copying', files: true, done: s.done, total: s.total });
        break;
      case 'failed':
        // while the files come, copyFiles finishes up: the rides are copied already
        if (this.view.files) break;
        if (this.view.screen !== 'done') this.go({ screen: 'error', code: s.code });
        this.pairing = null;
        this.copied = null;
        break;
      case 'cancelled': break;
      default: break;
    }
  }

  async startScan() {
    const media = globalThis.navigator?.mediaDevices;
    if (!media?.getUserMedia) {
      this.go({ screen: 'paste', note: COPY.noCamera });
      return;
    }
    try {
      this.stream = await media.getUserMedia({ video: { facingMode: 'environment' }, audio: false });
    } catch (err) {
      const blocked = /** @type {any} */ (err)?.name === 'NotAllowedError';
      this.go({ screen: 'paste', note: blocked ? COPY.cameraBlocked : COPY.noCamera });
      return;
    }
    if (!this.isConnected || document.hidden) {
      for (const t of this.stream?.getTracks?.() ?? []) t.stop();
      this.stream = null;
      return;
    }
    this.go({ screen: 'scan' });
    const video = /** @type {HTMLVideoElement | null} */ (this.querySelector('video'));
    if (!video) { this.stopScan(); return; }
    video.srcObject = this.stream;
    await video.play().catch(() => {});
    const canvas = document.createElement('canvas');
    const ctx = canvas.getContext('2d', { willReadFrequently: true });
    this.scanTimer = setInterval(() => {
      if (!ctx || video.readyState < 2 || !video.videoWidth) return;
      canvas.width = video.videoWidth;
      canvas.height = video.videoHeight;
      ctx.drawImage(video, 0, 0);
      const img = ctx.getImageData(0, 0, canvas.width, canvas.height);
      const hit = jsQR(img.data, img.width, img.height, { inversionAttempts: 'attemptBoth' });
      if (hit?.data?.startsWith('daftfit://pair?')) {
        this.stopScan();
        this.showLink(readPairingLink(hit.data));
      }
    }, SCAN_EVERY_MS);
  }

  stopScan() {
    if (this.scanTimer) clearInterval(this.scanTimer);
    this.scanTimer = null;
    const video = /** @type {HTMLVideoElement | null} */ (this.querySelector('video'));
    if (video) video.srcObject = null;
    for (const t of this.stream?.getTracks?.() ?? []) t.stop();
    this.stream = null;
  }

  // --- screens ---

  render() {
    const v = this.view;
    const body = {
      start: () => this.startScreen(),
      scan: () => `
        <p class="rm--note">${esc(COPY.scanHelp)}</p>
        <video class="pc--video" playsinline muted></video>
        <div class="rm--buttons">
          <button type="button" class="btn rm--btn" data-pc-act="paste">${esc(COPY.paste)}</button>
          <button type="button" class="btn rm--btn btn--quiet" data-pc-act="cancel">${esc(COPY.cancel)}</button>
        </div>`,
      paste: () => `
        ${v.note ? `<p class="rm--note" role="status">${esc(v.note)}</p>` : ''}
        <form class="rm--form" data-pc-form="paste">
          <label class="field">${esc(COPY.pasteHelp)}
            <input class="input" name="link" autocomplete="off" spellcheck="false" placeholder="${esc(COPY.pastePlaceholder)}" required>
          </label>
          <div class="rm--buttons">
            <button type="submit" class="btn rm--btn btn--primary">${esc(COPY.pasteContinue)}</button>
            <button type="button" class="btn rm--btn btn--quiet" data-pc-act="cancel">${esc(COPY.cancel)}</button>
          </div>
        </form>`,
      preview: () => `
        <h4 class="rm--h">${esc(COPY.confirmHeading)}</h4>
        <dl class="pc--facts">
          <dt>${esc(COPY.phoneId)}</dt><dd class="pc--mono">${esc(v.preview.phoneId)}</dd>
          <dt>${esc(COPY.address)}</dt><dd class="pc--mono">${esc(v.preview.hosts.join(', '))}</dd>
        </dl>
        <p class="rm--note">${esc(COPY.access)}</p>
        <p class="rm--note">${esc(t('pc.codeWorks', { time: timeLeft(v.preview.secondsLeft) }))}</p>
        <div class="rm--buttons">
          <button type="button" class="btn rm--btn btn--primary" data-pc-act="connect">${esc(COPY.connect)}</button>
          <button type="button" class="btn rm--btn btn--quiet" data-pc-act="cancel">${esc(COPY.cancel)}</button>
        </div>`,
      connecting: () => `
        <p class="rm--note" role="status">${esc(COPY.connecting)}</p>
        <div class="rm--buttons"><button type="button" class="btn rm--btn btn--quiet" data-pc-act="cancel">${esc(COPY.cancel)}</button></div>`,
      code: () => `
        <h4 class="rm--h">${esc(COPY.codeHeading)}</h4>
        <p class="pc--code" aria-label="${esc(v.code.split('').join(' '))}">${esc(spacedCode(v.code))}</p>
        <p class="rm--note">${esc(COPY.codeHelp)}</p>
        <p class="rm--note">${esc(COPY.codeMismatch)}</p>
        <div class="rm--buttons"><button type="button" class="btn rm--btn btn--quiet" data-pc-act="cancel">${esc(COPY.cancel)}</button></div>`,
      copying: () => (v.files ? `
        <p class="rm--note" role="status" data-pc-files>${esc(filesProgress(v.done, v.total))}</p>
        <div class="rm--buttons"><button type="button" class="btn rm--btn btn--quiet" data-pc-act="stop-files">${esc(COPY.stopFiles)}</button></div>`
        : `<p class="rm--note" role="status">${esc(COPY.copying)}</p>`),
      done: () => `
        <h4 class="rm--h">${esc(COPY.doneHeading)}</h4>
        <p class="rm--note" role="status">${esc(v.summary)}</p>
        ${v.files ? `<p class="rm--note" data-pc-files>${esc(v.files)}</p>` : ''}
        <div class="rm--buttons"><button type="button" class="btn rm--btn btn--primary" data-pc-act="done">${esc(COPY.close)}</button></div>`,
      error: () => {
        const c = errorCopy(v.code);
        return `
        <div role="alert" data-pc-error="${esc(v.code)}">
          <h4 class="rm--h">${esc(c.title)}</h4>
          <p class="rm--note">${esc(c.detail)}</p>
        </div>
        <div class="rm--buttons"><button type="button" class="btn rm--btn btn--primary" data-pc-act="retry">${esc(c.retry)}</button></div>`;
      },
    }[v.screen] ?? (() => '');
    this.innerHTML = `
      <section class="pc" data-pc-screen="${esc(v.screen)}">
        ${v.screen === 'start' ? '' : `<h3 class="rm--h">${esc(COPY.heading)}</h3>`}
        ${body()}
      </section>`;
  }

  startScreen() {
    // the phone of this profile is in <your-phone>
    const phones = this.stores.phones.list().filter((/** @type {any} */ p) => !this.bridge || p.profile !== riders.current().id);
    const list = phones.length ? `
      <h4 class="rm--h">${esc(COPY.phonesHeading)}</h4>
      <ul class="rm--list">
        ${phones.map((/** @type {any} */ p) => `
        <li class="rm--row">
          <span>${esc(t('pc.phoneRow', { phone: phoneLabel(p.pin?.fingerprint), when: ago(p.lastSyncAt) }))}</span>
          <button type="button" class="btn rm--btn btn--quiet" data-pc-act="forget" data-rider="${esc(p.rider)}">${esc(COPY.forget)}</button>
        </li>`).join('')}
      </ul>
      <p class="rm--note">${esc(COPY.refreshHelp)}</p>` : '';
    if (!this.bridge) {
      const c = errorCopy('unavailable');
      return `
        <h3 class="rm--h">${esc(COPY.heading)}</h3>
        <p class="rm--note" data-pc-error="unavailable">${esc(c.detail)}</p>
        ${list}`;
    }
    return `
      <h3 class="rm--h">${esc(COPY.heading)}</h3>
      <p class="rm--note">${esc(COPY.intro)}</p>
      <div class="rm--buttons">
        <button type="button" class="btn rm--btn btn--primary" data-pc-act="scan">${esc(COPY.scan)}</button>
        <button type="button" class="btn rm--btn" data-pc-act="paste">${esc(COPY.paste)}</button>
      </div>
      ${list}`;
  }
}

if (!customElements.get('phone-connect')) {
  customElements.define('phone-connect', PhoneConnect);
}

export { PhoneConnect, deviceName, phoneLabel };
