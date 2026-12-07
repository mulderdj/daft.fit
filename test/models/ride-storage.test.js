/**
 * @jest-environment jsdom
 */

jest.mock('../../src/storage/idb.js', () => ({
    idb: {remove: jest.fn(), put: jest.fn(), get: jest.fn(), getAll: jest.fn(async () => [])},
}));

import { xf } from '../../src/functions.js';
import { db } from '../../src/db.js';
import { models } from '../../src/models/models.js';
import { idb } from '../../src/storage/idb.js';

const rides = n => Array.from({length: n}, (_, i) => ({id: `r${i}`, timestamp: n - i}));

describe('rides kept on this device', () => {
    let removed;
    beforeEach(() => {
        localStorage.clear();
        removed = [];
        idb.remove.mockImplementation((_, id) => { removed.push(id); });
    });

    test('keeps every ride by default: this device holds the only copy', () => {
        expect(models.activity.capacity).toBe(0);
        const list = rides(7);
        models.activity.add({id: 'new', timestamp: 99}, list);
        expect(list).toHaveLength(8);
        expect(list[0].id).toBe('new');
        expect(removed).toEqual([]);
    });

    test('7 still removes the oldest beyond it', () => {
        models.activity.setCapacity(7, []);
        const list = rides(7);
        models.activity.add({id: 'new', timestamp: 99}, list);
        expect(list).toHaveLength(7);
        expect(removed).toEqual(['r6']);
    });

    test('a higher setting keeps more', () => {
        models.activity.setCapacity(25, []);
        const list = rides(20);
        models.activity.add({id: 'new', timestamp: 99}, list);
        expect(list).toHaveLength(21);
        expect(removed).toEqual([]);
    });

    test('lowering removes the oldest', () => {
        const list = rides(30);
        expect(models.activity.setCapacity(25, list)).toEqual(['r29', 'r28', 'r27', 'r26', 'r25']);
        expect(list).toHaveLength(25);
    });

    test('all keeps everything', () => {
        const list = rides(150);
        models.activity.setCapacity(0, list);
        expect(models.activity.capacity).toBe(0);
        models.activity.add({id: 'new', timestamp: 999}, list);
        expect(list).toHaveLength(151);
        expect(removed).toEqual([]);
    });

    test('an invalid stored value falls back to keeping every ride', () => {
        models.activity.setCapacity(13, []);
        expect(models.activity.capacity).toBe(0);
    });

    test('usage counts rides and their file sizes', async () => {
        idb.getAll.mockResolvedValueOnce([{blob: {size: 1000}}, {blob: {size: 2500}}]);
        await expect(models.activity.usage()).resolves.toEqual({count: 2, bytes: 3500, garmin: {count: 0, bytes: 0}});
    });

    test('files downloaded from Garmin are no recorded rides: not listed, not kept rides, never trimmed, but their space shows', async () => {
        const records = [
            {id: 'r1', blob: {size: 1000}, summary: {id: 'r1', timestamp: 5}},
            {id: 'garmin-1', source: 'garmin-fit', blob: {size: 9000}, summary: {id: 'garmin-1', timestamp: 9}},
        ];
        idb.getAll.mockResolvedValueOnce(records);
        await expect(models.activity.usage()).resolves.toEqual({count: 1, bytes: 1000, garmin: {count: 1, bytes: 9000}});
        idb.getAll.mockResolvedValueOnce(records);
        await expect(models.activity.restore()).resolves.toEqual([{id: 'r1', timestamp: 5}]);
    });

    test('watch:stopped preserves session records and dispatches activity:save:fail on QuotaExceededError', async () => {
        const quotaErr = Object.assign(new Error('QuotaExceededError'), { name: 'QuotaExceededError' });
        idb.put.mockRejectedValueOnce(quotaErr);

        const errSpy = jest.spyOn(console, 'error').mockImplementation(() => {});
        const events = [];
        const ac = new AbortController();
        xf.sub('activity:save:success', () => events.push('success'), { signal: ac.signal });
        xf.sub('activity:save:fail', () => events.push('fail'), { signal: ac.signal });
        xf.sub('activity:add', () => events.push('add'), { signal: ac.signal });

        db.records = [{ timestamp: Date.now(), power: 220, cadence: 90, speed: 8, distance: 100 }];
        db.elapsed = 120;
        db.activity = [];

        try {
            xf.dispatch('watch:stopped');
            await new Promise(resolve => setTimeout(resolve, 0));

            expect(events).toEqual(['fail']);
            expect(db.records).toHaveLength(1);
            expect(db.activity).toEqual([]);
        } finally {
            ac.abort();
            errSpy.mockRestore();
        }
    });
});
