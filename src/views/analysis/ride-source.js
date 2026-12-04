//
// Where the ride page gets a ride from (replaceable in tests):
//   summary(id)       the ride's summary (calendar data), or null
//   ride(id, athleteId?)  {ride: readRide(...)} or {reason, message}
//   context(summary)  the rider's FTP, weight, W′, LTHR, the workout the
//                     ride followed, and every summary (for records)
//

import { db } from '../../db.js';
import { history } from '../../training/history.js';
import { readRide } from '../../training/fit-records.js';
import { thresholds } from '../../training/rider-thresholds.js';
import { session } from '../training-dashboard.js';
import { modelNow } from '../../training/rider-model-wiring.js';
import { coachView } from '../../coach/viewing.js';
import { currentModel } from '../../training/rider-model.js';
import { countable } from '../../training/merge.js';
import { mergeThresholds } from '../../training/load-sources.js';
import { today } from '../../training/dates.js';
import { rideWorkout } from '../../analysis/ride-workout.js';

// a shared athlete's ride (sharing), read from the account server
const athleteSource = {
    async summary(src, id) {
        return (await src.summaries()).find(s => s.id === id) ?? null;
    },
    async context(src, summary) {
        const [p, entries, all] = await Promise.all([src.profile(), src.planEntries().catch(() => []), src.summaries()]);
        const planned = rideWorkout(summary, entries);
        const model = currentModel({summaries: countable(all), today: today(), ftp: p.ftp, typedWprime: p.wprime,
                                    settings: {mode: 'ask', use: null, table: 'men'}});
        const eff = model.effective;
        const th = mergeThresholds(p.hrThresholds, null);
        return {
            ftp: p.ftp, weight: p.weight, wprime: eff.wprime, cp: eff.source === 'model' ? eff.cp : null, wbalSource: eff.source,
            lthr: (/run/.test(summary?.sport ?? '') ? th.running : th.cycling) ?? null,
            runningPace: th.runningPace ?? null,
            workout: planned,
            summaries: all,
        };
    },
};

const rideSource = {
    async summary(id) {
        const src = coachView.source();
        if(src) return athleteSource.summary(src, id);
        return (await history.summaries()).find(s => s.id === id) ?? null;
    },
    // athleteId: a ride of one athlete in a coach's team feed
    async ride(id, athleteId = null) {
        const src = (athleteId && coachView.team()?.find(a => a.athlete.id === athleteId)?.source) || coachView.source();
        const out = src ? await src.rideFile(id) : await history.rideFile(id);
        if(!out.view) return out;
        const ride = readRide(out.view);
        return ride.samples.length ? {ride} : {reason: 'unreadable', message: 'The ride\'s file holds no samples.'};
    },
    // the intervals the rider chose for this ride (null: found automatically);
    // a coach looking at an athlete's sees the automatic ones and can't change them
    async intervalChoice(id) {
        if(coachView.source()) return null;
        return history.rideIntervals(id);
    },
    canEditIntervals() { return !coachView.source(); },
    async setIntervalChoice(id, choice) {
        if(coachView.source()) return;
        await history.setRideIntervals(id, choice);
    },
    async context(summary) {
        const src = coachView.source();
        if(src) return athleteSource.context(src, summary);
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
