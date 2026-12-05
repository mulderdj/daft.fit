import { familyOf, subSportOf, subSportName, isIndoor, isWhere, paceComparable } from '../../src/training/sports.js';
import { powerCurve, WINDOWS } from '../../src/training/progress.js';
import { bestRuns } from '../../src/training/running.js';
import { estimateThresholdPace } from '../../src/training/run-threshold.js';

describe('the kind of ride or run', () => {
    test('families, names, indoor and comparable pace', () => {
        expect(familyOf({sport: 'cycling'})).toBe('cycling');
        expect(familyOf({})).toBe('cycling');
        expect(familyOf({sport: 'run'})).toBe('running');
        expect(familyOf({sport: 'swim'})).toBe('other');
        expect(subSportOf({id: 'r1'})).toBe('indoor');                       // recorded in Soigneur: on the trainer
        expect(subSportOf({id: 'garmin-1', source: 'garmin', sport: 'cycling'})).toBeNull();
        expect(subSportName({sport: 'run', subSport: 'trail'})).toBe('Trail run');
        expect(subSportName({sport: 'cycling', subSport: 'virtual'})).toBe('Virtual ride');
        expect(subSportName({sport: 'swim'})).toBe('');
        expect(isIndoor({sport: 'cycling', subSport: 'virtual'})).toBe(true);
        expect(isIndoor({id: 'garmin-2', source: 'garmin', sport: 'cycling', subSport: 'gravel'})).toBe(false);
        expect(isWhere({id: 'r1'}, 'indoor')).toBe(true);
        expect(isWhere({id: 'r1'}, 'outdoor')).toBe(false);
        expect(paceComparable({sport: 'run', subSport: 'road'})).toBe(true);
        expect(paceComparable({sport: 'run'})).toBe(true);
        expect(paceComparable({sport: 'run', subSport: 'trail'})).toBe(false);
        expect(paceComparable({sport: 'run', subSport: 'treadmill'})).toBe(false);
        expect(paceComparable({sport: 'cycling'})).toBe(false);
    });
});

describe('records and estimates use comparable activities', () => {
    const today = '2026-12-01';
    const best = w => Object.fromEntries(WINDOWS.map(d => [d, w]));

    test('the power curve: all rides, outdoor or indoor', () => {
        const rides = [
            {id: 'r1', day: '2026-11-20', best: best(300)},                                      // Soigneur: indoor
            {id: 'garmin-1', source: 'garmin', sport: 'cycling', subSport: 'road', day: '2026-11-22', best: best(320)},
        ];
        const i = WINDOWS.indexOf(1200);
        expect(powerCurve(rides, today).recent.watts[i]).toBe(320);
        expect(powerCurve(rides, today, {where: 'indoor'}).recent.watts[i]).toBe(300);
        expect(powerCurve(rides, today, {where: 'outdoor'}).recent.watts[i]).toBe(320);
    });

    test('running best times leave trail and treadmill runs out', () => {
        const runs = [
            {id: 'a', sport: 'run', subSport: 'trail', day: '2026-11-30', bestEfforts: {5000: 1200}},
            {id: 'b', sport: 'run', subSport: 'treadmill', day: '2026-11-29', bestEfforts: {5000: 1180}},
            {id: 'c', sport: 'run', subSport: 'road', day: '2026-11-28', bestEfforts: {5000: 1400}},
        ];
        const [five] = bestRuns(runs, {today});
        expect(five.ever.id).toBe('c');
    });

    test('the threshold pace estimate leaves trail runs out', () => {
        const run = (i, hr, sub) => ({id: `r${i}`, sport: 'run', subSport: sub, day: `2026-11-${10 + i}`, duration: 2400, avgHr: hr, gapSpeed: 3 + (hr - 140) * 0.025});
        const road = [140, 145, 150, 155, 160].map((hr, i) => run(i, hr, 'road'));
        expect(estimateThresholdPace(road, {lthr: 170, today})).not.toBeNull();
        expect(estimateThresholdPace(road.map(r => ({...r, subSport: 'trail'})), {lthr: 170, today})).toBeNull();
    });
});
