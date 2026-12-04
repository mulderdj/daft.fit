/**
 * @jest-environment jsdom
 */
import { xf } from '../src/functions.js';
import { course, createCourseFollower, indexAt, positionAt } from '../src/course.js';

course.stop();   // the app's own follower: each test makes its own
import { routeFile } from '../src/workouts/route-file.js';

// up 5 m per ~111 m, then flat: about 333 m in all
const gpx = `<gpx><trk><trkseg>
  <trkpt lat="45.000" lon="6"><ele>100</ele></trkpt>
  <trkpt lat="45.001" lon="6"><ele>105</ele></trkpt>
  <trkpt lat="45.002" lon="6"><ele>110</ele></trkpt>
  <trkpt lat="45.003" lon="6"><ele>110</ele></trkpt>
</trkseg></trk></gpx>`;

describe('riding a route', () => {
    let follower, seen, listening;
    const last = topic => seen.filter(([t]) => t === topic).map(([, v]) => v).at(-1);
    const all = topic => seen.filter(([t]) => t === topic).map(([, v]) => v);

    beforeEach(() => {
        seen = [];
        follower?.stop();
        listening?.abort();
        listening = new AbortController();
        follower = createCourseFollower();
        for(const t of ['ui:slope-target-set', 'ui:mode-set', 'course:position', 'course:progress', 'course:finished']) {
            xf.sub(t, v => seen.push([t, v]), {signal: listening.signal});
        }
        xf.dispatch('db:workout', {workout: routeFile.parse(gpx, 'r.gpx')});
    });

    test('starting a ride: slope mode, the first climb', () => {
        xf.dispatch('ui:watchStart');
        expect(last('ui:mode-set')).toBeDefined();
        expect(last('ui:slope-target-set')).toBeCloseTo(4.5, 0);
        expect(last('course:progress').left).toBeGreaterThan(330);
    });

    test('the slope follows the distance; the position moves between points', () => {
        xf.dispatch('ui:watchStart');
        xf.dispatch('db:distance', {distance: 55});
        const pos = last('course:position');
        expect(pos.position_lat).toBeGreaterThan(45.0004);
        expect(pos.position_lat).toBeLessThan(45.0006);
        expect(pos.distance).toBe(55);
        xf.dispatch('db:distance', {distance: 250});           // past several points at once: the flat part
        expect(last('ui:slope-target-set')).toBeCloseTo(0, 5);
        expect(last('course:progress').left).toBeGreaterThan(80);
    });

    test('at the end: flat, finished, and no starting over', () => {
        xf.dispatch('ui:watchStart');
        xf.dispatch('db:distance', {distance: 120});
        xf.dispatch('db:distance', {distance: 400});
        expect(last('ui:slope-target-set')).toBe(0);
        expect(all('course:finished')).toHaveLength(1);
        expect(last('course:progress').left).toBe(0);
        const n = seen.length;
        xf.dispatch('db:distance', {distance: 450});
        xf.dispatch('db:distance', {distance: 500});
        expect(seen.length).toBe(n);
    });

    test('a workout without a route does nothing', () => {
        xf.dispatch('db:workout', {workout: {meta: {name: 'Sweet spot'}, intervals: []}});
        xf.dispatch('ui:watchStart');
        xf.dispatch('db:distance', {distance: 100});
        expect(all('ui:mode-set')).toHaveLength(0);
        expect(all('course:position')).toHaveLength(0);
    });
});

describe('helpers', () => {
    const pts = [{distance: 0, y: 0, position_lat: 0, position_long: 0}, {distance: 10, y: 1, position_lat: 1, position_long: 2}, {distance: 20, y: 1, position_lat: 2, position_long: 2}];
    test('indexAt', () => {
        expect(indexAt(pts, 0)).toBe(0);
        expect(indexAt(pts, 15, 0)).toBe(1);
        expect(indexAt(pts, 25, 1)).toBe(2);
        expect(indexAt(pts, 5, 2)).toBe(0);     // went back: searched again from the start
    });
    test('positionAt interpolates', () => {
        expect(positionAt(pts, 5, 0)).toEqual({position_lat: 0.5, position_long: 1, altitude: 0.5});
    });
});
