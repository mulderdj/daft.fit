//
// The extra charts as UPlotCard models (see uplot-chart.js): {model, readout(i)}.
// The numbers come from src/analysis/insights.js.
//
//   repsChart(ride, colors)           ride = {analysis, ftp}
//   recoveryChart(ride, colors)       ride = {samples, analysis, ftp, pauses}
//   rideCurveChart(ride, colors)      ride = {samples, summaries, today, id}
//   powerHrChart(ride, colors)        ride = {samples, pauses}
//   efficiencyChart(data, colors)     data = {summaries}
//   decouplingChart(data, colors)     data = {summaries, today}
//   durabilityChart(data, dur, colors) data = {summaries, today}; dur 300 | 1200
//   readinessChart(data, x, colors)   data = {summaries, wellness}; x 'hrv' | 'sleep'
//   polarisedChart(data, colors)      data = {summaries, today}
//

import { reps, hrRecovery, rideCurve, powerHr, efficiency, decouplingTrend, durabilityTrend, readinessPairs, polarised, classifyIntensity, planCompliance, weightTrend, DURABILITY_KJ } from '../../analysis/insights.js';
import { meanMaximal } from '../../training/rider-model.js';
import { DURATIONS } from '../../training/summary.js';
import { fmtDay } from '../training/format.js';
import { t, dateLocale } from '../../i18n/index.js';
import { daySec, shortDay, durationLabel, weekTitle } from '../training/chart-models.js';

const num = x => Number.isFinite(x);
const pct = x => `${x > 0 ? '+' : x < 0 ? '−' : '±'}${Math.abs(x).toFixed(1)} %`;
const empty = () => ({model: {x: [], series: []}, readout: () => null});

// --- per ride ---------------------------------------------------------------

// a run without power: its reps by pace (as speed, so faster stands taller)
const fmtPaceS = s => (num(s) && s > 0 ? `${Math.floor(s / 60)}:${String(Math.round(s % 60)).padStart(2, '0')}` : '–');

// run: a run's reps by pace (its power, a watch's, isn't the measure of a run)
function repsChart({analysis, ftp, run = null}, c = {}) {
    const list = reps(analysis, ftp);
    if(list.length < 2) return empty();
    const byPace = (run || !list.some(r => num(r.power))) && list.some(r => num(r.pace));
    const model = {
        time: false,
        x: list.map(r => r.n),
        xTicks: list.map(r => r.n),
        xRange: [0.5, list.length + 0.5],
        xFormat: n => `${n}`,
        series: [
            byPace ? {label: t('analysis.pace'), color: c.accent, kind: 'bars', values: list.map(r => (num(r.pace) ? 1000 / r.pace : null))}
                   : {label: t('analysis.power'), color: c.accent, kind: 'bars', values: list.map(r => r.power)},
            ...(!byPace && list.some(r => num(r.target)) ? [{label: t('ride.target'), color: c.muted, values: list.map(r => r.target), dash: [5, 4], width: 2, points: true}] : []),
            ...(list.some(r => num(r.hr)) ? [
                {label: t('analysis.heartRate'), color: c.hr, values: list.map(r => r.hr), scale: 'y2', width: 2, points: true},
                {label: t('ia.maxHr'), color: c.hr, values: list.map(r => r.maxHr), scale: 'y2', width: 1, dash: [2, 3]},
            ] : []),
        ],
        yRange: byPace ? [Math.min(...list.map(r => (num(r.pace) ? 1000 / r.pace : Infinity))) * 0.9, null] : [0, null],
        yFormat: byPace ? v => fmtPaceS(1000 / v) : v => `${v}`,
        y2Format: v => `${v}`,
    };
    const readout = (i) => {
        const r = list[i];
        if(!r) return null;
        return {title: t(byPace ? 'it.rep' : 'ia.effort', {n: r.n}), rows: [
            byPace ? {label: t('analysis.pace'), color: c.accent, value: `${fmtPaceS(r.pace)} /km`}
                   : {label: t('analysis.power'), color: c.accent, value: num(r.power) ? `${r.power} W` : '–'},
            ...(num(r.target) ? [{label: t('ride.target'), color: c.muted, value: `${r.target} W`}] : []),
            ...(num(r.hr) ? [{label: t('analysis.heartRate'), color: c.hr, value: `${r.hr} bpm`, note: num(r.maxHr) ? t('ia.max', {n: r.maxHr}) : undefined}] : []),
        ], more: []};
    };
    return {model, readout, list};
}

function recoveryChart({samples, analysis, ftp, pauses}, c = {}) {
    const list = hrRecovery(samples, analysis, ftp, pauses);
    if(!list.length) return empty();
    // the bars side by side, each labelled with its effort's number (efforts
    // without a full minute after them, like 40/20s, have no bar)
    const model = {
        time: false,
        x: list.map((_, i) => i + 1),
        xTicks: list.map((_, i) => i + 1),
        xRange: [0.5, list.length + 0.5],
        xFormat: i => `${list[i - 1]?.n ?? ''}`,
        series: [{label: t('ia.drop60'), color: c.good, kind: 'bars', values: list.map(r => r.drop)}],
        // a heart rate still rising after an effort shows below zero
        yRange: [Math.min(0, ...list.map(r => r.drop)), null],
        yFormat: v => `${v}`,
    };
    const readout = (i) => {
        const r = list[i];
        if(!r) return null;
        return {title: t('ia.afterEffort', {n: r.n}), rows: [
            {label: t('ia.drop60'), color: c.good, value: `${r.drop} bpm`},
            {label: t('ia.atEnd'), value: `${r.hrEnd} bpm`},
            {label: t('ia.later60'), value: `${r.hr60} bpm`},
        ], more: []};
    };
    return {model, readout, list};
}

// a best over a longer time is one over every shorter time too: summaries that
// keep only some durations (older Garmin and intervals.icu ones) leave no gaps
function filled(bests) {
    const out = {...bests};
    let carry = null;
    for(const d of [...DURATIONS].reverse()) {
        const w = num(out[d]?.watts) ? out[d].watts : null;
        if(w !== null && (!carry || w >= carry.watts)) carry = out[d];
        else if(carry) out[d] = carry;
    }
    return out;
}

// run: a run's power (a watch's or a pod's) isn't the bike's, so no comparison
function rideCurveChart({samples, pauses = [], summaries = [], today, id, run = null}, c = {}) {
    // a best over a longer time counts for every shorter time too: stops between
    // reps let 5 min average more than any 3 min, which a curve shouldn't show as a dip
    const mine = rideCurve(samples, {run: !!run, pauses});
    let carry = null;
    for(const d of [...DURATIONS].reverse()) {
        if(num(mine[d]) && (carry === null || mine[d] >= carry)) carry = mine[d];
        else if(carry !== null && num(mine[d])) mine[d] = carry;
    }
    const others = run ? [] : summaries.filter(s => s.id !== id);
    const best = filled(meanMaximal(others, today));
    const ever = filled(meanMaximal(others, today, Infinity));
    const xs = DURATIONS.filter(d => num(mine[d]));
    if(xs.length < 3) return empty();
    const ref = d => (num(best[d]?.watts) ? best[d].watts : (num(best[d]) ? best[d] : null));
    const top = d => (num(ever[d]?.watts) ? ever[d].watts : null);
    const model = {
        time: false, log: true,
        x: xs,
        xTicks: (run ? [5, 15, 60, 300, 1200, 3600] : [1, 5, 15, 60, 300, 1200, 3600]).filter(t => t >= xs[0] && t <= xs[xs.length - 1]),
        xFormat: durationLabel,
        series: [
            ...(xs.some(d => num(ref(d))) ? [{label: t('training.last90Days'), color: c.muted, values: xs.map(ref), width: 2, dash: [5, 4], spanGaps: true}] : []),
            {label: run ? t('analysis.thisRun') : t('ia.thisRide'), color: c.accent, values: xs.map(d => mine[d]), width: 2, points: true},
            ...(xs.some(d => num(top(d))) ? [{label: t('training.allTime'), color: c.warn, values: xs.map(top), width: 1.5, spanGaps: true}] : []),
        ],
        yFormat: v => `${v}`,
    };
    const readout = (i) => {
        const d = xs[i];
        if(!num(d)) return null;
        const r = ref(d), a = top(d);
        return {title: durationLabel(d), rows: [
            {label: run ? t('analysis.thisRun') : t('ia.thisRide'), color: c.accent, value: `${mine[d]} W`, note: num(r) && r > 0 ? t('ia.ofBest90', {pct: Math.round(mine[d] / r * 100)}) : undefined},
            ...(num(r) ? [{label: t('training.last90Days'), color: c.muted, value: `${r} W`}] : []),
            ...(num(a) ? [{label: t('training.allTime'), color: c.warn, value: `${a} W`, note: a > 0 ? t('ia.ofIt', {pct: Math.round(mine[d] / a * 100)}) : undefined}] : []),
        ], more: []};
    };
    return {model, readout, mine, best: Object.fromEntries(xs.map(d => [d, ref(d)]))};
}

function powerHrChart({samples, pauses}, c = {}) {
    const pts = powerHr(samples, pauses).sort((a, b) => a.power - b.power || a.t - b.t);
    if(!pts.length) return empty();
    const model = {
        time: false,
        x: pts.map(p => p.power),
        xFormat: v => `${v} W`,
        series: [
            {label: t('analysis.firstHalf'), color: c.accent, kind: 'points', values: pts.map(p => (p.half === 1 ? p.hr : null))},
            {label: t('analysis.secondHalf'), color: c.hr, kind: 'points', values: pts.map(p => (p.half === 2 ? p.hr : null))},
        ],
        yFormat: v => `${v}`,
    };
    const readout = (i) => {
        const p = pts[i];
        if(!p) return null;
        const m = Math.floor(p.t / 60), s = p.t % 60;
        return {title: t('ia.into', {time: `${m}:${String(s).padStart(2, '0')}`}), rows: [
            {label: t('analysis.power'), value: `${p.power} W`},
            {label: t('analysis.heartRate'), color: p.half === 1 ? c.accent : c.hr, value: `${p.hr} bpm`, note: t(p.half === 1 ? 'ia.firstHalfLower' : 'ia.secondHalfLower')},
        ], more: []};
    };
    return {model, readout, points: pts};
}

// --- over time --------------------------------------------------------------

function efficiencyChart({summaries = []}, c = {}) {
    const list = efficiency(summaries);
    if(!list.length) return empty();
    const model = {
        x: list.map(p => daySec(p.day)),
        series: [
            {label: t('chart.ride'), color: c.accent, kind: 'points', values: list.map(p => p.ef)},
            {label: t('chart.days28'), color: c.good, values: list.rolling, width: 2},
        ],
        ranges: [['3m', t('training.months3')], ['1y', t('training.year1')], ['all', t('common.all')]],
        defaultRange: '1y',
        yFormat: v => v.toFixed(2),
    };
    const readout = (i) => {
        const p = list[i];
        if(!p) return null;
        return {title: shortDay(p.day), day: p.day, rows: [
            {label: t('chart.efficiency'), color: c.accent, value: p.ef.toFixed(2), note: p.name},
            {label: t('chart.mean28'), color: c.good, value: num(list.rolling[i]) ? list.rolling[i].toFixed(2) : '–'},
        ], more: []};
    };
    return {model, readout, list};
}

function decouplingChart({summaries = [], today}, c = {}) {
    const list = decouplingTrend(summaries);
    if(!list.length) return empty();
    const model = {
        x: list.map(p => daySec(p.day)),
        series: [
            {label: t('chart.threshold5'), color: c.muted, width: 1, dash: [4, 4], values: list.map(() => 5)},
            {label: t('chart.ride'), color: c.accent, kind: 'points', values: list.map(p => p.decoupling)},
            {label: t('chart.days28'), color: c.good, values: list.rolling, width: 2},
        ],
        ranges: [['3m', t('training.months3')], ['1y', t('training.year1')], ['all', t('common.all')]],
        defaultRange: '1y',
        ...(today ? {today: daySec(today)} : {}),
        yFormat: v => `${v} %`,
        marks: {zero: true},
    };
    const readout = (i) => {
        const p = list[i];
        if(!p) return null;
        return {
            title: shortDay(p.day),
            day: p.day,
            rows: [
                {label: t('chart.decoupling'), color: c.accent, value: `${p.decoupling.toFixed(1)} %`, note: p.name},
                {label: t('chart.mean28'), color: c.good, value: num(list.rolling[i]) ? `${list.rolling[i].toFixed(1)} %` : '–'},
            ],
            more: [p.decoupling < 5 ? t('chart.decUnder') : t('chart.decOver')],
        };
    };
    return {model, readout, list};
}

// thousands in the rider's way of writing them (1,000 · 1 000 · 1.000)
const fmtNum = n => n.toLocaleString(dateLocale() ?? 'en-US');
const kjLabel = kj => t('chart.afterKj', {kj: fmtNum(kj)});

function durabilityChart({summaries = [], today}, duration = 300, c = {}) {
    const colorOf = {1000: c.accent, 2000: c.good, 3000: c.warn};
    const byKj = DURABILITY_KJ.map(kj => ({kj, rows: durabilityTrend(summaries, today, {kj, duration, weeks: 52})}))
        .filter(g => g.rows.some(r => r.pct !== null));
    if(!byKj.length) return {...empty(), thresholds: []};
    const weeks = byKj[0].rows.map(r => r.week);
    const allPct = byKj.flatMap(g => g.rows.map(r => r.pct).filter(num));
    const minY = Math.min(85, Math.max(0, Math.floor((Math.min(...allPct) - 5) / 5) * 5));
    const model = {
        x: weeks.map(w => daySec(w)),
        series: byKj.map(g => ({
            label: kjLabel(g.kj),
            color: colorOf[g.kj],
            width: 2,
            points: true,
            values: g.rows.map(r => r.pct),
        })),
        ranges: [['12w', t('training.weeks12')], ['1y', t('training.year1')]],
        defaultRange: '12w',
        today: daySec(today),
        xFormat: t => shortDay(new Date(t * 1000).toISOString().slice(0, 10)),
        yRange: [minY, 100],
        yFormat: v => `${v} %`,
    };
    const readout = (i) => {
        const w = weeks[i];
        if(!w) return null;
        const rows = [];
        let day;
        for(const g of byKj) {
            const r = g.rows[i];
            if(!r || r.pct === null) continue;
            day = r.from?.day ?? day;
            rows.push({
                label: kjLabel(g.kj),
                color: colorOf[g.kj],
                value: `${Math.round(r.pct)} %`,
                note: `${t('chart.ofFresh', {w: r.watts, fresh: r.fresh})}${r.from?.name ? ` · ${r.from.name}` : ''}`,
            });
        }
        return {
            title: weekTitle(w),
            rows,
            more: rows.length ? [] : [t('chart.noKj', {kj: fmtNum(1000)})],
            ...(day ? {day} : {}),
        };
    };
    return {model, readout, thresholds: byKj.map(g => g.kj)};
}

function readinessChart({summaries = [], wellness = []}, x = 'hrv', c = {}) {
    const out = readinessPairs(summaries, wellness, x);
    const pts = [...out.points].sort((a, b) => a.x - b.x);
    if(!pts.length) return {...empty(), stats: out};
    const model = {
        time: false,
        x: pts.map(p => p.x),
        xFormat: x === 'sleep' ? v => `${v} h` : v => `${v > 0 ? '+' : ''}${v} %`,
        series: [{label: t('chart.ride'), color: c.accent, kind: 'points', values: pts.map(p => p.y)}],
        yFormat: v => `${v > 0 ? '+' : ''}${v} %`,
        marks: {zero: true},
    };
    const readout = (i) => {
        const p = pts[i];
        if(!p) return null;
        return {title: shortDay(p.day), day: p.day, rows: [
            {label: x === 'sleep' ? t('training.sleep') : t('training.hrv'), value: x === 'sleep' ? `${p.x} h` : t('chart.ofNormal', {pct: pct(p.x)})},
            {label: t('chart.efficiency'), color: c.accent, value: t('chart.ofUsual', {pct: pct(p.y)}), note: p.name},
        ], more: []};
    };
    return {model, readout, stats: out};
}

function polarisedChart({summaries = [], today}, c = {}) {
    const weeks = polarised(summaries, today, 52);
    const classification = classifyIntensity(summaries, today, {weeks: 4});
    if(!weeks.some(w => w.seconds > 0)) return {...empty(), classification};
    const p = v => Math.round(v * 1000) / 10;
    const model = {
        x: weeks.map(w => daySec(w.week)),
        // stacked: each bar is drawn up to its running total
        series: [
            {label: t('chart.hardZ'), color: c.hard, kind: 'bars', values: weeks.map(w => (w.seconds ? 100 : null))},
            {label: t('chart.middleZ'), color: c.middle, kind: 'bars', values: weeks.map(w => (w.seconds ? p(w.easy + w.middle) : null))},
            {label: t('chart.easyZ'), color: c.easy, kind: 'bars', values: weeks.map(w => (w.seconds ? p(w.easy) : null))},
        ],
        ranges: [['12w', t('training.weeks12')], ['52w', t('training.year1')]],
        defaultRange: '12w',
        today: daySec(today),
        xFormat: t => shortDay(new Date(t * 1000).toISOString().slice(0, 10)),
        yRange: [0, 100],
        yFormat: v => `${v} %`,
    };
    const readout = (i) => {
        const w = weeks[i];
        if(!w || !w.seconds) return null;
        return {title: weekTitle(w.week), rows: [
            {label: t('chart.easyZ'), color: c.easy, value: `${Math.round(w.easy * 100)} %`},
            {label: t('chart.middleZ'), color: c.middle, value: `${Math.round(w.middle * 100)} %`},
            {label: t('chart.hardZ'), color: c.hard, value: `${Math.round(w.hard * 100)} %`},
        ], more: []};
    };
    return {model, readout, weeks, classification};
}

function complianceChart({plan = [], summaries = [], today, ftp = 250}, metric = 'workouts', c = {}) {
    const out = planCompliance(plan, summaries, today, {weeks: 24, blockWeeks: 4, ftp});
    const rows = out.weeks;
    if(!rows.some(w => w.due > 0)) return {...empty(), compliance: out};
    const byLoad = metric === 'load';
    if(byLoad && !rows.some(w => w.loadPct !== null)) return {...empty(), compliance: out};
    const model = byLoad ? {
        x: rows.map(w => daySec(w.week)),
        series: [
            {label: t('chart.target100'), color: c.muted, width: 1, dash: [4, 4], values: rows.map(() => 100)},
            {label: t('chart.loadAdh'), color: c.accent, kind: 'bars', values: rows.map(w => w.loadPct)},
            ...(rows.some(w => w.durationPct !== null) ? [{label: t('chart.durAdh'), color: c.good, width: 2, points: true, values: rows.map(w => w.durationPct)}] : []),
        ],
        ranges: [['12w', t('training.weeks12')], ['24w', t('training.weeks24')]],
        defaultRange: '12w',
        today: daySec(today),
        xFormat: t => shortDay(new Date(t * 1000).toISOString().slice(0, 10)),
        yRange: [0, null],
        yFormat: v => `${Math.round(v)} %`,
    } : {
        x: rows.map(w => daySec(w.week)),
        // stacked: due (done + missed) behind, completed in front
        series: [
            {label: t('chart.missed'), color: c.warn, kind: 'bars', values: rows.map(w => (w.due > 0 ? w.due : null))},
            {label: t('chart.completed'), color: c.good, kind: 'bars', values: rows.map(w => (w.due > 0 ? w.done : null))},
        ],
        ranges: [['12w', t('training.weeks12')], ['24w', t('training.weeks24')]],
        defaultRange: '12w',
        today: daySec(today),
        xFormat: t => shortDay(new Date(t * 1000).toISOString().slice(0, 10)),
        yRange: [0, null],
        yFormat: v => (Number.isInteger(v) ? `${v}` : ''),
    };
    const readout = (i) => {
        const w = rows[i];
        if(!w) return null;
        if(w.due === 0 && w.upcoming === 0) return {title: weekTitle(w.week), rows: [], more: [t('chart.noPlanned')]};
        return {
            title: weekTitle(w.week),
            rows: [
                ...(w.due > 0 ? [{label: t('chart.completed'), color: c.good, value: t('chart.ofN', {done: w.done, due: w.due}), note: `${w.completionPct} %`}] : []),
                ...(w.missed > 0 ? [{label: t('chart.missed'), color: c.warn, value: String(w.missed)}] : []),
                ...(w.upcoming > 0 ? [{label: t('chart.upcoming'), color: c.muted, value: String(w.upcoming)}] : []),
                ...(w.loadPct !== null ? [{label: t('chart.load'), color: c.accent, value: `${w.loadPct} %`, note: `${Math.round(w.actualTss)} / ${Math.round(w.plannedTss)} TSS`}] : []),
                ...(w.durationPct !== null ? [{label: t('chart.duration'), color: c.good, value: `${w.durationPct} %`}] : []),
            ],
            more: [],
        };
    };
    return {model, readout, compliance: out};
}

// weekly weight (kg, left) and W/kg at CP or FTP (right)
function weightChart({summaries = [], wellness = [], today, ftp = 0}, c = {}) {
    const rows = weightTrend({summaries, wellness, today, ftp, weeks: 52});
    if(!rows.some(r => r.weight !== null)) return {...empty(), rows};
    // a few kilos either side, so a real change shows instead of a flat line from 0
    const kg = rows.map(r => r.weight).filter(num);
    const wkg = rows.map(r => r.wkg).filter(num);
    const model = {
        x: rows.map(r => daySec(r.week)),
        series: [
            {label: t('chart.weight'), color: c.accent, width: 2, points: true, values: rows.map(r => r.weight)},
            {label: 'W/kg', color: c.good, width: 2, points: true, scale: 'y2', values: rows.map(r => r.wkg)},
        ],
        ranges: [['12w', t('training.weeks12')], ['1y', t('training.year1')]],
        defaultRange: '12w',
        ...(today ? {today: daySec(today)} : {}),
        xFormat: t => shortDay(new Date(t * 1000).toISOString().slice(0, 10)),
        yRange: [Math.floor(Math.min(...kg)) - 2, Math.ceil(Math.max(...kg)) + 2],
        yFormat: v => `${v} kg`,
        ...(wkg.length ? {y2Range: [Math.floor((Math.min(...wkg) - 0.2) * 10) / 10, Math.ceil((Math.max(...wkg) + 0.2) * 10) / 10]} : {}),
        y2Format: v => v.toFixed(1),
    };
    const readout = (i) => {
        const r = rows[i];
        if(!r) return null;
        return {
            title: weekTitle(r.week),
            rows: [
                {label: t('chart.weight'), color: c.accent, value: r.weight !== null ? `${r.weight.toFixed(1)} kg` : '–',
                    note: r.source === 'weigh-ins' ? t('chart.weighIns') : r.source === 'rides' ? t('chart.fromRides') : ''},
                {label: 'W/kg', color: c.good, value: r.wkg !== null ? r.wkg.toFixed(2) : '–',
                    note: r.basis && r.power ? `${r.basis} ${r.power} W` : ''},
            ],
            more: r.weight === null ? [t('chart.noWeight')] : [],
        };
    };
    return {model, readout, rows};
}

export { repsChart, recoveryChart, rideCurveChart, powerHrChart, efficiencyChart, decouplingChart, durabilityChart, readinessChart, polarisedChart, complianceChart, weightChart };
