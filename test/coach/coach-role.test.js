/**
 * @jest-environment jsdom
 */
// Coach accounts and the athlete picker: who the Feed, Plan and Progress
// show, all athletes at once, and no riding for a coach.
import '../training/browser-stubs.js';
import { riders } from '../../src/riders.js';
import { api } from '../../src/account/api.js';
import { coachView } from '../../src/coach/viewing.js';
import { isCoach, applyRole, startRole, placeRiderMenu } from '../../src/coach/role.js';
import { orderAthletes } from '../../src/views/coach-bar.js';
import '../../src/views/training/feed.js';
import { xf } from '../../src/functions.js';

const share = (id, name, perms = {}) => ({id: `s-${id}`, status: 'active', athlete: {id, displayName: name, username: name.toLowerCase()},
    health: false, plan: false, comment: false, ...perms});

describe('the athlete list', () => {
    const rows = [
        {id: 'a', name: 'Anna', last: 100},
        {id: 'b', name: 'Bram', last: 300},
        {id: 'c', name: 'Chloé', last: 200, unread: 2},
        {id: 'd', name: 'Dirk', last: null},
    ];
    test('new notes first, then whoever rode last, then by name', () => {
        expect(orderAthletes(rows).map(r => r.id)).toEqual(['c', 'b', 'a', 'd']);
    });
    test('the search finds a name or username anywhere in it', () => {
        expect(orderAthletes([...rows, {id: 'e', name: 'Eva', username: 'evdb'}], 'DB').map(r => r.id)).toEqual(['e']);
        expect(orderAthletes(rows, 'ra').map(r => r.id)).toEqual(['b']);
        expect(orderAthletes(rows, 'zz')).toEqual([]);
    });
});

describe('all athletes at once', () => {
    afterEach(() => coachView.close());

    test('the team: no single athlete, every athlete with their own source; one athlete closes it', () => {
        const seen = [];
        xf.sub('coach:viewing', v => seen.push(v));
        coachView.openTeam([share('a', 'Anna'), share('b', 'Bram', {plan: true}), {...share('x', 'Xavier'), status: 'pending'}]);
        expect(coachView.viewing()).toBeNull();
        expect(coachView.source()).toBeNull();
        const team = coachView.team();
        expect(team.map(t => t.athlete.id)).toEqual(['a', 'b']);            // only active shares
        expect(team[0].source).toBe(coachView.sourceFor(share('a', 'Anna')));   // one source per athlete
        expect(seen.at(-1).team).toHaveLength(2);
        coachView.open(share('a', 'Anna'));
        expect(coachView.team()).toBeNull();
        expect(coachView.viewing().athlete.id).toBe('a');
    });

    test('a ride from the team opens as its athlete\'s, and the team comes back on the Feed', () => {
        coachView.openTeam([share('a', 'Anna'), share('b', 'Bram')]);
        coachView.peek('b');
        expect(coachView.viewing().athlete.id).toBe('b');
        expect(coachView.team()).toBeNull();
        xf.dispatch('db:page', {page: 'analysis'});
        expect(coachView.viewing().athlete.id).toBe('b');
        xf.dispatch('db:page', {page: 'training'});
        expect(coachView.team().map(t => t.athlete.id)).toEqual(['a', 'b']);
    });

    test('the team feed: each card names its athlete, and notes stay with their athlete', () => {
        const el = document.createElement('activity-feed');
        document.body.append(el);
        const ride = (id, athlete, day) => ({id, day, start: Date.parse(`${day}T09:00:00Z`), name: id, duration: 3600, tss: 50, athlete});
        const anna = {id: 'a', name: 'Anna'}, bram = {id: 'b', name: 'Bram'};
        el.data = {
            summaries: [ride('r1', anna, '2026-11-30'), ride('r2', bram, '2026-11-29')],
            comments: [{id: 'n', day: '2026-11-30', rideId: null, text: 'Easy tomorrow', createdAt: 1, role: 'coach', author: {name: 'C'}, athlete: anna}],
        };
        const [one, two] = el.querySelectorAll('.af-item');
        expect(one.querySelector('.af-who').textContent).toBe('Anna');
        expect(two.querySelector('.af-who').textContent).toBe('Bram');
        expect(one.getAttribute('data-athlete')).toBe('a');
        expect(one.querySelector('ride-thumb').getAttribute('data-athlete')).toBe('a');
        expect(one.querySelector('.af-notes')).not.toBeNull();
        expect(two.querySelector('.af-notes')).toBeNull();          // Anna's day comment isn't on Bram's ride
        el.remove();
    });
});

describe('a coach account', () => {
    // a coach follows athletes through the legacy account server
    beforeEach(() => localStorage.setItem('daftfit:legacy-server', 'on'));
    afterEach(() => {
        localStorage.removeItem('daftfit:legacy-server');
        riders.unlinkAccount(riders.current().id);
        document.body.className = '';
        jest.restoreAllMocks();
    });

    test('is a coach only when signed in with that role', () => {
        expect(isCoach()).toBe(false);
        riders.linkAccount(riders.current().id, {accountId: 'c1', username: 'coach', role: 'coach', token: 't'});
        expect(isCoach()).toBe(true);
        riders.updateAccount(riders.current().id, {token: null});
        expect(isCoach()).toBe(false);
    });

    test('not a coach on a device that keeps its data to itself (server off)', () => {
        riders.linkAccount(riders.current().id, {accountId: 'c1', username: 'coach', role: 'coach', token: 't'});
        localStorage.removeItem('daftfit:legacy-server');
        expect(isCoach()).toBe(false);
    });

    test('has no Ride page: the body class hides it, and the page goes to the Feed', async () => {
        jest.useFakeTimers();
        const pages = [];
        xf.sub('ui:page-set', p => pages.push(p));
        riders.linkAccount(riders.current().id, {accountId: 'c1', username: 'coach', role: 'coach', token: 't'});
        jest.spyOn(api, 'get').mockResolvedValue({user: {role: 'coach'}});
        startRole();
        expect(document.body.classList.contains('role-coach')).toBe(true);
        xf.dispatch('db:page', {page: 'home'});
        jest.runAllTimers();
        expect(pages).toContain('training');
        riders.unlinkAccount(riders.current().id);
        applyRole();
        expect(document.body.classList.contains('role-coach')).toBe(false);
        jest.useRealTimers();
    });

    test('placeRiderMenu mounts #rider-menu globally into [data-rider-slot] on every page and restores to Ride header', () => {
        document.body.innerHTML = `
            <div id="home-page"><header class="ride__header"><div id="rider-menu"></div><div class="sensor"></div></header></div>
            <div id="training-page"><span data-rider-slot></span></div>
            <div id="settings-page"><span data-rider-slot></span></div>
            <div id="workouts-page"><span data-rider-slot></span></div>
            <div id="analysis-page"><span data-rider-slot></span></div>`;
        const menu = document.getElementById('rider-menu');

        for(const p of ['training', 'settings', 'workouts', 'analysis']) {
            placeRiderMenu(p);
            expect(document.querySelector(`#${p}-page [data-rider-slot]`).contains(menu)).toBe(true);
        }

        placeRiderMenu('home');
        expect(document.querySelector('#home-page .ride__header').firstElementChild).toBe(menu);
    });
});
