/**
 * @jest-environment jsdom
 */
import { xf } from '../../src/functions.js';
import { setLocale } from '../../src/i18n/index.js';
import { en } from '../../src/i18n/locales/en.js';
import { fr } from '../../src/i18n/locales/fr.js';
import { nl } from '../../src/i18n/locales/nl.js';
import { noticeText, when } from '../../src/views/phone-sync-copy.js';
import '../../src/views/connected-computers.js';
import '../../src/views/your-phone.js';

const tick = async () => { for(let i = 0; i < 5; i++) await new Promise(r => setTimeout(r, 0)); };
const answer = async (what) => { await tick(); document.querySelector(`#dialog--confirm [data-confirm="${what}"]`).click(); await tick(); };

beforeAll(() => {
    HTMLDialogElement.prototype.showModal ??= function() { this.open = true; };
    HTMLDialogElement.prototype.close ??= function() { this.open = false; this.dispatchEvent(new Event('close')); };
});
afterEach(() => { document.body.innerHTML = ''; setLocale('en', {persist: false}); });

describe('texts', () => {
    const keys = Object.keys(en).filter(k => /^(phoneSync|computers|yourPhone)\./.test(k));
    test('in three languages, with the same values, without jargon or emoji', () => {
        expect(keys.length).toBeGreaterThan(50);
        const holes = s => (s.match(/\{\w+\}/g) ?? []).sort();
        for(const k of keys) for(const dict of [fr, nl]) {
            expect(dict[k]).toBeTruthy();
            expect([k, holes(dict[k])]).toEqual([k, holes(en[k])]);
        }
        const all = keys.flatMap(k => [en[k], fr[k], nl[k]]).join('\n');
        expect(all).not.toMatch(/nostr|relay|certificate|token|scope|nsec|protocol|\bgrant/i);
        expect(all).not.toMatch(/\p{Extended_Pictographic}/u);
    });
    test('times and notices', () => {
        expect([when(0, 5 * 60_000), when(0, 86_400_000)]).toEqual(['5 minutes ago', 'yesterday']);
        expect(noticeText({kind: 'conflict', collection: 'plan', name: 'Tempo', day: '2026-12-10'})).toBe('Changed on both devices: Tempo, 2026-12-10. Your phone\'s version was kept.');
        setLocale('nl', {persist: false});
        expect(when(0, 86_400_000)).toBe('gisteren');
        expect(noticeText({kind: 'invalid', collection: 'ratings', name: null, day: null})).toBe('Je telefoon kon dit niet opslaan: score of notities van een rit.');
    });
});

describe('<connected-computers>', () => {
    const grant = (o = {}) => ({id: 'a', name: 'Laptop', scopes: ['read'], revokedAt: null, lastSeenAt: Date.now() - 3600_000, lastSyncAt: null, ...o});
    async function mount(grants, {connected = null, log = [], offline = null, allow = () => true} = {}) {
        const c = {
            list: grants, now: connected, calls: [],
            grants: () => c.list, connected: () => c.now, log: () => log,
            off: offline, offline: () => c.off,
            allowNetwork: async () => { c.calls.push(['allow']); const ok = allow(); if(ok) c.off = null; return ok; },
            setScopes: async (id, scopes) => { c.calls.push(['scopes', id, scopes]); c.list = c.list.map(g => (g.id === id ? {...g, scopes} : g)); },
            revoke: async (id) => { c.calls.push(['revoke', id]); c.list = c.list.map(g => (g.id === id ? {...g, revokedAt: 1} : g)); },
        };
        const el = document.createElement('connected-computers');
        el.computers = c;
        document.body.append(el);
        await tick();
        return {el, c};
    }
    const box = (el, scope) => el.querySelector(`[data-scope="${scope}"]`);

    test('none; then when it was seen and whether it is connected', async () => {
        const {el, c} = await mount([]);
        expect(el.textContent).toContain(en['computers.none']);
        c.list = [grant()];
        xf.dispatch('phone-host:status', {state: 'done'});
        expect(el.querySelector('[data-seen]').textContent).toBe('Last seen: 1 hour ago · Not synced yet');
        c.now = 'a';
        xf.dispatch('phone-host:status', {state: 'connected'});
        expect(el.querySelector('[data-seen]').textContent).toContain('Connected now');
    });

    test('Android 17: says why computers can\'t connect, and asks after a tap', async () => {
        const {el, c} = await mount([grant()], {offline: 'local-network-denied'});
        expect(el.querySelector('[data-blocked]').textContent).toBe(en['computers.blocked']);
        expect(c.calls).toEqual([]);
        el.querySelector('[data-allow-network]').click();
        await tick();
        expect(c.calls).toEqual([['allow']]);
        expect(el.querySelector('[data-allow-network]')).toBeNull();
        expect(el.querySelector('[data-say]').textContent).toBe('');
    });

    test('Android 17: refused for good, it points to the phone\'s settings', async () => {
        const {el, c} = await mount([grant()], {offline: 'local-network-denied', allow: () => false});
        el.querySelector('[data-allow-network]').click();
        await tick();
        expect(el.querySelector('[data-say]').textContent).toBe(en['pch.err.local-network-denied.detail']);
        expect(el.querySelector('[data-allow-network]')).not.toBeNull();
        // allowed there, and back: the phone serves again
        c.off = null;
        xf.dispatch('phone-host:status', {state: 'serving'});
        expect(el.querySelector('[data-say]').textContent).toBe('');
    });

    test('Android 17: allowed, but there is no Wi-Fi: it says so', async () => {
        const {el, c} = await mount([grant()], {offline: 'local-network-denied', allow: () => { c.off = 'no-network'; return false; }});
        el.querySelector('[data-allow-network]').click();
        await tick();
        expect(el.querySelector('[data-allow-network]')).toBeNull();
        expect(el.querySelector('[data-say]').textContent).toBe(en['pch.err.no-network.detail']);
    });

    test('Android 17: two quick taps ask once', async () => {
        const {el, c} = await mount([grant()], {offline: 'local-network-denied', allow: () => false});
        el.querySelector('[data-allow-network]').click();
        el.querySelector('[data-allow-network]').click();
        await tick();
        expect(c.calls).toEqual([['allow']]);
        el.querySelector('[data-allow-network]').click();
        await tick();
        expect(c.calls).toHaveLength(2);
    });

    test('no Wi-Fi, or no computers: nothing about the permission', async () => {
        for(const [list, offline] of [[[grant()], 'no-network'], [[], 'local-network-denied']]) {
            const {el} = await mount(list, {offline});
            expect(el.querySelector('[data-allow-network]')).toBeNull();
            el.remove();
        }
    });

    test('Read is fixed on; each other switch changes only itself', async () => {
        const {el, c} = await mount([grant({scopes: ['read', 'write:plan']})]);
        expect([box(el, 'read').checked, box(el, 'read').disabled]).toEqual([true, true]);
        expect(['write:rides', 'write:plan', 'write:wellness'].map(s => box(el, s).checked)).toEqual([false, true, false]);
        box(el, 'write:rides').click();
        await tick();
        box(el, 'write:plan').click();
        await tick();
        expect(c.calls).toEqual([['scopes', 'a', ['read', 'write:plan', 'write:rides']], ['scopes', 'a', ['read', 'write:rides']]]);
    });

    test('a switch that can\'t be saved goes back, and says so', async () => {
        const {el, c} = await mount([grant()]);
        c.setScopes = async () => { throw new Error('full'); };
        jest.spyOn(console, 'error').mockImplementation(() => {});
        box(el, 'write:wellness').click();
        await tick();
        expect(box(el, 'write:wellness').checked).toBe(false);
        expect(el.querySelector('[data-say]').textContent).toBe(en['computers.failed']);
        console.error.mockRestore();
    });

    test('Revoke asks first, then the computer is off the list', async () => {
        const {el, c} = await mount([grant({name: '<b>Laptop</b>'})]);
        el.querySelector('[data-revoke]').click();
        await tick();
        expect(document.querySelector('#dialog--confirm').textContent).toContain('Revoke access for <b>Laptop</b>?');
        await answer('cancel');
        expect(c.calls).toEqual([]);
        el.querySelector('[data-revoke]').click();
        await answer('ok');
        expect(c.calls).toEqual([['revoke', 'a']]);
        expect(el.querySelector('[data-computer]')).toBeNull();
    });

    test('the log: this rider\'s computers only', async () => {
        const e = (o) => ({at: Date.now(), grant: 'a', name: 'Laptop', action: 'change', collection: 'plan', op: 'put', code: 'ok', count: 1, ...o});
        const {el} = await mount([grant()], {log: [e({code: 'restricted', count: 3}), e({}), e({grant: 'other', name: 'Not mine'}), e({grant: '', name: '', action: 'access', code: 'revoked'}), e({action: 'access', op: 'revoke'})]});
        expect([...el.querySelectorAll('li span')].map(x => x.textContent)).toEqual([
            'Laptop: change refused (planned workout or event) (3)', 'Laptop: change stored (planned workout or event)', 'Unknown computer: not let in', 'Laptop: access revoked',
        ]);
    });
});

describe('<your-phone>', () => {
    const status = (o = {}) => ({state: 'synced', rider: 'r', waiting: 0, restricted: 0, lastSyncAt: Date.now(), scopes: ['read', 'write:rides'], ...o});
    async function mount(s, notices = []) {
        const p = {
            s, list: notices, calls: [],
            status: async () => p.s, notices: async () => p.list,
            sync: async () => { p.calls.push('sync'); },
            forget: async (r) => { p.calls.push(`forget ${r}`); p.s = status({state: 'none', rider: null}); },
            clearNotices: async () => { p.list = []; },
        };
        const el = document.createElement('your-phone');
        el.phone = p;
        document.body.append(el);
        await tick();
        return {el, p};
    }
    const says = el => [...el.querySelectorAll('[data-yp-state] p')].map(x => x.textContent).join(' ');
    const click = async (el, act) => { el.querySelector(`[data-yp-act="${act}"]`).click(); await tick(); };

    test('nothing without a phone, or outside the desktop app', async () => {
        const {el} = await mount(status({state: 'none', rider: null}));
        expect([el.hidden, el.innerHTML]).toEqual([true, '']);
        const web = document.createElement('your-phone');
        document.body.append(web);
        await tick();
        expect(web.innerHTML).toBe('');
    });

    test('every state, in every language', async () => {
        const {el, p} = await mount(status());
        for(const [lang, dict] of [['en', en], ['fr', fr], ['nl', nl]]) {
            setLocale(lang, {persist: false});
            for(const state of ['none', 'syncing', 'synced', 'offline', 'busy', 'other-rider', 'pair-again', 'cert-mismatch', 'revoked', 'failed']) {
                p.s = status({state});
                xf.dispatch('phone-sync:status', p.s);
                await tick();
                expect(says(el)).toBe(dict[`yourPhone.state.${state}`]);
                expect(!!el.querySelector('[data-yp-act="sync"]')).toBe(!['revoked', 'pair-again', 'cert-mismatch'].includes(state));
                expect(el.querySelector('[data-yp-act="forget"]')).not.toBeNull();
                const box = el.querySelector('[data-yp-state]');
                expect(box.getAttribute('role')).toBe(state === 'cert-mismatch' ? 'alert' : 'status');
                expect(box.classList.contains('rm--vault-banner')).toBe(state === 'cert-mismatch');
                expect(!!box.querySelector('svg use[href="#icon-lock"]')).toBe(state === 'cert-mismatch');
            }
        }
    });

    test('what waits: for the phone, and for its permission', async () => {
        const {el, p} = await mount(status({state: 'offline', waiting: 3}));
        expect(says(el)).toContain('3 changes waiting for your phone.');
        p.s = status({waiting: 3, restricted: 1});
        xf.dispatch('phone-sync:status', p.s);
        await tick();
        expect(says(el)).toBe('2 changes waiting for your phone. 1 change waiting until your phone allows it.');
    });

    test('what the phone allows is shown, not changed', async () => {
        const {el} = await mount(status());
        expect([...el.querySelectorAll('[data-yp-scopes] dd')].map(d => d.textContent)).toEqual(['On', 'On', 'Off', 'Off', 'Off']);
        expect(el.querySelector('input, select')).toBeNull();
    });

    test('Sync now; the list of what was not stored; Forget phone asks first', async () => {
        const {el, p} = await mount(status({waiting: 1}), [{at: Date.now(), kind: 'conflict', collection: 'plan', id: 'x', name: 'Tempo', day: null}]);
        await click(el, 'sync');
        expect(p.calls).toEqual(['sync']);
        expect(el.querySelector('[data-yp-notices]').textContent).toContain('Changed on both devices: Tempo.');
        await click(el, 'clear');
        expect(el.querySelector('[data-yp-notices]')).toBeNull();
        await click(el, 'forget');
        expect(document.querySelector('#dialog--confirm').textContent).toContain(en['yourPhone.forgetWaitingOne']);
        await answer('cancel');
        expect(p.calls).toEqual(['sync']);
        await click(el, 'forget');
        await answer('ok');
        expect(p.calls).toEqual(['sync', 'forget r']);
        expect(el.hidden).toBe(true);
    });
});
