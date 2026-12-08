// @ts-check
//
// The app's backup service: createBackups() wired to the rider's identity,
// storage, database and connector vault. Last-backup info is kept per rider
// under daftfit:backup:last.v1 (device-only, never inside a backup).
//
import { createBackups } from './index.js';
import { daftBackend } from '../daft-backend/index.js';
import { connectors } from '../connectors/index.js';
import { riders } from '../riders.js';
import { durable } from '../storage/durable.js';
import { idb } from '../storage/idb.js';

const LAST_KEY = 'daftfit:backup:last.v1';

const backups = createBackups({
    identity: daftBackend.identity,
    riders,
    local: globalThis.localStorage,
    durable,
    idb,
    vault: connectors.vault,
    app: '0.1.0',
});

/** @returns {{at: string, name: string, size: number} | null} */
function lastBackup() {
    try { return JSON.parse(durable.getItem(riders.key(LAST_KEY)) ?? 'null'); } catch(_) { return null; }
}

/** @param {{name: string, bytes: Uint8Array}} file */
function noteBackup(file) {
    durable.setItem(riders.key(LAST_KEY), JSON.stringify({at: new Date().toISOString(), name: file.name, size: file.bytes.length}));
}

export { backups, lastBackup, noteBackup };
