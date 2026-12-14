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

/** @type {{lat: number, lon: number, at: number} | null} */
let fix = null;

function pushSample() {
    if(!liveBeacon.sending() || String(db.watchStatus) !== 'started') return;
    const f = fix && Date.now() - fix.at < FIX_FRESH_MS ? fix : null;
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
        sport: isRun(db.activityKind) ? 'running' : 'cycling',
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
