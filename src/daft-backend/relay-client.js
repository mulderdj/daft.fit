// @ts-check
//
// Talks to the rider's own Nostr relays (Phase 9): publish signed events and
// read events back, with NIP-42 sign-in when a relay asks for it.
//
// The client never holds a key: `signer` signs an event template and returns
// the signed event (the rider key stays in the sharing controller). Only URLs
// that `canContact` allows are opened. Log lines carry a relay's host and a
// reason, never an event's content.
//

import { AbstractRelay } from 'nostr-tools/abstract-relay';
import { verifyEvent } from 'nostr-tools/pure';
import { hostOf } from '../daft-protocol/share-endpoints.js';

/** @typedef {import('nostr-tools/pure').Event} NostrEvent */
/** @typedef {import('nostr-tools/pure').EventTemplate} EventTemplate */
/** @typedef {import('nostr-tools/pure').VerifiedEvent} VerifiedEvent */
/** @typedef {import('nostr-tools/filter').Filter} Filter */
/** @typedef {{url: string, ok: boolean, reason: string}} PublishResult */

const CONNECT_TIMEOUT_MS = 8000;
const QUERY_TIMEOUT_MS = 8000;
const DEFAULT_IDLE_CLOSE_MS = 60_000;

/**
 * @param {{
 *   signer: (template: EventTemplate) => Promise<VerifiedEvent>,
 *   canContact: (url: string) => boolean,
 *   WebSocketImpl?: typeof WebSocket,
 *   log?: (line: string) => void,
 *   idleCloseMs?: number,
 * }} options
 */
export function createRelayClient({ signer, canContact, WebSocketImpl = globalThis.WebSocket, log = () => {}, idleCloseMs = DEFAULT_IDLE_CLOSE_MS }) {
  /** @type {Map<string, Promise<AbstractRelay>>} */
  const relays = new Map();
  /** @type {Map<string, number>} */
  const inFlight = new Map();
  /** @type {Map<string, ReturnType<typeof setTimeout>>} */
  const idleTimers = new Map();

  /** @param {string} url */
  function clearIdleTimer(url) {
    const timer = idleTimers.get(url);
    if (timer !== undefined) {
      clearTimeout(timer);
      idleTimers.delete(url);
    }
  }

  /** @param {string} url */
  function beginUse(url) {
    clearIdleTimer(url);
    inFlight.set(url, (inFlight.get(url) ?? 0) + 1);
  }

  /** @param {string} url */
  function endUse(url) {
    const n = (inFlight.get(url) ?? 1) - 1;
    if (n > 0) {
      inFlight.set(url, n);
      return;
    }
    inFlight.delete(url);
    if (!(idleCloseMs > 0) || !Number.isFinite(idleCloseMs) || !relays.has(url)) return;
    clearIdleTimer(url);
    const timer = setTimeout(() => {
      idleTimers.delete(url);
      if ((inFlight.get(url) ?? 0) > 0) return;
      const p = relays.get(url);
      relays.delete(url);
      p?.then((c) => c.close(), () => {});
    }, idleCloseMs);
    /** @type {any} */ (timer)?.unref?.();
    idleTimers.set(url, timer);
  }

  /** @param {string} url */
  function relay(url) {
    let r = relays.get(url);
    if (!r) {
      r = (async () => {
        const conn = new AbstractRelay(url, { verifyEvent, websocketImplementation: WebSocketImpl, enableReconnect: false });
        conn.onauth = signer;   // answers a relay's AUTH challenge (NIP-42)
        conn.onnotice = (msg) => log(`relay ${hostOf(url)} notice: ${String(msg).slice(0, 120)}`);
        conn.onclose = () => {
          clearIdleTimer(url);
          relays.delete(url);
        };
        await conn.connect({ timeout: CONNECT_TIMEOUT_MS });
        return conn;
      })();
      r.catch(() => {
        clearIdleTimer(url);
        relays.delete(url);
      });
      relays.set(url, r);
    }
    return r;
  }

  /**
   * Sends one signed event to each relay; signs in and tries once more when a
   * relay answers auth-required.
   * @param {string[]} urls @param {NostrEvent} event
   * @returns {Promise<PublishResult[]>}
   */
  async function publish(urls, event) {
    return Promise.all(urls.map(async (url) => {
      if (!canContact(url)) return { url, ok: false, reason: 'blocked: not one of your servers' };
      beginUse(url);
      try {
        const conn = await relay(url);
        try {
          await conn.publish(event);
        } catch (err) {
          if (!/^auth-required/i.test(errText(err))) throw err;
          await conn.auth(signer);
          await conn.publish(event);
        }
        return { url, ok: true, reason: '' };
      } catch (err) {
        const reason = errText(err).slice(0, 200);
        log(`relay ${hostOf(url)} refused ${event.kind}: ${reason}`);
        return { url, ok: false, reason };
      } finally {
        endUse(url);
      }
    }));
  }

  /**
   * Reads events matching `filters` from each relay until it has sent all it
   * has (EOSE) or the time runs out. One copy per event id, signatures checked.
   * @param {string[]} urls @param {Filter[]} filters @param {{timeoutMs?: number}} [options]
   * @returns {Promise<NostrEvent[]>}
   */
  async function query(urls, filters, { timeoutMs = QUERY_TIMEOUT_MS } = {}) {
    /** @type {Map<string, NostrEvent>} */
    const seen = new Map();
    await Promise.all(urls.filter(canContact).map(async (url) => {
      beginUse(url);
      try {
        const conn = await relay(url);
        await new Promise((resolve) => {
          let finished = false;
          /** @type {import('nostr-tools/abstract-relay').Subscription | null} */
          let sub = null;
          const timer = setTimeout(done, timeoutMs);
          sub = conn.subscribe(filters, {
            onevent: (ev) => { if (!seen.has(ev.id)) seen.set(ev.id, ev); },
            oneose: done,
            onclose: (reason) => {
              if (/^auth-required/i.test(reason ?? '')) log(`relay ${hostOf(url)} wants sign-in to read`);
              done();
            },
          });
          function done() {
            if (finished) return;
            finished = true;
            clearTimeout(timer);
            if (sub && !sub.closed) sub.close();
            resolve(undefined);
          }
        });
      } catch (err) {
        log(`relay ${hostOf(url)} read failed: ${errText(err).slice(0, 120)}`);
      } finally {
        endUse(url);
      }
    }));
    return [...seen.values()];
  }

  async function close() {
    for (const timer of idleTimers.values()) clearTimeout(timer);
    idleTimers.clear();
    inFlight.clear();
    const all = [...relays.values()];
    relays.clear();
    await Promise.all(all.map((p) => p.then((c) => c.close(), () => {})));
  }

  return { publish, query, close };
}

/** @param {unknown} err */
function errText(err) {
  return err instanceof Error ? err.message : String(err);
}
