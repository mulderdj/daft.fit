/**
 * @jest-environment jsdom
 */
import { xf } from '../../src/functions.js';
import '../../src/views/workout-list.js';
import { pageFromHash } from '../../src/views/navigation.js';

const workouts = [
    {id: 'w1', meta: {name: 'Sweet spot', category: 'Threshold', duration: 3600}, intervals: [{duration: 3600, steps: [{duration: 3600, power: 0.9}]}]},
    {id: 'r1', meta: {name: 'Col du Test', category: 'Route', distance: 12000}, points: [{x: 0, y: 100}, {x: 12000, y: 600}]},
];

function mount() {
    document.body.innerHTML = '<workout-list></workout-list>';
    const el = document.querySelector('workout-list');
    xf.dispatch('db:workouts', {workouts});
    return el;
}
const names = el => [...el.querySelectorAll('.workout--name')].map(n => n.textContent);

afterEach(() => { document.body.innerHTML = ''; history.replaceState(null, '', '#'); });

describe('Library: Workouts | Routes', () => {
    test('workouts by default, routes on the other side of the filter', () => {
        const el = mount();
        expect(names(el)).toEqual(['Sweet spot']);
        history.replaceState(null, '', '#workouts');
        el.querySelector('[data-kind="routes"]').click();
        expect(names(el)).toEqual(['Col du Test']);
        expect(el.querySelector('[data-kind="routes"]').getAttribute('aria-pressed')).toBe('true');
        expect(location.hash).toBe('#workouts/routes');
    });

    test('#workouts/routes opens the Library on its routes', () => {
        expect(pageFromHash('#workouts/routes')).toBe('workouts');
        const el = mount();
        window.dispatchEvent(new CustomEvent('workouts:kind', {detail: 'routes'}));
        expect(names(el)).toEqual(['Col du Test']);
        xf.dispatch('db:page', {page: 'plan'});
        expect(names(el)).toEqual(['Sweet spot']);
    });

    test('no routes yet: says how to add one', () => {
        document.body.innerHTML = '<workout-list></workout-list>';
        const el = document.querySelector('workout-list');
        xf.dispatch('db:workouts', {workouts: [workouts[0]]});
        el.querySelector('[data-kind="routes"]').click();
        expect(el.querySelector('.workouts__empty').textContent).toContain('No routes yet');
    });
});
