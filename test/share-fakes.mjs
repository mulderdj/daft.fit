// In-process stand-ins for a Nostr relay (NIP-01, NIP-42) and a Blossom
// server (BUD-01/02), for the Phase 9 sharing tests. Everything they receive
// is kept in `wire` so tests can check that no secret ever left the app.

import { verifyEvent } from 'nostr-tools/pure';
import { matchFilters } from 'nostr-tools/filter';
import { sha256 } from '@noble/hashes/sha2.js';
import { bytesToHex } from '@noble/hashes/utils.js';

/**
 * @param {{authRequired?: boolean, down?: Set<string>, refuse?: (event: any) => string | null}} [options]
 *   down: relay URLs that fail to connect; refuse: a reason to refuse an event, or null
 */
export function createFakeRelays({ authRequired = false, down = new Set(), refuse = () => null } = {}) {
  /** @type {Map<string, any[]>} url -> stored events */
  const stored = new Map();
  const wire = [];
  const connected = [];
  const authed = new Map();

  class FakeWebSocket {
    static CONNECTING = 0;
    static OPEN = 1;
    static CLOSING = 2;
    static CLOSED = 3;
    constructor(url) {
      this.url = String(url).replace(/\/+$/, '');   // nostr-tools adds a trailing slash
      this.readyState = 0;
      this.challenge = `challenge-${Math.random().toString(36).slice(2)}`;
      connected.push(this.url);
      setTimeout(() => {
        if (down.has(this.url)) { this.readyState = 3; this.onerror?.({}); this.onclose?.({ code: 1006 }); return; }
        this.readyState = 1;
        this.onopen?.({});
        this.reply(['AUTH', this.challenge]);
      }, 1);
    }
    reply(msg) { setTimeout(() => this.onmessage?.({ data: JSON.stringify(msg) }), 1); }
    send(text) {
      wire.push(text);
      const msg = JSON.parse(text);
      const events = stored.get(this.url) ?? [];
      stored.set(this.url, events);
      if (msg[0] === 'AUTH') {
        const ev = msg[1];
        const ok = verifyEvent(ev) && ev.kind === 22242
          && ev.tags.some((t) => t[0] === 'challenge' && t[1] === this.challenge)
          && ev.tags.some((t) => t[0] === 'relay');
        if (ok) authed.set(this.url, ev.pubkey);
        this.reply(['OK', ev.id, ok, ok ? '' : 'invalid: bad auth']);
      } else if (msg[0] === 'EVENT') {
        const ev = msg[1];
        if (!verifyEvent(ev)) return this.reply(['OK', ev.id, false, 'invalid: bad signature']);
        if (authRequired && authed.get(this.url) !== ev.pubkey) return this.reply(['OK', ev.id, false, 'auth-required: sign in first']);
        const why = refuse(ev);
        if (why) return this.reply(['OK', ev.id, false, why]);
        if (events.some((e) => e.id === ev.id)) return this.reply(['OK', ev.id, true, 'duplicate: have it']);
        events.push(ev);
        this.reply(['OK', ev.id, true, '']);
      } else if (msg[0] === 'REQ') {
        const [, id, ...filters] = msg;
        for (const ev of events) if (matchFilters(filters, ev)) this.reply(['EVENT', id, ev]);
        this.reply(['EOSE', id]);
      }
    }
    close() { this.readyState = 3; setTimeout(() => this.onclose?.({ code: 1000 }), 1); }
  }

  return { WebSocketImpl: FakeWebSocket, stored, wire, connected, authed };
}

/** @param {{lie?: boolean}} [options] lie: serve different bytes than asked for */
export function createFakeBlossom({ lie = false } = {}) {
  const blobs = new Map();
  const wire = [];
  const hex = (b) => bytesToHex(sha256(b));

  function checkAuth(headers, verb, hash) {
    const h = headers?.Authorization ?? headers?.authorization;
    if (!h?.startsWith('Nostr ')) return false;
    const ev = JSON.parse(Buffer.from(h.slice(6), 'base64').toString('utf8'));
    const tag = (n) => ev.tags.find((t) => t[0] === n)?.[1];
    return verifyEvent(ev) && ev.kind === 24242 && tag('t') === verb && tag('x') === hash
      && Number(tag('expiration')) > Date.now() / 1000;
  }

  /** @type {typeof fetch} */
  async function fetchImpl(url, init = {}) {
    wire.push({ url: String(url), method: init.method, redirect: init.redirect, headers: { ...(init.headers ?? {}) } });
    const u = new URL(url);
    const path = u.pathname.replace(/^\//, '');
    const res = (status, body = null, extra = {}) => new Response(body, { status, headers: extra });
    if (init.method === 'PUT' && path === 'upload') {
      const bytes = new Uint8Array(await new Response(init.body).arrayBuffer());
      const hash = hex(bytes);
      if (!checkAuth(init.headers, 'upload', hash)) return res(401, null, { 'X-Reason': 'auth' });
      blobs.set(hash, bytes);
      return new Response(JSON.stringify({ url: `${u.origin}/${hash}`, sha256: hash, size: bytes.byteLength }), { status: 200 });
    }
    if (init.method === 'DELETE') {
      if (!checkAuth(init.headers, 'delete', path)) return res(401);
      blobs.delete(path);
      return res(200);
    }
    const blob = blobs.get(path);
    if (!blob) return res(404);
    if (init.method === 'HEAD') return res(200);
    return res(200, lie ? new Uint8Array([...blob, 0]) : blob);
  }

  return { fetchImpl, blobs, wire };
}

export function memoryStorage() {
  const map = new Map();
  return {
    map,
    getItem: (k) => (map.has(k) ? map.get(k) : null),
    setItem: (k, v) => map.set(k, String(v)),
    removeItem: (k) => map.delete(k),
  };
}
