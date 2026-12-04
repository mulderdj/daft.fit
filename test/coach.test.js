/**
 * @jest-environment jsdom
 */
import { createAthleteSource } from '../src/coach/athlete-source.js';
import { SUMMARY_VERSION } from '../src/training/summary.js';

function fakeApi(routes) {
    const calls = [];
    return {
        calls,
        get: jest.fn(async (path, opts) => {
            calls.push([path, opts]);
            const key = Object.keys(routes).find(k => path.startsWith(k));
            if(!key) throw Object.assign(new Error('Not found.'), {status: 404});
            return routes[key];
        }),
        raw: jest.fn(async (path, opts) => {
            calls.push([path, opts]);
            throw Object.assign(new Error('refused'), {status: 403});
        }),
    };
}

const ride = (id, day, tss) => ({version: SUMMARY_VERSION, id, day, start: Date.parse(`${day}T08:00:00Z`), name: id, duration: 3600, tss, sport: 'cycling'});

describe('a shared athlete as a data source', () => {
    const routes = {
        '/me/profile': {data: {ftp: 280, weight: 70}},
        '/me/activities': {activities: [{id: 'a1', training: ride('a1', '2026-11-20', 80)}]},
        '/me/external-rides': {rides: [ride('x1', '2026-11-22', 50)]},
        '/me/ride-ratings': {ratings: {}},
        '/me/hidden-rides': {ids: ['x1']},
        '/me/plan': {entries: [
            {id: 'p2', updatedAt: 2, deleted: false, data: {day: '2026-12-02', workout: {meta: {name: 'B'}}, plannedBy: {id: 'c', name: 'Anna'}}},
            {id: 'p1', updatedAt: 1, deleted: false, data: {day: '2026-12-01', workout: {meta: {name: 'A'}}}},
            {id: 'gone', updatedAt: 3, deleted: true, data: null},
        ]},
        '/me/wellness': {days: [{day: '2026-11-20', hrv: 60}]},
        '/me/thresholds': {garmin: null},
    };

    test('every read goes out with the athlete id', async () => {
        const api = fakeApi(routes);
        const src = createAthleteSource({api, athlete: {id: 'ath-1'}});
        await Promise.all([src.profile(), src.summaries(), src.planEntries()]);
        expect(api.calls.length).toBeGreaterThan(0);
        for(const [, opts] of api.calls) expect(opts).toEqual({athlete: 'ath-1'});
    });

    test('profile, summaries (merged, hidden marked), plan sorted without deletions', async () => {
        const src = createAthleteSource({api: fakeApi(routes), athlete: {id: 'ath-1'}});
        expect(await src.profile()).toMatchObject({ftp: 280, weight: 70, wprime: 20000});
        const s = await src.summaries();
        expect(s.map(r => r.id).sort()).toEqual(['a1', 'x1']);
        expect(s.find(r => r.id === 'x1').hidden).toBe(true);
        const plan = await src.planEntries();
        expect(plan.map(e => e.id)).toEqual(['p1', 'p2']);
        expect(plan[1].plannedBy.name).toBe('Anna');
    });

    test('health data only with the health permission', async () => {
        const api = fakeApi(routes);
        expect(await createAthleteSource({api, athlete: {id: 'a'}}).wellnessDays()).toEqual([]);
        expect(api.calls.some(([p]) => p.startsWith('/me/wellness'))).toBe(false);
        expect(await createAthleteSource({api, athlete: {id: 'a'}, health: true}).wellnessDays()).toHaveLength(1);
    });

    test('a refused ride file comes back as a reason, not an exception', async () => {
        const out = await createAthleteSource({api: fakeApi(routes), athlete: {id: 'a'}}).rideFile('a1');
        expect(out).toMatchObject({reason: 'refused'});
    });
});

import { createAthleteActions, plain } from '../src/coach/athlete-actions.js';

describe('planning for a shared athlete', () => {
    const today = '2026-12-01';
    const hard = {id: 'h', meta: {name: 'Threshold'}, intervals: [{duration: 3600, steps: [{duration: 3600, power: 1.0}]}]};
    function setup({entries = [], summaries = [], confirm = async () => true} = {}) {
        const writes = [];
        const api = {
            put: jest.fn(async (path, body, opts) => { writes.push(['put', path, body, opts]); return {}; }),
            delete: jest.fn(async (path, opts) => { writes.push(['delete', path, opts]); return {}; }),
        };
        const source = {
            athlete: {id: 'ath-1'},
            profile: async () => ({ftp: 250, weight: 70}),
            summaries: async () => summaries,
            planEntries: async () => entries,
            wellnessDays: async () => [],
            refresh: jest.fn(),
        };
        const confirmFn = jest.fn(confirm);
        const actions = createAthleteActions({api, source, confirm: confirmFn, today: () => today});
        return {actions, writes, confirm: confirmFn, source};
    }

    test('adds a workout to the athlete\'s plan, under the athlete header', async () => {
        const {actions, writes, confirm, source} = setup();
        await actions.addPlanEntry('2026-12-03', hard);
        expect(confirm).not.toHaveBeenCalled();
        const [kind, path, body, opts] = writes[0];
        expect(kind).toBe('put');
        expect(path).toMatch(/^\/me\/plan\//);
        expect(opts).toEqual({athlete: 'ath-1'});
        expect(body.data).toMatchObject({day: '2026-12-03', origin: 'auuki', rideId: null, name: 'Threshold'});
        expect(source.refresh).toHaveBeenCalled();
    });

    test('a past day is refused; back-to-back hard days ask first', async () => {
        const past = setup();
        await past.actions.addPlanEntry('2026-11-20', hard);
        expect(past.writes).toEqual([]);
        expect(past.confirm.mock.calls[0][0].title).toMatch(/Can't plan/);

        const entries = [{id: 'e1', day: '2026-12-02', workout: hard, rideId: null}];
        const no = setup({entries, confirm: async () => false});
        await no.actions.addPlanEntry('2026-12-03', hard);
        expect(no.confirm.mock.calls[0][0].message).toMatch(/both above/);
        expect(no.writes).toEqual([]);

        const yes = setup({entries});
        await yes.actions.addPlanEntry('2026-12-03', hard);
        expect(yes.writes).toHaveLength(1);
    });

    test('moves keep the entry but not its label; removes delete', async () => {
        const entries = [{id: 'e1', day: '2026-12-05', workout: hard, rideId: null, updatedAt: 5, plannedBy: {id: 'c', name: 'Anna'}}];
        const {actions, writes} = setup({entries});
        await actions.movePlanEntry('e1', '2026-12-07');
        expect(writes[0][1]).toBe('/me/plan/e1');
        expect(writes[0][2].data).toMatchObject({day: '2026-12-07'});
        expect(writes[0][2].data.plannedBy).toBeUndefined();
        expect(writes[0][2].data.updatedAt).toBeUndefined();
        await actions.removePlanEntry('e1');
        expect(writes[1]).toEqual(['delete', '/me/plan/e1', {athlete: 'ath-1'}]);
    });

    test('findings read as plain sentences', () => {
        expect(plain('2026-12-03 already has "Z2" (3f2a9c1e-aaaa) planned; remove it first, or propose with replace_planned.'))
            .toBe('2026-12-03 already has "Z2" planned.');
    });
});

import '../src/views/training/day-dialog.js';
import { createCommenter } from '../src/coach/comments.js';

describe('comments on a day', () => {
    test('the commenter calls the server for the athlete (or yourself)', async () => {
        const api = {get: jest.fn(async () => ({comments: [{id: 'c1'}]})), post: jest.fn(async () => ({comment: {id: 'c2'}})), delete: jest.fn(async () => ({}))};
        const mine = createCommenter({api});
        await mine.list();
        expect(api.get).toHaveBeenLastCalledWith('/me/comments', {});
        const theirs = createCommenter({api, athleteId: 'ath-1'});
        expect(await theirs.add('2026-12-01', 'Nice')).toEqual({id: 'c2'});
        expect(api.post).toHaveBeenLastCalledWith('/me/comments', {day: '2026-12-01', text: 'Nice'}, {athlete: 'ath-1'});
        await theirs.remove('c2');
        expect(api.delete).toHaveBeenLastCalledWith('/me/comments/c2', {athlete: 'ath-1'});
    });

    test('the day dialog shows the thread, posts, and deletes your own, also when read-only', async () => {
        document.body.innerHTML = '<day-dialog></day-dialog>';
        const el = document.querySelector('day-dialog');
        el.commenter = {
            add: jest.fn(async (day, text) => ({id: 'n', day, text, createdAt: 2, author: {name: 'Anna'}, mine: true})),
            remove: jest.fn(async () => {}),
        };
        const changed = jest.fn();
        document.body.addEventListener('comments-changed', changed);
        const comments = [
            {id: 'a', day: '2026-12-01', text: 'Thanks!', createdAt: 1, author: {name: 'Dirk'}, mine: false},
            {id: 'b', day: '2026-12-02', text: 'Other day', createdAt: 1, author: {name: 'Dirk'}, mine: false},
        ];
        el.open('2026-12-01', {today: '2026-12-01', summaries: [], plan: [], workouts: [], comments, readOnly: true});
        expect([...el.querySelectorAll('.dd-comment__text')].map(x => x.textContent)).toEqual(['Thanks!']);
        expect(el.querySelector('[data-del-comment]')).toBeNull();
        el.querySelector('.dd-comment-form textarea').value = '  Great ride  ';
        el.querySelector('.dd-comment-form').dispatchEvent(new Event('submit', {bubbles: true, cancelable: true}));
        await new Promise(r => setTimeout(r, 0));
        expect(el.commenter.add).toHaveBeenCalledWith('2026-12-01', 'Great ride');
        expect(changed).toHaveBeenCalledTimes(1);
        el.querySelector('[data-del-comment="n"]').click();
        await new Promise(r => setTimeout(r, 0));
        expect(el.commenter.remove).toHaveBeenCalledWith('n');
        expect(el.querySelectorAll('.dd-comment')).toHaveLength(1);
    });

    test('no commenter, no comments section', () => {
        document.body.innerHTML = '<day-dialog></day-dialog>';
        const el = document.querySelector('day-dialog');
        el.open('2026-12-01', {today: '2026-12-01', summaries: [], plan: [], workouts: []});
        expect(el.querySelector('.dd-comment-form')).toBeNull();
    });
});
