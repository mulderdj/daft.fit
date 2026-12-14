// @ts-check
//
// Phase 9c glue: the live ride feeds the rider's beacon (daft-backend
// live-beacon.js), the beacon stops when the ride does (off by default every
// ride), and the circles' beacons are followed while the app is in view. A
// member going live shows the Live Now banner and, for circles the rider asked
// for it, a system notification that names only the member and the circle.
// Pin and notify are local to this device, never sent to members.

import { xf } from './functions.js';
import { db } from './db.js';
import { t } from './i18n/index.js';
import { isRun } from './activity-kind.js';
import { LocalStorageItem } from './storage/local-storage.js';
import { thresholds } from './training/rider-thresholds.js';
import { liveBeacon, shareCircles, sharePosts } from './daft-backend/index.js';

// a fix older than this is not where the rider is now
const FIX_FRESH_MS = 10_000;

/** @typedef {{pinned?: boolean, notify?: boolean}} CirclePref */
const prefs = LocalStorageItem({
    key: 'circlePrefs',
    fallback: {},
    isValid: (/** @type {unknown} */ v) => !!v && typeof v === 'object' && !Array.isArray(v),
    parse: (/** @type {string} */ raw) => { try { return JSON.parse(raw); } catch { return {}; } },
    encode: (/** @type {unknown} */ v) => JSON.stringify(v),
});

/** @returns {Record<string, CirclePref>} */
const allPrefs = () => /** @type {Record<string, CirclePref>} */ (prefs.get() ?? {});

/** @param {string} id */
export const isPinned = (id) => allPrefs()[id]?.pinned === true;

/** Notify for this circle: as set, else on for pinned (close) circles only. @param {string} id */
export function notifiesFor(id) {
    const p = allPrefs()[id];
    return typeof p?.notify === 'boolean' ? p.notify : p?.pinned === true;
}

/** @param {string} id @param {CirclePref} change */
export function setCirclePref(id, change) {
    const all = allPrefs();
    prefs.set({...all, [id]: {...all[id], ...change}});
    if(change.notify === true || (change.pinned === true && notifiesFor(id))) askNotifyPermission();
    xf.dispatch('circles:changed', Date.now());
}

function askNotifyPermission() {
    const N = globalThis.Notification;
    if(N && N.permission === 'default') N.requestPermission().catch(() => {});
}

// ---------- sending ----------

// power zones by share of FTP (7, Coggan) and heart rate zones by share of threshold HR (5, as in analysis)
const POWER_ZONE_TOPS = [0.55, 0.75, 0.90, 1.05, 1.20, 1.50];
const HR_ZONE_TOPS = [0.81, 0.90, 0.94, 1.00];

/** Power zone 1–7, or null without power or FTP. @param {number} w @param {number} ftp */
export function powerZoneOf(w, ftp) {
    if(!(w > 0) || !(ftp > 0)) return null;
    const i = POWER_ZONE_TOPS.findIndex(top => w / ftp < top);
    return i === -1 ? 7 : i + 1;
}

/** Heart rate zone 1–5, or null without heart rate or threshold. @param {number} bpm @param {number | null | undefined} lthr */
export function hrZoneOf(bpm, lthr) {
    if(!(bpm > 0) || !(Number(lthr) > 0)) return null;
    const i = HR_ZONE_TOPS.findIndex(top => bpm / Number(lthr) < top);
    return i === -1 ? 5 : i + 1;
}

/** The workout step now and its targets, while a workout runs. */
export function stepNow() {
    const intervals = /** @type {any} */ (db.workout)?.intervals;
    if(String(db.workoutStatus) !== 'started' || !Array.isArray(intervals) || !intervals.length) return null;
    const pos = (/** @type {unknown} */ v) => (Number.isFinite(v) && Number(v) > 0 ? Number(v) : null);
    return {
        i: Math.min(intervals.length, db.intervalIndex + 1),
        n: intervals.length,
        left: Number.isFinite(db.lapTime) ? Math.max(0, Math.round(db.lapTime)) : null,
        target: {power: pos(db.powerTarget), speed: pos(db.speedTarget), cadence: pos(db.cadenceTarget), hr: null},
    };
}

/** @type {{lat: number, lon: number, at: number} | null} */
let fix = null;

function pushSample() {
    if(!liveBeacon.sending() || String(db.watchStatus) !== 'started') return;
    const f = fix && Date.now() - fix.at < FIX_FRESH_MS ? fix : null;
    const run = isRun(db.activityKind);
    const lthr = thresholds.effective()[run ? 'running' : 'cycling'];
    liveBeacon.push({
        t: Date.now(),
        lat: f?.lat ?? null,
        lon: f?.lon ?? null,
        speed: db.speed,
        power: db.power,
        hr: db.heartRate,
        cadence: db.cadence,
        dist: db.distance,
        elapsed: db.elapsed,
        sport: run ? 'running' : 'cycling',
        climb: db.ascent,
        powerZone: run ? null : powerZoneOf(db.power, db.ftp),
        hrZone: hrZoneOf(db.heartRate, lthr),
        step: stepNow(),
    });
}

xf.sub('gps:fix', (/** @type {{lat: number, lon: number}} */ f) => {
    if(Number.isFinite(f?.lat) && Number.isFinite(f?.lon)) fix = {lat: f.lat, lon: f.lon, at: Date.now()};
    pushSample();
});
xf.sub('db:elapsed', () => pushSample());
xf.sub('watch:stopped', () => { liveBeacon.stop(); fix = null; });

/**
 * Starts sharing this ride live with one circle; a message to show when it can't.
 * @param {string} circle
 * @returns {string | null}
 */
export function startLive(circle) {
    try {
        liveBeacon.start(circle);
        pushSample();
        return null;
    } catch(err) {
        return err instanceof Error ? err.message : String(err);
    }
}

export const stopLive = () => liveBeacon.stop();

/**
 * What the Play menu offers: the circles the rider can share with, whether a
 * beacon is on (and to which circle), and how many private areas they have.
 */
export function liveChoices() {
    /** @type {{id: string, name: string}[]} */
    let circles = [];
    try { circles = shareCircles.liveKeys().map(k => ({id: k.circle, name: shareCircles.get(k.circle)?.name ?? ''})); } catch { /* not started */ }
    let zones = 1;
    try { zones = sharePosts.getSettings().zones.length; } catch { /* no settings yet */ }
    const s = liveBeacon.sending();
    return {sending: s ? {...s, name: shareCircles.get(s.circle)?.name ?? ''} : null, circles, zones};
}

// the badge on Play and on the You pill follow this
xf.sub('live:changed', (/** @type {string} */ what) => { if(what === 'sending') xf.dispatch('live:state', liveChoices().sending); });
// the You pill's live badge asks to stop
xf.sub('ui:live-stop', () => stopLive());

// ---------- following ----------

/** @param {{circle: string, rider: string}} o */
function wentLive(o) {
    const circle = shareCircles.get(o.circle)?.name ?? '';
    const name = shareCircles.memberNames(o.circle, {all: true}).find((/** @type {{pubkey: string}} */ m) => m.pubkey === o.rider)?.name || t('beacon.someone');
    const text = t('beacon.banner', {name, circle});
    xf.dispatch('ui:toast', {text, actionLabel: t('beacon.open'), onAction: () => xf.dispatch('ui:page-set', 'training'), duration: 8000});
    const N = globalThis.Notification;
    if(N && N.permission === 'granted' && notifiesFor(o.circle) && document.visibilityState === 'hidden') {
        try { new N(text, {tag: `daft-live-${o.circle}`}); } catch { /* not allowed here (Android WebView) */ }
    }
}

function followWhileVisible() {
    if(document.visibilityState === 'visible') liveBeacon.follow({onWentLive: wentLive});
    else liveBeacon.unfollow();
}

/** Starts following the circles' beacons; called once the backend is up. */
export function startLiveFollow() {
    document.addEventListener('visibilitychange', followWhileVisible);
    followWhileVisible();
}
