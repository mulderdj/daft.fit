/**
 * @jest-environment jsdom
 */

import '../training/fake-idb.js';
import { xf } from '../../src/functions.js';
import { idb } from '../../src/storage/idb.js';
import { models } from '../../src/models/models.js';

// Date.now = jest.fn(() => endTime);

describe('power1s', () => {
    const db = {
        power: 0,
        power1s: 0,
    };

    xf.create(db);

    xf.reg('power', (x, db) => db.power = x);
    xf.reg('power1s', (power, db) => db.power1s = power);

    const power1s = new models.PropInterval({
        prop: 'db:power',
        effect: 'power1s',
        interval: 1000,
    });

    jest.useFakeTimers();

    test('test 180', () => {
        // first tick
        xf.dispatch('power', 180);
        jest.advanceTimersByTime(250);
        expect(models.power1s.state).toBe(0);
        expect(models.power1s.accumulator).toBe(180);
        expect(models.power1s.count).toBe(1);

        xf.dispatch('power', 180);
        jest.advanceTimersByTime(250);
        expect(models.power1s.state).toBe(0);
        expect(models.power1s.accumulator).toBe(2*180);
        expect(models.power1s.count).toBe(2*1);

        xf.dispatch('power', 180);
        jest.advanceTimersByTime(250);
        expect(models.power1s.state).toBe(0);
        expect(models.power1s.accumulator).toBe(3*180);
        expect(models.power1s.count).toBe(3*1);

        xf.dispatch('power', 180);
        jest.advanceTimersByTime(250);
        models.power1s.onInterval();
        expect(models.power1s.state).toBe(180);
        expect(models.power1s.accumulator).toBe(0);
        expect(models.power1s.count).toBe(0);
        expect(db.power1s).toBe(180);

        // second tick
        xf.dispatch('power', 100);
        jest.advanceTimersByTime(500);
        expect(models.power1s.state).toBe(180);
        expect(models.power1s.accumulator).toBe(100);
        expect(models.power1s.count).toBe(1);
        expect(db.power1s).toBe(180);

        xf.dispatch('power', 100);
        jest.advanceTimersByTime(500);
        models.power1s.onInterval();
        expect(models.power1s.state).toBe(100);
        expect(models.power1s.accumulator).toBe(0);
        expect(models.power1s.count).toBe(0);
        expect(db.power1s).toBe(100);
    });

    test('stop', () => {
        // third tick
        xf.dispatch('power', 0);
        jest.advanceTimersByTime(500);
        expect(models.power1s.state).toBe(100);
        expect(models.power1s.accumulator).toBe(0);
        expect(models.power1s.count).toBe(1);

        xf.dispatch('power', 0);
        jest.advanceTimersByTime(500);
        expect(models.power1s.accumulator).toBe(0);
        expect(models.power1s.count).toBe(2);
        models.power1s.onInterval();
        expect(models.power1s.state).toBe(0);
        expect(models.power1s.accumulator).toBe(0);
        expect(models.power1s.count).toBe(0);
        expect(db.power1s).toBe(0);
    });

    test('start again', () => {
        // third tick
        xf.dispatch('power', 180);
        jest.advanceTimersByTime(500);
        expect(models.power1s.state).toBe(0);
        expect(models.power1s.accumulator).toBe(180);
        expect(models.power1s.count).toBe(1);

        xf.dispatch('power', 180);
        jest.advanceTimersByTime(500);
        expect(models.power1s.accumulator).toBe(2*180);
        expect(models.power1s.count).toBe(2);
        models.power1s.onInterval();
        expect(models.power1s.state).toBe(180);
        expect(models.power1s.accumulator).toBe(0);
        expect(models.power1s.count).toBe(0);
        expect(db.power1s).toBe(180);
    });

    test('stop mid interval', () => {
        // fourth tick
        xf.dispatch('power', 180);
        jest.advanceTimersByTime(250);
        expect(models.power1s.state).toBe(180);
        expect(models.power1s.accumulator).toBe(180);
        expect(models.power1s.count).toBe(1);

        xf.dispatch('power', 180);
        jest.advanceTimersByTime(250);
        expect(models.power1s.state).toBe(180);
        expect(models.power1s.accumulator).toBe(2*180);
        expect(models.power1s.count).toBe(2);

        xf.dispatch('power', 0);
        jest.advanceTimersByTime(250);
        expect(models.power1s.state).toBe(180);
        expect(models.power1s.accumulator).toBe(2*180);
        expect(models.power1s.count).toBe(3);

        xf.dispatch('power', 0);
        jest.advanceTimersByTime(250);
        expect(models.power1s.state).toBe(180);
        expect(models.power1s.accumulator).toBe(2*180);
        expect(models.power1s.count).toBe(4);
        models.power1s.onInterval();
        expect(models.power1s.state).toBe(90);
        expect(models.power1s.accumulator).toBe(0);
        expect(models.power1s.count).toBe(0);
        expect(db.power1s).toBe(90);

        // fifth tick
        xf.dispatch('power', 0);
        jest.advanceTimersByTime(500);
        expect(models.power1s.state).toBe(90);
        expect(models.power1s.accumulator).toBe(0);
        expect(models.power1s.count).toBe(1);

        xf.dispatch('power', 0);
        jest.advanceTimersByTime(500);
        expect(models.power1s.state).toBe(90);
        expect(models.power1s.accumulator).toBe(0);
        expect(models.power1s.count).toBe(2);
        models.power1s.onInterval();
        expect(models.power1s.state).toBe(0);
        expect(models.power1s.accumulator).toBe(0);
        expect(models.power1s.count).toBe(0);
        expect(db.power1s).toBe(0);
    });
});

describe('session checkpointing and HRV hygiene (HIGH-07)', () => {
    function makeDbState(overrides = {}) {
        return {
            elapsed: 0,
            lapTime: 0,
            stepTime: 0,
            intervalIndex: 0,
            stepIndex: 0,
            intervalDuration: 0,
            stepDuration: 0,
            lapStartTime: false,
            watchStatus: 'started',
            workoutStatus: 'stopped',
            workoutRan: false,
            courseIndex: 0,
            speedVirtual: 8,
            speed: 8,
            power1s: 200,
            cadence: 90,
            heartRate: 145,
            smo2: 0,
            thb: 0,
            coreBodyTemperature: 0,
            skinTemperature: 0,
            slopeTarget: 0,
            distance: 0,
            altitude: 0,
            position_lat: 0,
            position_long: 0,
            sources: { virtualState: 'virtual', speed: 'virtual' },
            records: [],
            laps: [],
            events: [],
            lap: [],
            rrInterval: [],
            kcal: 0,
            powerLap: 0,
            cadenceLap: 0,
            heartRateLap: 0,
            powerAvg: 200,
            cadenceAvg: 90,
            heartRateAvg: 145,
            powerLapCount: 0,
            cadenceLapCount: 0,
            heartRateLapCount: 0,
            powerAvgCount: 0,
            cadenceAvgCount: 0,
            heartRateAvgCount: 0,
            powerInZone: [],
            workout: undefined,
            mode: 'erg',
            lock: false,
            page: 'ride',
            powerTarget: 200,
            resistanceTarget: 0,
            powerSmoothing: 0,
            activity: [],
            ...overrides,
        };
    }

    beforeAll(async () => {
        jest.useRealTimers();
        await idb.open('models-session-test', 1, ['session', 'activity']);
    });

    beforeEach(async () => {
        jest.useRealTimers();
        await idb.clear('session');
        await idb.clear('activity');
    });

    test('rrInterval clears immediately after appending one HRV packet', () => {
        const state = makeDbState({ rrInterval: [0.85, 0.87] });
        for (let s = 1; s <= 5; s++) {
            models.session.elapsed(s, state);
        }
        const hrvRecords = state.records.filter((r) => Array.isArray(r.time));
        expect(hrvRecords).toHaveLength(1);
        expect(hrvRecords[0].time.slice(0, 2)).toEqual([0.85, 0.87]);
        expect(state.rrInterval).toEqual([]);
    });

    test('reset and activity save clear IDB session store so rides do not resurrect', async () => {
        const state = makeDbState();
        models.session.elapsed(1, state);
        models.session.elapsed(60, state);
        await new Promise((r) => setTimeout(r, 10));
        expect((await idb.getAll('session')).length).toBeGreaterThan(0);

        models.session.reset(state);
        await new Promise((r) => setTimeout(r, 10));
        expect(await idb.getAll('session')).toEqual([]);

        const afterReset = makeDbState({ watchStatus: 'stopped' });
        await models.session.restore(afterReset);
        expect(afterReset.elapsed).toBe(0);
        expect(afterReset.records).toEqual([]);

        // Saving completed ride clears checkpoint store too
        const finished = makeDbState();
        models.session.elapsed(1, finished);
        models.session.elapsed(60, finished);
        await models.session.backup(finished);
        expect((await idb.getAll('session')).length).toBeGreaterThan(0);

        await models.activity.createFromCurrent(finished);
        expect(await idb.getAll('session')).toEqual([]);
        expect((await idb.getAll('activity')).length).toBe(1);
    });

    test('a treadmill run records the measured speed and strides per minute, and is saved as a treadmill run', async () => {
        await idb.clear('activity');
        const state = makeDbState({ activityKind: 'run-indoor', speed: 3, speedVirtual: 9, cadence: 172 });
        models.session.reset(state);
        models.session.elapsed(1, state);
        const sample = state.records.find(r => Number.isFinite(r.speed));
        expect(sample.speed).toBe(3);
        expect(sample.cadence).toBe(86);

        await models.activity.createFromCurrent(state);
        const [saved] = await idb.getAll('activity');
        expect(saved.summary).toMatchObject({ sport: 'running', subSport: 'treadmill' });
    });

    test('a ride indoors records as before', () => {
        const state = makeDbState({ activityKind: 'ride-indoor', speed: 3, speedVirtual: 9, cadence: 90 });
        models.session.reset(state);
        models.session.elapsed(1, state);
        const sample = state.records.find(r => Number.isFinite(r.speed));
        expect(sample.speed).toBe(9);
        expect(sample.cadence).toBe(90);
    });

    test('incremental 60s checkpoints handle 3-hour rides, reassemble faithfully, and append without duplication', async () => {
        const state = makeDbState();
        models.session.reset(state);
        await new Promise((r) => setTimeout(r, 10));

        // Simulate 10,800 ticks (3 hours), triggering backup every 60s explicitly awaited cleanly
        const restoredPayloads = [];
        const listener = xf.sub('session:restore', (p) => restoredPayloads.push(p));

        for (let sec = 1; sec <= 10800; sec++) {
            if (sec === 1) state.events.push({ timestamp: 1, event: 'timer', event_type: 'start' });
            if (sec === 3600 || sec === 7200) {
                state.laps.push({ timestamp: sec, total_elapsed_time: 3600 });
            }
            // Write sample directly + every 60s delta chunk check via elapsed on mod 60
            state.elapsed = sec;
            state.records.push({ timestamp: sec * 1000, power: 200 + (sec % 25), cadence: 90, speed: 8, distance: sec * 8, device_index: 0 });
            if (sec % 60 === 0) {
                await models.session.backup(state);
            }
        }

        const rows = await idb.getAll('session');
        const meta = rows.find((r) => r.id === 0);
        expect(meta).toMatchObject({ id: 0, chunked: true, chunkCount: 180, recordCount: 10800, records: [] });
        expect(rows.filter((r) => r.id >= 1)).toHaveLength(180);

        const resumed = makeDbState({ watchStatus: 'stopped' });
        await models.session.restore(resumed);
        xf.unsub('session:restore', listener);

        expect(resumed.elapsed).toBe(10800);
        expect(resumed.records).toHaveLength(10800);
        expect(resumed.records[0].power).toBe(201);
        expect(resumed.records[10799].power).toBe(200);
        expect(resumed.laps).toHaveLength(2);
        expect(resumed.events).toHaveLength(1);
        expect(restoredPayloads).toHaveLength(1);
        expect(restoredPayloads[0]).toHaveLength(1);
        expect(restoredPayloads[0][0].elapsed).toBe(10800);
        expect(restoredPayloads[0][0].records).toHaveLength(10800);

        // Continuing after restore appends chunk 181 without duplicating earlier 10800 records
        resumed.elapsed = 10801;
        resumed.records.push({ timestamp: 10801000, power: 250, cadence: 95, speed: 9, distance: 86408, device_index: 0 });
        await models.session.backup(resumed);

        const rowsAfter = await idb.getAll('session');
        expect(rowsAfter.find((r) => r.id === 0)).toMatchObject({ chunkCount: 181, recordCount: 10801 });
        expect(rowsAfter.find((r) => r.id === 181).records).toEqual([
            { timestamp: 10801000, power: 250, cadence: 95, speed: 9, distance: 86408, device_index: 0 },
        ]);
    });

    test('restore stays compatible with legacy unchunked single-row v0.2.3 snapshot', async () => {
        await idb.put('session', {
            id: 0,
            elapsed: 120,
            records: [{ timestamp: 1000, power: 215 }, { timestamp: 2000, power: 225 }],
            laps: [{ total_elapsed_time: 120 }],
            events: [],
        });

        const state = makeDbState({ watchStatus: 'stopped' });
        await models.session.restore(state);
        expect(state.elapsed).toBe(120);
        expect(state.records).toHaveLength(2);
        expect(state.laps).toHaveLength(1);
    });
});

