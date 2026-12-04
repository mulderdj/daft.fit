/**
 * @jest-environment jsdom
 */
// Settings -> Server: the Android app's account server address.

let mockNative = true;
let mockDesktop = false;
jest.mock('../../src/platform/index.js', () => ({platform: {get android() { return mockNative && !mockDesktop; }, get desktop() { return mockDesktop; }, get native() { return mockNative; }}}));

const { api, normalizeOrigin, serverOrigin, setServerOrigin } = require('../../src/account/api.js');
require('../../src/views/server-address.js');

const flush = () => new Promise(r => setTimeout(r, 0));

function mount() {
    document.body.innerHTML = `<section class="settings__server" hidden><server-address></server-address></section>`;
    return document.querySelector('server-address');
}

beforeEach(() => { localStorage.clear(); localStorage.setItem('daftfit:legacy-server', 'on'); mockNative = true; mockDesktop = false; delete globalThis.soigneurDesktop; jest.restoreAllMocks(); });

describe('server address', () => {
    test('an address without a scheme becomes https', () => {
        expect(normalizeOrigin('192.168.1.20:8443')).toBe('https://192.168.1.20:8443');
        expect(normalizeOrigin(' https://soigneur.example/ ')).toBe('https://soigneur.example');
        expect(normalizeOrigin('')).toBe('');
        expect(() => normalizeOrigin('ftp://x')).toThrow();
    });

    test('saved on the phone; empty goes back to the default', () => {
        expect(setServerOrigin('10.0.0.5:8443')).toBe('https://10.0.0.5:8443');
        expect(serverOrigin()).toBe('https://10.0.0.5:8443');
        setServerOrigin('');
        expect(serverOrigin()).toBe('');
    });

    test('the app shows the section, saves, and checks the server', async () => {
        const probe = jest.spyOn(api, 'probe').mockResolvedValue({available: true});
        const el = mount();
        expect(el.closest('section').hidden).toBe(false);
        const changed = jest.fn();
        window.addEventListener('account:server-changed', changed);
        el.querySelector('input').value = '192.168.1.30:8443';
        el.querySelector('form').dispatchEvent(new Event('submit', {cancelable: true}));
        await flush();
        expect(localStorage.getItem('soigneur:server-origin')).toBe('https://192.168.1.30:8443');
        expect(changed).toHaveBeenCalled();
        expect(probe).toHaveBeenCalledWith(true);
        expect(el.textContent).toMatch(/Connected/);
    });

    test('the desktop app: the address lives in its main process (preload bridge)', async () => {
        mockDesktop = true;
        const saved = [];
        globalThis.soigneurDesktop = {server: async () => 'https://192.168.1.116:8443', setServer: async v => { saved.push(v); return 'https://10.0.0.5:8443'; }};
        jest.spyOn(api, 'probe').mockResolvedValue({available: true});
        const el = mount();
        await flush();
        expect(el.closest('section').hidden).toBe(false);
        expect(el.querySelector('input').value).toBe('https://192.168.1.116:8443');
        el.querySelector('input').value = '10.0.0.5:8443';
        el.querySelector('form').dispatchEvent(new Event('submit', {cancelable: true}));
        await flush();
        expect(saved).toEqual(['10.0.0.5:8443']);
        expect(el.querySelector('input').value).toBe('https://10.0.0.5:8443');
        expect(localStorage.getItem('soigneur:server-origin')).toBeNull();   // not the Android place
    });

    test('a browser does not show it', () => {
        mockNative = false;
        const el = mount();
        expect(el.closest('section').hidden).toBe(true);
        expect(el.innerHTML).toBe('');
    });
});

describe('the desktop app and a server it does not trust yet', () => {
    const FP = '6B:93:00:59:5B:9C:DF:9A:4B:D8:D4:E9:00:35:01:54:2A:65:BF:4E:D6:7A:A1:5F:46:F7:12:1A:AA:D5:D2:A6';
    const reply = (status, body) => ({ok: status < 300, status, headers: new Headers({'content-type': 'application/json'}), json: async () => body});

    afterEach(() => { delete globalThis.fetch; });

    test('the check tells an untrusted certificate and an unreachable server apart from "not a server"', async () => {
        globalThis.fetch = jest.fn()
            .mockResolvedValueOnce(reply(502, {reason: 'untrusted-certificate', fingerprint: FP, subject: 'CN=Caddy Root'}))
            .mockResolvedValueOnce(reply(502, {reason: 'unreachable', error: 'x'}))
            .mockResolvedValueOnce(reply(502, {error: 'something else'}));
        expect(await api.probe(true)).toEqual({available: false, untrusted: {fingerprint: FP, subject: 'CN=Caddy Root'}});
        expect(await api.probe(true)).toEqual({available: false, offline: true});
        expect(await api.probe(true)).toEqual({available: false});
    });

    test('shows the fingerprint; trusting it connects', async () => {
        mockDesktop = true;
        const trusted = [];
        globalThis.soigneurDesktop = {server: async () => 'https://192.168.1.116:8443', setServer: async v => v, trustRoot: async fp => { trusted.push(fp); return true; }};
        jest.spyOn(api, 'probe')
            .mockResolvedValueOnce({available: false, untrusted: {fingerprint: FP, subject: 'CN=Caddy Root'}})
            .mockResolvedValueOnce({available: true});
        const el = mount();
        await flush(); await flush();
        const dlg = document.querySelector('#dialog--confirm');
        expect(dlg.textContent).toMatch('6B:93:00:59 5B:9C:DF:9A');
        dlg.querySelector('[data-confirm="ok"]').click();
        await el.ready;
        expect(trusted).toEqual([FP]);
        expect(el.textContent).toMatch(/Connected/);
    });

    test('not trusting it: the app says so and stays away', async () => {
        mockDesktop = true;
        globalThis.soigneurDesktop = {server: async () => 'https://192.168.1.116:8443', setServer: async v => v, trustRoot: jest.fn()};
        jest.spyOn(api, 'probe').mockResolvedValue({available: false, untrusted: {fingerprint: FP}});
        const el = mount();
        await flush(); await flush();
        document.querySelector('#dialog--confirm [data-confirm="cancel"]').click();
        await el.ready;
        expect(globalThis.soigneurDesktop.trustRoot).not.toHaveBeenCalled();
        expect(el.textContent).toMatch(/isn't trusted on this device/);
    });
});
