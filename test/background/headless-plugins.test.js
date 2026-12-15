/**
 * @jest-environment jsdom
 */
import { nativePlugin, installHeadless, isHeadless, toBase64, fromBase64 } from '../../src/platform/android/plugins.js';
import { connectorFetch } from '../../src/connectors/transport.js';

// HeadlessRunner.java's side: answers each call through window.__daftHeadlessReply
let calls;
let answer;
beforeEach(() => {
    calls = [];
    answer = () => ({});
    window.DaftHeadless = {
        call(plugin, method, options, id) {
            const o = JSON.parse(options);
            calls.push({plugin, method, o});
            Promise.resolve().then(() => {
                try { window.__daftHeadlessReply(id, true, JSON.stringify(answer(plugin, method, o))); }
                catch(e) { window.__daftHeadlessReply(id, false, JSON.stringify({message: e.message})); }
            });
        },
        done: jest.fn(),
    };
    installHeadless();
});
afterEach(() => { delete window.DaftHeadless; delete window.daftHeadless; });

test('a plugin\'s methods are calls to the native side, answered or refused', async () => {
    expect(isHeadless()).toBe(true);
    answer = (p, m, o) => { if(m === 'open') return {text: `opened ${o.data}`}; throw new Error('Not available in the background'); };
    const vault = nativePlugin('KeyVault');
    await expect(vault.open({data: 'sealed'})).resolves.toEqual({text: 'opened sealed'});
    await expect(vault.seal({text: 'x'})).rejects.toThrow('Not available in the background');
    // never mistaken for a promise
    expect(vault.then).toBeUndefined();
});

test('a backup is written at once on close, never in chunks', async () => {
    const folder = nativePlugin('BackupFolder');
    const {id} = await folder.open({name: 'daft-x.daftbackup'});
    await folder.writeChunk({id, data: toBase64(new Uint8Array([1, 2]))});
    await folder.writeChunk({id, data: toBase64(new Uint8Array([3]))});
    expect(calls).toEqual([]);
    await folder.close({id});
    expect(calls).toHaveLength(1);
    expect(calls[0].plugin).toBe('BackupFolder');
    expect(calls[0].method).toBe('writeWhole');
    expect([...fromBase64(calls[0].o.data)]).toEqual([1, 2, 3]);
    await expect(folder.pick()).rejects.toThrow();
});

test('the connectors fetch through the native side (no CORS there)', async () => {
    // jsdom has no Response: the little the transport needs
    globalThis.Response ??= class {
        constructor(body, init) { this.body = body; this.status = init.status; this.headers = init.headers; }
        async json() { return JSON.parse(new TextDecoder().decode(this.body)); }
    };
    answer = () => ({status: 200, headers: {'content-type': 'application/json'}, data: toBase64(new TextEncoder().encode('{"ok":1}'))});
    const res = await connectorFetch('https://intervals.icu/api/v1/athlete/0', {method: 'GET', headers: {Authorization: 'Basic x'}});
    expect(calls[0]).toEqual({plugin: 'Http', method: 'request', o: {url: 'https://intervals.icu/api/v1/athlete/0', method: 'GET', headers: {authorization: 'Basic x'}, body: null}});
    expect(res.status).toBe(200);
    expect(await res.json()).toEqual({ok: 1});
});
