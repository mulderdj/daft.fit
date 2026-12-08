/**
 * @jest-environment node
 */

import { derivePublicKey } from '../../src/daft-protocol/nostr.ts';
import { encryptSecretKey } from '../../src/daft-protocol/nip49.ts';

const generateSecretKey = () => globalThis.crypto.getRandomValues(new Uint8Array(32));
import {
    BACKUP_FORMAT,
    BACKUP_VERSION,
    encodeValue,
    decodeValue,
    createEncryptedBackup,
    inspectEncryptedBackup,
    restoreEncryptedBackup,
} from '../../src/storage/device-backup.js';

function createMemoryStorage(initial = {}) {
    const map = new Map(Object.entries(initial));
    return {
        get length() { return map.size; },
        key(i) { return [...map.keys()][i] ?? null; },
        getItem(k) { return map.has(k) ? map.get(k) : null; },
        setItem(k, v) { map.set(k, String(v)); },
        removeItem(k) { map.delete(k); },
        clear() { map.clear(); },
        snapshot() { return Object.fromEntries(map.entries()); },
    };
}

function createMemoryIdb(initial = {}) {
    const stores = new Map(Object.entries(initial).map(([k, v]) => [k, [...v]]));
    return {
        async getAll(name) { return [...(stores.get(name) ?? [])]; },
        async clear(name) { stores.set(name, []); },
        async put(name, item) {
            const list = stores.get(name) ?? [];
            const idx = list.findIndex(x => x.id === item.id);
            if(idx >= 0) list[idx] = item;
            else list.push(item);
            stores.set(name, list);
        },
        snapshot(name) { return stores.get(name) ?? []; },
    };
}

function createMemoryIdentity(secretKey = generateSecretKey()) {
    let sk = secretKey;
    return {
        ensureIdentity() { return {secretKey: sk, pubkey: derivePublicKey(sk)}; },
        setSecretKey(next) { sk = next; return {secretKey: sk, pubkey: derivePublicKey(sk)}; },
        getSecretKey() { return sk; },
    };
}

describe('encrypted device backup and recovery (ncryptsec + passphrase)', () => {
    test('encodeValue / decodeValue preserves Date, Uint8Array, ArrayBuffer, and Blob', async () => {
        const when = new Date('2026-12-08T12:00:00.000Z');
        const u8 = new Uint8Array([1, 2, 3, 250, 255]);
        const ab = new Uint8Array([9, 8, 7]).buffer;
        const blob = new Blob([new Uint8Array([42, 43])], {type: 'application/fit'});
        const encoded = await encodeValue({when, u8, ab, blob, nested: [{ok: true}]});
        const decoded = decodeValue(encoded);

        expect(decoded.when).toBeInstanceOf(Date);
        expect(decoded.when.toISOString()).toBe(when.toISOString());
        expect(decoded.u8).toBeInstanceOf(Uint8Array);
        expect([...decoded.u8]).toEqual([1, 2, 3, 250, 255]);
        expect(decoded.ab).toBeInstanceOf(ArrayBuffer);
        expect([...new Uint8Array(decoded.ab)]).toEqual([9, 8, 7]);
        expect(decoded.blob).toBeInstanceOf(Blob);
        expect(decoded.blob.type).toBe('application/fit');
        expect([...new Uint8Array(await decoded.blob.arrayBuffer())]).toEqual([42, 43]);
        expect(decoded.nested).toEqual([{ok: true}]);
    });

    test('round-trips localStorage, IndexedDB (with binary FIT), and rider identity via ncryptsec + passphrase', async () => {
        const srcIdentity = createMemoryIdentity();
        const srcStorage = createMemoryStorage({
            ftp: '285',
            palette: 'carbon',
            sources: JSON.stringify({theme: 'DARK', coachTone: 4}),
        });
        const fitBytes = new Uint8Array([14, 16, 150, 8, 0, 0, 0, 0, 46, 70, 73, 84]);
        const srcDb = createMemoryIdb({
            activity: [{id: 'act-1', date: new Date('2026-12-07T08:00:00Z'), fit: fitBytes}],
            bikes: [{id: 'bike-1', name: 'Tarmac SL8'}],
            workouts: [{id: 'wo-1', name: 'VO2 5x4m'}],
        });
        const stores = ['activity', 'bikes', 'workouts'];

        const {blob, filename, ncryptsec, pubkey, envelope, stats} = await createEncryptedBackup('correct-horse-battery', {
            storage: /** @type {any} */ (srcStorage),
            db: /** @type {any} */ (srcDb),
            stores,
            identity: srcIdentity,
            logN: 16,
        });

        expect(filename).toMatch(/^daft-fit-backup-\d{4}-\d{2}-\d{2}\.daftbackup$/);
        expect(ncryptsec).toMatch(/^ncryptsec1/);
        expect(pubkey).toBe(srcIdentity.ensureIdentity().pubkey);
        expect(envelope.format).toBe(BACKUP_FORMAT);
        expect(envelope.version).toBe(BACKUP_VERSION);
        expect(envelope.kdf).toBe('NIP49-HKDF-SHA256');
        expect(stats).toEqual({localKeys: 3, idbRecords: 3, stores: 3});

        // Backup file must not leak plaintext or ncryptsec
        const rawText = await blob.text();
        expect(rawText).not.toContain('Tarmac SL8');
        expect(rawText).not.toContain('VO2 5x4m');
        expect(rawText).not.toContain('ncryptsec1');

        const inspected = await inspectEncryptedBackup(blob);
        expect(inspected.cipher).toBe('AES-256-GCM');

        // Restore onto a brand-new device with a different initial identity and stale data
        const dstIdentity = createMemoryIdentity();
        expect(dstIdentity.ensureIdentity().pubkey).not.toBe(pubkey);
        const dstStorage = createMemoryStorage({staleKey: 'remove-me', ftp: '150'});
        const dstDb = createMemoryIdb({
            activity: [{id: 'old-act', fit: new Uint8Array([1])}],
            bikes: [],
            workouts: [],
        });

        const res = await restoreEncryptedBackup(blob, ncryptsec, 'correct-horse-battery', {
            storage: /** @type {any} */ (dstStorage),
            db: /** @type {any} */ (dstDb),
            stores,
            identity: dstIdentity,
        });

        expect(res.pubkey).toBe(pubkey);
        expect(dstIdentity.ensureIdentity().pubkey).toBe(pubkey);
        expect(res.stats).toEqual({localKeys: 3, idbRecords: 3, stores: 3});
        expect(dstStorage.snapshot()).toEqual(srcStorage.snapshot());
        expect(dstStorage.getItem('staleKey')).toBeNull();
        expect(dstDb.snapshot('bikes')).toEqual([{id: 'bike-1', name: 'Tarmac SL8'}]);
        expect(dstDb.snapshot('workouts')).toEqual([{id: 'wo-1', name: 'VO2 5x4m'}]);
        const restoredAct = dstDb.snapshot('activity')[0];
        expect(restoredAct.id).toBe('act-1');
        expect(restoredAct.date).toBeInstanceOf(Date);
        expect([...restoredAct.fit]).toEqual([...fitBytes]);
    });

    test('rejects short passphrase, wrong passphrase, wrong ncryptsec, tampered ciphertext, and invalid files', async () => {
        const identity = createMemoryIdentity();
        const otherKey = generateSecretKey();
        const otherNcryptsec = encryptSecretKey(otherKey, 'super-secret-pass', 16);
        const storage = createMemoryStorage({ftp: '250'});
        const db = createMemoryIdb({bikes: []});

        await expect(createEncryptedBackup('short', {
            storage: /** @type {any} */ (storage),
            db: /** @type {any} */ (db),
            stores: ['bikes'],
            identity,
        })).rejects.toThrow(/at least 8/i);

        const {blob, ncryptsec} = await createEncryptedBackup('super-secret-pass', {
            storage: /** @type {any} */ (storage),
            db: /** @type {any} */ (db),
            stores: ['bikes'],
            identity,
            logN: 16,
        });

        // Wrong passphrase
        await expect(restoreEncryptedBackup(blob, ncryptsec, 'wrong-passphrase', {
            storage: /** @type {any} */ (storage),
            db: /** @type {any} */ (db),
            stores: ['bikes'],
            identity,
        })).rejects.toThrow(/unlock ncryptsec/i);

        // Valid ncryptsec from a different rider account
        await expect(restoreEncryptedBackup(blob, otherNcryptsec, 'super-secret-pass', {
            storage: /** @type {any} */ (storage),
            db: /** @type {any} */ (db),
            stores: ['bikes'],
            identity,
        })).rejects.toThrow(/different DAFT\.fit account/i);

        // Tampered ciphertext
        const env = JSON.parse(await blob.text());
        env.ciphertext = 'AAAA' + env.ciphertext.slice(4);
        await expect(restoreEncryptedBackup(JSON.stringify(env), ncryptsec, 'super-secret-pass', {
            storage: /** @type {any} */ (storage),
            db: /** @type {any} */ (db),
            stores: ['bikes'],
            identity,
        })).rejects.toThrow(/corrupted|does not match/i);

        await expect(inspectEncryptedBackup('not json')).rejects.toThrow(/not a valid/i);
        await expect(inspectEncryptedBackup(JSON.stringify({format: 'other', version: 1}))).rejects.toThrow(/unsupported/i);
    });
});
