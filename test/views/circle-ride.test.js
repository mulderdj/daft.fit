/**
 * @jest-environment jsdom
 */
const ID = 'c'.repeat(32), AUTHOR = 'ab'.repeat(32), POST = 'd'.repeat(32);
const mockState = {rides: [], samples: []};
const mockFetch = jest.fn(async () => new Uint8Array(4));
jest.mock('../../src/daft-backend/index.js', () => ({
    get shareCircles() {
        return {get: () => ({name: 'Crew'}), rides: () => mockState.rides, fetchFile: f => mockFetch(f)};
    },
}));
jest.mock('../../src/training/fit-records.js', () => ({readRide: () => ({samples: mockState.samples, pauses: []})}));
jest.mock('../../src/views/analysis/ride-chart.js', () => {});
jest.mock('../../src/views/charts/route-map.js', () => {});
jest.mock('../../src/views/rider-pill.js', () => ({placeRiderMenu: () => {}}));

import { xf } from '../../src/functions.js';
import { setLocale } from '../../src/i18n/index.js';
import '../../src/views/analysis/circle-ride.js';

const setTrack = jest.fn(), setCursor = jest.fn();
customElements.define('route-map', class extends HTMLElement { setTrack(x) { setTrack(x); } setCursor(x) { setCursor(x); } });
const FILE = {sha256: 'a'.repeat(64), key: 'k'};
const ride = (over = {}, summary = {}) => ({
    circle: ID, post: POST, author: AUTHOR, by: 'Bob', eventId: 'e', createdAt: 1, file: null, ...over,
    summary: {sport: 'cycling', name: 'Tempo', startMs: Date.UTC(2026, 11, 7, 9), durationS: 3900, distanceM: 30500, elevationGainM: 210, ...summary},
});
const settle = () => new Promise(r => setTimeout(r, 0));
async function mount() {
    const el = document.createElement('circle-ride');
    el.rideId = `circle:${ID}:${AUTHOR}:${POST}`;
    document.body.append(el);
    await settle();
    return el;
}

beforeEach(() => {
    setLocale('en');
    mockState.samples = [0, 1, 2].map(t => ({t, power: 200, lat: 45, lon: 5 + t}));
    jest.clearAllMocks();
    jest.spyOn(console, 'warn').mockImplementation(() => {});
});
afterEach(() => { document.body.innerHTML = ''; jest.restoreAllMocks(); });

describe('<circle-ride>', () => {
    test('without a file: the figures that were shared, and why there is no map', async () => {
        mockState.rides = [ride({}, {avgPowerW: 210})];
        const el = await mount();
        expect(el.textContent).toContain('Bob · Crew');
        expect(el.textContent).toContain('210 W');
        expect(el.textContent).not.toContain('heart rate');
        expect(el.textContent).toContain('without the ride file');
        expect(mockFetch).not.toHaveBeenCalled();
    });

    test('with a file: its curves and its route, without zones from this rider\'s FTP', async () => {
        mockState.rides = [ride({file: FILE})];
        const el = await mount();
        expect(mockFetch).toHaveBeenCalledWith(FILE);
        const {data} = el.querySelector('ride-chart');
        expect(data.samples).toHaveLength(3);
        expect(data.ftp).toBeNull();
        expect(data.analysis.hasPower).toBe(true);
        expect(setTrack.mock.calls[0][0].points).toHaveLength(3);
        el.querySelector('ride-chart').dispatchEvent(new CustomEvent('ride-chart:cursor', {detail: {index: 1}}));
        expect(setCursor).toHaveBeenLastCalledWith({lat: 45, lon: 6});
    });

    test('a file without positions: the curves, no map', async () => {
        mockState.samples = [0, 1].map(t => ({t, power: 200, lat: null, lon: null}));
        mockState.rides = [ride({file: FILE})];
        const el = await mount();
        expect(el.querySelector('route-map')).toBeNull();
        expect(el.querySelector('ride-chart')).not.toBeNull();
        expect(el.textContent).toContain('No route');
    });

    test('a file that can\'t be had: the figures stay, and Try again works', async () => {
        mockState.rides = [ride({file: FILE})];
        mockFetch.mockRejectedValueOnce(new Error('404'));
        const el = await mount();
        expect(el.textContent).toContain('30.5 km');
        expect(el.textContent).toContain('you and Bob have a file server in common');
        el.querySelector('[data-cr-retry]').click();
        await settle();
        expect(el.querySelector('ride-chart')).not.toBeNull();
    });

    test('opened from a link before the rides can be read: shows once they can', async () => {
        mockState.rides = [];
        const el = await mount();
        expect(el.textContent).toContain('no longer shared');
        mockState.rides = [ride({by: '<img src=x>'})];
        xf.dispatch('daft:identity', 1);
        expect(el.textContent).toContain('Tempo');
        expect(el.querySelector('img')).toBeNull();
    });
});
