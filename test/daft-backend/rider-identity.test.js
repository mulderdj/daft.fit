/**
 * @jest-environment jsdom
 */
const testSealer = {kind: 'test', seal: async t => btoa(t), open: async d => atob(d)};
jest.mock('../../src/storage/key-vault.js', () => ({
    ...jest.requireActual('../../src/storage/key-vault.js'),
    platformSealers: async () => [testSealer],
}));

import { riders } from '../../src/riders.js';
import { daftBackend, unlockDaftIdentity } from '../../src/daft-backend/index.js';

const IDENTITY = 'daftfit:nostr:identity.v1';

describe('one identity per rider', () => {
    beforeAll(async () => {
        localStorage.clear();
        await unlockDaftIdentity();   // as at app start
        jest.spyOn(console, 'error').mockImplementation(() => {});   // jsdom: no navigation on switchTo
    });
    afterAll(() => console.error.mockRestore());

    test('the first rider keeps the keys stored before riders had their own, sealed at rest', () => {
        const first = daftBackend.identity.ensureIdentity();
        expect(riders.current().id).toBe(riders.DEFAULT_ID);
        const stored = localStorage.getItem(IDENTITY);
        expect(stored).not.toContain(first.secretKeyHex);
        expect(JSON.parse(stored).pubkey).toBe(first.pubkey);
    });

    test('another rider gets their own key, sealed under their name, and the first keeps theirs', async () => {
        const first = daftBackend.identity.getIdentity();
        const r = riders.add('Second');
        riders.switchTo(r.id);
        expect(daftBackend.identity.getIdentity()).toBeNull();
        await unlockDaftIdentity();
        const second = daftBackend.identity.ensureIdentity();
        expect(second.pubkey).not.toBe(first.pubkey);
        const secondStored = localStorage.getItem(`rider:${r.id}:${IDENTITY}`);
        expect(secondStored).not.toContain(second.secretKeyHex);
        expect(JSON.parse(secondStored).pubkey).toBe(second.pubkey);
        expect(JSON.parse(localStorage.getItem(IDENTITY)).pubkey).toBe(first.pubkey);
    });

    test('Backup and Recover Account move a rider\'s key to another rider without writing plain text', async () => {
        const backup = daftBackend.identity.exportBackup('correct horse', 16);
        const mine = daftBackend.identity.getIdentity();
        const r = riders.add('Third');
        riders.switchTo(r.id);
        const recovered = await daftBackend.identity.importBackup(backup, 'correct horse');
        expect(recovered.pubkey).toBe(mine.pubkey);
        expect(daftBackend.identity.getIdentity().pubkey).toBe(mine.pubkey);
        const stored = localStorage.getItem(`rider:${r.id}:${IDENTITY}`);
        expect(stored).not.toContain(mine.secretKeyHex);
        expect(JSON.parse(stored).sealed.kind).toBe('test');
        expect(daftBackend.identity.exportBackup('correct horse', 16)).toMatch(/^ncryptsec1/);
    });
});
