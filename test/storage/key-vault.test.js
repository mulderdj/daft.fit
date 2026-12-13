/**
 * @jest-environment node
 */
import { webcrypto } from 'node:crypto';
import { createKeyVault, KeyVaultError, webCryptoSealer, safeStorageSealer, keystoreSealer, platformSealers } from '../../src/storage/key-vault.js';

const KEY = 'daftfit:nostr:identity.v1';
const record = (hex = 'ab'.repeat(32)) => JSON.stringify({secretKeyHex: hex, pubkey: `pub-${hex.slice(0, 4)}`, createdAt: 1});

function memory(initial = {}) {
    const map = new Map(Object.entries(initial));
    const writes = [];
    return {
        map,
        writes,
        getItem: k => (map.has(k) ? map.get(k) : null),
        setItem: (k, v) => { writes.push([k, String(v)]); map.set(k, String(v)); },
        removeItem: k => { map.delete(k); },
    };
}

// a CryptoKey store in memory, like IndexedDB's
function keyStore() {
    let kept;
    return {claim: async (_id, value) => { if(!kept && value !== undefined) kept = value; return kept; }};
}

// reversible, and says which sealer sealed it
function fakeSealer(kind, {failSeal = false, failOpen = false, wrongOpen = false} = {}) {
    return {
        kind,
        seal: jest.fn(async text => { if(failSeal) throw new Error('seal'); return `${kind}:${Buffer.from(text).toString('base64')}`; }),
        open: jest.fn(async data => {
            if(failOpen) throw new Error('open');
            const text = Buffer.from(data.slice(kind.length + 1), 'base64').toString();
            return wrongOpen ? `${text}!` : text;
        }),
    };
}

const isSecret = k => k === KEY || k.endsWith(`:${KEY}`);

beforeEach(() => jest.spyOn(console, 'warn').mockImplementation(() => {}));
afterEach(() => console.warn.mockRestore());

describe('WebCrypto sealer', () => {
    const sealer = () => webCryptoSealer({subtle: webcrypto.subtle, store: keyStore(), random: b => webcrypto.getRandomValues(b)});

    test('seals to text that is not the key, and opens back to it', async () => {
        const s = sealer();
        const sealed = await s.seal(record());
        expect(sealed).not.toContain('abab');
        expect(await s.open(sealed)).toBe(record());
    });

    test('a fresh IV each time', async () => {
        const s = sealer();
        expect(await s.seal('x')).not.toBe(await s.seal('x'));
    });

    test('another wrapping key cannot open it', async () => {
        const sealed = await sealer().seal(record());
        await expect(sealer().open(sealed)).rejects.toBeTruthy();
    });

    test('the wrapping key cannot be exported', async () => {
        const store = keyStore();
        await webCryptoSealer({subtle: webcrypto.subtle, store, random: b => webcrypto.getRandomValues(b)}).seal('x');
        const key = await store.claim('identity-wrap.v1', undefined);
        expect(key.extractable).toBe(false);
        await expect(webcrypto.subtle.exportKey('raw', key)).rejects.toBeTruthy();
    });
});

describe('platform sealers', () => {
    test('the desktop bridge and the Keystore plugin pass text through', async () => {
        const bridge = {seal: jest.fn(async t => `s(${t})`), open: jest.fn(async d => d.slice(2, -1))};
        const desk = safeStorageSealer(bridge);
        expect(await desk.open(await desk.seal('k'))).toBe('k');
        const plugin = {seal: jest.fn(async ({text}) => ({data: `p(${text})`})), open: jest.fn(async ({data}) => ({text: data.slice(2, -1)}))};
        const ks = keystoreSealer(plugin);
        expect(await ks.open(await ks.seal('k'))).toBe('k');
        expect(plugin.seal).toHaveBeenCalledWith({text: 'k'});
    });

    test('the desktop app seals with the OS keychain when it has one, else WebCrypto', async () => {
        globalThis.indexedDB = /** @type {any} */ ({});
        try {
            globalThis.daftDesktop = {keyVault: {available: async () => true, seal: async t => t, open: async d => d}};
            expect((await platformSealers({kind: 'desktop'})).map(s => s.kind)).toEqual(['safeStorage', 'webcrypto']);
            globalThis.daftDesktop.keyVault.available = async () => false;
            expect((await platformSealers({kind: 'desktop'})).map(s => s.kind)).toEqual(['webcrypto']);
            expect((await platformSealers({kind: 'web'})).map(s => s.kind)).toEqual(['webcrypto']);
        } finally {
            delete globalThis.daftDesktop;
            delete globalThis.indexedDB;
        }
    });
});

describe('the key vault', () => {
    test('a key from before is sealed in place: no plain text left, same key after reopening', async () => {
        const base = memory({[KEY]: record()});
        const vault = createKeyVault(base, {isSecret, sealers: [fakeSealer('keystore')]});
        expect(await vault.open(KEY)).toBe('sealed');
        const stored = JSON.parse(base.getItem(KEY));
        expect(stored).toEqual({v: 2, pubkey: 'pub-abab', createdAt: 1, sealed: {kind: 'keystore', data: expect.any(String)}});
        expect(base.getItem(KEY)).not.toContain('abab'.repeat(2));
        expect(vault.getItem(KEY)).toBe(record());

        const reopened = createKeyVault(base, {isSecret, sealers: [fakeSealer('keystore')]});
        expect(reopened.getItem(KEY)).toBeNull();          // not opened yet
        expect(await reopened.open(KEY)).toBe('opened');
        expect(reopened.getItem(KEY)).toBe(record());
    });

    test('setSecret seals BEFORE touching storage: zero plaintext ever reaches base.setItem', async () => {
        const base = memory();
        const vault = createKeyVault(base, {isSecret, sealers: [fakeSealer('webcrypto')]});
        const secret = 'cd'.repeat(32);
        await vault.setSecret(KEY, record(secret));
        expect(base.writes).toHaveLength(1);
        expect(base.writes[0][1]).not.toContain(secret);
        expect(JSON.parse(base.getItem(KEY)).sealed.kind).toBe('webcrypto');
        expect(vault.getItem(KEY)).toBe(record(secret));
    });

    test('synchronous setItem on a secret key is forbidden and writes nothing', () => {
        const base = memory();
        const vault = createKeyVault(base, {isSecret, sealers: [fakeSealer('webcrypto')]});
        expect(() => vault.setItem(KEY, record())).toThrow(KeyVaultError);
        expect(base.writes).toEqual([]);
        expect(base.getItem(KEY)).toBeNull();
    });

    test('setSecret fails closed when no sealer exists or sealing fails (no plaintext fallback)', async () => {
        const noSealerBase = memory();
        const noSealerVault = createKeyVault(noSealerBase, {isSecret});
        await expect(noSealerVault.setSecret(KEY, record())).rejects.toMatchObject({code: 'no-sealer'});
        expect(noSealerBase.writes).toEqual([]);

        for(const sealer of [fakeSealer('keystore', {failSeal: true}), fakeSealer('keystore', {wrongOpen: true})]) {
            const base = memory();
            const vault = createKeyVault(base, {isSecret, sealers: [sealer]});
            await expect(vault.setSecret(KEY, record())).rejects.toMatchObject({code: 'seal-failed'});
            expect(base.writes).toEqual([]);
            expect(vault.getItem(KEY)).toBeNull();
        }
    });

    test('legacy plaintext migration reports unsealed when sealer fails, keeping existing key readable in memory', async () => {
        for(const sealers of [[], [fakeSealer('keystore', {failSeal: true})], [fakeSealer('keystore', {wrongOpen: true})]]) {
            const base = memory({[KEY]: record()});
            const vault = createKeyVault(base, {isSecret, sealers});
            expect(await vault.open(KEY)).toBe('unsealed');
            expect(vault.getItem(KEY)).toBe(record());
        }
    });

    test('a sealed key that cannot be opened is set aside when recovering, never overwritten', async () => {
        const sealed = JSON.stringify({v: 2, pubkey: 'pub-old', createdAt: 1, sealed: {kind: 'keystore', data: 'x'}});
        const base = memory({[KEY]: sealed});
        const failing = createKeyVault(base, {isSecret, sealers: [fakeSealer('keystore', {failOpen: true})]});
        expect(await failing.open(KEY)).toBe('locked');
        expect(failing.getItem(KEY)).toBeNull();
        failing.useSealers([fakeSealer('webcrypto')]);
        await failing.setSecret(KEY, record());
        const aside = [...base.map.keys()].find(k => k.startsWith(`${KEY}.unopened.`));
        expect(base.getItem(aside)).toBe(sealed);
    });

    test('Recover Account over another key seals .replaced.* backups (including legacy plaintext) and open() migrates legacy .replaced.*', async () => {
        const oldHex = 'ab'.repeat(32);
        const newHex = 'cd'.repeat(32);
        const legacyReplacedKey = `${KEY}.replaced.100`;
        const base = memory({[KEY]: record(oldHex), [legacyReplacedKey]: record('11'.repeat(32))});
        const vault = createKeyVault(base, {isSecret, sealers: [fakeSealer('keystore')]});

        // Replacing before open() still seals the old plaintext record before storing it in .replaced.*
        await vault.setSecret(KEY, record(newHex));
        const replacedKeys = [...base.map.keys()].filter(k => k.startsWith(`${KEY}.replaced.`) && k !== legacyReplacedKey);
        expect(replacedKeys).toHaveLength(1);
        expect(base.getItem(replacedKeys[0])).not.toContain(oldHex);
        expect(JSON.parse(base.getItem(replacedKeys[0])).sealed.kind).toBe('keystore');

        // open() also sweeps and seals any legacy plaintext .replaced.* keys from older app versions
        expect(await vault.open(KEY)).toBe('opened');
        expect(base.getItem(legacyReplacedKey)).not.toContain('11'.repeat(16));
        expect(JSON.parse(base.getItem(legacyReplacedKey)).sealed.kind).toBe('keystore');

        // Setting the same key again sets nothing else aside
        await vault.setSecret(KEY, record(newHex));
        expect([...base.map.keys()].filter(k => k.includes('.replaced.'))).toHaveLength(2);
    });

    test('a key sealed by another sealer on this device still opens', async () => {
        const base = memory();
        await createKeyVault(base, {isSecret, sealers: [fakeSealer('webcrypto')]}).setSecret(KEY, record());
        const vault = createKeyVault(base, {isSecret, sealers: [fakeSealer('safeStorage'), fakeSealer('webcrypto')]});
        expect(await vault.open(KEY)).toBe('opened');
        expect(vault.getItem(KEY)).toBe(record());
    });

    test('other keys pass straight through; each rider\'s key is its own', async () => {
        const base = memory();
        const vault = createKeyVault(base, {isSecret, sealers: [fakeSealer('keystore')]});
        vault.setItem('daftfit:nostr:endpoints.v1', '{"relays":[]}');
        expect(base.getItem('daftfit:nostr:endpoints.v1')).toBe('{"relays":[]}');
        await vault.setSecret(`rider:r2:${KEY}`, record('ef'.repeat(32)));
        await vault.setSecret(KEY, record());
        expect(vault.getItem(`rider:r2:${KEY}`)).toBe(record('ef'.repeat(32)));
        expect(vault.getItem(KEY)).toBe(record());
        vault.removeItem(KEY);
        expect(base.getItem(KEY)).toBeNull();
        expect(vault.getItem(KEY)).toBeNull();
    });
});
