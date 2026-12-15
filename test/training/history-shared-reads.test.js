/**
 * @jest-environment jsdom
 */
import './fake-idb.js';
import { idb } from '../../src/storage/idb.js';
import { history } from '../../src/training/history.js';
import { xf } from '../../src/functions.js';

// summaries() is read by many screens on one change: one read, shared while
// nothing was written and no change announced (history.js shared())

const STORES = ['session', 'workouts', 'activity', 'rideSummaries', 'plan', 'externalRides', 'hiddenRides', 'wellness', 'rideRatings', 'ignoredExternalIds'];
let n = 0;
let reads;
const realGetAll = IDBObjectStore.prototype.getAll;

const summary = (id, day, start) => ({version: 1, id, day, start, duration: 3600, tss: 50, zoneSeconds: Array(7).fill(0), best: {}});
const readsOf = store => reads.filter(s => s === store).length;

beforeEach(async () => {
    await idb.start(`test-shared-${n++}`, 6, STORES);
    await idb.put('rideSummaries', summary('a', '2026-11-20', 1000));
    reads = [];
    jest.spyOn(IDBObjectStore.prototype, 'getAll').mockImplementation(function(...args) {
        reads.push(this.name);
        return realGetAll.apply(this, args);
    });
});

afterEach(() => { jest.restoreAllMocks(); });

test('callers at the same time share one read', async () => {
    const [x, y, z] = await Promise.all([history.summaries(), history.summaries(), history.summaries()]);
    expect(readsOf('rideSummaries')).toBe(1);
    expect(x.map(s => s.id)).toEqual(['a']);
    expect(y).toEqual(x);
    expect(z).toEqual(x);
});

test('a later caller with nothing changed gets the same rides without reading again', async () => {
    const first = await history.summaries();
    const again = await history.summaries();
    expect(readsOf('rideSummaries')).toBe(1);
    expect(again).toEqual(first);
});

test('each caller gets its own objects', async () => {
    const [x, y] = await Promise.all([history.summaries(), history.summaries()]);
    x[0].name = 'changed by one screen';
    x[0].zoneSeconds[0] = 999;
    x[0].best[60] = 999;
    x.push({id: 'extra'});
    expect(y[0].name).toBeUndefined();
    expect(y[0].zoneSeconds[0]).toBe(0);
    expect(y[0].best[60]).toBeUndefined();
    expect(y).toHaveLength(1);
    expect((await history.summaries())[0].name).toBeUndefined();
});

test('a write to the database is seen at once, without an event', async () => {
    await history.summaries();
    await idb.put('rideSummaries', summary('b', '2026-11-21', 2000));
    expect((await history.summaries()).map(s => s.id)).toEqual(['a', 'b']);
    await idb.remove('rideSummaries', 'a');
    expect((await history.summaries()).map(s => s.id)).toEqual(['b']);
    await idb.put('hiddenRides', {id: 'b', hidden: true});
    expect((await history.summaries())[0].hidden).toBe(true);
});

test('a read under way while a write ends is not handed out afterwards', async () => {
    const before = history.summaries();
    await idb.put('rideSummaries', summary('b', '2026-11-21', 2000));
    await before;
    expect((await history.summaries()).map(s => s.id)).toEqual(['a', 'b']);
});

test('training:changed reads again (thresholds, the phone, other windows)', async () => {
    await history.summaries();
    xf.dispatch('training:changed', Date.now());
    await history.summaries();
    expect(readsOf('rideSummaries')).toBe(2);
});

test('the FTP changing reads again (loads of days without a threshold history)', async () => {
    await history.summaries();
    xf.dispatch('db:ftp', {ftp: 260});
    await history.summaries();
    expect(readsOf('rideSummaries')).toBe(2);
});

test('shared only briefly: another window may write the same database', async () => {
    const now = Date.now();
    const clock = jest.spyOn(Date, 'now').mockReturnValue(now);
    await history.summaries();
    clock.mockReturnValue(now + 1000);
    await history.summaries();
    expect(readsOf('rideSummaries')).toBe(1);
    clock.mockReturnValue(now + 2500);
    await history.summaries();
    expect(readsOf('rideSummaries')).toBe(2);
});

test('another rider\'s database is read afresh', async () => {
    await history.summaries();
    await idb.start(`test-shared-${n++}`, 6, STORES);
    expect(await history.summaries()).toEqual([]);
});

test('a failed read is not kept', async () => {
    let fail = true;
    IDBObjectStore.prototype.getAll.mockImplementation(function(...args) {
        if(fail && this.name === 'rideSummaries') throw new Error('broken');
        return realGetAll.apply(this, args);
    });
    await expect(history.summaries()).rejects.toThrow('broken');
    fail = false;
    expect((await history.summaries()).map(s => s.id)).toEqual(['a']);
});

test('on a computer paired with the phone every call reads (its layers change by themselves)', async () => {
    const phone = {active: () => true, rides: async () => [], ratings: async () => new Map(), goneRides: async () => [], wellness: async () => new Map()};
    history.connect({phone});
    try {
        await history.summaries();
        await history.summaries();
        expect(readsOf('rideSummaries')).toBe(2);
    } finally {
        history.connect({phone: null});
    }
});

test('health days: shared the same way, a new day seen at once', async () => {
    await Promise.all([history.wellnessDays(), history.wellnessDays(), history.summaries()]);
    expect(readsOf('wellness')).toBe(1);
    await history.upsertWellness('2026-11-20', {restingHr: 48});
    const days = await history.wellnessDays();
    expect(days.map(d => [d.day, d.restingHr])).toEqual([['2026-11-20', 48]]);
    days[0].restingHr = 99;
    expect((await history.wellnessDays())[0].restingHr).toBe(48);
});
