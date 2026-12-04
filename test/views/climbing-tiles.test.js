/**
 * @jest-environment jsdom
 */
import { xf } from '../../src/functions.js';
import { db } from '../../src/db.js';
import { course, createCourseFollower, climbs } from '../../src/course.js';
import { routeFile } from '../../src/workouts/route-file.js';
import '../../src/views/ride-metric.js';

course.stop();

// ~111 m up 10 m, ~111 m down 4 m, ~111 m up 6 m
const gpx = `<gpx><trk><trkseg>
  <trkpt lat="45.000" lon="6"><ele>100</ele></trkpt>
  <trkpt lat="45.001" lon="6"><ele>110</ele></trkpt>
  <trkpt lat="45.002" lon="6"><ele>106</ele></trkpt>
  <trkpt lat="45.003" lon="6"><ele>112</ele></trkpt>
</trkseg></trk></gpx>`;

const tile = id => { const el = document.createElement('ride-metric'); el.dataset.metric = id; document.body.append(el); return el; };
const val = el => el.querySelector('[data-rm-val]').textContent;

describe('climbing on a route', () => {
    test('only the rises count', () => {
        expect(climbs([{y: 100}, {y: 110}, {y: 106}, {y: 112}])).toEqual([0, 10, 10, 16]);
    });

    test('route climb and climb left follow the distance ridden', () => {
        const follower = createCourseFollower();
        const done = tile('route-climb'), left = tile('climb-left');
        xf.dispatch('db:workout', {workout: routeFile.parse(gpx, 'c.gpx')});
        expect(val(done)).toBe('0 / 16');
        xf.dispatch('ui:watchStart');
        xf.dispatch('db:distance', {distance: 55.6});     // halfway up the first rise
        expect(val(done)).toBe('5 / 16');
        expect(val(left)).toBe('11');
        xf.dispatch('db:distance', {distance: 200});      // on the way down: no more climbing
        expect(val(done)).toBe('10 / 16');
        follower.stop();
    });
});

describe('VAM', () => {
    const at = (t, alt) => { db.altitude = alt; xf.dispatch('db:elapsed', {elapsed: t}); };

    test('metres up an hour over 30 s; nothing yet at the start; never below zero', () => {
        const vam = tile('vam');
        at(0, 100);
        expect(val(vam)).toBe('--');
        for(let t = 1; t <= 30; t++) at(t, 100 + t * 0.25);   // 0.25 m/s = 900 m/h
        expect(val(vam)).toBe('900');
        for(let t = 31; t <= 70; t++) at(t, 107.5 - (t - 30) * 0.1);
        expect(val(vam)).toBe('0');
    });

    test('3 s: the last few seconds only', () => {
        const vam = tile('vam-3s');
        for(let t = 0; t <= 20; t++) at(t, 100);
        for(let t = 21; t <= 24; t++) at(t, 100 + (t - 20) * 0.5);   // 1800 m/h
        expect(val(vam)).toBe('1800');
    });
});
