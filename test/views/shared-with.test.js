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
