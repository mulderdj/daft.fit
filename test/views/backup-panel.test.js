/**
 * @jest-environment jsdom
 */
const mockBackups = {
    ready: false,
    passphrases: [],
    restored: [],
    hasPassphrase() { return this.ready; },
    setPassphrase(p) { this.passphrases.push(p); this.ready = true; },
    async createBackup() { return {bytes: new Uint8Array([1, 2, 3]), name: 'daft-dj-abcdef01-2026-12-08-200000.daftbackup'}; },
    readHeader(bytes) {
        if(bytes[0] !== 0x7b) { const e = new Error('x'); e.code = 'not-a-backup'; throw e; }
        return {pubkey: 'ab'.repeat(32), riderName: 'DJ', createdAt: '2026-12-08T19:00:00Z'};
    },
    async restoreBackup(bytes, p) {
        if(p !== 'right passphrase') { const e = new Error('x'); e.code = 'wrong-passphrase'; throw e; }
        this.restored.push(p);
        return {connectorsFailed: []};
    },
};
const mockSaved = [];
jest.mock('../../src/backup/app.js', () => ({
    get backups() { return mockBackups; },
    lastBackup: () => null,
    noteBackup: () => {},
}));
jest.mock('../../src/file.js', () => ({fileHandler: {save: async (blob, name) => { mockSaved.push(name); }}}));
jest.mock('../../src/views/confirm.js', () => ({confirmAction: async () => true}));

import { setLocale } from '../../src/i18n/index.js';
import '../../src/views/backup-panel.js';

const flush = () => new Promise(r => setTimeout(r, 0));
const mount = () => { const el = document.createElement('backup-panel'); document.body.append(el); return el; };
const submit = (el, form, values) => {
    const f = el.querySelector(`[data-bk-form="${form}"]`);
    for(const [k, v] of Object.entries(values)) f.querySelector(`[name="${k}"]`).value = v;
    f.dispatchEvent(new Event('submit', {bubbles: true, cancelable: true}));
};
const pick = async (el, text) => {
    const input = el.querySelector('[name="backupFile"]');
    const file = new File([text], 'b.daftbackup');
    file.arrayBuffer ??= async () => new TextEncoder().encode(text).buffer;
    Object.defineProperty(input, 'files', {value: [file]});
    input.dispatchEvent(new Event('change', {bubbles: true}));
    await flush(); await flush();
};

beforeEach(() => {
    setLocale('en');
    Object.assign(mockBackups, {ready: false, passphrases: [], restored: []});
    mockSaved.length = 0;
});
afterEach(() => { document.body.innerHTML = ''; });

describe('<backup-panel>', () => {
    test('asks for a passphrase once (12+ chars, typed twice), then offers Back up now', async () => {
        const el = mount();
        expect(el.querySelector('[data-bk-act="now"]')).toBeNull();
        submit(el, 'passphrase', {passphrase: 'too short', confirm: 'too short'});
        expect(el.textContent).toContain('at least 12');
        submit(el, 'passphrase', {passphrase: 'long enough phrase', confirm: 'other phrase here'});
        expect(el.textContent).toContain('differ');
        submit(el, 'passphrase', {passphrase: 'long enough phrase', confirm: 'long enough phrase'});
        expect(mockBackups.passphrases).toEqual(['long enough phrase']);
        el.querySelector('[data-bk-act="now"]').click();
        await flush(); await flush();
        expect(mockSaved).toEqual(['daft-dj-abcdef01-2026-12-08-200000.daftbackup']);
        expect(el.textContent).toContain('Saved daft-dj');
    });

    test('restore shows whose backup it is, then needs the right passphrase', async () => {
        mockBackups.ready = true;
        const el = mount();
        expect(el.querySelector('[data-bk-form="restore"] [name="passphrase"]')).toBeNull();
        await pick(el, 'nope');
        expect(el.textContent).toContain('not a DAFT.fit backup');
        await pick(el, '{"daftBackup":1}\n');
        expect(el.textContent).toContain('Backup of DJ (abababab…)');
        submit(el, 'restore', {passphrase: 'wrong'});
        await flush(); await flush();
        expect(el.textContent).toContain('does not open this backup');
        expect(mockBackups.restored).toEqual([]);
    });
});
