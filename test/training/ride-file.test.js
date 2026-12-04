/**
 * @jest-environment jsdom
 */
import './fake-idb.js';
import { idb } from '../../src/storage/idb.js';
import { history } from '../../src/training/history.js';
import { ApiError } from '../../src/account/api.js';

const STORES = ['session', 'workouts', 'activity', 'rideSummaries', 'plan', 'externalRides', 'hiddenRides', 'wellness', 'rideRatings', 'rideIntervals'];
let n = 0;
const fitBytes = tag => { const b = new Uint8Array(40).fill(tag); b[0] = 14; b.set([46, 70, 73, 84], 8); return b; };

beforeEach(async () => {
    await idb.start(`ride-file-${n++}`, 6, STORES);
    history.connect({api: null, linked: () => false});
});

describe('a ride\'s file for the ride page', () => {
    test('a ride still on this device: its own .fit, no server needed', async () => {
        await idb.put('activity', {id: 'r1', blob: new Blob([fitBytes(1)]), summary: {name: 'Mine'}});
        const out = await history.rideFile('r1');
        expect(out.view.getUint8(20)).toBe(1);
    });
    test('otherwise from the account server', async () => {
        const calls = [];
        history.connect({linked: () => true, api: {raw: async path => { calls.push(path); const b = fitBytes(2); return {arrayBuffer: async () => b.buffer}; }}});
        const out = await history.rideFile('garmin-111');
        expect(calls).toEqual(['/me/rides/garmin-111/file']);
        expect(out.view.getUint8(20)).toBe(2);
    });
    test('the server\'s reason comes through; without the server the file is just not on this device', async () => {
        history.connect({linked: () => true, api: {raw: async () => { throw new ApiError(404, 'intervals.icu doesn\'t hand out rides that came from Strava.', 'strava'); }}});
        expect(await history.rideFile('icu-i3')).toMatchObject({reason: 'strava'});
        history.connect({linked: () => true, api: {raw: async () => { throw new ApiError(0, 'The account server cannot be reached.'); }}});
        expect(await history.rideFile('icu-i3')).toMatchObject({reason: 'offline'});
        history.connect({linked: () => false, api: null});
        expect(await history.rideFile('garmin-1')).toMatchObject({reason: 'not-on-device'});
    });
});

describe('runs read once for the running progress cards', () => {
    test('recent unread runs are fetched; read, old, ridden and gone ones are not; a 404 isn\'t asked again', async () => {
        const run = (id, day, extra = {}) => idb.put('externalRides', {id, sport: 'running', day, start: Date.parse(day), name: id, ...extra});
        await run('garmin-new', '2026-11-20');
        await run('garmin-done', '2026-11-21', {runAnalysed: 4});
        await run('garmin-old', '2025-01-01');
        await run('icu-gone', '2026-11-22');
        await idb.put('externalRides', {id: 'garmin-ride', sport: 'cycling', day: '2026-11-22'});
        const calls = [];
        history.connect({linked: () => true, api: {raw: async path => {
            calls.push(path);
            if(path.includes('icu-gone')) throw new ApiError(404, 'Ride not found.', 'not-found');
            const b = fitBytes(3); return {arrayBuffer: async () => b.buffer};
        }}});
        const seen = [];
        const out = await history.backfillRuns({today: '2026-12-01', onProgress: p => seen.push(p)});
        expect(calls.sort()).toEqual(['/me/rides/garmin-new/file', '/me/rides/icu-gone/file']);
        expect(out).toEqual({read: 1, failed: 1});
        expect(seen.at(-1)).toEqual({done: 2, total: 2});
        expect((await idb.get('externalRides', 'garmin-new')).runAnalysed).toBe(4);
        expect((await idb.get('externalRides', 'icu-gone')).runUnreadable).toBe(true);
        calls.length = 0;
        await history.backfillRuns({today: '2026-12-01'});
        expect(calls).toEqual([]);
    });
});

describe('the intervals chosen for a ride sync like ratings', () => {
    test('a choice goes up; the server\'s come down; null goes back to automatic', async () => {
        const calls = [];
        let server = {'garmin-9': {mode: 'mile'}};
        history.connect({linked: () => true, api: {
            put: async (p, body) => { calls.push(['PUT', p, body]); server[decodeURIComponent(p.split('/').pop())] = body; return {ok: true}; },
            delete: async p => { calls.push(['DELETE', p]); delete server[decodeURIComponent(p.split('/').pop())]; return {ok: true}; },
            get: async p => (p === '/me/ride-intervals' ? {choices: {...server}} : {}),
            raw: async () => { throw new ApiError(404, 'none'); },
        }});
        await history.setRideIntervals('garmin-1', {mode: 'km'});
        expect(await history.rideIntervals('garmin-1')).toEqual({mode: 'km'});
        await history.syncRideIntervals();
        expect(calls).toContainEqual(['PUT', '/me/ride-intervals/garmin-1', {mode: 'km'}]);
        expect(await history.rideIntervals('garmin-9')).toEqual({mode: 'mile'});
        await history.setRideIntervals('garmin-1', null);
        await history.syncRideIntervals();
        expect(calls).toContainEqual(['DELETE', '/me/ride-intervals/garmin-1']);
        expect(await history.rideIntervals('garmin-1')).toBeNull();
    });
});
