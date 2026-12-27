//
// DAFT.fit's MCP tools. Provider-neutral: every tool says what it returns and
// in which units. The work and every check happen in the desktop app.
//

import { z } from 'zod';
import { DaftError } from './client.mjs';

const READ = {readOnlyHint: true, destructiveHint: false, idempotentHint: true, openWorldHint: false};
const WRITE = {readOnlyHint: false, destructiveHint: false, idempotentHint: false, openWorldHint: true};

const validDay = s => {
    if(!/^\d{4}-\d{2}-\d{2}$/.test(s)) return false;
    const d = new Date(`${s}T00:00:00Z`);
    return Number.isFinite(d.getTime()) && d.toISOString().slice(0, 10) === s;
};
const DAY = z.string().refine(validDay, 'a real calendar day as YYYY-MM-DD');

const UNITS = 'Units are in the key names: _s seconds, _w watts, _bpm beats per minute, _j joules, _kj kilojoules, _pct percent, _h hours, _s_per_km seconds per kilometre. Days are YYYY-MM-DD in the rider\'s time zone.';

const STEP = z.object({
    duration_s: z.number().int().min(1).max(21600).optional().describe('seconds; needed for every step, except a run\'s step with distance_m'),
    distance_m: z.number().min(20).max(100000).optional().describe('runs only, instead of duration_s: metres'),
    pace_pct: z.number().min(30).max(200).optional().describe('runs only: steady pace, % of threshold speed (100 = threshold pace, higher is faster; easy is about 75-80)'),
    pace_pct_from: z.number().min(30).max(200).optional().describe('runs only, a progression: start (with pace_pct_to)'),
    pace_pct_to: z.number().min(30).max(200).optional().describe('runs only, a progression: end'),
    incline_pct: z.number().min(-5).max(25).optional().describe('runs only: treadmill incline in percent'),
    power_pct: z.number().min(0).max(300).optional().describe('steady power, % of FTP'),
    power_pct_from: z.number().min(0).max(300).optional().describe('a ramp: start, % of FTP (with power_pct_to)'),
    power_pct_to: z.number().min(0).max(300).optional().describe('a ramp: end, % of FTP'),
    cadence_rpm: z.number().int().min(30).max(250).optional(),
    free_ride: z.boolean().optional().describe('no power target (coasting, free riding)'),
});
const BLOCK = z.union([
    z.object({repeat: z.number().int().min(2).max(50), steps: z.array(STEP).min(1).max(20).describe('the steps repeated, e.g. on and off')}),
    STEP,
]);
const WORKOUT = z.object({
    name: z.string().min(1).max(80),
    sport: z.enum(['cycling', 'running']).optional().describe('cycling (power_pct) when left out; running takes pace_pct'),
    description: z.string().max(500).optional().describe('the purpose, shown to the rider'),
    steps: z.array(BLOCK).min(1).max(100).describe('in order: warm-up, main set, cool-down'),
});
const ONE_WORKOUT = {
    workout_id: z.string().max(200).optional().describe('a workout id from list_workouts'),
    workout: WORKOUT.optional().describe('a new workout, when none in the library fits'),
};
const BACK_TO_BACK = z.boolean().optional().describe('only when the rider said two hard days in a row are fine');
const PROPOSAL = z.object({
    goal: z.string().min(1).max(300).describe('what the block is for, e.g. "a 120 km gran fondo on 2027-03-15"'),
    weeks: z.array(z.object({
        week_of: DAY.describe('the Monday of the week, YYYY-MM-DD'),
        focus: z.string().max(60).describe('base, build, peak, taper, recovery, ...'),
        days: z.array(z.object({day: DAY, ...ONE_WORKOUT})).max(7).describe('at most one workout a day; leave rest days out'),
    })).min(1).max(16),
    replace_planned: z.boolean().optional().describe('replace the workouts already planned in DAFT.fit on those days (never those of intervals.icu)'),
    allow_back_to_back_hard_days: BACK_TO_BACK,
});
const RULES = 'DAFT.fit checks it first: steps of 30–200 % FTP (for a run, of threshold pace), at most 6 h and one workout a day, not on a ridden day or over a workout planned on intervals.icu, fitness (CTL) rising at most 8 a week, an easier week (at most 75 % of the hardest of the 3 before it) at least every 4th week, a day without training each week, no two days above 90 TSS in a row (unless the rider allows it), base weeks at least 75 % in Z1–Z2, no hard workout today unless readiness is ready. When a rule fails, nothing is stored and the findings say what to change.';

function registerTools(server, call) {
    const tool = (name, config) => server.registerTool(name, config, async args => {
        try {
            return {content: [{type: 'text', text: JSON.stringify(await call(name, args ?? {}))}]};
        } catch(e) {
            if(!(e instanceof DaftError)) console.error(':mcp', name, e?.message);
            return {isError: true, content: [{type: 'text', text: e instanceof DaftError ? e.message : 'Something went wrong in the DAFT.fit MCP server.'}]};
        }
    });

    tool('get_athlete', {
        title: 'Athlete and readiness',
        description: `The rider now: FTP, weight, typed W′, threshold heart rates and running pace, the rider model (critical power and W′ fitted from the last 90 days, and the ones in use), the power profile (W/kg against reference tables) and readiness (ready, take-care or rest): readiness_today from last night's health data and the training load, only with a key that may read health data; else readiness_from_training_load. Start here. ${UNITS}`,
        inputSchema: z.object({}),
        annotations: READ,
    });

    tool('list_rides', {
        title: 'Rides',
        description: `Rides and other workouts in a date range (default: the last 28 days), each counted once across DAFT.fit, Garmin, intervals.icu and imported files. Per ride: id (for get_ride_analysis), day, start time, name, sport, source, duration, distance, TSS and what it was worked out from (power, pace (rTSS, runs), hr, rpe or estimate), IF, NP, average power, kJ, average and max heart rate, the rider's RPE, the FTP it was ridden with, and the planned workout it fulfilled. Hidden rides (duplicates the rider hid) are marked hidden and don't count for form. ${UNITS}`,
        inputSchema: z.object({
            from: DAY.optional().describe('first day, YYYY-MM-DD (default 27 days before to)'),
            to: DAY.optional().describe('last day, YYYY-MM-DD (default today)'),
            sport: z.string().max(40).optional().describe('only this sport, e.g. cycling, run, swim, walk, hike'),
        }),
        annotations: READ,
    });

    tool('get_ride_analysis', {
        title: 'Ride analysis',
        description: `One ride analysed as the ride page shows it: the planned workout and its steps (power as % FTP; repeated blocks as {repeat, steps}), every interval (target, average and normalised power, % FTP, heart rate, cadence, time on target, power fade and heart-rate drift within the interval), planned against done per rep; for a run, a run block (pace, grade-adjusted pace, NGP, rTSS against the threshold pace, elevation, pace:HR decoupling, running dynamics and splits per km, paces in seconds per km); the climbs (found from altitude: at least 500 m, 25 m up and 3 % on average; length, height, average and maximum gradient, category, VAM, W/kg, power and heart rate), the efforts with heart-rate recovery 60 s after each, W′ balance (lowest, matches burnt), time in power and heart-rate zones, best efforts and records, this ride's best power against the 90 days before it, aerobic decoupling (steady rides of 45 min or more), efficiency factor (NP ÷ HR), and durability (best 5 and 20 min power after 1000, 2000, 3000 kJ). and the rider's own notes on it. ride_id: an id from list_rides, or "latest" (the last cycling ride). ${UNITS}`,
        inputSchema: z.object({ride_id: z.string().min(1).max(200).describe('a ride id from list_rides, or "latest" (the last cycling ride)')}),
        annotations: READ,
    });

    tool('get_form', {
        title: 'Fitness, fatigue and form',
        description: `Per day: TSS, fitness (CTL, 42-day load), fatigue (ATL, 7-day load) and form (TSB) with its label (Very fresh, Fresh, Neutral, Building, Overreaching); a forecast from the planned workouts; and race_forecast when an A or B goal event is within 90 days (projected race-day form, taper effect and taper guidance). Default range: the last 42 days, forecast 14 days. ${UNITS}`,
        inputSchema: z.object({
            from: DAY.optional().describe('first day, YYYY-MM-DD'), to: DAY.optional().describe('last day, YYYY-MM-DD (default today)'),
            forecast_days: z.number().int().min(0).max(90).optional().describe('days of forecast after today (default 14)'),
        }),
        annotations: READ,
    });

    tool('get_progress', {
        title: 'Progress',
        description: `Trends over the last weeks (default 12): weekly volume (activities, hours and TSS of all sports with a split into cycling, running and other, and kJ of cycling), this week so far against the same days last week, intensity distribution per week in 3 zones (easy Z1–Z2, middle Z3–Z5, hard Z6–Z7), the power curve (last 42 days against all time), weekly FTP estimates from the best 20 or 60 minutes, aerobic efficiency of steady rides with its 28-day rolling mean, aerobic decoupling of long steady rides with its 28-day rolling mean, and weekly durability (best 5- and 20-minute power after 1,000 / 2,000 / 3,000 kJ as % of 90-day fresh best); and running: weekly VDOT with race predictions and marathon shape, critical speed, running efficiency, running fitness and fatigue, distance spikes and consistency. ${UNITS}`,
        inputSchema: z.object({weeks: z.number().int().min(1).max(52).optional().describe('how many weeks (default 12)')}),
        annotations: READ,
    });

    tool('get_health', {
        title: 'Health data',
        description: `Needs a key that may read health data. Per day (nights under the morning's date): HRV in ms with the rider's normal range and whether it was below, in or above it, resting heart rate, sleep, sleep score, Body Battery, stress, SpO2, weight and VO2max where known, and where each came from (manual, garmin, intervals); and the resting heart-rate trend. Default: the last 14 days. This is training information, not a medical reading. ${UNITS}`,
        inputSchema: z.object({from: DAY.optional().describe('first day, YYYY-MM-DD'), to: DAY.optional().describe('last day, YYYY-MM-DD (default today)')}),
        annotations: READ,
    });

    tool('get_plan', {
        title: 'Training plan',
        description: `Planned workouts, goal events (A/B/C priority, event type, target duration/TSS and notes) and derived weekly training phases (base, build, peak, taper and mini_taper) in a date range (default: a week back to three weeks ahead; upcoming season goals after 'from' are always included). Per workout entry: id, day, name, status (planned, done or missed), the ride that fulfilled it, where it was planned (DAFT.fit, intervals.icu, AI), planned TSS at the current FTP, duration and steps (power as % FTP, ramps as from/to, free ride, slope for all-out test efforts; repeated blocks as {repeat, steps}). ${UNITS}`,
        inputSchema: z.object({from: DAY.optional().describe('first day, YYYY-MM-DD'), to: DAY.optional().describe('last day, YYYY-MM-DD')}),
        annotations: READ,
    });

    tool('list_workouts', {
        title: 'Workout library',
        description: `The workout library: built-in workouts, the built-in tests (FTP, ramp, 3/12, sprint) and the rider's own. Per workout: id, name, where it comes from, sport, category, duration, planned TSS at the current FTP and a short description. query filters on name, category and description. ${UNITS}`,
        inputSchema: z.object({query: z.string().max(100).optional().describe('words to look for, e.g. "vo2", "threshold", "test"')}),
        annotations: READ,
    });

    tool('add_ride_note', {
        title: 'Write a note on a ride',
        description: 'Needs a key that may write notes. Adds a note to a ride, shown on its page in DAFT.fit under the rider\'s own notes and marked as written by AI. It can\'t change the rider\'s own notes or earlier ones; only the rider can delete it. Plain text, short: what the rider should remember of this ride. get_ride_analysis gives the notes already there (rider_notes, ai_notes). Only when the rider asks for a note or agrees to it.',
        inputSchema: z.object({
            ride_id: z.string().min(1).max(200).describe('a ride id from list_rides, or "latest" (the last cycling ride)'),
            text: z.string().min(1).max(2000),
        }),
        annotations: {...WRITE, idempotentHint: true, openWorldHint: false},
    });

    // --- planning: needs a key that may change the plan ---

    tool('plan_workout', {
        title: 'Plan a workout',
        description: `Needs a key that may change the plan. Adds one workout to the rider's plan on a day: a workout from list_workouts (workout_id), or one described step by step (workout: power as % FTP, or for a run pace as % of threshold pace; repeat blocks for intervals). ${RULES} Ask the rider before planning. ${UNITS}`,
        inputSchema: z.object({
            day: DAY, ...ONE_WORKOUT,
            allow_back_to_back_hard_days: BACK_TO_BACK,
        }),
        annotations: WRITE,
    });

    tool('move_planned', {
        title: 'Move a planned workout',
        description: `Needs a key that may change the plan. Moves a workout still to be ridden to another day; checked as plan_workout is. Not for workouts planned on intervals.icu. entry_id from get_plan. Ask the rider first. ${UNITS}`,
        inputSchema: z.object({entry_id: z.string().min(1).max(200), day: DAY, allow_back_to_back_hard_days: BACK_TO_BACK}),
        annotations: {...WRITE, destructiveHint: true, idempotentHint: true},
    });

    tool('remove_planned', {
        title: 'Remove a planned workout',
        description: 'Needs a key that may change the plan. Removes a workout still to be ridden from the plan. Not for workouts planned on intervals.icu, and never a ride. entry_id from get_plan. Ask the rider first.',
        inputSchema: z.object({entry_id: z.string().min(1).max(200)}),
        annotations: {...WRITE, destructiveHint: true, idempotentHint: true},
    });

    tool('propose_plan', {
        title: 'Check a training block',
        description: `Needs a key that may change the plan. Checks a block of weeks and stores nothing. ${RULES} Returns the findings, per week the TSS and fitness (CTL) at its start and end, and, when it passes, a proposal_id. Fix the findings and propose again; when it passes, show the rider the plan and call apply_plan only after they agree. ${UNITS}`,
        inputSchema: PROPOSAL,
        annotations: READ,
    });

    tool('apply_plan', {
        title: 'Plan a checked block',
        description: 'Needs a key that may change the plan. Puts a block that passed propose_plan into the rider\'s plan, only after the rider agreed to it. Give exactly the same proposal again with its proposal_id: a changed proposal is refused, and so is an old one when the rides, the plan or the day changed since. Everything is stored, or nothing.',
        inputSchema: z.object({
            proposal_id: z.string().min(1).max(100).describe('from propose_plan'),
            proposal: PROPOSAL.describe('exactly what propose_plan got'),
        }),
        annotations: {...WRITE, destructiveHint: true, idempotentHint: true},
    });
}

export { registerTools, DAY };
