// @ts-check
//
// What goes into a rider's backup, and how it comes back
// (docs/superpowers/spec-encrypted-backup.md, "Payload").
//
//   local        the rider's own localStorage keys, by name without the rider prefix
//   idb          every store in DEFAULT_STORES of the rider's database
//   connectors   Garmin / intervals.icu sign-ins, opened from the vault and sealed
//                again on restore with this device's sealer
//   rider        the name and photo (added and restored by index.js)
//
// Left out, because they belong to this device: the rider registry, the sealed
// identity record (the nsec travels as the file's ncryptsec), the device key,
// pairings and phone grants, BLE devices, the backup settings themselves.
//
import { DEFAULT_STORES } from '../storage/idb.js';

const PAYLOAD_VERSION = 1;
const CONNECTORS = /** @type {const} */ (['garmin', 'intervals']);

const DEVICE_ONLY = [
    /^auuki:riders$/,
    /^daftfit:nostr:identity\.v1(\..*)?$/,
    /\.(unopened|replaced)\.\d+$/,
    /^daftfit:connector:/,
    /^daftfit:backup:/,
    /^daftfit:device:/,
    /^daftfit:paired-phones/,
    /^daftfit:phone-/,
    /^daft:native-ble-devices$/,
];

/** @param {string} name a key without the rider prefix */
const deviceOnly = (name) => DEVICE_ONLY.some(re => re.test(name));

/**
 * The rider's localStorage keys: Map of name (no prefix) -> full key.
 * The default rider's keys have no prefix; every other rider's start with rider:<id>:.
 * @param {{length: number, key(i: number): string | null}} local @param {string} riderId
 */
function riderKeys(local, riderId) {
    const prefix = riderId === 'default' ? null : `rider:${riderId}:`;
    /** @type {Map<string, string>} */
    const out = new Map();
    for(let i = 0; i < local.length; i++) {
        const k = local.key(i);
        if(k === null) continue;
        const name = prefix ? (k.startsWith(prefix) ? k.slice(prefix.length) : null) : (k.startsWith('rider:') ? null : k);
        if(name !== null && !deviceOnly(name)) out.set(name, k);
    }
    return out;
}

/**
 * @typedef {{
 *   local: Storage,
 *   durable: {setItem(k: string, v: string): void, removeItem(k: string): void},
 *   idb: {getAll(store: string): Promise<any[]>, clear(store: string): Promise<any>, put(store: string, v: any): Promise<any>},
 *   vault?: {getMeta(s: string): any, openCredentials(s: string): Promise<any>, saveCredentials(s: string, secrets: any, meta?: any): Promise<any>, wipeCredentials(s: string): void},
 *   riderId: string,
 *   stores?: readonly string[],
 * }} RiderDeps
 */

/** @param {RiderDeps} deps */
async function collectRider({local, idb, vault, riderId, stores = DEFAULT_STORES}) {
    /** @type {Record<string, string>} */
    const localOut = {};
    for(const [name, k] of riderKeys(local, riderId)) {
        const v = local.getItem(k);
        if(v !== null) localOut[name] = v;
    }
    /** @type {Record<string, any[]>} */
    const idbOut = {};
    for(const store of stores) {
        const rows = await idb.getAll(store);
        idbOut[store] = Array.isArray(rows) ? rows : [];
    }
    /** @type {Record<string, {meta: any, secrets: any}>} */
    const connectors = {};
    for(const service of CONNECTORS) {
        const info = vault?.getMeta(service);
        if(!info?.hasSecret) continue;
        // a sign-in that can't be opened yet (sealers not ready): fail rather than write a backup without it
        const secrets = await vault?.openCredentials(service).catch(() => null);
        if(!secrets) throw new Error(`The ${service} sign-in can't be read yet. Try again in a moment.`);
        const {hasSecret, sealerKind, ...meta} = info;
        connectors[service] = {meta, secrets};
    }
    return {v: PAYLOAD_VERSION, local: localOut, idb: idbOut, connectors};
}

/** Whether the rider has anything worth a before-restore copy. @param {RiderDeps} deps */
async function riderHasData({local, idb, riderId, stores = DEFAULT_STORES}) {
    for(const store of stores) if((await idb.getAll(store))?.length) return true;
    return riderKeys(local, riderId).size > 0;
}

/**
 * Replaces the rider's data with the payload's. Keys of other riders and of this
 * device are never touched. Connector sign-ins that can't be sealed here are
 * reported, not fatal.
 * @param {any} payload @param {RiderDeps} deps
 */
async function applyRider(payload, {local, durable, idb, vault, riderId, stores = DEFAULT_STORES}) {
    if(!payload || payload.v !== PAYLOAD_VERSION) throw new Error('This backup holds data in a form this app can\'t read.');
    const prefix = riderId === 'default' ? '' : `rider:${riderId}:`;
    for(const k of riderKeys(local, riderId).values()) durable.removeItem(k);
    let keys = 0;
    for(const [name, v] of Object.entries(payload.local ?? {})) {
        if(typeof v !== 'string' || deviceOnly(name) || name.startsWith('rider:')) continue;
        durable.setItem(prefix + name, v);
        keys += 1;
    }
    let records = 0;
    for(const store of stores) {
        await idb.clear(store);
        for(const row of payload.idb?.[store] ?? []) {
            await idb.put(store, row);
            records += 1;
        }
    }
    /** @type {string[]} */
    const connectorsRestored = [];
    /** @type {string[]} */
    const connectorsFailed = [];
    for(const service of CONNECTORS) {
        const c = payload.connectors?.[service];
        if(!vault) continue;
        if(!c?.secrets) { vault.wipeCredentials(service); continue; }
        try {
            await vault.saveCredentials(service, c.secrets, c.meta ?? {});
            connectorsRestored.push(service);
        } catch(_) {
            connectorsFailed.push(service);
        }
    }
    return {keys, records, connectorsRestored, connectorsFailed};
}

export { collectRider, applyRider, riderHasData, riderKeys, deviceOnly, PAYLOAD_VERSION };
