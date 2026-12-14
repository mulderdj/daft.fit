// @ts-check
//
// Outbox for shared events (Phase 9): a signed event waits here until every
// relay the rider listed has accepted it, so sharing works offline and picks
// up when a relay answers again.
//
// Holds signed events only, never a key: assertNoSecrets guards every save.
// An event a relay refused for good (blocked, invalid, duplicate) is not
// retried there. After MAX_TRIES the entry stays, marked failed, for the
// screen to show; the rider can drop it.
//

import { assertNoSecrets } from '../daft-protocol/device-sync.js';
import { verifyEvent } from 'nostr-tools/pure';
import { withTabLock } from '../storage/tab-lock.js';

/** @typedef {import('nostr-tools/pure').Event} NostrEvent */
/** @typedef {{event: NostrEvent, addedAt: number, tries: number, nextAt: number, done: string[], gaveUp: string[], lastError: string}} OutboxEntry */

const OUTBOX_KEY = 'daftfit:share:outbox.v1';
const MAX_ENTRIES = 500;
const MAX_TRIES = 8;
const BACKOFF_MS = [0, 30_000, 120_000, 600_000, 1_800_000, 3_600_000, 6 * 3_600_000, 24 * 3_600_000];
// relay answers that won't change by trying again (NIP-01 OK prefixes, our own block)
const FINAL = /^(blocked|invalid|pow|restricted|duplicate)/i;
// a relay asking to slow down: it rests a while, longer each time it asks again
const SLOW = /^rate-limited|^banned|too many|slow down/i;
const BANNED = /^banned/i;
// a relay that can't be reached: not tried again for the rest of this flush
const DOWN = /connection failed|closed by us|timed? ?out|websocket|connect/i;
const COOLDOWN_KEY = 'daftfit:share:relay-cooldown.v1';
const SLOW_MS = 60_000, BANNED_MS = 30 * 60_000, REST_MAX_MS = 6 * 3_600_000;
/** events sent per flush, with a gap between them, so a long queue doesn't trip a relay's rate limit */
const PER_FLUSH = 10;
const GAP_MS = 400;

/**
 * @param {{getItem: (k: string) => string | null, setItem: (k: string, v: string) => void}} storage
 * @param {{now?: () => number, lockName?: string, gapMs?: number}} [options]
 */
export function createShareOutbox(storage, { now = Date.now, lockName = 'daft:outbox', gapMs = GAP_MS } = {}) {
  /** @type {Promise<{sent: number, waiting: number, failed: number}> | null} */
  let flushing = null;

  /** @returns {OutboxEntry[]} */
  function list() {
    try {
      const v = JSON.parse(storage.getItem(OUTBOX_KEY) ?? '[]');
      return Array.isArray(v) ? v.filter((e) => e && e.event && typeof e.event.id === 'string') : [];
    } catch { return []; }
  }

  /** @param {OutboxEntry[]} entries */
  function save(entries) {
    assertNoSecrets(entries);
    storage.setItem(OUTBOX_KEY, JSON.stringify(entries));
  }

  /** @returns {Record<string, {until: number, strikes: number}>} relays resting after asking to slow down */
  function cooldowns() {
    try {
      const v = JSON.parse(storage.getItem(COOLDOWN_KEY) ?? '{}');
      return v && typeof v === 'object' && !Array.isArray(v) ? v : {};
    } catch { return {}; }
  }

  /** @param {string} url @param {string} reason */
  function rest(url, reason) {
    const all = cooldowns();
    const strikes = (all[url]?.strikes ?? 0) + 1;
    const ms = Math.min(REST_MAX_MS, (BANNED.test(reason) ? BANNED_MS : SLOW_MS) * 2 ** (strikes - 1));
    all[url] = { until: now() + ms, strikes };
    storage.setItem(COOLDOWN_KEY, JSON.stringify(all));
  }

  /** @param {string} url */
  function rested(url) {
    const all = cooldowns();
    if (!all[url]) return;
    delete all[url];
    storage.setItem(COOLDOWN_KEY, JSON.stringify(all));
  }

  /**
   * When the next flush has something to do: an entry's retry, a relay's
   * rest ending, or soon when this one stopped at PER_FLUSH. Null: nothing waits.
   * @param {string[]} relays
   */
  function nextDue(relays) {
    const waiting = list().filter((e) => e.tries < MAX_TRIES);
    if (!waiting.length) return null;
    const rests = cooldowns();
    const t = now();
    let at = Infinity;
    for (const e of waiting) {
      const open = relays.filter((r) => !e.done.includes(r) && !e.gaveUp.includes(r));
      const free = Math.min(...open.map((r) => Math.max(t, rests[r]?.until ?? 0)));
      at = Math.min(at, Math.max(e.nextAt, free));
    }
    return Number.isFinite(at) ? at : null;
  }

  /** @param {NostrEvent} event */
  function add(event) {
    if (!verifyEvent(event)) throw new Error('Outbox takes signed events only');
    const entries = list();
    if (entries.some((e) => e.event.id === event.id)) return;
    if (entries.length >= MAX_ENTRIES) throw new Error('Outbox is full: connect to a relay first');
    entries.push({ event, addedAt: now(), tries: 0, nextAt: 0, done: [], gaveUp: [], lastError: '' });
    save(entries);
  }

  /** @param {string} eventId */
  function drop(eventId) {
    save(list().filter((e) => e.event.id !== eventId));
  }

  /**
   * Sends what is due to the relays that haven't taken it yet. An entry
   * leaves the outbox once each relay has taken it or refused it for good.
   * @param {{publish: (urls: string[], event: NostrEvent) => Promise<{url: string, ok: boolean, reason: string}[]>}} client
   * @param {string[]} relays
   * @returns {Promise<{sent: number, waiting: number, failed: number}>}
   */
  function flush(client, relays) {
    if (flushing) return flushing;
    flushing = withTabLock(lockName, async () => {
      let sent = 0, tried = 0;
      /** relays resting, or down for this flush */
      const skip = new Set(Object.entries(cooldowns()).filter(([, c]) => c.until > now()).map(([u]) => u));
      for (const entry of list()) {
        const t = now();
        if (entry.nextAt > t || entry.tries >= MAX_TRIES) continue;
        const todo = relays.filter((r) => !entry.done.includes(r) && !entry.gaveUp.includes(r) && !skip.has(r));
        if (todo.length === 0) continue;
        if (tried >= PER_FLUSH) break;
        if (tried > 0 && gapMs > 0) await new Promise((r) => setTimeout(r, gapMs));
        tried += 1;
        const results = await client.publish(todo, entry.event);
        // read again: another flush or a drop may have run meanwhile
        const entries = list();
        const cur = entries.find((e) => e.event.id === entry.event.id);
        if (!cur) continue;
        for (const r of results) {
          if (r.ok || /^duplicate/i.test(r.reason)) {
            if (!cur.done.includes(r.url)) cur.done.push(r.url);
            if (r.ok) rested(r.url);
          } else if (SLOW.test(r.reason)) {
            // the relay's limit, not this event's fault: no try counted, and it rests
            rest(r.url, r.reason);
            skip.add(r.url);
            cur.lastError = r.reason;
          } else if (FINAL.test(r.reason)) {
            if (!cur.gaveUp.includes(r.url)) cur.gaveUp.push(r.url);
          } else {
            if (DOWN.test(r.reason)) skip.add(r.url);
            cur.lastError = r.reason;
          }
        }
        if (!results.every((r) => SLOW.test(r.reason))) cur.tries += 1;
        cur.nextAt = t + BACKOFF_MS[Math.min(cur.tries, BACKOFF_MS.length - 1)];
        if (relays.every((r) => cur.done.includes(r) || cur.gaveUp.includes(r))) {
          if (cur.done.length > 0) {
            entries.splice(entries.indexOf(cur), 1);
            sent += 1;
          } else {
            cur.tries = MAX_TRIES;
            cur.lastError = results.find((r) => !r.ok)?.reason || 'refused by every relay';
          }
        }
        save(entries);
      }
      const left = list();
      return { sent, waiting: left.filter((e) => e.tries < MAX_TRIES).length, failed: left.filter((e) => e.tries >= MAX_TRIES).length };
    }).finally(() => { flushing = null; });
    return flushing;
  }

  return { add, drop, flush, list, nextDue };
}
