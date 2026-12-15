/**
 * @jest-environment jsdom
 */
const mockPlatform = {android: false};
jest.mock('../../src/platform/index.js', () => ({get platform() { return mockPlatform; }}));

import { xf } from '../../src/functions.js';
import { setLocale } from '../../src/i18n/index.js';
import { useNotifyBackend, notifySettings } from '../../src/notify/index.js';
import * as sources from '../../src/notify/sources.js';
import { runBackgroundJobs, planLinks, ridesMark, takeLock, LOCK_KEY, JOBS } from '../../src/background/run.js';
import { bgSettings, bgLast } from '../../src/background/settings.js';

const { startNotifySources } = sources;

// the app's modules the real challenges and notify jobs load: the rider's rides,
// and a grader that does what refreshActiveProgress does (grades, sends challenges:graded)
const mockRides = {list: []};
const mockGrades = [];
const refreshActiveProgress = jest.fn(async () => {
    const res = mockGrades.shift() ?? {newlyEarned: [], progress: {}};
    xf.dispatch('challenges:graded', res);
    return res;
});
const modules = {
    history: async () => ({history: {summaries: async () => mockRides.list, planEntries: async () => [], linkRide: jest.fn()}}),
    challengeActions: async () => ({refreshActiveProgress}),
    sources: async () => sources,
};

const ready = async () => true;
/** every job a no-op that notes its turn */
function noted(order, over = {}) {
    return Object.fromEntries(JOBS.map(j => [j, over[j] ?? (async () => { order.push(j); return {}; })]));
}

let shown;
beforeEach(() => {
    localStorage.clear();
    setLocale('en', {persist: false});
    Object.defineProperty(document, 'visibilityState', {value: 'hidden', configurable: true});
    shown = [];
    useNotifyBackend({backend: {name: 'fake', permission: async () => 'granted', request: async () => 'granted', async show(n) { shown.push(n); return true; }}});
    mockRides.list = [];
    mockGrades.length = 0;
    refreshActiveProgress.mockClear();
});

describe('runBackgroundJobs', () => {
    test('runs the jobs in order and keeps what they did', async () => {
        const order = [];
        const res = await runBackgroundJobs({reason: 'android', ready, jobs: noted(order, {
            sync: async () => { order.push('sync'); return {rides: 2}; },
        })});
        expect(order).toEqual(['sync', 'circles', 'plan', 'challenges', 'backup', 'reminder', 'notify']);
        expect(res.ran).toBe(true);
        expect(res.jobs.sync).toEqual({ok: true, rides: 2});
        expect(bgLast.get().jobs.sync.rides).toBe(2);
        expect(localStorage.getItem(LOCK_KEY)).toBeNull();
    });

    test('while the app is open the reminder is the app\'s own; a reminder run is only that', async () => {
        const order = [];
        await runBackgroundJobs({reason: 'timer', ready, jobs: noted(order)});
        expect(order).not.toContain('reminder');
        const only = [];
        await runBackgroundJobs({reason: 'reminder', ready, jobs: noted(only)});
        expect(only).toEqual(['reminder', 'notify']);
    });

    test('a failing job never stops the next', async () => {
        jest.spyOn(console, 'warn').mockImplementation(() => {});
        const order = [];
        const res = await runBackgroundJobs({reason: 'android', ready, jobs: noted(order, {
            sync: async () => { throw new Error('garmin down'); },
        })});
        expect(res.jobs.sync).toEqual({error: 'garmin down'});
        expect(order).toEqual(['circles', 'plan', 'challenges', 'backup', 'reminder', 'notify']);
        jest.restoreAllMocks();
    });

    test('the budget: a slow job is left behind, the rest skipped, notify still runs', async () => {
        jest.spyOn(console, 'warn').mockImplementation(() => {});
        let t = 0;
        const order = [];
        const res = await runBackgroundJobs({reason: 'android', ready, budgetMs: 1000, now: () => t, jobs: noted(order, {
            circles: () => new Promise(resolve => { t = 5000; setTimeout(resolve, 2000); }),
        })});
        expect(res.jobs.circles).toEqual({error: 'timeout'});
        expect(res.jobs.plan).toEqual({skipped: 'budget'});
        expect(res.jobs.backup).toEqual({skipped: 'budget'});
        expect(res.jobs.notify).toEqual({ok: true});
        expect(order).toEqual(['sync', 'notify']);
        // the slow job still runs: no other run until the lock expires
        expect(JSON.parse(localStorage.getItem(LOCK_KEY)).until).toBeGreaterThan(t);
        jest.restoreAllMocks();
    }, 10_000);

    test('one run at a time: in this page, and across pages through the lock', async () => {
        let release;
        const slow = new Promise(r => { release = r; });
        const first = runBackgroundJobs({reason: 'android', ready, jobs: noted([], {sync: () => slow})});
        await expect(runBackgroundJobs({reason: 'android', ready, jobs: noted([])})).resolves.toEqual({ran: false, skipped: 'busy'});
        release({});
        await first;
        // another page holds the lock
        localStorage.setItem(LOCK_KEY, JSON.stringify({id: 'other', until: Date.now() + 60_000}));
        await expect(runBackgroundJobs({reason: 'android', ready, jobs: noted([])})).resolves.toEqual({ran: false, skipped: 'busy'});
        // its lock expired: this one runs
        localStorage.setItem(LOCK_KEY, JSON.stringify({id: 'other', until: Date.now() - 1}));
        await expect(runBackgroundJobs({reason: 'android', ready, jobs: noted([])})).resolves.toMatchObject({ran: true});
    });

    test('off, or no rider: nothing runs', async () => {
        const order = [];
        bgSettings.set({on: false});
        await expect(runBackgroundJobs({reason: 'android', ready, jobs: noted(order)})).resolves.toEqual({ran: false, skipped: 'off'});
        bgSettings.set({on: true});
        await expect(runBackgroundJobs({reason: 'android', ready: async () => false, jobs: noted(order)})).resolves.toEqual({ran: false, skipped: 'no-rider'});
        expect(order).toEqual([]);
        expect(localStorage.getItem(LOCK_KEY)).toBeNull();
    });
});

describe('challenges graded in the background', () => {
    const backend = {
        shareCircles: {rides: () => [], notes: () => [], comments: () => new Map(), reactions: () => new Map(), isMine: () => false},
        challenges: {
            definitions: () => [{coordinate: 'seg', version: 2, rules: {title: 'Hill climb'}, spec: {block: {kind: 'segment'}}}],
            joinedChallenges: () => [],
        },
    };
    // the real challenges and notify jobs; the others do nothing
    const others = {sync: async () => ({}), circles: async () => ({}), plan: async () => ({}), backup: async () => ({}), reminder: async () => ({})};

    test('a medal and a new best are told once, whatever the runs', async () => {
        const stop = startNotifySources({backend: async () => backend, now: () => 0, refreshEveryMs: 0});
        // first run: the rides as they are; the challenge's first value only sets the best
        mockRides.list = [{id: 'r1', day: '2026-12-14'}];
        mockGrades.push({newlyEarned: [], progress: {seg: {value: 300}}});
        let res = await runBackgroundJobs({reason: 'android', ready, modules, jobs: others});
        expect(res.jobs.challenges).toEqual({ok: true, graded: true, medals: 0});
        expect(shown).toEqual([]);

        // a ride arrives: gold, and faster
        mockRides.list = [...mockRides.list, {id: 'r2', day: '2026-12-15'}];
        mockGrades.push({newlyEarned: [{coordinate: 'seg', medal: 'gold'}], progress: {seg: {value: 280}}});
        res = await runBackgroundJobs({reason: 'android', ready, modules, jobs: others});
        expect(res.jobs.challenges).toEqual({ok: true, graded: true, medals: 1});
        expect(shown.map(n => n.title)).toEqual(['Medal earned: Gold', 'New personal best']);
        expect(shown.every(n => n.kind === 'challenge' && n.open === 'challenges')).toBe(true);

        // no new ride: not graded again
        res = await runBackgroundJobs({reason: 'android', ready, modules, jobs: others});
        expect(res.jobs.challenges).toEqual({ok: true, graded: false});
        expect(refreshActiveProgress).toHaveBeenCalledTimes(2);

        // the next sync brings rides and the grader reports the same medal and best: told before
        mockGrades.push({newlyEarned: [{coordinate: 'seg', medal: 'gold'}], progress: {seg: {value: 280}}});
        res = await runBackgroundJobs({reason: 'android', ready, modules, jobs: {...others, sync: async () => ({rides: 1})}});
        expect(res.jobs.challenges.graded).toBe(true);
        expect(shown).toHaveLength(2);
        stop();
    });

    test('the challenge switch off: graded, nothing told', async () => {
        notifySettings.set({kinds: {challenge: false}});
        const stop = startNotifySources({backend: async () => backend, now: () => 0, refreshEveryMs: 0});
        mockRides.list = [{id: 'r1', day: '2026-12-15'}];
        mockGrades.push({newlyEarned: [{coordinate: 'seg', medal: 'silver'}], progress: {}});
        const res = await runBackgroundJobs({reason: 'android', ready, modules, jobs: others});
        expect(res.jobs.challenges.medals).toBe(1);
        expect(shown).toEqual([]);
        stop();
    });

    test('the sync summary is told at the end of the run, not seconds later', async () => {
        const stop = startNotifySources({backend: async () => backend, now: () => 0, refreshEveryMs: 0});
        const res = await runBackgroundJobs({reason: 'android', ready, modules, jobs: {...others, challenges: async () => ({}),
            sync: async () => { xf.dispatch('connectors:imported', {count: 3}); return {rides: 3}; }}});
        expect(res.jobs.notify).toEqual({ok: true});
        expect(shown).toEqual([expect.objectContaining({kind: 'sync', title: 'Synced', body: 'Rides imported: 3'})]);
        stop();
    });
});

describe('planLinks', () => {
    const match = (s, entries) => entries.find(e => !e.rideId && e.day === s.day)?.id ?? null;
    const entries = [{id: 'e1', day: '2026-12-14'}, {id: 'e2', day: '2026-12-15'}, {id: 'e3', day: '2026-12-15', rideId: 'old'}];

    test('recent rides not linked nor looked at go with their day\'s open entry', () => {
        const summaries = [
            {id: 'a', day: '2026-12-15'}, {id: 'b', day: '2026-12-15'}, {id: 'old', day: '2026-12-15'},
            {id: 'c', day: '2026-12-10'}, {id: 'd', day: '2026-12-14', hidden: true}, {id: 'e', day: '2026-12-14'},
        ];
        const {links, looked} = planLinks(summaries, entries, {sinceDay: '2026-12-12', considered: ['e'], match});
        expect(links).toEqual([{entryId: 'e2', rideId: 'a'}]);
        expect(looked).toEqual(['a', 'b']);
    });
});

describe('the lock and the rides mark', () => {
    test('takeLock refuses while held, takes it when expired', () => {
        expect(takeLock(localStorage, 1000, 500)).toEqual(expect.any(String));
        expect(takeLock(localStorage, 1200, 500)).toBeNull();
        expect(takeLock(localStorage, 1600, 500)).toEqual(expect.any(String));
    });

    test('ridesMark changes when a ride arrives', () => {
        expect(ridesMark([{id: 'b'}, {id: 'a'}])).toBe('2:b');
        expect(ridesMark([{id: 'b'}, {id: 'a'}, {id: 'c'}])).toBe('3:c');
        expect(ridesMark([])).toBe('0:');
    });
});
