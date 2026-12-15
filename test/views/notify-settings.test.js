/**
 * @jest-environment jsdom
 */
const mockPlatform = {android: false};
jest.mock('../../src/platform/index.js', () => ({get platform() { return mockPlatform; }}));

import { setLocale } from '../../src/i18n/index.js';
import { notifySettings, useNotifyBackend } from '../../src/notify/index.js';
import '../../src/views/notify-settings.js';

const flush = async () => { for(let i = 0; i < 6; i++) await Promise.resolve(); };
let state, asked;
const backend = () => ({
    name: 'fake',
    permission: async () => state,
    request: async () => { asked++; if(state === 'default') state = 'granted'; return state; },
    show: async () => true,
});
const mount = async () => { const el = document.createElement('notify-settings'); document.body.append(el); await flush(); return el; };
const change = (input, checked) => { input.checked = checked; input.dispatchEvent(new Event('change', {bubbles: true})); };

beforeEach(() => {
    localStorage.clear();
    document.body.innerHTML = '';
    setLocale('en', {persist: false});
    mockPlatform.android = false;
    state = 'granted';
    asked = 0;
    useNotifyBackend({backend: backend()});
});

test('the master switch, a switch per kind with its line, the reminder time', async () => {
    const el = await mount();
    expect(el.querySelector('[name="notifyOn"]').checked).toBe(true);
    const kinds = [...el.querySelectorAll('[data-notify-kind]')];
    expect(kinds.map(k => k.getAttribute('data-notify-kind'))).toEqual(['circle', 'workout', 'challenge', 'sync']);
    expect(kinds.every(k => k.checked)).toBe(true);
    expect(el.textContent).toContain('A medal earned');
    expect(el.querySelector('[name="reminderAt"]').value).toBe('07:30');
});

test('switching kinds and the master switch is stored', async () => {
    const el = await mount();
    change(el.querySelector('[data-notify-kind="circle"]'), false);
    expect(notifySettings.enabled('circle')).toBe(false);
    change(el.querySelector('[name="notifyOn"]'), false);
    expect(notifySettings.get().on).toBe(false);
    expect(el.querySelector('fieldset').disabled).toBe(true);
    const time = el.querySelector('[name="reminderAt"]');
    expect(time.disabled).toBe(true);
    change(el.querySelector('[name="notifyOn"]'), true);
    await flush();
    const t2 = el.querySelector('[name="reminderAt"]');
    t2.value = '06:15';
    t2.dispatchEvent(new Event('change', {bubbles: true}));
    expect(notifySettings.get().reminderAt).toBe('06:15');
});

test('not asked yet: a button asks; switching on asks too', async () => {
    state = 'default';
    const el = await mount();
    const allow = el.querySelector('[data-notify-act="allow"]');
    expect(allow).not.toBeNull();
    allow.click();
    await flush();
    expect(asked).toBe(1);
    expect(el.querySelector('[data-notify-act="allow"]')).toBeNull();
    change(el.querySelector('[data-notify-kind="sync"]'), false);
    change(el.querySelector('[data-notify-kind="sync"]'), true);
    await flush();
    expect(asked).toBe(2);
});

test('denied: says so and how to fix it, per platform', async () => {
    state = 'denied';
    let el = await mount();
    expect(el.textContent).toContain('Notifications are blocked on this device.');
    expect(el.textContent).toContain('site settings');
    el.remove();
    mockPlatform.android = true;
    el = await mount();
    expect(el.textContent).toContain('Android Settings, Apps, daft.fit, Notifications');
});

test('no notifications here: messages in the app instead', async () => {
    useNotifyBackend({backend: null});
    const el = await mount();
    expect(el.textContent).toContain('cannot show notifications');
});
