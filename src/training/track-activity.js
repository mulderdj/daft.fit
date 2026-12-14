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
import { smoothTrack2DKF, smoothScalarRTS } from '../analysis/gps-kalman.js';

const num = (/** @type {unknown} */ v) => (v === null || v === undefined || String(v).trim() === '' ? NaN : Number(v));
/** child elements by local name, whatever the namespace */
const all = (/** @type {Element | Document} */ el, /** @type {string} */ name) => Array.from(el.getElementsByTagNameNS('*', name));
const one = (/** @type {Element | Document} */ el, /** @type {string} */ name) => all(el, name)[0] ?? null;
const text = (/** @type {Element | Document | null} */ el, /** @type {string} */ name) => (el ? one(el, name)?.textContent?.trim() ?? '' : '');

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

    const parsed = [];
    for(const p of points) {
        const ms = Date.parse(text(p, tcx ? 'Time' : 'time'));
        if(!Number.isFinite(ms)) continue;
        const lat = tcx ? num(text(p, 'LatitudeDegrees')) : num(p.getAttribute('lat'));
        const lon = tcx ? num(text(p, 'LongitudeDegrees')) : num(p.getAttribute('lon'));
        const here = Number.isFinite(lat) && Number.isFinite(lon) ? {lat, lon} : null;
        const givenDistance = tcx ? num(text(p, 'DistanceMeters')) : NaN;
        const speedGiven = ext(p, ['Speed', 'speed']);
        const hr = tcx ? num(text(one(p, 'HeartRateBpm'), 'Value')) : ext(p, ['hr', 'heartrate', 'HeartRate']);
        const cad = ext(p, tcx ? ['Cadence', 'RunCadence'] : ['cad', 'cadence', 'Cadence']);
        const power = ext(p, tcx ? ['Watts'] : ['power', 'PowerInWatts', 'Watts']);
        const alt = num(text(p, tcx ? 'AltitudeMeters' : 'ele'));
        parsed.push({ms, here, givenDistance, speedGiven, hr, cad, power, alt});
    }
    if(parsed.length < 2) return null;

    /** @type {Array<{lat: number, lon: number, speed: number, distance: number}|null>} */
    const kfTrack = new Array(parsed.length).fill(null);
    /** @type {number[]} */
    const coordIndices = [];
    /** @type {Array<{tMs: number, lat: number, lon: number}>} */
    const coordPoints = [];
    for(let i = 0; i < parsed.length; i++) {
        const here = parsed[i].here;
        if(here) {
            coordIndices.push(i);
            coordPoints.push({tMs: parsed[i].ms, lat: here.lat, lon: here.lon});
        }
    }
    if(coordPoints.length >= 2) {
        const smoothedCoords = smoothTrack2DKF(coordPoints);
        for(let j = 0; j < coordIndices.length; j++) {
            kfTrack[coordIndices[j]] = smoothedCoords[j];
        }
    }

    const dts = [];
    for(let i = 1; i < parsed.length; i++) {
        const dt = (parsed[i].ms - parsed[i - 1].ms) / 1000;
        if(dt > 0 && dt <= 30) dts.push(dt);
    }
    dts.sort((a, b) => a - b);
    const medDt = dts.length ? Math.max(0.5, Math.min(10, dts[dts.length >> 1])) : 1;
    const rawAlts = parsed.map(p => (Number.isFinite(p.alt) ? p.alt : null));
    const smoothAlts = rawAlts.filter(a => a !== null).length >= 3
        ? smoothScalarRTS(rawAlts, {
            dt: medDt,
            paused: i => i > 0 && (parsed[i].ms - parsed[i - 1].ms) / 1000 > 30,
            hampel: true,
            hampelHalf: 4,
            hampelMinDelta: 8,
            hampelSigma: 3.0,
            processNoise: 0.04,
            measNoise: 1.2,
            minValue: -500,
            maxValue: 9000,
        })
        : rawAlts;

    /** @type {Array<Record<string, any>>} */
    const records = [];
    let prev = null;
    for(let i = 0; i < parsed.length; i++) {
        const p = parsed[i];
        const kf = kfTrack[i];
        const distance = Number.isFinite(p.givenDistance) ? p.givenDistance : kf ? kf.distance : NaN;
        const dt = prev ? (p.ms - prev.ms) / 1000 : 0;
        const speed = Number.isFinite(p.speedGiven) ? p.speedGiven
            : kf ? kf.speed
                : prev && dt > 0 && Number.isFinite(distance) && Number.isFinite(prev.distance)
                    ? Math.max(0, (distance - prev.distance) / dt)
                    : NaN;
        const alt = smoothAlts[i];
        /** @type {Record<string, any>} */
        const r = {timestamp: p.ms};
        if(p.here) {
            r.position_lat = kf ? kf.lat : p.here.lat;
            r.position_long = kf ? kf.lon : p.here.lon;
        }
        if(Number.isFinite(distance)) r.distance = distance;
        if(Number.isFinite(speed)) r.speed = speed;
        if(Number.isFinite(p.hr)) r.heart_rate = p.hr;
        if(Number.isFinite(p.cad)) r.cadence = p.cad;
        if(Number.isFinite(p.power)) r.power = p.power;
        if(typeof alt === 'number' && Number.isFinite(alt)) r.altitude = alt;
        records.push(r);
        prev = {ms: p.ms, distance};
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
