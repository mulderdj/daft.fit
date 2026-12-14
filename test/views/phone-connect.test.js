/**
 * @jest-environment jsdom
 */
import '../training/fake-idb.js';
import { readFileSync } from 'node:fs';
import { generateSecretKey, getPublicKey } from 'nostr-tools/pure';
import { xf } from '../../src/functions.js';
import { createPhonePairing } from '../../src/daft-protocol/pairing-v2.ts';
import { blobErrorMessage, blobMessages, sha256Hex } from '../../src/daft-protocol/blob-sync.ts';
import { createDeviceKeyStore, createPairedPhoneStore, createReplicaStore, memoryKeyValue } from '../../src/daft-backend/device-sync.js';
import { COPY, ERROR_COPY, ago, copiedSummary, errorCopy, filesProgress, filesSummary, spacedCode, timeLeft } from '../../src/views/phone-connect-copy.js';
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
function fakeBridge(pairing, {connectResult = null, files = {}, dropOnFile = false} = {}) {
    const listeners = new Set();
    const b = {calls: {connect: [], closed: [], requests: []}, pendingLink: null, channel: null, hello: null};
    const toComputer = msg => setTimeout(() => listeners.forEach(fn => fn({id: 'p1', type: 'message', data: JSON.stringify(msg)})));
    Object.assign(b, {
        async connect(pin) { b.calls.connect.push(pin); return connectResult ?? {ok: true, id: 'p1'}; },
        async send(_id, text) {
            const msg = JSON.parse(text);
            if(msg.type === 'hello') { b.shown = pairing.receiveHello(msg); return true; }
            const req = b.channel.open(msg);
            b.calls.requests.push(req.type);
            if(req.type === 'req') toComputer(b.channel.seal({type: 'snapshot', rider: riderPubkey, cursor: 1,
                collections: {rides: {records: [{id: 'r1', updatedAt: 1, data: {}}]}}}));
            // a ride's file: in chunks, or why not; or the phone goes away
            if(req.type === 'blob-req') {
                if(dropOnFile) setTimeout(() => listeners.forEach(fn => fn({id: 'p1', type: 'closed'})));
                else if(files[req.ride] === 'silent') { /* never answers */ }
                else if(typeof files[req.ride] === 'string') toComputer(b.channel.seal(blobErrorMessage(req.ride, files[req.ride])));
                else if(files[req.ride]) for(const m of blobMessages({ride: req.ride, bytes: files[req.ride], chunkBytes: 64})) toComputer(b.channel.seal(m));
                else toComputer(b.channel.seal(blobErrorMessage(req.ride, 'not-found')));
            }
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

    test('ride files, in plain words', () => {
        expect(filesSummary(null)).toBe('');
        expect(filesSummary({fetched: [], failed: []})).toBe('');
        expect(filesSummary({fetched: ['a', 'b'], failed: []})).toBe('Copied the files of 2 rides, for the full ride analysis.');
        expect(filesSummary({fetched: ['a'], failed: [{ride: 'b', code: 'not-found'}, {ride: 'c', code: 'too-large'}, {ride: 'd', code: 'too-large'}, {ride: 'e', code: 'hash-mismatch'}]}))
            .toBe('Copied the files of 1 ride, for the full ride analysis. 1 ride has no file on your phone. 2 ride files are too large to copy (over 16 MB). 1 ride file couldn\'t be copied this time. Connect again to try again.');
        expect(filesProgress(0, 0)).toBe(COPY.copyingFiles);
        expect(filesProgress(2, 12)).toBe('Copying ride files: 3 of 12…');
        expect(filesProgress(12, 12)).toBe('Copying ride files: 12 of 12…');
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
        // the phone had no file for r1: said so, and the copy still counts
        expect(el.querySelector('[data-pc-files]').textContent).toBe('1 ride has no file on your phone.');
        await until(() => bridge.calls.closed.length === 1, 'connection closed after the copy');
        expect(bridge.calls.requests).toEqual(['req', 'blob-req', 'close']);

        click(el, 'done');
        expect(screen(el)).toBe('start');
        expect(el.querySelector('.rm--row')).toBeNull();   // this profile's phone is in <your-phone>
        const [p] = s.phones.list();
        s.phones.update(p.rider, {profile: 'someone-else'});
        el.render();
        expect(el.querySelector('.rm--row').textContent).toMatch(/^\s*Phone [0-9A-F]{4} [0-9A-F]{4}, copied just now/);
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

    test('visibilitychange (hidden) and db:page stop scan tracks, clear timer, and detach video', async () => {
        const phone = newPhone();
        const el = mount({bridge: fakeBridge(phone)});
        const track1 = {stop: jest.fn()};
        const track2 = {stop: jest.fn()};
        let nextTrack = track1;
        Object.defineProperty(navigator, 'mediaDevices', {
            value: {getUserMedia: async () => ({getTracks: () => [nextTrack]})},
            configurable: true,
        });
        HTMLMediaElement.prototype.play = () => Promise.resolve();

        await el.startScan();
        const video = el.querySelector('video');
        expect(screen(el)).toBe('scan');
        expect(video.srcObject).not.toBeNull();
        expect(el.scanTimer).not.toBeNull();

        Object.defineProperty(document, 'hidden', {value: true, configurable: true});
        document.dispatchEvent(new Event('visibilitychange'));
        expect(track1.stop).toHaveBeenCalledTimes(1);
        expect(video.srcObject).toBeNull();
        expect(el.scanTimer).toBeNull();
        expect(screen(el)).toBe('start');

        Object.defineProperty(document, 'hidden', {value: false, configurable: true});
        nextTrack = track2;
        await el.startScan();
        expect(screen(el)).toBe('scan');
        xf.dispatch('db:page', 'ride');
        expect(track2.stop).toHaveBeenCalledTimes(1);
        expect(el.scanTimer).toBeNull();
        expect(screen(el)).toBe('start');
    });
});

describe('<phone-connect>: ride files', () => {
    async function pairAndCopy({files, dropOnFile = false, s = stores(), before} = {}) {
        const phone = newPhone();
        const bridge = fakeBridge(phone, {files, dropOnFile});
        const el = mount({bridge, s});
        paste(el, phone.uri);
        click(el, 'connect');
        await until(() => screen(el) === 'code', 'code screen');
        before?.(el, bridge);
        bridge.approve();
        return {el, bridge, s};
    }

    test('after the rides, their files: fetched before hanging up, checked and kept', async () => {
        const bytes = Uint8Array.from({length: 300}, (_, i) => i & 0xff);
        const {el, bridge, s} = await pairAndCopy({files: {r1: bytes}});
        await until(() => screen(el) === 'done', 'done');
        expect(el.textContent).toContain('Copied 1 ride.');
        expect(el.querySelector('[data-pc-files]').textContent).toBe('Copied the files of 1 ride, for the full ride analysis.');
        await until(() => bridge.calls.closed.length === 1, 'closed');
        expect(bridge.calls.requests).toEqual(['req', 'blob-req', 'close']);
        const kept = await s.replica.view.rideFile(riderPubkey, 'r1');
        expect(Array.from(kept.bytes)).toEqual(Array.from(bytes));
        expect(kept.sha256).toBe(sha256Hex(bytes));
    });

    test('a file over the size limit is named as such; the rides are still copied', async () => {
        const {el, s} = await pairAndCopy({files: {r1: 'too-large'}});
        await until(() => screen(el) === 'done', 'done');
        expect(el.textContent).toContain('Copied 1 ride.');
        expect(el.querySelector('[data-pc-files]').textContent).toBe('1 ride file is too large to copy (over 16 MB).');
        expect(await s.replica.view.rideFileStatus(riderPubkey, 'r1')).toBe('missing');
        expect((await s.replica.view.list(riderPubkey, 'rides')).map(r => r.id)).toEqual(['r1']);
    });

    test('the phone goes away while a file comes: no error screen, the rides stay, the summary says to try again', async () => {
        const {el, s} = await pairAndCopy({dropOnFile: true});
        await until(() => screen(el) === 'done', 'done');
        expect(el.querySelector('[role="alert"]')).toBeNull();
        expect(el.textContent).toContain('Copied 1 ride.');
        expect(el.querySelector('[data-pc-files]').textContent).toBe('1 ride file couldn\'t be copied this time. Connect again to try again.');
        expect((await s.replica.view.list(riderPubkey, 'rides')).map(r => r.id)).toEqual(['r1']);
    });

    test('the rider stops the files: done straight away, the rides stay', async () => {
        // a phone that never answers the file request: Stop ends the wait
        const {el, bridge, s} = await pairAndCopy({files: {r1: 'silent'}});
        await until(() => el.querySelector('[data-pc-act="stop-files"]'), 'the files screen');
        expect(el.querySelector('[data-pc-files]').textContent).toMatch(/^Copying ride files/);
        click(el, 'stop-files');
        await until(() => screen(el) === 'done', 'done');
        expect(el.textContent).toContain('Copied 1 ride.');
        expect(el.querySelector('[data-pc-files]').textContent).toBe('1 ride file couldn\'t be copied this time. Connect again to try again.');
        await until(() => bridge.calls.closed.length === 1, 'closed');
        expect((await s.replica.view.list(riderPubkey, 'rides')).map(r => r.id)).toEqual(['r1']);
    });
});
