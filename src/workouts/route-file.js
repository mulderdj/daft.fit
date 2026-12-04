// @ts-check
//
// Routes from .gpx and .tcx files, as courses to ride (src/course.js): the
// track (or route) points with their elevation, and the distance along it
// where a .tcx gives one. Same shape as a .fit course (src/fit/local-course.js).
//

import { localCourse } from '../fit/local-course.js';

const num = v => (v === null || v === undefined || String(v).trim() === '' ? NaN : Number(v));

/** child elements by local name, whatever the namespace */
const all = (el, name) => Array.from(el.getElementsByTagNameNS('*', name));
const one = (el, name) => all(el, name)[0] ?? null;
const text = (el, name) => one(el, name)?.textContent?.trim() ?? '';

function tidyName(name, fileName) {
    const raw = name || String(fileName).replace(/\.(gpx|tcx)$/i, '') || 'Route';
    return raw.replace(/[_-]+/g, ' ').trim() || 'Route';
}

function readGpx(doc) {
    let pts = all(doc, 'trkpt');
    if(pts.length < 2) pts = all(doc, 'rtept');
    const track = pts.map(p => ({lat: num(p.getAttribute('lat')), lon: num(p.getAttribute('lon')), alt: num(text(p, 'ele'))}));
    const name = text(one(doc, 'metadata') ?? doc, 'name') || text(one(doc, 'trk') ?? one(doc, 'rte') ?? doc, 'name');
    return {track, name};
}

function readTcx(doc) {
    const track = all(doc, 'Trackpoint').map(p => ({
        lat: num(text(p, 'LatitudeDegrees')),
        lon: num(text(p, 'LongitudeDegrees')),
        alt: num(text(p, 'AltitudeMeters')),
        distance: num(text(p, 'DistanceMeters')),
    }));
    const course = one(doc, 'Course');
    const name = course ? text(course, 'Name') : '';
    return {track, name};
}

/** @param {string} source */
function isRoute(source, fileName = '') {
    return /\.(gpx|tcx)$/i.test(fileName) || /<gpx[\s>]|<TrainingCenterDatabase[\s>]/.test(String(source).slice(0, 2000));
}

/**
 * @param {string} source the file's text
 * @param {string} [fileName]
 */
function parse(source, fileName = '') {
    const doc = new DOMParser().parseFromString(String(source), 'application/xml');
    if(doc.getElementsByTagName('parsererror').length) throw new Error(`${fileName || 'This file'} is not a readable route.`);
    const root = doc.documentElement?.localName;
    const {track, name} = root === 'TrainingCenterDatabase' ? readTcx(doc) : readGpx(doc);
    const located = track.filter(p => Number.isFinite(p.lat) && Number.isFinite(p.lon));
    if(located.length < 2) throw new Error(`${fileName || 'This file'} has no route: no track points with a position.`);
    const course = localCourse.fromTrack(located, tidyName(name, fileName));
    if(!(course.meta.distance > 0)) throw new Error(`${fileName || 'This file'} has no route: its points don't go anywhere.`);
    return course;
}

const routeFile = Object.freeze({parse, isRoute});

export { routeFile };
