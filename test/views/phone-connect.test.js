/**
 * @jest-environment jsdom
 */
import '../training/fake-idb.js';
import { readFileSync } from 'node:fs';
import { generateSecretKey, getPublicKey } from 'nostr-tools/pure';
import { xf } from '../../src/functions.js';
import { createPhonePairing } from '../../src/daft-protocol/pairing-v2.ts';
import { createDeviceKeyStore, createPairedPhoneStore, createReplicaStore, memoryKeyValue } from '../../src/daft-backend/device-sync.js';
import { COPY, ERROR_COPY, ago, copiedSummary, errorCopy, spacedCode, timeLeft } from '../../src/views/phone-connect-copy.js';
import '../../src/views/phone-connect.js';
import jsQR from 'jsqr';

jest.mock('jsqr', () => jest.fn(() => null));

const riderPubkey = getPublicKey(generateSecretKey());
const tick = () => new Promise((r) => setTimeout(r, 0));
async function until(cond, label = 'condition') {
    for(let i = 0; i < 200; i++) { if(cond()) return; await tick(); }
    throw new Error(`timed out waiting for ${label}`);
}

function stores() {
    const m = new Map();
    const storage = {getItem: k => m.get(k) ?? null, setItem: (k, v) => m.set(k, v), removeItem: k => m.delete(k)};
    return {deviceKeys: createDeviceKeyStore(storage), phones: createPairedPhoneStore(storage), replica: createReplicaStore({kv: memoryKeyValue()})};
}

const newPhone = () => createPhonePairing({certificateFingerprint: crypto.getRandomValues(new Uint8Array(32)), hosts: ['192.168.1.20'], port: 48731, riderPubkey});

/** the desktop bridge, wired to a phone running the real pairing v2; approval is the test's to give */
function fakeBridge(pairing, {connectResult = null} = {}) {
    const listeners = new Set();
    const b = {calls: {connect: [], closed: []}, pendingLink: null, channel: null, hello: null};
    const toComputer = msg => setTimeout(() => listeners.forEach(fn => fn({id: 'p1', type: 'message', data: JSON.stringify(msg)})));
    Object.assign(b, {
        async connect(pin) { b.calls.connect.push(pin); return connectResult ?? {ok: true, id: 'p1'}; },
        async send(_id, text) {
            const msg = JSON.parse(text);
            if(msg.type === 'hello') { b.shown = pairing.receiveHello(msg); return true; }
            const req = b.channel.open(msg);
            if(req.type === 'req') toComputer(b.channel.seal({type: 'snapshot', rider: riderPubkey, cursor: 1,
                collections: {rides: {records: [{id: 'r1', updatedAt: 1, data: {}}]}}}));
            return true;
        },
        async close(id) { b.calls.closed.push(id); return true; },
        onEvent(fn) { listeners.add(fn); return () => listeners.delete(fn); },
        async takeLink() { const l = b.pendingLink; b.pendingLink = null; return l; },
        onLink(fn) { b.linkFn = fn; return () => { b.linkFn = null; }; },
        approve() { const r = pairing.approve(); b.channel = r.channel; toComputer(r.frame); },
        deny() { pairing.deny(); toComputer({type: 'error', code: 'not-allowed'}); },
    });
    return b;
}

function mount({bridge = null, s = stores()} = {}) {
    const el = document.createElement('phone-connect');
    el.bridge = bridge;
    el.stores = s;
    document.body.append(el);
    return el;
}
const screen = el => el.querySelector('[data-pc-screen]').dataset.pcScreen;
const click = (el, act) => el.querySelector(`[data-pc-act="${act}"]`).click();
function paste(el, text) {
    click(el, 'paste');
    el.querySelector('input[name="link"]').value = text;
    el.querySelector('form[data-pc-form="paste"]').dispatchEvent(new Event('submit', {cancelable: true, bubbles: true}));
}

afterEach(() => { document.body.innerHTML = ''; });

describe('phone-connect copy', () => {
    const allText = [...Object.values(ERROR_COPY).flatMap(c => Object.values(c)), ...Object.values(COPY)].join('\n');

    test('every failure code has an explanation', () => {
        const src = readFileSync(require.resolve('../../src/daft-protocol/pairing-v2.ts'), 'utf8');
        const union = src.slice(src.indexOf('export type PairingErrorCode'), src.indexOf('export class PairingError'));
        const codes = [...union.matchAll(/"([a-z-]+)"/g)].map(m => m[1]);
        expect(codes).toEqual(expect.arrayContaining(['expired', 'used', 'proof-rejected', 'tampered', 'out-of-order', 'not-allowed',
            'unsupported-version', 'bad-link', 'bad-message', 'closed', 'unreachable', 'pin-mismatch', 'unavailable']));
        for(const code of [...codes, 'unknown']) {
            const c = ERROR_COPY[code];
            expect(c && c.title && c.detail && c.retry).toBeTruthy();
        }
        expect(errorCopy('no-such-code')).toBe(ERROR_COPY.unknown);
        expect(errorCopy(undefined)).toBe(ERROR_COPY.unknown);
    });

    test('plain language: no technical terms, no emoji', () => {
        expect(allText).not.toMatch(/nostr|pubkey|public key|private key|\bnip|relay|epoch|certificate|fingerprint|websocket|wss|\btls\b|\bhex\b|nsec|encrypt|token|transcript|hmac|aead|ecdh|schnorr|protocol|handshake|\bpin\b|\bv1\b|\bv2\b|uri\b|error code/i);
        expect(allText).not.toMatch(/\p{Extended_Pictographic}/u);
        for(const c of Object.values(ERROR_COPY)) expect(c.detail).toMatch(/\.$/);
    });

    test('helpers', () => {
        expect(spacedCode('123456')).toBe('123 456');
        expect(timeLeft(30)).toBe('less than a minute');
        expect(timeLeft(70)).toBe('about a minute');
        expect(timeLeft(170)).toBe('about 3 minutes');
        expect(copiedSummary({rides: {upserted: ['a', 'b']}, workouts: {upserted: ['w']}, plan: {upserted: []}})).toBe('Copied 2 rides and 1 workout.');
        expect(copiedSummary({rides: {upserted: ['a']}, workouts: {upserted: ['w', 'x']}, plan: {upserted: ['p']}})).toBe('Copied 1 ride, 2 workouts and 1 planned session.');
        expect(copiedSummary({})).toBe('Everything on this computer is up to date.');
        expect(ago(undefined)).toBe('not yet');
        expect(ago(1000, 1000 + 30_000)).toBe('just now');
        expect(ago(0 + 1, 1 + 5 * 60_000)).toBe('5 minutes ago');
        expect(ago(1, 1 + 26 * 3600_000)).toBe('yesterday');
    });
});

describe('<phone-connect>', () => {
    test('in a web browser: explains the desktop app is needed, offers nothing that can\'t work', () => {
        const el = mount({bridge: null});
        expect(screen(el)).toBe('start');
        expect(el.querySelector('[data-pc-error="unavailable"]').textContent).toBe(ERROR_COPY.unavailable.detail);
        expect(el.querySelector('[data-pc-act="scan"]')).toBeNull();
        expect(el.querySelector('[data-pc-act="paste"]')).toBeNull();
    });

    test('start: scan and paste side by side', () => {
        const el = mount({bridge: fakeBridge(newPhone())});
        expect(el.textContent).toContain(COPY.heading);
        expect(el.textContent).toContain(COPY.intro);
        expect(el.querySelector('[data-pc-act="scan"]').textContent).toBe(COPY.scan);
        expect(el.querySelector('[data-pc-act="paste"]').textContent).toBe(COPY.paste);
    });

    test('paste, confirm, check the numbers, Allow on the phone, done; then the phone is listed and can be forgotten', async () => {
        const phone = newPhone();
        const bridge = fakeBridge(phone);
        const s = stores();
        const el = mount({bridge, s});

        paste(el, `  ${phone.uri}  `);
        expect(screen(el)).toBe('preview');
        expect(el.textContent).toContain(COPY.confirmHeading);
        expect(el.textContent).toContain('192.168.1.20');
        expect(el.textContent).toContain(COPY.access);
        expect(el.textContent).toMatch(/The code works for about 3 minutes\./);
        expect(bridge.calls.connect).toEqual([]);   // nothing connects before the rider says so

        click(el, 'connect');
        await until(() => screen(el) === 'code', 'code screen');
        const shown = el.querySelector('.pc--code').textContent;
        expect(shown).toBe(spacedCode(bridge.shown.code));
        expect(bridge.shown.deviceName).toMatch(/^daft\.fit on /);
        expect(el.textContent).toContain(COPY.codeHelp);

        bridge.approve();
        await until(() => screen(el) === 'done', 'done');
        expect(el.textContent).toContain('Copied 1 ride.');
        await until(() => bridge.calls.closed.length === 1, 'connection closed after the copy');

        click(el, 'done');
        expect(screen(el)).toBe('start');
        const row = el.querySelector('.rm--row');
        expect(row.textContent).toMatch(/^\s*Phone [0-9A-F]{4} [0-9A-F]{4}, copied just now/);
        el.querySelector('[data-pc-act="forget"]').click();
        expect(el.querySelector('.rm--row')).toBeNull();
        expect(s.phones.list()).toEqual([]);
    });

    test('cancel while the numbers show: back to start, connection closed', async () => {
        const phone = newPhone();
        const bridge = fakeBridge(phone);
        const el = mount({bridge});
        paste(el, phone.uri);
        click(el, 'connect');
        await until(() => screen(el) === 'code');
        click(el, 'cancel');
        expect(screen(el)).toBe('start');
        await until(() => bridge.calls.closed.length === 1, 'closed');
    });

    test('the rider taps Don\'t allow', async () => {
        const phone = newPhone();
        const bridge = fakeBridge(phone);
        const el = mount({bridge});
        paste(el, phone.uri);
        click(el, 'connect');
        await until(() => screen(el) === 'code');
        bridge.deny();
        await until(() => screen(el) === 'error');
        expect(el.querySelector('[data-pc-error]').dataset.pcError).toBe('not-allowed');
        expect(el.textContent).toContain(ERROR_COPY['not-allowed'].title);
        click(el, 'retry');
        expect(screen(el)).toBe('start');
    });

    test('connection failures show their own screens', async () => {
        for(const code of ['pin-mismatch', 'unreachable']) {
            const phone = newPhone();
            const el = mount({bridge: fakeBridge(phone, {connectResult: {ok: false, code}})});
            paste(el, phone.uri);
            click(el, 'connect');
            await until(() => screen(el) === 'error', code);
            expect(el.querySelector('[data-pc-error]').dataset.pcError).toBe(code);
            expect(el.querySelector('[role="alert"] h4').textContent).toBe(ERROR_COPY[code].title);
            el.remove();
        }
    });

    test('bad pastes show their screens', () => {
        const phone = newPhone();
        const el = mount({bridge: fakeBridge(phone)});
        for(const [text, code] of [['hello', 'not-a-pairing-link'], [phone.uri + '&x=1', 'bad-link'], [phone.uri.replace('v=2', 'v=7'), 'unsupported-version']]) {
            paste(el, text);
            expect(el.querySelector('[data-pc-error]').dataset.pcError).toBe(code);
            click(el, 'retry');
        }
    });

    test('every failure code renders its explanation', () => {
        const el = mount({bridge: fakeBridge(newPhone())});
        for(const code of Object.keys(ERROR_COPY)) {
            el.onStatus({state: 'failed', code});
            expect(el.querySelector('[role="alert"] h4').textContent).toBe(ERROR_COPY[code].title);
            expect(el.querySelector('[role="alert"] p').textContent).toBe(ERROR_COPY[code].detail);
            expect(el.querySelector('[data-pc-act="retry"]').textContent).toBe(ERROR_COPY[code].retry);
        }
    });

    test('an older (v1) link is refused: unsupported-version, nothing else happens', () => {
        const bridge = fakeBridge(newPhone());
        const el = mount({bridge});
        const v1 = 'daftfit://pair?v=1&pk=' + 'a'.repeat(64) + '&nonce=' + 'b'.repeat(32) + '&relay=wss%3A%2F%2Fr.example&mode=full&exp=' + (Math.floor(Date.now() / 1000) + 60);
        const got = [];
        xf.sub('daft:pair-legacy', d => got.push(d));
        paste(el, v1);
        expect(screen(el)).toBe('error');
        expect(el.querySelector('[data-pc-error]').dataset.pcError).toBe('unsupported-version');
        expect(el.querySelector('[data-pc-act="legacy"]')).toBeNull();
        expect(got).toEqual([]);
        expect(bridge.calls.connect).toEqual([]);
    });

    test('a link the OS opened the app with shows the preview; nothing connects by itself', async () => {
        const phone = newPhone();
        const bridge = fakeBridge(phone);
        bridge.pendingLink = phone.uri;
        const el = mount({bridge});
        await until(() => screen(el) === 'preview', 'preview from the OS link');
        expect(bridge.calls.connect).toEqual([]);
        bridge.linkFn('daftfit://pair?v=2&nope=1');
        expect(el.querySelector('[data-pc-error]').dataset.pcError).toBe('bad-link');
        el.remove();
        expect(bridge.linkFn).toBeNull();
    });

    test('no camera, or camera not allowed: straight to Paste link, saying why', async () => {
        const el = mount({bridge: fakeBridge(newPhone())});
        Object.defineProperty(navigator, 'mediaDevices', {value: undefined, configurable: true});
        await el.startScan();
        expect(screen(el)).toBe('paste');
        expect(el.textContent).toContain(COPY.noCamera);
        Object.defineProperty(navigator, 'mediaDevices', {value: {getUserMedia: () => Promise.reject(Object.assign(new Error('x'), {name: 'NotAllowedError'}))}, configurable: true});
        click(el, 'cancel');
        await el.startScan();
        expect(el.textContent).toContain(COPY.cameraBlocked);
    });

    test('a scanned code goes through jsQR to the preview', async () => {
        const phone = newPhone();
        const el = mount({bridge: fakeBridge(phone)});
        const track = {stop: jest.fn()};
        Object.defineProperty(navigator, 'mediaDevices', {value: {getUserMedia: async () => ({getTracks: () => [track]})}, configurable: true});
        HTMLMediaElement.prototype.play = () => Promise.resolve();
        Object.defineProperty(HTMLVideoElement.prototype, 'readyState', {get: () => 4, configurable: true});
        Object.defineProperty(HTMLVideoElement.prototype, 'videoWidth', {get: () => 4, configurable: true});
        Object.defineProperty(HTMLVideoElement.prototype, 'videoHeight', {get: () => 4, configurable: true});
        HTMLCanvasElement.prototype.getContext = () => ({drawImage() {}, getImageData: (_x, _y, w, h) => ({data: new Uint8ClampedArray(w * h * 4), width: w, height: h})});
        jsQR.mockReturnValueOnce({data: 'https://example.org/not-ours'}).mockReturnValue({data: phone.uri});
        jest.useFakeTimers();
        await el.startScan();
        expect(screen(el)).toBe('scan');
        jest.advanceTimersByTime(300);
        expect(screen(el)).toBe('scan');          // a code that isn't daft.fit's: keep looking
        jest.advanceTimersByTime(300);
        jest.useRealTimers();
        expect(jsQR).toHaveBeenCalledTimes(2);
        expect(jsQR.mock.calls[0].slice(1, 3)).toEqual([4, 4]);
        expect(screen(el)).toBe('preview');
        expect(track.stop).toHaveBeenCalled();
    });
});
