/**
 * @jest-environment jsdom
 */
// A route on a calendar event: small, kept with the event, drawn again from it.
import { routeForEvent, routeFromFile, eventRoutePoints, readEventRoute } from '../../src/training/event-route.js';
import { normalizeGoalEvent, goalEventsFromPlan } from '../../src/training/season.js';

const climb = Array.from({length: 3000}, (_, i) => ({lat: 45.2 + i * 0.0001, lon: 5.7 + Math.sin(i / 300) * 0.01, altitude: 200 + i * 0.3}));

test('a long track kept small: at most 600 points and 120 heights, drawn again with heights along it', () => {
    const r = routeForEvent(climb, {name: ' Col ', distanceM: 33_456.7, climbM: 899.6});
    expect([r.name, r.distanceM, r.climbM]).toEqual(['Col', 33457, 900]);
    expect(r.elevation).toHaveLength(120);
    expect([r.elevation[0], r.elevation.at(-1)]).toEqual([200, 1100]);
    const pts = eventRoutePoints(r);
    expect(pts.length).toBeLessThanOrEqual(601);
    expect(pts[0].lat).toBeCloseTo(45.2, 4);
    expect(pts.at(-1).altitude).toBe(1100);
    expect(r.polyline.length).toBeLessThan(8000);
    expect(routeForEvent([{lat: 0, lon: 0}, {lat: 45, lon: 5}])).toBeNull();
});

test('on an event: kept as it is, checked when read, gone when set to none', () => {
    const route = routeForEvent(climb, {name: 'Col', distanceM: 33000});
    const ev = normalizeGoalEvent({name: 'Race', priority: 'A', route});
    expect(ev.route).toEqual(route);
    expect(normalizeGoalEvent({...ev, route: null}).route).toBeUndefined();
    expect(readEventRoute({polyline: 'x'})).toBeNull();
    expect(readEventRoute({polyline: route.polyline, elevation: [1, 'a', 2.4], distanceM: -5})).toEqual({name: '', polyline: route.polyline, elevation: [1, 2], distanceM: 0, climbM: null});
    const [g] = goalEventsFromPlan([{id: 'e1', day: '2026-12-20', kind: 'event', event: ev, groupRide: 'circle:x'}]);
    expect([g.route.name, g.groupRide]).toEqual(['Col', 'circle:x']);
});

test('from a .gpx route file: its name, distance, climb and heights', () => {
    const pts = Array.from({length: 50}, (_, i) => `<trkpt lat="${45.2 + i * 0.001}" lon="5.7"><ele>${300 + i * 10}</ele></trkpt>`).join('');
    const gpx = `<?xml version="1.0"?><gpx version="1.1" xmlns="http://www.topografix.com/GPX/1/1"><trk><name>Chamrousse</name><trkseg>${pts}</trkseg></trk></gpx>`;
    const r = routeFromFile(new TextEncoder().encode(gpx), 'chamrousse.gpx');
    expect(r.name).toBe('Chamrousse');
    expect(Math.round(r.distanceM / 100)).toBe(54);   // 49 × 111 m
    expect(r.climbM).toBeGreaterThan(400);
    expect(r.elevation[0]).toBe(300);
    expect(() => routeFromFile(new TextEncoder().encode('<gpx></gpx>'), 'x.gpx')).toThrow();
});
