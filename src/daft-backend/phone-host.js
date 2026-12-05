// @ts-check
//
// The phone's side of "Connect a computer" (Phase 3, pairing v2).
//
//   native link (PhoneLinkPlugin.java)    serves WSS on this phone's Wi-Fi or
//                                         hotspot address, with a Keystore
//                                         certificate; passes frames through
//   createPhonePairing (pairing-v2.ts)    the link with the certificate's
//                                         fingerprint; checks the computer's hello
//   the rider                             compares the numbers, taps Allow
//   createPhoneSyncResponder              answers read-only requests with the
//   (device-sync.ts)                      rider's rides, workouts, plan, ...
//                                         and a ride's file (.fit) in chunks
//
// Only the rider's public key is ever used here: never the secret key.
// One computer at a time, one copy per code: when the copy is done, or the
// code runs out, the server stops.
//

import {
  PairingError,
  createPhonePairing,
  fromBase64Url,
} from '../daft-protocol/pairing-v2.js';
import { createPhoneSyncResponder } from '../daft-protocol/device-sync.js';

/**
 * The native side, as phone-link.js (platform/android) wraps PhoneLinkPlugin.
 * @typedef {{
 *   start(): Promise<{hosts: string[], port: number, fingerprint: string}>,
 *   send(id: string, data: string): Promise<boolean>,
 *   disconnect(id: string): Promise<void>,
 *   stop(): Promise<void>,
 *   on(event: 'open' | 'message' | 'close', fn: (e: {id: string, data?: string, remote?: string, code?: number}) => void): () => void,
 * }} NativeLink
 */

/** @typedef {{state: string, [k: string]: any}} HostStatus */

/** native start() failures, as plain codes for the screens @param {any} err */
function startFailure(err) {
  const code = String(err?.code ?? '');
  if (['no-network', 'local-network-denied', 'local-network-undeclared', 'unavailable'].includes(code)) return code;
  return 'unknown';
}

/**
 * @param {{
 *   link: NativeLink,
 *   riderPubkey: () => string | null,
 *   source: import('../daft-protocol/device-sync').PhoneDataSource,
 *   onStatus?: (s: HostStatus) => void,
 *   now?: () => number,
 *   ttlSeconds?: number,
 *   maxRecords?: number,
 *   maxBytes?: number,
 *   fileChunkBytes?: number,
 *   fileMaxBytes?: number,
 * }} options
 */
function createPhoneHost({ link, riderPubkey, source, onStatus = () => {}, now = () => Math.floor(Date.now() / 1000), ttlSeconds, maxRecords, maxBytes, fileChunkBytes, fileMaxBytes }) {
  /** @type {ReturnType<typeof createPhonePairing> | null} */
  let pairing = null;
  /** @type {ReturnType<typeof createPhoneSyncResponder> | null} */
  let responder = null;
  /** @type {string | null} the computer we are talking to */
  let peer = null;
  /** @type {{code: string, deviceName: string} | null} */
  let asking = null;
  let rider = '';
  let running = false;
  /** @type {Array<() => void>} */
  let offs = [];
  /** @type {ReturnType<typeof setTimeout> | undefined} */
  let expiry;
  let queue = Promise.resolve();

  const status = (/** @type {HostStatus} */ s) => { try { onStatus(s); } catch (e) { console.error(':phone-host', e); } };

  async function stop(/** @type {HostStatus | null} */ final = null) {
    if (!running) return;
    running = false;
    clearTimeout(expiry);
    for (const off of offs) off();
    offs = [];
    if (pairing?.state === 'open' || pairing?.state === 'awaiting-approval') pairing.deny();
    pairing = null;
    responder = null;
    peer = null;
    asking = null;
    try { await link.stop(); } catch { /* already stopped */ }
    if (final) status(final);
  }

  /** before Allow, failures go back in plain text @param {string} id @param {string} code */
  const refuse = async (id, code) => {
    try { await link.send(id, JSON.stringify({ type: 'error', code })); } catch { /* gone */ }
    try { await link.disconnect(id); } catch { /* gone */ }
  };

  /** @param {{id: string, data?: string}} e */
  async function onMessage(e) {
    if (!running || !pairing) return;
    if (peer && e.id !== peer) { await refuse(e.id, 'used'); return; }
    /** @type {any} */
    let msg;
    try {
      msg = JSON.parse(String(e.data ?? ''));
    } catch {
      await refuse(e.id, 'bad-message');
      return;
    }

    // after Allow: read-only requests over the secure channel
    if (responder) {
      let r;
      try {
        r = await responder.handle(msg);
      } catch (err) {
        // the rider's data couldn't be read: end it, the computer sees the phone leave
        console.error(':phone-host', err);
        try { await link.disconnect(e.id); } catch { /* gone */ }
        await stop({ state: 'failed', code: 'unknown' });
        return;
      }
      // one frame at a time: a file's chunks are sealed as they go out; stop if the computer is gone
      for (const f of r.frames) {
        if (!(await link.send(e.id, JSON.stringify(f)))) break;
      }
      if (r.summary) status({ state: 'sent', summary: r.summary, skipped: r.skipped ?? 0, deviceName: asking?.deviceName });
      if (r.close) await stop({ state: 'done', recordsSent: responder?.recordsSent ?? 0 });
      return;
    }

    // before: the computer's hello
    if (pairing.state !== 'open') { await refuse(e.id, 'used'); return; }
    try {
      const shown = pairing.receiveHello(msg, now());
      peer = e.id;
      asking = { code: shown.code, deviceName: shown.deviceName };
      status({ state: 'confirm', code: shown.code, deviceName: shown.deviceName });
    } catch (err) {
      const code = err instanceof PairingError ? err.code : 'bad-message';
      await refuse(e.id, code);
      // too many bad tries, or the code ran out: this code is finished
      // (receiveHello may have closed it: read the state again)
      if (pairing && /** @type {string} */ (pairing.state) === 'closed') await stop({ state: 'failed', code });
    }
  }

  return Object.freeze({
    get running() { return running; },
    get asking() { return asking; },

    /** serve, and make the link to show (as a QR code and to copy) */
    async start() {
      await stop();
      const r = riderPubkey();
      if (!r) { status({ state: 'failed', code: 'unavailable' }); return null; }
      rider = r;
      status({ state: 'starting' });
      let served;
      try {
        served = await link.start();
      } catch (err) {
        status({ state: 'failed', code: startFailure(err) });
        return null;
      }
      running = true;
      try {
        pairing = createPhonePairing({
          certificateFingerprint: fromBase64Url(served.fingerprint, 32),
          hosts: served.hosts,
          port: served.port,
          riderPubkey: rider,
          now: now(),
          ttlSeconds,
        });
      } catch (err) {
        await stop({ state: 'failed', code: err instanceof PairingError ? err.code : 'unknown' });
        return null;
      }
      const serialized = (/** @type {(e: any) => Promise<void>} */ fn) => (/** @type {any} */ e) => {
        queue = queue.then(() => fn(e)).catch((err) => console.error(':phone-host', err));
      };
      offs = [
        link.on('message', serialized(onMessage)),
        link.on('close', serialized(async (e) => {
          if (!running || e.id !== peer) return;
          // the computer left: before Allow, the code can be tried again; after, it's over
          if (responder) await stop({ state: 'done', recordsSent: responder.recordsSent });
          else if (pairing?.state === 'awaiting-approval') await stop({ state: 'failed', code: 'closed' });
        })),
      ];
      const left = Math.max(0, pairing.link.expiresAt - now());
      expiry = setTimeout(() => { if (!responder) stop({ state: 'failed', code: 'expired' }); }, left * 1000);
      /** @type {any} */ (expiry)?.unref?.();   // node (tests): don't hold the process open
      status({ state: 'showing', uri: pairing.uri, expiresAt: pairing.link.expiresAt, hosts: served.hosts });
      return pairing.uri;
    },

    /** the rider tapped Allow */
    async allow() {
      if (!running || !pairing || !peer || pairing.state !== 'awaiting-approval') return false;
      const { channel, frame } = pairing.approve(now());
      responder = createPhoneSyncResponder({ channel, rider, source, maxRecords, maxBytes, fileChunkBytes, fileMaxBytes });
      clearTimeout(expiry);
      status({ state: 'allowed', deviceName: asking?.deviceName });
      await link.send(peer, JSON.stringify(frame));
      return true;
    },

    /** the rider tapped Don't allow */
    async deny() {
      if (!running || !pairing) return;
      const id = peer;
      pairing.deny();
      if (id) await refuse(id, 'not-allowed');
      await stop({ state: 'denied' });
    },

    /** the rider left the screen, or tapped Cancel */
    cancel: () => stop({ state: 'cancelled' }),
  });
}

export { createPhoneHost };
