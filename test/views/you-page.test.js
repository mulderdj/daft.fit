/**
 * @jest-environment jsdom
 */
const mockPlatform = {android: false};
jest.mock('../../src/platform/index.js', () => ({get platform() { return mockPlatform; }}));
jest.mock('../../src/daft-backend/index.js', () => ({
    get daftBackend() { return {identity: {ensureIdentity: () => ({pubkey: 'ab'.repeat(32)})}}; },
}));
jest.mock('../../src/views/circles-panel.js', () => ({}));
jest.mock('../../src/views/challenges-panel.js', () => ({}));
jest.mock('../../src/views/shoes-panel.js', () => ({}));
jest.mock('../../src/views/bikes-panel.js', () => ({}));
jest.mock('../../src/views/athletes-panel.js', () => ({}));

import { xf } from '../../src/functions.js';
import { youSection, startYouBadge, setWaiting } from '../../src/views/you-page.js';
import { pageFromHash, youSectionFromHash, navigateBack, startNavigation } from '../../src/views/navigation.js';

function mount(active = true) {
    document.body.innerHTML = `<div id="you-page" class="page${active ? ' active' : ''}" page="you"><you-page></you-page></div>
        <page-btn id="you-tab-btn"><span data-you-badge hidden></span></page-btn>`;
    return document.querySelector('you-page');
}
const section = name => window.dispatchEvent(new CustomEvent('you:section', {detail: name}));

afterEach(() => {
    document.body.innerHTML = '';
    mockPlatform.android = false;
    setWaiting(0);
    history.replaceState(null, '', '#');
});

describe('You page', () => {
    test('shows the athlete, the DAFT.fit ID and six rows, each a #you/<section> link', () => {
        const el = mount();
        expect(el.querySelector('.you__name').textContent).toBe('Athlete 1');
        expect(el.querySelector('.you__id code').textContent).toBe('abababab…abab');
        expect([...el.querySelectorAll('.you__row')].map(a => a.getAttribute('href')))
            .toEqual(['#you/profile', '#you/equipment', '#you/challenges', '#you/following', '#you/circles', '#you/athletes']);
        expect(el.querySelector('[data-you-row="profile"] .you__row-hint').textContent).toMatch(/^FTP \d+ W · \d+ kg$/);
        expect(el.querySelector('.you__requests')).toBeNull();
    });

    test('a section opens as its own view, mounting only its panel; leaving You closes it', () => {
        const el = mount();
        section('circles');
        expect(el.querySelector('.you__rows')).toBeNull();
        expect(el.querySelector('.you__view-head .page-head__title').textContent).toBe('Circles');
        expect(el.querySelector('circles-panel')).not.toBeNull();
        expect(el.querySelector('challenges-panel').getAttribute('section')).toBe('clubs');
        expect(el.querySelector('.you__back').getAttribute('href')).toBe('#you');

        xf.dispatch('db:page', {page: 'progress'});
        expect(el.querySelector('circles-panel')).toBeNull();
        expect(el.querySelector('.you__rows')).not.toBeNull();
    });

    test('the You tab while a section is open goes back to the list', () => {
        const el = mount();
        xf.dispatch('db:page', {page: 'you'});
        section('athletes');
        expect(el.querySelector('athletes-panel')).not.toBeNull();
        xf.dispatch('ui:page-set', 'you');
        expect(el.querySelector('athletes-panel')).toBeNull();
        expect(el.querySelector('.you__rows')).not.toBeNull();
    });

    test('the gear opens Settings', () => {
        const el = mount();
        const pages = [];
        const ac = new AbortController();
        xf.sub('ui:page-set', p => pages.push(p), {signal: ac.signal});
        el.querySelector('[data-you="settings"]').click();
        expect(pages).toEqual(['settings']);
        ac.abort();
    });

    test('section names: aliases map, unknown names show the list', () => {
        expect(youSection('shoes')).toBe('equipment');
        expect(youSection('riders')).toBe('athletes');
        expect(youSection('Profile')).toBe('profile');
        expect(youSection('nope')).toBe('');
        expect(youSection(null)).toBe('');
    });
});

describe('requests from the computer', () => {
    test('the phone shows a badge on the You tab and a Review line', async () => {
        mockPlatform.android = true;
        const el = mount();
        startYouBadge({count: async () => 2});
        await new Promise(r => setTimeout(r, 0));
        const badge = document.querySelector('[data-you-badge]');
        expect(badge.hidden).toBe(false);
        expect(badge.textContent).toBe('2');
        expect(el.querySelector('.you__requests').getAttribute('href')).toBe('#settings/devices');
        expect(el.querySelector('.you__requests').textContent).toContain('Requests from your computer: 2');

        xf.dispatch('phone:requests', 0);
        expect(badge.hidden).toBe(true);
        expect(el.querySelector('.you__requests')).toBeNull();
    });

    test('nothing off the phone', async () => {
        const count = jest.fn(async () => 3);
        startYouBadge({count});
        expect(count).not.toHaveBeenCalled();
    });
});

describe('You routes', () => {
    test('#you and #you/<section> open You', () => {
        expect(pageFromHash('#you')).toBe('you');
        expect(pageFromHash('#you/profile')).toBe('you');
        expect(youSectionFromHash('#You/Circles')).toBe('circles');
        expect(youSectionFromHash('#you')).toBeNull();
    });

    test('Back steps out of a section before it leaves You', () => {
        startNavigation();
        mount();
        xf.dispatch('db:page', {page: 'progress'});
        xf.dispatch('db:page', {page: 'you'});
        history.replaceState(null, '', '#you/profile');
        section('profile');
        const pages = [];
        const ac = new AbortController();
        xf.sub('ui:page-set', p => pages.push(p), {signal: ac.signal});

        expect(navigateBack()).toBe(true);
        expect(location.hash).toBe('#you');
        expect(document.querySelector('you-page .you__rows')).not.toBeNull();
        expect(pages).toEqual([]);

        expect(navigateBack()).toBe(true);
        expect(pages).toEqual(['progress']);
        ac.abort();
    });
});
