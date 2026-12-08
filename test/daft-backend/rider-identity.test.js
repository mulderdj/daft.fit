/**
 * @jest-environment jsdom
 */
import { riders } from '../../src/riders.js';
import { daftBackend, keyVault, unlockDaftIdentity } from '../../src/daft-backend/index.js';

const IDENTITY = 'daftfit:nostr:identity.v1';

describe('one identity per rider', () => {
    beforeAll(async () => {
        localStorage.clear();
        await unlockDaftIdentity();   // as at app start
        keyVault.useSealers([]);
        jest.spyOn(console, 'error').mockImplementation(() => {});   // jsdom: no navigation on switchTo
    });
    afterAll(() => console.error.mockRestore());

    test('the first rider keeps the keys stored before riders had their own', () => {
        const first = daftBackend.identity.ensureIdentity();
        expect(riders.current().id).toBe(riders.DEFAULT_ID);
        expect(JSON.parse(localStorage.getItem(IDENTITY)).pubkey).toBe(first.pubkey);
    });

    test('another rider gets their own key, stored under their name, and the first keeps theirs', () => {
        const first = daftBackend.identity.getIdentity();
        const r = riders.add('Second');
        riders.switchTo(r.id);
        expect(daftBackend.identity.getIdentity()).toBeNull();
        const second = daftBackend.identity.ensureIdentity();
        expect(second.pubkey).not.toBe(first.pubkey);
        expect(JSON.parse(localStorage.getItem(`rider:${r.id}:${IDENTITY}`)).pubkey).toBe(second.pubkey);
        expect(JSON.parse(localStorage.getItem(IDENTITY)).pubkey).toBe(first.pubkey);
    });

    test('Backup and Recover Account move a rider\'s key to another rider', () => {
        const backup = daftBackend.identity.exportBackup('correct horse', 16);
        const mine = daftBackend.identity.getIdentity();
        const r = riders.add('Third');
        riders.switchTo(r.id);
        const recovered = daftBackend.identity.importBackup(backup, 'correct horse');
        expect(recovered.pubkey).toBe(mine.pubkey);
        expect(daftBackend.identity.getIdentity().pubkey).toBe(mine.pubkey);
    });

    test('sealed at rest: the stored record holds no secret, and the rider keeps the same key', async () => {
        const before = daftBackend.identity.getIdentity();
        keyVault.useSealers([{kind: 'test', seal: async t => btoa(t), open: async d => atob(d)}]);
        try {
            expect(await keyVault.open(riders.key(IDENTITY))).toBe('sealed');
            const stored = localStorage.getItem(riders.key(IDENTITY));
            expect(stored).not.toContain(before.secretKeyHex);
            expect(JSON.parse(stored).pubkey).toBe(before.pubkey);
            expect(daftBackend.identity.getIdentity().secretKeyHex).toBe(before.secretKeyHex);
            expect(daftBackend.identity.exportBackup('correct horse', 16)).toMatch(/^ncryptsec1/);
        } finally {
            keyVault.useSealers([]);
        }
    });
});
