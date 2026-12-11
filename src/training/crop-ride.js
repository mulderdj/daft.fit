// @ts-check
//
// Cropping an activity: the part between two moments kept, the rest (a
// forgotten Stop, a warm-up that wasn't one) left out. The .fit is written
// again from its own records, laps and timer events inside that window, so
// everything that reads it (ride page, sharing, challenges, the phone) sees
// the cropped activity. Sport, sub-sport, FTP and workout carry over; the
// distance starts again at zero. Pure: bytes in, bytes out.

import { decodeFit } from '../fit/decoder.js';
import { localActivity } from '../fit/local-activity.js';
import { readRide } from './fit-records.js';

/** The shortest activity a crop may leave, in seconds. */
const CROP_MIN_S = 60;

/** @param {any} f */
const timeOf = (f) => (Number.isFinite(f?.timestamp) ? f.timestamp : null);

/**
 * The activity's records as {t (s from the first), distanceM}, for choosing
 * where to crop.
 * @param {DataView} view
 * @returns {{startMs: number, endMs: number, points: Array<{t: number, d: number | null, power: number | null, hr: number | null, speed: number | null}>}}
 */
function cropTimeline(view) {
    const records = decodeFit(view).filter((r) => r?.type === 'data' && r.name === 'record' && timeOf(r.fields) !== null).map((r) => r.fields);
    if(records.length < 2) return {startMs: 0, endMs: 0, points: []};
    const startMs = records[0].timestamp, endMs = records[records.length - 1].timestamp;
    const num = (/** @type {any} */ x) => (Number.isFinite(x) ? x : null);
    return {
        startMs, endMs,
        points: records.map((f) => ({
            t: Math.round((f.timestamp - startMs) / 1000),
            d: num(f.distance),
            power: num(f.power),
            hr: num(f.heart_rate),
            speed: num(f.enhanced_speed ?? f.speed),
        })),
    };
}

/**
 * The .fit with only what happened between fromMs and toMs.
 * @param {DataView} view the activity's .fit
 * @param {number} fromMs @param {number} toMs Unix ms, inside the activity
 * @returns {DataView}
 */
function cropFit(view, fromMs, toMs) {
    if(!(Number.isFinite(fromMs) && Number.isFinite(toMs)) || toMs - fromMs < CROP_MIN_S * 1000) {
        throw new Error(`An activity must keep at least ${CROP_MIN_S} seconds`);
    }
    const data = decodeFit(view).filter((r) => r?.type === 'data' && r.fields);
    /** @param {string} name */
    const of = (name) => data.filter((r) => r.name === name).map((r) => r.fields);
    const inside = (/** @type {any} */ f) => { const t = timeOf(f); return t !== null && t >= fromMs && t <= toMs; };

    const kept = of('record').filter(inside);
    if(kept.length < 2) throw new Error('Nothing was recorded in that part of the activity');
    const d0 = kept.find((f) => Number.isFinite(f.distance))?.distance ?? 0;
    /** @type {Array<Record<string, any>>} */
    const records = kept.map((f) => ({
        ...f,
        altitude: f.enhanced_altitude ?? f.altitude,
        speed: f.enhanced_speed ?? f.speed,
        ...(Number.isFinite(f.distance) ? {distance: Math.max(0, f.distance - d0)} : {}),
    }));
    const first = records[0].timestamp, last = records[records.length - 1].timestamp;

    // laps that overlap the window, clipped to it
    const laps = of('lap')
        .filter((l) => Number.isFinite(l.start_time) && Number.isFinite(l.timestamp) && l.timestamp > first && l.start_time < last)
        .map((l) => ({start_time: Math.max(l.start_time, first), timestamp: Math.min(l.timestamp, last)}));
    if(!laps.length) laps.push({start_time: first, timestamp: last});

    // the timer: started at the first kept record, its own pauses inside, stopped at the last
    const timer = of('event').filter((e) => (e.event === 'timer' || e.event === 0) && inside(e) && e.timestamp > first && e.timestamp < last);
    const events = [
        {timestamp: first, event: 'timer', event_type: 'start'},
        ...timer.map((e) => ({timestamp: e.timestamp, event: 'timer', event_type: e.event_type})),
        {timestamp: last, event: 'timer', event_type: 'stop_all'},
    ];

    const session = of('session')[0] ?? of('sport')[0] ?? {};
    const ride = readRide(view);
    return localActivity.encode({
        records, laps, events,
        ...(Number.isFinite(ride.ftp) && ride.ftp > 0 ? {ftp: ride.ftp} : {}),
        ...(ride.workout ? {workout: ride.workout} : {}),
        ...(typeof session.sport === 'string' ? {sport: session.sport} : {}),
        ...(typeof session.sub_sport === 'string' && session.sub_sport !== 'generic' ? {subSport: session.sub_sport} : {}),
    });
}

export { cropFit, cropTimeline, CROP_MIN_S };
