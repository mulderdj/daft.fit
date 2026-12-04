// @ts-check
//
// The training plan: planned TSS of a workout, the status of a plan entry,
// matching a saved ride to the plan, and whether to pick today's workout.
//
// PlanEntry = {id, day, workout, rideId, updatedAt, deleted, origin, zwo, name}
// origin 'intervals': planned on intervals.icu; its workout is read from
// `zwo` and is null when that can't be read (shown by `name`, not ridable).
// The entry keeps its own copy of the workout, so removing a workout from
// the library doesn't break the plan.
//

import { isGoalEvent } from './season.js';

const SLOPE_ONLY_POWER = 0.65; // relative power assumed for steps without a power target

const WATTS_FROM = 10; // like models.ftp.toAbsolute: 10 and up is watts, below is relative to FTP

function workoutSteps(workout) {
    const out = [];
    for(const iv of workout?.intervals ?? []) {
        if(Array.isArray(iv?.steps) && iv.steps.length > 0) {
            const fallbackDur = Number.isFinite(iv.duration) && iv.duration > 0 ? iv.duration / iv.steps.length : 0;
            for(const s of iv.steps) {
                const duration = Number.isFinite(s?.duration) && s.duration > 0 ? s.duration : fallbackDur;
                const power = Number.isFinite(s?.power) ? s.power : (Number.isFinite(iv?.power) ? iv.power : undefined);
                if(duration > 0) out.push({duration, power});
            }
        } else if(Number.isFinite(iv?.duration) && iv.duration > 0) {
            out.push({duration: iv.duration, power: Number.isFinite(iv?.power) ? iv.power : undefined});
        }
    }
    return out;
}

// TSS = Σ duration × IF² / 3600 × 100. Most workouts store power relative
// to FTP; .erg files without an FTP header store watts, which need the FTP.
function plannedTss(workout, ftp = 250) {
    let tss = 0;
    for(const s of workoutSteps(workout)) {
        let p = Number.isFinite(s.power) ? s.power : SLOPE_ONLY_POWER;
        if(p >= WATTS_FROM) p = ftp > 0 ? p / ftp : 0;
        tss += s.duration * p * p / 36;
    }
    return tss;
}

function planStatus(entry, today) {
    if(entry.rideId) return 'done';
    return entry.day < today ? 'missed' : 'planned';
}

function matchRide(summary, entries) {
    const open = entries.filter(e => !e.deleted && !isGoalEvent(e) && !e.rideId && e.day === summary.day);
    const same = open.find(e => e.workout?.id && e.workout.id === summary.workoutId);
    return (same ?? open[0])?.id ?? null;
}

function autoSelectWorkout({entries, today, watchStatus, handPickedDay}) {
    if(watchStatus === 'started' || watchStatus === 'paused') return null;
    if(handPickedDay === today) return null;
    const entry = entries.find(e => !e.deleted && !isGoalEvent(e) && e.day === today && e.workout && planStatus(e, today) === 'planned');
    return entry?.workout ?? null;
}

export { workoutSteps, plannedTss, planStatus, matchRide, autoSelectWorkout, isGoalEvent, SLOPE_ONLY_POWER };
