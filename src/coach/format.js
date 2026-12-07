//
// Compact answers for AI apps: units in the key names (_s seconds, _w watts,
// _bpm, _j joules, _pct percent), days as YYYY-MM-DD, no per-second data.
//

const num = x => Number.isFinite(x);
const r0 = x => (num(x) ? Math.round(x) : null);
const r1 = x => (num(x) ? Math.round(x * 10) / 10 : null);
const r2 = x => (num(x) ? Math.round(x * 100) / 100 : null);
const pct = x => (num(x) ? Math.round(x * 1000) / 10 : null);
const text = (x, max = 200) => (typeof x === 'string' && x.trim() ? x.trim().slice(0, max) : null);

const sourceOf = s => s.source ?? 'daft.fit';
const clock = ms => (num(ms) ? new Date(ms).toTimeString().slice(0, 5) : null);

function rideRow(s, plannedName = null) {
    return {
        id: s.id, day: s.day, start: clock(s.start), name: s.name ?? null,
        sport: s.sport ?? 'cycling', source: sourceOf(s),
        duration_s: r0(s.duration), distance_km: num(s.distance) && s.distance > 0 ? r1(s.distance / 1000) : null,
        tss: r0(s.tss), load_from: s.loadSource ?? null,
        if: r2(s.if), np_w: r0(s.np), avg_power_w: r0(s.avgPower), kj: r0(s.kj),
        avg_hr_bpm: r0(s.avgHr), max_hr_bpm: r0(s.maxHr),
        rpe: s.rating ?? null, ftp_w: s.ftp > 0 ? r0(s.ftp) : null,
        ...(plannedName ? {planned_workout: plannedName} : {}),
        ...(s.hidden ? {hidden: true} : {}),
        ...(s.unreadable ? {unreadable: true} : {}),
    };
}

// a workout's steps, compact: one line per interval, power as % FTP
function stepsOf(workout) {
    return foldRepeats((workout?.intervals ?? []).map(iv => {
        const steps = iv.steps?.length ? iv.steps : [{duration: iv.duration, power: iv.power}];
        const first = steps[0], last = steps[steps.length - 1];
        const out = {duration_s: r0(iv.duration ?? steps.reduce((a, s) => a + (s.duration ?? 0), 0))};
        if(num(first.slope) && !(first.power > 0)) {
            if(first.slope === 0) out.free_ride = true;
            else out.slope_pct = first.slope;
        } else if(steps.length > 1 && first.power !== last.power) {
            out.power_pct_from = pct(first.power);
            out.power_pct_to = pct(last.power);
        } else {
            out.power_pct = first.power >= 10 ? null : pct(first.power ?? 0);
            if(first.power >= 10) out.power_w = r0(first.power);
        }
        if(num(first.cadence)) out.cadence_rpm = first.cadence;
        if(first.effort) out.all_out = true;
        return out;
    }));
}

// repeated blocks folded: [a, b, a, b, a, b] → [{repeat: 3, steps: [a, b]}]
function foldRepeats(list, maxPeriod = 8) {
    const key = list.map(x => JSON.stringify(x));
    const out = [];
    let i = 0;
    while(i < list.length) {
        let best = null;
        for(let p = 1; p <= maxPeriod && i + 2 * p <= list.length; p++) {
            let k = 1;
            while(i + (k + 1) * p <= list.length && key.slice(i + k * p, i + (k + 1) * p).every((x, j) => x === key[i + j])) k++;
            if(k >= 2 && (!best || p * k > best.p * best.k)) best = {p, k};
        }
        if(best) {
            out.push({repeat: best.k, steps: list.slice(i, i + best.p)});
            i += best.p * best.k;
        } else {
            out.push(list[i]);
            i++;
        }
    }
    return out;
}

function workoutDuration(workout) {
    return r0((workout?.intervals ?? []).reduce((a, iv) => a + (iv.duration ?? 0), 0));
}

export { num, r0, r1, r2, pct, text, rideRow, stepsOf, foldRepeats, workoutDuration };
