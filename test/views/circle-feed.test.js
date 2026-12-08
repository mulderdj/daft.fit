/**
 * @jest-environment jsdom
 */
const ID = 'c'.repeat(32);
const mockState = {circles: [], rides: [], comments: new Map()};
const mockRefresh = jest.fn(async () => {});
jest.mock('../../src/daft-backend/index.js', () => ({
    get shareCircles() {
        return {
            list: () => mockState.circles,
            get: id => mockState.circles.find(c => c.id === id) ?? null,
            rides: () => mockState.rides,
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
    setLocale('en');
    mockState.circles = [{id: ID, name: 'Crew', status: 'active'}];
    mockState.rides = [];
    mockState.comments = new Map();
    jest.clearAllMocks();
});
afterEach(() => { document.body.innerHTML = ''; });

describe('<circle-feed>', () => {
    test('nothing without an active circle', () => {
        mockState.circles = [{id: ID, name: 'Crew', status: 'joining'}];
        const el = mount();
        expect(el.hidden).toBe(true);
        expect(el.innerHTML).toBe('');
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

    test('three at first, the rest with Show more', () => {
        mockState.rides = Array.from({length: 5}, () => ride());
        const el = mount();
        expect(el.querySelectorAll('df-activity-row')).toHaveLength(3);
        el.querySelector('[data-more]').click();
        expect(el.querySelectorAll('df-activity-row')).toHaveLength(5);
        expect(el.querySelector('[data-more]')).toBeNull();
    });
});
