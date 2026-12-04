/**
 * @jest-environment jsdom
 */
import { xf } from '../src/functions.js';
import { db } from '../src/db.js';
import { course } from '../src/course.js';
import { partner, createPartner, partnerSettings, routeKey, fromSplits, steady, STEP } from '../src/partner.js';
import { routeFile } from '../src/workouts/route-file.js';

partner.stop();   // the app's own: each test makes its own
course.stop();

// a straight 1 km (0.009° of latitude), flat
const gpx = `<gpx><metadata><name>Kilometre</name></metadata><trk><trkseg>
  <trkpt lat="45.000" lon="6"><ele>100</ele></trkpt>
  <trkpt lat="45.009" lon="6"><ele>100</ele></trkpt>
</trkseg></trk></gpx>`;

describe('partners', () => {
    test('steady: distance and time at a speed', () => {
        const p = steady(36, 1000);           // 10 m/s
        expect(p.time).toBe(100);
        expect(p.distanceAt(25)).toBe(250);
        expect(p.timeAt(500)).toBe(50);
        expect(p.distanceAt(500)).toBe(1000);
    });

    test('a best ride replayed from its times every 50 m', () => {
        const splits = [0, 10, 15, 30];       // 0, 50, 100, end at 120 m
        const p = fromSplits({time: 30, splits}, 120);
        expect(p.timeAt(75)).toBe(12.5);
        expect(p.distanceAt(12.5)).toBe(75);
        expect(p.timeAt(110)).toBe(22.5);
        expect(p.distanceAt(40)).toBe(120);
    });

    test('a route is known by its name and length', () => {
        expect(routeKey(routeFile.parse(gpx, 'k.gpx'))).toMatch(/^Kilometre\|\d+$/);
        expect(routeKey({meta: {name: 'Sweet spot'}, intervals: []})).toBeNull();
    });
});

describe('riding against the partner', () => {
    let p, updates, listening;
    const ride = (d, t) => { db.elapsed = t; xf.dispatch('course:progress', {distance: d, total: 1000, left: 1000 - d}); xf.dispatch('db:elapsed', {elapsed: t}); };

    beforeEach(() => {
        localStorage.clear();
        p?.stop(); listening?.abort();
        listening = new AbortController();
        p = createPartner();
        updates = [];
        xf.sub('partner:update', u => updates.push(u), {signal: listening.signal});
        xf.dispatch('db:workout', {workout: routeFile.parse(gpx, 'k.gpx')});
        db.elapsed = 0;
    });

    test('no ride of the route yet: a steady partner; behind it shows as positive seconds', () => {
        partnerSettings.speed = 36;
        xf.dispatch('ui:watchStart');
        ride(400, 50);                         // the partner did 400 m in 40 s
        const u = updates.at(-1);
        expect(u.kind).toBe('steady');
        expect(u.gap).toBeCloseTo(10, 0);
        expect(u.lat).toBeGreaterThan(45.004);  // 500 m along
        expect(u.lat).toBeLessThan(45.0046);
    });

    test('a finished ride becomes the best to ride against', () => {
        const results = [];
        xf.sub('partner:result', r => results.push(r), {signal: listening.signal});
        xf.dispatch('ui:watchStart');
        for(let d = 0; d <= 1000; d += STEP) ride(d, d / 8);
        xf.dispatch('course:finished', {distance: 1000});
        expect(results.at(-1)).toMatchObject({time: 125, best: true, previous: null});

        xf.dispatch('watch:stopped');
        xf.dispatch('ui:watchStart');
        ride(500, 60);                         // the best was at 500 m after 62.5 s
        const u = updates.at(-1);
        expect(u.kind).toBe('best');
        expect(u.gap).toBeCloseTo(-2.5, 1);    // ahead
    });

    test('off: no partner', () => {
        partnerSettings.mode = 'off';
        xf.dispatch('ui:watchStart');
        ride(100, 10);
        expect(updates.filter(Boolean)).toHaveLength(0);
    });
});
