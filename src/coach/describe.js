//
// A workout as an AI app describes it (steps in seconds and % of FTP), checked
// field by field and turned into the app's own {meta, intervals}.
//

import { CoachError } from './error.js';

const RAMP_STEP_S = 10;                    // ramps are 10 s steps, as the app reads them from .zwo
const MAX_STEPS = 1000;                    // after repeats
const r2 = x => Math.round(x * 100) / 100;
// eslint-disable-next-line no-control-regex
const plain = s => s.replace(/[\u0000-\u0008\u000b\u000c\u000e-\u001f]/g, '');    // .zwo (XML) can't hold these
const isObject = v => typeof v === 'object' && v !== null && !Array.isArray(v);

function number(x, min, max, name, where) {
    if(typeof x !== 'number' || !Number.isFinite(x) || x < min || x > max) throw new CoachError(`${where}: ${name} must be a number from ${min} to ${max}.`);
    return x;
}

function interval(s, where) {
    if(!isObject(s)) throw new CoachError(`${where}: a step is {duration_s, power_pct} or similar.`);
    const duration = Math.round(number(s.duration_s, 1, 21600, 'duration_s', where));
    const cadence = s.cadence_rpm === undefined ? {} : {cadence: Math.round(number(s.cadence_rpm, 30, 150, 'cadence_rpm', where))};
    const kinds = [s.free_ride === true, s.power_pct !== undefined, s.power_pct_from !== undefined || s.power_pct_to !== undefined].filter(Boolean).length;
    if(kinds !== 1) throw new CoachError(`${where}: give one of power_pct, power_pct_from with power_pct_to, or free_ride.`);
    if(s.free_ride === true) return {duration, steps: [{duration, slope: 0, power: 0, ...cadence}]};
    if(s.power_pct !== undefined) return {duration, steps: [{duration, power: r2(number(s.power_pct, 0, 300, 'power_pct', where) / 100), ...cadence}]};
    const from = number(s.power_pct_from, 0, 300, 'power_pct_from', where) / 100, to = number(s.power_pct_to, 0, 300, 'power_pct_to', where) / 100;
    const n = Math.max(2, Math.floor(duration / RAMP_STEP_S));
    if(duration < 2 * RAMP_STEP_S) throw new CoachError(`${where}: a ramp takes at least ${2 * RAMP_STEP_S} s.`);
    return {duration, steps: Array.from({length: n}, (_, i) => ({
        duration: i === n - 1 ? duration - (n - 1) * RAMP_STEP_S : RAMP_STEP_S,
        power: r2(from + (to - from) * i / (n - 1)), ...cadence,
    }))};
}

/** @returns {{meta: object, intervals: object[]}} without an id */
function buildWorkout(w) {
    if(!isObject(w)) throw new CoachError('workout must be {name, steps}.');
    const name = typeof w.name === 'string' ? plain(w.name).replace(/\s+/g, ' ').trim().slice(0, 80) : '';
    if(!name) throw new CoachError('The workout needs a name.');
    if(!Array.isArray(w.steps) || !w.steps.length || w.steps.length > 100) throw new CoachError(`"${name}" needs 1 to 100 steps.`);
    const intervals = [];
    const push = iv => {
        if(intervals.length >= MAX_STEPS) throw new CoachError(`"${name}" has more than ${MAX_STEPS} steps.`);
        intervals.push(iv);
    };
    w.steps.forEach((b, i) => {
        const where = `"${name}", step ${i + 1}`;
        if(!Array.isArray(b?.steps)) { push(interval(b, where)); return; }
        const repeat = number(b.repeat, 2, 50, 'repeat', where);
        if(!Number.isInteger(repeat) || !b.steps.length || b.steps.length > 20) throw new CoachError(`${where}: a block repeats 1 to 20 steps a whole number of times.`);
        for(let k = 0; k < repeat; k++) for(const s of b.steps) push(interval(s, where));
    });
    return {
        meta: {
            name, author: 'AI', category: 'AI', sportType: 'bike',
            description: typeof w.description === 'string' ? plain(w.description).trim().slice(0, 500) : '',
            duration: intervals.reduce((a, iv) => a + iv.duration, 0),
        },
        intervals,
    };
}

/** a workout from the library (workout_id) or a described one (workout); without an id */
function resolveWorkout(spec, library) {
    if((spec?.workout_id === undefined) === (spec?.workout === undefined)) throw new CoachError('Give either a workout_id from list_workouts, or a workout with steps.');
    if(spec.workout !== undefined) return buildWorkout(spec.workout);
    const w = library.find(x => x.id === spec.workout_id);
    if(!w) throw new CoachError(`No workout with id ${String(spec.workout_id).slice(0, 80)} in the library; list_workouts gives the ids.`);
    const {source, id, ...copy} = JSON.parse(JSON.stringify(w));
    return copy;
}

export { buildWorkout, resolveWorkout };
