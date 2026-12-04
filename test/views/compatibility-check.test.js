/**
 * @jest-environment jsdom
 */
// The banner waits for the platform's patch: in the Android app, Bluetooth
// is put in place by it (src/platform/android/bluetooth.js), after the page's
// elements are already on the page.

let mockPatch = () => {};
jest.mock('../../src/platform/index.js', () => ({
    platform: {kind: 'android', native: true, android: true, desktop: false},
    startPlatform: () => Promise.resolve().then(() => mockPatch()),
}));

const { xf } = require('../../src/functions.js');
require('../../src/views/data-views.js');

const flush = () => new Promise(r => setTimeout(r, 0));

beforeEach(() => {
    delete navigator.bluetooth;
    sessionStorage.clear();
    document.body.className = '';
    Object.defineProperty(window, 'isSecureContext', {value: true, configurable: true});
});

test('no red banner when the patch brings Bluetooth after the element appears', async () => {
    mockPatch = () => Object.defineProperty(navigator, 'bluetooth', {value: {}, configurable: true});
    document.body.innerHTML = '<compatibility-check></compatibility-check>';
    await flush();
    expect(document.querySelector('#compatibility--cont')).toBeNull();
});

test('still a banner where there is no Bluetooth at all', async () => {
    mockPatch = () => {};
    document.body.innerHTML = '<compatibility-check></compatibility-check>';
    await flush();
    expect(document.querySelector('#compatibility--cont')?.dataset.kind).toBe('browser');
});

test('scopes BLE banner to Ride & Settings pages, hides for coach accounts, and supports dismissal', async () => {
    mockPatch = () => {};
    document.body.innerHTML = `
        <compatibility-check></compatibility-check>
        <div id="home-page" class="page active" page="home"></div>
        <div id="training-page" class="page" page="training"></div>
        <div id="settings-page" class="page" page="settings"></div>`;
    await flush();
    expect(document.querySelector('#compatibility--cont')).not.toBeNull();

    // Moving to Feed hides the BLE banner
    document.querySelector('#home-page').classList.remove('active');
    document.querySelector('#training-page').classList.add('active');
    xf.dispatch('db:page', {page: 'training'});
    expect(document.querySelector('#compatibility--cont')).toBeNull();

    // Moving to Settings shows it again
    document.querySelector('#training-page').classList.remove('active');
    document.querySelector('#settings-page').classList.add('active');
    xf.dispatch('db:page', {page: 'settings'});
    expect(document.querySelector('#compatibility--cont')).not.toBeNull();

    // Coach accounts never see the BLE banner
    document.body.classList.add('role-coach');
    window.dispatchEvent(new Event('riders:changed'));
    expect(document.querySelector('#compatibility--cont')).toBeNull();

    // Athlete dismissing the banner hides it for the session
    document.body.classList.remove('role-coach');
    window.dispatchEvent(new Event('riders:changed'));
    expect(document.querySelector('#compatibility--cont')).not.toBeNull();
    document.querySelector('[data-compat-dismiss]').click();
    expect(document.querySelector('#compatibility--cont')).toBeNull();
});
