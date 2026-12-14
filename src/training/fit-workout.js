// @ts-check
//
// A planned workout from a .fit workout file (Garmin Connect, TrainingPeaks,
// intervals.icu exports): its workout + workout_step messages become a
// library workout, power as a fraction of FTP like the .zwo reader gives.
//   - repeat steps are unrolled
//   - a power range is a target band (its middle), a ramp on warm-up and
//     cool-down steps (sliced into 10 s steps)
//   - watts (value - 1000) need the rider's FTP; small values are % FTP
//   - a lap-button ("open") step lasts 5 min; steps without a power target
//     ride at 0
// null when the file has no time-based workout steps.
//

import { decodeFit } from '../fit/decoder.js';

const OPEN_S = 300;
const RAMP_SLICE_S = 10;
const ZONES = [0.5, 0.65, 0.83, 0.98, 1.13, 1.35, 1.6]; // power zone n: its rough middle, of FTP

/** @param {any} st @param {number} ftp @returns {[number, number] | null} low/high as fractions of FTP */
function band(st, ftp) {
    if(st.target_type !== 'power') return null;
    const frac = (/** @type {any} */ v) => (!Number.isFinite(v) || v <= 0 ? null : v >= 1000 ? (v - 1000) / ftp : v / 100);
    const lo = frac(st.custom_target_value_low), hi = frac(st.custom_target_value_high);
    if(lo !== null || hi !== null) return [lo ?? hi ?? 0, hi ?? lo ?? 0];
    const zone = ZONES[(st.target_value ?? 0) - 1];
    return zone ? [zone, zone] : null;
}

const round = (/** @type {number} */ x) => Math.round(x * 100) / 100;

/** @param {any} st @param {number} duration @param {number} ftp */
function intervalOf(st, duration, ftp) {
    const b = band(st, ftp);
    if(!b) return {duration, steps: [{duration, power: 0}]};
    const ramp = (st.intensity === 'warmup' || st.intensity === 'cooldown') && b[0] !== b[1];
    if(!ramp) {
        const power = round((b[0] + b[1]) / 2);
        return {duration, steps: [{duration, power}]};
    }
    const [from, to] = st.intensity === 'cooldown' ? [Math.max(...b), Math.min(...b)] : [Math.min(...b), Math.max(...b)];
    const n = Math.max(1, Math.floor(duration / RAMP_SLICE_S));
    const steps = Array.from({length: n}, (_, i) => ({
        duration: i === n - 1 ? duration - (n - 1) * RAMP_SLICE_S : RAMP_SLICE_S,
        power: round(from + (to - from) * (n > 1 ? i / (n - 1) : 0)),
    }));
    return {duration, steps};
}

/**
 * @param {ArrayBuffer | ArrayBufferView | DataView} view
 * @param {{ftp?: number, name?: string}} [opts]
 */
function workoutFromFit(view, {ftp = 200, name = ''} = {}) {
    let decoded;
    try {
        decoded = decodeFit(view) ?? [];
    } catch {
        return null;
    }
    const of = (/** @type {string} */ n) => decoded.filter(r => r?.type === 'data' && r.name === n && r.fields).map(r => r.fields);
    const steps = of('workout_step').sort((a, b) => (a.message_index ?? 0) - (b.message_index ?? 0));
    const watts = Number.isFinite(ftp) && ftp > 0 ? ftp : 200;
    /** @type {Array<{src: number, iv: any}>} */
    const out = [];
    steps.forEach((st, i) => {
        const idx = st.message_index ?? i;
        if(st.duration_type === 'repeat_until_steps_cmplt') {
            const block = out.filter(o => o.src >= (st.duration_value ?? 0));
            for(let k = 1; k < Math.min(st.target_value ?? 1, 50); k++) out.push(...block);
            return;
        }
        const duration = st.duration_type === 'time' ? Math.round((st.duration_value ?? 0) / 1000)
            : st.duration_type === 'open' ? OPEN_S : 0;
        if(duration > 0) out.push({src: idx, iv: intervalOf(st, duration, watts)});
    });
    if(!out.length) return null;
    const intervals = out.map(o => structuredClone(o.iv));
    const w = of('workout')[0] ?? {};
    const title = String(w.wkt_name || name.replace(/\.fit$/i, '').replace(/[_-]+/g, ' ').trim() || 'Workout');
    return {
        meta: {
            name: title, author: 'FIT file', category: 'Custom', subcategory: '', sportType: 'bike',
            description: String(w.wkt_description ?? ''),
            duration: intervals.reduce((t, iv) => t + iv.duration, 0),
        },
        intervals,
    };
}

export { workoutFromFit };
