//
// The planning tools for AI apps. Every change is checked first (plan-check.js)
// and written in one go, or not at all. They can add, move and remove planned
// workouts and nothing else; `source` has no other way to write:
//
//   planRevision()                 a text that changes when the plan does
//   changePlan({revision, add, move, remove})
//                                  all of it at once; false when the plan is no
//                                  longer at that revision (nothing is written)
//
// propose_plan and apply_plan remember nothing in between. The handle is
// p1.<what was proposed>.<what it was checked against>, each a SHA-256 (128
// bits of it); apply_plan gets the proposal again and works both out anew. It
// shows that this is the plan that was checked. It is not a signature: what
// protects the rider is the key's scope and the check, which runs again.
//

import { plannedTss, planStatus } from '../training/plan.js';
import { isGoalEvent } from '../training/season.js';
import { readiness } from '../training/readiness.js';
import { countable } from '../training/merge.js';
import { addDays, weekStart } from '../training/dates.js';
import { CoachError } from './error.js';
import { checkDay } from './read.js';
import { resolveWorkout } from './describe.js';
import { checkPlan, replacedBy, durationOf, RULES_VERSION } from './plan-check.js';

const MAX_WEEKS = 16;
const CHANGED = 'The plan changed while this was being worked out; nothing was stored. Look at get_plan and try again.';
const ON_INTERVALS = 'With intervals.icu connected, it goes there at the next sync.';

/** JSON with sorted keys, so equal things give equal text */
function canonical(v) {
    if(Array.isArray(v)) return `[${v.map(canonical).join(',')}]`;
    if(v && typeof v === 'object') return `{${Object.keys(v).filter(k => v[k] !== undefined).sort().map(k => `${JSON.stringify(k)}:${canonical(v[k])}`).join(',')}}`;
    return JSON.stringify(v ?? null);
}

async function sha(value) {
    const hash = await globalThis.crypto.subtle.digest('SHA-256', new TextEncoder().encode(canonical(value)));
    return [...new Uint8Array(hash).subarray(0, 16)].map(b => b.toString(16).padStart(2, '0')).join('');
}

const nameOf = e => e?.workout?.meta?.name ?? e?.name ?? 'Workout';
const flag = (x, name) => {
    if(x !== undefined && typeof x !== 'boolean') throw new CoachError(`${name} must be true or false.`);
    return x === true;
};

function createWriteTools(source) {
    // one at a time: each checks against what the one before it left
    let last = Promise.resolve();
    const oneAtATime = fn => (...args) => {
        const run = last.then(() => fn(...args));
        last = run.catch(() => {});
        return run;
    };

    async function context() {
        const revision = await source.planRevision();     // first: a change after this is noticed
        const [p, summaries, entries, library, days] = await Promise.all([
            source.profile(), source.summaries(), source.planEntries(), source.library(), source.wellnessDays()]);
        if(!(p.ftp > 0)) throw new CoachError('Set the FTP in DAFT.fit first: workouts are planned as a share of it.');
        const today = source.today();
        const verdict = readiness({today, days, summaries: countable(summaries), ftp: p.ftp});
        return {today, ftp: p.ftp, summaries, entries, library, revision, ready: verdict.state === 'ready'};
    }

    async function store(ctx, change) {
        if(!await source.changePlan({revision: ctx.revision, ...change})) throw new CoachError(CHANGED);
    }

    function openEntry(ctx, id) {
        const e = ctx.entries.find(x => x.id === id && !isGoalEvent(x));
        if(!e) throw new CoachError(`No planned workout with id ${String(id).slice(0, 80)}; get_plan gives the ids.`);
        const status = planStatus(e, ctx.today);
        if(status !== 'planned') throw new CoachError(`"${nameOf(e)}" on ${e.day} is ${status}; only workouts still to be ridden can change.`);
        if(e.origin === 'intervals') throw new CoachError(`"${nameOf(e)}" on ${e.day} was planned on intervals.icu; the rider changes it there.`);
        return e;
    }

    async function planWorkout({day, workout_id, workout, allow_back_to_back_hard_days}) {
        checkDay(day);
        const allowBackToBack = flag(allow_back_to_back_hard_days, 'allow_back_to_back_hard_days');
        const ctx = await context();
        const w = resolveWorkout({workout_id, workout}, ctx.library);
        const check = checkPlan(ctx, {add: [{day, workout: w}]}, {allowBackToBack});
        if(!check.passed) return {planned: false, findings: check.findings, weeks: check.weeks, note: 'Nothing was planned: fix the findings and try again.'};
        const id = `ai-${globalThis.crypto.randomUUID()}`;
        await store(ctx, {add: [{id, day, workout: {...w, id}}]});
        return {planned: true, entry_id: id, day, name: nameOf({workout: w}), planned_tss: Math.round(plannedTss(w, ctx.ftp)), weeks: check.weeks, note: ON_INTERVALS};
    }

    async function movePlanned({entry_id, day, allow_back_to_back_hard_days}) {
        checkDay(day);
        const allowBackToBack = flag(allow_back_to_back_hard_days, 'allow_back_to_back_hard_days');
        const ctx = await context();
        const e = openEntry(ctx, entry_id);
        if(e.day === day) return {moved: true, entry_id: e.id, name: nameOf(e), from: day, to: day, note: 'It was on that day already.'};
        const check = checkPlan(ctx, {move: {[e.id]: day}}, {allowBackToBack});
        if(!check.passed) return {moved: false, findings: check.findings, weeks: check.weeks, note: 'Nothing was moved: fix the findings and try again.'};
        await store(ctx, {move: [{id: e.id, day}]});
        return {moved: true, entry_id: e.id, name: nameOf(e), from: e.day, to: day, weeks: check.weeks, note: ON_INTERVALS};
    }

    async function removePlanned({entry_id}) {
        const ctx = await context();
        const e = openEntry(ctx, entry_id);
        await store(ctx, {remove: [e.id]});
        return {removed: true, entry_id: e.id, name: nameOf(e), day: e.day, note: ON_INTERVALS};
    }

    // --- a whole block ---

    /** the proposal, checked field by field, its workouts filled in */
    function resolveProposal(input, library) {
        const {goal, weeks} = input ?? {};
        if(typeof goal !== 'string' || !goal.trim() || goal.length > 300) throw new CoachError('goal says in at most 300 characters what the block is for.');
        if(!Array.isArray(weeks) || !weeks.length || weeks.length > MAX_WEEKS) throw new CoachError(`weeks must be 1 to ${MAX_WEEKS} weeks.`);
        const add = [];
        for(const w of weeks) {
            checkDay(w?.week_of, 'week_of');
            if(weekStart(w.week_of) !== w.week_of) throw new CoachError(`week_of ${w.week_of} isn't a Monday.`);
            if(weeks.filter(x => x?.week_of === w.week_of).length > 1) throw new CoachError(`The week of ${w.week_of} is there twice.`);
            if(typeof w.focus !== 'string' || w.focus.length > 60) throw new CoachError(`Give the week of ${w.week_of} a focus of at most 60 characters.`);
            if(!Array.isArray(w.days) || w.days.length > 7) throw new CoachError(`The week of ${w.week_of} has at most 7 days.`);
            for(const d of w.days) {
                checkDay(d?.day);
                if(d.day < w.week_of || d.day > addDays(w.week_of, 6)) throw new CoachError(`${d.day} isn't in the week of ${w.week_of}.`);
                add.push({day: d.day, week_of: w.week_of, focus: w.focus, workout: resolveWorkout(d, library)});
            }
        }
        if(!add.length) throw new CoachError('The block has no workouts.');
        return {
            goal: goal.trim(), add: add.sort((a, b) => (a.day < b.day ? -1 : a.day > b.day ? 1 : 0)),
            opts: {
                allowBackToBack: flag(input.allow_back_to_back_hard_days, 'allow_back_to_back_hard_days'),
                replacePlanned: flag(input.replace_planned, 'replace_planned'),
            },
        };
    }

    const inputHash = p => sha(p);
    const basisHash = ctx => sha({
        rules: RULES_VERSION, rider: source.rider(), today: ctx.today, ftp: ctx.ftp, ready: ctx.ready, plan: ctx.revision,
        rides: countable(ctx.summaries).map(s => [s.id, s.day, Math.round((s.tss ?? 0) * 10)]).sort((a, b) => (String(a[0]) < String(b[0]) ? -1 : 1)),
    });
    const entryId = (handle, day) => `ai-${handle.replace(/^p1\.|\./g, '').slice(0, 64)}-${day}`;

    async function proposePlan(input) {
        const ctx = await context();
        const p = resolveProposal(input, ctx.library);
        const check = checkPlan(ctx, {add: p.add}, p.opts);
        const focus = new Map(p.add.map(a => [a.week_of, a.focus]));
        return {
            passed: check.passed,
            proposal_id: check.passed ? `p1.${await inputHash(p)}.${await basisHash(ctx)}` : null,
            findings: check.findings,
            goal: p.goal,
            weeks: check.weeks.map(w => ({...w, focus: focus.get(w.week_of) ?? null})),
            days: p.add.map(a => ({day: a.day, name: nameOf(a), planned_tss: Math.round(plannedTss(a.workout, ctx.ftp)), duration_s: Math.round(durationOf(a.workout, ctx.ftp))})),
            replaces: p.opts.replacePlanned ? replacedBy(ctx, p.add).map(e => ({entry_id: e.id, day: e.day, name: nameOf(e)})) : [],
            note: check.passed ?
                'Nothing is stored yet. Show the rider this plan. Only when they agree, call apply_plan with the same proposal and this proposal_id.' :
                'Nothing is stored. Fix the findings and propose again.',
        };
    }

    async function applyPlan({proposal, proposal_id}) {
        const handle = /^p1\.([0-9a-f]{32})\.([0-9a-f]{32})$/.exec(typeof proposal_id === 'string' ? proposal_id : '');
        if(!handle) throw new CoachError('proposal_id is not one propose_plan gave. Propose the plan first.');
        const ctx = await context();
        const p = resolveProposal(proposal, ctx.library);
        if(await inputHash(p) !== handle[1]) throw new CoachError('This is not the plan that was proposed under this proposal_id; nothing was stored. Propose the changed plan again and show it to the rider.');

        const planned = p.add.map(a => ({entry_id: entryId(proposal_id, a.day), day: a.day, name: nameOf(a)}));
        // the same call again (an answer that got lost): it is there already
        const there = new Set(ctx.entries.map(e => e.id));
        if(planned.every(x => there.has(x.entry_id))) return {applied: true, already: true, planned, replaced: [], findings: [], note: 'This plan was stored before; nothing changed.'};

        if(await basisHash(ctx) !== handle[2]) throw new CoachError('The rides, the plan, the FTP, the readiness or the day changed since this was proposed; nothing was stored. Propose it again.');
        const check = checkPlan(ctx, {add: p.add}, p.opts);
        if(!check.passed) return {applied: false, planned: [], replaced: [], findings: check.findings, note: 'The plan doesn\'t pass the check; nothing was stored.'};

        const replaced = p.opts.replacePlanned ? replacedBy(ctx, p.add) : [];
        await store(ctx, {
            remove: replaced.map(e => e.id),
            add: p.add.map((a, i) => ({id: planned[i].entry_id, day: a.day, workout: {...a.workout, id: planned[i].entry_id}})),
        });
        return {applied: true, planned, replaced: replaced.map(e => ({entry_id: e.id, day: e.day, name: nameOf(e)})), findings: [], note: ON_INTERVALS};
    }

    return {
        plan_workout: oneAtATime(planWorkout),
        move_planned: oneAtATime(movePlanned),
        remove_planned: oneAtATime(removePlanned),
        propose_plan: proposePlan,
        apply_plan: oneAtATime(applyPlan),
    };
}

export { createWriteTools, canonical };
