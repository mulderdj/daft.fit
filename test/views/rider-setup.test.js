/**
 * @jest-environment jsdom
 */
// The setup for a new rider: each step into the app's own settings; riders from before never asked.
const mockDb = {measurement: 'metric', weight: 75, ftp: 200, sources: {theme: 'DARK'}};
const mockShare = {settings: {defaultAudience: 'private', trimM: 300, categories: {}, zones: []}, endpoints: {relays: ['wss://mine.example'], blossom: [], onlyMyHosts: false}};
const mockThresholds = {own: {cycling: null, running: null, runningPace: null}};
const mockAvatar = {on: true};
jest.mock('../../src/db.js', () => ({get db() { return mockDb; }}));
jest.mock('../../src/models/models.js', () => ({models: {weight: {default: 75}}}));
jest.mock('../../src/daft-backend/index.js', () => ({
    sharePosts: {getSettings: () => mockShare.settings, setSettings: s => { mockShare.settings = s; return s; }},
    sharing: {getEndpoints: () => mockShare.endpoints, setEndpoints: e => { mockShare.endpoints = e; return {problems: []}; }},
}));
jest.mock('../../src/training/rider-thresholds.js', () => ({thresholds: {own: () => mockThresholds.own, setOwn: v => { mockThresholds.own = v; return v; }}}));
jest.mock('../../src/views/circle-avatar.js', () => ({sharesAvatar: () => mockAvatar.on, setSharesAvatar: on => { mockAvatar.on = on; }}));

import { xf } from '../../src/functions.js';
import { setLocale } from '../../src/i18n/index.js';
import { riders } from '../../src/riders.js';
import { sportsChoice } from '../../src/sports-choice.js';
import { mapTone } from '../../src/views/map-tone.js';
import { needsSetup, settleEarlierRiders, parsePace } from '../../src/views/rider-setup.js';

const tick = () => new Promise(r => setTimeout(r, 0));
let sent, listening;
beforeEach(() => {
    localStorage.clear();
    setLocale('en');
    document.body.innerHTML = '';
    HTMLDialogElement.prototype.showModal ??= function() { this.setAttribute('open', ''); };
    HTMLDialogElement.prototype.close ??= function() { this.removeAttribute('open'); };
    sent = [];
    listening = new AbortController();
    for(const name of ['ui:measurement-switch', 'ui:weight-set', 'ui:ftp-set', 'sources', 'ui:toast']) xf.sub(name, v => sent.push([name, v]), {signal: listening.signal});
    Object.assign(mockDb, {measurement: 'metric', weight: 75, ftp: 200, sources: {theme: 'DARK'}});
});
afterEach(() => listening.abort());

const mount = () => { const el = document.createElement('rider-setup'); document.body.append(el); return el; };
const dialog = el => el.querySelector('dialog');
const next = el => el.querySelector('form').requestSubmit();
const set = (el, name, value) => {
    const f = el.querySelector(`[name="${name}"]${value !== undefined && el.querySelector(`[name="${name}"][type=radio]`) ? `[value="${value}"]` : ''}`);
    if(f.type === 'radio' || f.type === 'checkbox') f.checked = value !== false;
    else f.value = value;
    f.dispatchEvent(new Event('change', {bubbles: true}));
};

test('riders who were here before it are never asked; a new device and a new rider are', () => {
    localStorage.setItem('daft:welcome-skipped', '1');   // someone already used this device
    settleEarlierRiders();
    expect(needsSetup()).toBe(false);
    localStorage.clear();
    settleEarlierRiders();
    expect(needsSetup()).toBe(true);
});

test('Start on the welcome screen opens it; Later closes it for good', async () => {
    const el = mount();
    expect(dialog(el).hasAttribute('open')).toBe(false);
    xf.dispatch('welcome:started', 1);
    expect(dialog(el).hasAttribute('open')).toBe(true);
    expect(el.textContent).toContain('Step 1 of 5');
    el.querySelector('[data-setup-later]').click();
    expect(dialog(el).hasAttribute('open')).toBe(false);
    expect(needsSetup()).toBe(false);
});

test('every step into the settings the app has: name, units, sport, numbers (in pounds and per mile), privacy, look', async () => {
    const el = mount();
    el.open();
    // you
    set(el, 'name', 'Dirk');
    set(el, 'units', 'imperial');
    expect(sent.map(([n]) => n)).toContain('ui:measurement-switch');
    mockDb.measurement = 'imperial';
    next(el);
    expect(riders.current().name).toBe('Dirk');
    // sport: running only hides the cycling numbers
    set(el, 'sport', 'running');
    expect(sportsChoice()).toBe('running');
    next(el);
    expect(el.querySelector('[name=ftp]')).toBeNull();
    expect(el.querySelector('[name=hrCycling]')).toBeNull();
    expect(el.textContent).toContain('/mi');
    set(el, 'weight', '165');
    set(el, 'pace', '8:00');
    set(el, 'hrRunning', '172');
    next(el);
    expect(sent).toContainEqual(['ui:weight-set', 75]);
    expect(mockThresholds.own).toEqual({cycling: null, running: 172, runningPace: 298});   // 8:00 /mi is 4:58 /km
    // privacy
    set(el, 'audience', 'circle');
    set(el, 'trimM', '500');
    set(el, 'circleAvatar', false);
    set(el, 'suggested');
    next(el);
    expect([mockShare.settings.defaultAudience, mockShare.settings.trimM, mockAvatar.on]).toEqual(['circle', 500, false]);
    expect(mockShare.endpoints.relays[0]).toBe('wss://mine.example');
    expect(mockShare.endpoints.relays.length).toBeGreaterThan(1);
    // look: the last
    expect(el.querySelector('[type=submit]').textContent).toBe('Done');
    set(el, 'theme', 'OUTDOOR');
    set(el, 'mapTone', 'light');
    next(el);
    expect(sent).toContainEqual(['sources', {theme: 'OUTDOOR'}]);
    expect(mapTone()).toBe('light');
    expect(document.body.dataset.mapTone).toBe('light');
    expect(dialog(el).hasAttribute('open')).toBe(false);
    expect(needsSetup()).toBe(false);
    expect(sent.some(([n, v]) => n === 'ui:toast' && /All set/.test(v))).toBe(true);
});

test('left empty: nothing changes; back keeps what was typed', () => {
    const el = mount();
    el.open();
    next(el); next(el);
    set(el, 'ftp', '');
    set(el, 'weight', '');
    next(el);
    expect(sent.filter(([n]) => n === 'ui:ftp-set' || n === 'ui:weight-set')).toEqual([]);
    el.querySelector('[data-setup-back]').click();
    expect(el.textContent).toContain('Step 3 of 5');
});

test('pace as min:sec or seconds; nonsense is nothing', () => {
    expect(parsePace('4:45')).toBe(285);
    expect(parsePace('300')).toBe(300);
    expect(parsePace('')).toBeNull();
    expect(parsePace('fast')).toBeNull();
});
