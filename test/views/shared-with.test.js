/**
 * @jest-environment jsdom
 */
// Who each ride is shared with: Public, Mutual followers, circles by name; a circle left no longer counts.
jest.mock('../../src/daft-backend/index.js', () => {
    const circles = {
        m: {id: 'm', hidden: 'mutual', status: 'active'},
        c1: {id: 'c1', name: 'Tuesday crew', status: 'active'},
        old: {id: 'old', name: 'Left one', status: 'left'},
    };
    return {
        sharePosts: {posts: () => [{rideId: 'r1'}, {rideId: 'r3'}]},
        shareCircles: {
            get: id => circles[id] ?? null,
            posts: () => [{rideId: 'r1', circle: 'c1'}, {rideId: 'r1', circle: 'm'}, {rideId: 'r2', circle: 'm'}, {rideId: 'r4', circle: 'old'}],
        },
    };
});

import { setLocale } from '../../src/i18n/index.js';
import { sharedWith, sharedCounts, sharedIndex } from '../../src/views/shared-with.js';

beforeAll(() => setLocale('en'));

test('a ride lists Public, then Mutual, then its circles', () => {
    expect(sharedWith('r1').map(x => [x.key, x.kind, x.short])).toEqual([
        ['public', 'public', 'Public'], ['circle:m', 'mutual', 'Mutual'], ['circle:c1', 'circle', 'Tuesday crew']]);
    expect(sharedWith('r2').map(x => x.kind)).toEqual(['mutual']);
    expect(sharedWith('nope')).toEqual([]);
});

test('a circle the rider left no longer counts; counts are per ride', () => {
    expect(sharedIndex().has('r4')).toBe(false);
    expect(sharedCounts()).toEqual({public: 2, mutual: 2, circle: 1});
});

import { sharedAudiences, passes, takeBackAll } from '../../src/views/shared-with.js';

test('audiences with their rides, Public first; the filter passes what was shared with it', () => {
    expect(sharedAudiences().map(a => [a.key, a.rides.length])).toEqual([['public', 2], ['circle:m', 2], ['circle:c1', 1]]);
    const r1 = sharedWith('r1');
    expect(passes(r1, '')).toBe(true);
    expect(passes(r1, 'any')).toBe(true);
    expect(passes(r1, 'circle:c1')).toBe(true);
    expect(passes(sharedWith('r2'), 'public')).toBe(false);
    expect(passes([], 'any')).toBe(false);
});

test('Take back all goes ride by ride; one failing doesn\'t stop the rest', async () => {
    const unshare = jest.fn(async (circle, rideId) => { if(rideId === 'r1') throw new Error('relay down'); return true; });
    const progress = [];
    const res = await takeBackAll('circle:m', {gapMs: 0, onProgress: (d, n) => progress.push([d, n])}, {sharePosts: {}, shareCircles: {unshare}});
    expect(unshare.mock.calls).toEqual([['m', 'r1'], ['m', 'r2']]);
    expect(res).toEqual({done: 1, failed: 1});
    expect(progress).toEqual([[0, 2], [1, 2], [2, 2]]);
    const pub = jest.fn(async () => true);
    expect(await takeBackAll('public', {gapMs: 0}, {sharePosts: {unshare: pub}, shareCircles: {}})).toEqual({done: 2, failed: 0});
});
