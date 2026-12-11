/**
 * @jest-environment jsdom
 */
const mockID = 'c'.repeat(32), mockAUTHOR = 'ab'.repeat(32), mockPOST = 'd'.repeat(32);
const ID = mockID, AUTHOR = mockAUTHOR, POST = mockPOST;
const mockState = {rides: [], samples: [], comments: []};
const mockAdd = jest.fn(async () => {}), mockRemove = jest.fn(async () => {}), mockTakeBack = jest.fn(async () => {});
const mockFetch = jest.fn(async () => new Uint8Array(4));
jest.mock('../../src/daft-backend/index.js', () => ({
    get shareCircles() {
        return {get: () => ({name: 'Crew'}), rides: () => mockState.rides, notes: () => mockState.notes ?? [], fetchFile: f => mockFetch(f), rsvps: () => new Map(),
            comments: () => new Map([[`30078:${mockAUTHOR}:daft.fit:circle:${mockID}:${mockPOST}`, mockState.comments]]),
            isMine: x => x.author === 'me', addComment: (r, x) => mockAdd(r, x), removeComment: id => mockRemove(id), takeBack: r => mockTakeBack(r)};
    },
    refreshCircles: async () => {},
}));
jest.mock('../../src/training/fit-records.js', () => ({readRide: () => ({samples: mockState.samples, pauses: []})}));
jest.mock('../../src/views/analysis/ride-chart.js', () => {});
jest.mock('../../src/views/charts/route-map.js', () => {});
jest.mock('../../src/views/analysis/ride-insights.js', () => {});
jest.mock('../../src/views/analysis/run-insights.js', () => {});
jest.mock('../../src/views/analysis/interval-table.js', () => {});
jest.mock('../../src/views/analysis/ride-cards.js', () => {});
jest.mock('../../src/views/analysis/run-cards.js', () => {});
jest.mock('../../src/views/confirm.js', () => ({confirmAction: async () => true}));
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
    mockState.comments = [];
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

    test('with a file: the analysis of one\'s own ride page, read-only; zones and W\' only with the other\'s FTP', async () => {
        mockState.samples = Array.from({length: 600}, (_, t) => ({t, power: t % 120 < 60 ? 320 : 150, heartRate: 150, cadence: 90, speed: 9, distance: t * 9}));
        mockState.rides = [ride({file: FILE})];
        let el = await mount();
        expect(el.querySelector('interval-table').data.readOnly).toBe(true);
        expect(el.querySelector('ride-insights').data.summaries).toEqual([]);
        const cards = el.querySelector('ride-cards').data;
        expect([cards.analysis.powerZones, cards.analysis.wbal, cards.ftp]).toEqual([null, null, null]);
        expect(el.querySelector('run-cards')).toBeNull();
        document.body.innerHTML = '';

        mockState.rides = [ride({file: FILE}, {thresholds: {ftpW: 250, lthrBpm: 165}, gear: 'Grey gravel bike'})];
        el = await mount();
        const withFtp = el.querySelector('ride-cards').data;
        expect(withFtp.ftp).toBe(250);
        expect(withFtp.analysis.powerZones.length).toBeGreaterThan(0);
        expect(withFtp.analysis.hrZones.length).toBeGreaterThan(0);
        expect(el.textContent).toContain('Bike: Grey gravel bike');
    });

    test('a shared run: pace in the figures, its splits and dynamics, no power zones', async () => {
        mockState.samples = Array.from({length: 600}, (_, t) => ({t, heartRate: 150, cadence: 85, speed: 3.3, distance: t * 3.3, stanceTime: 250}));
        mockState.rides = [ride({file: FILE}, {sport: 'running', durationS: 600, distanceM: 1980, gear: 'Trail shoes'})];
        const el = await mount();
        expect(el.querySelector('.rp-facts').textContent).toMatch(/Pace5:0\d \/km/);
        expect(el.querySelector('run-cards').data.run.pace).toBeGreaterThan(0);
        expect(el.querySelector('run-insights')).not.toBeNull();
        expect(el.querySelector('ride-chart').data.run).not.toBeNull();
        expect(el.querySelector('ride-cards').data.analysis.powerZones).toBeNull();
        expect(el.textContent).toContain('Shoes: Trail shoes');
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

    test('comments: listed, sent, only one\'s own deleted; a draft survives new ones', async () => {
        mockState.rides = [ride()];
        mockState.comments = [{id: '1', author: 'x', by: 'Ann', createdAt: 1, text: '<img src=x>'}, {id: '2', author: 'me', by: 'Me', createdAt: 2, text: 'Hi'}];
        const el = await mount();
        expect(el.querySelector('img')).toBeNull();
        expect([...el.querySelectorAll('[data-cr-delete]')].map(b => b.getAttribute('data-cr-delete'))).toEqual(['2']);
        expect(el.querySelector('[data-cr-takeback]')).toBeNull();
        const box = el.querySelector('textarea');
        box.value = 'Nice';
        mockState.comments = [...mockState.comments, {id: '3', author: 'x', by: 'Ann', createdAt: 3, text: 'More'}];
        xf.dispatch('circles:changed', 1);
        expect(el.textContent).toContain('More');
        expect(el.querySelector('textarea').value).toBe('Nice');
        el.querySelector('form').dispatchEvent(new Event('submit', {bubbles: true, cancelable: true}));
        await settle();
        expect(mockAdd).toHaveBeenCalledWith(mockState.rides[0], 'Nice');
        expect(box.value).toBe('');
        el.querySelector('[data-cr-delete]').click();
        expect(mockRemove).toHaveBeenCalledWith('2');
    });

    test('a comment that can\'t be sent stays in the box', async () => {
        mockState.rides = [ride()];
        mockAdd.mockRejectedValueOnce(new Error('no'));
        const el = await mount();
        el.querySelector('textarea').value = 'Nice';
        el.querySelector('form').dispatchEvent(new Event('submit', {bubbles: true, cancelable: true}));
        await settle();
        expect(el.querySelector('textarea').value).toBe('Nice');
        expect(el.querySelector('form button').disabled).toBe(false);
    });

    test('the rider\'s own ride can be taken back', async () => {
        mockState.rides = [ride({author: 'me'})];
        const el = document.createElement('circle-ride');
        el.rideId = `circle:${ID}:me:${POST}`;
        document.body.append(el);
        el.querySelector('[data-cr-takeback]').click();
        await settle();
        expect(mockTakeBack).toHaveBeenCalledWith(mockState.rides[0]);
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
    test('a post: its text and photo, and comments; no figures', async () => {
        URL.createObjectURL = jest.fn(() => 'blob:photo');
        mockState.rides = [];
        mockState.notes = [{circle: ID, post: POST, author: AUTHOR, by: 'Ann', eventId: 'e', createdAt: Date.UTC(2026, 11, 8, 10) / 1000,
            type: 'announce', text: 'Kit is in <b>now</b>', photo: {...FILE, w: 1600, h: 1200}}];
        const el = await mount();
        await settle();
        expect(el.querySelector('.rp-title').textContent).toBe('Announcement');
        expect(el.querySelector('.cr-note__text').textContent).toBe('Kit is in <b>now</b>');
        expect(mockFetch).toHaveBeenCalledWith(expect.objectContaining(FILE));
        expect(el.querySelector('img.cr-photo').getAttribute('src')).toBe('blob:photo');
        expect(el.querySelector('[data-cr-takeback]')).toBeNull();
        expect(el.querySelector('.rp-facts')).toBeNull();
        expect(el.querySelector('.dd-comment-form')).not.toBeNull();
        mockState.notes = [];
    });
});

describe('<circle-ride> a group ride', () => {
    const note = route => ({circle: ID, post: POST, author: AUTHOR, by: 'Bob', eventId: 'e', createdAt: 1, type: 'ride', text: '', photo: null,
        ride: {title: 'Sunday loop', startAt: Date.UTC(2026, 11, 13, 8), place: '', route: {sha256: 'a'.repeat(64), key: 'k', format: 'gpx', name: 'Loop', distanceM: 3000, climbM: 40}}});
    const gpx = ele => new TextEncoder().encode(`<gpx><trk><trkseg>${Array.from({length: 30}, (_, i) =>
        `<trkpt lat="${45 + i * 0.001}" lon="5">${ele ? `<ele>${100 + i}</ele>` : ''}</trkpt>`).join('')}</trkseg></trk></gpx>`);

    test('the route on the map with its elevation profile; a route without altitude has no profile', async () => {
        mockState.rides = [];
        mockState.notes = [note()];
        mockFetch.mockResolvedValueOnce(gpx(true));
        let el = await mount();
        await settle(); await settle();
        expect(el.querySelector('.rp-route route-map')).not.toBeNull();
        expect(el.querySelector('.rp-route svg.elev-svg')).not.toBeNull();
        document.body.innerHTML = '';
        mockFetch.mockResolvedValueOnce(gpx(false));
        el = await mount();
        await settle(); await settle();
        expect(el.querySelector('.rp-route route-map')).not.toBeNull();
        expect(el.querySelector('.rp-route svg.elev-svg')).toBeNull();
        mockState.notes = [];
    });
});
