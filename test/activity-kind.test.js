/**
 * @jest-environment jsdom
 */
//
// The activity's kind (ride or run, indoors or out): what it is saved as, the
// speed a share of threshold pace asks for, a run file picking a run, and a
// run's workout step steering the treadmill instead of the trainer.
//
import { xf } from '../src/functions.js';
import { db } from '../src/db.js';
import {
    ACTIVITY_KINDS, fitSportOf, speedForShare, kindForWorkout, isRun, isIndoorKind, setActivityKind, storedKind, runStepTargets,
} from '../src/activity-kind.js';
import { formatPace } from '../src/views/pace-value.js';

describe('activity kinds', () => {
    test('four kinds, run or ride, indoors or out', () => {
        expect(ACTIVITY_KINDS).toEqual(['ride-indoor', 'ride-outdoor', 'run-indoor', 'run-outdoor']);
        expect(ACTIVITY_KINDS.filter(isRun)).toEqual(['run-indoor', 'run-outdoor']);
        expect(ACTIVITY_KINDS.filter(isIndoorKind)).toEqual(['ride-indoor', 'run-indoor']);
    });

    test('saved as: a run on the treadmill or the road, a ride outdoors; a ride indoors keeps the file default', () => {
        expect(fitSportOf('run-indoor')).toEqual({sport: 'running', subSport: 'treadmill'});
        expect(fitSportOf('run-outdoor')).toEqual({sport: 'running', subSport: 'road'});
        expect(fitSportOf('ride-outdoor')).toEqual({sport: 'cycling', subSport: 'road'});
        expect(fitSportOf('ride-indoor')).toEqual({});
        expect(fitSportOf(undefined)).toEqual({});
    });

    test('a share of threshold pace in m/s; 5:00 per km stands in for a missing threshold', () => {
        expect(speedForShare(1, 240)).toBeCloseTo(1000 / 240);
        expect(speedForShare(0.8, 300)).toBeCloseTo(0.8 * 1000 / 300);
        expect(speedForShare(1, null)).toBeCloseTo(1000 / 300);
        expect(speedForShare(0, 240)).toBe(0);
    });

    test('a run file picks a run on the treadmill; a ride file leaves the choice alone', () => {
        const run = {meta: {sportType: 'run'}}, bike = {meta: {sportType: 'bike'}};
        expect(kindForWorkout(run, 'ride-indoor')).toBe('run-indoor');
        expect(kindForWorkout(run, 'run-outdoor')).toBe('run-outdoor');
        expect(kindForWorkout(bike, 'run-indoor')).toBe('run-indoor');
        expect(kindForWorkout(bike, 'ride-outdoor')).toBe('ride-outdoor');
    });

    test('the pick is kept, and fixed while the activity runs', () => {
        setActivityKind('run-outdoor');
        expect(storedKind()).toBe('run-outdoor');
        expect(db.activityKind).toBe('run-outdoor');
        db.watchStatus = 'started';
        setActivityKind('ride-indoor');
        expect(db.activityKind).toBe('run-outdoor');
        expect(storedKind()).toBe('run-outdoor');
        db.watchStatus = 'stopped';
        setActivityKind('ride-indoor');
        expect(db.activityKind).toBe('ride-indoor');
    });

    test('pace as m:ss per km or mile; standing is no pace', () => {
        expect(formatPace(1000 / 300)).toBe('5:00');
        expect(formatPace(1000 / 255)).toBe('4:15');
        expect(formatPace(1609.344 / 480, 'imperial')).toBe('8:00');
        expect(formatPace(0)).toBe('--');
        expect(formatPace(0.3)).toBe('--');
    });
});

describe('a run workout step', () => {
    test('a share of threshold pace sets the belt speed; no watts', () => {
        expect(runStepTargets({power: 0.8}, 250)).toEqual({speed: 0.8 * 1000 / 250, incline: 0, power: 0, cadence: 0});
    });

    test('a slope is the incline, a cadence stays', () => {
        const t = runStepTargets({power: 1.05, slope: 2, cadence: 90}, 250);
        expect(t.speed).toBeCloseTo(1.05 * 1000 / 250);
        expect(t).toMatchObject({incline: 2, cadence: 90, power: 0});
    });

    test('watts are running power to follow: no belt speed', () => {
        expect(runStepTargets({power: 280}, 250)).toEqual({speed: 0, incline: 0, power: 280, cadence: 0});
    });

    test('a step without a target leaves the belt as it is', () => {
        expect(runStepTargets({}, 250)).toEqual({speed: 0, incline: 0, power: 0, cadence: 0});
    });
});
