/**
 * @jest-environment jsdom
 */
// Phase 9c UI: the Share Live Beacon control on the ride screen (hidden
// without circles; picker, then a pill with Stop; the private-area tip), the
// Live Now card on Feed (map, strip, stale, finished, hidden place, indoor),
// and pin / notify per circle, local only, notify on for pinned circles.
const mockLive = {sending: null, list: [], start: jest.fn(), stop: jest.fn()};
const mockCircles = [{id: 'c1', name: 'Tuesday crew'}, {id: 'c2', name: 'Club'}];
const mockZones = {n: 0};
jest.mock('../../src/daft-backend/index.js', () => ({
    liveBeacon: {
        sending: () => mockLive.sending,
        start: (id) => { mockLive.start(id); mockLive.sending = {circle: id, hidden: false}; },
        stop: () => { mockLive.stop(); mockLive.sending = null; },
        push: () => {},
        follow: () => {},
        unfollow: () => {},
        liveIn: () => mockLive.list,
    },
    shareCircles: {
        liveKeys: () => mockCircles.map(c => ({circle: c.id})),
        get: id => mockCircles.find(c => c.id === id) ?? null,
        memberNames: () => [{pubkey: 'p1', name: 'Ann'}],
    },
    sharePosts: {getSettings: () => ({zones: Array.from({length: mockZones.n}, () => ({})), trimM: 300})},
}));

import { xf } from '../../src/functions.js';
import '../../src/views/activity-kind-select.js';
import '../../src/views/rider-menu.js';
import '../../src/views/live-now.js';
import { isPinned, notifiesFor, setCirclePref } from '../../src/live-share.js';

afterEach(() => { document.body.innerHTML = ''; mockLive.sending = null; mockLive.list = []; mockZones.n = 0; });

function mountPlay() {
    document.body.innerHTML = `<div id="watch-start" role="button" tabindex="0"><span data-kind-badge></span></div><activity-kind-select></activity-kind-select>`;
    const start = document.querySelector('#watch-start');
    const open = () => start.dispatchEvent(new MouseEvent('contextmenu', {bubbles: true, cancelable: true}));
    return {start, menu: document.querySelector('.kind-menu'), open};
}

test('the Play menu offers the circles to share with, then Stop sharing; Play and the You pill go red while live', () => {
    const {start, menu, open} = mountPlay();
    document.body.insertAdjacentHTML('beforeend', '<rider-menu></rider-menu>');
    const badge = document.querySelector('[data-live-badge]');
    expect(badge.hidden).toBe(true);
    open();
    expect(menu.textContent).toContain('Share Live Beacon');
    expect([...menu.querySelectorAll('[data-live-act="start"]')].map(b => b.textContent.trim())).toEqual(['Tuesday crew', 'Club']);
    expect(menu.textContent).toContain('no private areas');
    menu.querySelector('[data-circle="c1"]').click();
    expect(mockLive.start).toHaveBeenCalledWith('c1');
    xf.dispatch('live:changed', 'sending');
    expect(start.dataset.live).toBe('1');
    expect(badge.hidden).toBe(false);
    expect(badge.getAttribute('aria-label')).toBe('Live with Tuesday crew');
    open();
    expect(menu.textContent).toContain('Live with Tuesday crew');
    menu.querySelector('[data-live-act="stop"]').click();
    expect(mockLive.stop).toHaveBeenCalled();
    xf.dispatch('live:changed', 'sending');
    expect(start.dataset.live).toBeUndefined();
    expect(badge.hidden).toBe(true);
});

test('during a paused ride the menu offers only the live part; the You badge says when the place is hidden', () => {
    mockZones.n = 1;
    const {menu, open} = mountPlay();
    document.body.insertAdjacentHTML('beforeend', '<rider-menu></rider-menu>');
    xf.dispatch('db:watchStatus', {watchStatus: 'paused'});
    open();
    expect(menu.hidden).toBe(false);
    expect(menu.querySelector('[data-kind]')).toBeNull();
    expect(menu.textContent).not.toContain('no private areas');
    mockLive.sending = {circle: 'c2', hidden: true};
    xf.dispatch('live:changed', 'sending');
    expect(document.querySelector('[data-live-badge]').getAttribute('aria-label')).toBe('Live with Club · location hidden');
    xf.dispatch('db:watchStatus', {watchStatus: 'stopped'});
});

const point = (over = {}) => ({status: 'live', seq: 1, t: Date.now(), pos: {lat: 52, lon: 5}, speed: 8, power: 240, hr: 150, cadence: 90, dist: 12_300, elapsed: 1800, sport: 'cycling', ...over});

test('Live Now: who, where, the numbers; a stale point greys out; a finished ride says so', () => {
    mockLive.list = [
        {beacon: 'b1', circle: 'c1', rider: 'p1', point: point(), trail: [{lat: 52, lon: 5}]},
        {beacon: 'b2', circle: 'c2', rider: 'p1', point: point({t: Date.now() - 120_000}), trail: [{lat: 52, lon: 5}]},
        {beacon: 'b3', circle: 'c2', rider: 'p1', point: point({status: 'ended', pos: null}), trail: []},
        {beacon: 'b4', circle: 'c1', rider: 'p1', point: point({status: 'hidden', pos: null}), trail: []},
        {beacon: 'b5', circle: 'c1', rider: 'p1', point: point({pos: null, sport: 'running', speed: 3.33}), trail: []},
    ];
    document.body.innerHTML = '<live-now></live-now>';
    const el = document.querySelector('live-now');
    const riders = el.querySelectorAll('.live-now__rider');
    expect(el.hidden).toBe(false);
    expect(riders[0].textContent).toContain('Ann');
    expect(riders[0].textContent).toContain('Tuesday crew');
    expect(riders[0].querySelector('route-map')).not.toBeNull();
    expect(riders[0].textContent).toContain('240 W');
    expect(riders[0].textContent).toContain('28.8 km/h');
    expect(riders[1].classList.contains('live-now__rider--stale')).toBe(true);
    expect(riders[1].textContent).toMatch(/Last update 2 minutes ago/);
    expect(riders[2].textContent).toContain('Ride finished');
    expect(riders[2].textContent).not.toContain('240 W');
    expect(riders[3].textContent).toContain('Location hidden');
    expect(riders[4].textContent).toContain('Riding indoors');
    expect(riders[4].textContent).toContain('/km');
});

test('Live Now hides with nobody live', () => {
    document.body.innerHTML = '<live-now></live-now>';
    expect(document.querySelector('live-now').hidden).toBe(true);
});

test('pin and notify are per circle; notify follows pin until set', () => {
    expect(isPinned('c1')).toBe(false);
    expect(notifiesFor('c1')).toBe(false);
    setCirclePref('c1', {pinned: true});
    expect(notifiesFor('c1')).toBe(true);
    setCirclePref('c1', {notify: false});
    expect(notifiesFor('c1')).toBe(false);
    expect(isPinned('c1')).toBe(true);
    expect(notifiesFor('c2')).toBe(false);
});
