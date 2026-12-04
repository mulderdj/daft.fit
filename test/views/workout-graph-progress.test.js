/**
 * @jest-environment jsdom
 */
import { WorkoutGraph } from '../../src/views/workout-graph.js';

describe('WorkoutGraph.progress', () => {
    test('does nothing while the graph has no interval bars (hidden graph)', () => {
        const parent = document.createElement('div');
        const self = {workoutStatus: 'started', workout: {intervals: [{duration: 60}]}};
        const dom = {intervals: [], active: document.createElement('div'), progress: document.createElement('div')};
        expect(() => WorkoutGraph.prototype.progress.call(self, {index: 0, dom, parent})).not.toThrow();
    });
});

describe('<workout-graph> moved between ride screens', () => {
    test('the progress cursor keeps moving after the graph is detached and attached again', () => {
        const rect = Element.prototype.getBoundingClientRect;
        Element.prototype.getBoundingClientRect = function() {
            return /** @type {any} */ ({left: 0, top: 0, width: 300, height: 100, right: 300, bottom: 100});
        };
        try {
            const el = /** @type {any} */ (document.createElement('workout-graph'));
            const slotA = document.createElement('div'), slotB = document.createElement('div');
            document.body.append(slotA, slotB);
            slotA.append(el);
            el.onWorkoutStatus('started');
            el.onWorkout({meta: {}, intervals: [{duration: 60, steps: [{duration: 60, power: 0.5}]}]});
            el.onLapTime(60);
            expect(el.querySelector('#progress').style.width).toBe('0px');
            slotB.append(el);                       // the ride screens move the tile
            el.onLapTime(30);
            expect(el.querySelector('#progress').style.width).toBe('150px');
        } finally {
            Element.prototype.getBoundingClientRect = rect;
        }
    });
});
