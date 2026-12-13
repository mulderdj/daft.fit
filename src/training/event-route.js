// @ts-check
//
// A route on a calendar event (a race, a group ride): small enough to keep
// and sync with the plan, enough to draw it. The line as an encoded polyline
// (at most POINTS points), its height profile (at most HEIGHTS values, evenly
// along it), its distance, climb and name. From a track, or from a route
// file (.gpx, .tcx, .fit) through the same reader as group rides.
//
//   routeForEvent(track, {name, distanceM, climbM})  -> EventRoute | null
//   routeFromFile(bytes, fileName)                   -> EventRoute (throws when unreadable)
//   eventRoutePoints(route)                          -> [{lat, lon, altitude}] to draw
//

import { encodePolyline, decodePolyline } from '../daft-protocol/challenges.js';
import { routeFile } from '../workouts/route-file.js';
import { localCourse } from '../fit/local-course.js';

const POINTS = 600;
const HEIGHTS = 120;
const POLYLINE_MAX = 20000;

/** @typedef {{name: string, polyline: string, elevation: number[], distanceM: number, climbM: number | null}} EventRoute */

/**
 * @param {Array<{lat: number, lon: number, altitude?: number | null, alt?: number | null}>} track
 * @param {{name?: string, distanceM?: number, climbM?: number | null}} [meta]
 * @returns {EventRoute | null}
 */
function routeForEvent(track, {name = '', distanceM = 0, climbM = null} = {}) {
    const pts = track.filter(p => Number.isFinite(p.lat) && Number.isFinite(p.lon) && !(p.lat === 0 && p.lon === 0));
    if(pts.length < 2) return null;
    const step = Math.max(1, Math.ceil(pts.length / POINTS));
    const line = pts.filter((_, i) => i % step === 0 || i === pts.length - 1);
    const alts = pts.map(p => p.altitude ?? p.alt).filter(a => typeof a === 'number' && Number.isFinite(a));
    const count = Math.min(HEIGHTS, alts.length);
    const elevation = alts.length >= 2
        ? Array.from({length: count}, (_, i) => Math.round(/** @type {number} */ (alts[Math.round((i * (alts.length - 1)) / Math.max(1, count - 1))])))
        : [];
    return {
        name: String(name ?? '').trim().slice(0, 120),
        polyline: encodePolyline(line).slice(0, POLYLINE_MAX),
        elevation,
        distanceM: Math.max(0, Math.round(Number(distanceM) || 0)),
        climbM: Number.isFinite(climbM) ? Math.round(/** @type {number} */ (climbM)) : null,
    };
}

/** @param {Uint8Array} bytes @param {string} fileName @returns {EventRoute} */
function routeFromFile(bytes, fileName) {
    const fit = /\.fit$/i.test(fileName) || (bytes.length > 12 && String.fromCharCode(...bytes.slice(8, 12)) === '.FIT');
    const course = fit ? localCourse.decode(bytes, fileName) : routeFile.parse(new TextDecoder().decode(bytes), fileName);
    const deg = fit ? (/** @type {number} */ v) => v * (180 / 2147483648) : (/** @type {number} */ v) => v;
    const track = course.points.filter((/** @type {any} */ p) => Number.isFinite(p.position_lat) && Number.isFinite(p.position_long))
        .map((/** @type {any} */ p) => ({lat: deg(p.position_lat), lon: deg(p.position_long), altitude: p.y}));
    // the climb as a group ride counts it (group-rides.js): on the simplified course
    const simple = course.pointsSimplified?.length ? course.pointsSimplified : course.points;
    let climb = 0;
    for(let i = 1; i < simple.length; i++) {
        const d = Number(simple[i].y) - Number(simple[i - 1].y);
        if(Number.isFinite(d) && d > 0) climb += d;
    }
    const route = routeForEvent(track, {name: course.meta.name, distanceM: course.meta.distance, climbM: Number.isFinite(climb) && climb > 0 ? climb : null});
    if(!route) throw new Error(`${fileName} has no route.`);
    return route;
}

/** Its line, with heights spread evenly along it. @param {EventRoute} route */
function eventRoutePoints(route) {
    const line = decodePolyline(route.polyline);
    const e = route.elevation ?? [];
    return line.map((p, i) => ({...p, altitude: e.length >= 2 ? e[Math.round((i * (e.length - 1)) / Math.max(1, line.length - 1))] : null}));
}

/**
 * A route as stored: checked field by field, or null.
 * @param {unknown} raw @returns {EventRoute | null}
 */
function readEventRoute(raw) {
    if(!raw || typeof raw !== 'object') return null;
    const r = /** @type {Record<string, unknown>} */ (raw);
    if(typeof r.polyline !== 'string' || r.polyline.length < 2 || r.polyline.length > POLYLINE_MAX) return null;
    const elevation = Array.isArray(r.elevation) ? r.elevation.filter(v => typeof v === 'number' && Number.isFinite(v)).slice(0, HEIGHTS).map(Math.round) : [];
    const n = (/** @type {unknown} */ v) => (typeof v === 'number' && Number.isFinite(v) && v >= 0 ? Math.round(v) : null);
    return {name: typeof r.name === 'string' ? r.name.slice(0, 120) : '', polyline: r.polyline, elevation, distanceM: n(r.distanceM) ?? 0, climbM: n(r.climbM)};
}

export { routeForEvent, routeFromFile, eventRoutePoints, readEventRoute };
