//
// DAFT.fit's own check of what an AI wants to plan, before anything is stored.
// The same input always gives the same findings: no clock, no randomness.
//
//   steps      30–200 % FTP, with a duration; at most 6 h a day
//   day        not in the past, not over a year ahead; one workout a day; not
//              over a ridden day or an intervals.icu workout, nor over another
//              planned workout unless replacing
//   ramp       fitness (CTL) rising at most 8 a week in the forecast
//   recovery   at least every 4th week easier: at most 75 % of the hardest of
//              the 3 before it. Weeks already ridden or planned count too
//   rest       at least one day without training each week
//   hard-days  no two days above 90 TSS in a row, unless the rider allows it
//   base       in a base week (from the goal event, or named so) at least 75 %
//              of the riding in Z1–Z2 (up to 75 % FTP)
//   readiness  no hard workout today when today's verdict isn't 'ready'
//
// Steps without a power target still load the rider: free riding counts as
// 65 % FTP, an all-out effort (the tests) as 105 %.
//

import { planStatus } from '../training/plan.js';
import { isGoalEvent, goalEventsFromPlan, phaseForWeek } from '../training/season.js';
import { dailyTss, pmc, forecast } from '../training/load.js';
import { isHard } from '../training/readiness.js';
import { countable, isCycling } from '../training/merge.js';
import { addDays, daysBetween, weekStart } from '../training/dates.js';

const RULES_VERSION = 1;                   // part of a proposal's handle: raise it when a rule changes
const LIMITS = Object.freeze({
    minPct: 30, maxPct: 200, maxDayS: 6 * 3600, aheadDays: 366,
    rampPerWeek: 8, hardDayTss: 90, baseEasyShare: 0.75, easyPct: 75,
    recoveryEvery: 4, recoveryShare: 0.75,
});
const FREE_RIDE = 0.65, ALL_OUT = 1.05;
const WATTS_FROM = 10;                     // as plan.js: 10 and up is watts, below is relative to FTP
const EPS = 1e-9;

const r0 = x => Math.round(x);
const r1 = x => Math.round(x * 10) / 10;

// --- one workout -------------------------------------------------------------------

/** [{duration, target (share of FTP) | null, load (share of FTP counted), allOut}] */
function stepsOf(workout, ftp) {
    return (workout?.intervals ?? []).flatMap(iv => (iv.steps?.length ? iv.steps : [iv]).map(s => {
        const duration = Number.isFinite(s.duration) ? s.duration : (iv.steps?.length > 1 ? NaN : iv.duration);
        const power = Number.isFinite(s.power) ? s.power : iv.power;
        const target = Number.isFinite(power) && !(Number.isFinite(s.slope) && !(power > 0)) ? (power >= WATTS_FROM ? power / ftp : power) : null;
        const allOut = target === null && (!!s.effort || s.slope > 0);
        return {duration, target, allOut, load: target ?? (allOut ? ALL_OUT : FREE_RIDE)};
    }));
}

const durationOf = (workout, ftp = 250) => stepsOf(workout, ftp).reduce((a, s) => a + (s.duration > 0 ? s.duration : 0), 0);
const loadOf = (workout, ftp) => stepsOf(workout, ftp).reduce((a, s) => a + (s.duration > 0 ? s.duration : 0) * s.load * s.load / 36, 0);
const hard = (workout, ftp) => isHard(workout, ftp) || stepsOf(workout, ftp).some(s => s.allOut);

function workoutProblems(workout, ftp) {
    const steps = stepsOf(workout, ftp);
    const out = [];
    if(!steps.length) out.push('it has no steps');
    if(steps.some(s => !(s.duration > 0))) out.push('a step has no duration');
    if(steps.some(s => s.target !== null && s.target * 100 < LIMITS.minPct - EPS)) out.push(`a step is under ${LIMITS.minPct} % FTP (use free_ride for coasting)`);
    if(steps.some(s => s.target !== null && s.target * 100 > LIMITS.maxPct + EPS)) out.push(`a step is over ${LIMITS.maxPct} % FTP`);
    return out;
}

// --- the weeks -----------------------------------------------------------------------

/** load and training per day: rides up to today, the plan from today (from tomorrow when today is ridden) */
function calendar(ctx, entries, add) {
    const {today, ftp} = ctx;
    const rides = countable(ctx.summaries ?? []).filter(s => s.day <= today);
    const ridden = new Set(rides.map(s => s.day));
    const past = dailyTss(rides);
    const planned = new Map(), workouts = new Map(), training = new Set(ridden);
    const put = (day, workout) => {
        if(day < today || (day === today && ridden.has(today))) return;
        training.add(day);
        if(!workout) return;
        planned.set(day, (planned.get(day) ?? 0) + loadOf(workout, ftp));
        workouts.set(day, [...(workouts.get(day) ?? []), workout]);
    };
    for(const e of entries) {
        if(isGoalEvent(e)) put(e.day, null);
        else if(planStatus(e, today) === 'planned') put(e.day, e.workout);
    }
    for(const a of add) put(a.day, a.workout);
    const isPast = day => day < today || (day === today && ridden.has(today));
    const tss = day => (isPast(day) ? past.get(day) : planned.get(day)) ?? 0;
    return {
        rides, ridden, planned, workouts, training, tss, past,
        weekTss: w => Array.from({length: 7}, (_, i) => tss(addDays(w, i))).reduce((a, b) => a + b, 0),
    };
}

/** fitness (CTL) at the end of a day, from the rides and then the plan */
function fitness(ctx, cal, until) {
    const {today} = ctx;
    const yesterday = addDays(today, -1);
    const first = cal.rides.reduce((a, s) => (s.day < a ? s.day : a), today);
    const rows = first <= yesterday ? pmc(cal.past, first, yesterday) : [];
    const last = rows.at(-1) ?? {ctl: 0, atl: 0};
    const ahead = new Map(cal.planned);
    if(cal.ridden.has(today)) ahead.set(today, cal.past.get(today) ?? 0);
    const next = forecast(last, ahead, yesterday, Math.max(1, daysBetween(yesterday, until)));
    const ctl = new Map([...rows, ...next].map(r => [r.day, r.ctl]));
    return day => ctl.get(day) ?? 0;       // before the first ride: none
}

/** findings per week, each with how bad it is (worse: higher) */
function weekFindings(ctx, cal, weeks, focusOf) {
    const {ftp} = ctx;
    const out = [], rows = [];
    const ctl = fitness(ctx, cal, addDays(weeks.at(-1), 6));
    const goals = goalEventsFromPlan(ctx.entries ?? []);

    // easier weeks, counted from the first ride
    const easier = w => cal.weekTss(w) <= LIMITS.recoveryShare * Math.max(...[1, 2, 3].map(k => cal.weekTss(addDays(w, -7 * k)))) + EPS;
    let run = 0;
    for(let w = addDays(weeks[0], -7), k = 0; k < 60 && !easier(w); w = addDays(w, -7), k++) run++;

    for(const w of weeks) {
        const days = Array.from({length: 7}, (_, i) => addDays(w, i));
        const start = ctl(addDays(w, -1)), end = ctl(days[6]), gain = end - start;
        const phase = phaseForWeek(goals, w).phase ?? null;
        rows.push({week_of: w, phase, tss: r0(cal.weekTss(w)), fitness_start: r1(start), fitness_end: r1(end), fitness_change: r1(gain)});

        if(gain > LIMITS.rampPerWeek + EPS) {
            out.push({rule: 'ramp', week_of: w, worse: gain, message: `Week of ${w}: fitness +${r1(gain)}, more than ${LIMITS.rampPerWeek} a week; lower that week's TSS by about ${Math.ceil((gain - LIMITS.rampPerWeek) * 42)}.`});
        }
        if(days.every(d => cal.training.has(d))) out.push({rule: 'rest', week_of: w, worse: 0, message: `Week of ${w} has no day without training; make one a rest day.`});

        run = easier(w) ? 0 : run + 1;
        if(run >= LIMITS.recoveryEvery) {
            out.push({rule: 'recovery', week_of: w, worse: cal.weekTss(w), message: `Week of ${w} would be week ${run} in a row without an easier one; at least every ${LIMITS.recoveryEvery}th week is a recovery week, at most ${r0(LIMITS.recoveryShare * 100)} % of the TSS of the hardest of the 3 weeks before it.`});
            run = 0;                       // the weeks after it are judged as if this one were fixed
        }

        if(phase === 'base' || /\bbase\b/i.test(focusOf(w))) {
            let easy = 0, all = 0;
            for(const d of days) for(const x of cal.workouts.get(d) ?? []) for(const s of stepsOf(x, ftp)) {
                if(!(s.duration > 0)) continue;
                all += s.duration;
                if(s.load * 100 <= LIMITS.easyPct + EPS) easy += s.duration;
            }
            for(const s of cal.rides) {
                if(s.day < w || s.day > days[6] || !isCycling(s) || !Array.isArray(s.zoneSeconds)) continue;
                all += s.zoneSeconds.reduce((a, b) => a + (b ?? 0), 0);
                easy += (s.zoneSeconds[0] ?? 0) + (s.zoneSeconds[1] ?? 0);
            }
            if(all && easy / all < LIMITS.baseEasyShare - EPS) {
                out.push({rule: 'base', week_of: w, worse: 1 - easy / all, message: `Week of ${w} is a base week but only ${Math.floor(easy / all * 100)} % of its riding is in Z1–Z2 (up to ${LIMITS.easyPct} % FTP); at least ${LIMITS.baseEasyShare * 100} %. Plan the easy rides first, or make this one easier.`});
            }
        }
    }
    return {findings: out, rows};
}

// --- the check -------------------------------------------------------------------------
//
// ctx: {today, ftp, summaries, entries (the plan, with goal events), ready (today's verdict is 'ready')}
// change: {add: [{day, workout, week_of?, focus?}], move: {entry_id: day}}
// opts: {allowBackToBack, replacePlanned}

/** the open workouts on these days that a replacing plan takes the place of (never intervals.icu's) */
const replacedBy = (ctx, add) => (ctx.entries ?? []).filter(e => !isGoalEvent(e) && e.origin !== 'intervals' &&
    planStatus(e, ctx.today) === 'planned' && add.some(a => a.day === e.day));

function checkPlan(ctx, {add = [], move = {}}, {allowBackToBack = false, replacePlanned = false} = {}) {
    const {today, ftp} = ctx;
    const findings = [];
    const moved = id => Object.prototype.hasOwnProperty.call(move, id);
    const before = ctx.entries ?? [];
    const gone = new Set(replacePlanned ? replacedBy(ctx, add).map(e => e.id) : []);
    const after = before.filter(e => !gone.has(e.id)).map(e => (moved(e.id) ? {...e, day: move[e.id]} : e));
    const touched = [...new Set([...add.map(a => a.day), ...Object.values(move)])].sort();
    if(!touched.length) return {passed: true, findings, weeks: []};
    const cal = calendar(ctx, after, add);
    const nameOf = e => e.workout?.meta?.name ?? e.name ?? 'a workout';

    // the workouts and the days they go on
    for(const a of add) for(const p of workoutProblems(a.workout, ftp)) findings.push({rule: 'steps', day: a.day, message: `${a.day} (${a.workout?.meta?.name ?? 'workout'}): ${p}.`});
    for(const day of touched) {
        const say = (rule, message) => findings.push({rule, day, message});
        if(day < today) { say('day', `${day} is in the past.`); continue; }
        if(daysBetween(today, day) > LIMITS.aheadDays) { say('day', `${day} is more than a year ahead.`); continue; }
        if(cal.ridden.has(day)) say('day', `${day} already has a ride; plan another day.`);
        const here = after.filter(e => e.day === day && !isGoalEvent(e) && !moved(e.id) && planStatus(e, today) === 'planned');
        const icu = here.filter(e => e.origin === 'intervals'), other = here.filter(e => e.origin !== 'intervals');
        if(icu.length) say('day', `${day} has "${nameOf(icu[0])}" planned on intervals.icu, which DAFT.fit doesn't overwrite; plan another day, or the rider changes it on intervals.icu.`);
        if(other.length) say('day', `${day} already has ${other.map(e => `"${nameOf(e)}" (${e.id})`).join(', ')} planned; choose another day, or remove it first.`);
        if(add.filter(a => a.day === day).length + Object.values(move).filter(d => d === day).length > 1) say('day', `${day} gets more than one workout; plan at most one a day.`);
        const seconds = (cal.workouts.get(day) ?? []).reduce((a, w) => a + durationOf(w, ftp), 0);
        if(seconds > LIMITS.maxDayS) say('steps', `${day} has ${r1(seconds / 3600)} h planned; at most ${LIMITS.maxDayS / 3600} h a day.`);
    }
    // without sound days and steps the weeks can't be worked out
    if(findings.some(f => f.rule === 'steps' || /past|year ahead/.test(f.message))) return {passed: false, findings, weeks: []};

    if(touched.includes(today) && !ctx.ready && (cal.workouts.get(today) ?? []).some(w => hard(w, ftp))) {
        findings.push({rule: 'readiness', day: today, message: 'Today\'s readiness doesn\'t allow a hard workout: plan it on another day, or ride something easy.'});
    }

    if(!allowBackToBack) {
        const pairs = new Set(touched.flatMap(d => [addDays(d, -1), d]));
        for(const a of [...pairs].sort()) {
            const b = addDays(a, 1);
            if(cal.tss(a) > LIMITS.hardDayTss && cal.tss(b) > LIMITS.hardDayTss) {
                findings.push({rule: 'hard-days', day: b, message: `${a} (${r0(cal.tss(a))} TSS) and ${b} (${r0(cal.tss(b))} TSS) are both above ${LIMITS.hardDayTss} TSS; put an easier day between them, or ask the rider whether back-to-back hard days are fine.`});
            }
        }
    }

    // every week from the first one touched to the end of the plan: what the
    // change touches must be right; further on, only what it made wrong counts
    const weeks = [];
    const lastDay = [...touched, ...cal.planned.keys()].sort().at(-1);
    for(let w = weekStart(touched[0]); w <= lastDay; w = addDays(w, 7)) weeks.push(w);
    const focusOf = w => String(add.find(a => weekStart(a.day) === w && a.focus)?.focus ?? '');
    const now = weekFindings(ctx, cal, weeks, focusOf);
    const was = new Map(weekFindings(ctx, calendar(ctx, before, []), weeks, () => '').findings.map(f => [`${f.rule}|${f.week_of}`, f.worse]));
    const added = new Set(add.map(a => weekStart(a.day)));
    for(const {worse, ...f} of now.findings) {
        const old = was.get(`${f.rule}|${f.week_of}`);
        if(added.has(f.week_of) || old === undefined || worse > old + 0.05) findings.push(f);
    }
    const changed = new Set(touched.map(d => weekStart(d)));
    return {passed: findings.length === 0, findings, weeks: now.rows.filter(r => changed.has(r.week_of))};
}

export { checkPlan, replacedBy, workoutProblems, loadOf, durationOf, LIMITS, RULES_VERSION };
