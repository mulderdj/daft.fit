// @ts-check
//
// Encrypted backup of one rider (docs/superpowers/spec-encrypted-backup.md).
//
//   setPassphrase(p)        makes the ncryptsec kept for backups (the passphrase itself is never kept)
//   hasPassphrase()         whether backups can be written without asking
//   createBackup()          -> {bytes, name}: a .daftbackup of the current rider
//   restoreBackup(bytes, p) replaces the current rider's data and key with the backup's;
//                           onBeforeRestore({bytes, name}) gets a copy of what was there first
//
// Folders, the schedule and the UI come in later batches; this module only
// turns a rider into bytes and back.
//
import { writeBackupFile, openBackupFile, readBackupHeader, makeNcryptsec, makeNcryptsecAsync, backupFileName, BackupError } from './backup-file.js';
import { collectRider, applyRider, riderHasData } from './rider-data.js';

const NCRYPTSEC_KEY = 'daftfit:backup:ncryptsec.v1';

/**
 * @param {{
 *   identity: {ensureIdentity(): {secretKey: Uint8Array, pubkey: string}, setSecretKey(sk: Uint8Array): any},
 *   riders: {current(): {id: string, name: string, avatar?: string}, key(k: string): string, rename(id: string, name: string): void, setAvatar(id: string, avatar: string | null): void},
 *   local: Storage,
 *   durable: {getItem(k: string): string | null, setItem(k: string, v: string): void, removeItem(k: string): void},
 *   idb: import('./rider-data.js').RiderDeps['idb'],
 *   vault?: import('./rider-data.js').RiderDeps['vault'],
 *   app?: string,
 *   now?: () => Date,
 *   maxLogN?: number | (() => number),
 * }} deps
 */
function createBackups({identity, riders, local, durable, idb, vault, app = '', now = () => new Date(), maxLogN = undefined}) {
    const riderDeps = () => ({local, durable, idb, vault, riderId: riders.current().id});

    function stored() {
        try {
            const rec = JSON.parse(durable.getItem(riders.key(NCRYPTSEC_KEY)) ?? 'null');
            return rec && typeof rec.ncryptsec === 'string' && typeof rec.pubkey === 'string' ? rec : null;
        } catch(_) { return null; }
    }

    /** the stored ncryptsec, if it is for the rider's current key */
    function ncryptsecNow() {
        const rec = stored();
        return rec && rec.pubkey === identity.ensureIdentity().pubkey ? rec.ncryptsec : null;
    }

    /** @param {string} passphrase */
    function setPassphrase(passphrase) {
        const id = identity.ensureIdentity();
        const ncryptsec = makeNcryptsec(id.secretKey, passphrase);
        durable.setItem(riders.key(NCRYPTSEC_KEY), JSON.stringify({ncryptsec, pubkey: id.pubkey}));
    }

    /** @param {string} passphrase */
    async function setPassphraseAsync(passphrase) {
        const id = identity.ensureIdentity();
        const ncryptsec = await makeNcryptsecAsync(id.secretKey, passphrase);
        durable.setItem(riders.key(NCRYPTSEC_KEY), JSON.stringify({ncryptsec, pubkey: id.pubkey}));
    }

    /** The name and photo, kept in this device's list of athletes. Older backups have only the name, in the header. @param {any} opened */
    function applyProfile({header, payload}) {
        const {id} = riders.current();
        const name = payload.rider?.name ?? header.rider?.name;
        if(typeof name === 'string' && name) riders.rename(id, name);
        if(!payload.rider) return;
        try { riders.setAvatar(id, payload.rider.avatar ?? null); } catch(_) { /* a photo this app can't use: the rest is restored */ }
    }

    async function createBackup({suffix = ''} = {}) {
        const ncryptsec = ncryptsecNow();
        if(!ncryptsec) throw new BackupError('weak-passphrase', 'Set a backup passphrase first.');
        const id = identity.ensureIdentity();
        const rider = riders.current();
        const at = now();
        const payload = {...await collectRider(riderDeps()), rider: {name: rider.name, avatar: rider.avatar ?? null}};
        const {bytes} = await writeBackupFile({secretKey: id.secretKey, pubkey: id.pubkey, ncryptsec, payload, riderName: rider.name, app, now: at});
        return {bytes, name: backupFileName(rider.name, id.pubkey, at, suffix)};
    }

    /**
     * @param {Uint8Array} bytes @param {string} passphrase
     * @param {{onBeforeRestore?: (file: {bytes: Uint8Array, name: string}) => Promise<void>, forceOverwrite?: boolean}} [opts]
     */
    async function restoreBackup(bytes, passphrase, {onBeforeRestore, forceOverwrite = false} = {}) {
        const opened = await openBackupFile(bytes, passphrase, { maxLogN });   // throws before anything changes
        const hasData = await riderHasData(riderDeps());
        let beforeRestore = null;
        if(hasData) {
            if(onBeforeRestore && ncryptsecNow()) {
                const file = await createBackup({suffix: 'before-restore'});
                await onBeforeRestore(file);
                beforeRestore = file.name;
            } else if(!forceOverwrite) {
                throw new BackupError('unbacked-data', 'This athlete already has data on this device that cannot be backed up automatically before restoring.');
            }
        }
        /** @type {Uint8Array | null} */
        let prevSecretKey = null;
        try { prevSecretKey = identity.ensureIdentity().secretKey; } catch(_) {}
        const ncryptsecStorageKey = riders.key(NCRYPTSEC_KEY);
        const prevNcryptsecRaw = durable.getItem(ncryptsecStorageKey);

        await identity.setSecretKey(opened.secretKey);
        let result;
        try {
            durable.setItem(ncryptsecStorageKey, JSON.stringify({ncryptsec: opened.ncryptsec, pubkey: opened.pubkey}));
            result = await applyRider(opened.payload, riderDeps());
        } catch(err) {
            try {
                if(prevNcryptsecRaw === null) durable.removeItem(ncryptsecStorageKey);
                else durable.setItem(ncryptsecStorageKey, prevNcryptsecRaw);
            } catch(_) {}
            if(prevSecretKey) {
                try { await identity.setSecretKey(prevSecretKey); } catch(_) {}
            }
            throw err;
        }
        applyProfile(opened);
        return {...result, pubkey: opened.pubkey, createdAt: opened.header.createdAt, beforeRestore};
    }

    return {
        setPassphrase,
        setPassphraseAsync,
        hasPassphrase: () => Boolean(ncryptsecNow()),
        hasData: () => riderHasData(riderDeps()),
        createBackup,
        restoreBackup,
        readHeader: readBackupHeader,
    };
}

export { createBackups, NCRYPTSEC_KEY };
