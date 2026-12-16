import { personalBests } from '../../src/training/personal-bests.js';

const run = (id, day, o = {}) => ({id, day, sport: 'running', subSport: 'road', name: id, ...o});
const ride = (id, day, o = {}) => ({id, day, sport: 'cycling', name: id, ...o});

describe('personalBests', () => {
    test('run distance: keeps only efforts that beat the last, an equal one does not count', () => {
        const list = [
            run('c', '2026-03-01', {bestEfforts: {5000: 1190}}),
            run('a', '2026-01-01', {bestEfforts: {5000: 1300, 1000: 250}}),
            run('b', '2026-02-01', {bestEfforts: {5000: 1300}}),
            run('d', '2026-04-01', {bestEfforts: {5000: 1250}}),
        ];
        const five = personalBests(list, {sport: 'run', basis: 'distance'}).find(b => b.key === 5000);
        expect(five.progression.map(p => p.id)).toEqual(['a', 'c']);
        expect(five).toMatchObject({value: 1190, id: 'c', previous: 1300});
        expect(personalBests(list, {sport: 'run'}).find(b => b.key === 1000).previous).toBeNull();
    });

    test('run: trail and treadmill do not count, nor do hidden runs or later days', () => {
        const list = [
            run('t', '2026-01-01', {subSport: 'trail', bestEfforts: {5000: 1000}}),
            run('h', '2026-01-02', {hidden: true, bestEfforts: {5000: 1000}}),
            run('f', '2027-01-01', {bestEfforts: {5000: 1000}}),
            run('r', '2026-01-03', {bestEfforts: {5000: 1400}}),
        ];
        expect(personalBests(list, {sport: 'run', today: '2026-06-01'}).map(b => b.id)).toEqual(['r']);
    });

    test('run duration: higher pace (m/s) is better', () => {
        const list = [run('a', '2026-01-01', {bestPace: {300: 3.5}}), run('b', '2026-02-01', {bestPace: {300: 3.8}})];
        const [b] = personalBests(list, {sport: 'run', basis: 'duration'});
        expect(b).toMatchObject({key: 300, value: 3.8, previous: 3.5});
    });

    test('ride duration: watts; ride distance: time; runs are left out', () => {
        const list = [
            ride('a', '2026-01-01', {best: {300: 300, 1200: 250}, bestEfforts: {20000: 2000}}),
            ride('b', '2026-02-01', {best: {300: 320}, bestEfforts: {20000: 1900}}),
            run('r', '2026-03-01', {best: {300: 999}, bestEfforts: {20000: 1}}),
        ];
        const w = personalBests(list, {sport: 'ride', basis: 'duration'});
        expect(w.map(b => [b.key, b.value])).toEqual([[300, 320], [1200, 250]]);
        const d = personalBests(list, {sport: 'ride', basis: 'distance'});
        expect(d).toHaveLength(1);
        expect(d[0]).toMatchObject({key: 20000, value: 1900, id: 'b'});
    });

    test('nothing to show gives an empty list', () => {
        expect(personalBests([], {sport: 'ride'})).toEqual([]);
        expect(personalBests([run('x', '2026-01-01')], {sport: 'run'})).toEqual([]);
    });
});

describe('personalBests over a period', () => {
    test('days: only efforts of the last days count, and the progression starts there', () => {
        const list = [
            run('old', '2025-01-01', {bestEfforts: {5000: 1100}}),
            run('a', '2026-03-01', {bestEfforts: {5000: 1300}}),
            run('b', '2026-06-01', {bestEfforts: {5000: 1250}}),
        ];
        const all = personalBests(list, {sport: 'run', today: '2026-12-01'})[0];
        const year = personalBests(list, {sport: 'run', today: '2026-12-01', days: 365})[0];
        expect([all.id, all.value]).toEqual(['old', 1100]);
        expect([year.id, year.value, year.previous]).toEqual(['b', 1250, 1300]);
        expect(year.progression.map(p => p.id)).toEqual(['a', 'b']);
        expect(personalBests(list, {sport: 'run', today: '2027-12-01', days: 365})).toEqual([]);
    });
});
