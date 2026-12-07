// @ts-check
//
// Running progress over time, from run summaries (fields from the run's own
// file where it was read: gapSpeed, ngp, bestGap, bestEfforts,
// runDecoupling; see history.js). Pure.
//
//   paceCurve       best grade-adjusted speed per duration, recent and ever
//                   (field 'bestPace': plain pace, 'bestRunPower': power)
//   criticalSpeed   CS and D′ from best efforts of 3–20 min: d = CS·t + D′,
//                   on the upper envelope; csMissing says why there is none
//   runningCp       running CP and W′ from one device's running power
//   csTrend         CS per week, over the 8 weeks before
//   vdot, raceTime  Jack Daniels' VDOT (Daniels & Gilbert, 1979) and back
//   vdotTrend       effective VDOT per week: each run's pace against its heart
//                   rate (Runalyze's method), corrected by the rider's best
//                   all-out run
//   marathonShape   weekly km and long runs against what a VDOT needs (after
//                   Runalyze; no science behind the numbers, they say so too)
//   efficiencyTrend speed per heartbeat (EF) and the heart rate a run took
//                   against what the 6 weeks before predict for that pace
//   decouplingTrend pace:HR drift on long runs
//   runLoad         fitness (42 days) and fatigue (7 days) from runs only
//   spikes          a run longer than the longest of the 30 days before it
//                   (Nielsen et al., BJSM 2025: > 10 % raised injury rates)
//   consistency     weeks with a run, runs a week, longest break
//

import { addDays, daysBetween, weekStart } from './dates.js';
import { subSportOf } from './sports.js';
import { RUN_DURATIONS } from '../analysis/run.js';

const num = x => typeof x === 'number' && Number.isFinite(x);
const round = (x, d = 0) => (num(x) ? Math.round(x * 10 ** d) / 10 ** d : null);
const isRun = s => !!s && !s.hidden && /run/.test(String(s.sport ?? '').toLowerCase());
// treadmill and virtual speeds aren't measured on the ground: left out of pace and efficiency
const groundPace = s => !['treadmill', 'virtual'].includes(subSportOf(s) ?? '');

const RECENT_DAYS = 42;
const FLAT = 15;              // m up per km: flat enough to use plain speed when GAP is unknown
const MIN_SECONDS = 15 * 60;
const ROLLING_DAYS = 28;

function runs(summaries = []) {
    return summaries.filter(s => isRun(s) && s.day).sort((a, b) => (a.day < b.day ? -1 : a.day > b.day ? 1 : (a.start ?? 0) - (b.start ?? 0)));
}

// a run's effort-comparable speed (m/s): grade-adjusted when its file was
// read, else plain speed on a flat enough run; null when neither
function runSpeed(s) {
    if(!groundPace(s)) return null;
    if(num(s.gapSpeed) && s.gapSpeed > 0) return s.gapSpeed;
    if(!(s.distance > 0) || !(s.duration > 0)) return null;
    if(/trail/.test(subSportOf(s) ?? '')) return null;
    if(num(s.elevationGain) && s.elevationGain / (s.distance / 1000) > FLAT) return null;
    if(!num(s.elevationGain) && s.source !== 'fit') return null;
    return s.distance / s.duration;
}

// the mean of the points in the `days` days up to each point
function rolling(list, value, days = ROLLING_DAYS) {
    return list.map((p, i) => {
        const from = addDays(p.day, -(days - 1));
        let sum = 0, n = 0;
        for(let j = i; j >= 0 && list[j].day >= from; j--) { sum += value(list[j]); n++; }
        return n ? sum / n : null;
    });
}

// --- pace curve and critical speed ---------------------------------------

// field: 'bestGap' (m/s), 'bestPace' (m/s) or 'bestRunPower' (W, kept as `speed` too)
function bestsOf(list, field = 'bestGap') {
    const out = RUN_DURATIONS.map(() => null);
    const max = field === 'bestRunPower' ? 2000 : 10;
    for(const s of list) {
        RUN_DURATIONS.forEach((d, i) => {
            const v = s[field]?.[d];
            if(num(v) && v > 0 && v < max && (!out[i] || v > out[i].speed)) out[i] = {speed: v, id: s.id, day: s.day, name: s.name ?? null};
        });
    }
    // a best over a longer time is one over every shorter time too
    let carry = null;
    for(let i = out.length - 1; i >= 0; i--) {
        if(out[i] && (!carry || out[i].speed >= carry.speed)) carry = out[i];
        else if(carry && out[i]) out[i] = carry;
    }
    return out;
}

function paceCurve(summaries = [], today, {recentDays = RECENT_DAYS, field = 'bestGap'} = {}) {
    const list = runs(summaries).filter(s => groundPace(s) && s.day <= today);
    const from = addDays(today, -(recentDays - 1));
    return {durations: RUN_DURATIONS, recent: bestsOf(list.filter(s => s.day >= from), field), allTime: bestsOf(list, field)};
}

const CS_FROM = 180, CS_TO = 1200;

/**
 * Critical speed (m/s) and D′ (m) from best efforts: a straight line through
 * distance against time. Null unless three or more efforts between 3 and 20
 * minutes, spanning at least 3 to 10 minutes, give a plausible line (best
 * efforts from easy runs only give a flat curve: no D′, so no fit).
 * @param {Array<{seconds: number, speed: number}>} points
 */
function criticalSpeed(points = []) {
    if(csMissing(points)) return null;
    const all = csPoints(points);
    // the upper envelope: easy runs' bests under the line of the hard ones are left out
    const env = envelopeEdge(all.map(p => ({seconds: p.seconds, work: p.speed * p.seconds})), 300, 600, 30, 600);
    const near = env ? all.filter(p => p.speed >= (env.slope + env.intercept / p.seconds) * 0.95) : all;
    const pts = near.length >= 3 ? near : all;
    const ts = pts.map(p => p.seconds);
    const n = pts.length;
    const mx = ts.reduce((a, b) => a + b, 0) / n;
    const ds = pts.map(p => p.speed * p.seconds);
    const my = ds.reduce((a, b) => a + b, 0) / n;
    let sxx = 0, sxy = 0;
    pts.forEach((p, i) => { sxx += (ts[i] - mx) ** 2; sxy += (ts[i] - mx) * (ds[i] - my); });
    if(!(sxx > 0)) return null;
    const cs = sxy / sxx;
    const dprime = my - cs * mx;
    if(!(cs >= 1.5 && cs <= 7) || !(dprime >= 30 && dprime <= 600)) return null;
    return {cs: round(cs, 3), dprime: Math.round(dprime), pace: Math.round(1000 / cs)};
}

const csPoints = points => points.filter(p => num(p.speed) && p.speed > 0 && p.seconds >= CS_FROM && p.seconds <= CS_TO);

/**
 * Why there is no critical speed from these points, or null when there may be one.
 * @param {Array<{seconds: number, speed: number}>} points
 */
function csMissing(points = []) {
    const pts = csPoints(points);
    if(!pts.length) return 'No hard runs between 3 and 20 minutes yet.';
    if(!pts.some(p => p.seconds <= 300)) return 'A hard effort of 3 to 5 minutes.';
    if(!pts.some(p => p.seconds >= 600)) return 'A hard effort of 10 to 20 minutes.';
    if(pts.length < 3) return 'Hard efforts at three durations between 3 and 20 minutes at least.';
    return null;
}

// the edge of the upper convex hull of (t, work) that spans short to long
// (else the widest) with a plausible intercept: work = slope·t + intercept
function envelopeEdge(points, shortMax, longMin, lo, hi) {
    const hull = [];
    for(const p of [...points].sort((a, b) => a.seconds - b.seconds)) {
        while(hull.length >= 2) {
            const a = hull[hull.length - 2], b = hull[hull.length - 1];
            if((b.seconds - a.seconds) * (p.work - a.work) - (b.work - a.work) * (p.seconds - a.seconds) >= 0) hull.pop(); else break;
        }
        hull.push(p);
    }
    let best = null;
    for(let i = 0; i < hull.length - 1; i++) {
        const a = hull[i], b = hull[i + 1];
        const slope = (b.work - a.work) / (b.seconds - a.seconds);
        const intercept = a.work - slope * a.seconds;
        if(!(slope > 0) || intercept < lo || intercept > hi) continue;
        const spans = a.seconds <= shortMax && b.seconds >= longMin, span = b.seconds - a.seconds;
        if(!best || (spans && !best.spans) || (spans === best.spans && span > best.span)) best = {slope, intercept, spans, span};
    }
    return best;
}

const CP_FROM = 120, CP_TO = 1200;

/**
 * Running CP (W) and W′ (J) from the best running power of one device's runs
 * (power from different devices doesn't compare): the device with the most
 * runs in the window. P = CP + W′/t over 2–20 min, on the upper envelope.
 * Shown only: load stays on pace.
 */
function runningCp(summaries = [], today, {days = 90} = {}) {
    const from = addDays(today, -(days - 1));
    const list = runs(summaries).filter(s => s.day <= today && s.day >= from && s.bestRunPower && Object.keys(s.bestRunPower).length);
    if(!list.length) return {missing: 'No runs with power in the last 90 days.'};
    const count = new Map();
    for(const s of list) count.set(s.runPowerDevice ?? null, (count.get(s.runPowerDevice ?? null) ?? 0) + 1);
    const device = [...count.entries()].sort((a, b) => b[1] - a[1])[0][0];
    const b = bestsOf(list.filter(s => (s.runPowerDevice ?? null) === device), 'bestRunPower');
    const pts = RUN_DURATIONS.map((seconds, i) => ({seconds, watts: b[i]?.speed ?? null}))
        .filter(p => p.watts !== null && p.seconds >= CP_FROM && p.seconds <= CP_TO);
    if(!pts.some(p => p.seconds <= 300)) return {device, missing: 'A hard run with power of 2 to 5 minutes.'};
    if(!pts.some(p => p.seconds >= 600)) return {device, missing: 'A hard run with power of 10 to 20 minutes.'};
    if(pts.length < 3) return {device, missing: 'Hard runs with power at three durations between 2 and 20 minutes at least.'};
    const env = envelopeEdge(pts.map(p => ({seconds: p.seconds, work: p.watts * p.seconds})), 300, 600, 1000, 60000);
    const near = env ? pts.filter(p => p.watts >= (env.slope + env.intercept / p.seconds) * 0.95) : pts;
    const use = near.length >= 2 ? near : pts;
    // P = CP + W′·(1/t)
    const xs = use.map(p => 1 / p.seconds), ys = use.map(p => p.watts);
    const n = xs.length, mx = xs.reduce((a, c) => a + c, 0) / n, my = ys.reduce((a, c) => a + c, 0) / n;
    let sxx = 0, sxy = 0;
    xs.forEach((x, i) => { sxx += (x - mx) ** 2; sxy += (x - mx) * (ys[i] - my); });
    const wprime = sxx > 0 ? sxy / sxx : 0;
    const cp = my - wprime * mx;
    if(!(cp > 50 && cp < 800) || !(wprime >= 1000 && wprime <= 60000)) return {device, missing: 'The efforts with power give no plausible CP yet.'};
    return {device, cp: Math.round(cp), wprime: Math.round(wprime), runs: list.length};
}

function csOf(list) {
    const b = bestsOf(list);
    return criticalSpeed(RUN_DURATIONS.map((seconds, i) => ({seconds, speed: b[i]?.speed ?? null})).filter(p => p.speed !== null));
}

function csTrend(summaries = [], today, {weeks = 12, windowDays = 56} = {}) {
    const list = runs(summaries).filter(groundPace);
    return weekStarts(today, weeks).map(week => {
        const end = addDays(week, 6) < today ? addDays(week, 6) : today;
        return {week, ...(csOf(list.filter(s => s.day <= end && s.day >= addDays(end, -(windowDays - 1)))) ?? {cs: null, dprime: null, pace: null})};
    });
}

function weekStarts(today, weeks) {
    const current = weekStart(today);
    return Array.from({length: weeks}, (_, i) => addDays(current, -7 * (weeks - 1 - i)));
}

// --- VDOT ----------------------------------------------------------------

// oxygen cost (ml/kg/min) of running at v m/min, and the share of VO2max
// that can be held for `min` minutes (Daniels & Gilbert)
const vo2At = v => -4.60 + 0.182258 * v + 0.000104 * v * v;
const shareFor = min => 0.8 + 0.1894393 * Math.exp(-0.012778 * min) + 0.2989558 * Math.exp(-0.1932605 * min);

/** VDOT of running `metres` in `seconds` (all out) */
function vdot(metres, seconds) {
    if(!(metres > 0) || !(seconds > 0)) return null;
    const min = seconds / 60;
    return vo2At(metres / min) / shareFor(min);
}

/** the time (s) a VDOT predicts for `metres` */
function raceTime(v, metres) {
    if(!num(v) || v <= 0) return null;
    let lo = 60, hi = 60 * 60 * 24;
    for(let k = 0; k < 60; k++) {
        const mid = (lo + hi) / 2;
        if(vdot(metres, mid) > v) lo = mid; else hi = mid;
    }
    return Math.round((lo + hi) / 2);
}

// the rider's maximum heart rate: the highest a run reached in the year
// before (above 220 is a sensor spike)
function maxHrOf(list, today) {
    const from = addDays(today, -365);
    const hrs = list.filter(s => s.day >= from && s.day <= today && num(s.maxHr) && s.maxHr > 120 && s.maxHr <= 220).map(s => s.maxHr);
    return hrs.length ? Math.max(...hrs) : null;
}

// a run's effective VDOT: the oxygen cost of its pace over the share of
// VO2max its average heart rate stands for, (%HRmax − 0.2812) ÷ 0.7085
// (Runalyze, after Swain et al. 1994)
function effectiveVdot(s, hrMax) {
    const v = runSpeed(s);
    if(v === null || !(s.duration >= MIN_SECONDS) || !(s.avgHr > 0) || !(hrMax > 0)) return null;
    const pct = s.avgHr / hrMax;
    if(pct < 0.6 || pct > 1) return null;
    const share = (pct - 0.2812) / 0.7085;
    const out = vo2At(v * 60) / share;
    return out >= 20 && out <= 90 ? out : null;
}

// the best effort of a run, as VDOT: its fastest time over 1 mile or more
function effortVdot(s) {
    if(!groundPace(s) || !s.bestEfforts) return null;
    let best = null;
    for(const [m, t] of Object.entries(s.bestEfforts)) {
        if(Number(m) < 1609 || !(t > 0)) continue;
        const v = vdot(Number(m), t);
        if(v !== null && (!best || v > best.vdot)) best = {vdot: v, metres: Number(m), seconds: t};
    }
    return best;
}

// the correction for the rider's heart rate: the best all-out run of the
// year (an effort over most of the run, a race or a time trial) against
// that run's effective VDOT, kept within 0.85–1.10; 1 without one
function correction(list, today, hrMax) {
    let factor = null;
    for(const s of list) {
        if(s.day < addDays(today, -365) || s.day > today) continue;
        const e = effortVdot(s), eff = effectiveVdot(s, hrMax);
        if(!e || !eff || !(s.distance > 0) || e.metres < 0.8 * s.distance) continue;
        const f = e.vdot / eff;
        if(factor === null || f > factor) factor = f;
    }
    return factor === null ? 1 : Math.min(1.10, Math.max(0.85, factor));
}

/**
 * Effective VDOT per week: the duration-weighted mean of the runs in the 30
 * days up to the week's end, × the rider's correction; and the best effort
 * of the 90 days before as VDOT.
 */
function vdotTrend(summaries = [], today, {weeks = 12, hrMax = null} = {}) {
    const list = runs(summaries).filter(s => s.day <= today);
    const max = hrMax > 0 ? hrMax : maxHrOf(list, today);
    const factor = max ? correction(list, today, max) : 1;
    const points = weekStarts(today, weeks).map(week => {
        const end = addDays(week, 6) < today ? addDays(week, 6) : today;
        const from = addDays(end, -29);
        let sum = 0, w = 0;
        for(const s of list) {
            if(s.day < from || s.day > end) continue;
            const v = max ? effectiveVdot(s, max) : null;
            if(v !== null) { sum += v * s.duration; w += s.duration; }
        }
        let best = null;
        for(const s of list) {
            if(s.day < addDays(end, -89) || s.day > end) continue;
            const e = effortVdot(s);
            if(e && (!best || e.vdot > best.vdot)) best = {...e, day: s.day, name: s.name ?? null};
        }
        return {week, vdot: w ? round(sum / w * factor, 1) : null, effort: best ? {...best, vdot: round(best.vdot, 1)} : null};
    });
    return {points, hrMax: max, factor: round(factor, 3)};
}

// --- marathon shape --------------------------------------------------------

const SHAPE_NEEDED = {5000: 0, 10000: 0.17, 21097: 0.425, 42195: 1};
const RACES = [[5000, '5 km'], [10000, '10 km'], [21097, 'Half marathon'], [42195, 'Marathon']];
const LONG_FROM_KM = 13;

/**
 * How trained the rider is for a long race, after Runalyze: 2/3 weekly km
 * (the last 26 weeks) against VDOT^1.135, 1/3 long runs (over 13 km in the
 * last 70 days, the more recent counting more) against a long run of
 * 12·ln(VDOT/4) − 5 km. 1 = trained for a marathon.
 */
function marathonShape(summaries = [], today, v) {
    if(!num(v) || v <= 0) return null;
    const list = runs(summaries).filter(s => s.day <= today);
    const weeklyTarget = v ** 1.135;
    const longTarget = 12 * Math.log(v / 4) - 5;
    const from = addDays(today, -26 * 7 + 1);
    const km = list.filter(s => s.day >= from).reduce((a, s) => a + (num(s.distance) ? s.distance / 1000 : 0), 0);
    const weeklyKm = km / 26;
    let long = 0;
    for(const s of list) {
        const age = daysBetween(s.day, today);
        const d = (s.distance ?? 0) / 1000;
        if(age < 0 || age >= 70 || d <= LONG_FROM_KM) continue;
        long += ((d - LONG_FROM_KM) / Math.max(1, longTarget - LONG_FROM_KM)) ** 2 * (1 - age / 70);
    }
    long = Math.min(1, long);
    const shape = 2 / 3 * (weeklyKm / weeklyTarget) + 1 / 3 * long;
    return {shape: round(shape, 3), weeklyKm: round(weeklyKm, 1), weeklyTarget: round(weeklyTarget, 0), longTarget: round(longTarget, 1), long: round(long, 2)};
}

/** race predictions from a VDOT, with how ready the training is for each */
function predictions(v, shape = null) {
    if(!num(v) || v <= 0) return [];
    return RACES.map(([metres, label]) => {
        const need = SHAPE_NEEDED[metres];
        const ready = shape === null ? null : need === 0 ? 1 : Math.min(1, shape / need);
        return {metres, label, seconds: raceTime(v, metres), ready: round(ready, 2)};
    });
}

// --- efficiency and decoupling ---------------------------------------------

/**
 * Per run: efficiency factor (NGP, else GAP speed, in m/min per beat) and a
 * score: the heart rate the runs of the 42 days before predict for its pace
 * (a straight line, 5 runs or more) against the one it took, in % (above
 * 100: easier than usual). Rolling 28-day means of both.
 */
function efficiencyTrend(summaries = []) {
    const list = runs(summaries)
        .map(s => ({s, v: runSpeed(s)}))
        .filter(({s, v}) => v !== null && s.duration >= MIN_SECONDS && s.avgHr > 0);
    const out = list.map(({s, v}, i) => {
        const pace = num(s.ngp) && s.ngp > 0 && groundPace(s) ? s.ngp : v;
        const from = addDays(s.day, -RECENT_DAYS);
        const prior = list.slice(0, i).filter(p => p.s.day >= from && p.s.day < s.day);
        let score = null;
        if(prior.length >= 5) {
            const n = prior.length;
            const mx = prior.reduce((a, p) => a + p.v, 0) / n, my = prior.reduce((a, p) => a + p.s.avgHr, 0) / n;
            let sxx = 0, sxy = 0;
            for(const p of prior) { sxx += (p.v - mx) ** 2; sxy += (p.v - mx) * (p.s.avgHr - my); }
            const slope = sxx > 0 ? sxy / sxx : 0;
            // a line that falls with speed is noise: then the mean heart rate at the mean pace
            const expected = slope > 0 ? my + slope * (v - mx) : my * (v / mx) ** 0.5;
            if(expected > 0) score = round(expected / s.avgHr * 100, 1);
        }
        return {day: s.day, id: s.id, name: s.name ?? null, ef: round(pace * 60 / s.avgHr, 3), score, speed: v, avgHr: s.avgHr};
    });
    const ef = rolling(out, p => p.ef);
    const scored = out.filter(p => p.score !== null);
    const sc = rolling(scored, p => p.score);
    const scoreRolling = new Map(scored.map((p, i) => [p, sc[i]]));
    return out.map((p, i) => ({...p, efRolling: round(ef[i], 3), scoreRolling: round(scoreRolling.get(p) ?? null, 1)}));
}

const DECOUPLING_RUN = 45 * 60;

function decouplingTrend(summaries = []) {
    const list = runs(summaries).filter(s => num(s.runDecoupling) && (s.movingSeconds ?? s.duration) >= DECOUPLING_RUN && groundPace(s));
    const r = rolling(list, s => s.runDecoupling);
    return list.map((s, i) => ({day: s.day, id: s.id, name: s.name ?? null, decoupling: s.runDecoupling, rolling: round(r[i], 1)}));
}

// --- load, spikes, consistency -------------------------------------------

/** fitness (42-day) and fatigue (7-day) from runs' load, per day for `days` days */
function runLoad(summaries = [], today, days = 365) {
    const list = runs(summaries);
    const start = addDays(today, -(days - 1));
    const warm = addDays(start, -126);
    const byDay = new Map();
    for(const s of list) if(s.day >= warm && s.day <= today && num(s.tss)) byDay.set(s.day, (byDay.get(s.day) ?? 0) + s.tss);
    let ctl = 0, atl = 0;
    const out = [];
    for(let d = warm; d <= today; d = addDays(d, 1)) {
        const tss = byDay.get(d) ?? 0;
        ctl += (tss - ctl) / 42;
        atl += (tss - atl) / 7;
        if(d >= start) out.push({day: d, tss, ctl: round(ctl, 1), atl: round(atl, 1)});
    }
    return out;
}

const SPIKE = 10;   // %

/**
 * Each run against the longest of the 30 days before it: {day, km,
 * longest, pct, spike}; and the distance that stays within 10 % today.
 */
function spikes(summaries = [], today, days = 90) {
    const list = runs(summaries).filter(s => num(s.distance) && s.distance > 0 && s.day <= today);
    const from = addDays(today, -(days - 1));
    const longestBefore = (day, start) => {
        const lo = addDays(day, -30);
        let m = 0;
        for(const s of list) if(s.day >= lo && (s.day < day || (s.day === day && (s.start ?? 0) < start)) && s.distance > m) m = s.distance;
        return m;
    };
    const out = list.filter(s => s.day >= from).map(s => {
        const longest = longestBefore(s.day, s.start ?? 0);
        const pct = longest > 0 ? (s.distance / longest - 1) * 100 : null;
        return {day: s.day, id: s.id, name: s.name ?? null, km: round(s.distance / 1000, 1), longest: round(longest / 1000, 1), pct: round(pct, 0), spike: pct !== null && pct > SPIKE};
    });
    const lo = addDays(today, -29);
    const longest30 = list.filter(s => s.day >= lo).reduce((m, s) => Math.max(m, s.distance), 0);
    return {runs: out, longest30: round(longest30 / 1000, 1), cap: longest30 > 0 ? round(longest30 * (1 + SPIKE / 100) / 1000, 1) : null};
}

function consistency(summaries = [], today, weeks = 12) {
    const list = runs(summaries).filter(s => s.day <= today);
    const starts = weekStarts(today, weeks);
    const counts = starts.map(w => list.filter(s => s.day >= w && s.day <= addDays(w, 6)).length);
    const from = addDays(today, -89);
    const days = [...new Set(list.filter(s => s.day >= from).map(s => s.day))].sort();
    let longestBreak = 0;
    for(let i = 1; i < days.length; i++) longestBreak = Math.max(longestBreak, daysBetween(days[i - 1], days[i]) - 1);
    const last = list.at(-1)?.day ?? null;
    let streak = 0;
    for(let i = counts.length - 1; i >= 0; i--) {
        if(counts[i] > 0) streak++;
        else if(i === counts.length - 1) continue;     // this week isn't over yet
        else break;
    }
    return {
        weeks, weeksRun: counts.filter(c => c > 0).length,
        perWeek: round(counts.reduce((a, b) => a + b, 0) / weeks, 1),
        longestBreak: days.length > 1 ? longestBreak : null,
        sinceLast: last ? daysBetween(last, today) : null,
        streak,
    };
}

// --- form (running dynamics) ----------------------------------------------

// Garmin's reference bands (percentiles of Garmin runners, Forerunner 965
// manual): purple > 95 %, blue 70–95 %, green 30–69 %, orange 5–29 %, red < 5 %;
// `up`: higher is better
const FORM_METRICS = {
    cadence:       {label: 'Cadence', unit: 'spm', digits: 0, up: true,  bands: [183, 174, 164, 153]},
    stanceTime:    {label: 'Ground contact', unit: 'ms', digits: 0, up: false, bands: [218, 248, 277, 308]},
    verticalRatio: {label: 'Vertical ratio', unit: '%', digits: 1, up: false, bands: [6.1, 7.4, 8.6, 10.1]},
    stepLength:    {label: 'Step length', unit: 'm', digits: 2, up: true,  bands: null},
};
const BANDS = ['purple', 'blue', 'green', 'orange', 'red'];

/** Garmin's colour band for a value of a form metric, or null */
function formBand(metric, value) {
    const m = FORM_METRICS[metric];
    if(!m?.bands || !num(value)) return null;
    const i = m.bands.findIndex(b => (m.up ? value > b : value < b));
    return BANDS[i === -1 ? 4 : i];
}

/**
 * A form metric per run, at the rider's usual pace: cadence and ground
 * contact change with speed, so each run's value is moved along the line
 * that all runs in the window draw against speed (8 runs or more) to the
 * median speed. {pace (s/km), runs: [{day, value, raw, speed, rolling}]}
 */
function formTrend(summaries = [], metric = 'cadence', today, {days = 365} = {}) {
    const from = addDays(today, -(days - 1));
    const list = runs(summaries).filter(s => groundPace(s) && s.day >= from && s.day <= today && num(s.dynamics?.[metric]) && s.dynamics[metric] > 0)
        .map(s => ({s, v: s.dynamics[metric], speed: num(s.avgSpeed) && s.avgSpeed > 0 ? s.avgSpeed : (s.distance > 0 && s.duration > 0 ? s.distance / s.duration : null)}))
        .filter(p => p.speed !== null && p.speed > 1.5 && p.speed < 7);
    if(!list.length) return {pace: null, slope: null, runs: []};
    const speeds = list.map(p => p.speed).sort((a, b) => a - b);
    const ref = speeds[Math.floor(speeds.length / 2)];
    let slope = 0;
    if(list.length >= 8) {
        const n = list.length;
        const mx = list.reduce((a, p) => a + p.speed, 0) / n, my = list.reduce((a, p) => a + p.v, 0) / n;
        let sxx = 0, sxy = 0;
        for(const p of list) { sxx += (p.speed - mx) ** 2; sxy += (p.speed - mx) * (p.v - my); }
        slope = sxx > 0 ? sxy / sxx : 0;
    }
    const d = FORM_METRICS[metric]?.digits ?? 1;
    const out = list.map(p => ({day: p.s.day, id: p.s.id, name: p.s.name ?? null, value: round(p.v - slope * (p.speed - ref), d + 1), raw: p.v, speed: p.speed}));
    const r = rolling(out, p => p.value);
    return {pace: Math.round(1000 / ref), slope, runs: out.map((p, i) => ({...p, rolling: round(r[i], d + 1)}))};
}

export {
    runs, runSpeed, paceCurve, criticalSpeed, csMissing, runningCp, csTrend, vdot, raceTime, vdotTrend, effectiveVdot, effortVdot,
    marathonShape, predictions, efficiencyTrend, decouplingTrend, runLoad, spikes, consistency,
    formTrend, formBand, FORM_METRICS,
    RACES, SHAPE_NEEDED, SPIKE,
};
