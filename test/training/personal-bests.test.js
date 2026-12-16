import { pbOverview } from '../../src/training/personal-bests.js';

const run = (id, day, o = {}) => ({id, day, sport: 'running', subSport: 'road', name: id, ...o});
const ride = (id, day, o = {}) => ({id, day, sport: 'cycling', name: id, ...o});
const keyOf = (o, key) => o.keys.find(k => k.key === key);
const TODAY = '2026-12-01';

describe('pbOverview: all time', () => {
    test('progression keeps only efforts that beat the last (an equal one does not); before is the previous best', () => {
        const list = [
            run('c', '2026-03-01', {bestEfforts: {5000: 1190}}),
            run('a', '2026-01-01', {bestEfforts: {5000: 1300, 1000: 250}}),
            run('b', '2026-02-01', {bestEfforts: {5000: 1300}}),
            run('d', '2026-04-01', {bestEfforts: {5000: 1250}}),
        ];
        const o = pbOverview(list, {sport: 'run', today: TODAY});
        const five = keyOf(o, 5000);
        expect(five.progression.map(p => p.id)).toEqual(['a', 'c']);
        expect(five.ever).toMatchObject({value: 1190, id: 'c', day: '2026-03-01'});
        expect(five).toMatchObject({before: 1300, gain: 110, isNew: false});
        expect(keyOf(o, 1000)).toMatchObject({before: null, gain: null});
        // every key is there, with or without a best
        expect(o.keys.map(k => k.key)).toEqual([1000, 1609, 5000, 10000, 21097, 42195]);
        expect(keyOf(o, 42195).ever).toBeNull();
        expect(o.any).toBe(true);
    });

    test('efforts as % of the all-time best: speed for a time, so up is better', () => {
        const list = [run('a', '2026-01-01', {bestEfforts: {5000: 1200}}), run('b', '2026-02-01', {bestEfforts: {5000: 1500}})];
        const five = keyOf(pbOverview(list, {sport: 'run', today: TODAY}), 5000);
        expect(five.efforts).toEqual([100, 80]);
        expect(five.periodPct).toBe(100);
    });

    test('runs: trail, treadmill, hidden runs and later days do not count; rides do not either', () => {
        const list = [
            run('t', '2026-01-01', {subSport: 'trail', bestEfforts: {5000: 1000}}),
            run('h', '2026-01-02', {hidden: true, bestEfforts: {5000: 1000}}),
            run('f', '2027-01-01', {bestEfforts: {5000: 1000}}),
            ride('c', '2026-01-04', {bestEfforts: {5000: 900}}),
            run('r', '2026-01-03', {bestEfforts: {5000: 1400}}),
        ];
        expect(keyOf(pbOverview(list, {sport: 'run', today: TODAY}), 5000).ever.id).toBe('r');
    });

    test('rides: watts over durations, higher is better; runs left out', () => {
        const list = [
            ride('a', '2026-01-01', {best: {300: 300, 1200: 250}}),
            ride('b', '2026-02-01', {best: {300: 330}}),
            run('r', '2026-03-01', {best: {300: 999}}),
        ];
        const o = pbOverview(list, {sport: 'ride', today: TODAY});
        expect(o.keys.map(k => k.key)).toEqual([5, 60, 300, 1200, 3600, 7200]);
        expect(keyOf(o, 300)).toMatchObject({gain: 30, before: 300});
        expect(keyOf(o, 300).ever.value).toBe(330);
        expect(keyOf(o, 300).efforts.map(Math.round)).toEqual([91, 100]);
        expect(keyOf(o, 1200).ever.value).toBe(250);
    });

    test('nothing to show', () => {
        expect(pbOverview([], {sport: 'ride', today: TODAY}).any).toBe(false);
        expect(pbOverview([run('x', '2026-01-01')], {sport: 'run', today: TODAY}).any).toBe(false);
    });
});

describe('pbOverview over a period', () => {
    const list = [
        run('old', '2025-01-01', {bestEfforts: {5000: 1100, 10000: 2500}}),
        run('a', '2026-03-01', {bestEfforts: {5000: 1300, 10000: 2600, 1000: 240}}),
        run('b', '2026-06-01', {bestEfforts: {5000: 1250, 10000: 2450, 1000: 230}}),
    ];
    const o = pbOverview(list, {sport: 'run', today: TODAY, days: 365});

    test('the period best, what it was before, and a gain only when the period beat it', () => {
        const five = keyOf(o, 5000);
        expect(five.ever.id).toBe('old');
        expect(five.period).toMatchObject({id: 'b', value: 1250});
        expect(five).toMatchObject({before: 1100, gain: null, isNew: false});
        expect(five.periodPct).toBeCloseTo(1100 / 1250 * 100);
        const ten = keyOf(o, 10000);
        expect(ten).toMatchObject({before: 2500, gain: 50, isNew: true});
        // a first best in the period: new, nothing to have gained on
        expect(keyOf(o, 1000)).toMatchObject({isNew: true, before: null, gain: null});
    });

    test('efforts of the period only, against the all-time best; new and oldest named', () => {
        expect(keyOf(o, 5000).efforts.map(Math.round)).toEqual([85, 88]);
        expect(o.newKeys).toEqual([1000, 10000]);
        expect(o.oldest).toBe(5000);
        expect(o.from).toBe('2025-12-02');
    });

    test('a period with no efforts', () => {
        const later = pbOverview(list, {sport: 'run', today: '2027-12-01', days: 90});
        expect(keyOf(later, 5000)).toMatchObject({period: null, periodPct: null, efforts: [], isNew: false});
        expect(later.any).toBe(true);
    });
});
