//
// The read tools for AI apps: the rider's training as the app shows it, worked
// out with the app's own modules. Reads only through `source`, never writes:
//
//   today()            the rider's day
//   profile()          {ftp, weight, wprime, model (rider model settings)}
//   thresholds()       {cycling, running, runningPace}
//   summaries(), planEntries(), wellnessDays(), rideFile(id), intervalChoice(id)
//                      as history gives them
//   library()          the workouts, each with a lasting id and its source
//

import { readRide } from '../training/fit-records.js';
import { countable, isCycling } from '../training/merge.js';
import { dailyTss, pmc, forecast, formLabel, raceForecast } from '../training/load.js';
import { plannedTss, planStatus } from '../training/plan.js';
import { isGoalEvent, goalEventsFromPlan, weeklyPhases, eventTypeLabel } from '../training/season.js';
import { weeklyVolume, weekCompare, powerCurve, ftpEstimates } from '../training/progress.js';
import { readiness } from '../training/readiness.js';
import * as runProgress from '../training/run-progress.js';
import { currentModel, powerProfile, meanMaximal } from '../training/rider-model.js';
import { hrvRangeOn, hrvState, restingTrend, sortedDays } from '../training/wellness.js';
import { addDays, daysBetween } from '../training/dates.js';
import { analyseRide } from '../analysis/ride.js';
import { analyseRun, isRunSport } from '../analysis/run.js';
import { rideWorkout } from '../analysis/ride-workout.js';
import { reps, hrRecovery, rideCurve, efficiency, decouplingTrend, durabilityTrend, polarised } from '../analysis/insights.js';
import { CoachError } from './error.js';
import { num, r0, r1, pct, text, rideRow, stepsOf, workoutDuration } from './format.js';

const MAX_RANGE_DAYS = 400;
const MAX_RIDES = 200;

const ftpOf = p => (p.ftp > 0 ? p.ftp : 250);

// the checks are here too, not only in the MCP server: anything with a key can
// talk to the app's socket
function checkDay(day, name = 'day') {
    const ok = typeof day === 'string' && /^\d{4}-\d{2}-\d{2}$/.test(day) && Number.isFinite(Date.parse(`${day}T00:00:00Z`)) &&
        new Date(`${day}T00:00:00Z`).toISOString().slice(0, 10) === day;
    if(!ok) throw new CoachError(`${name} must be a real calendar day as YYYY-MM-DD.`);
    return day;
}

function checkRange(from, to) {
    checkDay(from, 'from');
    checkDay(to, 'to');
    if(from > to) throw new CoachError(`from (${from}) is after to (${to}).`);
    if(daysBetween(from, to) > MAX_RANGE_DAYS) throw new CoachError(`At most ${MAX_RANGE_DAYS} days at a time; ask for a shorter range.`);
}

function whole(x, min, max, name) {
    if(!Number.isInteger(x) || x < min || x > max) throw new CoachError(`${name} must be a whole number from ${min} to ${max}.`);
    return x;
}

const SOURCE_FIELDS = {hrv: 'hrv', restingHr: 'resting_hr', sleepSeconds: 'sleep', bodyBattery: 'body_battery', stress: 'stress', weight: 'weight'};
const sourcesOf = d => Object.fromEntries(Object.entries(SOURCE_FIELDS).filter(([k]) => typeof d.sources?.[k] === 'string').map(([k, name]) => [name, d.sources[k]]));

function createReadTools(source) {
    const today = () => source.today();
    const profile = async () => source.profile();
    const thresholds = async () => source.thresholds();
    const summaries = () => source.summaries();
    const planEntries = () => source.planEntries();
    const library = () => source.library();
    const wellness = async () => sortedDays(await source.wellnessDays());

    // without the health scope: readiness from the training load alone, worked
    // out without the health data, so nothing of it shows through
    async function athlete(_args, {scopes}) {
        const [p, th, all, days] = await Promise.all([profile(), thresholds(), summaries(), scopes.includes('health') ? wellness() : null]);
        const t = today();
        const ftp = p.ftp > 0 ? p.ftp : null;
        const list = countable(all);
        const model = currentModel({summaries: list, today: t, ftp: ftpOf(p), typedWprime: p.wprime > 0 ? p.wprime : null, settings: p.model});
        const prof = powerProfile({meanMax: model.meanMax, ftp, weight: p.weight, table: p.model.table});
        const byLoad = readiness({today: t, days: [], summaries: list, ftp: ftpOf(p)});
        const full = days ? readiness({today: t, days, summaries: list, ftp: ftpOf(p)}) : null;
        const best = Object.fromEntries(Object.entries(model.meanMax ?? {})
            .map(([d, v]) => [d, r0(num(v?.watts) ? v.watts : v)]).filter(([, w]) => num(w)));
        return {
            today: t,
            ftp_w: ftp, weight_kg: p.weight > 0 ? p.weight : null, wprime_typed_j: p.wprime > 0 ? p.wprime : null,
            threshold_hr_bpm: {cycling: th.cycling ?? null, running: th.running ?? null},
            threshold_pace_running_s_per_km: th.runningPace > 0 ? r0(th.runningPace) : null,
            running_model: runningModel(list, t),
            shoes: shoesOf(await source.shoes?.()),
            bikes: bikesOf(await source.bikes?.()),
            rider_model: {
                fit: model.fit.ok ? {cp_w: model.fit.cp, wprime_j: model.fit.wprime, r2: model.fit.r2} : {missing: model.fit.missing},
                in_use: {cp_w: r0(model.effective.cp), wprime_j: r0(model.effective.wprime), source: model.effective.source},
                best_power_90_days_w: best,
            },
            power_profile: prof.needsWeight ? {missing: 'Set your weight in DAFT.fit for W/kg.'} :
                {rows: prof.rows.map(r => ({duration: r.label, watts: r.watts, w_per_kg: r.wkg, category: r.category})), summary: prof.sentence ?? null, table: prof.table},
            readiness_from_training_load: {verdict: byLoad.state, form: byLoad.signals.form, yesterday_tss: byLoad.signals.yesterdayTss},
            ...(full ? {readiness_today: {verdict: full.state, reasons: full.reasons, based_on: full.basis === 'health' ? 'health data and training load' : 'training load only: no health data from last night'}} :
                {note: 'This key may not read health data: readiness is from the training load alone.'}),
        };
    }

    // critical speed and D′ from the 6 weeks' best grade-adjusted efforts, and
    // running CP from one device's running power (shown only: load is on pace)
    function runningModel(list, t) {
        const curve = runProgress.paceCurve(list, t);
        const points = curve.durations.map((seconds, i) => ({seconds, speed: curve.recent[i]?.speed ?? null})).filter(p => p.speed !== null);
        const cs = runProgress.criticalSpeed(points);
        const cp = runProgress.runningCp(list, t);
        return {
            critical_speed: cs ? {pace_s_per_km: cs.pace, speed_m_s: cs.cs, d_prime_m: cs.dprime} : {missing: runProgress.csMissing(points) ?? 'The efforts give no plausible critical speed yet.'},
            running_cp: num(cp.cp) ? {cp_w: cp.cp, wprime_j: cp.wprime, device: cp.device, runs: cp.runs} : {missing: cp.missing},
            note: 'Running load (rTSS) is from pace against the threshold pace, never from running power.',
        };
    }

    // running shoes and how far they ran (read only: AI apps never change them)
    function shoesOf(report) {
        return (report ?? []).map(r => ({name: r.shoe.name, brand: r.shoe.brand ?? null, km: r1(r.metres / 1000), retire_km: r1(r.retireMeters / 1000),
            runs: r.runs, is_default: !!r.shoe.isDefault, retired: r.shoe.retiredAt ?? null, warning: r.warning}));
    }

    // bikes, how far and long they rode and when they are due a service (read only)
    function bikesOf(report) {
        return (report ?? []).map(r => ({name: r.bike.name, type: r.bike.type, km: r1(r.km), hours: r1(r.hours), rides: r.rides,
            is_default: !!r.bike.isDefault, retired: r.bike.retiredAt ?? null, service_km: r.serviceKm ?? null,
            since_service_km: r.serviceKm ? r1(r.sinceService) : null, warning: r.warning}));
    }

    async function listRides({from, to, sport} = {}) {
        const t = today();
        to ??= t;
        from ??= addDays(to, -27);
        checkRange(from, to);
        const [all, plan] = await Promise.all([summaries(), planEntries()]);
        const plannedName = new Map(plan.filter(e => !isGoalEvent(e) && e.rideId).map(e => [e.rideId, e.workout?.meta?.name ?? e.name ?? null]));
        let list = all.filter(s => s.day >= from && s.day <= to);
        const normSport = x => (x === 'running' ? 'run' : String(x).toLowerCase());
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
        if(typeof id !== 'string' || !id) throw new CoachError('Give a ride_id from list_rides, or "latest".');
        if(id === 'latest') id = await latestRideId();
        if(!id) throw new CoachError('There are no cycling rides yet.');
        const all = await summaries();
        const summary = all.find(s => s.id === id);
        if(!summary) throw new CoachError(`No ride with id ${id.slice(0, 80)}. list_rides gives the ids.`);
        const [p, th, plan, lib, choice, file] = await Promise.all([
            profile(), thresholds(), planEntries(), library(), source.intervalChoice(id), source.rideFile(id)]);
        const notes = text(summary.notes, 2000);
        const aiNotes = (summary.aiNotes ?? []).map(n => ({written: new Date(n.at).toISOString(), text: n.text}));
        const noted = {...(notes ? {rider_notes: notes} : {}), ...(aiNotes.length ? {ai_notes: aiNotes} : {})};
        const only = problem => ({ride: rideRow(summary), ...noted, problem});
        if(!file?.view) return only('This ride\'s file is not on this computer; the summary is all there is.');
        let ride;
        try { ride = readRide(file.view); } catch(e) { return only('This ride\'s file can\'t be read; the summary is all there is.'); }
        if(!ride.samples.length) return only('This ride\'s file holds no samples; the summary is all there is.');

        // as the ride page: the workout written in the ride's file, else the
        // plan's when that's the one ridden, else the library's by id or name
        const workoutPlan = plan.filter(e => !isGoalEvent(e));
        const workout = ride.workout ?? rideWorkout(summary, workoutPlan, lib);
        // the plan entry the ride counts for (as list_rides says)
        const linked = workoutPlan.find(e => e.rideId === id);
        const ftp = summary.ftp > 0 ? summary.ftp : ftpOf(p);
        const model = currentModel({summaries: countable(all), today: today(), ftp: ftpOf(p), typedWprime: p.wprime > 0 ? p.wprime : null, settings: p.model});
        const eff = model.effective;
        const lthr = (/run/.test(summary.sport ?? '') ? th.running : th.cycling) ?? null;
        // a run: pace, grade-adjusted pace, rTSS, running dynamics and splits
        const tp = th.runningPace > 0 ? th.runningPace : null;
        const r = isRunSport(summary.sport ?? ride.sport) ? analyseRun(ride.samples, {pauses: ride.pauses ?? [], thresholdSpeed: tp ? 1000 / tp : null}) : null;
        const a = analyseRide({
            samples: ride.samples, pauses: ride.pauses ?? [], laps: ride.laps ?? [], workout,
            ftp, weight: p.weight > 0 ? p.weight : 75, wprime: eff.wprime, cp: eff.source === 'model' ? eff.cp : null, lthr,
            summaries: all, day: summary.day, id, gap: r?.series?.gap ?? null, choice,
        });

        // this ride's best power against the 90 days before it (other rides)
        const mine = rideCurve(ride.samples, {run: !!r, pauses: ride.pauses ?? []});
        const before = meanMaximal(all.filter(s => s.id !== id), summary.day);
        const vs90 = Object.entries(mine).filter(([, w]) => num(w)).map(([d, w]) => {
            const b = before?.[d];
            const best = num(b?.watts) ? b.watts : (num(b) ? b : null);
            return {seconds: Number(d), ride_w: w, best_90_days_w: r0(best), pct_of_best: best > 0 ? r1(w / best * 100) : null};
        });

        const pausedS = (ride.pauses ?? []).reduce((acc, x) => acc + (x.end - x.start), 0);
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
            ride: rideRow(summary, linked?.workout?.meta?.name ?? linked?.name ?? null),
            ...noted,
            ...(run ? {run} : {}),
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

    async function formRows({from, to, forecast_days = 14} = {}) {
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
                planned.set(e.day, (planned.get(e.day) ?? 0) + plannedTss(e.workout, ftpOf(p)));
            }
        }
        const last = rows.at(-1) ?? {ctl: 0, atl: 0, tsb: 0};
        const rf = raceForecast({today: t, now: last, plannedByDay: planned, plan});
        const days = whole(forecast_days, 0, 90, 'forecast_days');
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
        weeks = whole(weeks, 1, 52, 'weeks');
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
    // best GAP, plain pace and running power per duration, the 42 days before
    function curveOf(list, t) {
        const gap = runProgress.paceCurve(list, t), pace = runProgress.paceCurve(list, t, {field: 'bestPace'}), power = runProgress.paceCurve(list, t, {field: 'bestRunPower'});
        const sec = v => (v?.speed > 0 ? Math.round(1000 / v.speed) : null);
        return gap.durations.map((d, i) => ({duration_s: d, gap_s_per_km: sec(gap.recent[i]), pace_s_per_km: sec(pace.recent[i]), power_w: power.recent[i] ? Math.round(power.recent[i].speed) : null}))
            .filter(r => r.gap_s_per_km !== null || r.pace_s_per_km !== null || r.power_w !== null);
    }

    function runningProgress(list, t, weeks) {
        const since = addDays(t, -7 * weeks);
        const vd = runProgress.vdotTrend(list, t, {weeks});
        const latest = [...vd.points].reverse().find(p => p.vdot !== null)?.vdot ?? null;
        const shape = runProgress.marathonShape(list, t, latest);
        const eff = runProgress.efficiencyTrend(list).filter(p => p.day >= since);
        const load = runProgress.runLoad(list, t, 7 * weeks).filter((r, i, a) => i === a.length - 1 || i % 7 === 6);
        const sp = runProgress.spikes(list, t, 7 * weeks);
        const steady = runProgress.consistency(list, t, weeks);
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
            best_efforts_42_days: curveOf(list, t),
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
            consistency: {
                weeks: steady.weeks, weeks_with_a_run: steady.weeksRun, runs_per_week: steady.perWeek, longest_break_days_90d: steady.longestBreak,
                days_since_last_run: steady.sinceLast, weeks_in_a_row: steady.streak,
            },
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
                    hrv_vs_range: hrvState(d.hrv, range), hrv_status: text(d.hrvStatus, 40),
                    resting_hr_bpm: d.restingHr ?? null,
                    sleep_h: num(d.sleepSeconds) ? r1(d.sleepSeconds / 3600) : null,
                    sleep_score: d.sleepScore ?? null, body_battery: d.bodyBattery ?? null, stress: d.stress ?? null,
                    spo2_pct: d.spo2 ?? null, weight_kg: d.weight ?? null, vo2max: d.vo2max ?? null,
                    sources: sourcesOf(d),
                };
            }),
            resting_hr_trend: rest ? {last_bpm: rest.value, avg_30_days_bpm: rest.average, day: rest.day} : null,
            note: 'Nights are filed under the morning\'s date. Sources: manual (typed by the rider), garmin or intervals (intervals.icu).',
        };
    }

    async function plan({from, to} = {}) {
        const t = today();
        from ??= addDays(t, -7);
        to ??= addDays(t, 21);
        checkRange(from, to);
        const [entries, p] = await Promise.all([planEntries(), profile()]);
        const ftp = ftpOf(p);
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
                from: e.origin === 'intervals' ? 'intervals.icu' : e.origin === 'ai' ? 'AI' : 'DAFT.fit',
                planned_tss: e.workout ? r0(plannedTss(e.workout, ftp)) : null,
                duration_s: e.workout ? workoutDuration(e.workout) : null,
                steps: e.workout ? stepsOf(e.workout) : null,
                ...(e.original ? {replaced_by_readiness: true} : {}),
            })),
            goal_events: allGoals.filter(g => g.day >= from).map(g => ({
                id: g.id, day: g.day, name: g.name, priority: g.priority,
                event_type: g.eventType, event_type_label: eventTypeLabel(g.eventType) || null,
                target_duration_s: g.targetDurationS, target_tss: g.targetTss, notes: text(g.notes, 500),
                days_from_today: daysBetween(t, g.day),
                in_range: g.day <= to,
                from: g.origin === 'ai' ? 'AI' : 'DAFT.fit',
            })),
            phases,
        };
    }

    async function workouts({query} = {}) {
        const [lib, p] = await Promise.all([library(), profile()]);
        const ftp = ftpOf(p);
        const q = String(query ?? '').trim().toLowerCase();
        const match = w => !q || [w.meta?.name, w.meta?.category, w.meta?.subcategory, w.meta?.description]
            .some(x => String(x ?? '').toLowerCase().includes(q));
        return {
            workouts: lib.filter(match).map(w => ({
                id: w.id, name: text(w.meta?.name), from: w.source, category: w.meta?.category ?? null,
                duration_s: workoutDuration(w), planned_tss: r0(plannedTss(w, ftp)),
                description: w.meta?.description ? String(w.meta.description).slice(0, 240) : null,
            })),
        };
    }

    return {
        get_athlete: athlete,
        list_rides: listRides,
        get_ride_analysis: a => rideAnalysis(a.ride_id),
        get_form: formRows,
        get_progress: progress,
        get_health: health,
        get_plan: plan,
        list_workouts: workouts,
    };
}

export { createReadTools, checkDay, ftpOf };
