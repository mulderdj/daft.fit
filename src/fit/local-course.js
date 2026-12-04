// @ts-check
//
// A .fit course read for the indoor elevation simulation (src/course.js) and
// route previews: localCourse.decode(view, fileName) gives
//   meta              {name, author, category, description, distance}
//   points            one per course record: x (horizontal metres from the
//                     start), y (altitude), r (distance to the next point),
//                     slope (% to the next point), distance, position_lat/long
//   pointsSimplified  the profile thinned out (Douglas–Peucker, 0.5 m), with
//                     r and slope between its own points
//

import { decodeFit } from './decoder.js';
import { g } from '../views/graph.js';

/** @typedef {{x: number, y: number, r: number, slope: number, distance: number, position_lat?: number, position_long?: number}} CoursePoint */

const grade = (rise, horizontal) => (horizontal > 0 ? (rise / horizontal) * 100 : 0);

// the course's name: its course message, else the file's name, tidied
function courseName(messages, fileName) {
    const fromFile = messages.find(m => m.name === 'course')?.fields?.name;
    const raw = typeof fromFile === 'string' && fromFile.trim() ? fromFile : (fileName || 'Course');
    const tidy = String(raw).replace(/\.fit$/i, '').replace(/[_-]+/g, ' ').trim();
    return tidy || 'Course';
}

/** @param {Record<string, any>} f */
const altitudeOf = f => [f.altitude, f.enhanced_altitude].find(Number.isFinite);

/**
 * The profile along the course: altitudes filled forward (and backward for
 * the first ones), horizontal position from the distance along the road.
 * @param {Array<Record<string, any>>} records
 * @returns {CoursePoint[]}
 */
function profile(records) {
    const firstKnown = records.map(altitudeOf).find(a => a !== undefined) ?? 0;
    let lastAlt = firstKnown;
    const alts = records.map(f => (lastAlt = altitudeOf(f) ?? lastAlt));
    const out = [];
    let horizontal = 0;
    records.forEach((f, i) => {
        const here = {d: f.distance, alt: alts[i]};
        const next = i + 1 < records.length ? {d: records[i + 1].distance, alt: alts[i + 1]} : here;
        const along = next.d - here.d;              // along the road
        const rise = next.alt - here.alt;
        const across = along === 0 ? 0 : Math.sqrt(Math.abs(along * along - rise * rise)); // over the ground
        out.push({x: horizontal, y: here.alt, r: along, slope: grade(rise, across), distance: here.d,
                  position_lat: f.position_lat, position_long: f.position_long});
        horizontal += across;
    });
    return out;
}

/** @param {CoursePoint[]} points */
function thinned(points) {
    const kept = /** @type {CoursePoint[]} */ (g.simplify(points, 0.5, true));
    return kept.map((p, i) => {
        const q = kept[i + 1] ?? p;
        const dx = q.x - p.x, dy = q.y - p.y;
        return {...p, r: Math.hypot(dx, dy), slope: grade(dy, dx)};
    });
}

/**
 * A course from records along it ({distance, altitude, position_lat/long}).
 * @param {Array<Record<string, any>>} records
 * @param {string} name
 */
function build(records, name) {
    const points = profile(records);
    return {
        meta: {
            name,
            author: 'n/a',
            category: 'Course',
            description: '',
            distance: records.length ? records[records.length - 1].distance : 0,
        },
        points,
        pointsSimplified: thinned(points),
    };
}

/**
 * @param {ArrayBuffer | ArrayBufferView} view
 * @param {string} [fileName]
 */
function decode(view, fileName = '') {
    const messages = decodeFit(view);
    const records = messages.filter(m => m.name === 'record' && Number.isFinite(m.fields?.distance)).map(m => m.fields);
    return build(records, courseName(messages, fileName));
}

const EARTH_RADIUS_M = 6371008.8;

/** metres between two points in degrees */
function haversine(a, b) {
    const rad = Math.PI / 180;
    const dLat = (b.lat - a.lat) * rad, dLon = (b.lon - a.lon) * rad;
    const h = Math.sin(dLat / 2) ** 2 + Math.cos(a.lat * rad) * Math.cos(b.lat * rad) * Math.sin(dLon / 2) ** 2;
    return 2 * EARTH_RADIUS_M * Math.asin(Math.min(1, Math.sqrt(h)));
}

/**
 * A course from a track (a .gpx or .tcx route): points in degrees, altitude
 * in metres where known, distance along the route where the file has it
 * (else measured point to point).
 * @param {Array<{lat: number, lon: number, alt?: number, distance?: number}>} track
 * @param {string} name
 */
function fromTrack(track, name) {
    const pts = track.filter(p => Number.isFinite(p.lat) && Number.isFinite(p.lon));
    const ownDistance = pts.length > 1 && pts.every((p, i) => Number.isFinite(p.distance) && (i === 0 || p.distance >= pts[i - 1].distance));
    let along = 0;
    const records = pts.map((p, i) => {
        if(i > 0) along += haversine(pts[i - 1], p);
        return {
            distance: ownDistance ? p.distance - pts[0].distance : along,
            altitude: Number.isFinite(p.alt) ? p.alt : undefined,
            position_lat: p.lat,
            position_long: p.lon,
        };
    });
    return build(records, name);
}

const localCourse = Object.freeze({decode, fromTrack});

export { localCourse };
