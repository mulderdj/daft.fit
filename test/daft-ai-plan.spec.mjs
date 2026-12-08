// The plan check, rule by rule, and the planning tools for AI apps.
import test from 'node:test';
import assert from 'node:assert/strict';
import { Client, InMemoryTransport } from '@modelcontextprotocol/client';
import contract from '../electron/ai-contract.cjs';
import { checkPlan, workoutProblems } from '../src/coach/plan-check.js';
import { buildWorkout, resolveWorkout } from '../src/coach/describe.js';
import { createWriteTools, canonical } from '../src/coach/write.js';
import { createNoteTools } from '../src/coach/notes.js';
import { CoachError } from '../src/coach/error.js';
import { addDays } from '../src/training/dates.js';
import { createServer } from '../server/mcp/server.mjs';
import { rider, VO2, TODAY } from './ai-coach-fixture.mjs';

const { allow, OUTPUT, TOOLS, assertNoSecrets } = contract;

// --- the check ------------------------------------------------------------------------

const MON = '2026-11-30';                          // TODAY is the Thursday before it
const ride = (seconds, power) => ({ meta: { name: 'W' }, intervals: [{ duration: seconds, steps: [{ duration: seconds, power }] }] });
/** one step at 60 % FTP (Z2) that gives this TSS */
const easy = (tss) => ride(tss * 36 / 0.36, 0.6);
/** one step at FTP that gives this TSS */
const hard = (tss) => ride(tss * 36, 1);
const entry = (id, day, workout, extra = {}) => ({ id, day, workout, rideId: null, origin: 'auuki', ...extra });
/** a rider with this TSS on every day of the 120 before today, so fitness is about that */
function ctx({ daily = 50, entries = [], rest = {} } = {}) {
  const summaries = Array.from({ length: 120 }, (_, i) => ({ id: `s${i}`, day: addDays(TODAY, -1 - i), start: 1, sport: 'cycling', duration: 3600, tss: daily }));
  return { today: TODAY, ftp: 200, summaries, entries, ready: true, ...rest };
}
const rules = (r) => [...new Set(r.findings.map((f) => f.rule))].sort();
const has = (r, rule) => r.findings.some((f) => f.rule === rule);

test('steps: 30 to 200 % FTP, with a duration', () => {
  const problems = (p, s = 600) => workoutProblems(ride(s, p), 200).length;
  assert.deepEqual([0.29, 0.3, 2, 2.01].map((p) => problems(p)), [1, 0, 0, 1]);
  assert.deepEqual([59, 60, 400, 402].map((w) => problems(w)), [1, 0, 0, 1]);          // watts
  assert.equal(problems(1, 0), 1);
  assert.equal(workoutProblems({ intervals: [] }, 200).length, 1);
  assert.equal(workoutProblems({ intervals: [{ duration: 600, steps: [{ duration: 600, slope: 0, power: 0 }] }] }, 200).length, 0);   // free ride
  assert.ok(has(checkPlan(ctx(), { add: [{ day: MON, workout: ride(600, 2.5) }] }), 'steps'));
});

test('day: at most 6 h, over everything that day', () => {
  const at = (s) => has(checkPlan(ctx({ daily: 150 }), { add: [{ day: MON, workout: ride(s, 0.5) }] }), 'steps');
  assert.equal(at(21600), false);
  assert.equal(at(21601), true);
});

test('days: not in the past, not over a year ahead, one workout a day', () => {
  const day = (d, c = ctx()) => checkPlan(c, { add: [{ day: d, workout: easy(30) }] });
  assert.match(day(addDays(TODAY, -1)).findings[0].message, /in the past/);
  assert.equal(day(TODAY).passed, true);
  assert.equal(has(day(addDays(TODAY, 366)), 'day'), false);
  assert.match(day(addDays(TODAY, 367)).findings[0].message, /year ahead/);
  assert.match(checkPlan(ctx(), { add: [{ day: MON, workout: easy(20) }, { day: MON, workout: easy(20) }] }).findings[0].message, /more than one/);
});

test('ownership: ridden days, other workouts and intervals.icu entries are left alone', () => {
  const add = [{ day: MON, workout: easy(30) }];
  const mine = ctx({ entries: [entry('a', MON, easy(30))] });
  assert.match(checkPlan(mine, { add }).findings[0].message, /already has/);
  assert.equal(checkPlan(mine, { add }, { replacePlanned: true }).passed, true);
  const icu = ctx({ entries: [entry('i', MON, easy(30), { origin: 'intervals' })] });
  for (const replacePlanned of [false, true]) assert.match(checkPlan(icu, { add }, { replacePlanned }).findings[0].message, /intervals\.icu/);
  const ridden = ctx();
  ridden.summaries.push({ id: 'now', day: TODAY, start: 1, sport: 'cycling', duration: 3600, tss: 40 });
  assert.match(checkPlan(ridden, { add: [{ day: TODAY, workout: easy(20) }] }).findings[0].message, /already has a ride/);
});

test('ramp: fitness rises at most 8 a week', () => {
  const week = (tss) => checkPlan(ctx({ daily: 50 }), { add: [0, 2, 4, 5].map((i) => ({ day: addDays(MON, i), workout: easy(tss) })) }, { allowBackToBack: true });
  const ok = week(100), far = week(210);
  assert.equal(has(ok, 'ramp'), false);
  assert.equal(has(far, 'ramp'), true);
  assert.ok(far.weeks[0].fitness_change > 8);
  // at the limit itself: the check and the number it reports agree
  for (let t = 100; t <= 215; t += 5) {
    const r = week(t);
    if (Math.abs(r.weeks[0].fitness_change - 8) > 0.06) assert.equal(has(r, 'ramp'), r.weeks[0].fitness_change > 8, String(t));
  }
});

test('recovery: at least every 4th week is easier, weeks already ridden count', () => {
  const weeks = (tss) => tss.flatMap((t, w) => [1, 3, 5].map((i) => ({ day: addDays(MON, 7 * w + i), workout: easy(t / 3) })));
  const first = ctx({ daily: 0 });
  first.summaries = [];
  assert.equal(has(checkPlan(first, { add: weeks([150, 155, 160]) }), 'recovery'), false);
  assert.equal(has(checkPlan(first, { add: weeks([150, 155, 160, 165]) }), 'recovery'), true);
  assert.equal(has(checkPlan(first, { add: weeks([150, 155, 160, 120]) }), 'recovery'), false);       // 75 %
  assert.equal(has(checkPlan(first, { add: weeks([150, 155, 160, 123]) }), 'recovery'), true);
  // three weeks ridden before it: the next one is the fourth, and one workout too many is enough
  const c = { ...ctx(), today: MON, summaries: [-21, -14, -7].flatMap((w) => [1, 3, 5].map((i) => ({ id: `${w}${i}`, day: addDays(MON, w + i), start: 1, sport: 'cycling', duration: 3600, tss: 50 }))) };
  c.entries = [1, 3].map((i) => entry(`p${i}`, addDays(MON, i), easy(50)));
  const one = (tss) => has(checkPlan(c, { add: [{ day: addDays(MON, 5), workout: easy(tss) }] }), 'recovery');
  assert.equal(one(12), false);
  assert.equal(one(50), true);
});

test('rest: a day without training each week', () => {
  const days = (n) => checkPlan(ctx(), { add: Array.from({ length: n }, (_, i) => ({ day: addDays(MON, i), workout: easy(30) })) });
  assert.equal(has(days(6), 'rest'), false);
  assert.equal(has(days(7), 'rest'), true);
});

test('hard days: no two above 90 TSS in a row, unless the rider allows it', () => {
  const two = (a, b, opts) => has(checkPlan(ctx({ daily: 60 }), { add: [{ day: MON, workout: easy(a) }, { day: addDays(MON, 1), workout: easy(b) }] }, opts), 'hard-days');
  assert.equal(two(91, 91), true);
  assert.equal(two(90, 120), false);
  assert.equal(two(91, 91, { allowBackToBack: true }), false);
  // also against what was ridden yesterday
  const c = ctx({ daily: 95 });
  assert.equal(has(checkPlan(c, { add: [{ day: TODAY, workout: easy(95) }] }), 'hard-days'), true);
});

test('base: at least 75 % in Z1–Z2, whatever the AI calls the week', () => {
  const mix = (hardS, easyS) => ({ meta: { name: 'M' }, intervals: [{ duration: hardS, steps: [{ duration: hardS, power: 0.9 }] }, { duration: easyS, steps: [{ duration: easyS, power: 0.6 }] }] });
  const at = (h, c, focus) => has(checkPlan(c, { add: [{ day: MON, workout: mix(h, 3600 - h), focus }] }), 'base');
  const goal = { id: 'g', day: addDays(MON, 7 * 11), kind: 'event', event: { name: 'Fondo', priority: 'A' }, workout: null, rideId: null };
  assert.equal(at(900, ctx(), 'Base 1'), false);
  assert.equal(at(901, ctx(), 'Base 1'), true);
  assert.equal(at(1800, ctx(), 'build'), false);
  assert.equal(at(1800, ctx({ entries: [goal] }), 'build'), true);                  // the goal event says base
});

test('readiness: nothing hard today unless ready, and no health reasons', () => {
  const c = ctx({ rest: { ready: false } });
  const r = checkPlan(c, { add: [{ day: TODAY, workout: hard(60) }] });
  assert.ok(has(r, 'readiness'));
  assert.doesNotMatch(JSON.stringify(r), /HRV|sleep|heart/i);
  assert.equal(has(checkPlan(c, { add: [{ day: TODAY, workout: easy(30) }] }), 'readiness'), false);
  assert.equal(has(checkPlan(c, { add: [{ day: MON, workout: hard(60) }] }), 'readiness'), false);
  assert.equal(has(checkPlan(ctx(), { add: [{ day: TODAY, workout: hard(60) }] }), 'readiness'), false);
});

test('the same input gives the same findings, and the input is left as it was', () => {
  const c = ctx({ entries: [entry('a', MON, easy(30))] });
  const change = { add: [{ day: MON, workout: hard(100) }, { day: addDays(MON, 1), workout: hard(100) }] };
  const before = JSON.stringify([c, change]);
  assert.deepEqual(checkPlan(c, change), checkPlan(c, change));
  assert.equal(JSON.stringify([c, change]), before);
  assert.ok(rules(checkPlan(c, change)).includes('day'));
});

// --- described workouts --------------------------------------------------------------

test('a described workout: steps, repeats, ramps and free riding', () => {
  const w = buildWorkout({ name: ' 4×4 ', steps: [
    { duration_s: 600, power_pct_from: 45, power_pct_to: 75 },
    { repeat: 4, steps: [{ duration_s: 240, power_pct: 110, cadence_rpm: 95 }, { duration_s: 180, power_pct: 50 }] },
    { duration_s: 300, free_ride: true }] });
  assert.equal(w.meta.name, '4×4');
  assert.equal(w.meta.duration, 600 + 4 * 420 + 300);
  assert.equal(w.intervals.length, 10);
  assert.equal(w.intervals[0].steps.reduce((a, s) => a + s.duration, 0), 600);
  assert.deepEqual([w.intervals[0].steps[0].power, w.intervals[0].steps.at(-1).power], [0.45, 0.75]);
  for (const steps of [[], [{}], [{ duration_s: 60 }], [{ duration_s: 60, power_pct: '90' }], [{ duration_s: 60, power_pct: 90, free_ride: true }], [{ repeat: 1.5, steps: [{ duration_s: 60, power_pct: 90 }] }], [null]]) {
    assert.throws(() => buildWorkout({ name: 'x', steps }), CoachError, JSON.stringify(steps));
  }
  const many = { repeat: 50, steps: Array(20).fill({ duration_s: 1, power_pct: 90 }) };
  assert.throws(() => buildWorkout({ name: 'x', steps: [many, many] }), /more than 1000/);
  assert.throws(() => resolveWorkout({}, []), /either/);
  assert.throws(() => resolveWorkout({ workout_id: 'nope' }, []), /No workout with id nope/);
});

// --- the tools ------------------------------------------------------------------------

function setup() {
  const r = rider();
  const tools = createWriteTools(r.planner);
  const ask = async (tool, args) => {
    const raw = JSON.parse(JSON.stringify(await tools[tool](args, { scopes: ['read', 'plan'] })));
    const out = allow(OUTPUT[tool], raw, ['read', 'plan']);
    assert.deepEqual(out, raw, `${tool}: a field is missing in ai-contract.cjs`);
    assertNoSecrets(out);
    return out;
  };
  return { r, ask };
}
const EASY = { name: 'Easy hour', steps: [{ duration_s: 3600, power_pct: 60 }] };
const block = (extra = {}) => ({
  goal: 'A gentle week',
  weeks: [{ week_of: MON, focus: 'base', days: [{ day: MON, workout: EASY }, { day: addDays(MON, 2), workout: EASY }] }],
  ...extra,
});
const open = (r) => r.plan.filter((e) => !e.deleted).map((e) => e.id);

test('plan, move and remove one workout', async () => {
  const { r, ask } = setup();
  const made = await ask('plan_workout', { day: MON, workout: EASY });
  assert.deepEqual([made.planned, made.name, made.planned_tss], [true, 'Easy hour', 36]);
  assert.equal(r.plan.at(-1).origin, 'ai');
  assert.equal((await ask('move_planned', { entry_id: made.entry_id, day: addDays(MON, 1) })).to, addDays(MON, 1));
  assert.equal((await ask('remove_planned', { entry_id: made.entry_id })).removed, true);
  assert.deepEqual(open(r), ['p-done', 'p-next']);
  assert.equal((await ask('plan_workout', { day: MON, workout_id: 'w-own' })).planned, true);
});

test('a failed check writes nothing and says what to change', async () => {
  const { r, ask } = setup();
  const out = await ask('plan_workout', { day: '2026-11-28', workout: EASY });
  assert.equal(out.planned, false);
  assert.match(out.findings[0].message, /already has/);
  assert.equal((await ask('move_planned', { entry_id: 'p-next', day: '2026-11-01' })).moved, false);
  assert.equal(r.writes, 0);
});

test('ridden, missed, intervals.icu and goal entries can\'t be moved or removed', async () => {
  const { r, ask } = setup();
  r.plan.push(entry('missed', '2026-11-20', VO2), entry('icu', MON, VO2, { origin: 'intervals' }),
    { id: 'goal', day: '2027-03-01', kind: 'event', event: { name: 'Fondo', priority: 'A' }, workout: null, rideId: null });
  for (const [id, why] of [['p-done', /is done/], ['missed', /is missed/], ['icu', /intervals\.icu/], ['goal', /No planned workout/], ['nope', /No planned workout/], [undefined, /No planned workout/]]) {
    await assert.rejects(ask('remove_planned', { entry_id: id }), why);
    await assert.rejects(ask('move_planned', { entry_id: id, day: addDays(MON, 3) }), why);
  }
  assert.equal(r.writes, 0);
});

test('no FTP: no planning', async () => {
  const { r, ask } = setup();
  r.profile_.ftp = 0;
  await assert.rejects(ask('plan_workout', { day: MON, workout: EASY }), /Set the FTP/);
});

test('propose stores nothing and gives the same handle each time; apply stores it once', async () => {
  const { r, ask } = setup();
  const a = await ask('propose_plan', block());
  assert.equal(a.passed, true, JSON.stringify(a.findings));
  assert.match(a.proposal_id, /^p1\.[0-9a-f]{32}\.[0-9a-f]{32}$/);
  assert.equal((await ask('propose_plan', block())).proposal_id, a.proposal_id);
  assert.equal(r.writes, 0);
  // another process, another order of keys: the same plan
  const again = createWriteTools(r.planner);
  const { weeks, goal } = block();
  const done = await again.apply_plan({ proposal: { weeks, goal }, proposal_id: a.proposal_id });
  assert.equal(done.applied, true);
  assert.deepEqual(done.planned.map((x) => x.day), [MON, addDays(MON, 2)]);
  assert.equal(r.writes, 1);
  const retry = await ask('apply_plan', { proposal: block(), proposal_id: a.proposal_id });
  assert.deepEqual([retry.applied, retry.already, r.writes], [true, true, 1]);
});

test('apply refuses a changed, unknown or stale proposal, and writes nothing', async () => {
  const { r, ask } = setup();
  const { proposal_id } = await ask('propose_plan', block());
  for (const changed of [
    block({ goal: 'Another goal' }), block({ allow_back_to_back_hard_days: true }), block({ replace_planned: true }),
    { ...block(), weeks: [{ ...block().weeks[0], days: [{ day: MON, workout: { ...EASY, steps: [{ duration_s: 3600, power_pct: 61 }] } }] }] },
  ]) await assert.rejects(ask('apply_plan', { proposal: changed, proposal_id }), /not the plan that was proposed/);
  for (const bad of ['', undefined, 'p1.x.y', {}, proposal_id + '0']) await assert.rejects(ask('apply_plan', { proposal: block(), proposal_id: bad }), /Propose the plan first/);
  const forged = proposal_id.replace(/[0-9a-f]{32}$/, '0'.repeat(32));
  await assert.rejects(ask('apply_plan', { proposal: block(), proposal_id: forged }), /changed since/);

  const stale = async (change) => {
    const s = setup();
    const p = await s.ask('propose_plan', block());
    change(s.r);
    await assert.rejects(s.ask('apply_plan', { proposal: block(), proposal_id: p.proposal_id }), /changed since/);
    assert.equal(s.r.writes, 0);
  };
  await stale((x) => { x.profile_ = { ...x.profile_, ftp: 210 }; });
  await stale((x) => { x.day = addDays(TODAY, 1); });
  await stale((x) => { x.plan[1].day = '2026-11-29'; });
  await stale((x) => { x.rides.push({ ...x.rides[0], id: 'new', day: '2026-11-22', start: 1 }); });
  assert.equal(r.writes, 0);
});

test('a failing proposal gets no handle', async () => {
  const { ask } = setup();
  const p = block();
  p.weeks[0].days[0] = { day: MON, workout: { name: 'Too hard', steps: [{ duration_s: 60, power_pct: 250 }] } };
  const out = await ask('propose_plan', p);
  assert.deepEqual([out.passed, out.proposal_id], [false, null]);
  await assert.rejects(ask('propose_plan', { ...block(), weeks: [{ week_of: addDays(MON, 1), focus: '', days: [] }] }), /isn't a Monday/);
  await assert.rejects(ask('propose_plan', { ...block(), weeks: [{ week_of: MON, focus: 'base', days: [{ day: addDays(MON, 8), workout: EASY }] }] }), /isn't in the week/);
});

test('replacing takes the rider\'s own workouts on those days, and says which', async () => {
  const { r, ask } = setup();
  r.plan.push(entry('old', MON, VO2));
  assert.equal((await ask('propose_plan', block())).passed, false);
  const proposal = block({ replace_planned: true });
  const p = await ask('propose_plan', proposal);
  assert.deepEqual(p.replaces.map((x) => x.entry_id), ['old']);
  await ask('apply_plan', { proposal, proposal_id: p.proposal_id });
  assert.ok(!open(r).includes('old') && open(r).includes('p-next'));
});

test('two calls at once: the second sees what the first did', async () => {
  const { r, ask } = setup();
  const both = await Promise.all([ask('plan_workout', { day: MON, workout: EASY }), ask('plan_workout', { day: MON, workout: EASY })]);
  assert.deepEqual(both.map((x) => x.planned), [true, false]);
  const p = await ask('propose_plan', { ...block(), weeks: [{ ...block().weeks[0], days: [{ day: addDays(MON, 2), workout: EASY }] }] });
  const proposal = { ...block(), weeks: [{ ...block().weeks[0], days: [{ day: addDays(MON, 2), workout: EASY }] }] };
  const twice = await Promise.all([1, 2].map(() => ask('apply_plan', { proposal, proposal_id: p.proposal_id })));
  assert.deepEqual(twice.map((x) => !!x.already), [false, true]);
  assert.equal(r.writes, 2);
});

test('the plan changes between the check and the write: nothing is stored', async () => {
  const { r, ask } = setup();
  const library = r.planner.library;
  r.planner.library = async () => { r.plan[1].day = '2026-11-29'; return library(); };
  await assert.rejects(ask('plan_workout', { day: MON, workout: EASY }), /changed while/);
  assert.equal(r.writes, 0);
});

test('canonical JSON doesn\'t depend on the order of keys', () => {
  assert.equal(canonical({ b: 1, a: [{ d: undefined, c: null }] }), canonical({ a: [{ c: null }], b: 1 }));
});

test('add_ride_note: adds to a ride, and refuses an unknown ride, an empty or long note, a key and a full ride', async () => {
  const added = [];
  const r = await rider();
  const { add_ride_note: add } = createNoteTools({ summaries: r.source.summaries, assertNoSecrets, addNote: async (id, text) => (added.length < 2 ? (added.push([id, text]), { id: 'n' }) : null) });
  const out = allow(OUTPUT.add_ride_note, await add({ ride_id: 'r-vo2', text: '  Even reps. ' }), ['read', 'notes']);
  assert.deepEqual([out.added, out.ride_id, added], [true, 'r-vo2', [['r-vo2', 'Even reps.']]]);
  await add({ ride_id: 'latest', text: 'x' });
  for (const bad of [{ ride_id: 'nope', text: 'x' }, { ride_id: 'r-vo2', text: ' ' }, { ride_id: 'r-vo2', text: 'x'.repeat(2001) }, { text: 'x' },
    { ride_id: 'r-vo2', text: `dft_${'A'.repeat(43)}` }, { ride_id: 'r-vo2', text: 'one too many' }]) await assert.rejects(add(bad), CoachError);
  assert.equal(added.length, 2);
});

// --- the MCP side ----------------------------------------------------------------------

test('MCP: the planning tools, their hints, and the training_plan prompt', async (t) => {
  const asked = [];
  const [a, b] = InMemoryTransport.createLinkedPair();
  await createServer(async (tool, args) => { asked.push([tool, args]); return {}; }).connect(a);
  const client = new Client({ name: 'test', version: '1' });
  await client.connect(b);
  t.after(() => client.close());
  const { tools } = await client.listTools();
  assert.deepEqual(tools.map((x) => x.name).sort(), Object.keys(TOOLS).sort());
  const hints = (n) => { const x = tools.find((y) => y.name === n).annotations; return [x.readOnlyHint, x.destructiveHint, x.idempotentHint, x.openWorldHint]; };
  assert.deepEqual(hints('propose_plan'), [true, false, true, false]);
  assert.deepEqual(hints('plan_workout'), [false, false, false, true]);
  assert.deepEqual(hints('add_ride_note'), [false, false, true, false]);
  for (const n of ['move_planned', 'remove_planned', 'apply_plan']) assert.deepEqual(hints(n), [false, true, true, true], n);
  // what propose_plan got reaches the app unchanged, so the handle holds
  await client.callTool({ name: 'apply_plan', arguments: { proposal_id: 'p1.x', proposal: block() } });
  assert.deepEqual(asked, [['apply_plan', { proposal_id: 'p1.x', proposal: block() }]]);
  const text = (await client.getPrompt({ name: 'training_plan', arguments: { goal: 'a fondo', date: '2027-03-15' } })).messages[0].content.text;
  for (const re of [/Goal: a fondo\nBy: 2027-03-15/, /Only when I say yes/, /not a doctor/, /Respect readiness/, /Never plan without my yes/]) assert.match(text, re);
});
