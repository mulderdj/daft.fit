//
// Connects the Training history to the running app: each saved ride gets a
// summary from the live session; everything stays on this device.
//

import { xf } from '../functions.js';
import { db } from '../db.js';
import { riders } from '../riders.js';
import { session } from '../views/training-dashboard.js';
import { history } from './history.js';
import { today } from './dates.js';
import { todayChecker } from './today.js';
import { models } from '../models/models.js';
import { zwo } from '../workouts/zwo.js';
import { thresholds, thresholdHistory, thresholdsOn } from './rider-thresholds.js';
import { connectors } from '../connectors/index.js';

history.connect({
    thresholds: () => thresholds.effective(), // the rider's own, else Garmin's (from before)
    thresholdsOn: day => thresholdsOn(day, db.ftp), // those of a day (threshold-history.js)
    // workouts planned on intervals.icu (from before) are kept as .zwo
    parseWorkout: text => models.workout.parse(text),
    toZwo: workout => zwo.write(zwo.fromInterval(workout)),
});

connectors.connect({
    // on a day: the FTP the rider had then
    profile: day => ({ftp: day ? thresholdsOn(day, db.ftp).ftp : db.ftp, weight: db.weight}),
    parseWorkout: text => models.workout.parse(text),
    toZwo: workout => zwo.write(zwo.fromInterval(workout)),
});

// the rider changed their threshold heart rate: loads change
xf.sub('training:thresholds', (v) => {
    thresholdHistory.record({cycling: v?.cycling, running: v?.running, runningPace: v?.runningPace});
    xf.dispatch('training:changed', Date.now());
});
// and their FTP: kept with the day (nothing when it is the same)
xf.sub('db:ftp', (ftp) => { thresholdHistory.record({ftp}); });
// the thresholds of some days changed: the activities from outside read again, the loads follow
xf.sub('training:threshold-history', () => {
    xf.dispatch('training:changed', Date.now());
    connectors.recalcFiles().catch(e => console.warn(':training :recalc', e));
});

// the history of the rider's thresholds, once: from the rides recorded here and today's values
async function seedThresholdHistory() {
    if(thresholdHistory.seeded()) return;
    const rides = await history.ownRides();
    const own = thresholds.own();
    thresholdHistory.seed(rides, {ftp: db.ftp, cycling: own.cycling, running: own.running, runningPace: own.runningPace});
}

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
    // the bike picked in the Ride header, once: else the ride counts for the indoor default
    const bike = history.nextRideBike();
    history.setNextRideBike(null);
    history.recordRide(meta, samples)
        .then(() => (bike ? history.setRideBike(meta.id, bike) : undefined))
        .catch(e => console.warn(':training :record', e));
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
    seedThresholdHistory().catch(e => console.warn(':training :thresholds', e));
    checkToday();
    setInterval(checkToday, 60 * 1000);
    xf.sub('training:changed', checkToday);
    connectors.start().catch(e => console.warn(':connectors :start', e));
});
