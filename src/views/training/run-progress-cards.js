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
import { t as tr, getLocale } from '../../i18n/index.js';

const colors = el => ({accent: token(el, '--accent'), good: token(el, '--good'), warn: token(el, '--warn'), muted: token(el, '--muted'), hr: token(el, '--hr')});
const empty = () => ({model: {x: [], series: []}, readout: () => null});
const paceText = v => (v > 0 ? `${fmtPace(1000 / v)} /km` : '–');
const note = from => (from ? `${shortDay(from.day)}${from.name ? ` · ${from.name}` : ''}` : undefined);
const clock = s => {
    if(!(s > 0)) return '–';
    const t = Math.round(s), h = Math.floor(t / 3600), m = Math.floor(t / 60) % 60, sec = t % 60;
    return h ? `${h}:${String(m).padStart(2, '0')}:${String(sec).padStart(2, '0')}` : `${m}:${String(sec).padStart(2, '0')}`;
};
const TICKS = [15, 60, 300, 1200, 3600, 7200];
const trends = () => [['3m', tr('training.months3')], ['1y', tr('training.year1')], ['all', tr('common.all')]];
const recentYear = () => [['3m', tr('training.months3')], ['1y', tr('training.year1')]];
const span = (term, text) => `<span data-term="${term}">${esc(text)}</span>`;
const RACE_KEY = {21097: 'rp.half', 42195: 'rp.marathon'};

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
    const missing = cs ? null : csMissing(points, getLocale());
    const cp = runningCp(data.summaries ?? [], data.today);
    // plain pace next to GAP: the gap between them is what the hills cost
    const plain = paceCurve(data.summaries ?? [], data.today, {field: 'bestPace'});
    const plainRecent = keep.map(i => plain.recent[i]?.speed ?? null);
    const model = {
        x: xs, time: false, log: true,
        series: [
            {label: tr('training.last6Weeks'), color: c.accent, width: 2.5, points: true, spanGaps: true, values: recent},
            {label: tr('training.allTime'), color: c.muted, width: 1.5, points: true, spanGaps: true, values: ever},
            ...(plainRecent.some(v => v !== null) ? [{label: tr('rp.paceRecent'), color: c.accent, width: 1, dash: [2, 3], spanGaps: true, values: plainRecent}] : []),
        ],
        xTicks: TICKS.filter(t => t >= xs[0] && t <= xs.at(-1)),
        xFormat: v => (Number.isFinite(v) ? durationLabel(v) : ''),
        yFormat: v => fmtPace(1000 / v),
    };
    const fitted = cs ? xs.map(t => (t >= 180 && t <= 1200 ? cs.cs + cs.dprime / t : null)) : null;
    if(fitted) model.series.push({label: tr('rp.csModel'), color: c.good, width: 1.5, dash: [5, 4], values: fitted});
    const readout = i => {
        if(i < 0 || i >= xs.length) return null;
        const k = keep[i];
        return {
            title: durationLabel(xs[i]),
            rows: [
                {label: tr('training.last6Weeks'), color: c.accent, value: paceText(recent[i]), note: note(curve.recent[k])},
                {label: tr('training.allTime'), color: c.muted, value: paceText(ever[i]), note: note(curve.allTime[k])},
                ...(plainRecent[i] ? [{label: tr('rp.paceRaw'), color: c.accent, value: paceText(plainRecent[i]), note: note(plain.recent[k])}] : []),
                ...(fitted?.[i] ? [{label: tr('training.model'), color: c.good, value: paceText(fitted[i]), note: tr('rp.csNote')}] : []),
            ],
            more: [],
            day: curve.recent[k]?.day ?? curve.allTime[k]?.day,
        };
    };
    return {model, readout, cs, missing, cp};
}

class PaceCurveCard extends ToggleCard {
    get title() { return tr('training.paceCurve'); }
    emptyText() { return tr('training.paceCurveEmpty'); }
    foot() {
        const cs = this.result?.cs;
        const legend = `<p class="card__note pc-legend"><span class="pc-key pc-key--recent"></span> ${esc(tr('training.last6Weeks'))} <span class="pc-key pc-key--all"></span> ${esc(tr('training.allTime'))}` +
            (cs ? ` <span class="pc-key pc-key--good"></span> ${esc(tr('training.model'))}` : '') + '</p>';
        const what = cs ?
            `<p class="card__note" data-k="cs">${tr('rp.cs', {term: span('criticalSpeed', tr('rp.csLabel')), pace: fmtPace(cs.pace), dprime: cs.dprime})}</p>` :
            `<p class="card__note" data-k="cs">${esc(tr('rp.csNeeds'))}${this.result?.missing ? ` ${esc(tr('rp.missing', {what: this.result.missing}))}` : ''}</p>`;
        const cp = this.result?.cp;
        const power = Number.isFinite(cp?.cp) ?
            `<p class="card__note" data-k="run-cp">${esc(tr('rp.runCp', {cp: cp.cp, wp: (cp.wprime / 1000).toFixed(1), runs: cp.runs}))}</p>` : '';
        return legend + what + power + `<p class="card__note">${esc(tr('rp.gapNote'))}</p>`;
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
            series: [{label: tr('rp.csLabel'), color: c.accent, width: 2.5, points: true, spanGaps: true, values: t.map(w => w.cs)}],
            ranges: recentYear(), defaultRange: '3m',
            today: daySec(data.today),
            yFormat: v => fmtPace(1000 / v),
        };
        const readout = i => {
            const w = t[i];
            if(!w) return null;
            return {title: tr('training.weekOf', {day: shortDay(w.week)}), rows: [
                {label: tr('rp.csLabel'), color: c.accent, value: w.cs ? `${fmtPace(w.pace)} /km` : '–'},
                {label: 'D′', value: w.dprime ? `${w.dprime} m` : '–'},
            ], more: [tr('rp.csFrom')]};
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
            {label: tr('rp.bestEffort'), color: c.muted, kind: 'points', values: pts.map(p => p.effort?.vdot ?? null)},
        ],
        ranges: recentYear(), defaultRange: '1y',
        today: daySec(data.today),
        yFormat: v => v.toFixed(0),
    };
    const readout = i => {
        const p = pts[i];
        if(!p) return null;
        return {title: tr('training.weekOf', {day: shortDay(p.week)}), rows: [
            {label: 'VDOT', color: c.accent, value: p.vdot !== null ? p.vdot.toFixed(1) : '–', note: tr('rp.vdotNote')},
            {label: tr('rp.bestEffort'), color: c.muted, value: p.effort ? p.effort.vdot.toFixed(1) : '–',
                note: p.effort ? tr('rp.effortNote', {time: clock(p.effort.seconds), km: (p.effort.metres / 1000).toFixed(p.effort.metres % 1000 ? 2 : 0), day: shortDay(p.effort.day)}) : undefined},
        ], more: [], day: p.effort?.day};
    };
    return {model, readout, trend};
}

class RunFitnessCard extends ToggleCard {
    get title() { return tr('training.runningFitness'); }
    get defaultOption() { return 'vdot'; }
    get options() { return [['vdot', 'VDOT'], ['cs', tr('rp.csLabel')]]; }
    emptyText() { return tr('rp.fitEmpty'); }
    foot() {
        if(this.option === 'cs') return `<p class="card__note">${esc(tr('rp.csWeekly'))}</p>`;
        const t = this.result?.trend;
        const latest = t ? [...t.points].reverse().find(p => p.vdot !== null) : null;
        const shape = latest ? marathonShape(this.data.summaries ?? [], this.data.today, latest.vdot) : null;
        const rows = latest ? predictions(latest.vdot, shape?.shape ?? null).map(p => `<tr><th scope="row">${esc(RACE_KEY[p.metres] ? tr(RACE_KEY[p.metres]) : p.label)}</th>
            <td>${clock(p.seconds)} <small>${fmtPace(p.seconds / p.metres * 1000)} /km</small></td>
            <td>${p.ready === null ? '–' : `${Math.round(p.ready * 100)} %`}</td></tr>`).join('') : '';
        const table = rows ? `<table class="rc-table" data-k="predict"><thead><tr><th></th><th scope="col">${esc(tr('rp.prediction'))}</th><th scope="col">${esc(tr('rp.trained'))}</th></tr></thead><tbody>${rows}</tbody></table>` : '';
        const shapeNote = shape ? `<p class="card__note" data-k="shape">${tr('rp.shape', {term: span('marathonShape', tr('term.marathonShape.title')), pct: Math.round(shape.shape * 100), km: shape.weeklyKm, vdot: latest.vdot.toFixed(0), target: shape.weeklyTarget, long: Math.round(shape.long * 100), longTarget: shape.longTarget})}</p>` : '';
        const how = t?.hrMax ? `<p class="card__note">${tr('rp.vdotHow', {term: span('vdot', 'VDOT'), hr: t.hrMax, corr: t.factor !== 1 ? esc(tr('rp.corrected', {pct: Math.round((t.factor - 1) * 100)})) : ''})}</p>` : '';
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
                {label: tr('chart.threshold5'), color: c.muted, width: 1, dash: [4, 4], values: list.map(() => 5)},
                {label: tr('rp.run'), color: c.accent, kind: 'points', values: list.map(p => p.decoupling)},
                {label: tr('chart.days28'), color: c.good, values: list.map(p => p.rolling), width: 2},
            ],
            ranges: trends(), defaultRange: '1y', today: daySec(data.today),
            yFormat: v => `${v} %`, marks: {zero: true},
        };
        const readout = i => {
            const p = list[i];
            return p ? {title: shortDay(p.day), day: p.day, rows: [
                {label: tr('chart.decoupling'), color: c.accent, value: `${p.decoupling} %`, note: p.name},
                {label: tr('chart.mean28'), color: c.good, value: p.rolling !== null ? `${p.rolling} %` : '–'},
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
            ...(option === 'score' ? [{label: tr('rp.usual'), color: c.muted, width: 1, dash: [4, 4], values: list.map(() => 100)}] : []),
            {label: tr('rp.run'), color: c.accent, kind: 'points', values: list.map(p => p[key])},
            {label: tr('chart.days28'), color: c.good, values: list.map(p => p[roll]), width: 2},
        ],
        ranges: trends(), defaultRange: '1y', today: daySec(data.today),
        yFormat: v => (option === 'score' ? `${v}` : v.toFixed(2)),
    };
    const readout = i => {
        const p = list[i];
        return p ? {title: shortDay(p.day), day: p.day, rows: [
            {label: option === 'score' ? tr('rp.score') : tr('chart.efficiency'), color: c.accent, value: show(p[key]), note: p.name},
            {label: tr('chart.mean28'), color: c.good, value: show(p[roll])},
            {label: tr('rp.pace'), value: paceText(p.speed), note: `${Math.round(p.avgHr)} bpm`},
        ], more: []} : null;
    };
    return {model, readout};
}

class RunEfficiencyCard extends ToggleCard {
    get title() { return tr('training.runningEfficiency'); }
    get defaultOption() { return 'score'; }
    get options() { return [['score', tr('rp.score')], ['ef', 'EF'], ['decoupling', tr('chart.decoupling')]]; }
    emptyText() {
        return this.option === 'score' ? tr('rp.effScoreEmpty') : tr('rp.effEmpty');
    }
    foot() { return `<p class="card__note">${esc(tr(`rp.note.${this.option ?? this.defaultOption}`))}</p>`; }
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
            {label: tr('chart.load'), color: c.muted, kind: 'bars', scale: 'y2', values: rows.map(r => r.tss || null)},
            {label: tr('training.fitness'), color: c.accent, width: 2.5, values: rows.map(r => r.ctl)},
            {label: tr('training.fatigue'), color: c.hr, width: 1.5, values: rows.map(r => r.atl)},
        ],
        y2Range: [0, Math.max(...rows.map(r => r.tss)) * 1.15],
        y2Format: v => `${Math.round(v)}`,
        ranges: recentYear(), defaultRange: '3m',
        today: daySec(data.today),
    };
    const readout = i => {
        const r = rows[i];
        return r ? {title: shortDay(r.day), day: r.day, rows: [
            {label: tr('training.fitness'), color: c.accent, value: String(Math.round(r.ctl))},
            {label: tr('training.fatigue'), color: c.hr, value: String(Math.round(r.atl))},
            ...(r.tss ? [{label: tr('chart.load'), color: c.muted, value: String(Math.round(r.tss))}] : []),
        ], more: []} : null;
    };
    return {model, readout};
}

class RunLoadCard extends ToggleCard {
    get title() { return tr('training.runningLoad'); }
    emptyText() { return tr('rp.loadEmpty'); }
    foot() {
        const s = spikes(this.data.summaries ?? [], this.data.today, 30);
        const c = consistency(this.data.summaries ?? [], this.data.today, 12);
        const last = s.runs.filter(r => r.spike).at(-1);
        const warn = last ? `<p class="card__note pc-nudge" data-k="spike">${esc(tr('rp.spike', {day: shortDay(last.day), km: last.km, pct: last.pct, longest: last.longest}))}</p>` : '';
        const cap = s.cap ? `<p class="card__note" data-k="cap">${esc(tr('rp.cap', {longest: s.longest30, cap: s.cap}))}</p>` : '';
        const cons = `<p class="card__note" data-k="consistency">${esc(tr('rp.cons', {ran: c.weeksRun, weeks: c.weeks, per: c.perWeek, streak: c.streak > 1 ? tr('rp.streak', {n: c.streak}) : '', brk: c.longestBreak !== null ? tr('rp.break', {n: c.longestBreak}) : ''}))}</p>`;
        const how = `<p class="card__note">${esc(tr('rp.loadHow'))}</p>`;
        return warn + cap + cons + how;
    }
    chart() { return runLoadChart(this.data, colors(this)); }
}

// --- form -----------------------------------------------------------------------

const metricName = metric => tr(`rp.metric.${metric}`);

function runFormChart(data, metric = 'cadence', c = {}) {
    const t = formTrend(data.summaries ?? [], metric, data.today);
    const m = FORM_METRICS[metric];
    if(!t.runs.length) return {...empty(), trend: t};
    const show = v => (num(v) ? `${v.toFixed(m.digits)} ${m.unit}` : '–');
    const model = {
        x: t.runs.map(p => daySec(p.day)),
        series: [
            {label: tr('rp.run'), color: c.accent, kind: 'points', values: t.runs.map(p => p.value)},
            {label: tr('chart.days28'), color: c.good, values: t.runs.map(p => p.rolling), width: 2},
        ],
        ranges: trends(), defaultRange: '1y', today: daySec(data.today),
        yFormat: v => v.toFixed(m.digits),
    };
    const readout = i => {
        const p = t.runs[i];
        return p ? {title: shortDay(p.day), day: p.day, rows: [
            {label: tr('rp.atPace', {pace: fmtPace(t.pace)}), color: c.accent, value: show(p.value), note: p.name},
            {label: tr('chart.mean28'), color: c.good, value: show(p.rolling)},
            {label: tr('rp.measured'), value: show(p.raw), note: tr('rp.atLower', {pace: paceText(p.speed)})},
        ], more: []} : null;
    };
    return {model, readout, trend: t};
}

const num = x => typeof x === 'number' && Number.isFinite(x);

class RunFormCard extends ToggleCard {
    get title() { return tr('training.runningForm'); }
    get defaultOption() { return 'cadence'; }
    get options() { return ['cadence', 'stanceTime', 'verticalRatio', 'stepLength'].map(k => [k, tr(`rp.opt.${k}`)]); }
    emptyText() { return tr('rp.formEmpty'); }
    foot() {
        const metric = this.option ?? this.defaultOption;
        const t = this.result?.trend;
        const m = FORM_METRICS[metric];
        const last = t?.runs?.at(-1);
        const band = last ? formBand(metric, last.rolling) : null;
        const now = last && num(last.rolling) ? `<p class="card__note" data-k="form-now">${esc(tr('rp.formNow', {v: `${last.rolling.toFixed(m.digits)} ${m.unit}`, pace: fmtPace(t.pace), band: band ? tr('rp.garminBand', {band: tr(`rp.band.${band}`)}) : ''}))}</p>` : '';
        return `${now}<p class="card__note">${esc(tr('rp.formHow', {pace: t?.pace ? `${fmtPace(t.pace)} /km` : tr('rp.median'), what: metricName(metric).toLowerCase()}))} ${esc(tr(m.up ? 'rp.higher' : 'rp.lower'))}</p>`;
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
