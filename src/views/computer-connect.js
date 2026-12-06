// @ts-check
//
// "Connect a computer": the phone's side of pairing (Phase 3). The phone
// shows a code (QR, or a link to copy); the computer scans it; both show the
// same six numbers; the rider taps Allow; the computer gets a read-only copy
// of the rider's rides, workouts and plan. The work is in phone-host.js;
// this is the screens. The words are in phone-connect-copy.js.
//
// Android app only (the native PhoneLink plugin serves the connection).
//

import { renderQrSvg } from '../daft-backend/qr-code.js';
import {
  HOST_COPY, allowQuestion, hostErrorCopy, sentSummary, spacedCode, timeLeft,
} from './phone-connect-copy.js';

/** @param {unknown} s */
const esc = (s) => String(s ?? '').replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' })[c] ?? c);

/**
 * The app's phone host: the native link, the rider's public key, the rider's data.
 * @param {(s: {state: string, [k: string]: any}) => void} onStatus
 */
async function appHost(onStatus) {
  const [{ nativePhoneLink }, { createPhoneHost }, { createPhoneDataSource }, { idbKeyValue }, { daftBackend }, { history }, { idb }, { db }, { thresholds }] = await Promise.all([
    import('../platform/android/phone-link.js'),
    import('../daft-backend/phone-host.js'),
    import('../daft-backend/phone-data.js'),
    import('../daft-backend/device-sync.js'),
    import('../daft-backend/index.js'),
    import('../training/history.js'),
    import('../storage/idb.js'),
    import('../db.js'),
    import('../training/rider-thresholds.js'),
  ]);
  /** @param {string} store */
  const all = async (store) => { try { return (await idb.getAll(store)) ?? []; } catch { return []; } };
  const riderPubkey = () => daftBackend.identity.publicKey();   // the public key only, never the secret
  return createPhoneHost({
    link: nativePhoneLink(),
    riderPubkey,
    source: createPhoneDataSource({
      rider: riderPubkey,
      kv: idbKeyValue('daftfit-phone-sync'),
      read: {
        rides: () => history.replicaSyncRides(),
        workouts: () => all('workouts'),
        plan: () => all('plan'),
        ratings: () => all('rideRatings'),
        profile: () => ({ ftp: /** @type {any} */ (db).ftp, weight: /** @type {any} */ (db).weight, lthr: thresholds.effective() }),
        rideFile: (id) => history.rideFile(id),
      },
    }),
    onStatus,
  });
}

class ComputerConnect extends HTMLElement {
  constructor() {
    super();
    /** @type {((onStatus: (s: any) => void) => Promise<any> | any) | null} set before connecting to replace the app's host (tests) */
    this.makeHost = null;
    /** @type {any} */
    this.host = null;
    /** @type {{screen: string, [k: string]: any}} */
    this.view = { screen: 'start' };
    /** @type {Record<string, number>} */
    this.sent = {};
    this.deviceName = '';
    /** @type {ReturnType<typeof setInterval> | null} */
    this.tick = null;
  }

  connectedCallback() {
    this.ac = new AbortController();
    this.addEventListener('click', (e) => this.onClick(e), { signal: this.ac.signal });
    this.view = { screen: 'start' };
    this.render();
  }

  disconnectedCallback() {
    this.ac?.abort();
    this.stopTick();
    this.host?.cancel();   // leaving the screen stops serving
    this.host = null;
  }

  /** @param {{screen: string, [k: string]: any}} view */
  go(view) {
    this.view = view;
    if (view.screen !== 'showing') this.stopTick();
    this.render();
  }

  stopTick() {
    if (this.tick) clearInterval(this.tick);
    this.tick = null;
  }

  async show() {
    this.go({ screen: 'starting' });
    this.sent = {};
    this.deviceName = '';
    try {
      this.host = await (this.makeHost ?? appHost)((/** @type {any} */ s) => this.onStatus(s));
      await this.host.start();
    } catch (err) {
      console.error(':computer-connect', err);
      this.go({ screen: 'error', code: 'unknown' });
    }
  }

  /** @param {{state: string, [k: string]: any}} s */
  onStatus(s) {
    switch (s.state) {
      case 'starting': this.go({ screen: 'starting' }); break;
      case 'showing':
        this.go({ screen: 'showing', uri: s.uri, expiresAt: s.expiresAt });
        // "works for about 3 minutes" stays true while the screen is open
        this.tick = setInterval(() => { if (this.view.screen === 'showing') this.renderTime(); }, 15_000);
        break;
      case 'confirm':
        this.deviceName = s.deviceName;
        this.go({ screen: 'confirm', code: s.code, deviceName: s.deviceName });
        break;
      case 'allowed': this.go({ screen: 'sending' }); break;
      case 'sent':
        for (const [k, n] of Object.entries(s.summary ?? {})) this.sent[k] = (this.sent[k] ?? 0) + Number(n);
        break;
      case 'done': this.go({ screen: 'done', summary: sentSummary(this.sent, this.deviceName) }); this.host = null; break;
      case 'denied': this.go({ screen: 'start', note: HOST_COPY.denied }); this.host = null; break;
      case 'failed': this.go({ screen: 'error', code: s.code }); this.host = null; break;
      case 'cancelled': if (this.view.screen !== 'start') this.go({ screen: 'start' }); this.host = null; break;
      default: break;
    }
  }

  /** @param {Event} e */
  async onClick(e) {
    const btn = /** @type {HTMLElement | null} */ (/** @type {Element} */ (e.target).closest('[data-cc-act]'));
    if (!btn) return;
    const act = btn.dataset.ccAct;
    if (act === 'show' || act === 'retry') await this.show();
    else if (act === 'allow') await this.host?.allow();
    else if (act === 'deny') await this.host?.deny();
    else if (act === 'cancel') { await this.host?.cancel(); this.host = null; this.go({ screen: 'start' }); }
    else if (act === 'done' || act === 'back') this.go({ screen: 'start' });
    else if (act === 'copy') {
      try {
        await navigator.clipboard.writeText(this.view.uri);
        this.go({ ...this.view, copied: true });
      } catch {
        // no clipboard: select the link so it can be copied by hand
        /** @type {HTMLInputElement | null} */ (this.querySelector('input[name="link"]'))?.select();
      }
    }
  }

  renderTime() {
    const el = this.querySelector('[data-cc-time]');
    if (el) el.textContent = `The code works for ${timeLeft(Math.max(0, this.view.expiresAt - Date.now() / 1000))}.`;
  }

  render() {
    const v = this.view;
    const cancel = `<button type="button" class="btn rm--btn btn--quiet" data-cc-act="cancel">${esc(HOST_COPY.cancel)}</button>`;
    const body = {
      start: () => `
        <p class="rm--note">${esc(HOST_COPY.intro)}</p>
        ${v.note ? `<p class="rm--note" role="status">${esc(v.note)}</p>` : ''}
        <div class="rm--buttons"><button type="button" class="btn rm--btn btn--primary" data-cc-act="show">${esc(HOST_COPY.show)}</button></div>`,
      starting: () => `<p class="rm--note" role="status">${esc(HOST_COPY.starting)}</p>`,
      showing: () => `
        <p class="rm--note">${esc(HOST_COPY.scanHelp)}</p>
        <div class="cc--qr">${renderQrSvg(v.uri, { moduleSize: 4, margin: 4 })}</div>
        <label class="field">
          <input class="input pc--mono" name="link" readonly value="${esc(v.uri)}" aria-label="${esc(HOST_COPY.copyLink)}">
        </label>
        <div class="rm--buttons">
          <button type="button" class="btn rm--btn" data-cc-act="copy">${esc(HOST_COPY.copyLink)}</button>
          ${cancel}
        </div>
        ${v.copied ? `<p class="rm--note" role="status">${esc(HOST_COPY.copied)}</p>` : ''}
        <p class="rm--note" data-cc-time>The code works for ${esc(timeLeft(Math.max(0, v.expiresAt - Date.now() / 1000)))}.</p>
        <p class="rm--note">${esc(HOST_COPY.keepOpen)}</p>`,
      confirm: () => `
        <h4 class="rm--h">${esc(allowQuestion(v.deviceName))}</h4>
        <p class="pc--code" aria-label="${esc(String(v.code).split('').join(' '))}">${esc(spacedCode(v.code))}</p>
        <p class="rm--note">${esc(HOST_COPY.confirmMatch)}</p>
        <div class="rm--buttons">
          <button type="button" class="btn rm--btn btn--primary" data-cc-act="allow">${esc(HOST_COPY.allow)}</button>
          <button type="button" class="btn rm--btn" data-cc-act="deny">${esc(HOST_COPY.dontAllow)}</button>
        </div>`,
      sending: () => `<p class="rm--note" role="status">${esc(HOST_COPY.sending)}</p>`,
      done: () => `
        <h4 class="rm--h">${esc(HOST_COPY.doneHeading)}</h4>
        <p class="rm--note" role="status">${esc(v.summary)}</p>
        <div class="rm--buttons"><button type="button" class="btn rm--btn btn--primary" data-cc-act="done">${esc(HOST_COPY.close)}</button></div>`,
      error: () => {
        const c = hostErrorCopy(v.code);
        const act = c.retry === 'Back' ? 'back' : 'retry';
        return `
        <div role="alert" data-cc-error="${esc(v.code)}">
          <h4 class="rm--h">${esc(c.title)}</h4>
          <p class="rm--note">${esc(c.detail)}</p>
        </div>
        <div class="rm--buttons"><button type="button" class="btn rm--btn btn--primary" data-cc-act="${act}">${esc(c.retry)}</button></div>`;
      },
    }[v.screen] ?? (() => '');
    this.innerHTML = `
      <section class="pc" data-cc-screen="${esc(v.screen)}">
        <h3 class="rm--h">${esc(HOST_COPY.heading)}</h3>
        ${body()}
      </section>`;
  }
}

if (!customElements.get('computer-connect')) {
  customElements.define('computer-connect', ComputerConnect);
}

export { ComputerConnect };
