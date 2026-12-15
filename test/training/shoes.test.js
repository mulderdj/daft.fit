import { newShoe, withDefault, retired, defaultOn, shoeOf, shoeTotals, shoeProblem, RETIRE_METERS } from '../../src/training/shoes.js';
import { mergeRides } from '../../src/training/merge.js';

const run = (id, day, metres, o = {}) => ({id, sport: 'run', day, start: Date.parse(`${day}T07:00:00Z`), duration: 1800, distance: metres, ...o});

describe('shoes', () => {
    test('one run from Garmin, a .fit and intervals.icu counts once', () => {
        const at = Date.parse('2026-11-20T07:00:00Z');
        const merged = mergeRides([], [
            {...run('garmin-1', '2026-11-20', 10000), source: 'garmin'},
            {...run('fit-1', '2026-11-20', 10050), source: 'fit', start: at + 20000},
            {...run('icu-1', '2026-11-20', 9990), source: 'intervals', start: at + 5000},
        ]);
        const shoe = newShoe({id: 'a', name: 'Daily', isDefault: true, today: '2026-11-01'});
        const [t] = shoeTotals([shoe], merged);
        expect([t.metres, t.runs]).toEqual([10050, 1]);   // the imported file's: read by DAFT.fit
    });

    test('changing the default never moves older runs', () => {
        let shoes = [newShoe({id: 'a', name: 'Old', isDefault: true, today: '2026-10-01'}), newShoe({id: 'b', name: 'New', today: '2026-11-15'})];
        const changed = withDefault(shoes, 'b', '2026-11-15');
        shoes = shoes.map(s => changed.find(c => c.id === s.id) ?? s);
        expect(defaultOn(shoes, '2026-11-14').id).toBe('a');
        expect(defaultOn(shoes, '2026-11-15').id).toBe('b');
        expect(shoes.find(s => s.id === 'a').isDefault).toBe(false);
        const totals = shoeTotals(shoes, [run('r1', '2026-11-10', 5000), run('r2', '2026-11-20', 7000)]);
        expect(totals.map(t => [t.shoe.id, t.metres])).toEqual([['a', 5000], ['b', 7000]]);
    });

    test('older runs only when asked, and never over another default\'s days', () => {
        const old = {...newShoe({id: 'a', name: 'Old', today: '2026-06-01'}), defaults: [{from: '2026-06-01', to: '2026-08-31'}]};
        const plain = newShoe({id: 'b', name: 'New', isDefault: true, today: '2026-12-01'});
        const back = newShoe({id: 'c', name: 'New', isDefault: true, olderRuns: true, today: '2026-12-01'});
        const runs = [run('r1', '2026-03-01', 4000), run('r2', '2026-07-01', 6000), run('r3', '2026-12-02', 8000)];
        expect(shoeTotals([old, plain], runs).map(t => t.metres)).toEqual([6000, 8000]);
        expect(shoeTotals([old, back], runs).map(t => t.metres)).toEqual([6000, 12000]);
    });

    test('the rider\'s choice wins, under any of the run\'s ids; none is none', () => {
        const shoes = [newShoe({id: 'a', name: 'A', isDefault: true, today: '2026-01-01'}), newShoe({id: 'b', name: 'B', today: '2026-01-01'})];
        const r = run('garmin-1', '2026-11-20', 5000, {mergedIds: ['garmin-1', 'icu-9']});
        expect(shoeOf(r, shoes, new Map([['icu-9', 'b']])).id).toBe('b');
        expect(shoeOf(r, shoes, new Map([['garmin-1', 'none']]))).toBeNull();
        expect(shoeOf(r, shoes).id).toBe('a');
    });

    test('hidden runs and rides don\'t count; start distance does', () => {
        const s = {...newShoe({id: 'a', name: 'A', isDefault: true, today: '2026-01-01'}), startMeters: 100000};
        const [t] = shoeTotals([s], [run('r1', '2026-11-20', 5000, {hidden: true}), {...run('b1', '2026-11-21', 40000), sport: 'cycling'}]);
        expect([t.metres, t.runs]).toEqual([100000, 0]);
    });

    test('warnings at 80 % and 100 %, none once retired; a retired shoe keeps its runs', () => {
        const s = newShoe({id: 'a', name: 'A', isDefault: true, today: '2026-01-01'});
        expect(s.retireMeters).toBe(RETIRE_METERS);
        const at = (m, shoe = s) => shoeTotals([shoe], [run('r', '2026-11-20', m)])[0];
        expect(at(500000).warning).toBeNull();
        expect(at(560000).warning).toBe('near');
        expect(at(700000).warning).toBe('retire');
        const gone = retired(s, '2026-12-01');
        expect(at(700000, gone)).toMatchObject({warning: null, metres: 700000});
        expect(defaultOn([gone], '2026-12-02')).toBeNull();
    });

    test('a shoe is checked before it is stored', () => {
        expect(shoeProblem(newShoe({id: 'a', name: 'A', today: '2026-01-01'}))).toBeNull();
        expect(shoeProblem({name: ''})).toBe('bad name');
        expect(shoeProblem({name: 'A', startMeters: -1})).toBe('bad start distance');
        expect(shoeProblem({name: 'A', defaults: [{from: '2026-02-01', to: '2026-01-01'}]})).toBe('bad default days');
    });
});
