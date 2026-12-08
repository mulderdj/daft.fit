/**
 * @jest-environment jsdom
 */
const mockIdentity = {
    pubkey: 'ab'.repeat(32),
    exported: [],
    imported: [],
    ensureIdentity() { return {pubkey: this.pubkey}; },
    exportBackup(pw, logN) { this.exported.push([pw, logN]); return 'ncryptsec1encrypted'; },
    importBackup(ncryptsec, pw) {
        if(pw !== 'right passphrase') throw new Error('Wrong passphrase.');
        this.imported.push([ncryptsec, pw]);
        return {pubkey: 'cd'.repeat(32)};
    },
};
jest.mock('../../src/daft-backend/index.js', () => ({get daftBackend() { return {identity: mockIdentity}; }}));
jest.mock('../../src/riders.js', () => ({riders: {current: () => ({id: 'default', name: 'DJ'})}}));

import { setLocale } from '../../src/i18n/index.js';
import '../../src/views/account-backup.js';

const mount = () => { const el = document.createElement('account-backup'); document.body.append(el); return el; };
const submit = (el, form, values) => {
    const f = el.querySelector(`[data-backup-form="${form}"]`);
    for(const [k, v] of Object.entries(values)) f.querySelector(`[name="${k}"]`).value = v;
    f.dispatchEvent(new Event('submit', {bubbles: true, cancelable: true}));
};

beforeEach(() => { setLocale('en'); mockIdentity.exported = []; mockIdentity.imported = []; });
afterEach(() => { document.body.innerHTML = ''; });

describe('<account-backup>', () => {
    test('backup comes first, then recover, then the DAFT.fit ID', () => {
        const el = mount();
        const html = el.innerHTML;
        expect(html.indexOf('data-backup-form="export"')).toBeLessThan(html.indexOf('data-backup-form="import"'));
        expect(html.indexOf('data-backup-form="import"')).toBeLessThan(html.indexOf('data-backup-act="copy-pubkey"'));
        expect(el.textContent).toContain('DJ');
    });

    test('Backup shows the encrypted text, and leaving takes it off the page', () => {
        const el = mount();
        submit(el, 'export', {backupPassword: 'long enough'});
        expect(mockIdentity.exported).toEqual([['long enough', 16]]);
        expect(el.querySelector('.account-backup__output').value).toBe('ncryptsec1encrypted');
        el.remove();
        expect(el.innerHTML).toBe('');
        document.body.append(el);
        expect(el.querySelector('.account-backup__output')).toBeNull();
    });

    test('Recover passes the backup and passphrase, trimmed backup only', () => {
        const el = mount();
        submit(el, 'import', {ncryptsec: '  ncryptsec1abc  ', restorePassword: 'right passphrase'});
        expect(mockIdentity.imported).toEqual([['ncryptsec1abc', 'right passphrase']]);
        expect(el.textContent).toContain('cdcdcdcdcdcd');
    });

    test('a wrong passphrase says so and restores nothing', () => {
        const el = mount();
        submit(el, 'import', {ncryptsec: 'ncryptsec1abc', restorePassword: 'nope'});
        expect(mockIdentity.imported).toEqual([]);
        expect(el.textContent).toContain('Wrong passphrase.');
    });
});
