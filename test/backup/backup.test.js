/**
 * @jest-environment node
 */
import { derivePublicKey } from '../../src/daft-protocol/nostr.ts';
import { assertNoSecrets } from '../../src/daft-protocol/device-sync.ts';
import {
    encodeValue, decodeValue, writeBackupFile, openBackupFile, readBackupHeader,
    makeNcryptsec, backupFileName, BACKUP_NAME,
} from '../../src/backup/backup-file.js';
import { riderKeys } from '../../src/backup/rider-data.js';
import { createBackups, NCRYPTSEC_KEY } from '../../src/backup/index.js';

const PASS = 'correct horse battery';
const newKey = () => globalThis.crypto.getRandomValues(new Uint8Array(32));

function memStorage(initial = {}) {
    const map = new Map(Object.entries(initial));
    return {
        get length() { return map.size; },
        key: (i) => [...map.keys()][i] ?? null,
        getItem: (k) => map.has(k) ? map.get(k) : null,
        setItem: (k, v) => { map.set(k, String(v)); },
        removeItem: (k) => { map.delete(k); },
        dump: () => Object.fromEntries(map),
    };
}

function memIdb(initial = {}) {
    const stores = new Map(Object.entries(initial).map(([k, v]) => [k, [...v]]));
    return {
        getAll: async (s) => [...(stores.get(s) ?? [])],
        clear: async (s) => { stores.set(s, []); },
        put: async (s, row) => { const l = stores.get(s) ?? []; l.push(row); stores.set(s, l); },
        replaceStoresAtomically: async (storesList, dataByStore) => {
            let count = 0;
            const next = new Map();
            for(const s of storesList) {
                const rows = dataByStore?.[s] ?? [];
                next.set(s, [...rows]);
                count += rows.length;
            }
            for(const [s, rows] of next) stores.set(s, rows);
            return count;
        },
        rows: (s) => stores.get(s) ?? [],
    };
}

function memVault(initial = {}) {
    const creds = new Map(Object.entries(initial));
    return {
        getMeta: (s) => creds.has(s) ? {...creds.get(s).meta, hasSecret: true, sealerKind: 'webcrypto'} : null,
        openCredentials: async (s) => creds.get(s)?.secrets ?? null,
        saveCredentials: jest.fn(async (s, secrets, meta) => { creds.set(s, {secrets, meta}); }),
        wipeCredentials: jest.fn((s) => { creds.delete(s); }),
        creds,
    };
}

function memIdentity(sk = newKey()) {
    let key = sk;
    return {
        ensureIdentity: () => ({secretKey: key, pubkey: derivePublicKey(key)}),
        setSecretKey: jest.fn((next) => { key = next; }),
    };
}

function device({riderId = 'default', name = 'Ana', avatar, local = {}, idb = {}, vault = {}, sk} = {}) {
    const storage = memStorage(local);
    const rider = {id: riderId, name, ...(avatar ? {avatar} : {})};
    const deps = {
        identity: memIdentity(sk),
        riders: {
            current: () => rider,
            rename: (id, n) => { if(id === rider.id) rider.name = n; },
            setAvatar: (id, a) => {
                if(a === 'bad') throw new Error('Invalid avatar.');
                if(id === rider.id) { if(a) rider.avatar = a; else delete rider.avatar; }
            },
            key: (k) => riderId === 'default' ? k : `rider:${riderId}:${k}`,
        },
        local: storage, durable: storage, idb: memIdb(idb), vault: memVault(vault),
        app: 'test', now: () => new Date(2026, 11, 8, 19, 30, 5),
    };
    return {...deps, backups: createBackups(deps)};
}

describe('backup file', () => {
    test('codec round-trips Date, Uint8Array, ArrayBuffer, Blob; refuses unknown tags', async () => {
        const v = {d: new Date(5), u: new Uint8Array([1, 255]), a: new Uint8Array([7]).buffer, b: new Blob(['hi'], {type: 'text/plain'}), n: [1, null, 'x']};
        const back = decodeValue(JSON.parse(JSON.stringify(await encodeValue(v))));
        expect(back.d.getTime()).toBe(5);
        expect([...back.u]).toEqual([1, 255]);
        expect([...new Uint8Array(back.a)]).toEqual([7]);
        expect(await back.b.text()).toBe('hi');
        expect(back.b.type).toBe('text/plain');
        expect(back.n).toEqual([1, null, 'x']);
        expect(() => decodeValue({$t: 'nope'})).toThrow(/Unknown value type/);
    });

    test('header is one JSON line; opens with the passphrase; AAD covers the header', async () => {
        const sk = newKey();
        const pubkey = derivePublicKey(sk);
        const ncryptsec = makeNcryptsec(sk, PASS);
        const {bytes} = await writeBackupFile({secretKey: sk, pubkey, ncryptsec, payload: {x: new Uint8Array([9])}, riderName: 'Ana'});
        const nl = bytes.indexOf(0x0a);
        const header = JSON.parse(new TextDecoder().decode(bytes.subarray(0, nl)));
        expect(header).toMatchObject({daftBackup: 1, pubkey, ncryptsec, cipher: 'aes-256-gcm', rider: {name: 'Ana'}});
        expect(readBackupHeader(bytes).pubkey).toBe(pubkey);

        const opened = await openBackupFile(bytes, PASS);
        expect([...opened.payload.x]).toEqual([9]);
        expect(opened.pubkey).toBe(pubkey);

        await expect(openBackupFile(bytes, 'wrong passphrase!')).rejects.toMatchObject({code: 'wrong-passphrase'});

        const tamperedHead = bytes.slice();
        const at = new TextDecoder().decode(bytes.subarray(0, nl)).indexOf('"Ana"') + 1;
        tamperedHead[at] = 'B'.charCodeAt(0);
        await expect(openBackupFile(tamperedHead, PASS)).rejects.toMatchObject({code: 'damaged'});

        const tamperedBody = bytes.slice();
        tamperedBody[bytes.length - 1] ^= 1;
        await expect(openBackupFile(tamperedBody, PASS)).rejects.toMatchObject({code: 'damaged'});

        await expect(openBackupFile(new TextEncoder().encode('hello'), PASS)).rejects.toMatchObject({code: 'not-a-backup'});
    });

    test('passphrase must be 12+ characters', () => {
        expect(() => makeNcryptsec(newKey(), 'short pass')).toThrow(/12 characters/);
    });

    test('file names: slug, pubkey prefix, seconds; never collide by name or day', () => {
        const at = new Date(2026, 11, 8, 9, 5, 7);
        expect(backupFileName('Émile O\'Brien / test', 'abcdef0123', at)).toBe('daft-emile-o-brien-test-abcdef01-2026-12-08-090507.daftbackup');
        expect(backupFileName('', 'abcdef0123', at, 'before-restore')).toBe('daft-rider-abcdef01-2026-12-08-090507-before-restore.daftbackup');
        expect(BACKUP_NAME.test(backupFileName('Ana', 'abcdef0123', at))).toBe(true);
        expect(BACKUP_NAME.test('daft-notes.txt')).toBe(false);
    });
});

describe('rider data', () => {
    test('only the rider\'s own keys, never device-bound ones', () => {
        const local = memStorage({
            'theme': 'dark', 'auuki:riders': '{}', 'daftfit:nostr:identity.v1': '{}', 'daftfit:connector:garmin.v1': '{}',
            'daftfit:paired-phones.v1': '[]', 'daftfit:phone-grants.v1': '[]', 'daftfit:device:identity.v1': '{}',
            [NCRYPTSEC_KEY]: '{}', 'rider:b:theme': 'light', 'rider:b:daftfit:nostr:identity.v1.replaced.1': '{}',
        });
        expect([...riderKeys(local, 'default').keys()]).toEqual(['theme']);
        expect([...riderKeys(local, 'b').entries()]).toEqual([['theme', 'rider:b:theme']]);
    });
});

describe('createBackups', () => {
    test('backups need a passphrase set once, then never ask again', async () => {
        const a = device();
        expect(a.backups.hasPassphrase()).toBe(false);
        await expect(a.backups.createBackup()).rejects.toThrow(/passphrase first/);
        a.backups.setPassphrase(PASS);
        expect(a.backups.hasPassphrase()).toBe(true);
        expect(JSON.stringify(a.local.dump())).not.toContain(PASS);
        const {name} = await a.backups.createBackup();
        expect(name).toBe(`daft-ana-${a.identity.ensureIdentity().pubkey.slice(0, 8)}-2026-12-08-193005.daftbackup`);
    });

    test('round trip to a fresh device: data, settings, keys, connectors', async () => {
        const sk = newKey();
        const fit = new Uint8Array([0x0e, 0x10, 0xff]);
        const a = device({
            riderId: 'r1', sk,
            local: {'rider:r1:ftp': '280', 'rider:r1:daftfit:share:circle-keys.v1:c1': 'k', 'rider:r1:daftfit:paired-phones.v1': '[1]', 'other': 'x'},
            idb: {activity: [{id: 'a1', data: fit, date: new Date(1000)}], bikes: [{id: 'b1'}]},
            vault: {garmin: {secrets: {apiKey: 'garmin-key-123'}, meta: {connectedAt: 1}}},
        });
        a.backups.setPassphrase(PASS);
        const {bytes} = await a.backups.createBackup();
        expect(new TextDecoder().decode(bytes)).not.toContain('garmin-key-123');

        const b = device({riderId: 'default', local: {'ftp': '200', 'old-only': 'y', 'rider:zz:ftp': '150', 'daftfit:paired-phones.v1': '[2]'}, idb: {activity: [{id: 'old'}]}, vault: {intervals: {secrets: {apiKey: 'iv'}}}});
        await expect(b.backups.restoreBackup(bytes, PASS)).rejects.toMatchObject({code: 'unbacked-data'});
        expect(b.local.dump().ftp).toBe('200');
        expect(b.idb.rows('activity').map(r => r.id)).toEqual(['old']);
        const res = await b.backups.restoreBackup(bytes, PASS, {forceOverwrite: true});

        expect(res).toMatchObject({pubkey: derivePublicKey(sk), connectorsRestored: ['garmin'], connectorsFailed: [], beforeRestore: null});
        expect(b.identity.setSecretKey).toHaveBeenCalledWith(sk);
        const after = b.local.dump();
        expect(after.ftp).toBe('280');
        expect(after['daftfit:share:circle-keys.v1:c1']).toBe('k');
        expect(after['old-only']).toBeUndefined();
        expect(after['rider:zz:ftp']).toBe('150');                       // another rider: untouched
        expect(after['daftfit:paired-phones.v1']).toBe('[2]');           // this device's pairing: untouched
        expect(after.other).toBeUndefined();                            // a1's device had it outside rider r1
        expect(b.idb.rows('activity').map(r => r.id)).toEqual(['a1']);
        expect([...b.idb.rows('activity')[0].data]).toEqual([...fit]);
        expect(b.idb.rows('activity')[0].date.getTime()).toBe(1000);
        expect(b.vault.saveCredentials).toHaveBeenCalledWith('garmin', {apiKey: 'garmin-key-123'}, {connectedAt: 1});
        expect(b.vault.wipeCredentials).toHaveBeenCalledWith('intervals');
        expect(b.backups.hasPassphrase()).toBe(true);                    // scheduled backups go on without asking
    });

    test('the athlete\'s name and photo come back', async () => {
        const a = device({riderId: 'r1', name: 'Ana', avatar: 'data:image/webp;base64,AAAA'});
        a.backups.setPassphrase(PASS);
        const {bytes} = await a.backups.createBackup();
        expect(new TextDecoder().decode(bytes)).not.toContain('data:image');   // the photo is in the encrypted part
        const b = device({name: 'Athlete 1'});
        await b.backups.restoreBackup(bytes, PASS);
        expect(b.riders.current()).toEqual({id: 'default', name: 'Ana', avatar: 'data:image/webp;base64,AAAA'});
    });

    test('a backup from before that: the name from the file, the photo here stays', async () => {
        const sk = newKey();
        const {bytes} = await writeBackupFile({
            secretKey: sk, pubkey: derivePublicKey(sk), ncryptsec: makeNcryptsec(sk, PASS), riderName: 'Ana',
            payload: {v: 1, local: {}, idb: {}, connectors: {}},
        });
        const b = device({name: 'Athlete 1', avatar: 'mine'});
        await b.backups.restoreBackup(bytes, PASS);
        expect(b.riders.current()).toEqual({id: 'default', name: 'Ana', avatar: 'mine'});
    });

    test('a photo this app can\'t use does not stop the restore', async () => {
        const a = device({avatar: 'bad'});
        a.backups.setPassphrase(PASS);
        const {bytes} = await a.backups.createBackup();
        const b = device({name: 'Athlete 1'});
        await expect(b.backups.restoreBackup(bytes, PASS)).resolves.toMatchObject({connectorsFailed: []});
        expect(b.riders.current().name).toBe('Ana');
    });

    test('a sign-in that can\'t be opened yet fails the backup instead of leaving it out', async () => {
        const a = device({vault: {garmin: {secrets: {apiKey: 'k'}, meta: {}}}});
        a.vault.openCredentials = async () => { throw new Error('locked'); };
        a.backups.setPassphrase(PASS);
        await expect(a.backups.createBackup()).rejects.toThrow(/garmin sign-in/);
    });

    test('wrong passphrase changes nothing', async () => {
        const a = device();
        a.backups.setPassphrase(PASS);
        const {bytes} = await a.backups.createBackup();
        const b = device({local: {ftp: '200'}});
        await expect(b.backups.restoreBackup(bytes, 'not the passphrase')).rejects.toMatchObject({code: 'wrong-passphrase'});
        expect(b.local.dump()).toEqual({ftp: '200'});
        expect(b.identity.setSecretKey).not.toHaveBeenCalled();
    });

    test('before-restore copy only when there is data and a passphrase; never blocks', async () => {
        const a = device({idb: {bikes: [{id: 'b1'}]}});
        a.backups.setPassphrase(PASS);
        const {bytes} = await a.backups.createBackup();

        const fresh = device();
        const hook = jest.fn(async () => {});
        expect((await fresh.backups.restoreBackup(bytes, PASS, {onBeforeRestore: hook})).beforeRestore).toBeNull();
        expect(hook).not.toHaveBeenCalled();

        const used = device({idb: {bikes: [{id: 'mine'}]}});
        used.backups.setPassphrase('another long passphrase');
        const res = await used.backups.restoreBackup(bytes, PASS, {onBeforeRestore: hook});
        expect(hook).toHaveBeenCalledTimes(1);
        expect(res.beforeRestore).toMatch(/-before-restore\.daftbackup$/);
        const saved = hook.mock.calls[0][0].bytes;
        const back = await openBackupFile(saved, 'another long passphrase');
        expect(back.payload.idb.bikes).toEqual([{id: 'mine'}]);
    });

    test('IDB QuotaExceededError aborts restore cleanly without changing existing data or key', async () => {
        const a = device({local: {ftp: '300'}, idb: {bikes: [{id: 'new-bike'}]}});
        a.backups.setPassphrase(PASS);
        const {bytes} = await a.backups.createBackup();

        const b = device({local: {ftp: '200', keep: 'yes'}, idb: {bikes: [{id: 'mine'}]}});
        const oldPubkey = b.identity.ensureIdentity().pubkey;
        b.backups.setPassphrase('b passphrase here');
        const oldNcryptsec = b.local.getItem(NCRYPTSEC_KEY);
        b.idb.replaceStoresAtomically = async () => {
            const err = new Error('Quota exceeded');
            err.name = 'QuotaExceededError';
            throw err;
        };

        await expect(b.backups.restoreBackup(bytes, PASS, {forceOverwrite: true})).rejects.toThrow(/Quota exceeded/);
        expect(b.local.dump().ftp).toBe('200');
        expect(b.local.dump().keep).toBe('yes');
        expect(b.local.getItem(NCRYPTSEC_KEY)).toBe(oldNcryptsec);
        expect(b.idb.rows('bikes')).toEqual([{id: 'mine'}]);
        expect(b.identity.ensureIdentity().pubkey).toBe(oldPubkey);
    });

    test('localStorage QuotaExceededError rolls back localStorage, IDB, NCRYPTSEC_KEY, and identity key', async () => {
        const a = device({local: {ftp: '300', weight: 'x'.repeat(200)}, idb: {bikes: [{id: 'new-bike'}]}});
        a.backups.setPassphrase(PASS);
        const {bytes} = await a.backups.createBackup();

        const b = device({local: {ftp: '200', old: 'keep'}, idb: {bikes: [{id: 'mine'}]}});
        const oldPubkey = b.identity.ensureIdentity().pubkey;
        b.backups.setPassphrase('b passphrase here');
        const oldNcryptsec = b.local.getItem(NCRYPTSEC_KEY);

        const origSetItem = b.durable.setItem.bind(b.durable);
        b.durable.setItem = (k, v) => {
            if(k !== NCRYPTSEC_KEY && String(v).length > 100) {
                const err = new Error('QuotaExceededError');
                err.name = 'QuotaExceededError';
                throw err;
            }
            return origSetItem(k, v);
        };

        await expect(b.backups.restoreBackup(bytes, PASS, {forceOverwrite: true})).rejects.toThrow(/QuotaExceededError/);
        expect(b.local.dump().ftp).toBe('200');
        expect(b.local.dump().old).toBe('keep');
        expect(b.local.dump().weight).toBeUndefined();
        expect(b.local.getItem(NCRYPTSEC_KEY)).toBe(oldNcryptsec);
        expect(b.idb.rows('bikes')).toEqual([{id: 'mine'}]);
        expect(b.identity.ensureIdentity().pubkey).toBe(oldPubkey);
    });

    test('failing identity.setSecretKey aborts before touching IDB or localStorage', async () => {
        const a = device({local: {ftp: '300'}, idb: {bikes: [{id: 'new-bike'}]}});
        a.backups.setPassphrase(PASS);
        const {bytes} = await a.backups.createBackup();

        const b = device({local: {ftp: '200'}, idb: {bikes: [{id: 'mine'}]}});
        const oldPubkey = b.identity.ensureIdentity().pubkey;
        b.identity.setSecretKey.mockRejectedValueOnce(Object.assign(new Error('No sealer'), {code: 'no-sealer'}));

        await expect(b.backups.restoreBackup(bytes, PASS, {forceOverwrite: true})).rejects.toMatchObject({code: 'no-sealer'});
        expect(b.local.dump()).toEqual({ftp: '200'});
        expect(b.idb.rows('bikes')).toEqual([{id: 'mine'}]);
        expect(b.identity.ensureIdentity().pubkey).toBe(oldPubkey);
    });

    test('device sync refuses a stored ncryptsec', () => {
        const ncryptsec = makeNcryptsec(newKey(), PASS);
        expect(() => assertNoSecrets({note: ncryptsec})).toThrow();
        expect(() => assertNoSecrets({[NCRYPTSEC_KEY]: 'x'})).toThrow();
    });
});
