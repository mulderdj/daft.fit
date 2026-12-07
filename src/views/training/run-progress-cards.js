//
// Running progress cards (training/run-progress.js):
//   <pace-curve-card>      best grade-adjusted pace per duration, 6 weeks vs ever, critical speed
//   <run-fitness-card>     VDOT or critical speed per week, race predictions, marathon shape
//   <run-efficiency-card>  heart rate against pace (score), speed per heartbeat (EF), decoupling
//   <run-load-card>        running fitness and fatigue, distance spikes, consistency
//   <run-form-card>        cadence, ground contact, vertical ratio, step length at the usual pace
//
// data = {today, summaries}
//

import { ToggleCard } from './progress-cards.js';
import { token } from './uplot-chart.js';
import { daySec, shortDay, durationLabel } from './chart-models.js';
import {
    paceCurve, criticalSpeed, csMissing, runningCp, csTrend, vdotTrend, marathonShape, predictions,
    efficiencyTrend, decouplingTrend, runLoad, spikes, consistency, formTrend, formBand, FORM_METRICS,
} from '../../training/run-progress.js';
import { fmtPace } from '../../analysis/run.js';
import { esc } from './format.js';

const colors = el => ({accent: token(el, '--accent'), good: token(el, '--good'), warn: token(el, '--warn'), muted: token(el, '--muted'), hr: token(el, '--hr')});
const empty = () => ({model: {x: [], series: []}, readout: () => null});
const paceText = v => (v > 0 ? `${fmtPace(1000 / v)} /km` : '–');
const note = from => (from ? `${shortDay(from.day)}${from.name ? ` · ${from.name}` : ''}` : undefined);
const clock = s => {
    if(!(s > 0)) return '–';
    const t = Math.round(s), h = Math.floor(t / 3600), m = Math.floor(t / 60) % 60, sec = t % 60;
    return h ? `${h}:${String(m).padStart(2, '0')}:${String(sec).padStart(2, '0')}` : `${m}:${String(sec).padStart(2, '0')}`;
};
const TICKS = [60, 300, 1200, 3600, 7200];
const TRENDS = [['3m', '3 months'], ['1y', '1 year'], ['all', 'All']];

// --- pace curve -------------------------------------------------------------

function paceCurveChart(data, c = {}) {
    const curve = paceCurve(data.summaries ?? [], data.today);
    const keep = curve.durations.map((d, i) => i).filter(i => curve.recent[i] || curve.allTime[i]);
    if(!keep.length) return {...empty(), cs: null};
    const xs = keep.map(i => curve.durations[i]);
    const recent = keep.map(i => curve.recent[i]?.speed ?? null);
    const ever = keep.map(i => curve.allTime[i]?.speed ?? null);
    const points = keep.map(i => ({seconds: curve.durations[i], speed: curve.recent[i]?.speed ?? null})).filter(p => p.speed !== null);
    const cs = criticalSpeed(points);
    const missing = cs ? null : csMissing(points);
    const cp = runningCp(data.summaries ?? [], data.today);
    // plain pace next to GAP: the gap between them is what the hills cost
    const plain = paceCurve(data.summaries ?? [], data.today, {field: 'bestPace'});
    const plainRecent = keep.map(i => plain.recent[i]?.speed ?? null);
    const model = {
        x: xs, time: false, log: true,
        series: [
            {label: 'Last 6 weeks', color: c.accent, width: 2.5, points: true, spanGaps: true, values: recent},
            {label: 'All time', color: c.muted, width: 1.5, points: true, spanGaps: true, values: ever},
            ...(plainRecent.some(v => v !== null) ? [{label: 'Pace, last 6 weeks', color: c.accent, width: 1, dash: [2, 3], spanGaps: true, values: plainRecent}] : []),
        ],
        xTicks: TICKS.filter(t => t >= xs[0] && t <= xs.at(-1)),
        xFormat: v => (Number.isFinite(v) ? durationLabel(v) : ''),
        yFormat: v => fmtPace(1000 / v),
    };
    const fitted = cs ? xs.map(t => (t >= 180 && t <= 1200 ? cs.cs + cs.dprime / t : null)) : null;
    if(fitted) model.series.push({label: 'Critical speed model', color: c.good, width: 1.5, dash: [5, 4], values: fitted});
    const readout = i => {
        if(i < 0 || i >= xs.length) return null;
        const k = keep[i];
        return {
            title: durationLabel(xs[i]),
            rows: [
                {label: 'Last 6 weeks', color: c.accent, value: paceText(recent[i]), note: note(curve.recent[k])},
                {label: 'All time', color: c.muted, value: paceText(ever[i]), note: note(curve.allTime[k])},
                ...(plainRecent[i] ? [{label: 'Pace (not graded)', color: c.accent, value: paceText(plainRecent[i]), note: note(plain.recent[k])}] : []),
                ...(fitted?.[i] ? [{label: 'Model', color: c.good, value: paceText(fitted[i]), note: 'CS + D′ / time'}] : []),
            ],
            more: [],
            day: curve.recent[k]?.day ?? curve.allTime[k]?.day,
        };
    };
    return {model, readout, cs, missing, cp};
}

class PaceCurveCard extends ToggleCard {
    get title() { return 'Pace curve'; }
    emptyText() { return 'Runs whose file has been read show up here (grade-adjusted pace).'; }
    foot() {
        const cs = this.result?.cs;
        const legend = '<p class="card__note pc-legend"><span class="pc-key pc-key--recent"></span> Last 6 weeks <span class="pc-key pc-key--all"></span> All time' +
            (cs ? ' <span class="pc-key pc-key--good"></span> Model' : '') + '</p>';
        const what = cs ?
            `<p class="card__note" data-k="cs"><span data-term="criticalSpeed">Critical speed</span> ${fmtPace(cs.pace)} /km, D′ ${cs.dprime} m: about the pace you can hold for 30–60 minutes, and how far you can run faster than that.</p>` :
            `<p class="card__note" data-k="cs">Critical speed needs hard efforts of about 3, 5–10 and 20 minutes in the last 6 weeks.${this.result?.missing ? ` Missing: ${esc(this.result.missing)}` : ''}</p>`;
        const cp = this.result?.cp;
        const power = Number.isFinite(cp?.cp) ?
            `<p class="card__note" data-k="run-cp">Running CP ${cp.cp} W, W′ ${(cp.wprime / 1000).toFixed(1)} kJ, from ${cp.runs} runs with one device's power. Shown only: running load (rTSS) stays on pace.</p>` : '';
        return legend + what + power + '<p class="card__note">Grade-adjusted pace, so hills don\'t hide fitness. Treadmill and virtual runs are left out.</p>';
    }
    chart() {
        this.result = paceCurveChart(this.data, colors(this));
        return this.result;
    }
}

// --- fitness: VDOT or critical speed per week --------------------------------

function runFitnessChart(data, option = 'vdot', c = {}) {
    if(option === 'cs') {
        const t = csTrend(data.summaries ?? [], data.today, {weeks: 52});
        if(!t.some(w => w.cs !== null)) return {...empty(), trend: null};
        const model = {
            x: t.map(w => daySec(w.week)),
            series: [{label: 'Critical speed', color: c.accent, width: 2.5, points: true, spanGaps: true, values: t.map(w => w.cs)}],
            ranges: [['3m', '3 months'], ['1y', '1 year']], defaultRange: '3m',
            today: daySec(data.today),
            yFormat: v => fmtPace(1000 / v),
        };
        const readout = i => {
            const w = t[i];
            if(!w) return null;
            return {title: `Week of ${shortDay(w.week)}`, rows: [
                {label: 'Critical speed', color: c.accent, value: w.cs ? `${fmtPace(w.pace)} /km` : '–'},
                {label: 'D′', value: w.dprime ? `${w.dprime} m` : '–'},
            ], more: ['From the best efforts of the 8 weeks before']};
        };
        return {model, readout, trend: null};
    }
    const trend = vdotTrend(data.summaries ?? [], data.today, {weeks: 52});
    const pts = trend.points;
    if(!pts.some(p => p.vdot !== null || p.effort)) return {...empty(), trend};
    const model = {
        x: pts.map(p => daySec(p.week)),
        series: [
            {label: 'VDOT', color: c.accent, width: 2.5, spanGaps: true, values: pts.map(p => p.vdot)},
            {label: 'Best effort', color: c.muted, kind: 'points', values: pts.map(p => p.effort?.vdot ?? null)},
        ],
        ranges: [['3m', '3 months'], ['1y', '1 year']], defaultRange: '1y',
        today: daySec(data.today),
        yFormat: v => v.toFixed(0),
    };
    const readout = i => {
        const p = pts[i];
        if(!p) return null;
        return {title: `Week of ${shortDay(p.week)}`, rows: [
            {label: 'VDOT', color: c.accent, value: p.vdot !== null ? p.vdot.toFixed(1) : '–', note: 'Pace against heart rate, 30 days'},
            {label: 'Best effort', color: c.muted, value: p.effort ? p.effort.vdot.toFixed(1) : '–',
                note: p.effort ? `${clock(p.effort.seconds)} for ${(p.effort.metres / 1000).toFixed(p.effort.metres % 1000 ? 2 : 0)} km, ${shortDay(p.effort.day)}` : undefined},
        ], more: [], day: p.effort?.day};
    };
    return {model, readout, trend};
}

class RunFitnessCard extends ToggleCard {
    get title() { return 'Running fitness'; }
    get defaultOption() { return 'vdot'; }
    get options() { return [['vdot', 'VDOT'], ['cs', 'Critical speed']]; }
    emptyText() { return 'Runs with heart rate show up here.'; }
    foot() {
        if(this.option === 'cs') return '<p class="card__note">Critical speed per week, from your best grade-adjusted efforts of 3–20 minutes in the 8 weeks before. Weeks without hard efforts stay empty.</p>';
        const t = this.result?.trend;
        const latest = t ? [...t.points].reverse().find(p => p.vdot !== null) : null;
        const shape = latest ? marathonShape(this.data.summaries ?? [], this.data.today, latest.vdot) : null;
        const rows = latest ? predictions(latest.vdot, shape?.shape ?? null).map(p => `<tr><th scope="row">${esc(p.label)}</th>
            <td>${clock(p.seconds)} <small>${fmtPace(p.seconds / p.metres * 1000)} /km</small></td>
            <td>${p.ready === null ? '–' : `${Math.round(p.ready * 100)} %`}</td></tr>`).join('') : '';
        const table = rows ? `<table class="rc-table" data-k="predict"><thead><tr><th></th><th scope="col">Prediction</th><th scope="col">Trained for it</th></tr></thead><tbody>${rows}</tbody></table>` : '';
        const shapeNote = shape ? `<p class="card__note" data-k="shape"><span data-term="marathonShape">Marathon shape</span> ${Math.round(shape.shape * 100)} %: ${shape.weeklyKm} km a week over 26 weeks (VDOT ${latest.vdot.toFixed(0)} asks about ${shape.weeklyTarget}), long runs ${Math.round(shape.long * 100)} % (toward ${shape.longTarget} km).</p>` : '';
        const how = t?.hrMax ? `<p class="card__note"><span data-term="vdot">VDOT</span> (Jack Daniels) from each run's grade-adjusted pace against its heart rate (maximum ${t.hrMax} bpm, the highest of the year)${t.factor !== 1 ? `, corrected by ${Math.round((t.factor - 1) * 100)} % from your best all-out run` : ''}. Points: your best effort of the 90 days before. Predictions assume training for the distance.</p>` : '';
        return table + shapeNote + how;
    }
    chart() {
        this.result = runFitnessChart(this.data, this.option ?? this.defaultOption, colors(this));
        return this.result;
    }
}

// --- efficiency ---------------------------------------------------------------

function runEfficiencyChart(data, option = 'score', c = {}) {
    if(option === 'decoupling') {
        const list = decouplingTrend(data.summaries ?? []);
        if(!list.length) return empty();
        const model = {
            x: list.map(p => daySec(p.day)),
            series: [
                {label: '5 % threshold', color: c.muted, width: 1, dash: [4, 4], values: list.map(() => 5)},
                {label: 'Run', color: c.accent, kind: 'points', values: list.map(p => p.decoupling)},
                {label: '28 days', color: c.good, values: list.map(p => p.rolling), width: 2},
            ],
            ranges: TRENDS, defaultRange: '1y', today: daySec(data.today),
            yFormat: v => `${v} %`, marks: {zero: true},
        };
        const readout = i => {
            const p = list[i];
            return p ? {title: shortDay(p.day), day: p.day, rows: [
                {label: 'Decoupling', color: c.accent, value: `${p.decoupling} %`, note: p.name},
                {label: '28-day mean', color: c.good, value: p.rolling !== null ? `${p.rolling} %` : '–'},
            ], more: []} : null;
        };
        return {model, readout};
    }
    const all = efficiencyTrend(data.summaries ?? []);
    const list = option === 'score' ? all.filter(p => p.score !== null) : all;
    if(!list.length) return empty();
    const key = option === 'score' ? 'score' : 'ef', roll = option === 'score' ? 'scoreRolling' : 'efRolling';
    const show = v => (v === null || v === undefined ? '–' : option === 'score' ? `${v.toFixed(1)} %` : v.toFixed(2));
    const model = {
        x: list.map(p => daySec(p.day)),
        series: [
            ...(option === 'score' ? [{label: 'Usual', color: c.muted, width: 1, dash: [4, 4], values: list.map(() => 100)}] : []),
            {label: 'Run', color: c.accent, kind: 'points', values: list.map(p => p[key])},
            {label: '28 days', color: c.good, values: list.map(p => p[roll]), width: 2},
        ],
        ranges: TRENDS, defaultRange: '1y', today: daySec(data.today),
        yFormat: v => (option === 'score' ? `${v}` : v.toFixed(2)),
    };
    const readout = i => {
        const p = list[i];
        return p ? {title: shortDay(p.day), day: p.day, rows: [
            {label: option === 'score' ? 'Score' : 'Efficiency', color: c.accent, value: show(p[key]), note: p.name},
            {label: '28-day mean', color: c.good, value: show(p[roll])},
            {label: 'Pace', value: paceText(p.speed), note: `${Math.round(p.avgHr)} bpm`},
        ], more: []} : null;
    };
    return {model, readout};
}

const EFFICIENCY_NOTES = {
    score: 'The heart rate your runs of the 6 weeks before predict for each run\'s pace, against the one it took: above 100 the run was easier than usual. Heat, illness and tiredness push it down without fitness lost: watch the 28-day line.',
    ef: 'Grade-adjusted pace per heartbeat (metres a minute ÷ average heart rate), runs of 15 minutes or more. Going up: faster at the same heart rate.',
    decoupling: 'How much pace per heartbeat dropped in the second half of runs of 45 minutes or more. Under 5 %: your endurance held; falling over the weeks: it grows.',
};

class RunEfficiencyCard extends ToggleCard {
    get title() { return 'Running efficiency'; }
    get defaultOption() { return 'score'; }
    get options() { return [['score', 'Score'], ['ef', 'EF'], ['decoupling', 'Decoupling']]; }
    emptyText() {
        return this.option === 'score' ? 'Needs 5 runs with heart rate in 6 weeks before a run can be scored.' : 'Runs with heart rate and pace show up here.';
    }
    foot() { return `<p class="card__note">${EFFICIENCY_NOTES[this.option ?? this.defaultOption]}</p>`; }
    chart() { return runEfficiencyChart(this.data, this.option ?? this.defaultOption, colors(this)); }
}

// --- load ---------------------------------------------------------------------

function runLoadChart(data, c = {}) {
    const rows = runLoad(data.summaries ?? [], data.today, 365);
    if(!rows.some(r => r.tss > 0)) return empty();
    const model = {
        x: rows.map(r => daySec(r.day)),
        series: [
            // a run's load (often 50–100) on its own axis, so fitness and fatigue (10–40) keep their shape
            {label: 'Load', color: c.muted, kind: 'bars', scale: 'y2', values: rows.map(r => r.tss || null)},
            {label: 'Fitness', color: c.accent, width: 2.5, values: rows.map(r => r.ctl)},
            {label: 'Fatigue', color: c.hr, width: 1.5, values: rows.map(r => r.atl)},
        ],
        y2Range: [0, Math.max(...rows.map(r => r.tss)) * 1.15],
        y2Format: v => `${Math.round(v)}`,
        ranges: [['3m', '3 months'], ['1y', '1 year']], defaultRange: '3m',
        today: daySec(data.today),
    };
    const readout = i => {
        const r = rows[i];
        return r ? {title: shortDay(r.day), day: r.day, rows: [
            {label: 'Fitness', color: c.accent, value: String(Math.round(r.ctl))},
            {label: 'Fatigue', color: c.hr, value: String(Math.round(r.atl))},
            ...(r.tss ? [{label: 'Load', color: c.muted, value: String(Math.round(r.tss))}] : []),
        ], more: []} : null;
    };
    return {model, readout};
}

class RunLoadCard extends ToggleCard {
    get title() { return 'Running load'; }
    emptyText() { return 'Runs with a load (from pace, heart rate or a rating) show up here.'; }
    foot() {
        const s = spikes(this.data.summaries ?? [], this.data.today, 30);
        const c = consistency(this.data.summaries ?? [], this.data.today, 12);
        const last = s.runs.filter(r => r.spike).at(-1);
        const warn = last ? `<p class="card__note pc-nudge" data-k="spike">${esc(shortDay(last.day))}: ${last.km} km, ${last.pct} % longer than your longest run of the 30 days before (${last.longest} km). Single runs that jump more than 10 % go with more overuse injuries.</p>` : '';
        const cap = s.cap ? `<p class="card__note" data-k="cap">Longest run of the last 30 days: ${s.longest30} km; up to ${s.cap} km stays within 10 %.</p>` : '';
        const cons = `<p class="card__note" data-k="consistency">Last 12 weeks: ran in ${c.weeksRun} of ${c.weeks} weeks, ${c.perWeek} runs a week${c.streak > 1 ? `, ${c.streak} weeks in a row now` : ''}${c.longestBreak !== null ? `; longest break ${c.longestBreak} days (90 days)` : ''}.</p>`;
        const how = '<p class="card__note">Fitness and fatigue from runs only (42 and 7 days), the same load as on the form card; bars: each day\'s load (right axis).</p>';
        return warn + cap + cons + how;
    }
    chart() { return runLoadChart(this.data, colors(this)); }
}

// --- form -----------------------------------------------------------------------

const BAND_NAMES = {purple: 'purple (top 5 %)', blue: 'blue (top 30 %)', green: 'green (middle)', orange: 'orange (bottom 30 %)', red: 'red (bottom 5 %)'};

function runFormChart(data, metric = 'cadence', c = {}) {
    const t = formTrend(data.summaries ?? [], metric, data.today);
    const m = FORM_METRICS[metric];
    if(!t.runs.length) return {...empty(), trend: t};
    const show = v => (num(v) ? `${v.toFixed(m.digits)} ${m.unit}` : '–');
    const model = {
        x: t.runs.map(p => daySec(p.day)),
        series: [
            {label: 'Run', color: c.accent, kind: 'points', values: t.runs.map(p => p.value)},
            {label: '28 days', color: c.good, values: t.runs.map(p => p.rolling), width: 2},
        ],
        ranges: TRENDS, defaultRange: '1y', today: daySec(data.today),
        yFormat: v => v.toFixed(m.digits),
    };
    const readout = i => {
        const p = t.runs[i];
        return p ? {title: shortDay(p.day), day: p.day, rows: [
            {label: `At ${fmtPace(t.pace)} /km`, color: c.accent, value: show(p.value), note: p.name},
            {label: '28-day mean', color: c.good, value: show(p.rolling)},
            {label: 'Measured', value: show(p.raw), note: `at ${paceText(p.speed)}`},
        ], more: []} : null;
    };
    return {model, readout, trend: t};
}

const num = x => typeof x === 'number' && Number.isFinite(x);

class RunFormCard extends ToggleCard {
    get title() { return 'Running form'; }
    get defaultOption() { return 'cadence'; }
    get options() { return [['cadence', 'Cadence'], ['stanceTime', 'Contact'], ['verticalRatio', 'Vert. ratio'], ['stepLength', 'Step']]; }
    emptyText() { return 'Runs with running dynamics (a Garmin watch; ground contact and vertical ratio need a chest strap or pod) show up here.'; }
    foot() {
        const metric = this.option ?? this.defaultOption;
        const t = this.result?.trend;
        const m = FORM_METRICS[metric];
        const last = t?.runs?.at(-1);
        const band = last ? formBand(metric, last.rolling) : null;
        const now = last && num(last.rolling) ? `<p class="card__note" data-k="form-now">Last 28 days: ${last.rolling.toFixed(m.digits)} ${m.unit} at ${fmtPace(t.pace)} /km${band ? `, Garmin's ${BAND_NAMES[band]}` : ''}.</p>` : '';
        return `${now}<p class="card__note">Each run's value moved to your usual pace (${t?.pace ? `${fmtPace(t.pace)} /km` : 'the median of the year'}), since ${m.label.toLowerCase()} changes with speed: the line shows your form changing, not your pace. ${m.up ? 'Higher' : 'Lower'} is usually better, within reason.</p>`;
    }
    chart() {
        this.result = runFormChart(this.data, this.option ?? this.defaultOption, colors(this));
        return this.result;
    }
}

customElements.define('pace-curve-card', PaceCurveCard);
customElements.define('run-form-card', RunFormCard);
customElements.define('run-fitness-card', RunFitnessCard);
customElements.define('run-efficiency-card', RunEfficiencyCard);
customElements.define('run-load-card', RunLoadCard);

export { PaceCurveCard, RunFitnessCard, RunEfficiencyCard, RunLoadCard, RunFormCard, paceCurveChart, runFitnessChart, runEfficiencyChart, runLoadChart, runFormChart };
