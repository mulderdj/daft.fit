/**
 * @jest-environment jsdom
 */
import { routeFile } from '../../src/workouts/route-file.js';
import { models } from '../../src/models/models.js';

// about 111 m per 0.001° of latitude
const gpx = `<?xml version="1.0"?>
<gpx version="1.1" creator="test" xmlns="http://www.topografix.com/GPX/1/1">
  <metadata><name>Col_de_test</name></metadata>
  <trk><name>ignored</name><trkseg>
    <trkpt lat="45.000" lon="6.000"><ele>1000</ele></trkpt>
    <trkpt lat="45.001" lon="6.000"><ele>1005</ele></trkpt>
    <trkpt lat="45.002" lon="6.000"><ele>1010</ele></trkpt>
    <trkpt lat="45.003" lon="6.000"><ele>1010</ele></trkpt>
  </trkseg></trk>
</gpx>`;

const tcx = `<?xml version="1.0"?>
<TrainingCenterDatabase xmlns="http://www.garmin.com/xmlschemas/TrainingCenterDatabase/v2">
  <Courses><Course><Name>Loop</Name><Track>
    <Trackpoint><Position><LatitudeDegrees>45</LatitudeDegrees><LongitudeDegrees>6</LongitudeDegrees></Position><AltitudeMeters>200</AltitudeMeters><DistanceMeters>0</DistanceMeters></Trackpoint>
    <Trackpoint><Position><LatitudeDegrees>45.001</LatitudeDegrees><LongitudeDegrees>6</LongitudeDegrees></Position><AltitudeMeters>190</AltitudeMeters><DistanceMeters>100</DistanceMeters></Trackpoint>
    <Trackpoint><Time>x</Time></Trackpoint>
    <Trackpoint><Position><LatitudeDegrees>45.002</LatitudeDegrees><LongitudeDegrees>6</LongitudeDegrees></Position><AltitudeMeters>190</AltitudeMeters><DistanceMeters>200</DistanceMeters></Trackpoint>
  </Track></Course></Courses>
</TrainingCenterDatabase>`;

describe('routes from .gpx and .tcx', () => {
    test('a .gpx track: positions, elevation, distance measured, its name', () => {
        const c = routeFile.parse(gpx, 'x.gpx');
        expect(c.meta.name).toBe('Col de test');
        expect(c.meta.category).toBe('Course');
        expect(c.points).toHaveLength(4);
        expect(c.meta.distance).toBeGreaterThan(330);
        expect(c.meta.distance).toBeLessThan(337);
        expect(c.points[0]).toMatchObject({position_lat: 45, position_long: 6, y: 1000, distance: 0});
        expect(c.points[0].slope).toBeCloseTo(4.5, 0);          // 5 m up over ~111 m
        expect(c.points[2].slope).toBeCloseTo(0, 5);
        expect(c.pointsSimplified.length).toBeGreaterThanOrEqual(2);
    });

    test('a .tcx course: its own distances; points without a position are left out', () => {
        const c = routeFile.parse(tcx, 'loop.tcx');
        expect(c.meta.name).toBe('Loop');
        expect(c.points.map(p => p.distance)).toEqual([0, 100, 200]);
        expect(c.points[0].slope).toBeCloseTo(-10, 0);
        expect(c.meta.distance).toBe(200);
    });

    test('route points (rtept) when there is no track; no elevation is flat', () => {
        const c = routeFile.parse('<gpx><rte><rtept lat="1" lon="1"/><rtept lat="1.001" lon="1"/></rte></gpx>', 'plain.gpx');
        expect(c.meta.name).toBe('plain');
        expect(c.points.every(p => p.slope === 0)).toBe(true);
    });

    test('files without a route say so', () => {
        expect(() => routeFile.parse('<gpx><wpt lat="1" lon="1"/></gpx>', 'w.gpx')).toThrow(/no route/);
        expect(() => routeFile.parse('<gpx><trkpt lat="1" lon="1"/><trkpt lat="1" lon="1"/></gpx>', 's.gpx')).toThrow(/don't go anywhere/);
        expect(() => routeFile.parse('<gpx', 'bad.gpx')).toThrow(/not a readable route/);
    });

    test('loading one in the app gives a course to ride', () => {
        const w = models.workout.parse(gpx, 'col.gpx');
        expect(w.meta.category).toBe('Course');
        expect(w.points.length).toBe(4);
    });
});
