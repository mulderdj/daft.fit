/**
 * @jest-environment jsdom
 */
// The rider's key is sealed at rest and opened while the app starts. A view
// that asks for the DAFT.fit ID before that must never make a new key.
const IDENTITY = 'daftfit:nostr:identity.v1';
const mockSealer = {kind: 'test', fail: false, seal: async t => btoa(t), open: async d => { if(mockSealer.fail) throw new Error('keystore'); return atob(d); }};
jest.mock('../../src/storage/key-vault.js', () => ({
    ...jest.requireActual('../../src/storage/key-vault.js'),
    platformSealers: async () => [mockSealer],
}));

/** the app's modules, as after a reload */
function load() {
    jest.resetModules();
    return {...require('../../src/daft-backend/index.js'), xf: require('../../src/functions.js').xf};
}

async function storedRider() {
    const app = load();
    await app.unlockDaftIdentity();
    const {pubkey} = app.daftBackend.identity.ensureIdentity();
    await app.keyVault.settled();
    expect(JSON.parse(localStorage.getItem(IDENTITY)).sealed.kind).toBe('test');
    return pubkey;
}

beforeEach(() => { localStorage.clear(); mockSealer.fail = false; });

describe('the rider\'s key while the app starts', () => {
    test('asking before the key is opened makes no new key; after it, the same rider', async () => {
        const pubkey = await storedRider();
        const before = localStorage.getItem(IDENTITY);

        const app = load();
        expect(() => app.daftBackend.identity.ensureIdentity()).toThrow(/locked/);
        expect(localStorage.getItem(IDENTITY)).toBe(before);

        const ready = jest.fn();
        app.xf.sub('daft:identity', ready);
        await app.unlockDaftIdentity();
        expect(ready).toHaveBeenCalledTimes(1);
        expect(app.daftBackend.identity.ensureIdentity().pubkey).toBe(pubkey);
        expect(Object.keys(localStorage).filter(k => k.includes('.unopened.'))).toEqual([]);
    });

    test('no record yet: still no key before the start is done (Android may be restoring it)', async () => {
        const app = load();
        expect(() => app.daftBackend.identity.ensureIdentity()).toThrow(/locked/);
        expect(localStorage.getItem(IDENTITY)).toBeNull();
        await app.unlockDaftIdentity();
        expect(app.daftBackend.identity.ensureIdentity().pubkey).toMatch(/^[0-9a-f]{64}$/);
    });

    test('a key that can\'t be opened reports locked vault status, keeps the record, and unlocks on retry', async () => {
        const pubkey = await storedRider();
        const before = localStorage.getItem(IDENTITY);
        mockSealer.fail = true;
        const warn = jest.spyOn(console, 'warn').mockImplementation(() => {});
        const app = load();
        expect(app.getVaultStatus()).toBe('unlocking');
        await app.unlockDaftIdentity();
        expect(app.getVaultStatus()).toBe('locked');
        expect(() => app.startDaftBackend()).not.toThrow();
        expect(() => app.daftBackend.identity.ensureIdentity()).toThrow(/locked/);
        expect(localStorage.getItem(IDENTITY)).toBe(before);

        mockSealer.fail = false;
        await app.retryUnlockDaftIdentity();
        expect(app.getVaultStatus()).toBe('ready');
        expect(app.daftBackend.identity.ensureIdentity().pubkey).toBe(pubkey);
        warn.mockRestore();
    });
});
