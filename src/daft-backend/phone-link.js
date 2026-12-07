// @ts-check
//
// Connecting this computer to the rider's phone, page side.
//
//   readPairingLink(text)  what the rider pasted, scanned or opened: a preview
//                          to confirm (the phone's address, how long the code
//                          lasts, read-only access), never a connection yet
//   connectToPhone(...)    after the rider confirms: the pinned connection
//                          (desktop app, electron/pairing-transport.cjs), then
//                          pairWithPhone (device-sync.js)
//
// Every failure arrives as {state: 'failed', code} with the codes of
// src/daft-protocol/pairing-v2.ts, for the screens to explain. Version 1
// links (the retired flow that copied the rider's key) are recognised and
// refused as unsupported-version; nothing handles them any more.
//

import {
  PairingError,
  pairingLinkVersion,
  parsePairingLinkV2,
  toBase64Url,
} from '../daft-protocol/pairing-v2.js';
import { syncFailure } from '../daft-protocol/device-sync.js';
import { pairWithPhone } from './device-sync.js';

const MAX_LINK = 1024;

/** @typedef {import('./device-sync.js').Transport} Transport */
/**
 * The desktop app's bridge (electron/preload.cjs).
 * @typedef {{
 *   connect: (pin: {hosts: string[], port: number, fingerprint: string}) => Promise<{ok: boolean, id?: string, code?: string}>,
 *   send: (id: string, text: string) => Promise<boolean>,
 *   close: (id: string) => Promise<boolean>,
 *   onEvent: (fn: (ev: {id: string, type: string, data?: string, code?: string}) => void) => () => void,
 *   takeLink?: () => Promise<string | null>,
 *   onLink?: (fn: (uri: string) => void) => () => void,
 * }} PairingBridge
 */

/** @returns {PairingBridge | null} */
function desktopBridge() {
  return /** @type {any} */ (globalThis).window?.daftDesktop?.pairing ?? null;
}

/** the phone's certificate as a short, readable ID: "AB12 CD34 EF56 7890" @param {Uint8Array} bytes */
function shortId(bytes) {
  const hex = Array.from(bytes.slice(0, 8), (b) => b.toString(16).padStart(2, '0')).join('').toUpperCase();
  return hex.match(/.{4}/g)?.join(' ') ?? hex;
}

/**
 * What the rider pasted. Strict: the link alone (surrounding whitespace
 * aside); nothing connects from here.
 * @param {unknown} text
 * @param {{now?: number}} [o]
 * @returns {{ok: true, version: 2, uri: string, preview: {hosts: string[], port: number, expiresAt: number, secondsLeft: number, access: 'read', phoneId: string}}
 *         | {ok: false, code: string, message: string}}
 */
function readPairingLink(text, { now = Math.floor(Date.now() / 1000) } = {}) {
  const uri = String(text ?? '').trim();
  if (!uri) return { ok: false, code: 'not-a-pairing-link', message: 'Nothing pasted' };
  if (uri.length > MAX_LINK) return { ok: false, code: 'bad-link', message: 'Too long for a pairing link' };
  if (pairingLinkVersion(uri) === 1) {
    return { ok: false, code: 'unsupported-version', message: 'An older pairing link: no longer supported' };
  }
  try {
    const link = parsePairingLinkV2(uri, { now });
    return {
      ok: true,
      version: 2,
      uri,
      preview: {
        hosts: link.hosts,
        port: link.port,
        expiresAt: link.expiresAt,
        secondsLeft: link.expiresAt - now,
        access: 'read',
        phoneId: shortId(link.fingerprint),
      },
    };
  } catch (err) {
    const f = syncFailure(err);
    return { ok: false, code: f.code, message: f.message };
  }
}

/**
 * Opens the pinned connection; resolves with a Transport once it is open.
 * @param {PairingBridge} bridge
 * @param {{hosts: string[], port: number, fingerprint: Uint8Array}} pin
 * @returns {Promise<Transport>}
 */
async function openPinnedTransport(bridge, pin) {
  // listen before connecting: nothing the phone sends may slip past
  /** @type {any[]} */
  const early = [];
  /** @type {((msg: any) => void) | null} */
  let onMessage = null;
  /** @type {((reason?: unknown) => void) | null} */
  let onClose = null;
  /** @type {unknown} */
  let closedEarly = null;
  let id = '';
  let closed = false;

  /** @param {unknown} reason */
  const finish = (reason) => {
    if (closed) return;
    closed = true;
    stop();
    if (onClose) onClose(reason);
    else closedEarly = reason;
  };
  const stop = bridge.onEvent((ev) => {
    if (!id || ev?.id !== id || closed) return;
    if (ev.type === 'message') {
      let msg;
      try { msg = JSON.parse(String(ev.data)); } catch {
        bridge.close(id);
        finish(new PairingError('bad-message', 'The phone sent something unreadable'));
        return;
      }
      if (onMessage) onMessage(msg); else early.push(msg);
    } else if (ev.type === 'closed') {
      finish(new PairingError(/** @type {any} */ (ev.code === 'pin-mismatch' || ev.code === 'unreachable' ? ev.code : 'closed'), 'The phone disconnected'));
    }
  });

  let r;
  try {
    r = await bridge.connect({ hosts: pin.hosts, port: pin.port, fingerprint: toBase64Url(pin.fingerprint) });
  } catch {
    r = { ok: false, code: 'unreachable' };
  }
  if (!r?.ok || !r.id) {
    stop();
    const code = ['pin-mismatch', 'unreachable', 'bad-link', 'not-allowed'].includes(String(r?.code)) ? String(r?.code) : 'unreachable';
    throw new PairingError(/** @type {any} */ (code), code === 'pin-mismatch'
      ? 'Something answered at the phone\'s address, but it isn\'t the phone'
      : 'Couldn\'t reach the phone');
  }
  id = r.id;

  return {
    send(msg) {
      if (closed) throw new PairingError('closed', 'The connection was closed');
      bridge.send(id, JSON.stringify(msg));
    },
    close() {
      if (closed) return;
      closed = true;
      stop();
      bridge.close(id);
    },
    onMessage(cb) {
      onMessage = cb;
      for (const m of early.splice(0)) cb(m);
    },
    onClose(cb) {
      onClose = cb;
      if (closedEarly !== null) cb(closedEarly);
    },
  };
}

/**
 * After the rider confirmed the preview: connect, pair, start the read-only
 * sync. Statuses: connecting, confirm-code {code}, paired, syncing, synced,
 * or failed {code, message}; cancelled once `signal` aborts.
 * @param {{
 *   uri: string,
 *   deviceName?: string,
 *   stores: {deviceKeys: any, phones: any, replica: any},
 *   profile?: string,
 *   onStatus?: (s: {state: string, [k: string]: any}) => void,
 *   bridge?: PairingBridge | null,
 *   now?: number,
 *   approvalTimeoutMs?: number,
 *   signal?: AbortSignal,
 * }} o
 */
async function connectToPhone({ uri, deviceName = 'Computer', stores, profile, onStatus = () => {}, bridge = desktopBridge(), now, approvalTimeoutMs, signal }) {
  /** @param {unknown} err @returns {never} */
  const failed = (err) => {
    onStatus({ state: 'failed', ...syncFailure(err) });
    throw err;
  };
  /** @returns {never} */
  const cancelled = () => {
    onStatus({ state: 'cancelled' });
    throw new PairingError('closed', 'Cancelled');
  };
  if (!bridge) {
    return failed(new PairingError('unavailable', 'Connecting to a phone needs the daft.fit desktop app'));
  }
  let link;
  try {
    link = parsePairingLinkV2(uri, { now });
  } catch (err) {
    return failed(err);
  }
  onStatus({ state: 'connecting', hosts: link.hosts });
  let transport;
  try {
    transport = await openPinnedTransport(bridge, link);
  } catch (err) {
    if (signal?.aborted) return cancelled();
    return failed(err);
  }
  if (signal?.aborted) {
    transport.close();
    return cancelled();
  }
  return pairWithPhone({
    uri, deviceKeys: stores.deviceKeys, deviceName, transport,
    phones: stores.phones, replica: stores.replica, profile, onStatus, now, approvalTimeoutMs, signal,
  });
}

/**
 * daftfit://pair links the desktop app was opened with: each one becomes a
 * preview for the rider to confirm, exactly like a pasted link.
 * @param {(result: ReturnType<typeof readPairingLink>) => void} fn
 * @param {PairingBridge | null} [bridge]
 * @returns {() => void} stop listening
 */
function onPairingLinks(fn, bridge = desktopBridge()) {
  if (!bridge?.onLink || !bridge.takeLink) return () => {};
  const stop = bridge.onLink((uri) => fn(readPairingLink(uri)));
  bridge.takeLink().then((uri) => { if (uri) fn(readPairingLink(uri)); }).catch(() => {});
  return stop;
}

export { readPairingLink, connectToPhone, openPinnedTransport, onPairingLinks, desktopBridge };
