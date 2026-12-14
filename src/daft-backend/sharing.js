// @ts-check
//
// Sharing controller (Phase 9): the rider's own relays and Blossom servers,
// the signer, and the outbox, per rider.
//
// The rider key is read from the sealed identity only at the moment of
// signing and never kept here, put in an event, a log line or storage. A
// paired computer has no rider key: getSecretKey returns null there and
// nothing can be signed (it asks the phone instead, Batch 4).
//

import { finalizeEvent } from 'nostr-tools/pure';
import {
  emptyShareEndpoints,
  normalizeShareEndpoints,
  canContact as canContactWith,
  hostOf,
} from '../daft-protocol/share-endpoints.js';
import { assertNoSecrets } from '../daft-protocol/device-sync.js';
import { createRelayClient } from './relay-client.js';
import { createBlossomClient } from './blossom-client.js';
import { createShareOutbox } from './share-outbox.js';

/** @typedef {import('../daft-protocol/share-endpoints.js').ShareEndpoints} ShareEndpoints */
/** @typedef {import('nostr-tools/pure').EventTemplate} EventTemplate */
/** @typedef {{getItem: (k: string) => string | null, setItem: (k: string, v: string) => void, removeItem?: (k: string) => void}} KV */

const ENDPOINTS_KEY = 'daftfit:share:endpoints.v1';
const OLD_ENDPOINTS_KEY = 'daftfit:nostr:endpoints.v1';
// the placeholder hosts older versions shipped as defaults
const PLACEHOLDER = /(^|\.)example\.(org|com|net)$/i;

/**
 * The rider's endpoints. Read once from the pre-Phase 9 record when there is
 * no new one, without the placeholder hosts older versions filled in.
 * @param {KV} storage @returns {ShareEndpoints}
 */
export function readShareEndpoints(storage) {
  try {
    const raw = storage.getItem(ENDPOINTS_KEY);
    if (raw) return normalizeShareEndpoints(JSON.parse(raw)).endpoints;
    const old = JSON.parse(storage.getItem(OLD_ENDPOINTS_KEY) ?? 'null');
    if (!old || typeof old !== 'object') return emptyShareEndpoints();
    const notPlaceholder = (/** @type {unknown} */ u) => {
      try { return !PLACEHOLDER.test(new URL(String(u)).hostname); } catch { return false; }
    };
    return normalizeShareEndpoints({
      relays: (Array.isArray(old.relays) ? old.relays : []).filter(notPlaceholder),
      blossom: [old.blossomUrl].filter(notPlaceholder),
    }).endpoints;
  } catch {
    return emptyShareEndpoints();
  }
}

/**
 * @param {{
 *   storage: KV,
 *   getSecretKey: () => Uint8Array | null,
 *   WebSocketImpl?: typeof WebSocket,
 *   fetchImpl?: typeof fetch,
 *   now?: () => number,
 *   log?: (line: string) => void,
 * }} options
 */
export function createSharingController({ storage, getSecretKey, WebSocketImpl, fetchImpl, now = Date.now, log = () => {} }) {
  /** @param {EventTemplate} template */
  async function signer(template) {
    const sk = getSecretKey();
    if (!sk) throw new Error('This device has no rider key: share from your phone');
    return finalizeEvent(template, sk);
  }

  const getEndpoints = () => readShareEndpoints(storage);
  const canContact = (/** @type {string} */ url) => canContactWith(url, getEndpoints());

  const relays = createRelayClient({ signer, canContact, WebSocketImpl, log });
  const blossom = createBlossomClient({ signer, canContact, fetchImpl, now });
  const outbox = createShareOutbox(storage, { now });

  /**
   * Saves what the rider typed; bad entries are left out and returned.
   * @param {unknown} value
   */
  function setEndpoints(value) {
    const { endpoints, problems } = normalizeShareEndpoints(value);
    storage.setItem(ENDPOINTS_KEY, JSON.stringify(endpoints));
    relays.close();   // reopen with the new list
    return { endpoints, problems };
  }

  /** Sends what waits in the outbox to the rider's relays. */
  async function flush() {
    const ep = getEndpoints();
    if (ep.relays.length === 0) return { sent: 0, waiting: outbox.list().length, failed: 0 };
    return outbox.flush(relays, ep.relays);
  }

  /**
   * Signs an event, puts it in the outbox and tries to send it now.
   * @param {EventTemplate} template
   */
  async function publish(template) {
    assertNoSecrets(template);
    const event = await signer(template);
    outbox.add(event);
    const result = await flush();
    return { event, ...result };
  }

  /**
   * Sends an event signed elsewhere (a gift wrap signs with a one-time key).
   * @param {import('nostr-tools/pure').Event} event
   */
  async function publishSigned(event) {
    assertNoSecrets(event);
    outbox.add(event);
    const result = await flush();
    return { event, ...result };
  }

  /**
   * Sends a signed event once, now, without the outbox: a live update that
   * misses its moment is never worth sending later. Whether a relay took it.
   * @param {import('nostr-tools/pure').Event} event
   */
  async function publishNow(event) {
    assertNoSecrets(event);
    const urls = getEndpoints().relays;
    if (urls.length === 0) return { sent: 0, failed: 0 };
    const results = await relays.publish(urls, event);
    const sent = results.filter((r) => r.ok).length;
    return { sent, failed: results.length - sent };
  }

  /** @param {import('nostr-tools/filter').Filter[]} filters @param {{timeoutMs?: number}} [options] */
  function query(filters, options) {
    return relays.query(getEndpoints().relays, filters, options);
  }

  /**
   * Uploads to each of the rider's Blossom servers; succeeds when one has it.
   * @param {Uint8Array} bytes
   */
  async function uploadBlob(bytes) {
    const servers = getEndpoints().blossom;
    if (servers.length === 0) throw new Error('Add a Blossom server first');
    const results = await Promise.allSettled(servers.map((s) => blossom.upload(s, bytes)));
    const stored = results.flatMap((r) => (r.status === 'fulfilled' ? [r.value] : []));
    results.forEach((r, i) => { if (r.status === 'rejected') log(`blossom ${hostOf(servers[i])}: ${r.reason?.message ?? r.reason}`); });
    if (stored.length === 0) throw results.find((r) => r.status === 'rejected')?.reason ?? new Error('No Blossom server took the file');
    return stored;
  }

  /** Fetches a blob from the first of the rider's servers that has it. @param {string} hash */
  async function getBlob(hash) {
    let last = null;
    for (const s of getEndpoints().blossom) {
      try { return await blossom.get(s, hash); } catch (err) { last = err; }
    }
    throw last ?? new Error('Add a Blossom server first');
  }

  /** Deletes a blob on each of the rider's servers. @param {string} hash */
  async function removeBlob(hash) {
    const results = await Promise.allSettled(getEndpoints().blossom.map((s) => blossom.remove(s, hash)));
    return results.every((r) => r.status === 'fulfilled');
  }

  return {
    getEndpoints,
    setEndpoints,
    canContact,
    publish,
    publishSigned,
    publishNow,
    flush,
    query,
    uploadBlob,
    getBlob,
    removeBlob,
    outbox: { list: outbox.list, drop: outbox.drop },
    close: () => relays.close(),
  };
}
