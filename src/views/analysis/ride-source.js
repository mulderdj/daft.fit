//
// Where the ride page gets a ride from (replaceable in tests):
//   summary(id)       the ride's summary (calendar data), or null
//   ride(id)          {ride: readRide(...)} or {reason, message}
//                     (on a computer, also the rides copied from the
//                     rider's phone, with their files: phone-ride.js);
//                     {download: true} gets a Garmin or intervals.icu
//                     activity's missing file from there (then the answer
//                     says downloaded: true)
//   context(summary)  the rider's FTP, weight, W′, LTHR, the workout the
//                     ride followed, and every summary (for records)
//

import { db } from '../../db.js';
import { history } from '../../training/history.js';
import { shoeOf } from '../../training/shoes.js';
import { bikeOf } from '../../training/bikes.js';
import { readRide } from '../../training/fit-records.js';
import { thresholds } from '../../training/rider-thresholds.js';
import { session } from '../training-dashboard.js';
import { modelNow } from '../../training/rider-model-wiring.js';
import { mergeThresholds } from '../../training/load-sources.js';
import { rideWorkout } from '../../analysis/ride-workout.js';
import { connectors } from '../../connectors/index.js';
import { phoneRideFile, phoneRideSummary } from './phone-ride.js';

const rideSource = {
    async summary(id) {
        return (await history.summaries()).find(s => s.id === id)
            ?? await phoneRideSummary(id).catch(() => null);
    },
    async ride(id, {download = false} = {}) {
        let out = await history.rideFile(id);
        // not recorded here: perhaps a ride copied from the rider's phone
        if(!out.view) out = (await phoneRideFile(id).catch(() => null)) ?? out;
        let downloaded = false;
        if(!out.view && download) {
            const got = await connectors.ensureRideFile(id);
            if(got.stored) { out = await history.rideFile(id); downloaded = true; }
            else if(got.reason !== 'not-garmin') return {reason: got.reason, message: 'The file could not be had from Garmin or intervals.icu.'};
        }
        if(!out.view) return out;
        const ride = readRide(out.view);
        return ride.samples.length ? {ride, downloaded} : {reason: 'unreadable', message: 'The ride\'s file holds no samples.'};
    },
    // the ride's .fit file here (or the phone's copy), not read: a DataView, or null
    async file(id) {
        let out = await history.rideFile(id);
        if(!out.view) out = (await phoneRideFile(id).catch(() => null)) ?? out;
        return out.view ?? null;
    },
    // the intervals the rider chose for this ride (null: found automatically)
    async intervalChoice(id) {
        return history.rideIntervals(id);
    },
    canEditIntervals() { return true; },
    // cropping: only an activity whose file is on this device
    cropState: (id) => history.cropState(id),
    cropRide: (id, fromMs, toMs) => history.cropRide(id, fromMs, toMs),
    uncropRide: (id) => history.uncropRide(id),
    // the run's shoe: the shoes, the one it counts for and whether the rider chose it
    async shoes(id) {
        const [all, chosen, s] = await Promise.all([history.shoes(), history.chosenShoes(), history.summaries().then(l => l.find(x => x.id === id))]);
        const ids = s ? [s.id, ...(s.mergedIds ?? [])] : [id];
        const pick = ids.map(i => chosen.get(i)).find(Boolean) ?? null;
        return {shoes: all, chosen: pick, counts: s ? shoeOf(s, all, chosen)?.id ?? null : null};
    },
    async setRunShoe(id, shoeId) {
        await history.setRunShoe(id, shoeId);
    },
    // the ride's bike, as the run's shoe
    async bikes(id) {
        const [all, chosen, s] = await Promise.all([history.bikes(), history.chosenBikes(), history.summaries().then(l => l.find(x => x.id === id))]);
        const ids = s ? [s.id, ...(s.mergedIds ?? [])] : [id];
        const pick = ids.map(i => chosen.get(i)).find(Boolean) ?? null;
        return {bikes: all, chosen: pick, counts: s ? bikeOf(s, all, chosen)?.id ?? null : null};
    },
    async setRideBike(id, bikeId) {
        await history.setRideBike(id, bikeId);
    },
    // the rider's own notes on the ride, and what AI apps wrote on it
    async notes(id) {
        const s = (await history.summaries()).find(x => x.id === id);
        return {own: s?.notes ?? '', ai: s?.aiNotes ?? []};
    },
    async setNotes(id, text) {
        await history.setRideNotes(id, text);
    },
    async removeAiNote(id, noteId) {
        await history.removeAiNote(id, noteId);
    },
    async setIntervalChoice(id, choice) {
        await history.setRideIntervals(id, choice);
    },
    async context(summary) {
        const entries = await history.planEntries().catch(() => []);
        // the plan's workout when that's the one ridden, else the library's
        const ridden = rideWorkout(summary, entries, db.workouts ?? []);
        // W′bal with the CP and W′ in use now (the rider model's, or FTP and the typed W′)
        const model = await modelNow().catch(() => null);
        const eff = model?.effective ?? {cp: db.ftp, wprime: session.wprime, source: 'settings'};
        return {
            ftp: db.ftp, weight: db.weight, wprime: eff.wprime, cp: eff.source === 'model' ? eff.cp : null, wbalSource: eff.source,
            // a run's heart-rate zones from the running threshold
            lthr: (/run/.test(summary?.sport ?? '') ? thresholds.effective().running : thresholds.effective().cycling) ?? null,
            runningPace: thresholds.effective().runningPace ?? null,
            workout: ridden,
            summaries: await history.summaries(),
        };
    },
};

export { rideSource };
