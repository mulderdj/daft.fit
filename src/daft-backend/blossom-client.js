// @ts-check
//
// The rider's own Blossom servers (Phase 9, BUD-01/02): upload, fetch, check
// and delete blobs by SHA-256, with kind 24242 authorization.
//
// Like the relay client it holds no key: `signer` signs the authorization.
// Every blob is checked against its SHA-256 both ways. Requests that carry
// authorization never follow a redirect, so the header can't be passed to
// another host. Only URLs that `canContact` allows are opened.
//

import { sha256 } from '@noble/hashes/sha2.js';
import { bytesToHex } from '@noble/hashes/utils.js';
import { bytesToBase64 } from '../daft-protocol/crypto.js';
import { hostOf, isOwnNetworkHost } from '../daft-protocol/share-endpoints.js';

/** @typedef {import('nostr-tools/pure').EventTemplate} EventTemplate */
/** @typedef {import('nostr-tools/pure').VerifiedEvent} VerifiedEvent */
/** @typedef {{url: string, sha256: string, size: number}} BlobDescriptor */

export const BLOSSOM_AUTH_KIND = 24242;
export const BLOSSOM_MAX_BYTES = 16 * 1024 * 1024;
const AUTH_TTL_S = 300;
const HEX64 = /^[0-9a-f]{64}$/;

export class BlossomError extends Error {
  /** @param {'blocked' | 'refused' | 'mismatch' | 'too-large' | 'not-found' | 'network'} code @param {string} message */
  constructor(code, message) {
    super(message);
    this.name = 'BlossomError';
    this.code = code;
  }
}

/** @param {Uint8Array} bytes */
export const sha256Hex = (bytes) => bytesToHex(sha256(bytes));

/**
 * @param {{
 *   signer: (template: EventTemplate) => Promise<VerifiedEvent>,
 *   canContact: (url: string) => boolean,
 *   fetchImpl?: typeof fetch,
 *   now?: () => number,
 * }} options
 */
export function createBlossomClient({ signer, canContact, fetchImpl = globalThis.fetch?.bind(globalThis), now = Date.now }) {
  /** @param {'upload' | 'get' | 'delete'} verb @param {string} hash */
  async function authHeader(verb, hash) {
    const created = Math.floor(now() / 1000);
    const ev = await signer({
      kind: BLOSSOM_AUTH_KIND,
      created_at: created,
      content: `${verb} ${hash.slice(0, 12)}`,
      tags: [['t', verb], ['x', hash], ['expiration', String(created + AUTH_TTL_S)]],
    });
    return `Nostr ${bytesToBase64(new TextEncoder().encode(JSON.stringify(ev)))}`;
  }

  /** @param {string} server @param {string} path */
  function target(server, path) {
    const url = `${server.replace(/\/+$/, '')}/${path}`;
    if (!canContact(url)) throw new BlossomError('blocked', `${hostOf(url)} is not one of your servers`);
    return url;
  }

  /** @param {Response} res @param {string} what */
  function refused(res, what) {
    const reason = res.headers?.get?.('x-reason') ?? '';
    return new BlossomError(res.status === 404 ? 'not-found' : 'refused', `${what}: ${res.status} ${reason.slice(0, 120)}`.trim());
  }

  /**
   * @param {string} server @param {Uint8Array} bytes
   * @returns {Promise<BlobDescriptor>}
   */
  async function upload(server, bytes) {
    if (bytes.byteLength > BLOSSOM_MAX_BYTES) throw new BlossomError('too-large', 'blob over 16 MiB');
    const hash = sha256Hex(bytes);
    const url = target(server, 'upload');
    const res = await send(url, {
      method: 'PUT',
      redirect: 'error',
      headers: { Authorization: await authHeader('upload', hash), 'Content-Type': 'application/octet-stream', 'X-SHA-256': hash },
      // a File: on Android, Capacitor's fetch sends any other binary body as text, which breaks it
      body: new File([/** @type {BlobPart} */ (/** @type {unknown} */ (bytes))], 'blob', { type: 'application/octet-stream' }),
    });
    if (!res.ok) throw refused(res, `upload to ${hostOf(url)}`);
    const fallbackUrl = target(server, hash);
    const desc = await res.json().catch(() => null);
    if (desc?.sha256 !== hash) throw new BlossomError('mismatch', `${hostOf(url)} stored a different blob`);
    let finalUrl = fallbackUrl;
    if (typeof desc.url === 'string') {
      try {
        const expected = new URL(server);
        const given = new URL(desc.url);
        const sameOrigin = `${given.protocol}//${given.host.toLowerCase()}` === `${expected.protocol}//${expected.host.toLowerCase()}`;
        if (!given.username && !given.password && sameOrigin && (given.protocol === 'https:' || (given.protocol === 'http:' && isOwnNetworkHost(given.hostname))) && canContact(desc.url)) {
          finalUrl = desc.url;
        }
      } catch { /* fall back to target(server, hash) */ }
    }
    return { url: finalUrl, sha256: hash, size: bytes.byteLength };
  }

  /**
   * Fetches a blob and checks its hash. Asks without authorization first,
   * and signs a get authorization only when the server answers 401.
   * @param {string} server @param {string} hash
   */
  async function get(server, hash) {
    if (!HEX64.test(hash)) throw new BlossomError('mismatch', 'not a sha256');
    const url = target(server, hash);
    let res = await send(url, { method: 'GET', redirect: 'error' });
    if (res.status === 401) res = await send(url, { method: 'GET', redirect: 'error', headers: { Authorization: await authHeader('get', hash) } });
    if (!res.ok) throw refused(res, `get from ${hostOf(url)}`);
    const rawLen = res.headers?.get?.('content-length');
    const declaredLen = rawLen !== null && rawLen !== undefined && rawLen !== '' ? Number(rawLen) : NaN;
    if (Number.isFinite(declaredLen) && declaredLen > BLOSSOM_MAX_BYTES) {
      await res.body?.cancel?.().catch(() => {});
      throw new BlossomError('too-large', 'blob over 16 MiB');
    }
    /** @type {Uint8Array} */
    let bytes;
    if (res.body && typeof res.body.getReader === 'function') {
      const reader = res.body.getReader();
      /** @type {Uint8Array[]} */
      const chunks = [];
      let total = 0;
      while (true) {
        const { done, value } = await reader.read();
        if (done) break;
        if (!value) continue;
        const chunk = value instanceof Uint8Array ? value : new Uint8Array(value);
        total += chunk.byteLength;
        if (total > BLOSSOM_MAX_BYTES) {
          await reader.cancel().catch(() => {});
          throw new BlossomError('too-large', 'blob over 16 MiB');
        }
        chunks.push(chunk);
      }
      bytes = new Uint8Array(total);
      let offset = 0;
      for (const c of chunks) { bytes.set(c, offset); offset += c.byteLength; }
    } else {
      bytes = new Uint8Array(await res.arrayBuffer());
      if (bytes.byteLength > BLOSSOM_MAX_BYTES) throw new BlossomError('too-large', 'blob over 16 MiB');
    }
    if (sha256Hex(bytes) !== hash) throw new BlossomError('mismatch', `${hostOf(url)} sent a different blob`);
    return bytes;
  }

  /** @param {string} server @param {string} hash */
  async function has(server, hash) {
    if (!HEX64.test(hash)) return false;
    const res = await send(target(server, hash), { method: 'HEAD', redirect: 'error' });
    return res.ok;
  }

  /** @param {string} server @param {string} hash @returns {Promise<boolean>} true once gone */
  async function remove(server, hash) {
    if (!HEX64.test(hash)) throw new BlossomError('mismatch', 'not a sha256');
    const url = target(server, hash);
    const res = await send(url, { method: 'DELETE', redirect: 'error', headers: { Authorization: await authHeader('delete', hash) } });
    if (res.ok || res.status === 404) return true;
    throw refused(res, `delete on ${hostOf(url)}`);
  }

  /** @param {string} url @param {RequestInit} init */
  async function send(url, init) {
    try {
      return await fetchImpl(url, init);
    } catch (err) {
      throw new BlossomError('network', `${hostOf(url)}: ${err instanceof Error ? err.message.slice(0, 120) : 'network error'}`);
    }
  }

  return { upload, get, has, remove };
}
