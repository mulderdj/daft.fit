// @ts-check
//
// Sealed credential vault for client-side connectors (Garmin Personal API,
// intervals.icu). Secrets (apiKey, bearer token) are encrypted via a platform
// Sealer BEFORE any write hits key-value storage, so plaintext credentials
// never touch localStorage or logs.
//

import { webCryptoSealer } from '../storage/key-vault.js';

const VAULT_VERSION = 1;
const SECRET_FIELDS = ['apiKey', 'token', 'accessToken', 'bearerToken', 'secret'];

class ConnectorVaultError extends Error {
    /**
     * @param {string} code
     * @param {string} message
     */
    constructor(code, message) {
        super(message);
        this.name = 'ConnectorVaultError';
        this.code = code;
    }
}

/**
 * @param {string | null | undefined} raw
 */
function parseJson(raw) {
    try {
        return raw ? JSON.parse(raw) : null;
    } catch {
        return null;
    }
}

/**
 * Guards persisted envelopes so secret values can never be written in the clear.
 * @param {unknown} envelope
 * @param {Record<string, unknown>} [secrets]
 */
function assertNoPlaintextSecrets(envelope, secrets = {}) {
    const serialized = JSON.stringify(envelope ?? null);
    for (const field of SECRET_FIELDS) {
        if (envelope && typeof envelope === 'object' && field in /** @type {any} */ (envelope)) {
            throw new ConnectorVaultError('plaintext-secret', `Refusing to store plaintext field: ${field}`);
        }
        const meta = /** @type {any} */ (envelope)?.meta;
        if (meta && typeof meta === 'object' && field in meta) {
            throw new ConnectorVaultError('plaintext-secret', `Refusing to store plaintext metadata field: ${field}`);
        }
    }
    for (const val of Object.values(secrets)) {
        if (typeof val === 'string' && val.trim().length >= 8 && serialized.includes(val.trim())) {
            throw new ConnectorVaultError('plaintext-secret', 'Refusing to persist unsealed secret material');
        }
    }
}

/**
 * @typedef {import('../storage/key-vault.js').Sealer} Sealer
 * @typedef {{ getItem: (k: string) => string | null, setItem: (k: string, v: string) => void, removeItem: (k: string) => void }} KeyValue
 */

/**
 * @param {{
 *   storage: KeyValue,
 *   sealers?: Sealer[],
 *   riderKey?: (k: string) => string,
 * }} options
 */
function createConnectorVault({ storage, sealers = [], riderKey = (k) => k }) {
    /** @type {Sealer[]} */
    let activeSealers = sealers.slice();
    /** @type {Map<string, Record<string, any>>} */
    const openedSecrets = new Map();

    function ensureDefaultSealers() {
        if (activeSealers.length === 0 && globalThis.crypto?.subtle && globalThis.indexedDB) {
            activeSealers = [webCryptoSealer()];
        }
        return activeSealers;
    }

    /** @param {string} service */
    function slot(service) {
        return riderKey(`daftfit:connector:${service}.v1`);
    }

    /** @param {string} kind */
    function sealerByKind(kind) {
        return ensureDefaultSealers().find((s) => s.kind === kind) ?? null;
    }

    /**
     * Reads public metadata without requiring unsealing.
     * @param {'garmin' | 'intervals'} service
     * @returns {Record<string, any> | null}
     */
    function getMeta(service) {
        const key = slot(service);
        const env = parseJson(storage.getItem(key));
        if (!env || typeof env !== 'object') return null;
        return {
            ...(env.meta && typeof env.meta === 'object' ? env.meta : {}),
            hasSecret: Boolean(env.sealed?.data),
            sealerKind: env.sealed?.kind ?? null,
        };
    }

    /**
     * Updates public non-secret metadata while preserving any existing sealed blob.
     * @param {'garmin' | 'intervals'} service
     * @param {Record<string, any>} metaPatch
     */
    function updateMeta(service, metaPatch) {
        const key = slot(service);
        const existing = parseJson(storage.getItem(key));
        const nextMeta = {
            ...(existing?.meta && typeof existing.meta === 'object' ? existing.meta : {}),
            ...metaPatch,
        };
        for (const f of SECRET_FIELDS) delete nextMeta[f];
        const nextEnv = {
            v: VAULT_VERSION,
            service,
            meta: nextMeta,
            sealed: existing?.sealed ?? null,
        };
        assertNoPlaintextSecrets(nextEnv);
        storage.setItem(key, JSON.stringify(nextEnv));
        return getMeta(service);
    }

    /**
     * Seals and stores credentials + optional non-secret metadata.
     * @param {'garmin' | 'intervals'} service
     * @param {Record<string, any>} secrets
     * @param {Record<string, any>} [meta]
     * @param {{ ifKey?: string }} [options] ifKey: only while this API key is still the stored one
     *   (a renewed token must not bring back a key wiped or replaced meanwhile)
     */
    async function saveCredentials(service, secrets, meta = {}, { ifKey = undefined } = {}) {
        const primary = ensureDefaultSealers()[0];
        if (!primary) {
            throw new ConnectorVaultError('no-sealer', 'Secure credential storage is unavailable on this device.');
        }
        const key = slot(service);
        const plain = JSON.stringify(secrets);
        const cipher = await primary.seal(plain);
        const roundTrip = await primary.open(cipher);
        if (roundTrip !== plain) {
            throw new ConnectorVaultError('seal-verify-failed', 'Sealed credential verification failed.');
        }
        if (ifKey !== undefined && !holds(service, ifKey)) return getMeta(service);
        const existing = parseJson(storage.getItem(key));
        const cleanMeta = {
            ...(existing?.meta && typeof existing.meta === 'object' ? existing.meta : {}),
            ...meta,
        };
        for (const f of SECRET_FIELDS) delete cleanMeta[f];
        const envelope = {
            v: VAULT_VERSION,
            service,
            meta: cleanMeta,
            sealed: { kind: primary.kind, data: cipher },
        };
        assertNoPlaintextSecrets(envelope, secrets);
        storage.setItem(key, JSON.stringify(envelope));
        openedSecrets.set(key, { ...secrets });
        return getMeta(service);
    }

    /**
     * Whether this API key, opened before, is still the stored one.
     * @param {'garmin' | 'intervals'} service
     * @param {string} apiKey
     */
    function holds(service, apiKey) {
        return openedSecrets.get(slot(service))?.apiKey === apiKey;
    }

    /**
     * Opens sealed credentials into memory on demand.
     * @param {'garmin' | 'intervals'} service
     * @returns {Promise<Record<string, any> | null>}
     */
    async function openCredentials(service) {
        const key = slot(service);
        if (openedSecrets.has(key)) {
            return { ...openedSecrets.get(key) };
        }
        const env = parseJson(storage.getItem(key));
        if (!env?.sealed?.data || !env?.sealed?.kind) return null;
        const sealer = sealerByKind(env.sealed.kind);
        if (!sealer) {
            throw new ConnectorVaultError('locked', `No ${env.sealed.kind} sealer available to unlock ${service}.`);
        }
        const plain = await sealer.open(env.sealed.data);
        const parsed = parseJson(plain);
        if (!parsed || typeof parsed !== 'object') return null;
        openedSecrets.set(key, parsed);
        return { ...parsed };
    }

    /**
     * Wipes sealed credentials from storage and memory. If `keepMeta` is provided,
     * only non-secret status metadata (such as `revoked: true`) remains.
     * @param {'garmin' | 'intervals'} service
     * @param {{ keepMeta?: Record<string, any> | null }} [options]
     */
    function wipeCredentials(service, { keepMeta = null } = {}) {
        const key = slot(service);
        const mem = openedSecrets.get(key);
        if (mem && typeof mem === 'object') {
            for (const k of Object.keys(mem)) mem[k] = '';
        }
        openedSecrets.delete(key);
        if (keepMeta && typeof keepMeta === 'object') {
            const cleanMeta = { ...keepMeta };
            for (const f of SECRET_FIELDS) delete cleanMeta[f];
            const envelope = { v: VAULT_VERSION, service, meta: cleanMeta, sealed: null };
            assertNoPlaintextSecrets(envelope);
            storage.setItem(key, JSON.stringify(envelope));
        } else {
            storage.removeItem(key);
        }
    }

    return Object.freeze({
        getMeta,
        updateMeta,
        saveCredentials,
        openCredentials,
        holds,
        wipeCredentials,
        /** @param {Sealer[]} next */
        useSealers(next) { activeSealers = next.slice(); },
        clearMemoryCache() { openedSecrets.clear(); },
        get sealerKind() { return ensureDefaultSealers()[0]?.kind ?? 'none'; },
    });
}

export {
    ConnectorVaultError,
    assertNoPlaintextSecrets,
    createConnectorVault,
};
