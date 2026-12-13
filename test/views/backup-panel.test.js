/**
 * @jest-environment jsdom
 */
const mockBackups = {
    ready: false,
    hasExistingData: false,
    forceFailUnbackedOnce: false,
    passphrases: [],
    restored: [],
    hasPassphrase() { return this.ready; },
    async hasData() { return this.hasExistingData; },
    setPassphrase(p) { this.passphrases.push(p); this.ready = true; },
    async createBackup() { return {bytes: new Uint8Array([1, 2, 3]), name: 'daft-dj-abcdef01-2026-12-08-200000.daftbackup'}; },
    readHeader(bytes) {
        if(bytes[0] !== 0x7b) { const e = new Error('x'); e.code = 'not-a-backup'; throw e; }
        return {pubkey: 'ab'.repeat(32), riderName: 'DJ', createdAt: '2026-12-08T19:00:00Z'};
    },
    async restoreBackup(bytes, p, opts = {}) {
        if(this.forceFailUnbackedOnce && !opts.forceOverwrite) {
            this.forceFailUnbackedOnce = false;
            const e = new Error('unbacked'); e.code = 'unbacked-data'; throw e;
        }
        if(p !== 'right passphrase') { const e = new Error('x'); e.code = 'wrong-passphrase'; throw e; }
        this.restored.push({p, opts});
        return {connectorsFailed: []};
    },
};
const mockSaved = [];
const mockSchedule = {
    e: 'weekly',
    every() { return this.e; },
    setEvery(v) { this.e = v; },
    last: () => null,
    due: () => false,
    async backupNow() { const f = await mockBackups.createBackup(); mockSaved.push(f.name); return f; },
};
const mockFolder = {kind: 'desktop', label: async () => '/home/dj/Backups', pick: async () => '/elsewhere', ready: async () => true, write: async () => {}};
const mockConfirm = jest.fn(async () => true);
jest.mock('../../src/backup/app.js', () => ({
    get backups() { return mockBackups; },
    get schedule() { return mockSchedule; },
    get folder() { return mockFolder; },
}));
jest.mock('../../src/views/confirm.js', () => ({confirmAction: (...a) => mockConfirm(...a)}));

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
    Object.assign(mockBackups, {ready: false, hasExistingData: false, forceFailUnbackedOnce: false, passphrases: [], restored: []});
    mockSaved.length = 0;
    mockConfirm.mockReset();
    mockConfirm.mockResolvedValue(true);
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

    test('shows the folder and the schedule; changing it is kept', async () => {
        mockBackups.ready = true;
        const el = mount();
        await flush();
        expect(el.textContent).toContain('Backups go to /home/dj/Backups');
        const sel = el.querySelector('[name="every"]');
        expect(sel.value).toBe('weekly');
        sel.value = 'daily';
        sel.dispatchEvent(new Event('change', {bubbles: true}));
        expect(mockSchedule.e).toBe('daily');
        el.querySelector('[data-bk-act="folder"]').click();
        await flush(); await flush();
        expect(el.textContent).toContain('Backups now go to /elsewhere');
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

    test('warns explicitly and sets forceOverwrite when restoring over data without a passphrase', async () => {
        mockBackups.hasExistingData = true;
        const el = mount();
        await pick(el, '{"daftBackup":1}\n');
        mockConfirm.mockResolvedValueOnce(false);
        submit(el, 'restore', {passphrase: 'right passphrase'});
        await flush(); await flush();
        expect(mockConfirm).toHaveBeenCalledWith(expect.objectContaining({
            message: expect.stringContaining('no automatic safety copy'),
            confirmLabel: 'Replace existing data',
            danger: true,
        }));
        expect(mockBackups.restored).toEqual([]);

        submit(el, 'restore', {passphrase: 'right passphrase'});
        await flush(); await flush();
        expect(mockBackups.restored).toEqual([{
            p: 'right passphrase',
            opts: expect.objectContaining({forceOverwrite: true}),
        }]);
    });

    test('prompts overwrite retry if restore rejects with unbacked-data after folder prompt declines', async () => {
        mockBackups.ready = true;
        mockBackups.forceFailUnbackedOnce = true;
        const el = mount();
        await pick(el, '{"daftBackup":1}\n');
        submit(el, 'restore', {passphrase: 'right passphrase'});
        await flush(); await flush(); await flush();
        expect(mockConfirm).toHaveBeenCalledTimes(2);
        expect(mockConfirm).toHaveBeenLastCalledWith(expect.objectContaining({
            message: expect.stringContaining('no automatic safety copy'),
            confirmLabel: 'Replace existing data',
        }));
        expect(mockBackups.restored).toEqual([{
            p: 'right passphrase',
            opts: expect.objectContaining({forceOverwrite: true}),
        }]);
    });
});
