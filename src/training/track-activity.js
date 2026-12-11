// @ts-check
//
// A recorded activity from a .gpx or .tcx file (a phone app's, a head unit's,
// Strava's export): its time-stamped points become the same 1 s samples a
// .fit gives (fit-records.js), with heart rate, cadence and power where the
// file has them (Garmin's TrackPointExtension, TCX's Watts). A route without
// times is not an activity (that is the workout library's, as a course).
//
//   activityFromTrack(text, fileName) -> {start, distance, sport?, samples} | null
//

import { samplesFromRecords } from './fit-records.js';

const num = (/** @type {unknown} */ v) => (v === null || v === undefined || String(v).trim() === '' ? NaN : Number(v));
/** child elements by local name, whatever the namespace */
const all = (/** @type {Element | Document} */ el, /** @type {string} */ name) => Array.from(el.getElementsByTagNameNS('*', name));
const one = (/** @type {Element | Document} */ el, /** @type {string} */ name) => all(el, name)[0] ?? null;
const text = (/** @type {Element | Document | null} */ el, /** @type {string} */ name) => (el ? one(el, name)?.textContent?.trim() ?? '' : '');
const R = 6371008.8;

/** @param {{lat: number, lon: number}} a @param {{lat: number, lon: number}} b */
function metres(a, b) {
    const r = Math.PI / 180;
    const dLat = (b.lat - a.lat) * r, dLon = (b.lon - a.lon) * r;
    const h = Math.sin(dLat / 2) ** 2 + Math.cos(a.lat * r) * Math.cos(b.lat * r) * Math.sin(dLon / 2) ** 2;
    return 2 * R * Math.asin(Math.min(1, Math.sqrt(h)));
}

/** The sport a file names, as the app says it. @param {string} raw */
function sportOf(raw) {
    const s = String(raw ?? '').toLowerCase();
    if(/run|jog|walk|hik/.test(s) || s === '9') return 'run';
    if(/bik|cycl|rid/.test(s) || s === '1') return 'cycling';
    return null;
}

/** A point's value from its extensions (hr, cad, power…), by any of these names. @param {Element} p @param {string[]} names */
function ext(p, names) {
    for(const n of names) {
        const v = num(text(p, n));
        if(Number.isFinite(v)) return v;
    }
    return NaN;
}

/**
 * @param {string} source the file's text
 * @param {string} [fileName]
 * @returns {{start: number, distance: number | null, sport?: string, samples: Array<{power: number, heartRate: number, cadence: number, speed: number | null, distance: number | null}>} | null}
 */
function activityFromTrack(source, fileName = '') {
    const doc = new DOMParser().parseFromString(String(source), 'application/xml');
    if(doc.getElementsByTagName('parsererror').length) return null;
    const tcx = /\.tcx$/i.test(fileName) || !!one(doc, 'TrainingCenterDatabase');
    const points = tcx ? all(doc, 'Trackpoint') : (all(doc, 'trkpt').length ? all(doc, 'trkpt') : []);
    /** @type {Array<Record<string, any>>} */
    const records = [];
    let prev = null, along = 0;
    for(const p of points) {
        const ms = Date.parse(text(p, tcx ? 'Time' : 'time'));
        if(!Number.isFinite(ms)) continue;
        const lat = tcx ? num(text(p, 'LatitudeDegrees')) : num(p.getAttribute('lat'));
        const lon = tcx ? num(text(p, 'LongitudeDegrees')) : num(p.getAttribute('lon'));
        const here = Number.isFinite(lat) && Number.isFinite(lon) ? {lat, lon} : null;
        const given = tcx ? num(text(p, 'DistanceMeters')) : NaN;
        if(here && prev?.here) along += metres(prev.here, here);
        const distance = Number.isFinite(given) ? given : here ? along : NaN;
        const speedGiven = ext(p, ['Speed', 'speed']);
        const dt = prev ? (ms - prev.ms) / 1000 : 0;
        const speed = Number.isFinite(speedGiven) ? speedGiven
            : prev && dt > 0 && Number.isFinite(distance) && Number.isFinite(prev.distance) ? Math.max(0, (distance - prev.distance) / dt) : NaN;
        const hr = tcx ? num(text(one(p, 'HeartRateBpm'), 'Value')) : ext(p, ['hr', 'heartrate', 'HeartRate']);
        const cad = ext(p, tcx ? ['Cadence', 'RunCadence'] : ['cad', 'cadence', 'Cadence']);
        const power = ext(p, tcx ? ['Watts'] : ['power', 'PowerInWatts', 'Watts']);
        const alt = num(text(p, tcx ? 'AltitudeMeters' : 'ele'));
        /** @type {Record<string, any>} */
        const r = {timestamp: ms};
        if(here) { r.position_lat = lat; r.position_long = lon; }
        if(Number.isFinite(distance)) r.distance = distance;
        if(Number.isFinite(speed)) r.speed = speed;
        if(Number.isFinite(hr)) r.heart_rate = hr;
        if(Number.isFinite(cad)) r.cadence = cad;
        if(Number.isFinite(power)) r.power = power;
        if(Number.isFinite(alt)) r.altitude = alt;
        records.push(r);
        prev = {ms, here, distance};
    }
    if(records.length < 2) return null;
    const out = samplesFromRecords(records, [], []);
    if(!out.samples.length || !Number.isFinite(out.start)) return null;
    // a pause (no point for a while): left out, as a .fit's
    const paused = new Uint8Array(out.samples.length);
    for(const p of out.pauses) for(let t = Math.max(0, p.start); t < Math.min(out.samples.length, p.end); t++) paused[t] = 1;
    const samples = [];
    let lastDistance = null;
    for(let t = 0; t < out.samples.length; t++) {
        if(paused[t]) continue;
        const s = out.samples[t];
        if(s.distance !== null) lastDistance = s.distance;
        samples.push({power: s.power ?? 0, heartRate: s.heartRate ?? 0, cadence: s.cadence ?? 0, speed: s.speed, distance: s.distance});
    }
    const sport = sportOf(tcx ? (one(doc, 'Activity')?.getAttribute('Sport') ?? '') : text(one(doc, 'trk'), 'type'));
    return {start: /** @type {number} */ (out.start), distance: lastDistance, ...(sport ? {sport} : {}), samples};
}

export { activityFromTrack };
