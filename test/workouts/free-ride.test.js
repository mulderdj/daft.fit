/**
 * @jest-environment jsdom
 */
import { models } from '../../src/models/models.js';

describe('free ride', () => {
    test('the default: no steps', () => {
        const w = models.workout.default;
        expect(w.meta.name).toBe('Free ride');
        expect(w.intervals).toEqual([]);
        expect(models.workout.isFreeRide(w)).toBe(true);
    });

    test('first in the library, the built-in workouts after it', () => {
        const list = models.workouts.default;
        expect(list[0].meta.name).toBe('Free ride');
        expect(list[1].intervals.length).toBeGreaterThan(0);
        expect(list.filter(w => models.workout.isFreeRide(w))).toHaveLength(1);
    });

    test('chosen by its id', () => {
        const list = models.workouts.default;
        expect(models.workouts.get(list, 'free-ride').meta.name).toBe('Free ride');
    });
});
