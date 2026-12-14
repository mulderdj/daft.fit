// @ts-check
//
// What the next activity is: a ride or a run, indoors or out. Picked beside
// the Start button and fixed while the activity runs. Per rider, on this
// device; the first default follows the sports the rider uses the app for.
//
//   ride-indoor   on a trainer: targets in watts (ERG) or a gradient
//   ride-outdoor  with GPS
//   run-indoor    on a treadmill: targets in pace (belt speed) and incline
//   run-outdoor   with GPS or a foot pod
//
// A run's distance comes from measured speed (treadmill, foot pod or GPS),
// never from power. A run's workout gives its steps as shares of threshold
// pace, the way Zwift's run files do.
//

import { LocalStorageItem } from './storage/local-storage.js';
import { xf } from './functions.js';
import { sportsChoice } from './sports-choice.js';

/** @typedef {'ride-indoor' | 'ride-outdoor' | 'run-indoor' | 'run-outdoor'} ActivityKind */
const KINDS = /** @type {const} */ (['ride-indoor', 'ride-outdoor', 'run-indoor', 'run-outdoor']);

const isKind = (/** @type {unknown} */ v) => KINDS.includes(/** @type {any} */ (v));

const item = LocalStorageItem({key: 'activityKind', fallback: '', isValid: (/** @type {unknown} */ v) => v === '' || isKind(v)});

/** @returns {ActivityKind} */
function defaultKind() {
    return sportsChoice() === 'running' ? 'run-outdoor' : 'ride-indoor';
}

/** The kind the rider picked last, or the default. @returns {ActivityKind} */
function storedKind() {
    try { const v = item.get(); return isKind(v) ? v : defaultKind(); } catch { return defaultKind(); }
}

/** @param {unknown} kind */
const isRun = kind => typeof kind === 'string' && kind.startsWith('run-');

/** @param {unknown} kind */
const isIndoorKind = kind => typeof kind === 'string' && kind.endsWith('-indoor');

/**
 * The FIT sport and sub sport an activity of this kind is saved as.
 * A ride indoors keeps the file's own choice (virtual activity, no GPS).
 * @param {unknown} kind
 * @returns {{sport?: string, subSport?: string}}
 */
function fitSportOf(kind) {
    if(kind === 'run-indoor') return {sport: 'running', subSport: 'treadmill'};
    if(kind === 'run-outdoor') return {sport: 'running', subSport: 'road'};
    if(kind === 'ride-outdoor') return {sport: 'cycling', subSport: 'road'};
    return {};
}

/**
 * The kind to switch to when a workout is picked: a run file asks for a run on
 * the treadmill; a ride's file changes nothing (the rider may run to it by feel).
 * @param {any} workout @param {string} current
 * @returns {string}
 */
function kindForWorkout(workout, current) {
    const type = String(workout?.meta?.sportType ?? '').toLowerCase();
    return type === 'run' && !isRun(current) ? 'run-indoor' : current;
}

/** Ask for this kind; the store takes it unless an activity runs (db.js), and keeps it. @param {ActivityKind} kind */
function setActivityKind(kind) {
    if(!isKind(kind)) return;
    xf.dispatch('activityKind', kind);
}

/** Keep the kind taken, for the next visit. @param {unknown} kind */
function rememberKind(kind) {
    if(!isKind(kind)) return;
    try { item.set(kind); } catch {}
}

/**
 * Metres per second a share of threshold pace asks for. With no threshold pace
 * set, 5:00 per km stands in, as 200 W does for a missing FTP.
 * @param {number} share 1 = threshold pace
 * @param {number | null | undefined} thresholdPace seconds per km
 */
function speedForShare(share, thresholdPace) {
    const pace = Number.isFinite(thresholdPace) && /** @type {number} */ (thresholdPace) > 0 ? /** @type {number} */ (thresholdPace) : 300;
    return Number.isFinite(share) && share > 0 ? share * 1000 / pace : 0;
}

/**
 * A run's workout step as targets: a share (up to 5) is of threshold pace and
 * sets the belt speed; a slope is the incline; watts are running power, shown
 * to follow by feel and never sent to the treadmill.
 * @param {{power?: number, slope?: number, cadence?: number}} step
 * @param {number | null | undefined} thresholdPace seconds per km
 */
function runStepTargets(step, thresholdPace) {
    const power = Number(step?.power);
    const share = Number.isFinite(power) && power > 0 && power <= 5;
    return {
        speed: share ? speedForShare(power, thresholdPace) : 0,
        incline: Number.isFinite(step?.slope) ? Number(step.slope) : 0,
        power: Number.isFinite(power) && power > 5 ? power : 0,
        cadence: Number.isFinite(step?.cadence) ? Number(step.cadence) : 0,
    };
}

if(typeof window !== 'undefined') {
    window.addEventListener('riders:changed', () => xf.dispatch('activityKind', storedKind()));
    /** @type {string | null} */
    let current = null;
    xf.sub('db:activityKind', (/** @type {string} */ k) => { current = k; });
    xf.sub('db:workout', (/** @type {any} */ w) => {
        const now = current ?? storedKind();
        const next = kindForWorkout(w, now);
        if(next !== now) setActivityKind(/** @type {ActivityKind} */ (next));
    });
}

export { KINDS as ACTIVITY_KINDS, storedKind, setActivityKind, rememberKind, isRun, isIndoorKind, fitSportOf, kindForWorkout, speedForShare, runStepTargets, defaultKind };
