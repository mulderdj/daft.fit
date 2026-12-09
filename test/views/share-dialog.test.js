/**
 * @jest-environment jsdom
 */
// The Share dialog: several audiences at once, each from its own switches.
const mockShare = jest.fn(async () => 'shared');
const mockCats = {
    a: {power: true, hr: true, load: true, gps: false, file: true, notes: false, cadence: true, speed: true, elevation: false, laps: true, dynamics: true, sensors: false, thresholds: false, gear: false},
    b: {power: false, hr: false, load: false, gps: true, file: true, notes: false, cadence: true, speed: true, elevation: true, laps: true, dynamics: false, sensors: false, thresholds: false, gear: true},
};
const mockPublic = {power: false, hr: false, load: false, gps: false, file: false, notes: false, cadence: true, speed: true, elevation: false, laps: false, dynamics: false, sensors: false, thresholds: false, gear: false};
const mockRide = {
    summary: {id: 'r1', start: Date.UTC(2026, 11, 7, 9), name: 'Loop', sport: 'cycling', duration: 60, distance: 500, avgPower: 200, avgHr: 140, notes: 'Windy'},
    samples: Array.from({length: 60}, (_, t) => ({t, power: 200, heartRate: 140, cadence: 90, speed: 8, distance: t * 8, altitude: 10, lat: 45, lon: 5 + t / 1e4})),
    laps: [{start: 0, end: 60}], pauses: [], gear: 'Gravel',
};
jest.mock('../../src/views/share-actions.js', () => ({
    shareRide: (...a) => mockShare(...a),
    isPhoneRide: async () => false,
    canAskPhone: async () => false,
    loadRide: async () => mockRide,
}));
jest.mock('../../src/daft-backend/index.js', () => ({
    sharing: {getEndpoints: () => ({relays: ['wss://r.test'], blossom: []})},
    sharePosts: {
        posts: () => [],
        getSettings: () => ({defaultAudience: 'private', trimM: 0, zones: [], categories: {circle: mockCats.a, public: mockPublic}}),
    },
    shareCircles: {
        list: () => [{id: 'a', name: 'Coach', status: 'active'}, {id: 'b', name: 'Buddies', status: 'active'}],
        categoriesOf: (id) => mockCats[id],
    },
}));

import { setLocale } from '../../src/i18n/index.js';
import { openShareDialog } from '../../src/views/share-dialog.js';

const settle = () => new Promise(r => setTimeout(r, 0));
const dlg = () => document.querySelector('#dialog--share');
const box = (v) => dlg().querySelector(`input[name="cat"][value="${v}"]`);
const to = (v) => { const i = dlg().querySelector(`input[name="to"][value="${v}"]`); i.checked = !i.checked; i.dispatchEvent(new Event('change', {bubbles: true})); };

// jsdom has no modal dialogs
HTMLDialogElement.prototype.showModal ??= function () { this.open = true; };
HTMLDialogElement.prototype.close ??= function () { this.open = false; this.dispatchEvent(new Event('close')); };

beforeEach(() => { setLocale('en'); localStorage.clear(); mockShare.mockClear(); document.body.innerHTML = ''; });

test('nothing chosen at first when there are circles; Share waits for a choice', async () => {
    openShareDialog('r1');
    await settle(); await settle();
    const ok = dlg().querySelector('[data-share="ok"]');
    expect(ok.disabled).toBe(true);
    expect(box('power').disabled).toBe(true);
    expect(dlg().textContent).toContain('Choose who sees it.');
});

test('two circles: a switch they agree on shows it, one they differ on a dash; setting it sets it for both', async () => {
    const done = openShareDialog('r1');
    await settle(); await settle();
    to('circle:a'); to('circle:b');
    expect(box('cadence').checked).toBe(true);
    expect(box('power').indeterminate).toBe(true);
    expect(box('gps').indeterminate).toBe(true);
    expect(box('sensors').closest('label').hidden).toBe(true);   // the ride has none
    expect(dlg().querySelector('[data-share-mixed]').hidden).toBe(false);
    const ok = dlg().querySelector('[data-share="ok"]');
    expect(ok.textContent).toBe('Share with 2');
    expect(dlg().querySelector('[data-share-what]').textContent).toMatch(/Coach: .*power.*Buddies: /s);

    box('gps').click();   // a dash, clicked: on for both
    expect(box('gps').checked && !box('gps').indeterminate).toBe(true);
    box('file').click();  // the file off: what only goes in it can't be chosen
    expect(box('cadence').disabled).toBe(true);
    expect(box('power').disabled).toBe(false);
    box('file').click();

    ok.click();
    await done;
    expect(mockShare).toHaveBeenCalledTimes(2);
    const [[, a], [, b]] = mockShare.mock.calls;
    expect([a.circle, a.categories.power, a.categories.gps, a.withFile]).toEqual(['a', true, true, true]);
    expect([b.circle, b.categories.power, b.categories.gps, b.categories.gear]).toEqual(['b', false, true, true]);
    expect(JSON.parse(localStorage.getItem('daft.share.lastTo'))).toEqual(['circle:a', 'circle:b']);
});

test('Public never gets the notes; with only Public the switch is gone', async () => {
    openShareDialog('r1');
    await settle(); await settle();
    to('public');
    expect(box('notes').closest('label').hidden).toBe(true);
    to('circle:a');
    expect(box('notes').closest('label').hidden).toBe(false);
    expect(box('notes').checked).toBe(false);
});
