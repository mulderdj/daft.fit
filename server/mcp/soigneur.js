//
// The rider's training as the app sees it, for the MCP server: fetched from
// the account server with an access token (AI access) and worked out with the
// app's own modules (src/), so the numbers match the Training and ride pages.
//
// Everything here returns plain, compact objects with units in the key names
// (_s seconds, _w watts, _bpm, _j joules, _pct percent); no per-second data.
//

import { fitToSamples, readRide } from '../../src/training/fit-records.js';
import { rideSummary, SUMMARY_VERSION } from '../../src/training/summary.js';
import { mergeRides, countable, isCycling } from '../../src/training/merge.js';
import { effectiveLoad, restingHrOn, mergeThresholds } from '../../src/training/load-sources.js';
import { dailyTss, pmc, forecast, formLabel, raceForecast } from '../../src/training/load.js';
import { plannedTss, planStatus } from '../../src/training/plan.js';
import { isGoalEvent, normalizeGoalEvent, goalEventsFromPlan, weeklyPhases, eventTypeLabel } from '../../src/training/season.js';
import { weeklyVolume, weekCompare, powerCurve, ftpEstimates } from '../../src/training/progress.js';
import { readiness } from '../../src/training/readiness.js';
import * as runProgress from '../../src/training/run-progress.js';
import { currentModel, powerProfile, meanMaximal } from '../../src/training/rider-model.js';
import { hrvRangeOn, hrvState, restingTrend, sortedDays } from '../../src/training/wellness.js';
import { localDay, today as localToday, addDays, daysBetween, weekStart } from '../../src/training/dates.js';
import { analyseRide } from '../../src/analysis/ride.js';
import { analyseRun, isRunSport } from '../../src/analysis/run.js';
import { rideWorkout } from '../../src/analysis/ride-workout.js';
import { reps, hrRecovery, rideCurve, efficiency, decouplingTrend, durabilityTrend, polarised } from '../../src/analysis/insights.js';
import { workouts as builtinZwo } from '../../src/workouts/workouts.js';
import { protocols } from '../../src/tests/protocols.js';
import { readWorkout } from './zwo.js';
import { resolveWorkout, checkPlan, writeWorkout } from './plan.js';
import crypto from 'node:crypto';

const CACHE_MS = 60 * 1000;
const MAX_RANGE_DAYS = 400;
const MAX_RIDES = 200;
// the rider model's settings live on the rider's device; the MCP server uses the defaults
const MODEL_SETTINGS = {mode: 'ask', use: null, table: 'men'};

class SoigneurError extends Error {
    constructor(message, status = 0) {
        super(message);
        this.status = status;
    }
}

const num = x => Number.isFinite(x);
const r0 = x => (num(x) ? Math.round(x) : null);
const r1 = x => (num(x) ? Math.round(x * 10) / 10 : null);
const r2 = x => (num(x) ? Math.round(x * 100) / 100 : null);
const pct = x => (num(x) ? Math.round(x * 1000) / 10 : null);

// --- the account server -------------------------------------------------------

function createApi({url, token, fetch = globalThis.fetch}) {
    const base = String(url ?? '').replace(/\/+$/, '');
    async function request(method, path, {body, raw = false} = {}) {
        let res;
        try {
            res = await fetch(`${base}/api${path}`, {
                method,
                headers: {
                    Authorization: `Bearer ${token}`, Accept: 'application/json',
                    ...(body !== undefined ? {'Content-Type': 'application/json'} : {}),
                },
                body: body !== undefined ? JSON.stringify(body) : undefined,
                ...(typeof AbortSignal?.timeout === 'function' ? {signal: AbortSignal.timeout(30_000)} : {}),
            });
        } catch(e) {
            throw new SoigneurError(`Soigneur can't be reached at ${base} (${e.cause?.code ?? e.message}).`);
        }
        if(!res.ok) {
            let message = null;
            try { message = (await res.json())?.error ?? null; } catch(e) { /* not JSON */ }
            if(res.status === 401) message = 'Soigneur refused the access key: it was removed, or is wrong. Create a new one under Account, AI access.';
            throw new SoigneurError(message ?? `Soigneur answered ${res.status}.`, res.status);
        }
        if(raw) return new DataView(await res.arrayBuffer());
        return res.json();
    }
    return {
        get: (path, opts) => request('GET', path, opts),
        post: (path, body) => request('POST', path, {body}),
        put: (path, body) => request('PUT', path, {body}),
        delete: path => request('DELETE', path),
    };
}

// --- shaping ------------------------------------------------------------------

const sourceOf = s => s.source ?? 'soigneur';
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

// --- the data -------------------------------------------------------------------

function createSoigneur({api, today = localToday, cacheMs = CACHE_MS, now = () => Date.now()}) {
    const cache = new Map();
    const fitSummaries = new Map();      // own rides without a current summary, read from their .fit once

    function cached(key, fn) {
        const hit = cache.get(key);
        if(hit && now() - hit.at < cacheMs) return hit.value;
        const value = fn();
        cache.set(key, {at: now(), value});
        value.catch(() => cache.delete(key));
        return value;
    }
    const forget = () => cache.clear();

    const profile = () => cached('profile', async () => (await api.get('/me/profile'))?.data ?? {});

    const thresholds = () => cached('thresholds', async () => {
        const own = (await profile()).hrThresholds ?? null;
        let garmin = null;
        try { garmin = (await api.get('/me/thresholds'))?.garmin ?? null; } catch(e) { garmin = null; }
        return mergeThresholds(own, garmin);
    });

    const wellness = () => cached('wellness', async () =>
        sortedDays(((await api.get('/me/wellness?since=0'))?.days ?? []).filter(d => typeof d?.day === 'string')));

    async function summaryFromFit(r, p) {
        // the FTP the ride was ridden with (as the app: its .fit's, else its saved stats), never today's
        const pos = x => (Number.isFinite(x) && x > 0 ? x : null);
        const meta = {id: r.id, name: r.name ?? 'Ride', workoutId: r.workoutId ?? null, ftp: pos(r.stats?.ftp) ?? p.ftp, weight: p.weight};
        try {
            const read = fitToSamples(await api.get(`/me/activities/${encodeURIComponent(r.id)}/fit`, {raw: true}));
            if(pos(read.ftp)) meta.ftp = read.ftp;
            if(read.samples.length) {
                const start = read.start ?? ((r.timestamp ?? now()) - read.samples.length * 1000);
                return rideSummary(read.samples, {...meta, start, distance: read.distance});
            }
        } catch(e) { /* below: what the ride's record knows */ }
        const duration = num(r.duration) ? Math.min(7 * 86400, Math.max(0, Math.round(r.duration))) : 0;
        const start = (r.timestamp ?? now()) - duration * 1000;
        return {...rideSummary(new Array(duration).fill({power: 0}), {...meta, start, distance: null}), unreadable: true};
    }

    const ownSummaries = () => cached('own', async () => {
        const [{activities = []}, p] = await Promise.all([api.get('/me/activities'), profile()]);
        const out = [];
        for(const r of activities) {
            if(r.training?.version === SUMMARY_VERSION) { out.push(r.training); continue; }
            if(!fitSummaries.has(r.id)) {
                if(fitSummaries.size >= 500) fitSummaries.delete(fitSummaries.keys().next().value);
                fitSummaries.set(r.id, await summaryFromFit(r, p));
            }
            out.push(fitSummaries.get(r.id));
        }
        return out;
    });

    // every workout, each counted once, with its effective load; as history.summaries()
    const summaries = () => cached('summaries', async () => {
        const [own, external, ratings, hidden, days, th] = await Promise.all([
            ownSummaries(),
            api.get('/me/external-rides?since=0').then(r => r?.rides ?? []),
            api.get('/me/ride-ratings').then(r => r?.ratings ?? {}).catch(() => ({})),
            api.get('/me/hidden-rides').then(r => new Set(r?.ids ?? [])).catch(() => new Set()),
            wellness().then(list => new Map(list.map(d => [d.day, d]))),
            thresholds(),
        ]);
        return mergeRides(own, external).map(s => {
            const rating = Number.isInteger(ratings[s.id]) ? ratings[s.id] : null;
            const load = effectiveLoad(s, {rating, thresholds: th, restingHr: restingHrOn(s.day, days)});
            const out = {...s, rawTss: num(s.tss) ? s.tss : null, ...load, rating};
            if(hidden.has(s.id)) out.hidden = true;
            return out;
        });
    });

    // plan entries; intervals.icu's are read from their .zwo, as the app does
    const planEntries = () => cached('plan', async () => {
        const {entries = []} = await api.get('/me/plan?since=0');
        return entries.filter(e => !e.deleted && e.data).map(e => {
            const entry = {...e.data, id: e.id, updatedAt: e.updatedAt};
            if(entry.origin === 'intervals' && entry.zwo && !(entry.workout?.intervals?.length > 0)) {
                const name = entry.workout?.meta?.name ?? entry.name ?? 'Workout';
                const w = readWorkout(entry.zwo);
                entry.workout = w.intervals.length ? {...w, id: entry.workout?.id ?? `icu-${entry.id}`, meta: {...w.meta, name}} : null;
                entry.name = name;
            }
            return entry;
        }).sort((a, b) => (a.day < b.day ? -1 : a.day > b.day ? 1 : (a.updatedAt ?? 0) - (b.updatedAt ?? 0)));
    });

    // the workout library: built-in, the tests, and the rider's own
    const library = () => cached('library', async () => {
        const own = ((await api.get('/me/workouts?since=0'))?.workouts ?? [])
            .filter(w => !w.deleted && w.data?.intervals).map(w => ({...w.data, id: w.data.id ?? w.id, source: 'own'}));
        const builtin = builtinZwo.map(xml => {
            const w = readWorkout(xml);
            return {...w, id: `builtin-${w.meta.name.toLowerCase().replace(/[^a-z0-9]+/g, '-')}`, source: 'built-in'};
        });
        const tests = protocols().map(w => ({...w, source: 'test'}));
        return [...builtin, ...tests, ...own];
    });

    // --- answers ---

    async function athlete() {
        const [p, th, all, days] = await Promise.all([profile(), thresholds(), summaries(), wellness()]);
        const t = today();
        const ftp = p.ftp > 0 ? p.ftp : null;
        const list = countable(all);
        const model = currentModel({summaries: list, today: t, ftp: ftp ?? 250, typedWprime: p.wprime > 0 ? p.wprime : null, settings: MODEL_SETTINGS});
        const prof = powerProfile({meanMax: model.meanMax, ftp, weight: p.weight, table: MODEL_SETTINGS.table});
        const verdict = readiness({today: t, days, summaries: list, ftp: ftp ?? 250});
        const best = Object.fromEntries(Object.entries(model.meanMax ?? {})
            .map(([d, v]) => [d, r0(num(v?.watts) ? v.watts : v)]).filter(([, w]) => num(w)));
        return {
            today: t,
            ftp_w: ftp, weight_kg: p.weight > 0 ? p.weight : null, wprime_typed_j: p.wprime > 0 ? p.wprime : null,
            threshold_hr_bpm: th,
            rider_model: {
                fit: model.fit.ok ? {cp_w: model.fit.cp, wprime_j: model.fit.wprime, r2: model.fit.r2} : {missing: model.fit.missing},
                in_use: {cp_w: r0(model.effective.cp), wprime_j: r0(model.effective.wprime), source: model.effective.source},
                best_power_90_days_w: best,
            },
            power_profile: prof.needsWeight ? {missing: 'Set your weight in Soigneur for W/kg.'} :
                {rows: prof.rows.map(r => ({duration: r.label, watts: r.watts, w_per_kg: r.wkg, category: r.category})), summary: prof.sentence ?? null, table: prof.table},
            readiness_today: {verdict: verdict.state, reasons: verdict.reasons, form: verdict.signals?.form ?? null,
                              yesterday_tss: verdict.signals?.yesterdayTss ?? null, based_on: verdict.basis ?? null},
        };
    }

    async function listRides({from, to, sport} = {}) {
        const t = today();
        to ??= t;
        from ??= addDays(to, -27);
        checkRange(from, to);
        const [all, plan] = await Promise.all([summaries(), planEntries()]);
        const plannedName = new Map(plan.filter(e => !isGoalEvent(e) && e.rideId).map(e => [e.rideId, e.workout?.meta?.name ?? e.name ?? null]));
        let list = all.filter(s => s.day >= from && s.day <= to);
        const normSport = x => (x === 'running' ? 'run' : x);
        if(sport) list = list.filter(s => normSport(s.sport ?? 'cycling') === normSport(sport));
        const rows = list.map(s => rideRow(s, plannedName.get(s.id)));
        return {
            from, to, count: rows.length,
            rides: rows.slice(-MAX_RIDES),
            ...(rows.length > MAX_RIDES ? {note: `Only the last ${MAX_RIDES} rides; ask for a shorter range.`} : {}),
        };
    }

    // the last cycling ride
    async function latestRideId() {
        const all = countable(await summaries()).filter(isCycling);
        return all.at(-1)?.id ?? null;
    }

    async function rideAnalysis(id) {
        if(id === 'latest') id = await latestRideId();
        const all = await summaries();
        const summary = all.find(s => s.id === id);
        if(!summary) throw new SoigneurError(`No ride with id ${id}. list_rides gives the ids.`);
        const [p, th, plan, lib] = await Promise.all([profile(), thresholds(), planEntries(), library()]);
        let view;
        try {
            view = await api.get(`/me/rides/${encodeURIComponent(id)}/file`, {raw: true});
        } catch(e) {
            return {ride: rideRow(summary), problem: `The ride's file can't be read: ${e.message} The summary above is all there is.`};
        }
        const ride = readRide(view);
        if(!ride.samples.length) return {ride: rideRow(summary), problem: 'The ride\'s file holds no samples.'};

        // as the ride page: the workout written in the ride's file, else the
        // plan's when that's the one ridden, else the library's by id or name
        const workoutPlan = plan.filter(e => !isGoalEvent(e));
        const workout = ride.workout ?? rideWorkout(summary, workoutPlan, lib);
        // the plan entry the ride counts for (as list_rides says)
        const linked = workoutPlan.find(e => e.rideId === id);
        const ftp = summary.ftp > 0 ? summary.ftp : (p.ftp > 0 ? p.ftp : 250);
        const model = currentModel({summaries: countable(all), today: today(), ftp: p.ftp > 0 ? p.ftp : 250,
                                    typedWprime: p.wprime > 0 ? p.wprime : null, settings: MODEL_SETTINGS});
        const eff = model.effective;
        const lthr = (/run/.test(summary.sport ?? '') ? th.running : th.cycling) ?? null;
        const a = analyseRide({
            samples: ride.samples, pauses: ride.pauses ?? [], laps: ride.laps ?? [], workout,
            ftp, weight: p.weight > 0 ? p.weight : 75, wprime: eff.wprime, cp: eff.source === 'model' ? eff.cp : null, lthr,
            summaries: all, day: summary.day, id,
        });

        // this ride's best power against the 90 days before it (other rides)
        const mine = rideCurve(ride.samples);
        const before = meanMaximal(all.filter(s => s.id !== id), summary.day);
        const vs90 = Object.entries(mine).filter(([, w]) => num(w)).map(([d, w]) => {
            const b = before?.[d];
            const best = num(b?.watts) ? b.watts : (num(b) ? b : null);
            return {seconds: Number(d), ride_w: w, best_90_days_w: r0(best), pct_of_best: best > 0 ? r1(w / best * 100) : null};
        });

        const pausedS = (ride.pauses ?? []).reduce((acc, x) => acc + (x.end - x.start), 0);
        // a run: pace, grade-adjusted pace, rTSS, running dynamics and splits
        const tp = th.runningPace > 0 ? th.runningPace : null;
        const r = isRunSport(summary.sport ?? ride.sport) ? analyseRun(ride.samples, {pauses: ride.pauses ?? [], thresholdSpeed: tp ? 1000 / tp : null}) : null;
        const run = r ? {
            distance_m: r.distance, moving_s: r.movingSeconds, pace_s_per_km: r0(r.pace), gap_s_per_km: r0(r.gapPace), ngp_s_per_km: r0(r.ngpPace),
            threshold_pace_s_per_km: tp, rtss: r.rtss, intensity: r.intensity, elevation_gain_m: r.gain, elevation_loss_m: r.loss,
            pace_hr_decoupling_pct: r.decoupling, avg_running_power_w: r.avgPower,
            dynamics: {cadence_spm: r.dynamics.cadence, step_length_m: r.dynamics.stepLength, ground_contact_ms: r.dynamics.stanceTime,
                       gct_balance_left_pct: r.dynamics.stanceBalance, vertical_oscillation_cm: r.dynamics.verticalOscillation, vertical_ratio_pct: r.dynamics.verticalRatio},
            splits: r.splits.map(s => ({km: s.n, distance_m: s.distance, time_s: s.seconds, pace_s_per_km: r0(s.pace), gap_s_per_km: r0(s.gapPace),
                                        avg_hr_bpm: s.avgHr, cadence_spm: s.cadence, gain_m: s.gain, loss_m: s.loss})),
        } : null;
        return {
            ...(run ? {run} : {}),
            ride: rideRow(summary, linked?.workout?.meta?.name ?? linked?.name ?? null),
            ftp_used_w: r0(ftp), threshold_hr_used_bpm: lthr,
            planned_workout: workout ? {name: workout.meta?.name ?? null, duration_s: workoutDuration(workout), steps: stepsOf(workout)} : null,
            moving_s: a.activeSeconds, paused_s: pausedS, laps: (ride.laps ?? []).length,
            np_w: a.np, avg_hr_bpm: a.avgHr,
            intervals_from: a.intervalSource,
            intervals: a.intervals.filter(iv => iv.stats).map(iv => ({
                kind: iv.kind, ...(iv.rep ? {rep: iv.rep} : {}), ...(iv.lap ? {lap: iv.lap} : {}),
                start_s: iv.start, duration_s: iv.stats.duration, target_w: r0(iv.target ?? iv.stats.avgTarget),
                avg_power_w: iv.stats.avgPower, np_w: iv.stats.np, pct_ftp: iv.stats.pctFtp,
                avg_hr_bpm: iv.stats.avgHr, max_hr_bpm: iv.stats.maxHr, avg_cadence_rpm: iv.stats.avgCadence,
                on_target_pct: pct(iv.stats.onTarget), fade_pct: pct(iv.stats.fade), hr_drift_bpm: iv.stats.hrDrift,
            })),
            climbs: (a.climbs ?? []).map(c => ({
                climb: c.climb, category: c.category, start_s: c.start, duration_s: c.stats?.duration ?? null,
                length_m: c.length, gain_m: c.gain, avg_grade_pct: c.avgGrade, max_grade_pct: c.maxGrade,
                at_km: r1(c.startDistance / 1000), vam_m_per_h: c.vam, w_per_kg: c.wkg,
                avg_power_w: c.stats?.avgPower ?? null, np_w: c.stats?.np ?? null, avg_hr_bpm: c.stats?.avgHr ?? null,
                avg_cadence_rpm: c.stats?.avgCadence ?? null, fade_pct: pct(c.stats?.fade),
            })),
            planned_vs_done: a.reps.map(x => ({rep: x.rep, target_w: x.target, done_w: x.done, diff_pct: x.diffPct, planned_s: x.planned, ridden_s: x.duration, status: x.status})),
            efforts: reps(a, ftp).map(x => ({n: x.n, start_s: x.start, duration_s: x.end - x.start, avg_power_w: x.power, target_w: x.target, avg_hr_bpm: x.hr, max_hr_bpm: x.maxHr})),
            hr_recovery_60s: hrRecovery(ride.samples, a, ftp, ride.pauses ?? []).map(x => ({effort: x.n, hr_at_end_bpm: x.hrEnd, hr_60s_later_bpm: x.hr60, drop_bpm: x.drop})),
            wbal: a.wbal ? {lowest_j: a.wbal.min, wprime_j: a.wbal.wprime, cp_w: a.wbal.cp, from: eff.source === 'model' ? 'rider model' : 'FTP and typed W′',
                            matches_burnt: a.wbal.matches.map(m => ({start_s: m.start, duration_s: m.end - m.start, cost_j: m.cost}))} : null,
            power_zones_s: a.powerZones?.map(z => ({zone: z.short, name: z.name, seconds: z.seconds})) ?? null,
            hr_zones_s: a.hrZones?.map(z => ({zone: z.short, name: z.name, seconds: z.seconds})) ?? null,
            best_efforts: a.bests.map(b => ({seconds: b.seconds, watts: b.watts, record: b.record === 'all' ? 'all-time best' : b.record === 'recent' ? 'best in 42 days' : null})),
            ride_vs_last_90_days: vs90,
            decoupling_pct: a.decoupling,
            efficiency_factor: a.ef,
            durability: a.durability.map(d => ({after_kj: d.kj, best_5min_w_after: d.best5, best_20min_w_after: d.best20, best_5min_w_before: d.fresh5, best_20min_w_before: d.fresh20})),
        };
    }

    async function formRows({from, to, forecastDays = 14} = {}) {
        const t = today();
        to ??= t;
        from ??= addDays(t, -41);
        checkRange(from, to);
        const [all, plan, p] = await Promise.all([summaries(), planEntries(), profile()]);
        const list = countable(all);
        const byDay = dailyTss(list);
        const first = list.reduce((a, s) => (s.day && s.day < a ? s.day : a), from < t ? from : t);
        const rows = pmc(byDay, first, t);
        const row = r => ({day: r.day, tss: r0(r.tss), fitness: r1(r.ctl), fatigue: r1(r.atl), form: r1(r.tsb), label: formLabel(r.tsb)});
        const planned = new Map();
        for(const e of plan) {
            if(!isGoalEvent(e) && e.day > t && planStatus(e, t) === 'planned' && e.workout) {
                planned.set(e.day, (planned.get(e.day) ?? 0) + plannedTss(e.workout, p.ftp > 0 ? p.ftp : 250));
            }
        }
        const last = rows.at(-1) ?? {ctl: 0, atl: 0, tsb: 0};
        const rf = raceForecast({today: t, now: last, plannedByDay: planned, plan});
        const days = Math.max(0, Math.min(90, forecastDays));
        return {
            today: t,
            explain: 'fitness = CTL (42-day load), fatigue = ATL (7-day load), form = TSB (yesterday\'s fitness − fatigue). Forecast: from the planned workouts.',
            days: rows.filter(r => r.day >= from && r.day <= to).map(row),
            forecast: days ? forecast(last, planned, t, days).map(row) : [],
            ...(rf ? {
                race_forecast: {
                    goal_id: rf.goal.id, day: rf.goal.day, name: rf.goal.name, priority: rf.goal.priority,
                    days_to_goal: rf.daysToGoal,
                    projected_fitness: r1(rf.projected.ctl), projected_fatigue: r1(rf.projected.atl),
                    projected_form: r1(rf.projected.tsb), label: formLabel(rf.projected.tsb),
                    taper_gain_form: rf.taperGain, status: rf.status, guidance: rf.guidance,
                    assumed_unplanned_weeks: rf.assumedUnplanned,
                },
            } : {}),
        };
    }

    async function progress({weeks = 12} = {}) {
        weeks = Math.max(1, Math.min(52, Math.round(weeks)));
        const t = today();
        const list = countable(await summaries());
        const curve = powerCurve(list, t);
        const eff = efficiency(list);
        const dec = decouplingTrend(list);
        const since = addDays(t, -7 * weeks);
        const effRecent = eff.map((x, i) => ({...x, rolling: eff.rolling[i]})).filter(x => x.day >= since);
        const decRecent = dec.map((x, i) => ({...x, rolling: dec.rolling[i]})).filter(x => x.day >= since);
        const durFor = (kj, duration) => durabilityTrend(list, t, {kj, duration, weeks})
            .filter(w => w.pct !== null)
            .map(w => ({week_of: w.week, watts: w.watts, fresh_90d_w: w.fresh, retained_pct: w.pct, ride: w.from?.name ?? null, day: w.from?.day ?? null}));
        const cmp = weekCompare(list, t);
        const vol = v => ({activities: v.rides, hours: r1(v.hours), tss: r0(v.tss), cycling_kj: r0(v.kj),
            by_sport: Object.fromEntries(Object.entries(v.sports).map(([g, x]) => [g, {activities: x.count, hours: r1(x.hours), tss: r0(x.tss)}]))});
        return {
            today: t,
            weekly_volume: weeklyVolume(list, t, weeks).map(w => ({week_of: w.week, ...vol(w)})),
            this_week_vs_last: {this_week_so_far: vol(cmp.current), last_week_same_days: vol(cmp.previous)},
            intensity_3_zones: polarised(list, t, weeks).map(w => ({week_of: w.week, riding_s: w.seconds, easy_pct: pct(w.easy), middle_pct: pct(w.middle), hard_pct: pct(w.hard)})),
            power_curve_w: curve.windows.map((d, i) => ({seconds: d, last_42_days: r0(curve.recent.watts[i]), all_time: r0(curve.allTime.watts[i]), all_time_day: curve.allTime.from[i]?.day ?? null})),
            ftp_estimate_w: ftpEstimates(list, t, weeks).map(w => ({week_of: w.week, ftp_w: r0(w.ftp), from: w.from ? `${w.from.seconds / 60} min at ${r0(w.from.watts)} W on ${w.from.day}` : null})),
            aerobic_efficiency: {
                explain: 'NP ÷ average heart rate of steady rides (cycling, ≥ 30 min, IF ≤ 0.85); rising = more power for the same heart rate.',
                rides: effRecent.map(x => ({day: x.day, ef: x.ef, rolling_28_days: x.rolling, name: x.name})),
            },
            aerobic_decoupling: {
                explain: 'Power-to-HR drift (%) in the second half vs first half of long steady rides (cycling, ≥ 45 min, first 10 min skipped, VI ≤ 1.10); under 5 % is steady, falling = better endurance.',
                rides: decRecent.map(x => ({day: x.day, decoupling_pct: x.decoupling, rolling_28_days_pct: x.rolling, name: x.name})),
            },
            durability: {
                explain: 'Weekly best 5- and 20-minute power after 1,000 / 2,000 / 3,000 kJ of work, as a share of the 90-day fresh best (% retained).',
                after_1000_kj: {best_5min: durFor(1000, 300), best_20min: durFor(1000, 1200)},
                after_2000_kj: {best_5min: durFor(2000, 300), best_20min: durFor(2000, 1200)},
                after_3000_kj: {best_5min: durFor(3000, 300), best_20min: durFor(3000, 1200)},
            },
            zones: 'easy = Z1–Z2, middle = Z3–Z5, hard = Z6–Z7 (power zones from FTP).',
            running: runningProgress(list, t, weeks),
        };
    }

    // running progress from run summaries (pace-curve fields only where the
    // app has read the run's file; here mostly pace, heart rate and load)
    function runningProgress(list, t, weeks) {
        const since = addDays(t, -7 * weeks);
        const vd = runProgress.vdotTrend(list, t, {weeks});
        const latest = [...vd.points].reverse().find(p => p.vdot !== null)?.vdot ?? null;
        const shape = runProgress.marathonShape(list, t, latest);
        const eff = runProgress.efficiencyTrend(list).filter(p => p.day >= since);
        const load = runProgress.runLoad(list, t, 7 * weeks).filter((r, i, a) => i === a.length - 1 || i % 7 === 6);
        const sp = runProgress.spikes(list, t, 7 * weeks);
        const cs = runProgress.csTrend(list, t, {weeks}).filter(w => w.cs !== null);
        return {
            vdot: {
                explain: 'Jack Daniels VDOT per week: each run\'s pace against its average heart rate (as % of the year\'s max heart rate), duration-weighted over 30 days, corrected by the best all-out run; best_effort = fastest effort (≥ 1 mile) of the 90 days before, as VDOT.',
                max_hr_bpm: vd.hrMax, correction: vd.factor,
                weeks: vd.points.map(p => ({week_of: p.week, vdot: p.vdot, best_effort: p.effort ? {vdot: p.effort.vdot, metres: p.effort.metres, time_s: p.effort.seconds, day: p.effort.day} : null})),
            },
            race_predictions: runProgress.predictions(latest, shape?.shape ?? null).map(p => ({race: p.label, time_s: p.seconds, trained_for_it_pct: p.ready === null ? null : Math.round(p.ready * 100)})),
            marathon_shape: shape ? {pct: Math.round(shape.shape * 100), weekly_km_26w: shape.weeklyKm, weekly_km_target: shape.weeklyTarget, long_runs_pct: Math.round(shape.long * 100), long_run_target_km: shape.longTarget,
                explain: 'After Runalyze: 2/3 weekly km over 26 weeks against VDOT^1.135, 1/3 long runs (> 13 km, last 70 days); 100 % = trained for a marathon, 42.5 % half, 17 % 10 km.'} : null,
            critical_speed: cs.map(w => ({week_of: w.week, pace_s_per_km: w.pace, d_prime_m: w.dprime})),
            efficiency: {
                explain: 'ef = grade-adjusted speed (m/min) ÷ average heart rate; score_pct = heart rate the runs of the 42 days before predict for this pace ÷ actual (> 100 = easier than usual).',
                runs: eff.map(p => ({day: p.day, name: p.name, ef: p.ef, score_pct: p.score, rolling_28_days_score_pct: p.scoreRolling})),
            },
            load: load.map(r => ({day: r.day, run_fitness: r.ctl, run_fatigue: r.atl})),
            distance_spikes: {
                explain: 'Runs more than 10 % longer than the longest run of the 30 days before (Nielsen et al., BJSM: more overuse injuries).',
                runs: sp.runs.filter(r => r.spike).map(r => ({day: r.day, name: r.name, km: r.km, longest_30d_km: r.longest, pct: r.pct})),
                longest_30d_km: sp.longest30, within_10_pct_km: sp.cap,
            },
            consistency: runProgress.consistency(list, t, weeks),
        };
    }

    async function health({from, to} = {}) {
        const t = today();
        to ??= t;
        from ??= addDays(t, -13);
        checkRange(from, to);
        const days = await wellness();
        const rest = restingTrend(days);
        return {
            days: days.filter(d => d.day >= from && d.day <= to).map(d => {
                const range = num(d.hrv) ? hrvRangeOn(d.day, days) : null;
                return {
                    day: d.day,
                    hrv_ms: d.hrv ?? null, hrv_normal_range_ms: range ? {low: range.low, high: range.high, from: range.source} : null,
                    hrv_vs_range: hrvState(d.hrv, range), garmin_hrv_status: d.hrvStatus ?? null,
                    resting_hr_bpm: d.restingHr ?? null,
                    sleep_h: num(d.sleepSeconds) ? r1(d.sleepSeconds / 3600) : null,
                    body_battery: d.bodyBattery ?? null,
                };
            }),
            resting_hr_trend: rest ? {last_bpm: rest.value, avg_30_days_bpm: rest.average, day: rest.day} : null,
            note: 'Nights are filed under the morning\'s date (Garmin).',
        };
    }

    async function plan({from, to} = {}) {
        const t = today();
        from ??= addDays(t, -7);
        to ??= addDays(t, 21);
        checkRange(from, to);
        const [entries, p] = await Promise.all([planEntries(), profile()]);
        const ftp = p.ftp > 0 ? p.ftp : 250;
        const allGoals = goalEventsFromPlan(entries);
        const phases = weeklyPhases(allGoals, from, to)
            .filter(w => w.phase || w.miniTaper || w.goals.length > 0)
            .map(w => ({
                week_of: w.week,
                phase: w.phase,
                label: w.label,
                mini_taper: w.miniTaper,
                weeks_to_goal: w.weeksToGoal,
                target_goal: w.targetGoal ? {id: w.targetGoal.id, day: w.targetGoal.day, name: w.targetGoal.name} : null,
            }));
        return {
            today: t,
            entries: entries.filter(e => !isGoalEvent(e) && e.day >= from && e.day <= to).map(e => ({
                id: e.id, day: e.day, name: e.workout?.meta?.name ?? e.name ?? null,
                status: planStatus(e, t), ride_id: e.rideId ?? null,
                from: e.origin === 'intervals' ? 'intervals.icu' : e.origin === 'ai' ? 'AI' : 'Soigneur',
                planned_tss: e.workout ? r0(plannedTss(e.workout, ftp)) : null,
                duration_s: e.workout ? workoutDuration(e.workout) : null,
                steps: e.workout ? stepsOf(e.workout) : null,
                ...(e.original ? {replaced_by_readiness: true} : {}),
            })),
            goal_events: allGoals.filter(g => g.day >= from).map(g => ({
                id: g.id, day: g.day, name: g.name, priority: g.priority,
                event_type: g.eventType, event_type_label: eventTypeLabel(g.eventType) || null,
                target_duration_s: g.targetDurationS, target_tss: g.targetTss, notes: g.notes,
                days_from_today: daysBetween(t, g.day),
                in_range: g.day <= to,
                from: g.origin === 'ai' ? 'AI' : 'Soigneur',
            })),
            phases,
        };
    }

    async function workouts({query} = {}) {
        const [lib, p] = await Promise.all([library(), profile()]);
        const ftp = p.ftp > 0 ? p.ftp : 250;
        const q = String(query ?? '').trim().toLowerCase();
        const match = w => !q || [w.meta?.name, w.meta?.category, w.meta?.subcategory, w.meta?.description]
            .some(x => String(x ?? '').toLowerCase().includes(q));
        return {
            workouts: lib.filter(match).map(w => ({
                id: w.id, name: w.meta?.name ?? null, from: w.source, category: w.meta?.category ?? null,
                duration_s: workoutDuration(w), planned_tss: r0(plannedTss(w, ftp)),
                description: w.meta?.description ? String(w.meta.description).slice(0, 240) : null,
            })),
        };
    }

    // --- planning (the 'plan' scope of the access key) ---

    const proposals = new Map();          // proposal id → {input, created}
    const PROPOSAL_TTL_MS = 60 * 60 * 1000;
    const MAX_PROPOSALS = 50;
    function pruneProposals() {
        const cutoff = now() - PROPOSAL_TTL_MS;
        for(const [k, v] of proposals) if(v.created < cutoff) proposals.delete(k);
        while(proposals.size >= MAX_PROPOSALS) proposals.delete(proposals.keys().next().value);
    }

    async function planContext() {
        forget();                          // check against what is there now
        const [p, all, entries, lib, days] = await Promise.all([profile(), summaries(), planEntries(), library(), wellness()]);
        const ftp = p.ftp > 0 ? p.ftp : 250;
        const t = today();
        const verdict = readiness({today: t, days, summaries: countable(all), ftp});
        return {today: t, ftp, summaries: all, entries, library: lib, verdict};
    }

    const entryName = e => e?.workout?.meta?.name ?? e?.name ?? 'workout';

    function planEntryData(day, workout, ftp) {
        return {day, workout, rideId: null, origin: 'ai', zwo: writeWorkout(workout, ftp), name: workout.meta?.name ?? null};
    }

    async function putEntry(day, workout, ftp) {
        const id = crypto.randomUUID();
        await api.put(`/me/plan/${encodeURIComponent(id)}`, {data: planEntryData(day, workout, ftp)});
        return id;
    }

    const shaped = (check, ctx) => ({
        passed: check.passed,
        findings: check.findings,
        weeks: check.weeks,
    });

    async function planWorkout({day, workout_id, workout, allow_back_to_back_hard_days = false}) {
        const ctx = await planContext();
        const got = resolveWorkout({workout_id, workout}, ctx.library);
        if(got.error) throw new SoigneurError(got.error);
        const check = checkPlan(ctx, {add: [{day, workout: got.workout}]}, {allowBackToBack: allow_back_to_back_hard_days});
        if(!check.passed) return {planned: false, ...shaped(check, ctx), note: 'Nothing was planned: fix the findings and try again.'};
        const id = await putEntry(day, got.workout, ctx.ftp);
        forget();
        return {planned: true, entry_id: id, day, name: entryName({workout: got.workout}),
                planned_tss: Math.round(plannedTss(got.workout, ctx.ftp)), weeks: check.weeks,
                note: 'It shows in the app\'s plan at the next sync, and goes to intervals.icu when that is connected.'};
    }

    function findEntry(ctx, id) {
        const e = ctx.entries.find(x => x.id === id && !isGoalEvent(x));
        if(!e) throw new SoigneurError(`No planned workout with id ${id} (get_plan gives the ids).`);
        if(planStatus(e, ctx.today) !== 'planned') throw new SoigneurError(`"${entryName(e)}" on ${e.day} is ${planStatus(e, ctx.today)}; only planned workouts (today or later, not ridden) can change.`);
        return e;
    }

    async function setGoalEvent({goal_id, day, name, priority, event_type, target_duration_s, target_tss, notes}) {
        forget();
        const entries = await planEntries();
        let existing = null;
        if(goal_id) {
            existing = entries.find(x => x.id === goal_id && isGoalEvent(x));
            if(!existing) throw new SoigneurError(`No goal event with id ${goal_id} (get_plan gives goal_events).`);
        }
        const targetDay = day ?? existing?.day;
        if(!targetDay) throw new SoigneurError('Give a YYYY-MM-DD day for the goal event.');
        let norm;
        try {
            norm = normalizeGoalEvent({
                name: name ?? existing?.event?.name,
                priority: priority ?? existing?.event?.priority ?? 'A',
                eventType: event_type !== undefined ? event_type : existing?.event?.eventType,
                targetDurationS: target_duration_s !== undefined ? target_duration_s : existing?.event?.targetDurationS,
                targetTss: target_tss !== undefined ? target_tss : existing?.event?.targetTss,
                notes: notes !== undefined ? notes : existing?.event?.notes,
            });
        } catch(e) {
            throw new SoigneurError(e.message);
        }
        const id = existing ? existing.id : crypto.randomUUID();
        const origin = existing?.origin ?? 'ai';
        await api.put(`/me/plan/${encodeURIComponent(id)}`, {
            data: {day: targetDay, kind: 'event', event: norm, workout: null, zwo: null, rideId: null, origin, name: norm.name},
        });
        forget();
        return {
            saved: true,
            goal_id: id,
            day: targetDay,
            name: norm.name,
            priority: norm.priority,
            event_type: norm.eventType,
            target_duration_s: norm.targetDurationS,
            target_tss: norm.targetTss,
            notes: norm.notes,
        };
    }

    async function removeGoalEvent({goal_id}) {
        forget();
        const goals = goalEventsFromPlan(await planEntries());
        const g = goals.find(x => x.id === goal_id);
        if(!g) throw new SoigneurError(`No goal event with id ${goal_id} (get_plan gives goal_events).`);
        await api.delete(`/me/plan/${encodeURIComponent(g.id)}`);
        forget();
        return {removed: true, goal_id: g.id, day: g.day, name: g.name, priority: g.priority};
    }

    async function movePlanned({entry_id, day, allow_back_to_back_hard_days = false}) {
        const ctx = await planContext();
        const e = findEntry(ctx, entry_id);
        const check = checkPlan(ctx, {move: new Map([[e.id, day]])}, {allowBackToBack: allow_back_to_back_hard_days});
        if(!check.passed) return {moved: false, ...shaped(check, ctx), note: 'Nothing was moved: fix the findings and try again.'};
        const {id, updatedAt, ...data} = e;
        await api.put(`/me/plan/${encodeURIComponent(e.id)}`, {data: {...data, day}});
        forget();
        return {moved: true, entry_id: e.id, name: entryName(e), from: e.day, to: day, weeks: check.weeks};
    }

    async function removePlanned({entry_id}) {
        const ctx = await planContext();
        const e = findEntry(ctx, entry_id);
        await api.delete(`/me/plan/${encodeURIComponent(e.id)}`);
        forget();
        return {removed: true, entry_id: e.id, name: entryName(e), day: e.day,
                ...(e.origin === 'intervals' ? {note: 'It was planned on intervals.icu, so it is removed there too.'} : {})};
    }

    // a whole block: checked, stored nowhere until apply_plan
    function resolveProposal(input, ctx) {
        const add = [], problems = [];
        for(const w of input.weeks ?? []) {
            if(weekStart(w.week_of) !== w.week_of) problems.push({rule: 'week', week_of: w.week_of, message: `week_of ${w.week_of} isn't a Monday.`});
            for(const d of w.days ?? []) {
                if(d.day < w.week_of || d.day > addDays(w.week_of, 6)) problems.push({rule: 'week', day: d.day, message: `${d.day} isn't in the week of ${w.week_of}.`});
                const got = resolveWorkout(d, ctx.library);
                if(got.error) { problems.push({rule: 'workout', day: d.day, message: `${d.day}: ${got.error}`}); continue; }
                add.push({day: d.day, workout: got.workout, week_of: w.week_of, focus: w.focus ?? ''});
            }
        }
        return {add, problems};
    }

    async function proposePlan(input) {
        const ctx = await planContext();
        const {add, problems} = resolveProposal(input, ctx);
        const check = checkPlan(ctx, {add}, {allowBackToBack: !!input.allow_back_to_back_hard_days, recovery: true, replacePlanned: !!input.replace_planned});
        const findings = [...problems, ...check.findings];
        const id = 'p-' + crypto.createHash('sha256').update(JSON.stringify(input)).digest('hex').slice(0, 12);
        pruneProposals();
        proposals.set(id, {input, created: now()});
        const days = add.map(a => ({day: a.day, name: a.workout.meta?.name ?? null, planned_tss: Math.round(plannedTss(a.workout, ctx.ftp)),
                                    duration_s: Math.round(a.workout.intervals.reduce((x, iv) => x + iv.duration, 0))}));
        return {
            proposal_id: id, passed: findings.length === 0, findings, goal: input.goal ?? null,
            weeks: check.weeks.map(w => ({...w, focus: (input.weeks ?? []).find(x => x.week_of === w.week_of)?.focus ?? null})),
            days,
            ...(input.replace_planned ? {replaces: ctx.entries.filter(e => !isGoalEvent(e) && e.origin !== 'intervals' && planStatus(e, ctx.today) === 'planned' && add.some(a => a.day === e.day))
                .map(e => ({entry_id: e.id, day: e.day, name: entryName(e)}))} : {}),
            next: findings.length ? 'Fix the findings and propose again; nothing is stored.' :
                'Show the rider this plan. Only when they agree, call apply_plan with this proposal_id.',
        };
    }

    async function applyPlan({proposal_id}) {
        const p = proposals.get(proposal_id);
        if(!p) throw new SoigneurError(`No proposal ${proposal_id} (proposals live until the AI app restarts the server); propose it again.`);
        const ctx = await planContext();
        const {add, problems} = resolveProposal(p.input, ctx);
        const check = checkPlan(ctx, {add}, {allowBackToBack: !!p.input.allow_back_to_back_hard_days, recovery: true, replacePlanned: !!p.input.replace_planned});
        const findings = [...problems, ...check.findings];
        if(findings.length) return {applied: false, findings, note: 'The plan or the rides changed since the proposal; nothing was stored. Propose again.'};
        const toReplace = p.input.replace_planned ?
            ctx.entries.filter(e => !isGoalEvent(e) && e.origin !== 'intervals' && planStatus(e, ctx.today) === 'planned' && add.some(a => a.day === e.day)) : [];
        const replaced = toReplace.map(e => ({day: e.day, name: entryName(e)}));
        const toPut = add.map(a => ({id: crypto.randomUUID(), day: a.day, name: a.workout.meta?.name ?? null, data: planEntryData(a.day, a.workout, ctx.ftp)}));
        if(typeof api.post === 'function') {
            await api.post('/me/plan/batch', {
                remove: toReplace.map(e => e.id),
                put: toPut.map(({id, data}) => ({id, data})),
            });
        } else {
            for(const e of toReplace) await api.delete(`/me/plan/${encodeURIComponent(e.id)}`);
            for(const item of toPut) await api.put(`/me/plan/${encodeURIComponent(item.id)}`, {data: item.data});
        }
        const planned = toPut.map(({id, day, name}) => ({entry_id: id, day, name}));
        proposals.delete(proposal_id);
        forget();
        return {applied: true, planned, replaced,
                note: 'The workouts show in the app\'s plan at the next sync, and go to intervals.icu when that is connected.'};
    }

    // the ride's comments: the rider's notes, a coach's and earlier AI analyses
    async function rideComments(id) {
        if(id === 'latest') id = await latestRideId();
        const summary = (await summaries()).find(s => s.id === id);
        if(!summary) throw new SoigneurError(`No ride with id ${id}. list_rides gives the ids.`);
        const {comments = []} = await api.get(`/me/comments?ride=${encodeURIComponent(id)}`);
        return {ride_id: id, day: summary.day, name: summary.name ?? null,
                comments: comments.map(c => ({author: c.author?.name ?? null, role: c.role, at: new Date(c.createdAt).toISOString(), text: c.text}))};
    }

    // an analysis written on the ride, shown to the rider (and their coaches) marked AI
    async function addRideComment(id, text) {
        if(id === 'latest') id = await latestRideId();
        const summary = (await summaries()).find(s => s.id === id);
        if(!summary) throw new SoigneurError(`No ride with id ${id}. list_rides gives the ids.`);
        if(typeof api.post !== 'function') throw new SoigneurError('This server can\'t write comments.');
        const {comment} = await api.post('/me/comments', {day: summary.day, rideId: id, text});
        return {stored: true, ride_id: id, day: summary.day, comment_id: comment?.id ?? null};
    }

    return {athlete, listRides, rideAnalysis, latestRideId, formRows, progress, health, plan, workouts, forget, rideComments, addRideComment,
            planWorkout, movePlanned, removePlanned, setGoalEvent, removeGoalEvent, proposePlan, applyPlan,
            // for the write tools
            summaries, planEntries, library, profile};
}

function checkRange(from, to) {
    if(from > to) throw new SoigneurError(`'from' (${from}) is after 'to' (${to}).`);
    if(daysBetween(from, to) > MAX_RANGE_DAYS) throw new SoigneurError(`At most ${MAX_RANGE_DAYS} days at once.`);
}

export { createApi, createSoigneur, SoigneurError, stepsOf, foldRepeats, localDay };
