//
// Connects the Training history to the running app: each saved ride gets a
// summary from the live session, and the plan syncs through the rider's
// account.
//

import { xf } from '../functions.js';
import { db } from '../db.js';
import { riders } from '../riders.js';
import { api } from '../account/api.js';
import { legacyServer } from '../account/legacy-server.js';
import { session } from '../views/training-dashboard.js';
import { history } from './history.js';
import { today } from './dates.js';
import { todayChecker } from './today.js';
import { models } from '../models/models.js';
import { zwo } from '../workouts/zwo.js';
import { thresholds } from './rider-thresholds.js';

history.connect({
    api,
    linked: () => legacyServer.enabled() && !!riders.current()?.account?.token,
    planSince: cursor('training:planSince'),
    externalSince: cursor('training:externalSince'),
    wellnessSince: cursor('training:wellnessSince'),
    thresholds: () => thresholds.effective(), // the rider's own, else Garmin's
    // workouts planned on intervals.icu arrive as .zwo, Auuki's go out as .zwo
    parseWorkout: text => models.workout.parse(text),
    toZwo: workout => zwo.write(zwo.fromInterval(workout)),
});

function cursor(name) {
    return {
        get: () => { try { return Number(localStorage.getItem(riders.key(name)) ?? 0) || 0; } catch(e) { return 0; } },
        set: (v) => { try { localStorage.setItem(riders.key(name), String(v)); } catch(e) {} },
    };
}

// intervals.icu and Garmin: ask the account server to sync when the app
// opens, and fetch what it found once it has had time to run
async function pullOutside() {
    await history.syncPlan().catch(() => {});
    await history.pullExternal().catch(e => console.warn(':training :outside', e));
    await refreshGarminThresholds();
}

// Garmin's threshold heart rates, from the account's Garmin connection
async function refreshGarminThresholds() {
    if(!riders.current()?.account?.token) return;
    try {
        const g = (await api.get('/me/connections'))?.garmin;
        if(g?.thresholds) { thresholds.setGarmin(g.thresholds); xf.dispatch('training:changed', Date.now()); }
    } catch(e) { /* offline or an older server */ }
}

xf.sub('activity:restore', async () => {
    const intervals = await history.requestIntervalsSync();
    const garmin = await history.requestGarminSync();
    refreshGarminThresholds();
    if(!intervals && !garmin) return;
    setTimeout(pullOutside, 30 * 1000);
    setTimeout(pullOutside, 3 * 60 * 1000);
});

// the rider changed their threshold heart rate: loads change
xf.sub('training:thresholds', () => xf.dispatch('training:changed', Date.now()));

// 'activity:add' fires as the ride is saved; the session still holds the
// ride's samples at that moment (it is reset right after), so copy them now
xf.sub('activity:add', (saved) => {
    const n = session.count;
    if(!saved?.id || n === 0) return;
    const samples = new Array(n);
    for(let i = 0; i < n; i++) {
        samples[i] = {power: session.power[i], heartRate: session.hr[i], cadence: session.cadence[i]};
    }
    // a planned workout chosen with "Ride this workout" counts for that entry
    const chosen = readChosen();
    const meta = {
        id: saved.id,
        start: (saved.timestamp ?? Date.now()) - n * 1000,
        name: saved.name,
        workoutId: db.workout?.id ?? null,
        planEntryId: chosen && chosen.workoutId === (db.workout?.id ?? null) ? chosen.id : null,
        ftp: db.ftp,
        weight: db.weight,
        distance: Number.isFinite(db.distance) ? db.distance : null,
    };
    history.recordRide(meta, samples).catch(e => console.warn(':training :record', e));
});

// today's planned workout: selected on start and when the day changes,
// never over a workout the rider picked by hand today or during a ride
const handPickedKey = () => riders.key('training:handPicked');
const chosenKey = () => riders.key('training:chosenEntry');

function readChosen() {
    try { return JSON.parse(localStorage.getItem(chosenKey()) ?? 'null'); } catch(e) { return null; }
}

// "Ride this workout" from the day dialog: load it on the Ride page; it
// counts as picked by hand, so today's auto-select leaves it alone
xf.sub('training:ride-entry', (entry) => {
    if(!entry?.workout) return;
    try {
        localStorage.setItem(chosenKey(), JSON.stringify({id: entry.id, workoutId: entry.workout.id ?? null}));
        localStorage.setItem(handPickedKey(), today());
    } catch(e) {}
    xf.dispatch('workout', entry.workout);
    xf.dispatch('ui:page-set', 'home');
});

xf.sub('ui:workout:select', () => {
    try { localStorage.setItem(handPickedKey(), today()); } catch(e) {}
});

const checker = todayChecker({
    getToday: today,
    getWatchStatus: () => db.watchStatus,
    getHandPicked: () => { try { return localStorage.getItem(handPickedKey()); } catch(e) { return null; } },
    select: workout => xf.dispatch('workout', workout),
});

function checkToday() {
    checker.check().catch(e => console.warn(':training :today', e));
}

// the rider's database is open once their activities are restored
xf.sub('activity:restore', () => {
    checkToday();
    setInterval(checkToday, 60 * 1000);
    // a plan made on another device arrives with the first sync
    xf.sub('training:changed', checkToday);
});
