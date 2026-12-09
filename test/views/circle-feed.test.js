/**
 * @jest-environment jsdom
 */
const ID = 'c'.repeat(32);
const mockState = {circles: [], rides: [], comments: new Map()};
const mockRefresh = jest.fn(async () => {});
const mockPost = jest.fn(async () => {});
jest.mock('../../src/daft-backend/index.js', () => ({
    get shareCircles() {
        return {
            list: () => mockState.circles,
            get: id => mockState.circles.find(c => c.id === id) ?? null,
            rides: () => mockState.rides,
            notes: () => mockState.notes,
            may: () => mockState.may,
            isMine: x => x.author === 'me',
            post: (...a) => mockPost(...a),
            comments: () => mockState.comments,
        };
    },
    refreshCircles: () => mockRefresh(),
}));

import { xf } from '../../src/functions.js';
import { setLocale } from '../../src/i18n/index.js';
import '../../src/views/training/circle-feed.js';

const ride = (over = {}, summary = {}) => ({
    circle: ID, post: 'd'.repeat(32), author: 'ab'.repeat(32), by: 'Bob', eventId: 'e', createdAt: 1, ...over,
    summary: {sport: 'cycling', name: 'Tempo', startMs: Date.UTC(2026, 11, 7, 9), durationS: 3900, distanceM: 30500, elevationGainM: 210, ...summary},
});
const mount = () => { const el = document.createElement('circle-feed'); document.body.append(el); return el; };

beforeEach(() => {
    localStorage.clear();
    setLocale('en');
    mockState.circles = [{id: ID, name: 'Crew', status: 'active'}];
    mockState.rides = [];
    mockState.notes = [];
    mockState.may = false;
    mockState.comments = new Map();
    jest.clearAllMocks();
});
afterEach(() => { document.body.innerHTML = ''; });

describe('<circle-feed>', () => {
    test('nothing without an active circle', () => {
        mockState.circles = [{id: ID, name: 'Crew', status: 'joining'}];
        const el = mount();
        expect(el.textContent.trim()).toBe('');
        expect(el.querySelector('[data-post-open]')).toBeNull();
    });

    test('posts: an announcement on top, the rest by time with the rides; text, never markup; a tap opens it', () => {
        const note = (over) => ({circle: ID, post: 'e'.repeat(32), author: 'ab'.repeat(32), by: 'Ann', eventId: 'x', type: 'post', text: 'Hi', photo: null, ...over});
        mockState.rides = [ride()];   // started 7 Dec 2026, 09:00
        mockState.notes = [
            note({post: '1'.repeat(32), text: 'Newer than the ride <b>!</b>', createdAt: Date.UTC(2026, 11, 8) / 1000}),
            note({post: '2'.repeat(32), text: 'Older', createdAt: Date.UTC(2026, 11, 1) / 1000}),
            note({post: '3'.repeat(32), type: 'announce', text: 'Kit is in', createdAt: Date.UTC(2026, 10, 1) / 1000}),
        ];
        const el = mount();
        const order = [...el.querySelectorAll('.af-list > li')].map(li => li.querySelector('.cf-post__text')?.textContent ?? 'ride');
        expect(order).toEqual(['Kit is in', 'Newer than the ride <b>!</b>', 'ride', 'Older']);
        expect(el.querySelector('.cf-post--pinned .cf-badge').textContent).toBe('Announcement');
        expect(el.querySelector('.cf-post b')).toBeNull();
        const opened = jest.fn();
        window.addEventListener('ride:open', e => opened(e.detail.id), {once: true});
        el.querySelectorAll('[data-note]')[1].click();
        expect(opened).toHaveBeenCalledWith(`circle:${ID}:${'ab'.repeat(32)}:${'1'.repeat(32)}`);
    });

    test('a new post: in the chosen circle, an announcement only where the rider may', async () => {
        mockState.circles = [{id: ID, name: 'Crew', status: 'active', members: [{pubkey: 'me', status: 'member'}]}];
        const el = mount();
        el.querySelector('[data-post-open]').click();
        const form = el.querySelector('[data-post-form]');
        expect(form.querySelector('[data-announce]').hidden).toBe(true);
        form.requestSubmit();
        expect(form.querySelector('[data-post-status]').textContent).toBe('Write something or add a photo.');
        form.querySelector('textarea').value = 'Who rides Sunday?';
        form.requestSubmit();
        await new Promise(r => setTimeout(r, 0));
        expect(mockPost).toHaveBeenCalledWith({circle: ID, text: 'Who rides Sunday?', photo: null, announce: false});
        expect(el.querySelector('[data-post-form]')).toBeNull();

        mockState.may = true;
        el.querySelector('[data-post-open]').click();
        expect(el.querySelector('[data-announce]').hidden).toBe(false);
    });

    test('says so when nobody shared a ride yet, and shows one when it arrives', () => {
        const el = mount();
        expect(el.textContent).toContain('No rides yet');
        mockState.rides = [ride()];
        xf.dispatch('circles:changed', 1);
        expect(el.querySelector('.af-who').textContent).toBe('Bob');
        expect(el.querySelector('.cf-circle').textContent).toBe('Crew');
        expect(el.querySelector('df-activity-row').getAttribute('distance')).toBe('30.5 km');
    });

    test('opening Feed checks for new rides', () => {
        mount();
        xf.dispatch('db:page', {page: 'settings'});
        expect(mockRefresh).not.toHaveBeenCalled();
        xf.dispatch('db:page', {page: 'training'});
        expect(mockRefresh).toHaveBeenCalledTimes(1);
    });

    test('a tap opens the ride', () => {
        mockState.rides = [ride()];
        const opened = jest.fn();
        window.addEventListener('ride:open', e => opened(e.detail), {once: true});
        mount().querySelector('df-activity-row').dispatchEvent(new CustomEvent('df-select', {bubbles: true}));
        expect(opened).toHaveBeenCalledWith({id: `circle:${ID}:${'ab'.repeat(32)}:${'d'.repeat(32)}`, from: 'training'});
    });

    test('names from others are text, never markup; without a name, the short ID', () => {
        mockState.rides = [ride({by: '<img src=x>'}, {name: '"><img src=y>'}), ride({by: ''})];
        const el = mount();
        expect(el.querySelector('img')).toBeNull();
        expect(el.querySelectorAll('.af-who')[1].textContent).toBe('abababab…abab');
    });

    test('the number of comments and the latest one', () => {
        mockState.rides = [ride()];
        const c = (by, text) => ({id: text, author: 'a', by, createdAt: 1, text});
        mockState.comments = new Map([[`30078:${'ab'.repeat(32)}:daft.fit:circle:${ID}:${'d'.repeat(32)}`, [c('Ann', 'First'), c('Cas', '<b>Last</b>')]]]);
        const el = mount();
        expect(el.querySelector('.cf-notes').textContent).toBe('2');
        expect(el.querySelector('.cf-latest').textContent).toBe('Cas: <b>Last</b>');
    });

    test('twenty at first, the rest with Show more', () => {
        mockState.rides = Array.from({length: 25}, () => ride());
        const el = mount();
        expect(el.querySelectorAll('df-activity-row')).toHaveLength(20);
        el.querySelector('[data-more]').click();
        expect(el.querySelectorAll('df-activity-row')).toHaveLength(25);
        expect(el.querySelector('[data-more]')).toBeNull();
    });

    test('a list of circles: all, or one, remembered; a circle that is gone falls back to all', () => {
        const other = 'f'.repeat(32);
        mockState.rides = [ride(), ride({circle: other, by: 'Cas'})];
        const sw = () => { const s = document.createElement('feed-switch'); document.body.append(s); return s; };
        const pick = (x, id) => { const s = x.querySelector('[data-circle-choose]'); s.value = id; s.dispatchEvent(new Event('change', {bubbles: true})); };
        expect([...sw().querySelectorAll('[data-circle-choose] option')].map(o => o.textContent)).toEqual(['All circles', 'Crew']);
        mockState.circles = [...mockState.circles, {id: other, name: '<b>Club</b>', status: 'active'}];
        document.body.innerHTML = '';
        const s = sw(), el = mount(), names = x => [...x.querySelectorAll('.af-who')].map(w => w.textContent);
        expect([...s.querySelectorAll('[data-circle-choose] option')].map(b => b.textContent)).toEqual(['All circles', 'Crew', '<b>Club</b>']);
        expect(names(el)).toEqual(['Bob', 'Cas']);
        expect(s.querySelector('[data-feed-view="circles"]').textContent).toBe('Circle feed');
        pick(s, other);
        expect(names(el)).toEqual(['Cas']);
        // the button names the circle, and picking one opens Circle feed
        expect(s.querySelector('[data-feed-view="circles"]').textContent).toBe('<b>Club</b>');
        expect(s.querySelector('[data-feed-view="circles"]').getAttribute('aria-pressed')).toBe('true');
        expect(names(mount())).toEqual(['Cas']);
        const opened = jest.fn();
        window.addEventListener('ride:open', e => opened(e.detail.id), {once: true});
        el.querySelector('df-activity-row').dispatchEvent(new CustomEvent('df-select', {bubbles: true}));
        expect(opened.mock.calls[0][0]).toContain(other);
        mockState.circles = [mockState.circles[0], {id: 'e'.repeat(32), name: 'New', status: 'active'}];
        xf.dispatch('circles:changed', 1);
        expect(s.querySelector('[data-circle-choose]').value).toBe('all');
        expect(s.querySelector('[data-feed-view="circles"]').textContent).toBe('Circle feed');
    });
});

describe('<feed-switch>', () => {
    const page = () => {
        const p = document.createElement('training-page');
        p.innerHTML = '<feed-switch></feed-switch>';
        document.body.append(p);
        return p;
    };

    test('My feed first; the choice is remembered', () => {
        const p = page();
        expect(p.getAttribute('data-feed')).toBe('mine');
        p.querySelector('[data-feed-view="circles"]').click();
        expect(p.getAttribute('data-feed')).toBe('circles');
        expect(mockRefresh).toHaveBeenCalledTimes(1);
        expect(page().getAttribute('data-feed')).toBe('circles');
    });

    test('without a circle: no switch, and the rider\'s own feed whatever was chosen', () => {
        page().querySelector('[data-feed-view="circles"]').click();
        mockState.circles = [];
        const p = page();
        expect(p.querySelector('feed-switch').hidden).toBe(true);
        expect(p.getAttribute('data-feed')).toBe('mine');
    });
});
