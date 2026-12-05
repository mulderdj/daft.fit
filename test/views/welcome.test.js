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

    test('Recover Account: the backup and its passphrase bring the account back', () => {
        const el = mount();
        const recovered = jest.fn();
        xf.sub('daft:account:recovered', recovered);
        el.querySelector('[data-recover]').click();
        const form = el.querySelector('[data-form="recover"]');
        form.querySelector('[name="backup"]').value = '  ncryptsec1abc  ';
        form.querySelector('[name="passphrase"]').value = 'correct horse';
        form.dispatchEvent(new Event('submit', {bubbles: true, cancelable: true}));
        expect(mockImport).toHaveBeenCalledWith('ncryptsec1abc', 'correct horse');
        expect(dialog(el).hasAttribute('open')).toBe(false);
        expect(recovered).toHaveBeenCalledWith('pub-1');
    });

    test('a backup and passphrase that don\'t match say so and stay open', () => {
        mockImport.mockImplementation(() => { throw new Error('bad'); });
        const el = mount();
        el.querySelector('[data-recover]').click();
        const form = el.querySelector('[data-form="recover"]');
        form.querySelector('[name="backup"]').value = 'ncryptsec1abc';
        form.querySelector('[name="passphrase"]').value = 'wrong';
        form.dispatchEvent(new Event('submit', {bubbles: true, cancelable: true}));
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
});
