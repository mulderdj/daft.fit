/**
 * @jest-environment jsdom
 */
import './fake-idb.js';
import { idb } from '../../src/storage/idb.js';
import { history } from '../../src/training/history.js';
import { zwo } from '../../src/workouts/zwo.js';
import { buildWorkout } from '../../src/coach/describe.js';
import { plannedTss } from '../../src/training/plan.js';

const W = {id: 'w', meta: {name: 'Easy'}, intervals: [{duration: 600, steps: [{duration: 600, power: 0.6}]}]};
let n = 0;

beforeEach(async () => {
    history.connect({toZwo: w => zwo.write(zwo.fromInterval(w))});
    await idb.start(`test-change-plan-${n++}`);
});

describe('several plan changes at once', () => {
    test('adds, moves and removes together, ready to sync', async () => {
        await history.addPlanEntry('2026-12-10', W);
        await history.addPlanEntry('2026-12-11', W);
        const [a, b] = await history.planEntries();
        const revision = await history.planRevision();
        expect(await history.changePlan({revision, add: [{id: 'ai-1', day: '2026-12-12', workout: W}], move: [{id: a.id, day: '2026-12-13'}], remove: [b.id]})).toBe(true);
        const now = await history.planEntries();
        expect(now.map(e => [e.id, e.day]).sort()).toEqual([['ai-1', '2026-12-12'], [a.id, '2026-12-13']].sort());
        const made = now.find(e => e.id === 'ai-1');
        expect(made).toMatchObject({origin: 'ai', dirty: true, rideId: null, name: 'Easy'});
        expect(made.zwo).toMatch(/<workout_file>/);
        expect((await idb.get('plan', b.id))).toMatchObject({deleted: true, dirty: true});
    });

    test('a workout an AI described keeps its name and steps as .zwo', async () => {
        const w = buildWorkout({name: 'Over & <under> "x"', description: '</description><author>a</author> & more\u0001', steps: [
            {duration_s: 600, power_pct_from: 45, power_pct_to: 75},
            {repeat: 3, steps: [{duration_s: 240, power_pct: 105, cadence_rpm: 95}, {duration_s: 120, power_pct: 50}]},
            {duration_s: 300, free_ride: true},
            {duration_s: 305, power_pct_from: 70, power_pct_to: 40}]});
        await history.changePlan({revision: await history.planRevision(), add: [{id: 'ai-1', day: '2026-12-12', workout: {...w, id: 'ai-1'}}]});
        const [e] = await history.planEntries();
        const doc = new DOMParser().parseFromString(e.zwo, 'text/xml');
        expect(doc.querySelector('parsererror')).toBeNull();
        expect(doc.querySelectorAll('author')).toHaveLength(1);
        const back = zwo.readToInterval(e.zwo);
        expect(back.meta.name).toBe('Over & <under> "x"');
        expect(back.intervals.map(i => i.duration)).toEqual(w.intervals.map(i => i.duration));
        expect(plannedTss(back, 200)).toBeCloseTo(plannedTss(w, 200), 0);
        const ends = iv => [iv.steps[0].power, iv.steps.at(-1).power];
        expect(ends(back.intervals[0])).toEqual([0.45, 0.75]);
        expect(ends(back.intervals.at(-1))).toEqual([0.7, 0.4]);
    });

    test('an older revision writes nothing', async () => {
        const revision = await history.planRevision();
        await history.addPlanEntry('2026-12-10', W);
        expect(await history.changePlan({revision, add: [{id: 'ai-1', day: '2026-12-12', workout: W}]})).toBe(false);
        expect(await history.planEntries()).toHaveLength(1);
    });

    test('one change that fails takes the others with it', async () => {
        const revision = await history.planRevision();
        await expect(history.changePlan({revision, add: [{id: 'ai-1', day: '2026-12-12', workout: W}], remove: ['gone']})).rejects.toThrow('No plan entry gone');
        expect(await idb.getAll('plan')).toEqual([]);
        // and a write that fails halfway
        await expect(idb.change('plan', () => [{id: 'ok'}, {noId: true}])).rejects.toBeTruthy();
        expect(await idb.getAll('plan')).toEqual([]);
    });

    test('what a sync notes on an entry is no change to the plan', async () => {
        await history.addPlanEntry('2026-12-10', W);
        const revision = await history.planRevision();
        const [e] = await idb.getAll('plan');
        await idb.put('plan', {...e, intervalsEventId: '1', intervalsSyncedAt: 5, dirty: false});
        expect(await history.planRevision()).toBe(revision);
    });
});
