// @ts-check
//
// The app's backup service: createBackups() wired to the rider's identity,
// storage, database and connector vault; the platform's backup folder; the
// schedule, run a minute after start and after each saved ride.
//
import { createBackups } from './index.js';
import { createSchedule } from './schedule.js';
import { platformFolder, androidFolder } from './folders.js';
import { daftBackend } from '../daft-backend/index.js';
import { connectors } from '../connectors/index.js';
import { platform } from '../platform/index.js';
import { riders } from '../riders.js';
import { durable } from '../storage/durable.js';
import { idb } from '../storage/idb.js';
import { fileHandler } from '../file.js';
import { xf } from '../functions.js';
import { MAX_NIP49_LOG_N, MOBILE_MAX_NIP49_LOG_N } from '../daft-protocol/nip49.js';

const backups = createBackups({
    identity: daftBackend.identity,
    riders,
    local: globalThis.localStorage,
    durable,
    idb,
    vault: connectors.vault,
    app: typeof __DAFT_APP_VERSION__ === 'string' ? __DAFT_APP_VERSION__ : '0.0.0-dev',
    maxLogN: () => (platform.desktop ? MAX_NIP49_LOG_N : MOBILE_MAX_NIP49_LOG_N),
});

// the platform's folder, made on first use (the Android plugin is loaded only there)
/** @type {Promise<ReturnType<typeof platformFolder>> | null} */
let made = null;
const real = () => made ??= platform.android
    ? import('../platform/android/backup-folder.js').then(m => androidFolder(m.nativeBackupFolder))
    : Promise.resolve(platformFolder({desktop: /** @type {any} */ (globalThis).daftDesktop ?? null, win: globalThis, files: fileHandler}));

const folder = {
    get kind() {
        const g = /** @type {any} */ (globalThis);
        return platform.android ? 'android' : g.daftDesktop?.backup ? 'desktop' : typeof g.showDirectoryPicker === 'function' ? 'web' : 'download';
    },
    label: async () => (await real()).label(),
    pick: async () => (await real()).pick(),
    /** @param {boolean} [ask] */
    ready: async (ask = false) => (await real()).ready(ask),
    /** @param {string} name @param {Uint8Array} bytes */
    write: async (name, bytes) => (await real()).write(name, bytes),
    list: async () => (await real()).list(),
    /** @param {string} name */
    remove: async (name) => (await real()).remove(name),
};

const schedule = createSchedule({
    backups,
    folder,
    store: durable,
    key: (k) => riders.key(k),
    pubkey: () => daftBackend.identity.ensureIdentity().pubkey,
});

let started = false;
function startBackupSchedule() {
    if(started) return;
    started = true;
    // a backup written on schedule: told with the sync notification (notify/sources.js)
    const run = () => schedule.runIfDue().then(file => { if(file) xf.dispatch('backup:written', {name: file.name}); });
    xf.sub('activity:restore', () => { setTimeout(run, 60_000); }, {once: true});
    xf.sub('activity:save:success', () => { run(); });
}

export { backups, folder, schedule, startBackupSchedule };
