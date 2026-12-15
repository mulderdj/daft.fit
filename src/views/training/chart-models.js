//
// What each Training chart shows: its series and, per point, the read-out.
// Pure functions (no drawing): uplot-chart.js draws them; tests check them.
//
// Every chart function returns {model, readout(i)}; see uplot-chart.js for
// the model's shape. colors = {accent, hr, warn, band, muted, line, zones: []}.
//

import { dailyTss, pmc, forecast, formLabel, rampRate, raceForecast } from '../../training/load.js';
import { planStatus, plannedTss, isGoalEvent } from '../../training/plan.js';
import { goalEventsFromPlan, eventTypeLabel } from '../../training/season.js';
import { hrvRangeOn, sortedDays } from '../../training/wellness.js';
import { weeklyVolume, zoneTotals, powerCurve, ftpEstimates, WINDOWS, SPORT_GROUPS } from '../../training/progress.js';
import { cpTrend } from '../../training/rider-model.js';
import { addDays } from '../../training/dates.js';
import { familyOf, FAMILIES, subSportName } from '../../training/sports.js';
import { weekStart as weekStartOf } from '../../training/dates.js';
import { ZONES, zoneName } from '../../analytics.js';
import { fmtDay, fmtDuration } from './format.js';
import { dateLocale, getLocale, t } from '../../i18n/index.js';

const PAST_DAYS = 90;
const AHEAD_DAYS = 28;
const MAX_GOAL_CHART_DAYS = 42;

const daySec = (day) => Date.parse(`${day}T12:00:00Z`) / 1000;
const longDay = (day) => fmtDay(day, {weekday: 'short', day: 'numeric', month: 'short', year: 'numeric'});
const signed = (x) => `${x > 0 ? '+' : ''}${Math.round(x)}`;
const has = (x) => Number.isFinite(x);

// fitness, fatigue and form; pastDays: how far back (null: since the first ride)
function formModel({today, summaries = [], plan = [], ftp}, {pastDays = PAST_DAYS} = {}) {
    const byDay = dailyTss(summaries);
    const first = summaries.length ? summaries.reduce((a, s) => (s.day < a ? s.day : a), today) : today;
    const rows = pmc(byDay, first < today ? first : today, today);
    const now = rows.at(-1) ?? {ctl: 0, atl: 0, tsb: 0};

    const planned = new Map();
    for(const e of plan) {
        if(e.deleted || isGoalEvent(e) || e.day <= today || planStatus(e, today) !== 'planned') continue;
        planned.set(e.day, (planned.get(e.day) ?? 0) + plannedTss(e.workout, ftp));
    }
    const rf = raceForecast({today, now, plannedByDay: planned, plan, locale: getLocale()});
    const horizon = rf && rf.daysToGoal > AHEAD_DAYS && rf.daysToGoal <= MAX_GOAL_CHART_DAYS ? rf.daysToGoal : AHEAD_DAYS;
    const chartPlan = new Map(planned);
    if(rf && rf.daysToGoal > 0 && rf.daysToGoal <= MAX_GOAL_CHART_DAYS) {
        for(const [d, v] of rf.forecastByDay) {
            if(!chartPlan.has(d)) chartPlan.set(d, v);
        }
    }
    const ahead = forecast(now, chartPlan, today, horizon);
    const past = pastDays === null ? rows : rows.slice(-pastDays);
    return {now, past, ahead, hasPlan: planned.size > 0, ramp: rampRate(rows), raceForecast: rf};
}

// all history (zoom out to it) with the forecast; opens on 3 months
function formChart(data, colors = {}) {
    const {past, ahead} = formModel(data, {pastDays: null});
    const rows = [...past, ...ahead.filter(r => r.day > (past.at(-1)?.day ?? ''))];
    const split = past.length - 1;
    const load = dailyTss(data.summaries ?? []);
    // each day's load per sport, for the read-out
    const bySport = new Map();
    for(const s of data.summaries ?? []) {
        if(s.hidden || !s.day || !(s.tss > 0)) continue;
        const d = bySport.get(s.day) ?? {cycling: 0, running: 0, other: 0};
        d[familyOf(s)] += s.tss;
        bySport.set(s.day, d);
    }
    const sportSplit = day => {
        const d = bySport.get(day);
        if(!d) return '';
        const parts = FAMILIES.filter(f => d[f] > 0);
        // a day of cycling only needs no split
        if(parts.length === 1 && parts[0] === 'cycling') return '';
        return parts.length ? ` (${parts.map(f => `${t(f === 'other' ? 'training.other' : `ch.sport.${f}`).toLowerCase()} ${Math.round(d[f])}`).join(' · ')})` : '';
    };
    const plans = new Map();
    for(const e of data.plan ?? []) {
        if(e.deleted || isGoalEvent(e) || planStatus(e, data.today) !== 'planned' || e.day <= data.today) continue;
        const list = plans.get(e.day) ?? [];
        list.push(t('chart.planned', {name: e.workout?.meta?.name ?? e.name ?? t('feed.workout'), tss: Math.round(plannedTss(e.workout, data.ftp))}));
        plans.set(e.day, list);
    }
    const goalsByDay = new Map();
    for(const g of goalEventsFromPlan(data.plan ?? [])) {
        const list = goalsByDay.get(g.day) ?? [];
        const type = eventTypeLabel(g.eventType, getLocale());
        list.push(`${t('chart.goal', {p: g.priority, name: g.name})}${type ? ` · ${type}` : ''}`);
        goalsByDay.set(g.day, list);
    }
    const until = (k) => rows.map((r, i) => (i <= split ? r[k] : null));
    const after = (k) => rows.map((r, i) => (i >= split ? r[k] : null));
    const model = {
        x: rows.map(r => daySec(r.day)),
        series: [
            {label: t('training.fitness'), color: colors.accent, width: 2.5, values: until('ctl')},
            {label: t('training.fatigue'), color: colors.hr, width: 1.5, values: until('atl')},
            {label: t('training.form'), color: colors.warn, width: 1.5, values: until('tsb')},
            {label: t('chart.planTag', {what: t('training.fitness')}), color: colors.accent, width: 2.5, dash: [5, 4], values: after('ctl')},
            {label: t('chart.planTag', {what: t('training.fatigue')}), color: colors.hr, width: 1.5, dash: [5, 4], values: after('atl')},
            {label: t('chart.planTag', {what: t('training.form')}), color: colors.warn, width: 1.5, dash: [5, 4], values: after('tsb')},
        ],
        ranges: [['3m', t('training.months3')], ['1y', t('training.year1')], ['all', t('common.all')]],
        defaultRange: '3m',
        today: daySec(data.today),
        zoom: true,
        sync: 'days',
        marks: {zero: true, today: daySec(data.today)},
    };
    const readout = (i) => {
        const r = rows[i];
        if(!r) return null;
        const future = i > split;
        const dayLoad = load.get(r.day);
        const goalNotes = goalsByDay.get(r.day) ?? [];
        const baseMore = future ? (plans.get(r.day) ?? []) : (dayLoad > 0 ? [t('chart.loadDay', {tss: Math.round(dayLoad), split: sportSplit(r.day)})] : []);
        return {
            title: `${longDay(r.day)}${future ? ` · ${t('chart.forecast')}` : ''}`,
            rows: [
                {label: t('training.fitness'), color: colors.accent, value: String(Math.round(r.ctl))},
                {label: t('training.fatigue'), color: colors.hr, value: String(Math.round(r.atl))},
                {label: t('training.form'), color: colors.warn, value: signed(r.tsb), note: formLabel(r.tsb, getLocale()).toLowerCase()},
            ],
            more: [...goalNotes, ...baseMore],
            day: r.day,
        };
    };
    return {model, readout};
}

function healthSmoothDays(range, days) {
    if(range === '1m') return 1;
    if(range === 'all' && days.length > 1) {
        const spanDays = (daySec(days[days.length - 1].day) - daySec(days[0].day)) / 86400;
        return spanDays > 180 ? 14 : 7;
    }
    return 7;
}

// Trailing calendar-day rolling mean for wellness metrics (HRV, resting HR).
// Bridges missing nights using available readings in the window so the trend
// line stays continuous without gaps.
function rollingWellness(days, key, windowDays) {
    if(windowDays <= 1) return days.map(d => (has(d[key]) ? d[key] : null));
    const secs = days.map(d => daySec(d.day));
    const span = (windowDays - 1) * 86400;
    return days.map((d, i) => {
        const from = secs[i] - span;
        let sum = 0, count = 0;
        for(let j = i; j >= 0 && secs[j] >= from; j--) {
            const v = days[j][key];
            if(has(v)) { sum += v; count++; }
        }
        return count > 0 ? Math.round((sum / count) * 10) / 10 : null;
    });
}

// HRV with each night's own normal range as a band, and resting heart rate.
// Applies a rolling mean whose window scales with the chosen range (1m: daily,
// 3m: 7-day, all: 7-day or 14-day), while hover read-outs keep exact nightly values.
function healthChart(data, colors = {}, range = '3m') {
    const days = sortedDays(data.wellness ?? []);
    const ranges = days.map(d => hrvRangeOn(d.day, days));
    const smoothDays = healthSmoothDays(range, days);
    const hrvLine = rollingWellness(days, 'hrv', smoothDays);
    const rhrLine = rollingWellness(days, 'restingHr', smoothDays);
    const model = {
        x: days.map(d => daySec(d.day)),
        series: [
            {label: 'Range high', color: 'transparent', width: 0, spanGaps: true, smooth: true, values: ranges.map(r => r?.high ?? null)},
            {label: 'Range low', color: 'transparent', width: 0, spanGaps: true, smooth: true, values: ranges.map(r => r?.low ?? null)},
            {label: t('training.hrv'), color: colors.accent, width: 2.5, spanGaps: true, smooth: true, values: hrvLine},
            {label: t('training.restingHr'), color: colors.hr, width: 1.5, spanGaps: true, smooth: true, values: rhrLine},
        ],
        bands: [[1, 2, colors.band]],
        ranges: [['1m', t('training.month1')], ['3m', t('training.months3')], ['all', t('common.all')]],
        defaultRange: '3m',
        today: daySec(data.today),
        smoothDays,
        zoom: true,
        sync: 'days',
    };
    const readout = (i) => {
        const d = days[i];
        if(!d) return null;
        const r = ranges[i];
        const rows = [];
        if(has(d.hrv)) {
            const state = !r ? null : d.hrv < r.low ? 'below' : d.hrv > r.high ? 'above' : 'in';
            rows.push({label: t('training.hrv'), color: colors.accent, value: `${Math.round(d.hrv)} ms`,
                       note: state ? `${t(`chart.range.${state}`)} (${r.low}–${r.high})` : t('hc.noRange')});
        }
        if(has(d.restingHr)) rows.push({label: t('training.restingHr'), color: colors.hr, value: `${d.restingHr} bpm`});
        if(has(d.sleepSeconds)) rows.push({label: t('training.sleep'), value: fmtDuration(d.sleepSeconds), note: has(d.sleepScore) ? t('hc.score', {n: d.sleepScore}) : undefined});
        if(has(d.bodyBattery)) rows.push({label: t('training.bodyBattery'), value: String(d.bodyBattery)});
        const more = [];
        if(smoothDays > 1) {
            const parts = [];
            if(has(hrvLine[i])) parts.push(`${t('training.hrv')} ${Math.round(hrvLine[i])} ms`);
            if(has(rhrLine[i])) parts.push(`${t('chart.rhr')} ${Math.round(rhrLine[i])} bpm`);
            if(parts.length) more.push(t('chart.avgLine', {n: smoothDays, what: parts.join(' · ')}));
        }
        return {title: longDay(d.day), rows, more, day: d.day};
    };
    return {model, readout};
}

// "23–29 Nov 2026", "26 Oct – 1 Nov 2026": the browser's own date-range
// format, in the rider's language
function weekTitle(week, locale = dateLocale()) {
    const f = new Intl.DateTimeFormat(locale, {day: 'numeric', month: 'short', year: 'numeric', timeZone: 'UTC'});
    return f.formatRange(new Date(daySec(week) * 1000), new Date(daySec(addDays(week, 6)) * 1000));
}
const monthTitle = (month) => fmtDay(month, {month: 'long', year: 'numeric'});
const shortDay = (day) => fmtDay(day, {day: 'numeric', month: 'short'});

const SPORT_KEYS = {cycling: 'training.topicCycling', running: 'training.topicRunning', other: 'training.other'};
const sportName = g => t(SPORT_KEYS[g]);

// weekly hours, TSS or kJ as bars, a year of weeks, opening on 12. Hours
// and TSS: all sports stacked (cycling at the bottom), or one sport; kJ is
// pedal work, so cycling only. Stacking as in zonesChart: running totals,
// the top one first.
function volumeChart(data, metric = 'hours', colors = {}, sport = 'all') {
    const weeks = weeklyVolume(data.summaries ?? [], data.today, 52);
    const groups = metric === 'kj' ? ['cycling'] : sport === 'all' ? SPORT_GROUPS : [sport];
    const value = (w, g) => (metric === 'kj' ? w.kj : w.sports[g]?.[metric] ?? 0);
    const cumulative = k => weeks.map(w => groups.slice(0, k + 1).reduce((a, g) => a + value(w, g), 0));
    const model = {
        x: weeks.map(w => daySec(w.week)),
        series: groups.map((g, k) => ({label: sportName(g), color: colors[g] ?? colors.accent, kind: 'bars', values: cumulative(k)})).reverse(),
        ranges: [['12w', t('training.weeks12')], ['1y', t('training.year1')]],
        defaultRange: '12w',
        today: daySec(data.today),
        xFormat: (t) => shortDay(new Date(t * 1000).toISOString().slice(0, 10)),
    };
    // the kinds of ride and run in each week, for the read-out
    const kinds = new Map();
    for(const s of data.summaries ?? []) {
        if(s.hidden || !s.day) continue;
        const name = subSportName(s);
        if(!name) continue;
        const wk = weekStartOf(s.day);
        const m = kinds.get(wk) ?? new Map();
        m.set(name, (m.get(name) ?? 0) + (Number(s.duration) || 0));
        kinds.set(wk, m);
    }
    const readout = (i) => {
        const w = weeks[i];
        if(!w) return null;
        const k = [...(kinds.get(w.week) ?? new Map())].sort((a, b) => b[1] - a[1]);
        return {
            title: weekTitle(w.week),
            more: k.length ? [k.map(([name, sec]) => `${name} ${fmtDuration(sec)}`).join(' · ')] : [],
            rows: [
                ...SPORT_GROUPS.filter(g => w.sports[g].count > 0).map(g => ({label: sportName(g), color: colors[g],
                    value: `${fmtDuration(w.sports[g].hours * 3600)} · ${Math.round(w.sports[g].tss)} TSS`})),
                {label: t('chart.total'), value: `${fmtDuration(w.hours * 3600)} · ${Math.round(w.tss)} TSS`},
                {label: t('chart.kjCycling'), value: String(Math.round(w.kj))},
                {label: t('chart.activities'), value: String(w.rides)},
            ],
        };
    };
    return {model, readout};
}

// time in each zone as stacked bars: 52 weeks (opening on 12) or 12 months.
// Stacking: each series holds the running total from zone 1 up, the top
// one first, so the bars drawn later (lower zones) sit in front.
function zonesChart(data, by = 'week', colors = {}) {
    const periods = zoneTotals(data.summaries ?? [], data.today, by, by === 'month' ? 12 : 52);
    const hours = periods.map(p => p.seconds.map(s => s / 3600));
    const cumulative = (z) => hours.map(h => h.slice(0, z + 1).reduce((a, x) => a + x, 0));
    const model = {
        x: periods.map(p => daySec(p.period)),
        series: [6, 5, 4, 3, 2, 1, 0].map(z => ({label: zoneName(ZONES[z]), color: colors.zones?.[z], kind: 'bars', values: cumulative(z)})),
        ranges: by === 'month' ? [] : [['12w', t('training.weeks12')], ['52w', t('training.year1')]],
        defaultRange: by === 'month' ? 'all' : '12w',
        today: daySec(data.today),
        xFormat: (t) => {
            const d = new Date(t * 1000).toISOString().slice(0, 10);
            return by === 'month' ? fmtDay(d, {month: 'short'}) : shortDay(d);
        },
        yFormat: (v) => `${v}h`,
    };
    const readout = (i) => {
        const p = periods[i];
        if(!p) return null;
        const total = p.seconds.reduce((a, s) => a + s, 0);
        return {
            title: by === 'month' ? monthTitle(p.period) : weekTitle(p.period),
            rows: [
                ...p.seconds.map((s, z) => ({label: zoneName(ZONES[z]), color: colors.zones?.[z], value: fmtDuration(s), s})).filter(r => r.s > 0)
                    .map(({s, ...r}) => r),
                {label: t('chart.total'), value: fmtDuration(total)},
            ],
            more: [],
        };
    };
    return {model, readout};
}

const DURATION_LABEL = {5: '5 s', 60: '1 min', 300: '5 min', 1200: '20 min', 3600: '60 min'};
// 1 s … 59 s, 1 min … 59 min, 1 h, 1.5 h, 2 h
const durationLabel = s => (DURATION_LABEL[s] ?? (s < 60 ? `${s} s` : s < 3600 ? `${Math.round(s / 60)} min` : `${+(s / 3600).toFixed(1)} h`));
const recordNote = (from) => (from ? `${shortDay(from.day)}${from.name ? ` · ${from.name}` : ''}` : undefined);

// best power at 5 s … 60 min: the last 6 weeks against all time, as lines
// with points on a log time axis; W or W/kg (unit 'w' or 'wkg')
// the rider model's curve, P = CP + W′/t, over the durations it's fitted on
const MODEL_FROM = 120, MODEL_TO = 1200;
// the labelled durations on the log axis
const TICKS = [1, 5, 15, 60, 300, 1200, 3600, 7200];

const CURVE_MODES = {
    all:   {recentDays: 42, recentLabel: 'training.last6Weeks', refKey: 'allTime',     refLabel: 'training.allTime'},
    '90d': {recentDays: 90, recentLabel: 'training.last90Days', refKey: 'allTime',     refLabel: 'training.allTime'},
    prior: {recentDays: 90, recentLabel: 'training.last90Days', refKey: 'priorSeason', refLabel: 'training.priorSeason'},
};

function curveDelta(rec, ref, unit) {
    if(rec === null || ref === null || !(ref > 0)) return null;
    const diff = rec - ref;
    const pct = Math.round((diff / ref) * 1000) / 10;
    const u = unit === 'wkg' ? 'W/kg' : 'W';
    const fmt = v => (unit === 'wkg' ? Math.abs(v).toFixed(2) : String(Math.round(Math.abs(v))));
    if(Math.abs(diff) < (unit === 'wkg' ? 0.005 : 0.5)) return t('chart.matchesBest');
    const sign = diff > 0 ? '+' : '−';
    return `${sign}${fmt(diff)} ${u} (${sign}${Math.abs(pct).toFixed(1)} %)`;
}

function curveChart(data, unit = 'w', colors = {}, fit = null, compare = 'all', where = 'all') {
    const mode = CURVE_MODES[compare] ?? CURVE_MODES.all;
    const cfg = {...mode, recentLabel: t(mode.recentLabel), refLabel: t(mode.refLabel)};
    const c = powerCurve(data.summaries ?? [], data.today, {recentDays: cfg.recentDays, compare, weight: data.weight, where});
    const refBests = c[cfg.refKey] ?? c.allTime;
    const key = unit === 'wkg' ? 'wkg' : 'watts';
    const val = (v) => (v === null || v === undefined ? null : key === 'wkg' ? Math.round(v * 100) / 100 : Math.round(v));
    const show = (v) => (v === null ? '–' : key === 'wkg' ? `${v.toFixed(2)} W/kg` : `${v} W`);
    // only the durations with data (older rides keep five of them)
    const keep = WINDOWS.map((w, i) => i).filter(i => c.recent.watts[i] !== null || refBests.watts[i] !== null);
    const xs = keep.map(i => WINDOWS[i]);
    const recent = keep.map(i => val(c.recent[key][i])), all = keep.map(i => val(refBests[key][i]));
    const fromRecent = keep.map(i => c.recent.from[i]), fromAll = keep.map(i => refBests.from[i]);
    const model = {
        x: xs,
        time: false,
        log: true,
        series: [
            {label: cfg.recentLabel, color: colors.accent, width: 2.5, points: true, spanGaps: true, values: recent},
            {label: cfg.refLabel, color: colors.muted, width: 1.5, points: true, spanGaps: true, values: all},
        ],
        xTicks: TICKS.filter(t => t >= xs[0] && t <= xs.at(-1)),
        xFormat: (v) => (Number.isFinite(v) ? durationLabel(v) : ''),
    };
    const perKg = key === 'wkg' ? (data.weight > 0 ? data.weight : null) : 1;
    const fitted = fit?.ok && perKg ? xs.map(t => (t >= MODEL_FROM && t <= MODEL_TO ? val((fit.cp + fit.wprime / t) / perKg) : null)) : null;
    if(fitted) {
        model.series.push({label: t('chart.modelSeries', {cp: fit.cp, wp: (fit.wprime / 1000).toFixed(1)}), color: colors.model, width: 1.5, dash: [5, 4], values: fitted});
    }
    const readout = (i) => {
        if(i < 0 || i >= xs.length) return null;
        const from = fromRecent[i] ?? fromAll[i];
        const delta = curveDelta(recent[i], all[i], unit);
        return {
            title: durationLabel(xs[i]),
            rows: [
                {label: cfg.recentLabel, color: colors.accent, value: show(recent[i]), note: recordNote(fromRecent[i])},
                {label: cfg.refLabel, color: colors.muted, value: show(all[i]), note: recordNote(fromAll[i])},
                ...(fitted && fitted[i] !== null ? [{label: t('training.model'), color: colors.model, value: show(fitted[i]), note: t('chart.modelNote')}] : []),
            ],
            more: delta ? [t('chart.vs', {a: cfg.recentLabel, b: cfg.refLabel.toLowerCase(), delta})] : [],
            day: from?.day,   // the recent record first: today's form
        };
    };
    return {model, readout};
}

// rolling 90-day fitted CP (W, or W/kg with unit 'wkg' and a weight) and
// W′ (kJ) per week over 24 weeks, opening on 12; `year` (the Progress card):
// over 52 weeks, opening on 24. A week without a valid fit is a gap.
function cpTrendChart(data, colors = {}, {unit = 'w', year = false} = {}) {
    const rows = Array.isArray(data.trend) && data.trend.length ? data.trend : cpTrend(data.summaries ?? [], data.today, year ? 52 : 24);
    if(!rows.some(r => r.cp !== null)) return {model: {x: [], series: []}, readout: () => null, rows};
    const kjVal = w => (w === null || w === undefined ? null : Math.round(w / 100) / 10);
    const perKg = unit === 'wkg' && data.weight > 0 ? data.weight : null;
    const cpVal = cp => (cp === null ? null : perKg ? Math.round(cp / perKg * 100) / 100 : cp);
    const cpShow = cp => (cp === null ? '–' : perKg ? `${cpVal(cp).toFixed(2)} W/kg` : `${cp} W`);
    const model = {
        x: rows.map(r => daySec(r.week)),
        series: [
            {label: 'CP', color: colors.accent, width: 2.5, points: true, values: rows.map(r => cpVal(r.cp))},
            {label: 'W′', color: colors.good, width: 2, dash: [5, 4], points: true, scale: 'y2', values: rows.map(r => kjVal(r.wprime))},
        ],
        ranges: year ? [['12w', t('training.weeks12')], ['24w', t('training.weeks24')], ['52w', t('training.year1')]] : [['12w', t('training.weeks12')], ['24w', t('training.weeks24')]],
        defaultRange: year ? '24w' : '12w',
        today: daySec(data.today),
        xFormat: (t) => shortDay(new Date(t * 1000).toISOString().slice(0, 10)),
        // a tick between whole watts (a narrow range) keeps its half
        yFormat: (v) => (perKg ? `${Number(v).toFixed(2)}` : `${+Number(v).toFixed(1)} W`),
        y2Format: (v) => `${Number(v).toFixed(1)} kJ`,
    };
    const readout = (i) => {
        const r = rows[i];
        if(!r) return null;
        return {
            title: weekTitle(r.week),
            rows: [
                {label: 'CP', color: colors.accent, value: cpShow(r.cp), ...(perKg && r.cp !== null ? {note: `${r.cp} W`} : {})},
                {label: 'W′', color: colors.good, value: r.wprime === null ? '–' : `${(r.wprime / 1000).toFixed(1)} kJ`},
                ...(r.r2 !== null ? [{label: t('training.fit'), value: `R² ${r.r2.toFixed(3)}`}] : []),
            ],
            more: [r.cp === null ? t('chart.cpNone') : t('chart.cpRolling')],
        };
    };
    return {model, readout, rows};
}

// estimated FTP per week (52, opening on 12) and the set FTP
function ftpChart(data, colors = {}) {
    const est = ftpEstimates(data.summaries ?? [], data.today, 52);
    const set = Number.isFinite(data.ftp) ? data.ftp : null;
    const model = {
        x: est.map(e => daySec(e.week)),
        series: [
            {label: t('chart.setFtp'), color: colors.muted, width: 1, dash: [4, 4], values: est.map(() => set)},
            {label: t('chart.estimate'), color: colors.accent, width: 2.5, points: true, values: est.map(e => (e.ftp === null ? null : Math.round(e.ftp)))},
        ],
        ranges: [['12w', t('training.weeks12')], ['1y', t('training.year1')]],
        defaultRange: '12w',
        today: daySec(data.today),
        xFormat: (t) => shortDay(new Date(t * 1000).toISOString().slice(0, 10)),
    };
    const readout = (i) => {
        const e = est[i];
        if(!e) return null;
        const f = e.from;
        const source = !f ? t('chart.ftpNone') :
              `${t(f.seconds === 1200 ? 'chart.ftp20' : 'chart.ftp60', {w: Math.round(f.watts)})} · ${shortDay(f.day)}${f.name ? ` · ${f.name}` : ''}`;
        return {
            title: weekTitle(e.week),
            rows: [
                {label: t('chart.estimate'), color: colors.accent, value: e.ftp === null ? '–' : `${Math.round(e.ftp)} W`},
                {label: t('chart.set'), color: colors.muted, value: set === null ? '–' : `${set} W`},
            ],
            more: [source],
            day: f?.day,
        };
    };
    return {model, readout};
}

export { formModel, formChart, healthChart, volumeChart, zonesChart, curveChart, cpTrendChart, ftpChart, PAST_DAYS, AHEAD_DAYS, daySec, longDay, weekTitle, shortDay, durationLabel };
