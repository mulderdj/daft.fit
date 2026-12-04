/**
 * @jest-environment jsdom
 */
import './fake-idb.js';
import { idb } from '../../src/storage/idb.js';
import { history } from '../../src/training/history.js';

const STORES = ['session', 'workouts', 'activity', 'rideSummaries', 'plan', 'externalRides', 'hiddenRides', 'wellness', 'rideRatings', 'rideIntervals'];
let n = 0;
const fitBytes = tag => { const b = new Uint8Array(40).fill(tag); b[0] = 14; b.set([46, 70, 73, 84], 8); return b; };

beforeEach(async () => {
    await idb.start(`ride-file-${n++}`, 6, STORES);
});

describe('a ride\'s file for the ride page', () => {
    test('a ride still on this device: its own .fit, no server needed', async () => {
        await idb.put('activity', {id: 'r1', blob: new Blob([fitBytes(1)]), summary: {name: 'Mine'}});
        const out = await history.rideFile('r1');
        expect(out.view.getUint8(20)).toBe(1);
    });
    test('a ride from elsewhere without its file here is just not on this device', async () => {
        expect(await history.rideFile('garmin-1')).toMatchObject({reason: 'not-on-device'});
    });
});
