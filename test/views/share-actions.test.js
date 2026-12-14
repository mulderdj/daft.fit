/**
 * @jest-environment jsdom
 */
// What a share starts from: a synced ride whose summary has no sport takes its file's.
const DAY = 86_400_000, NOW = 1_800_000_000_000;
const mockSummaries = [{id: 'r1', name: 'La Buisse', distance: 5000, timestamp: NOW - 2 * DAY}, {id: 'r2', name: 'Loop', sport: 'cycling', timestamp: NOW - 40 * DAY},
    {id: 'r3', name: 'Old', sport: 'cycling', timestamp: NOW - 200 * DAY}, {id: 'r4', name: 'Bad', sport: 'cycling', timestamp: NOW - 3 * DAY}];
const mockReconcile = jest.fn(async () => {});
const sharePosts = {posts: () => [{rideId: 'r2'}], getSettings: () => ({categories: {public: {file: false}}})};
const shareCircles = {mutualId: () => 'm1', reconcileMutual: () => mockReconcile(), posts: () => [{circle: 'm1', rideId: 'r1'}, {circle: 'c2', rideId: 'r2'}],
    categoriesOf: () => ({file: true})};
const sent = jest.fn(async (ride) => { if(ride.summary.id === 'r4') throw new Error('relay down'); return {}; });
const deps = {sharePosts, shareCircles, share: sent};
jest.mock('../../src/training/history.js', () => ({
    history: {
        summaries: async () => mockSummaries,
        rideFile: async () => ({view: new DataView(new ArrayBuffer(8))}),
    },
}));
jest.mock('../../src/training/fit-records.js', () => ({
    readRide: () => ({sport: 'run', samples: [{t: 0, cadence: 85}], laps: [], pauses: []}),
}));
jest.mock('../../src/views/analysis/ride-source.js', () => ({
    rideSource: {context: async () => ({ftp: 250}), shoes: async () => ({shoes: [], counts: null}), bikes: async () => ({bikes: [], counts: null})},
}));

import { loadRide, shareEarlier } from '../../src/views/share-actions.js';

test('a summary without a sport takes the sport its file says', async () => {
    expect((await loadRide('r1')).summary.sport).toBe('run');
    expect((await loadRide('r2')).summary.sport).toBe('cycling');
});

test('earlier rides go to the mutual followers newest first, skipping those already there; one failing doesn\'t stop the rest', async () => {
    const progress = [];
    const res = await shareEarlier({audience: 'mutual', days: 90, now: NOW, gapMs: 0, onProgress: (d, n) => progress.push([d, n])}, deps);
    expect(mockReconcile).toHaveBeenCalled();
    expect(sent.mock.calls.map(c => [c[0].summary.id, c[1]])).toEqual([['r4', {audience: 'circle', circle: 'm1', withFile: true}], ['r2', {audience: 'circle', circle: 'm1', withFile: true}]]);
    expect(res).toEqual({shared: 1, skipped: 1, failed: 1});
    expect(progress).toEqual([[0, 2], [1, 2], [2, 2]]);
});

test('earlier rides in public: all of them, those already public skipped, the public file switch kept', async () => {
    sent.mockClear();
    sent.mockImplementation(async () => ({}));
    const res = await shareEarlier({audience: 'public', now: NOW, gapMs: 0}, deps);
    expect(sent.mock.calls.map(c => [c[0].summary.id, c[1]])).toEqual([['r1', {audience: 'public', withFile: false}], ['r4', {audience: 'public', withFile: false}], ['r3', {audience: 'public', withFile: false}]]);
    expect(res).toEqual({shared: 3, skipped: 1, failed: 0});
});
