// @ts-check
//
// Backups on a schedule: "run when due" (docs/superpowers/spec-encrypted-backup.md,
// "Schedule"). On app start, after a ride is saved and in each background run
// (src/background/run.js: while the app is open, and on Android also while it is
// in the background or closed), runIfDue() writes a backup of the current rider
// to the folder when the last one is older than the period. Keeps the newest KEEP
// files of this rider; before-restore copies and other riders' files are never removed.
//
import { BACKUP_NAME } from './backup-file.js';

const KEEP = 7;
const DAY = 24 * 3600 * 1000;
const PERIODS = /** @type {const} */ ({off: 0, daily: DAY, weekly: 7 * DAY});
const SCHEDULE_KEY = 'daftfit:backup:schedule.v1';
const LAST_KEY = 'daftfit:backup:last.v1';

/** @typedef {keyof typeof PERIODS} Every */

/**
 * @param {{
 *   backups: {hasPassphrase(): boolean, createBackup(opts?: any): Promise<{bytes: Uint8Array, name: string}>},
 *   folder: {kind: string, ready(ask?: boolean): Promise<boolean>, write(name: string, bytes: Uint8Array): Promise<void>, list(): Promise<string[]>, remove(name: string): Promise<void>},
 *   store: {getItem(k: string): string | null, setItem(k: string, v: string): void},
 *   key: (k: string) => string,
 *   pubkey: () => string,
 *   now?: () => Date,
 * }} deps
 */
function createSchedule({backups, folder, store, key, pubkey, now = () => new Date()}) {
    /** @param {string} k */
    const read = (k) => { try { return JSON.parse(store.getItem(key(k)) ?? 'null'); } catch(_) { return null; } };
    let running = null;

    /** @returns {Every} */
    function every() {
        const v = read(SCHEDULE_KEY)?.every;
        return v in PERIODS ? v : 'weekly';
    }

    /** @param {Every} v */
    function setEvery(v) {
        if(!(v in PERIODS)) throw new Error(`Unknown schedule: ${v}`);
        store.setItem(key(SCHEDULE_KEY), JSON.stringify({every: v}));
    }

    /** @returns {{at: string, okAt?: string, name?: string, size?: number, error?: string} | null} */
    const last = () => read(LAST_KEY);

    /** Due by the clock; whether it can run is runIfDue's question. */
    function due() {
        const period = PERIODS[every()];
        if(!period || !backups.hasPassphrase()) return false;
        const l = last();
        const okAt = l?.okAt ?? (l?.error ? null : l?.at);
        return !okAt || now().getTime() - new Date(okAt).getTime() >= period;
    }

    async function prune() {
        const mine = `-${pubkey().slice(0, 8)}-`;
        const names = (await folder.list())
            .filter(n => BACKUP_NAME.test(n) && n.includes(mine) && !n.includes('-before-restore'))
            .sort().reverse();   // the name ends in yyyy-mm-dd-HHmmss: newest first
        for(const n of names.slice(KEEP)) await folder.remove(n).catch(() => {});
    }

    /** Write a backup now. @param {{ask?: boolean}} [opts] ask: a click, the folder may ask for permission */
    async function backupNow({ask = false} = {}) {
        if(!await folder.ready(ask)) throw new Error('Choose a backup folder first.');
        const at = now().toISOString();
        try {
            const file = await backups.createBackup();
            await folder.write(file.name, file.bytes);
            store.setItem(key(LAST_KEY), JSON.stringify({at, okAt: at, name: file.name, size: file.bytes.length}));
            await prune();
            return file;
        } catch(err) {
            store.setItem(key(LAST_KEY), JSON.stringify({...(last() ?? {}), at, error: err instanceof Error ? err.message : String(err)}));
            throw err;
        }
    }

    /** On start and after a ride: back up if due and the folder is there. Never throws. */
    async function runIfDue() {
        if(running) return running;
        running = (async () => {
            try {
                if(folder.kind === 'download' || !due() || !await folder.ready(false)) return null;
                return await backupNow();
            } catch(err) {
                console.warn(':backup :scheduled', err instanceof Error ? err.message : err);
                return null;
            } finally {
                running = null;
            }
        })();
        return running;
    }

    return {every, setEvery, last, due, backupNow, runIfDue, prune};
}

export { createSchedule, KEEP, PERIODS, SCHEDULE_KEY, LAST_KEY };
