/**
 * @jest-environment jsdom
 */
const mockPlatform = {android: false};
jest.mock('../../src/platform/index.js', () => ({get platform() { return mockPlatform; }}));

import { xf } from '../../src/functions.js';
import { setLocale } from '../../src/i18n/index.js';
import { useNotifyBackend, notifySettings, notifyState } from '../../src/notify/index.js';
import {
    startNotifySources, circleNews, newBests, endingSoon, reminderFor, reminderDue, syncSummary, workoutReminder,
} from '../../src/notify/sources.js';
import { circlePostCoordinate } from '../../src/daft-protocol/circles.js';

const ME = 'me'.padEnd(64, '0');
const ANN = 'ann'.padEnd(64, '0');
const isMine = x => x.author === ME;
const post = (author, post, createdAt, extra = {}) => ({circle: 'c1', post, author, by: author === ME ? 'Me' : 'Ann', eventId: `ev-${post}`, createdAt, ...extra});
const flush = async () => { for(let i = 0; i < 6; i++) await Promise.resolve(); };

function fakeBackend() {
    return {name: 'fake', shown: [], permission: async () => 'granted', request: async () => 'granted', async show(n) { this.shown.push(n); return true; }};
}

let shown;
beforeEach(() => {
    localStorage.clear();
    setLocale('en', {persist: false});
    Object.defineProperty(document, 'visibilityState', {value: 'hidden', configurable: true});
    const b = fakeBackend();
    shown = b.shown;
    useNotifyBackend({backend: b});
});

describe('circleNews', () => {
    const mine = post(ME, 'p1', 100);
    const ann = post(ANN, 'p2', 200);
    const on = circlePostCoordinate(mine);
    const comments = new Map([[on, [
        {id: 'k1', on, author: ANN, by: 'Ann', createdAt: 210, text: 'Nice ride'},
        {id: 'k2', on, author: ME, by: 'Me', createdAt: 220, text: 'Thanks'},
    ]], [circlePostCoordinate(ann), [{id: 'k3', author: 'zed', by: 'Zed', createdAt: 230, text: 'not my thread'}]]]);
    const reactions = new Map([[on, [{author: ANN, by: 'Ann', react: 'like', createdAt: 240}, {author: ME, by: 'Me', react: 'like', createdAt: 241}]]]);

    test('others\' posts, comments in my threads, kudos on my posts; never mine', () => {
        const got = circleNews({posts: [mine, ann], comments, reactions, isMine, since: 0});
        expect(got.map(x => x.type)).toEqual(['post', 'comment', 'kudos']);
        expect(got.map(x => x.by)).toEqual(['Ann', 'Ann', 'Ann']);
    });

    test('only after the mark', () => {
        expect(circleNews({posts: [mine, ann], comments, reactions, isMine, since: 215}).map(x => x.type)).toEqual(['kudos']);
    });

    test('posts and comments naming me are left to the mention notice', () => {
        const named = {...ann, mentions: [ME]};
        const k = new Map([[on, [{id: 'k4', on, author: ANN, by: 'Ann', createdAt: 250, text: '@Me look', mentions: [ME]}]]]);
        const mentionsMe = (x) => Array.isArray(x.mentions) && x.mentions.includes(ME);
        expect(circleNews({posts: [mine, named], comments: k, reactions: new Map(), isMine, since: 0, mentionsMe})).toEqual([]);
    });
});

describe('newBests', () => {
    const seg = {version: 2, spec: {block: {kind: 'segment'}}};
    const power = {version: 2, spec: {block: {kind: 'best_effort', metric: 'power_w'}}};
    const totals = {version: 2, spec: {block: {kind: 'totals'}}};
    const defs = {s: seg, p: power, t: totals};
    test('the first value sets the best; better is lower for times, higher for power', () => {
        let r = newBests({s: {value: 300}, p: {value: 250}, t: {value: 9}}, {}, c => defs[c]);
        expect(r.improved).toEqual([]);
        expect(r.bests).toEqual({s: 300, p: 250});
        r = newBests({s: {value: 290}, p: {value: 240}}, r.bests, c => defs[c]);
        expect(r.improved).toEqual([{coordinate: 's', value: 290, before: 300}]);
        r = newBests({p: {value: 260}}, r.bests, c => defs[c]);
        expect(r.improved.map(x => x.coordinate)).toEqual(['p']);
    });
});

describe('endingSoon', () => {
    test('joined challenges with dates that end within a day', () => {
        const now = new Date('2026-12-15T10:00:00').getTime();
        const ch = (coordinate, to) => ({challenge: {coordinate, rules: {title: coordinate}, spec: {window: {kind: 'dates', from: '2026-12-01', to}}}});
        const got = endingSoon([ch('today', '2026-12-15'), ch('later', '2026-12-20'), ch('past', '2026-12-14'), {challenge: {coordinate: 'x', spec: {}}}], now);
        expect(got.map(x => x.coordinate)).toEqual(['today']);
    });
});

describe('workout reminder', () => {
    const workout = {meta: {name: 'Sweet spot'}, intervals: [{duration: 3600, power: 0.9}, {duration: 900, power: 0.5}]};
    test('today\'s planned workout with its duration and TSS', () => {
        const r = reminderFor([{id: 'e1', day: '2026-12-15', workout}], '2026-12-15', 250);
        expect(r.title).toBe('Today: Sweet spot');
        expect(r.body).toBe('1:15 h · 87 TSS');
    });
    test('none when nothing is planned, or it is done', () => {
        expect(reminderFor([{id: 'e1', day: '2026-12-14', workout}], '2026-12-15')).toBeNull();
        expect(reminderFor([{id: 'e1', day: '2026-12-15', workout, rideId: 'r1'}], '2026-12-15')).toBeNull();
        expect(reminderFor([{id: 'e1', day: '2026-12-15', workout, deleted: true}], '2026-12-15')).toBeNull();
    });
    test('workoutReminder(day) reads the plan', async () => {
        const r = await workoutReminder('2026-12-15', {entries: async () => [{id: 'e1', day: '2026-12-15', workout}], ftp: () => 250});
        expect(r.title).toContain('Sweet spot');
    });
    test('due once a day, from the chosen time', () => {
        const at = new Date('2026-12-15T07:29:00');
        expect(reminderDue(at, '07:30', undefined, '2026-12-15')).toBe(false);
        expect(reminderDue(new Date('2026-12-15T07:30:00'), '07:30', undefined, '2026-12-15')).toBe(true);
        expect(reminderDue(new Date('2026-12-15T09:00:00'), '07:30', '2026-12-15', '2026-12-15')).toBe(false);
    });
});

describe('syncSummary', () => {
    test('one line for a run', () => {
        expect(syncSummary({rides: 0, matched: [], backup: false})).toBeNull();
        const s = syncSummary({rides: 3, matched: ['Sweet spot'], backup: true});
        expect(s.body).toBe('Rides imported: 3 · Planned workout done: Sweet spot · Backup written');
        expect(s.open).toBe('feed');
        expect(syncSummary({rides: 0, matched: [], backup: true}).open).toBe('settings/account');
    });
});

describe('startNotifySources', () => {
    function backend(over = {}) {
        const mine = post(ME, 'p1', 100);
        const state = {posts: [mine], comments: new Map(), reactions: new Map()};
        const b = {
            state,
            shareCircles: {
                rides: () => state.posts, notes: () => [], comments: () => state.comments, reactions: () => state.reactions,
                isMine, get: () => ({name: 'Club'}),
            },
            refreshCircles: jest.fn(),
            challenges: {
                definitions: () => [{coordinate: 'seg', version: 2, rules: {title: 'Hill'}, spec: {block: {kind: 'segment'}}}],
                joinedChallenges: () => [],
            },
            ...over,
        };
        return b;
    }

    test('circles: the first look sets the mark; new posts by others are told once', async () => {
        const b = backend();
        let nowMs = 1000 * 1000;
        const stop = startNotifySources({backend: async () => b, now: () => nowMs, refreshEveryMs: 0});
        xf.dispatch('circles:changed', 1);
        await flush();
        expect(shown).toHaveLength(0);
        b.state.posts.push(post(ANN, 'p2', 1001), post(ME, 'p3', 1002));
        nowMs += 5000;
        xf.dispatch('circles:changed', 2);
        await flush();
        expect(shown.map(n => [n.kind, n.title, n.body, n.open])).toEqual([['circle', 'Ann posted in your circle', 'Club', 'circles']]);
        xf.dispatch('circles:changed', 3);
        await flush();
        expect(shown).toHaveLength(1);
        stop();
    });

    test('circles off: nothing', async () => {
        notifySettings.set({kinds: {circle: false}});
        const b = backend();
        notifyState.set({circleSince: 0});
        b.state.posts.push(post(ANN, 'p2', 1001));
        const stop = startNotifySources({backend: async () => b, now: () => 2000 * 1000, refreshEveryMs: 0});
        xf.dispatch('circles:changed', 1);
        xf.dispatch('circles:mentioned', [{post: post(ANN, 'p2', 1001), by: 'Ann', comment: true}]);
        await flush();
        expect(shown).toHaveLength(0);
        stop();
    });

    test('mentions: once each', async () => {
        const stop = startNotifySources({backend: async () => backend(), now: () => 0, refreshEveryMs: 0});
        const m = [{post: post(ANN, 'p2', 1001), by: 'Ann', comment: true}];
        xf.dispatch('circles:mentioned', m);
        xf.dispatch('circles:mentioned', m);
        await flush();
        expect(shown.map(n => n.title)).toEqual(['Ann mentioned you']);
        stop();
    });

    test('challenges: a medal and a new best', async () => {
        const stop = startNotifySources({backend: async () => backend(), now: () => 0, refreshEveryMs: 0});
        xf.dispatch('challenges:graded', {newlyEarned: [{coordinate: 'seg', medal: 'gold'}], progress: {seg: {value: 300}}});
        await flush();
        xf.dispatch('challenges:graded', {newlyEarned: [], progress: {seg: {value: 280}}});
        await flush();
        xf.dispatch('challenges:graded', {newlyEarned: [{coordinate: 'seg', medal: 'gold'}], progress: {seg: {value: 290}}});
        await flush();
        expect(shown.map(n => [n.title, n.body])).toEqual([['Medal earned: Gold', 'Hill'], ['New personal best', 'Hill']]);
        stop();
    });

    test('sync: one summary per run', async () => {
        jest.useFakeTimers();
        const stop = startNotifySources({backend: async () => backend(), now: () => 0, refreshEveryMs: 0});
        xf.dispatch('connectors:imported', {count: 2});
        xf.dispatch('connectors:imported', {count: 1});
        xf.dispatch('plan:matched', {name: 'Sweet spot'});
        xf.dispatch('backup:written', {name: 'b'});
        jest.advanceTimersByTime(5000);
        jest.useRealTimers();
        await flush();
        expect(shown).toHaveLength(1);
        expect(shown[0]).toMatchObject({kind: 'sync', tag: 'sync', body: 'Rides imported: 3 · Planned workout done: Sweet spot · Backup written'});
        stop();
    });

    test('workout reminder: once at the chosen time', async () => {
        jest.useFakeTimers();
        const day = new Date();
        const iso = `${day.getFullYear()}-${String(day.getMonth() + 1).padStart(2, '0')}-${String(day.getDate()).padStart(2, '0')}`;
        notifySettings.set({reminderAt: '00:00'});
        const entries = jest.fn(async () => [{id: 'e1', day: iso, workout: {meta: {name: 'Z2'}, intervals: [{duration: 1800, power: 0.6}]}}]);
        const stop = startNotifySources({backend: async () => backend(), now: () => Date.now(), refreshEveryMs: 0, entries, ftp: () => 250});
        jest.advanceTimersByTime(60_000);
        jest.useRealTimers();
        await flush();
        expect(shown.map(n => [n.kind, n.title, n.open])).toEqual([['workout', 'Today: Z2', 'plan']]);
        stop();
    });
});
