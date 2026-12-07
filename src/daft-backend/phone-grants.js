// @ts-check
//
// The computers the rider allowed, kept on the phone (Phase 7): who may do
// what, who lost access, and a short log of what the gate decided.
//
// Read from storage every time, so a change counts for the next message. A
// record that can't be read allows nothing. Revoked grants stay as a record
// and can't be turned on again: pairing again makes a new one. No secrets:
// assertNoSecrets guards every save.
//

import { normalizeScopes } from '../daft-protocol/pairing-v2.js';
import { assertNoSecrets } from '../daft-protocol/device-sync.js';

const GRANTS_KEY = 'daftfit:phone-grants.v1';
const GRANTS_LOG_KEY = 'daftfit:phone-grants-log.v1';
const LOG_MAX = 200;
const TELL_MS = 30 * 86_400_000;
const HEX32 = /^[0-9a-f]{32}$/;
const HEX64 = /^[0-9a-f]{64}$/;

/** @typedef {import('../daft-protocol/pairing-v2').DeviceGrant & {lastSeenAt?: number, lastSyncAt?: number, toldAt?: number}} StoredGrant */
/** @typedef {{at: number, grant: string, name: string, action: string, collection: string, op: string, code: string, count: number}} LogEntry */

/**
 * @param {{getItem: (k: string) => string | null, setItem: (k: string, v: string) => void}} storage
 * @param {{now?: () => number}} [options]
 */
function createPhoneGrantStore(storage, { now = Date.now } = {}) {
  /** revoked in this run: counts even if storage refuses the write @type {Map<string, number>} */
  const revokedNow = new Map();

  /** @param {string} key @returns {any[]} */
  const list = (key) => {
    try {
      const v = JSON.parse(storage.getItem(key) ?? '[]');
      return Array.isArray(v) ? v : [];
    } catch { return []; }
  };
  /** @returns {StoredGrant[]} */
  const all = () => list(GRANTS_KEY)
    .filter((g) => HEX32.test(g?.id ?? '') && HEX64.test(g?.device ?? '') && HEX64.test(g?.rider ?? ''))
    .map((g) => ({ ...g, scopes: normalizeScopes(g.scopes), revokedAt: g.revokedAt || revokedNow.get(g.id) || null }));
  /** @param {StoredGrant[]} grants */
  const write = (grants) => {
    assertNoSecrets(grants);
    storage.setItem(GRANTS_KEY, JSON.stringify(grants));
  };
  /** changes an active grant; null if there is none @param {string} id @param {Partial<StoredGrant>} patch */
  const change = (id, patch) => {
    const grants = all();
    const i = grants.findIndex((g) => g.id === id && !g.revokedAt);
    if (i < 0) return null;
    grants[i] = { ...grants[i], ...patch };
    write(grants);
    return grants[i];
  };

  return Object.freeze({
    /** newest first, the revoked ones too @param {string | null} rider */
    list: (rider) => all().filter((g) => g.rider === rider).sort((a, b) => b.issuedAt - a.issuedAt),
    /** also a revoked one @param {string} id */
    get: (id) => all().find((g) => g.id === id) ?? null,
    /** only one that still counts @param {string} id */
    active: (id) => all().find((g) => g.id === id && !g.revokedAt) ?? null,
    /** @param {string | null} rider */
    hasActive: (rider) => all().some((g) => g.rider === rider && !g.revokedAt),
    /** a computer that lost its access and hasn't heard so yet: only then it removes its copy @param {string | null} rider */
    hasUntold: (rider) => all().some((g) => g.rider === rider && g.revokedAt && !g.toldAt && now() - g.revokedAt < TELL_MS),
    /** it came back and was refused @param {string} id */
    told(id) {
      const grants = all();
      const g = grants.find((v) => v.id === id && v.revokedAt && !v.toldAt);
      if (!g) return;
      g.toldAt = now();
      write(grants);
    },

    /** a computer the rider just allowed; its earlier pairing ends here @param {import('../daft-protocol/pairing-v2').DeviceGrant} grant */
    add(grant) {
      const at = now();
      const rest = all().map((g) => (g.device === grant.device && g.rider === grant.rider && !g.revokedAt ? { ...g, revokedAt: at, toldAt: at } : g));
      write([...rest, { ...grant, scopes: normalizeScopes(grant.scopes), revokedAt: null, lastSeenAt: at }]);
    },
    /** @param {string} id @param {unknown} scopes */
    setScopes: (id, scopes) => change(id, { scopes: normalizeScopes(scopes) }),
    /** @param {string} id @param {{lastSeenAt?: number, lastSyncAt?: number}} times */
    touch: (id, times) => change(id, times),
    /** @param {string} id */
    revoke(id) {
      const at = now();
      if (!revokedNow.has(id)) revokedNow.set(id, at);
      write(all());
    },

    /** @param {{grant: string, name: string, action: string, collection?: string, op?: string, code: string}} e */
    log({ grant, name, action, collection = '', op = '', code }) {
      const entries = /** @type {LogEntry[]} */ (list(GRANTS_LOG_KEY));
      const last = entries.at(-1);
      // the same again and again is one line with a count, so it can't push the rest out
      if (last && last.grant === grant && last.action === action && last.collection === collection && last.op === op && last.code === code) {
        last.count = (last.count ?? 1) + 1;
        last.at = now();
      } else {
        entries.push({ at: now(), grant, name, action, collection, op, code, count: 1 });
      }
      try { storage.setItem(GRANTS_LOG_KEY, JSON.stringify(entries.slice(-LOG_MAX))); } catch { /* full: the log is not worth failing for */ }
    },
    /** newest first @returns {LogEntry[]} */
    entries: () => list(GRANTS_LOG_KEY).reverse(),
  });
}

export { createPhoneGrantStore, GRANTS_KEY, GRANTS_LOG_KEY };
