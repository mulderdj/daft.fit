/**
 * @jest-environment jsdom
 */
import '../training/fake-idb.js';
import { api, ApiError } from '../../src/account/api.js';
import '../../src/views/training/hr-thresholds.js';
import '../../src/views/rider-menu.js';

HTMLDialogElement.prototype.showModal ??= function() { this.setAttribute('open', ''); };
HTMLDialogElement.prototype.close ??= function() { this.removeAttribute('open'); };

const flush = () => new Promise(r => setTimeout(r, 0));

beforeEach(() => {
    localStorage.clear();
    jest.spyOn(api, 'probe').mockResolvedValue({available: true, needsSetup: false, signup: false});
});
afterEach(() => { jest.restoreAllMocks(); document.body.innerHTML = ''; });

async function accountTab() {
    document.body.innerHTML = '<rider-menu></rider-menu>';
    const el = document.querySelector('rider-menu');
    await el.open();
    el.tab = 'account';
    el.render();
    await flush();
    return el;
}

test('signing in with two-step: the form asks for the code, then sends it', async () => {
    const el = await accountTab();
    el.signedIn = jest.fn();
    const post = jest.spyOn(api, 'post')
        .mockRejectedValueOnce(new ApiError(401, 'Enter the 6-digit code from your authenticator app, or a backup code.', 'two-factor'))
        .mockResolvedValueOnce({token: 't', user: {id: 'u1', username: 'dj'}});
    const form = el.querySelector('form[data-form="login"]');
    form.elements.username.value = 'dj';
    form.elements.password.value = 'ride-the-col-42';
    form.dispatchEvent(new Event('submit', {bubbles: true, cancelable: true}));
    await flush();
    expect(form.querySelector('[name="code"]')).not.toBeNull();
    expect(el.signedIn).not.toHaveBeenCalled();
    expect(el.textContent).toMatch(/6-digit code/);

    form.querySelector('[name="code"]').value = '123456';
    form.dispatchEvent(new Event('submit', {bubbles: true, cancelable: true}));
    await flush();
    expect(post.mock.calls[1][1]).toEqual({username: 'dj', password: 'ride-the-col-42', code: '123456'});
    expect(el.signedIn).toHaveBeenCalledWith({token: 't', user: {id: 'u1', username: 'dj'}});
});

test('new passwords ask for 12 characters', async () => {
    const el = await accountTab();
    expect([...el.querySelectorAll('input[type="password"][autocomplete="new-password"]')].every(i => i.minLength === 12)).toBe(true);
});

test('Account > Two-step sign-in: off, setting up, backup codes, on', async () => {
    const el = await accountTab();
    el.$body.innerHTML = '<div data-k="two-factor"></div>';
    const box = () => el.$body.querySelector('[data-k="two-factor"]');
    const get = jest.spyOn(api, 'get').mockResolvedValue({enabled: false, required: false, backupCodesLeft: 0});
    await el.renderTwoFactor();
    expect(box().querySelector('[data-act="2fa-setup"]')).not.toBeNull();

    get.mockResolvedValue({enabled: false, required: true, backupCodesLeft: 0});
    await el.renderTwoFactor();
    expect(box().textContent).toMatch(/requires two-step sign-in/);

    await el.renderTwoFactor({setup: {secret: 'ABCD EFGH', uri: 'otpauth://totp/x?secret=ABCDEFGH'}});
    expect(box().querySelector('a').getAttribute('href')).toBe('otpauth://totp/x?secret=ABCDEFGH');
    expect(box().querySelector('.rm--key').textContent).toBe('ABCD EFGH');
    expect(box().querySelector('form[data-form="2fa-on"]')).not.toBeNull();

    await el.renderTwoFactor({backupCodes: ['aaaa-bbbb', 'cccc-dddd']});
    expect([...box().querySelectorAll('.rm--codes code')].map(c => c.textContent)).toEqual(['aaaa-bbbb', 'cccc-dddd']);

    get.mockResolvedValue({enabled: true, required: false, backupCodesLeft: 9});
    await el.renderTwoFactor();
    expect(box().textContent).toMatch(/9 backup codes left/);
    expect(box().querySelector('form[data-form="2fa-off"]')).not.toBeNull();
    get.mockResolvedValue({enabled: true, required: true, backupCodesLeft: 9});
    await el.renderTwoFactor();
    expect(box().querySelector('form[data-form="2fa-off"]')).toBeNull();            // required: can't switch off
});

test('a server with SETUP_CODE: the first account form asks for it', async () => {
    api.probe.mockResolvedValue({available: true, needsSetup: true, signup: true, setupCode: true});
    const el = await accountTab();
    expect(el.querySelector('form[data-form="register"] [name="setupCode"]')).not.toBeNull();
});
