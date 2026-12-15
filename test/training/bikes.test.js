import { newBike, withDefaultBike, retiredBike, defaultBikeOn, bikeOf, bikeTotals, bikeProblem } from '../../src/training/bikes.js';
import { mergeRides } from '../../src/training/merge.js';

const ride = (id, day, metres, o = {}) => ({id, sport: 'cycling', subSport: 'road', source: 'garmin', day, start: Date.parse(`${day}T07:00:00Z`), duration: 3600, distance: metres, ...o});
const indoor = (id, day, metres, o = {}) => ride(id, day, metres, {subSport: 'virtual', ...o});
// apply the changed bikes to the list
const apply = (bikes, changed) => bikes.map(b => changed.find(c => c.id === b.id) ?? b);
const made = (bikes, id, today, older) => apply(bikes, withDefaultBike(bikes, id, today, older));

describe('bikes', () => {
    test('one ride from the trainer, Garmin and intervals.icu counts once', () => {
        const at = Date.parse('2026-11-20T07:00:00Z');
        const merged = mergeRides([], [
            {...ride('garmin-1', '2026-11-20', 40000), source: 'garmin'},
            {...ride('fit-1', '2026-11-20', 40100), source: 'fit', start: at + 20000},
            {...ride('icu-1', '2026-11-20', 39900), source: 'intervals', start: at + 5000},
        ]);
        const bikes = made([newBike({id: 'a', name: 'Road', today: '2026-11-01'})], 'a', '2026-11-01');
        const [t] = bikeTotals(bikes, merged);
        expect([t.km, t.rides, t.hours]).toEqual([40.1, 1, 1]);   // the imported file's: read by DAFT.fit
    });

    test('one default outdoors and one indoors; each ride counts for its slot', () => {
        let bikes = [newBike({id: 'r', name: 'Road', today: '2026-01-01'}), newBike({id: 'i', name: 'Trainer', type: 'indoor', today: '2026-01-01'})];
        bikes = made(made(bikes, 'r', '2026-01-01'), 'i', '2026-01-01');
        expect(bikes.every(b => b.isDefault)).toBe(true);
        const rides = [ride('o1', '2026-11-20', 50000), indoor('v1', '2026-11-21', 30000), {...ride('own', '2026-11-22', 20000), source: undefined, subSport: undefined}];
        expect(bikeTotals(bikes, rides).map(t => [t.bike.id, t.km, t.rides])).toEqual([['r', 50, 1], ['i', 50, 2]]);
    });

    test('changing the default moves no older ride and leaves the other slot alone', () => {
        let bikes = [newBike({id: 'a', name: 'Old', today: '2026-01-01'}), newBike({id: 'b', name: 'New', type: 'gravel', today: '2026-01-01'}),
            newBike({id: 'i', name: 'Trainer', type: 'indoor', today: '2026-01-01'})];
        bikes = made(made(bikes, 'a', '2026-01-01'), 'i', '2026-01-01');
        bikes = made(bikes, 'b', '2026-11-15');
        expect(defaultBikeOn(bikes, '2026-11-14', 'outdoor').id).toBe('a');
        expect(defaultBikeOn(bikes, '2026-11-15', 'outdoor').id).toBe('b');
        expect(bikes.find(b => b.id === 'i').isDefault).toBe(true);
        expect(bikes.find(b => b.id === 'a').isDefault).toBe(false);
    });

    test('older rides only when asked, from the start date, never over another default', () => {
        const old = {...newBike({id: 'a', name: 'Old', startDate: '2026-06-01', today: '2026-06-01'}), isDefault: false, defaults: [{from: '2026-06-01', to: '2026-08-31'}]};
        const plain = newBike({id: 'b', name: 'New', startDate: '2026-05-01', today: '2026-12-01'});
        const rides = [ride('r0', '2026-04-01', 1000), ride('r1', '2026-05-10', 4000), ride('r2', '2026-07-01', 6000), ride('r3', '2026-12-02', 8000)];
        const without = made([old, plain], 'b', '2026-12-01');
        const back = made([old, plain], 'b', '2026-12-01', true);
        expect(bikeTotals(without, rides).map(t => t.km)).toEqual([6, 8]);
        expect(bikeTotals(back, rides).map(t => t.km)).toEqual([6, 12]);
    });

    test('the rider\'s choice wins, under any of the ride\'s ids; none is none; before the start date only by hand', () => {
        const bikes = made([newBike({id: 'a', name: 'A', startDate: '2026-06-01', today: '2026-06-01'}), newBike({id: 'b', name: 'B', today: '2026-01-01'})], 'a', '2026-06-01');
        const r = ride('garmin-1', '2026-11-20', 5000, {mergedIds: ['garmin-1', 'icu-9']});
        expect(bikeOf(r, bikes, new Map([['icu-9', 'b']])).id).toBe('b');
        expect(bikeOf(r, bikes, new Map([['garmin-1', 'none']]))).toBeNull();
        expect(bikeOf(r, bikes).id).toBe('a');
        expect(bikeOf(ride('x', '2026-05-01', 1), bikes)).toBeNull();
        expect(bikeOf(ride('x', '2026-05-01', 1), bikes, new Map([['x', 'a']])).id).toBe('a');
    });

    test('runs and hidden rides don\'t count; start km does; hours use moving time', () => {
        const b = made([{...newBike({id: 'a', name: 'A', initialKm: 1200, today: '2026-01-01'})}], 'a', '2026-01-01');
        const [t] = bikeTotals(b, [ride('h', '2026-11-20', 5000, {hidden: true}), {...ride('run', '2026-11-21', 10000), sport: 'run'},
            ride('m', '2026-11-22', 30000, {movingTime: 5400, duration: 6000})]);
        expect([t.km, t.rides, t.hours]).toEqual([1230, 1, 1.5]);
    });

    test('service: soon from 90 %, due from 100 %, counting from zero after Log service; none once retired', () => {
        const base = made([newBike({id: 'a', name: 'A', serviceKm: 100, today: '2026-01-01'})], 'a', '2026-01-01');
        const at = (km, b = base[0], rides = [ride('r', '2026-11-20', km * 1000)]) => bikeTotals([b], rides)[0];
        expect(at(80).warning).toBeNull();
        expect(at(90).warning).toBe('serviceSoon');
        expect(at(100).warning).toBe('service');
        const serviced = {...base[0], servicedAt: Date.parse('2026-11-21T00:00:00Z')};
        const t = at(0, serviced, [ride('r1', '2026-11-20', 100000), ride('r2', '2026-11-22', 20000)]);
        expect([t.km, t.sinceService, t.warning]).toEqual([120, 20, null]);
        expect(at(150, retiredBike(base[0], '2026-12-01')).warning).toBeNull();
        expect(at(10, {...base[0], serviceKm: null}).warning).toBeNull();
    });

    test('a retired bike keeps its rides and is no longer the default', () => {
        const b = made([newBike({id: 'a', name: 'A', today: '2026-01-01'})], 'a', '2026-01-01');
        const gone = retiredBike(b[0], '2026-12-01');
        expect(bikeTotals([gone], [ride('r', '2026-11-20', 10000)])[0].km).toBe(10);
        expect(defaultBikeOn([gone], '2026-12-02', 'outdoor')).toBeNull();
    });

    test('a bike is checked before it is stored', () => {
        expect(bikeProblem(newBike({id: 'a', name: 'A', today: '2026-01-01'}))).toBeNull();
        expect(bikeProblem({name: ''})).toBe('bad name');
        expect(bikeProblem({name: 'A', type: 'tandem'})).toBe('bad type');
        expect(bikeProblem({name: 'A', type: 'road', initialKm: -1})).toBe('bad start distance');
        expect(bikeProblem({name: 'A', type: 'road', serviceKm: 10})).toBe('bad service interval');
        expect(bikeProblem({name: 'A', type: 'road', startDate: '2027-01-01'}, '2026-12-07')).toBe('bad start date');
        expect(bikeProblem({name: 'A', type: 'road', defaults: [{from: '2026-02-01', to: '2026-01-01'}]})).toBe('bad default days');
    });
});
