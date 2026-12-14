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
import '../../src/views/live-beacon-control.js';
import '../../src/views/live-now.js';
import { isPinned, notifiesFor, setCirclePref } from '../../src/live-share.js';

afterEach(() => { document.body.innerHTML = ''; mockLive.sending = null; mockLive.list = []; mockZones.n = 0; });

test('the control picks a circle, then shows the pill with Stop sharing', () => {
    document.body.innerHTML = '<live-beacon-control></live-beacon-control>';
    const el = document.querySelector('live-beacon-control');
    expect(el.hidden).toBe(false);
    expect(el.textContent).toContain('Share Live Beacon');
    el.querySelector('[data-live-act="menu"]').click();
    expect([...el.querySelectorAll('[data-live-act="start"]')].map(b => b.textContent)).toEqual(['Tuesday crew', 'Club']);
    expect(el.textContent).toContain('no private areas');
    el.querySelector('[data-circle="c1"]').click();
    expect(mockLive.start).toHaveBeenCalledWith('c1');
    expect(el.textContent).toContain('Live with Tuesday crew');
    el.querySelector('[data-live-act="menu"]').click();
    el.querySelector('[data-live-act="stop"]').click();
    expect(mockLive.stop).toHaveBeenCalled();
    expect(el.textContent).toContain('Share Live Beacon');
});

test('the pill says when the place is hidden; no tip once a private area exists', () => {
    mockZones.n = 1;
    mockLive.sending = {circle: 'c2', hidden: true};
    document.body.innerHTML = '<live-beacon-control></live-beacon-control>';
    const el = document.querySelector('live-beacon-control');
    expect(el.textContent).toContain('Live with Club · location hidden');
    mockLive.sending = null;
    xf.dispatch('live:changed', 'sending');
    el.querySelector('[data-live-act="menu"]').click();
    expect(el.textContent).not.toContain('no private areas');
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
