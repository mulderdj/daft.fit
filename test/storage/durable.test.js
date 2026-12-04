/**
 * @jest-environment jsdom
 */
import { durable } from '../../src/storage/durable.js';

// the Capacitor Preferences API, kept in a Map
function fakePreferences(initial = {}) {
    const map = new Map(Object.entries(initial));
    return {
        map,
        set: jest.fn(async ({key, value}) => { map.set(key, value); }),
        get: jest.fn(async ({key}) => ({value: map.has(key) ? map.get(key) : null})),
        remove: jest.fn(async ({key}) => { map.delete(key); }),
        keys: jest.fn(async () => ({keys: [...map.keys()]})),
    };
}

const flush = () => new Promise(r => setTimeout(r, 0));

beforeEach(() => {
    localStorage.clear();
    durable.useMirror(null);
});

describe('durable storage', () => {
    test('without a mirror it is localStorage', async () => {
        durable.setItem('k', 'v');
        expect(localStorage.getItem('k')).toBe('v');
        expect(durable.getItem('k')).toBe('v');
        durable.removeItem('k');
        expect(durable.getItem('k')).toBeNull();
        expect(await durable.restore()).toBe(0);
    });

    test('with a mirror every write and removal is mirrored', async () => {
        const prefs = fakePreferences();
        durable.useMirror(prefs);
        durable.setItem('a', '1');
        await flush();
        expect(prefs.map.get('a')).toBe('1');
        durable.removeItem('a');
        await flush();
        expect(prefs.map.has('a')).toBe(false);
    });

    test('what the WebView lost comes back from the mirror; local values are kept', async () => {
        const prefs = fakePreferences({lost: 'from-mirror', kept: 'old'});
        localStorage.setItem('kept', 'new');
        durable.useMirror(prefs);
        expect(await durable.restore()).toBe(1);
        expect(localStorage.getItem('lost')).toBe('from-mirror');
        expect(localStorage.getItem('kept')).toBe('new');
    });

    test('keys stored before the mirror existed are copied to it', async () => {
        localStorage.setItem('daftfit:nostr:identity.v1', '{"secretKeyHex":"x"}');
        const prefs = fakePreferences();
        durable.useMirror(prefs);
        expect(await durable.restore()).toBe(0);
        expect(prefs.map.get('daftfit:nostr:identity.v1')).toBe('{"secretKeyHex":"x"}');
    });

    test('a failing mirror never loses the local write', async () => {
        const prefs = fakePreferences();
        prefs.set.mockRejectedValue(new Error('native'));
        jest.spyOn(console, 'warn').mockImplementation(() => {});
        durable.useMirror(prefs);
        durable.setItem('a', '1');
        await flush();
        expect(localStorage.getItem('a')).toBe('1');
        console.warn.mockRestore();
    });

    test('persist asks the browser to keep the storage, once', async () => {
        const persist = jest.fn(async () => true);
        Object.defineProperty(navigator, 'storage', {configurable: true, value: {persisted: async () => false, persist}});
        expect(await durable.persist()).toBe(true);
        Object.defineProperty(navigator, 'storage', {configurable: true, value: {persisted: async () => true, persist}});
        expect(await durable.persist()).toBe(true);
        expect(persist).toHaveBeenCalledTimes(1);
        Object.defineProperty(navigator, 'storage', {configurable: true, value: undefined});
        expect(await durable.persist()).toBe(false);
    });
});
