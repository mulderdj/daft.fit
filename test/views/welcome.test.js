/**
 * @jest-environment jsdom
 */
import '../training/fake-idb.js';

let mockPlatform = {kind: 'web', native: false, android: false, desktop: false};
let mockServer = '';
jest.mock('../../src/platform/index.js', () => ({
    get platform() { return mockPlatform; },
    startPlatform: () => Promise.resolve(mockPlatform),
}));
jest.mock('../../src/platform/server.js', () => ({
    serverSetting: {
        get available() { return mockPlatform.native; },
        get: async () => mockServer,
        set: async v => { mockServer = v ? `https://${v}` : ''; return mockServer; },
    },
}));
const mockSignIn = jest.fn(() => ({switched: false, synced: Promise.resolve()}));
jest.mock('../../src/account/sign-in.js', () => ({completeSignIn: (...a) => mockSignIn(...a)}));

const { api, ApiError } = require('../../src/account/api.js');
const { welcomeMode, SKIPPED } = require('../../src/views/welcome.js');

HTMLDialogElement.prototype.showModal ??= function() { this.setAttribute('open', ''); };
HTMLDialogElement.prototype.close ??= function() { this.removeAttribute('open'); };

const flush = () => new Promise(r => setTimeout(r, 0));
const base = {native: false, serverSet: false, probe: null, signedIn: false, skipped: false, riding: false};

describe('when the welcome screen comes', () => {
    test('a server with accounts and this device not signed in: sign in', () => {
        expect(welcomeMode({...base, probe: {available: true, needsSetup: false}})).toBe('sign-in');
    });
    test('a server without accounts: set up', () => {
        expect(welcomeMode({...base, probe: {available: true, needsSetup: true}})).toBe('setup');
    });
    test('an app without a server: the address first', () => {
        expect(welcomeMode({...base, native: true})).toBe('server');
        expect(welcomeMode({...base, native: true, serverSet: true, probe: {available: true}})).toBe('sign-in');
    });
    test('never when signed in, skipped, riding, or no server answers', () => {
        const on = {...base, probe: {available: true}};
        expect(welcomeMode({...on, signedIn: true})).toBeNull();
        expect(welcomeMode({...on, skipped: true})).toBeNull();
        expect(welcomeMode({...on, riding: true})).toBeNull();
        expect(welcomeMode({...base, probe: {available: false, offline: true}})).toBeNull();
        expect(welcomeMode({...base, probe: null})).toBeNull();
        expect(welcomeMode({...base, native: true, serverSet: true, probe: {available: false, offline: true}})).toBeNull();
    });
});

describe('<welcome-screen>', () => {
    beforeEach(() => {
        localStorage.clear();
        mockPlatform = {kind: 'web', native: false, android: false, desktop: false};
        mockServer = '';
        mockSignIn.mockClear();
        jest.restoreAllMocks();
    });

    async function mount(probe) {
        jest.spyOn(api, 'probe').mockResolvedValue(probe);
        document.body.innerHTML = '<welcome-screen></welcome-screen>';
        await flush(); await flush();
        return document.querySelector('welcome-screen');
    }
    const dialog = el => el.querySelector('dialog');

    test('signs in; two-step asks for the code in the same form', async () => {
        const el = await mount({available: true, needsSetup: false});
        expect(dialog(el).hasAttribute('open')).toBe(true);
        expect(el.querySelector('form[data-form="sign-in"]')).not.toBeNull();
        expect(el.querySelector('[data-skip]')).not.toBeNull();
        const post = jest.spyOn(api, 'post')
            .mockRejectedValueOnce(new ApiError(401, 'Enter the 6-digit code from your authenticator app, or a backup code.', 'two-factor'))
            .mockResolvedValueOnce({token: 't', user: {id: 'u1', username: 'dj'}});
        const form = el.querySelector('form');
        form.elements.username.value = 'dj';
        form.elements.password.value = 'ride-the-col-42';
        form.dispatchEvent(new Event('submit', {bubbles: true, cancelable: true}));
        await flush(); await flush();
        expect(form.querySelector('[name="code"]')).not.toBeNull();
        expect(el.querySelector('.welcome__error').textContent).toMatch(/6-digit code/);
        form.querySelector('[name="code"]').value = '123456';
        form.dispatchEvent(new Event('submit', {bubbles: true, cancelable: true}));
        await flush(); await flush();
        expect(post.mock.calls[1]).toEqual(['/auth/login', {username: 'dj', password: 'ride-the-col-42', code: '123456'}, {token: null}]);
        expect(mockSignIn).toHaveBeenCalledWith({token: 't', user: {id: 'u1', username: 'dj'}});
        expect(dialog(el).hasAttribute('open')).toBe(false);
    });

    test('a wrong password says so and stays open', async () => {
        const el = await mount({available: true});
        jest.spyOn(api, 'post').mockRejectedValue(new ApiError(401, 'Wrong username or password.'));
        const form = el.querySelector('form');
        form.elements.username.value = 'dj';
        form.elements.password.value = 'nope-nope-nope';
        form.dispatchEvent(new Event('submit', {bubbles: true, cancelable: true}));
        await flush(); await flush();
        expect(el.querySelector('.welcome__error').textContent).toBe('Wrong username or password.');
        expect(dialog(el).hasAttribute('open')).toBe(true);
    });

    test('continue without an account: closed, and not again on this device', async () => {
        const el = await mount({available: true});
        el.querySelector('[data-skip]').click();
        expect(dialog(el).hasAttribute('open')).toBe(false);
        expect(localStorage.getItem(SKIPPED)).toBe('1');
        const again = await mount({available: true});
        expect(dialog(again).hasAttribute('open')).toBe(false);
        await again.reopen();                                         // the rider menu's button
        expect(dialog(again).hasAttribute('open')).toBe(true);
    });

    test('a new server: create the admin account, with the setup code when asked', async () => {
        const el = await mount({available: true, needsSetup: true, setupCode: true});
        expect(el.querySelector('form[data-form="setup"] [name="setupCode"]')).not.toBeNull();
        expect(el.textContent).toMatch(/first one becomes the admin/);
    });

    test('no server answering: no welcome, just ride', async () => {
        const el = await mount({available: false, offline: true});
        expect(dialog(el).hasAttribute('open')).toBe(false);
    });

    test('an app without a server: the address, then sign in', async () => {
        mockPlatform = {kind: 'android', native: true, android: true, desktop: false};
        const probe = jest.spyOn(api, 'probe').mockResolvedValue({available: true, needsSetup: false});
        document.body.innerHTML = '<welcome-screen></welcome-screen>';
        await flush(); await flush();
        const el = document.querySelector('welcome-screen');
        expect(el.querySelector('form[data-form="server"]')).not.toBeNull();
        expect(probe).not.toHaveBeenCalled();                         // nothing to ask yet
        const form = el.querySelector('form');
        form.elements.server.value = '192.168.1.116:8443';
        form.dispatchEvent(new Event('submit', {bubbles: true, cancelable: true}));
        await flush(); await flush();
        expect(mockServer).toBe('https://192.168.1.116:8443');
        expect(el.querySelector('form[data-form="sign-in"]')).not.toBeNull();
        expect(el.querySelector('.welcome__server').textContent).toMatch(/192\.168\.1\.116:8443/);
    });
});
