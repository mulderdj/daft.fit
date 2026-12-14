let mockRecords = [];
jest.mock('../../src/fit/decoder.js', () => ({ decodeFit: () => mockRecords }));
const { workoutFromFit } = require('../../src/training/fit-workout.js');

const data = (name, fields) => ({ type: 'data', name, fields });
const step = (i, f) => data('workout_step', { message_index: i, ...f });

describe('workoutFromFit', () => {
    test('time steps, watts as a share of FTP, % FTP, a zone, repeats unrolled', () => {
        mockRecords = [
            data('workout', { wkt_name: 'Over-unders' }),
            step(0, { duration_type: 'time', duration_value: 600000, target_type: 'power', custom_target_value_low: 1100, custom_target_value_high: 1150, intensity: 'warmup' }),
            step(1, { duration_type: 'time', duration_value: 60000, target_type: 'power', custom_target_value_low: 105, custom_target_value_high: 115 }),
            step(2, { duration_type: 'time', duration_value: 120000, target_type: 'power', target_value: 2 }),
            step(3, { duration_type: 'repeat_until_steps_cmplt', duration_value: 1, target_value: 3 }),
            step(4, { duration_type: 'open', target_type: 'open' }),
        ];
        const w = workoutFromFit(new ArrayBuffer(8), { ftp: 200 });
        expect(w.meta.name).toBe('Over-unders');
        expect(w.intervals.map(iv => iv.duration)).toEqual([600, 60, 120, 60, 120, 60, 120, 300]);
        const warm = w.intervals[0].steps;
        expect(warm).toHaveLength(60);
        expect(warm[0].power).toBe(0.5);
        expect(warm.at(-1).power).toBe(0.75);
        expect(w.intervals[1].steps).toEqual([{ duration: 60, power: 1.1 }]);
        expect(w.intervals[2].steps).toEqual([{ duration: 120, power: 0.65 }]);
        expect(w.intervals[7].steps).toEqual([{ duration: 300, power: 0 }]);
        expect(w.meta.duration).toBe(600 + 3 * 180 + 300);
    });

    test('an activity file (no workout steps) is not a workout', () => {
        mockRecords = [data('record', { power: 200 })];
        expect(workoutFromFit(new ArrayBuffer(8))).toBeNull();
    });

    test('the file name names a workout without one', () => {
        mockRecords = [step(0, { duration_type: 'time', duration_value: 30000, target_type: 'power', custom_target_value_low: 1300, custom_target_value_high: 1300 })];
        const w = workoutFromFit(new ArrayBuffer(8), { ftp: 300, name: 'sweet_spot.fit' });
        expect(w.meta.name).toBe('sweet spot');
        expect(w.intervals[0].steps[0].power).toBe(1);
    });
});
