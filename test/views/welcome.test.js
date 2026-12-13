/**
 * @jest-environment jsdom
 */
const mockImport = jest.fn();
jest.mock('../../src/daft-backend/index.js', () => ({
    daftBackend: {identity: {
        importBackup: (...a) => mockImport(...a),
        getIdentity: () => ({pubkey: 'pub-1'}),
    }},
}));

const mockRestore = jest.fn();
const mockConfirm = jest.fn(async () => true);
jest.mock('../../src/backup/app.js', () => ({backups: {
    restoreBackup: (...a) => mockRestore(...a),
    readHeader: () => ({riderName: 'DJ'}),
}}));
jest.mock('../../src/views/confirm.js', () => ({confirmAction: (...a) => mockConfirm(...a)}));

const { xf } = require('../../src/functions.js');
const { welcomeMode, SKIPPED } = require('../../src/views/welcome.js');

HTMLDialogElement.prototype.showModal ??= function() { this.setAttribute('open', ''); };
HTMLDialogElement.prototype.close ??= function() { this.removeAttribute('open'); };

describe('when the welcome screen comes', () => {
    test('on a new device: Start', () => {
        expect(welcomeMode({skipped: false, riding: false})).toBe('start');
    });
    test('never once dismissed, or while riding', () => {
        expect(welcomeMode({skipped: true, riding: false})).toBeNull();
        expect(welcomeMode({skipped: false, riding: true})).toBeNull();
    });
});

describe('<welcome-screen>', () => {
    beforeEach(() => {
        localStorage.clear();
        mockImport.mockReset();
        mockRestore.mockReset();
        mockConfirm.mockReset();
        mockConfirm.mockResolvedValue(true);
    });
    afterEach(() => { document.body.innerHTML = ''; });

    function mount() {
        document.body.innerHTML = '<welcome-screen></welcome-screen>';
        return document.querySelector('welcome-screen');
    }
    const dialog = el => el.querySelector('dialog');

    test('Start: closed, and not again on this device', () => {
        const el = mount();
        expect(dialog(el).hasAttribute('open')).toBe(true);
        expect(el.textContent).not.toMatch(/server|sign in|password/i);
        el.querySelector('[data-skip]').click();
        expect(dialog(el).hasAttribute('open')).toBe(false);
        expect(localStorage.getItem(SKIPPED)).toBe('1');
        expect(dialog(mount()).hasAttribute('open')).toBe(false);
    });

    test('Recover Account: the backup and its passphrase bring the account back', async () => {
        mockImport.mockResolvedValueOnce({pubkey: 'pub-1'});
        const el = mount();
        const recovered = jest.fn();
        xf.sub('daft:account:recovered', recovered);
        el.querySelector('[data-recover]').click();
        const form = el.querySelector('[data-form="recover"]');
        form.querySelector('[name="backup"]').value = '  ncryptsec1abc  ';
        form.querySelector('[name="passphrase"]').value = 'correct horse';
        form.dispatchEvent(new Event('submit', {bubbles: true, cancelable: true}));
        await new Promise(r => setTimeout(r, 0));
        expect(mockImport).toHaveBeenCalledWith('ncryptsec1abc', 'correct horse');
        expect(dialog(el).hasAttribute('open')).toBe(false);
        expect(recovered).toHaveBeenCalledWith('pub-1');
    });

    test('a backup and passphrase that don\'t match say so and stay open', async () => {
        mockImport.mockRejectedValueOnce(new Error('bad'));
        const el = mount();
        el.querySelector('[data-recover]').click();
        const form = el.querySelector('[data-form="recover"]');
        form.querySelector('[name="backup"]').value = 'ncryptsec1abc';
        form.querySelector('[name="passphrase"]').value = 'wrong';
        form.dispatchEvent(new Event('submit', {bubbles: true, cancelable: true}));
        await new Promise(r => setTimeout(r, 0));
        expect(el.querySelector('.welcome__error').hidden).toBe(false);
        expect(el.querySelector('.welcome__error').textContent).toMatch(/don't match/);
        expect(dialog(el).hasAttribute('open')).toBe(true);
        expect(localStorage.getItem(SKIPPED)).toBeNull();
    });

    test('a ride starting closes it', () => {
        const el = mount();
        xf.dispatch('watch:started');
        expect(dialog(el).hasAttribute('open')).toBe(false);
    });

    test('a whole backup file can be restored from the welcome screen', async () => {
        const el = mount();
        el.querySelector('[data-recover]').click();
        const form = el.querySelector('[data-form="restore-file"]');
        expect(form).not.toBeNull();
        const file = new File(['{"daftBackup":1}\n'], 'b.daftbackup');
        file.arrayBuffer ??= async () => new TextEncoder().encode('x').buffer;
        const input = form.querySelector('[name="file"]');
        Object.defineProperty(input, 'files', {value: [file]});
        form.querySelector('[name="passphrase"]').value = 'nope nope nope';
        const err = new Error('x'); err.code = 'wrong-passphrase';
        mockRestore.mockRejectedValueOnce(err);
        const fd = jest.spyOn(window, 'FormData').mockImplementation(function() { return {get: k => k === 'file' ? file : 'nope nope nope'}; });
        form.dispatchEvent(new Event('submit', {bubbles: true, cancelable: true}));
        await new Promise(r => setTimeout(r, 10));
        fd.mockRestore();
        expect(mockRestore).toHaveBeenCalledTimes(1);
        expect(el.querySelector('.welcome__error').textContent).toContain('does not open this backup');
    });

    test('restoring from welcome prompts before overwriting existing unbacked data', async () => {
        const el = mount();
        el.querySelector('[data-recover]').click();
        const form = el.querySelector('[data-form="restore-file"]');
        const file = new File(['{"daftBackup":1}\n'], 'b.daftbackup');
        file.arrayBuffer ??= async () => new TextEncoder().encode('x').buffer;
        const fd = jest.spyOn(window, 'FormData').mockImplementation(function() { return {get: k => k === 'file' ? file : 'right passphrase'}; });
        const unbacked = new Error('unbacked'); unbacked.code = 'unbacked-data';

        mockRestore.mockRejectedValueOnce(unbacked);
        mockConfirm.mockResolvedValueOnce(false);
        form.dispatchEvent(new Event('submit', {bubbles: true, cancelable: true}));
        await new Promise(r => setTimeout(r, 10));
        expect(mockConfirm).toHaveBeenCalledWith(expect.objectContaining({
            message: expect.stringContaining('no automatic safety copy'),
            confirmLabel: 'Replace existing data',
            danger: true,
        }));
        expect(mockRestore).toHaveBeenCalledTimes(1);
        expect(el.querySelector('.welcome__error').hidden).toBe(true);

        mockRestore.mockRejectedValueOnce(unbacked).mockResolvedValueOnce({connectorsFailed: []});
        mockConfirm.mockResolvedValueOnce(true);
        form.dispatchEvent(new Event('submit', {bubbles: true, cancelable: true}));
        await new Promise(r => setTimeout(r, 10));
        fd.mockRestore();
        expect(mockRestore).toHaveBeenCalledTimes(3);
        expect(mockRestore).toHaveBeenLastCalledWith(expect.any(Uint8Array), 'right passphrase', {forceOverwrite: true});
        expect(el.querySelector('.welcome__error').textContent).toContain('Restored.');
    });
});
