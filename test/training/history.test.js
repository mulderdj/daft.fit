/**
 * @jest-environment jsdom
 */
import './fake-idb.js';
import { idb } from '../../src/storage/idb.js';
import { history, summaryFromFit } from '../../src/training/history.js';
import { fit } from '../../src/fit/fit.js';
import { xf } from '../../src/functions.js';
import { countable } from '../../src/training/merge.js';
import { SUMMARY_VERSION } from '../../src/training/summary.js';

const STORES = ['session', 'workouts', 'activity', 'rideSummaries', 'plan', 'externalRides', 'hiddenRides', 'wellness', 'rideRatings'];
let n = 0;

beforeEach(async () => {
    await idb.start(`test-history-${n++}`, 6, STORES);
});

const summary = (id, day, start) => ({version: 1, id, day, start, duration: 3600, tss: 50, zoneSeconds: Array(7).fill(0), best: {}});

function fitBlob(start, seconds = 60, ftp = 250) {
    const records = Array.from({length: seconds}, (_, i) => ({
        timestamp: start + i * 1000, power: 220, cadence: 90, speed: 9, heart_rate: 140, distance: i * 9,
    }));
    const view = fit.localActivity.encode({records, laps: [], events: [], ftp});
    return new Blob([view.buffer]);
}

describe('ride summaries on the device', () => {
    test('saved summaries come back sorted by start', async () => {
        await history.saveSummary(summary('b', '2026-11-21', 2000));
        await history.saveSummary(summary('a', '2026-11-20', 1000));
        expect((await history.summaries()).map(s => s.id)).toEqual(['a', 'b']);
    });

    test('summaries outlive the 7 .fit files the device keeps', async () => {
        for(let i = 0; i < 9; i++) {
            await idb.put('activity', {id: `r${i}`, blob: new Blob([]), summary: {id: `r${i}`}});
            await history.saveSummary(summary(`r${i}`, '2026-11-20', i));
        }
        await idb.remove('activity', 'r0');
        await idb.remove('activity', 'r1');
        expect(await history.summaries()).toHaveLength(9);
    });
});

describe('backfill', () => {
    test('reads old rides back from .fit and carries on past a broken file', async () => {
        const t = new Date(2026, 10, 18, 18, 0).getTime();
        await idb.put('activity', {id: 'good1', blob: fitBlob(t), summary: {id: 'good1', name: 'One', timestamp: t + 60000, duration: 60}});
        await idb.put('activity', {id: 'broken', blob: new Blob([new Uint8Array(10)]), summary: {id: 'broken', name: 'Bad', timestamp: t, duration: 60}});
        await idb.put('activity', {id: 'good2', blob: fitBlob(t + 86400000), summary: {id: 'good2', name: 'Two', timestamp: t + 86460000, duration: 60}});
        const progress = [];
        const result = await history.backfill({ftp: 250, weight: 75, onProgress: p => progress.push(p)});
        expect(result.added).toBe(3);
        expect(result.skipped).toEqual(['broken']);
        const all = await history.summaries();
        expect(all.map(s => s.id).sort()).toEqual(['broken', 'good1', 'good2']);
        // an unreadable ride keeps its duration and gets an estimated load
        expect(all.find(s => s.id === 'broken').rawTss).toBeNull();
        expect(all.find(s => s.id === 'broken').loadSource).toBe('estimate');
        expect(all.find(s => s.id === 'good1').name).toBe('One');
        expect(all.find(s => s.id === 'good1').avgPower).toBe(220);
        expect(progress.at(-1)).toEqual({done: 3, total: 3});
        // a second run has nothing left to do
        expect((await history.backfill({ftp: 250, weight: 75})).added).toBe(0);
    });
});

describe('backfill after a summary version change', () => {
    test('a re-read keeps the ride\'s own FTP, weight and workout, and gains the new durations', async () => {
        const t = new Date(2026, 10, 18, 18, 0).getTime();
        await idb.put('activity', {id: 'r1', blob: fitBlob(t, 200, 200), summary: {id: 'r1', name: 'Rec', timestamp: t + 200000, duration: 200}});
        await history.saveSummary({...summary('r1', '2026-11-18', t), name: 'Sweet spot', workoutId: 'w9', ftp: 200, weight: 70});
        await history.backfill({ftp: 280, weight: 80});
        const s = (await history.summaries()).find(x => x.id === 'r1');
        expect(s.version).toBe(SUMMARY_VERSION);
        expect(s.ftp).toBe(200);
        expect(s.weight).toBe(70);
        expect(s.workoutId).toBe('w9');
        expect(s.name).toBe('Sweet spot');
        expect(s.best[120]).toBe(220);
    });
    test('the FTP the ride was ridden with, not today\'s or a wrongly rebuilt one', async () => {
        // ridden at 200 W; FTP changed to 220 W later, and the summary rebuilt with 220 (the bug)
        const t = new Date(2026, 10, 24, 20, 0).getTime();
        await idb.put('activity', {id: 'r3', blob: fitBlob(t, 120, 200), summary: {id: 'r3', name: 'VO2', timestamp: t + 120000, duration: 120}});
        await history.saveSummary({...summary('r3', '2026-11-24', t), version: SUMMARY_VERSION - 1, ftp: 220});
        await history.backfill({ftp: 220, weight: 74});
        const s = (await history.summaries()).find(x => x.id === 'r3');
        expect(s.ftp).toBe(200);
        expect(s.if).toBeCloseTo(1.1, 2);                   // 220 W at 200 W FTP
    });
    test('a ride that can\'t be re-read keeps its old summary', async () => {
        const t = new Date(2026, 10, 18, 18, 0).getTime();
        await idb.put('activity', {id: 'r2', blob: new Blob([new Uint8Array(10)]), summary: {id: 'r2', name: 'Bad', timestamp: t, duration: 3600}});
        await history.saveSummary({...summary('r2', '2026-11-18', t), avgPower: 210, ftp: 250});
        const result = await history.backfill({ftp: 280, weight: 80});
        const s = (await history.summaries()).find(x => x.id === 'r2');
        expect(s.rawTss).toBe(50);
        expect(s.avgPower).toBe(210);
        expect(s.unreadable).toBeUndefined();
        expect(result.skipped).toEqual([]);
    });
});

describe('plan', () => {
    const workout = {id: 'w1', meta: {name: 'Sweet spot'}, intervals: []};

    test('add, move and remove', async () => {
        const e = await history.addPlanEntry('2026-11-24', workout);
        expect((await history.planEntries()).map(x => x.day)).toEqual(['2026-11-24']);
        await history.movePlanEntry(e.id, '2026-11-26');
        expect((await history.planEntries())[0].day).toBe('2026-11-26');
        await history.removePlanEntry(e.id);
        expect(await history.planEntries()).toEqual([]);
    });

    test('a saved ride on a planned day is matched to the plan', async () => {
        const e = await history.addPlanEntry('2026-11-24', workout);
        const start = new Date(2026, 10, 24, 18, 0).getTime();
        const samples = Array.from({length: 120}, () => ({power: 200, heartRate: 130, cadence: 90}));
        const s = await history.recordRide({id: 'ride1', start, name: 'Sweet spot', workoutId: 'w1', ftp: 250, weight: 75}, samples);
        expect(s.day).toBe('2026-11-24');
        expect((await history.planEntries()).find(x => x.id === e.id).rideId).toBe('ride1');
        expect((await history.summaries()).map(x => x.id)).toEqual(['ride1']);
    });

    test('a match is announced for the sync notification', async () => {
        const e = await history.addPlanEntry('2026-11-24', workout);
        const told = [];
        const l = xf.sub('plan:matched', x => told.push(x));
        await history.recordRide({id: 'ride9', start: new Date(2026, 10, 24, 18, 0).getTime(), name: 'x', workoutId: 'w1', ftp: 250, weight: 75},
            Array.from({length: 60}, () => ({power: 200})));
        xf.unsub('plan:matched', l);
        expect(told).toEqual([{entryId: e.id, rideId: 'ride9', name: 'Sweet spot'}]);
    });
});

describe('upgrading an existing database', () => {
    test('a version 3 database gains the Training stores', async () => {
        await idb.start('upgrade-from-3', 3, ['session', 'workouts', 'activity']);
        await idb.put('activity', {id: 'old', blob: new Blob([]), summary: {id: 'old'}});
        await idb.start('upgrade-from-3', 4, STORES);
        await history.saveSummary(summary('x', '2026-11-20', 1));
        expect((await history.summaries()).map(s => s.id)).toEqual(['x']);
        expect((await idb.get('activity', 'old')).id).toBe('old');
    });
});

test('a version 4 database gains the externalRides store', async () => {
    await idb.start('upgrade-from-4', 4, ['session', 'workouts', 'activity', 'rideSummaries', 'plan']);
    await history.saveSummary(summary('mine', '2026-11-20', 1));
    await idb.start('upgrade-from-4', 5, STORES);
    await idb.put('externalRides', {...summary('icu-9', '2026-11-22', 2 * 86400000), source: 'intervals'});
    expect((await history.summaries()).map(s => s.id)).toEqual(['mine', 'icu-9']);
});

test('a version 5 database gains the health and rating stores (review)', async () => {
    await idb.start('upgrade-from-5', 5, ['session', 'workouts', 'activity', 'rideSummaries', 'plan', 'externalRides', 'hiddenRides']);
    await idb.put('externalRides', {...summary('icu-1', '2026-11-22', 9), source: 'intervals'});
    await idb.start('upgrade-from-5', 6, STORES);
    await idb.put('wellness', {id: '2026-11-22', day: '2026-11-22', hrv: 60});
    await history.rateRide('icu-1', 4);
    expect((await history.wellnessDays()).map(d => d.hrv)).toEqual([60]);
    expect((await history.ratings()).get('icu-1')).toBe(4);
    expect((await history.summaries()).map(s => s.id)).toEqual(['icu-1']);
});

describe('an unreadable ride', () => {
    test('stays on the calendar with its duration', async () => {
        const t = new Date(2026, 10, 18, 18, 0).getTime();
        await idb.put('activity', {id: 'broken', blob: new Blob([new Uint8Array(10)]), summary: {id: 'broken', name: 'Bad', timestamp: t, duration: 1800}});
        const result = await history.backfill({ftp: 250, weight: 75});
        expect(result.skipped).toEqual(['broken']);
        const s = (await history.summaries()).find(x => x.id === 'broken');
        expect(s.duration).toBe(1800);
        expect(s.rawTss).toBeNull();
        expect(s.loadSource).toBe('estimate'); // counted with an estimate, marked as such
        expect(s.day).toBe('2026-11-18');
        expect((await history.backfill({ftp: 250, weight: 75})).skipped).toEqual([]); // not retried
    });
});

describe('hiding a ride', () => {
    test('a hidden ride stays listed but no longer counts; Show brings it back', async () => {
        await history.saveSummary(summary('a', '2026-11-20', 1));
        await history.saveSummary(summary('b', '2026-11-21', 2 * 86400000));
        await history.hideRide('b');
        const all = await history.summaries();
        expect(all.map(s => [s.id, !!s.hidden])).toEqual([['a', false], ['b', true]]);
        expect(countable(all).map(s => s.id)).toEqual(['a']);
        expect([...await history.hiddenIds()]).toEqual(['b']);
        await history.showRide('b');
        expect(countable(await history.summaries()).map(s => s.id)).toEqual(['a', 'b']);
    });

});

describe('intervals.icu plan entries', () => {
    const parsed = {id: 'x', meta: {name: 'From zwo'}, intervals: [{duration: 600, steps: [{duration: 600, power: 0.9}]}]};
    const parseWorkout = (text) => { if(text !== 'GOOD') throw new Error('no steps'); return structuredClone(parsed); };
    const toZwo = (w) => `ZWO:${w.meta.name}`;
    const pulled = (id, zwo) => ({id, deleted: false, updatedAt: 10, data: {
        day: '2026-11-24', origin: 'intervals', intervalsEventId: 7, zwo, rideId: null,
        workout: {id: `icu-ev-${id}`, meta: {name: 'Threshold'}, intervals: []}}});

    afterEach(() => history.connect({api: null, linked: () => false, parseWorkout: undefined, toZwo: undefined}));

    test('an entry stored without its steps is read from its .zwo when listed', async () => {
        await idb.put('plan', {id: 'e9', day: '2026-11-24', origin: 'intervals', zwo: 'GOOD', rideId: null, deleted: false, updatedAt: 1,
                               workout: {id: 'icu-ev-9', meta: {name: 'VO2max'}, intervals: []}});
        history.connect({parseWorkout, toZwo});
        const [e] = await history.planEntries();
        expect(e.workout.intervals).toHaveLength(1);
        expect(e.workout.meta.name).toBe('VO2max');
        expect(e.workout.id).toBe('icu-ev-9');
    });

    test('an entry planned in Auuki stores its .zwo', async () => {
        history.connect({parseWorkout, toZwo});
        const e = await history.addPlanEntry('2026-11-24', {id: 'w1', meta: {name: 'Sweet spot'}, intervals: []});
        expect(e.origin).toBe('auuki');
        expect(e.zwo).toBe('ZWO:Sweet spot');
    });

    test('a workout the writer cannot turn into .zwo is still planned, without one', async () => {
        history.connect({parseWorkout, toZwo: () => { throw new Error('erg'); }});
        const e = await history.addPlanEntry('2026-11-24', {id: 'w1', meta: {name: 'Erg'}, intervals: []});
        expect(e.zwo).toBeNull();
    });
});

describe('a load for every workout', () => {
    afterEach(() => history.connect({api: null, linked: () => false, thresholds: () => ({cycling: null, running: null})}));

    test('summaries carry the effective load, where it came from, and the original', async () => {
        await history.saveSummary({...summary('p', '2026-11-20', 1), tss: 64});
        await idb.put('externalRides', {...summary('icu-run', '2026-11-21', 86400000), tss: null, sport: 'run', avgHr: 150, source: 'garmin'});
        await idb.put('externalRides', {...summary('gym', '2026-11-22', 2 * 86400000), tss: null, sport: 'weighttraining', source: 'garmin'});
        await idb.put('wellness', {id: '2026-11-21', day: '2026-11-21', restingHr: 50}); // keyed by day
        history.connect({thresholds: () => ({cycling: null, running: 170})});
        const byId = Object.fromEntries((await history.summaries()).map(s => [s.id, s]));
        expect([byId.p.tss, byId.p.loadSource, byId.p.rawTss]).toEqual([64, 'power', 64]);
        expect(byId['icu-run'].loadSource).toBe('hr');
        expect(byId['icu-run'].tss).toBeCloseTo(69.4, 1);
        expect(byId['icu-run'].rawTss).toBeNull();
        expect([byId.gym.tss, byId.gym.loadSource]).toEqual([30, 'estimate']);
        await history.rateRide('gym', 7);
        const gym = (await history.summaries()).find(s => s.id === 'gym');
        expect([gym.tss, gym.loadSource]).toEqual([80, 'rpe']);
        expect((await history.ratings()).get('gym')).toBe(7);
        await history.rateRide('gym', null);
        expect((await history.summaries()).find(s => s.id === 'gym').loadSource).toBe('estimate');
    });

});

describe('the rider\'s thresholds on the day of each workout', () => {
    afterEach(() => history.connect({thresholdsOn: null, thresholds: () => ({cycling: null, running: null})}));

    test('heart rate load against the threshold of that day, not today\'s', async () => {
        await idb.put('externalRides', {...summary('g1', '2026-06-01', Date.parse('2026-06-01T08:00:00Z')), tss: null, sport: 'run', avgHr: 150, source: 'garmin'});
        await idb.put('externalRides', {...summary('g2', '2026-12-01', Date.parse('2026-12-01T08:00:00Z')), tss: null, sport: 'run', avgHr: 150, source: 'garmin'});
        history.connect({
            thresholds: () => ({cycling: null, running: 170}),
            thresholdsOn: day => ({ftp: 250, cycling: null, running: day < '2026-09-01' ? 160 : 170, runningPace: null}),
        });
        const byId = Object.fromEntries((await history.summaries()).map(s => [s.id, s]));
        expect(byId.g1.loadSource).toBe('hr');
        expect(byId.g2.loadSource).toBe('hr');
        expect(byId.g1.tss).toBeGreaterThan(byId.g2.tss);   // the same heart rate, nearer to June's lower threshold
        expect(history.thresholdsOn('2026-06-01').running).toBe(160);
    });

    test('a file from outside is read with the rider\'s FTP of its day; one recorded here keeps its own', async () => {
        history.connect({thresholdsOn: () => ({ftp: 200, cycling: null, running: null, runningPace: null})});
        const t = Date.parse('2026-06-01T08:00:00Z');
        const outside = await summaryFromFit(fitBlob(t, 60, 300), {id: 'x', name: 'x'}, {outside: true});
        const recorded = await summaryFromFit(fitBlob(t, 60, 300), {id: 'y', name: 'y'});
        expect(outside.ftp).toBe(200);
        expect(recorded.ftp).toBe(300);
    });
});

describe('thresholds kept with a ride', () => {
    afterEach(() => history.connect({api: null, linked: () => false, thresholds: () => ({cycling: null, running: null})}));
    const file = (start) => {
        const records = Array.from({length: 120}, (_, i) => ({timestamp: start + i * 1000, power: 200, speed: 8, heart_rate: 135, distance: i * 8}));
        return new Blob([fit.localActivity.encode({records, laps: [], events: [], ftp: 250}).buffer]);
    };

    test('today\'s LTHR goes only on a recent ride; an older one keeps its own, or none', async () => {
        history.connect({thresholds: () => ({cycling: 172, running: 180})});
        const now = Date.now();
        const recent = await summaryFromFit(file(now - 3600_000), {id: 'a', name: 'a'});
        expect(recent.lthr).toBe(172);
        const old = await summaryFromFit(file(now - 200 * 86_400_000), {id: 'b', name: 'b'});
        expect(old.lthr).toBeUndefined();
        const kept = await summaryFromFit(file(now - 200 * 86_400_000), {id: 'c', name: 'c', lthr: 160});
        expect(kept.lthr).toBe(160);
    });
});

describe('riding a planned workout from any day', () => {
    const workout = {id: 'w1', meta: {name: 'Sweet spot'}, intervals: [{duration: 120, steps: [{duration: 120, power: 0.9}]}]};
    const samples = Array.from({length: 120}, () => ({power: 200, heartRate: 130, cadence: 90}));

    test('the ride is linked to the chosen entry, which moves to the day ridden', async () => {
        const tomorrow = await history.addPlanEntry('2026-11-24', workout);
        const today = await history.addPlanEntry('2026-11-23', {...workout, id: 'w2'});
        const start = new Date(2026, 10, 23, 18, 0).getTime();
        await history.recordRide({id: 'r1', start, name: 'Sweet spot', workoutId: 'w1', ftp: 250, weight: 75, planEntryId: tomorrow.id}, samples);
        const entries = Object.fromEntries((await history.planEntries()).map(e => [e.id, e]));
        expect(entries[tomorrow.id].rideId).toBe('r1');
        expect(entries[tomorrow.id].day).toBe('2026-11-23');
        expect(entries[today.id].rideId).toBeNull();   // today's own entry stays open
    });

    test('without a chosen entry, the ride matches that day\'s plan as before', async () => {
        const e = await history.addPlanEntry('2026-11-23', workout);
        await history.recordRide({id: 'r2', start: new Date(2026, 10, 23, 18, 0).getTime(), name: 'x', workoutId: 'w1', ftp: 250, weight: 75}, samples);
        expect((await history.planEntries()).find(x => x.id === e.id).rideId).toBe('r2');
    });

    test('rideWorkout announces the entry for the Ride page', async () => {
        const e = await history.addPlanEntry('2026-11-26', workout);
        const seen = [];
        xf.sub('training:ride-entry', x => seen.push(x));
        await history.rideWorkout(e.id);
        expect(seen.map(x => [x.id, x.workout.meta.name])).toEqual([[e.id, 'Sweet spot']]);
    });
});

describe('deleting a ride', () => {
    test('takes it and everything kept with it off this device', async () => {
        const t = new Date(2026, 10, 27, 18, 0).getTime();
        await idb.put('externalRides', {...summary('garmin-5', '2026-11-27', t), source: 'garmin'});
        await history.rateRide('garmin-5', 6);
        await history.deleteRide('garmin-5');
        expect(await history.summaries()).toEqual([]);
        expect((await history.ratings()).has('garmin-5')).toBe(false);
    });
});

describe('cropping a ride', () => {
    test('keeps the chosen part, sums it again, and undoes back to the recording', async () => {
        const t = Date.UTC(2026, 11, 1, 8);
        await idb.put('activity', {id: 'c1', blob: fitBlob(t, 1800), summary: {id: 'c1', name: 'Forgot Stop', timestamp: t + 1800_000, duration: 1800}});
        const whole = await summaryFromFit(fitBlob(t, 1800), {id: 'c1', name: 'Forgot Stop'}, {ftp: 250, weight: 70});
        await idb.put('rideSummaries', {...whole, rpeNote: 'kept'});
        expect(await history.cropState('c1')).toEqual({canCrop: true, cropped: null});

        const cut = await history.cropRide('c1', t + 300_000, t + 900_000);
        expect(cut.duration).toBe(601);
        expect(cut.name).toBe('Forgot Stop');
        expect(cut.rpeNote).toBe('kept');
        expect(cut.tss).toBeLessThan(whole.tss);
        expect((await history.cropState('c1')).cropped).toEqual({fromMs: t + 300_000, toMs: t + 900_000});
        expect((await idb.get('activity', 'c1')).summary.duration).toBe(600);
        const {view} = await history.rideFile('c1');
        expect(fit.FITjs.decode(view).filter(r => r.name === 'record')).toHaveLength(601);

        // cropping again starts from the cropped file; undo goes back to the recording
        await history.cropRide('c1', t + 300_000, t + 600_000);
        const back = await history.uncropRide('c1');
        expect(back.duration).toBe(whole.duration);
        expect(await history.cropState('c1')).toEqual({canCrop: true, cropped: null});
        expect((await idb.get('activity', 'c1')).summary.duration).toBe(1800);
    });

    test('a ride without its file here cannot be cropped', async () => {
        await expect(history.cropRide('nope', 0, 600_000)).rejects.toThrow(/on this device/);
        expect(await history.cropState('nope')).toEqual({canCrop: false, cropped: null});
    });
});
