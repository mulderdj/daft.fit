/**
 * @jest-environment jsdom
 */
// What a share starts from: a synced ride whose summary has no sport takes its file's.
jest.mock('../../src/training/history.js', () => ({
    history: {
        summaries: async () => [{id: 'r1', name: 'La Buisse', distance: 5000}, {id: 'r2', name: 'Loop', sport: 'cycling'}],
        rideFile: async () => ({view: new DataView(new ArrayBuffer(8))}),
    },
}));
jest.mock('../../src/training/fit-records.js', () => ({
    readRide: () => ({sport: 'run', samples: [{t: 0, cadence: 85}], laps: [], pauses: []}),
}));
jest.mock('../../src/views/analysis/ride-source.js', () => ({
    rideSource: {context: async () => ({ftp: 250}), shoes: async () => ({shoes: [], counts: null}), bikes: async () => ({bikes: [], counts: null})},
}));

import { loadRide } from '../../src/views/share-actions.js';

test('a summary without a sport takes the sport its file says', async () => {
    expect((await loadRide('r1')).summary.sport).toBe('run');
    expect((await loadRide('r2')).summary.sport).toBe('cycling');
});
