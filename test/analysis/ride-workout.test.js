import { rideWorkout } from '../../src/analysis/ride-workout.js';

const lib = [{id: 'lib-1', meta: {name: 'Far Breton Tenace'}}, {id: 'lib-2', meta: {name: 'Macaron Vif'}}];
const planEntry = {id: 'p', day: '2026-11-30', rideId: 'r1', workout: {id: 'icu-ev-1', meta: {name: 'Endurance 95min — Z2'}}};

describe('rideWorkout', () => {
    test('a library workout ridden on a day with another plan: the library one, not the plan', () => {
        const s = {id: 'r1', day: '2026-11-30', workoutId: 'lib-1', name: 'Far Breton Tenace'};
        expect(rideWorkout(s, [planEntry], lib)).toBe(lib[0]);
    });
    test('built-in ids change on each load: found by name', () => {
        const s = {id: 'r1', day: '2026-11-30', workoutId: 'old-uuid', name: 'Macaron Vif'};
        expect(rideWorkout(s, [planEntry], lib)).toBe(lib[1]);
    });
    test('the planned workout ridden: the plan entry', () => {
        const s = {id: 'r1', day: '2026-11-30', workoutId: 'icu-ev-1', name: 'Endurance 95min — Z2'};
        expect(rideWorkout(s, [planEntry], lib)).toBe(planEntry.workout);
    });
    test('a free ride linked to the plan keeps the plan; nothing known: null', () => {
        expect(rideWorkout({id: 'r1', day: '2026-11-30'}, [planEntry], lib)).toBe(planEntry.workout);
        expect(rideWorkout({id: 'r2', day: '2026-11-30', workoutId: 'gone', name: 'Unknown'}, [planEntry], lib)).toBeNull();
    });
});
