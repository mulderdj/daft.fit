//
// What an AI app may ask DAFT.fit for, and what may come back. Shared by the
// desktop app's main process (ai-bridge.cjs, which enforces it) and the MCP
// server (server/mcp), so both know the same tools.
//
//   SCOPES   read: training; health: health data; plan: change the plan;
//            notes: write notes on rides
//   TOOLS    the scope each tool needs; a tool that isn't here doesn't exist
//   OUTPUT   per tool, the fields that may leave the app. Everything else is
//            dropped (allow), however it got into the answer
//
// assertNoSecrets is the second net, the same rules as the one that guards
// phone sync (src/daft-protocol/device-sync.ts; test/daft-ai-access.spec.mjs
// keeps the two equal).
//

const SCOPES = Object.freeze(['read', 'health', 'plan', 'notes']);

const TOOLS = Object.freeze({
    get_athlete: 'read',
    list_rides: 'read',
    get_ride_analysis: 'read',
    get_form: 'read',
    get_progress: 'read',
    get_plan: 'read',
    list_workouts: 'read',
    get_health: 'health',
    plan_workout: 'plan',
    move_planned: 'plan',
    remove_planned: 'plan',
    propose_plan: 'plan',
    apply_plan: 'plan',
    add_ride_note: 'notes',
});

const ERRORS = Object.freeze({
    'bad-request': 'DAFT.fit did not understand this request.',
    'bad-key': 'This AI access key is not valid (any more). Create one in DAFT.fit: Account, AI access.',
    'no-health': 'This key may not read health data. The rider can create a key with health data allowed in DAFT.fit: Account, AI access.',
    'no-plan': 'This key may not plan or change workouts. The rider can create a key that may change the plan in DAFT.fit: Account, AI access.',
    'no-notes': 'This key may not write notes on rides. The rider can create a key that may in DAFT.fit: Account, AI access.',
    'no-read': 'This key may not read training. The rider can create another key in DAFT.fit: Account, AI access.',
    'not-ready': 'DAFT.fit is still starting. Try again in a few seconds.',
    'other-rider': 'This key belongs to another athlete than the one open in DAFT.fit. Open that athlete in the app first.',
    'busy': 'DAFT.fit is busy with other requests. Try again in a moment.',
    'timeout': 'DAFT.fit took too long to answer. Try again, or ask for a shorter period.',
    'too-large': 'The answer is too large. Ask for a shorter period.',
    'refused': 'DAFT.fit held this answer back: it contains something that looks like a key or password.',
    'failed': 'Something went wrong in DAFT.fit.',
});

// --- the allowlist -------------------------------------------------------------
//
// A shape: V (one plain value), {field: shape}, [shape] (a list), map(shape)
// (free keys, e.g. durations) or health(shape), which needs the health scope.

const V = Object.freeze({kind: 'value'});
const map = of => ({kind: 'map', of});
const health = of => ({kind: 'health', of});

const isObject = v => typeof v === 'object' && v !== null && !Array.isArray(v);
const own = (o, k) => Object.prototype.hasOwnProperty.call(o, k);
const MAP_KEY = /^[A-Za-z0-9][A-Za-z0-9_.: -]{0,39}$/;

/** the parts of value the shape names; undefined when nothing is left */
function allow(shape, value, scopes = []) {
    if(value === undefined || shape === undefined) return undefined;
    if(shape.kind === 'health') return scopes.includes('health') ? allow(shape.of, value, scopes) : undefined;
    if(value === null) return null;
    if(shape.kind === 'value') {
        if(typeof value === 'number') return Number.isFinite(value) ? value : null;
        return typeof value === 'string' || typeof value === 'boolean' ? value : undefined;
    }
    if(Array.isArray(shape)) {
        return Array.isArray(value) ? value.map(v => allow(shape[0], v, scopes)).filter(v => v !== undefined) : undefined;
    }
    if(!isObject(value)) return undefined;
    const out = {};
    const keys = shape.kind === 'map' ? Object.keys(value).filter(k => MAP_KEY.test(k)) : Object.keys(shape);
    for(const k of keys) {
        if(!own(value, k)) continue;
        const v = allow(shape.kind === 'map' ? shape.of : shape[k], value[k], scopes);
        if(v !== undefined) out[k] = v;
    }
    return out;
}

// --- nothing that looks like a key -----------------------------------------------

const SECRET_KEY_NAME = /secret|private|privkey|nsec|ncryptsec|seed|mnemonic|password|passphrase|api[-_ ]?key|token|bearer|authorization|credential/i;
// text of a file in base64url must never match by chance, so short patterns need a boundary it has not
const SECRET_VALUE = /(?:nsec1|ncryptsec1)[02-9ac-hj-np-z]{50,}|^\s*(?:nsec1|ncryptsec1)[02-9ac-hj-np-z]+\s*$|(?:^|[^a-z0-9_-])(?:bearer\s+[a-z0-9._~+/=-]{16,}|dft_[a-z0-9_-]{43})/i;
const MAX_DEPTH = 12;

function assertNoSecrets(value, depth = 0) {
    const refuse = () => { throw Object.assign(new Error(ERRORS.refused), {code: 'refused'}); };
    if(depth > MAX_DEPTH) refuse();
    if(typeof value === 'string') { if(SECRET_VALUE.test(value)) refuse(); return; }
    if(Array.isArray(value)) { for(const v of value) assertNoSecrets(v, depth + 1); return; }
    if(isObject(value)) {
        for(const [k, v] of Object.entries(value)) {
            if(SECRET_KEY_NAME.test(k) || SECRET_VALUE.test(k)) refuse();
            assertNoSecrets(v, depth + 1);
        }
    }
}

// --- what each tool may answer -----------------------------------------------------

/** 'a b c' -> {a: V, b: V, c: V} */
const values = names => Object.fromEntries(names.trim().split(/\s+/).map(n => [n, V]));

const RIDE = values(`id day start name sport source duration_s distance_km tss load_from if np_w avg_power_w kj avg_hr_bpm max_hr_bpm rpe ftp_w
    planned_workout hidden unreadable`);
const ONE_STEP = values('duration_s power_pct power_pct_from power_pct_to power_w slope_pct free_ride cadence_rpm all_out');
const STEPS = [{...ONE_STEP, repeat: V, steps: [ONE_STEP]}];
const FORM_DAY = values('day tss fitness fatigue form label');
const VOLUME = {...values('activities hours tss cycling_kj'), by_sport: map(values('activities hours tss'))};
const DURABILITY = [values('week_of watts fresh_90d_w retained_pct ride day')];
const AFTER = {best_5min: DURABILITY, best_20min: DURABILITY};

const FINDINGS = [values('rule day week_of message')];
const PLAN_WEEKS = [values('week_of phase focus tss fitness_start fitness_end fitness_change')];
const ENTRIES = [values('entry_id day name')];

const OUTPUT = Object.freeze({
    get_athlete: {
        ...values('today ftp_w weight_kg wprime_typed_j threshold_pace_running_s_per_km note'),
        threshold_hr_bpm: values('cycling running'),
        running_model: {
            critical_speed: values('pace_s_per_km speed_m_s d_prime_m missing'),
            running_cp: values('cp_w wprime_j device runs missing'),
            note: V,
        },
        shoes: [values('name brand km retire_km runs is_default retired warning')],
        bikes: [values('name type km hours rides is_default retired service_km since_service_km warning')],
        rider_model: {
            fit: values('cp_w wprime_j r2 missing'), in_use: values('cp_w wprime_j source'), best_power_90_days_w: map(V),
        },
        power_profile: {rows: [values('duration watts w_per_kg category')], ...values('summary table missing')},
        readiness_from_training_load: values('verdict form yesterday_tss'),
        readiness_today: health({verdict: V, reasons: [V], based_on: V}),
    },
    list_rides: {...values('from to count note'), rides: [RIDE]},
    get_ride_analysis: {
        ride: RIDE,
        ai_notes: [values('written text')],
        ...values(`rider_notes problem ftp_used_w threshold_hr_used_bpm moving_s paused_s laps np_w avg_hr_bpm intervals_from decoupling_pct efficiency_factor`),
        run: {
            ...values(`distance_m moving_s pace_s_per_km gap_s_per_km ngp_s_per_km threshold_pace_s_per_km rtss intensity elevation_gain_m elevation_loss_m
                pace_hr_decoupling_pct avg_running_power_w`),
            dynamics: values('cadence_spm step_length_m ground_contact_ms gct_balance_left_pct vertical_oscillation_cm vertical_ratio_pct'),
            splits: [values('km distance_m time_s pace_s_per_km gap_s_per_km avg_hr_bpm cadence_spm gain_m loss_m')],
        },
        planned_workout: {name: V, duration_s: V, steps: STEPS},
        intervals: [values(`kind rep lap start_s duration_s target_w avg_power_w np_w pct_ftp avg_hr_bpm max_hr_bpm avg_cadence_rpm on_target_pct fade_pct hr_drift_bpm`)],
        climbs: [values(`climb category start_s duration_s length_m gain_m avg_grade_pct max_grade_pct at_km vam_m_per_h w_per_kg avg_power_w np_w avg_hr_bpm
            avg_cadence_rpm fade_pct`)],
        planned_vs_done: [values('rep target_w done_w diff_pct planned_s ridden_s status')],
        efforts: [values('n start_s duration_s avg_power_w target_w avg_hr_bpm max_hr_bpm')],
        hr_recovery_60s: [values('effort hr_at_end_bpm hr_60s_later_bpm drop_bpm')],
        wbal: {...values('lowest_j wprime_j cp_w from'), matches_burnt: [values('start_s duration_s cost_j')]},
        power_zones_s: [values('zone name seconds')],
        hr_zones_s: [values('zone name seconds')],
        best_efforts: [values('seconds watts record')],
        ride_vs_last_90_days: [values('seconds ride_w best_90_days_w pct_of_best')],
        durability: [values('after_kj best_5min_w_after best_20min_w_after best_5min_w_before best_20min_w_before')],
    },
    get_form: {
        today: V, explain: V, days: [FORM_DAY], forecast: [FORM_DAY],
        race_forecast: values(`goal_id day name priority days_to_goal projected_fitness projected_fatigue projected_form label taper_gain_form status guidance
            assumed_unplanned_weeks`),
    },
    get_progress: {
        today: V, zones: V,
        weekly_volume: [{week_of: V, ...VOLUME}],
        this_week_vs_last: {this_week_so_far: VOLUME, last_week_same_days: VOLUME},
        intensity_3_zones: [values('week_of riding_s easy_pct middle_pct hard_pct')],
        power_curve_w: [values('seconds last_42_days all_time all_time_day')],
        ftp_estimate_w: [values('week_of ftp_w from')],
        aerobic_efficiency: {explain: V, rides: [values('day ef rolling_28_days name')]},
        aerobic_decoupling: {explain: V, rides: [values('day decoupling_pct rolling_28_days_pct name')]},
        durability: {explain: V, after_1000_kj: AFTER, after_2000_kj: AFTER, after_3000_kj: AFTER},
        running: {
            vdot: {...values('explain max_hr_bpm correction'), weeks: [{week_of: V, vdot: V, best_effort: values('vdot metres time_s day')}]},
            race_predictions: [values('race time_s trained_for_it_pct')],
            marathon_shape: values('pct weekly_km_26w weekly_km_target long_runs_pct long_run_target_km explain'),
            critical_speed: [values('week_of pace_s_per_km d_prime_m')],
            best_efforts_42_days: [values('duration_s gap_s_per_km pace_s_per_km power_w')],
            efficiency: {explain: V, runs: [values('day name ef score_pct rolling_28_days_score_pct')]},
            load: [values('day run_fitness run_fatigue')],
            distance_spikes: {...values('explain longest_30d_km within_10_pct_km'), runs: [values('day name km longest_30d_km pct')]},
            consistency: values('weeks weeks_with_a_run runs_per_week longest_break_days_90d days_since_last_run weeks_in_a_row'),
        },
    },
    get_health: health({
        note: V,
        days: [{
            ...values('day hrv_ms hrv_vs_range hrv_status resting_hr_bpm sleep_h sleep_score body_battery stress spo2_pct weight_kg vo2max'),
            hrv_normal_range_ms: values('low high from'),
            sources: values('hrv resting_hr sleep body_battery stress weight'),
        }],
        resting_hr_trend: values('last_bpm avg_30_days_bpm day'),
    }),
    get_plan: {
        today: V,
        entries: [{...values('id day name status ride_id from planned_tss duration_s replaced_by_readiness'), steps: STEPS}],
        goal_events: [values('id day name priority event_type event_type_label target_duration_s target_tss notes days_from_today in_range from')],
        phases: [{...values('week_of phase label mini_taper weeks_to_goal'), target_goal: values('id day name')}],
    },
    list_workouts: {workouts: [values('id name from category duration_s planned_tss description')]},
    plan_workout: {...values('planned entry_id day name planned_tss note'), findings: FINDINGS, weeks: PLAN_WEEKS},
    move_planned: {...values('moved entry_id name from to note'), findings: FINDINGS, weeks: PLAN_WEEKS},
    remove_planned: values('removed entry_id name day note'),
    propose_plan: {
        ...values('passed proposal_id goal note'), findings: FINDINGS, weeks: PLAN_WEEKS, days: [values('day name planned_tss duration_s')], replaces: ENTRIES,
    },
    add_ride_note: values('added ride_id day name note'),
    apply_plan: {...values('applied already note'), planned: ENTRIES, replaced: ENTRIES, findings: FINDINGS},
});

module.exports = { SCOPES, TOOLS, ERRORS, OUTPUT, V, map, health, allow, assertNoSecrets };
