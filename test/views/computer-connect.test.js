/**
 * @jest-environment jsdom
 */
import { HOST_COPY, HOST_ERROR_COPY, allowQuestion, sentSummary, mergeChanged, copiedSummary } from '../../src/views/phone-connect-copy.js';
import '../../src/views/computer-connect.js';
import '../../src/views/phone-connect.js';

const tick = () => new Promise((r) => setTimeout(r, 0));
async function until(cond, label = 'condition') {
    for(let i = 0; i < 200; i++) { if(cond()) return; await tick(); }
    throw new Error(`timed out waiting for ${label}`);
}

const URI = 'daftfit://pair?v=2&h=192.168.1.20&p=48731&fp=q83vEjRWeJCrze8SNFZ4kKvN7xI0VniQq83vEjRWeJA&pk=q83vEjRWeJCrze8SNFZ4kKvN7xI0VniQq83vEjRWeJA&t=q83vEjRWeJCrze8SNFZ4kA&exp=1999999999&m=view';

/** a phone host the test drives: start/allow/deny/cancel are recorded */
function fakeHost() {
    const h = {calls: [], status: null};
    h.make = (onStatus) => { h.status = onStatus; return h.api; };
    h.api = {
        start: async () => { h.calls.push('start'); h.status({state: 'showing', uri: URI, expiresAt: Math.floor(Date.now() / 1000) + 170}); return URI; },
        allow: async () => { h.calls.push('allow'); h.status({state: 'allowed'}); },
        deny: async () => { h.calls.push('deny'); h.status({state: 'denied'}); },
        cancel: async () => { h.calls.push('cancel'); h.status({state: 'cancelled'}); },
    };
    return h;
}

function mount(h = fakeHost()) {
    const el = document.createElement('computer-connect');
    el.makeHost = h.make;
    document.body.append(el);
    return {el, h};
}
const screen = el => el.querySelector('[data-cc-screen]').dataset.ccScreen;
const click = (el, act) => el.querySelector(`[data-cc-act="${act}"]`).click();

afterEach(() => { document.body.innerHTML = ''; });

describe('connect a computer: copy', () => {
    const all = [...Object.values(HOST_ERROR_COPY).flatMap(c => Object.values(c)), ...Object.values(HOST_COPY)].join('\n');
    test('plain language: no technical terms, no emoji', () => {
        expect(all).not.toMatch(/nostr|pubkey|public key|private key|\bnip|relay|epoch|certificate|fingerprint|websocket|wss|\btls\b|\bhex\b|nsec|encrypt|token|transcript|hmac|aead|ecdh|schnorr|protocol|handshake|\bpin\b|\bv1\b|\bv2\b|uri\b|error code|permission|keystore|server|port\b|\bip\b/i);
        expect(all).not.toMatch(/\p{Extended_Pictographic}/u);
        for(const c of Object.values(HOST_ERROR_COPY)) expect(c.detail).toMatch(/\.$/);
    });
    test('helpers', () => {
        expect(allowQuestion('daft.fit on Linux')).toBe('Allow daft.fit on Linux to see your rides?');
        expect(sentSummary({rides: 12, workouts: 3, profile: 1}, 'daft.fit on Linux')).toBe('Sent 12 rides and 3 workouts to daft.fit on Linux.');
        expect(sentSummary({rides: 1})).toBe('Sent 1 ride.');
        expect(sentSummary({profile: 1})).toBe('Everything was already on the computer.');
        expect(copiedSummary(mergeChanged(mergeChanged(null, {rides: {upserted: ['a']}}), {rides: {upserted: ['b']}, workouts: {upserted: ['w']}})))
            .toBe('Copied 2 rides and 1 workout.');
    });
});

describe('<computer-connect>', () => {
    test('show the code: a QR code, the link to copy, how long it works', async () => {
        const {el, h} = mount();
        expect(screen(el)).toBe('start');
        expect(el.textContent).toContain(HOST_COPY.intro);
        click(el, 'show');
        await until(() => screen(el) === 'showing');
        expect(h.calls).toEqual(['start']);
        expect(el.querySelector('.cc--qr svg')).not.toBeNull();
        expect(el.querySelector('input[name="link"]').value).toBe(URI);
        expect(el.textContent).toMatch(/The code works for about 3 minutes\./);
        expect(el.textContent).toContain(HOST_COPY.scanHelp);
    });

    test('copy link', async () => {
        const writes = [];
        Object.defineProperty(navigator, 'clipboard', {value: {writeText: async (t) => { writes.push(t); }}, configurable: true});
        const {el} = mount();
        click(el, 'show');
        await until(() => screen(el) === 'showing');
        click(el, 'copy');
        await until(() => el.textContent.includes(HOST_COPY.copied));
        expect(writes).toEqual([URI]);
    });

    test('the computer connects: the question, the numbers, Allow; then what was sent', async () => {
        const {el, h} = mount();
        click(el, 'show');
        await until(() => screen(el) === 'showing');
        h.status({state: 'confirm', code: '407219', deviceName: 'daft.fit on Linux'});
        expect(screen(el)).toBe('confirm');
        expect(el.querySelector('h4').textContent).toBe('Allow daft.fit on Linux to see your rides?');
        expect(el.querySelector('.pc--code').textContent).toBe('407 219');
        expect(el.textContent).toContain(HOST_COPY.confirmMatch);
        click(el, 'allow');
        await until(() => screen(el) === 'sending');
        expect(h.calls).toEqual(['start', 'allow']);
        h.status({state: 'sent', summary: {rides: 12, workouts: 3, plan: 0, ratings: 4, profile: 1}});
        h.status({state: 'done', recordsSent: 20});
        expect(screen(el)).toBe('done');
        expect(el.textContent).toContain('Sent 12 rides and 3 workouts to daft.fit on Linux.');
        click(el, 'done');
        expect(screen(el)).toBe('start');
    });

    test('Don\'t allow: back to the start, saying nothing was shared', async () => {
        const {el, h} = mount();
        click(el, 'show');
        await until(() => screen(el) === 'showing');
        h.status({state: 'confirm', code: '111222', deviceName: 'Laptop'});
        click(el, 'deny');
        await until(() => screen(el) === 'start');
        expect(h.calls).toEqual(['start', 'deny']);
        expect(el.textContent).toContain(HOST_COPY.denied);
    });

    test('every failure has its explanation and a way on', () => {
        const {el} = mount();
        for(const code of Object.keys(HOST_ERROR_COPY)) {
            el.onStatus({state: 'failed', code});
            expect(el.querySelector('[data-cc-error]').dataset.ccError).toBe(code);
            expect(el.querySelector('[role="alert"] h4').textContent).toBe(HOST_ERROR_COPY[code].title);
            expect(el.querySelector('[role="alert"] p').textContent).toBe(HOST_ERROR_COPY[code].detail);
        }
        el.onStatus({state: 'failed', code: 'no-such-code'});
        expect(el.querySelector('[role="alert"] h4').textContent).toBe(HOST_ERROR_COPY.unknown.title);
    });

    test('Cancel, or leaving the screen, stops serving', async () => {
        const {el, h} = mount();
        click(el, 'show');
        await until(() => screen(el) === 'showing');
        click(el, 'cancel');
        await until(() => h.calls.includes('cancel'));
        expect(screen(el)).toBe('start');

        const second = mount();
        click(second.el, 'show');
        await until(() => screen(second.el) === 'showing');
        second.el.remove();
        expect(second.h.calls).toEqual(['start', 'cancel']);
    });
});

describe('<phone-connect> (computer): a copy in parts', () => {
    test('waits for the last part, then adds them up', async () => {
        const el = document.createElement('phone-connect');
        el.bridge = null;
        el.stores = {phones: {list: () => []}};
        document.body.append(el);
        const calls = [];
        el.sync = {
            stopped: false,
            stop: jest.fn(() => calls.push('stop')),
            fetchMissingFiles: jest.fn(async () => { calls.push('files'); return {fetched: ['a', 'c'], failed: [{ride: 'b', code: 'not-found'}]}; }),
        };
        el.onStatus({state: 'synced', more: true, changed: {rides: {upserted: ['a', 'b']}}});
        expect(el.querySelector('[data-pc-screen]').dataset.pcScreen).not.toBe('done');
        expect(el.sync.stop).not.toHaveBeenCalled();
        el.onStatus({state: 'synced', changed: {rides: {upserted: ['c']}}});
        // then the rides' files, before hanging up
        expect(el.querySelector('[data-pc-screen]').dataset.pcScreen).toBe('copying');
        await new Promise(r => setTimeout(r, 0));
        expect(el.querySelector('[data-pc-screen]').dataset.pcScreen).toBe('done');
        expect(el.textContent).toContain('Copied 3 rides.');
        expect(el.querySelector('[data-pc-files]').textContent).toBe('Copied the files of 2 rides, for the full ride analysis. 1 ride has no file on your phone.');
        expect(calls).toEqual(['files', 'stop']);
    });
});
