/**
 * @jest-environment jsdom
 */
const mockPlatform = {android: false};
jest.mock('../../src/platform/index.js', () => ({get platform() { return mockPlatform; }}));

import { xf } from '../../src/functions.js';
import { setLocale } from '../../src/i18n/index.js';
import {
    notify, askOnce, notifySettings, seen, ensurePermission, permissionState, pickBackend, useNotifyBackend, openTarget, onPage,
} from '../../src/notify/index.js';
import { validTime, SEEN_MAX } from '../../src/notify/settings.js';

const setVisible = (v) => Object.defineProperty(document, 'visibilityState', {value: v ? 'visible' : 'hidden', configurable: true});
const fakeBackend = () => ({name: 'fake', shown: [], permission: async () => 'granted', request: async () => 'granted', async show(n) { this.shown.push(n); return true; }});

beforeEach(() => {
    localStorage.clear();
    setLocale('en', {persist: false});
    mockPlatform.android = false;
    setVisible(false);
    xf.dispatch('db:page', {page: 'home'});
});

describe('notifySettings', () => {
    test('all on by default, with a 07:30 reminder', () => {
        expect(notifySettings.get()).toEqual({on: true, kinds: {circle: true, workout: true, challenge: true, sync: true}, reminderAt: '07:30'});
        for(const k of ['circle', 'workout', 'challenge', 'sync']) expect(notifySettings.enabled(k)).toBe(true);
    });

    test('a kind switched off, the master switch off', () => {
        notifySettings.set({kinds: {circle: false}});
        expect(notifySettings.enabled('circle')).toBe(false);
        expect(notifySettings.enabled('sync')).toBe(true);
        notifySettings.set({on: false});
        expect(notifySettings.enabled('sync')).toBe(false);
        expect(notifySettings.get().kinds.sync).toBe(true);   // kept for when it comes back on
        expect(notifySettings.enabled('nonsense')).toBe(false);
    });

    test('the reminder time is checked', () => {
        expect(notifySettings.set({reminderAt: '6:05'}).reminderAt).toBe('06:05');
        expect(notifySettings.set({reminderAt: '25:00'}).reminderAt).toBe('07:30');
        expect(validTime('12:60')).toBeNull();
    });

    test('per rider: stored under the rider\'s key', () => {
        notifySettings.set({on: false});
        expect(Object.keys(localStorage).some(k => k.includes('notify:settings'))).toBe(true);
    });
});

describe('seen ledger', () => {
    test('an id once, and only the newest are kept', () => {
        expect(seen.add('a')).toBe(true);
        expect(seen.add('a')).toBe(false);
        expect(seen.has('a')).toBe(true);
        for(let i = 0; i < SEEN_MAX; i++) seen.add(`x${i}`);
        expect(seen.has('a')).toBe(false);
        expect(seen.has(`x${SEEN_MAX - 1}`)).toBe(true);
    });
});

describe('notify()', () => {
    test('in the background: a system notification, once per event', async () => {
        const b = fakeBackend();
        useNotifyBackend({backend: b});
        expect(await notify({kind: 'sync', title: 'Synced', id: 'e1', tag: 'sync'})).toBe('system');
        expect(await notify({kind: 'sync', title: 'Synced', id: 'e1', tag: 'sync'})).toBe('seen');
        expect(b.shown).toHaveLength(1);
    });

    test('nothing for a kind switched off, or a bad kind', async () => {
        const b = fakeBackend();
        useNotifyBackend({backend: b});
        notifySettings.set({kinds: {challenge: false}});
        expect(await notify({kind: 'challenge', title: 'Medal'})).toBe('off');
        expect(await notify({kind: 'ads', title: 'Buy'})).toBe('off');
        expect(b.shown).toHaveLength(0);
    });

    test('in front: a toast, or nothing on that page', async () => {
        const b = fakeBackend();
        useNotifyBackend({backend: b});
        setVisible(true);
        document.hasFocus = () => true;
        const toasts = [];
        const l = xf.sub('ui:toast', p => toasts.push(p));
        expect(await notify({kind: 'workout', title: 'Today: Sweet spot', open: 'plan'})).toBe('toast');
        expect(toasts[0].text).toContain('Sweet spot');
        expect(typeof toasts[0].onAction).toBe('function');
        xf.dispatch('db:page', {page: 'plan'});
        expect(onPage('plan')).toBe(true);
        expect(await notify({kind: 'workout', title: 'Again', open: 'plan'})).toBe('here');
        xf.unsub('ui:toast', l);
        expect(b.shown).toHaveLength(0);
    });

    test('in front: no toast for what the app tells itself (toldInApp)', async () => {
        useNotifyBackend({backend: fakeBackend()});
        setVisible(true);
        document.hasFocus = () => true;
        const toasts = [];
        const l = xf.sub('ui:toast', p => toasts.push(p));
        expect(await notify({kind: 'circle', title: 'Ann named you', open: 'circles', toldInApp: true})).toBe('here');
        xf.unsub('ui:toast', l);
        expect(toasts).toHaveLength(0);
    });

    test('the circles page is the circle feed, not My feed', () => {
        xf.dispatch('db:page', {page: 'training'});
        localStorage.clear();
        expect(onPage('circles')).toBe(false);
        openTarget('circles');
        expect(onPage('circles')).toBe(true);
    });
});

describe('openTarget', () => {
    test('pages and sections; anything else is refused', () => {
        const pages = [];
        const l = xf.sub('ui:page-set', p => pages.push(p));
        const sections = [];
        const onSection = e => sections.push(e.detail);
        window.addEventListener('settings:section', onSection);
        window.addEventListener('you:section', onSection);
        expect(openTarget('plan')).toBe(true);
        expect(openTarget('challenges')).toBe(true);
        expect(openTarget('settings/notifications')).toBe(true);
        expect(openTarget('javascript:alert(1)')).toBe(false);
        expect(openTarget('nowhere')).toBe(false);
        expect(pages).toEqual(['plan', 'you', 'settings']);
        expect(sections).toEqual(['challenges', 'notifications']);
        xf.unsub('ui:page-set', l);
        window.removeEventListener('settings:section', onSection);
        window.removeEventListener('you:section', onSection);
    });
});

describe('platform choice', () => {
    test('Android: the plugin; elsewhere the web API; else none', () => {
        expect(pickBackend({android: true, plugin: {}}).name).toBe('android');
        expect(pickBackend({android: true})).toBeNull();
        expect(pickBackend({android: false, Notification: function N() {}}).name).toBe('web');
        expect(pickBackend({android: false, Notification: undefined})).toBeNull();
    });

    test('web: asks once, shows with a tag, a click goes there', async () => {
        const made = [];
        function N(title, opts) { this.title = title; this.opts = opts; this.close = jest.fn(); made.push(this); }
        N.permission = 'default';
        N.requestPermission = jest.fn(async () => { N.permission = 'granted'; return 'granted'; });
        useNotifyBackend({backend: pickBackend({android: false, Notification: N})});
        expect(await permissionState()).toBe('default');
        expect(await ensurePermission()).toBe('granted');
        expect(await ensurePermission()).toBe('granted');
        expect(N.requestPermission).toHaveBeenCalledTimes(1);
        expect(await notify({kind: 'circle', title: 'Ann commented', body: 'Club', open: 'circles', tag: 'circle'})).toBe('system');
        expect(made[0].opts).toEqual({body: 'Club', tag: 'daft-circle'});
        const pages = [];
        const l = xf.sub('ui:page-set', p => pages.push(p));
        window.focus = jest.fn();
        made[0].onclick();
        expect(pages).toEqual(['training']);
        expect(made[0].close).toHaveBeenCalled();
        xf.unsub('ui:page-set', l);
    });

    test('web: denied stays denied, nothing shown', async () => {
        function N() { throw new Error('should not be made'); }
        N.permission = 'denied';
        N.requestPermission = jest.fn();
        useNotifyBackend({backend: pickBackend({android: false, Notification: N})});
        expect(await ensurePermission()).toBe('denied');
        expect(N.requestPermission).not.toHaveBeenCalled();
        expect(await notify({kind: 'sync', title: 'x'})).toBe('none');
    });

    test('Android: channels in the rider\'s language, then show; permission from the plugin', async () => {
        const plugin = {
            setChannels: jest.fn(async () => {}),
            show: jest.fn(async () => ({shown: true})),
            checkPermissions: jest.fn(async () => ({notifications: 'prompt'})),
            requestPermissions: jest.fn(async () => ({notifications: 'granted'})),
        };
        useNotifyBackend({backend: pickBackend({android: true, plugin})});
        expect(await permissionState()).toBe('default');
        expect(await ensurePermission()).toBe('granted');
        expect(await notify({kind: 'challenge', title: 'Medal earned: Gold', open: 'challenges', tag: 'medal-x'})).toBe('system');
        expect(plugin.setChannels.mock.calls[0][0].channels.map(c => c.id)).toEqual(['circle', 'workout', 'challenge', 'sync']);
        expect(plugin.setChannels.mock.calls[0][0].channels[0].name).toBe('Circles');
        expect(plugin.show).toHaveBeenCalledWith({kind: 'challenge', title: 'Medal earned: Gold', body: '', open: 'challenges', tag: 'medal-x'});
        await notify({kind: 'sync', title: 'Synced'});
        expect(plugin.setChannels).toHaveBeenCalledTimes(1);
    });

    test('Android: blocked on the device is not told as shown', async () => {
        const plugin = {setChannels: jest.fn(async () => {}), show: jest.fn(async () => ({shown: false}))};
        useNotifyBackend({backend: pickBackend({android: true, plugin})});
        expect(await notify({kind: 'sync', title: 'Synced'})).toBe('none');
    });
});

describe('askOnce', () => {
    const plugin = () => ({
        setChannels: jest.fn(async () => {}),
        checkPermissions: jest.fn(async () => ({notifications: 'prompt'})),
        requestPermissions: jest.fn(async () => ({notifications: 'granted'})),
    });

    test('on Android it asks once per device while a kind is on', async () => {
        mockPlatform.android = true;
        const p = plugin();
        useNotifyBackend({backend: pickBackend({android: true, plugin: p})});
        expect(await askOnce()).toBe(true);
        expect(await askOnce()).toBe(false);
        expect(p.requestPermissions).toHaveBeenCalledTimes(1);
    });

    test('never on the web, and not with everything switched off', async () => {
        useNotifyBackend({backend: fakeBackend()});
        expect(await askOnce()).toBe(false);
        mockPlatform.android = true;
        notifySettings.set({on: false});
        const p = plugin();
        useNotifyBackend({backend: pickBackend({android: true, plugin: p})});
        expect(await askOnce()).toBe(false);
        expect(p.requestPermissions).not.toHaveBeenCalled();
    });
});
