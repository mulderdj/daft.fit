//
// <run-insights>: a run's extra cards (analysis/run-insights.js), each only
// when the run has the data for it:
//   <run-curve-card>     the run's best grade-adjusted pace, 30 s to 2 h, against the 90 days before
//   <run-grade-card>     running dynamics by gradient, first half against second
//   <run-thirds-card>    the first third against the last: pace per beat, heart rate, form
//
//   el.data = {samples, pauses, run, summaries, day, id}
//

import { UPlotCard, token } from '../training/uplot-chart.js';
import { durationLabel, shortDay } from '../training/chart-models.js';
import { runPaceCurve, dynamicsByGrade, thirds, METRICS } from '../../analysis/run-insights.js';
import { fmtPace } from '../../analysis/run.js';
import { esc } from '../training/format.js';

const colors = el => ({accent: token(el, '--accent'), muted: token(el, '--muted'), good: token(el, '--good'), warn: token(el, '--warn')});
const empty = () => ({model: {x: [], series: []}, readout: () => null});
const num = x => Number.isFinite(x);
const paceText = v => (num(v) && v > 0 ? `${fmtPace(1000 / v)} /km` : '–');
const TICKS = [30, 60, 300, 1200, 3600, 7200];

function runCurveChart(d, c = {}) {
    const curve = runPaceCurve(d.run, d.samples, {summaries: d.summaries, day: d.day, id: d.id, pauses: d.pauses ?? []});
    const keep = curve.durations.map((x, i) => i).filter(i => num(curve.run[i]));
    if(keep.length < 3) return empty();
    const xs = keep.map(i => curve.durations[i]);
    const mine = keep.map(i => curve.run[i]);
    const before = keep.map(i => curve.before[i]?.speed ?? null);
    const model = {
        x: xs, time: false, log: true,
        series: [
            {label: 'This run', color: c.accent, width: 2.5, points: true, spanGaps: true, values: mine},
            ...(before.some(num) ? [{label: '90 days before', color: c.muted, width: 1.5, points: true, spanGaps: true, values: before}] : []),
        ],
        xTicks: TICKS.filter(t => t >= xs[0] && t <= xs.at(-1)),
        xFormat: v => (num(v) ? durationLabel(v) : ''),
        yFormat: v => fmtPace(1000 / v),
    };
    const readout = i => {
        const k = keep[i];
        if(k === undefined) return null;
        const b = curve.before[k];
        const better = num(mine[i]) && b && mine[i] > b.speed;
        return {title: durationLabel(xs[i]), rows: [
            {label: 'This run', color: c.accent, value: paceText(mine[i]), note: better ? 'best of the 90 days' : undefined},
            {label: '90 days before', color: c.muted, value: paceText(b?.speed), note: b ? `${shortDay(b.day)}${b.name ? ` · ${b.name}` : ''}` : undefined},
        ], more: []};
    };
    return {model, readout};
}

function runGradeChart(d, metric = 'cadence', c = {}) {
    const g = dynamicsByGrade(d.samples, d.run, {pauses: d.pauses ?? []});
    const m = METRICS[metric];
    const bands = g.bands.filter(b => b.values[metric].some(num));
    if(!g.has[metric] || bands.length < 2) return {...empty(), grade: g};
    const show = v => (num(v) ? `${v.toFixed(m.digits)} ${m.unit}` : '–');
    const model = {
        time: false,
        x: bands.map((_, i) => i + 1),
        xTicks: bands.map((_, i) => i + 1),
        xRange: [0.5, bands.length + 0.5],
        xFormat: i => bands[i - 1]?.label ?? '',
        series: [
            {label: 'First half', color: c.accent, width: 2, points: true, spanGaps: true, values: bands.map(b => b.values[metric][0])},
            {label: 'Second half', color: c.warn, width: 2, points: true, spanGaps: true, dash: [5, 4], values: bands.map(b => b.values[metric][1])},
        ],
        // one decimal more than the values: a narrow range never repeats a label
        yFormat: v => `${+v.toFixed(m.digits + 1)}`,
    };
    const readout = i => {
        const b = bands[i];
        return b ? {title: b.label, rows: [
            {label: 'First half', color: c.accent, value: show(b.values[metric][0])},
            {label: 'Second half', color: c.warn, value: show(b.values[metric][1])},
            {label: 'Time there', value: `${Math.round(b.seconds / 60)} min`},
        ], more: []} : null;
    };
    return {model, readout, grade: g};
}

class RunCard extends UPlotCard {
    head() { return `<h2 class="card__title">${esc(this.title)}</h2>`; }
    foot() { return this.note ? `<p class="card__note">${this.note}</p>` : ''; }
}

const key = (cls, label) => `<span class="pc-key ${cls}"></span> ${label}`;

class RunCurveCard extends RunCard {
    get title() { return 'Pace curve: this run'; }
    foot() {
        const before = this.model?.series?.length > 1 ? ` ${key('pc-key--all', '90 days before')}` : '';
        return `<p class="card__note pc-legend">${key('pc-key--recent', 'This run')}${before}</p><p class="card__note">${this.note}</p>`;
    }
    get note() { return 'This run\'s best grade-adjusted pace for each duration (from 30 s: shorter, GPS is too noisy) against your best of the 90 days before it.'; }
    chart() { return runCurveChart(this.data, colors(this)); }
}

class RunGradeCard extends RunCard {
    get title() { return 'Form by gradient'; }
    head() {
        const has = dynamicsByGrade(this.data.samples, this.data.run, {pauses: this.data.pauses ?? []}).has;
        const opts = Object.entries(METRICS).filter(([k]) => has[k]);
        if(!this.metric || !has[this.metric]) this.metric = opts[0]?.[0] ?? 'cadence';
        return `<h2 class="card__title">${esc(this.title)}</h2><div class="segmented" role="group" aria-label="Metric">${opts.map(([k, m]) =>
            `<button type="button" class="segmented__opt" data-metric="${k}" aria-pressed="${k === this.metric}">${esc(m.label)}</button>`).join('')}</div>`;
    }
    onHeadClick(e) {
        const b = e.target.closest('[data-metric]');
        if(b) { this.metric = b.dataset.metric; this.rebuild(); }
    }
    foot() { return `<p class="card__note pc-legend">${key('pc-key--recent', 'First half')} ${key('pc-key--warn', 'Second half')}</p><p class="card__note">${this.note}</p>`; }
    get note() { return 'Your stride on each gradient, in the first half of the run and the second. Uphill, cadence usually rises and steps shorten; late in a run, ground contact that grows on the descents is tiredness.'; }
    chart() { return runGradeChart(this.data, this.metric ?? 'cadence', colors(this)); }
}

// a table, not a chart: two numbers a row
class RunThirdsCard extends HTMLElement {
    set data(d) {
        const rows = thirds(d.samples, d.run, {pauses: d.pauses ?? []}) ?? [];
        const show = (r, v) => (r.key === 'gap' ? `${fmtPace(1000 / v)}` : r.key === 'ef' ? v.toFixed(2) : v.toFixed(METRICS[r.key]?.digits ?? 0));
        const tone = r => {
            const worse = r.better === 'up' ? r.change < 0 : r.change > 0;
            return Math.abs(r.change) < 2 ? '' : worse ? 'warn' : 'good';
        };
        this.innerHTML = `<h2 class="card__title">First third against last</h2>
            <table class="rc-table" data-k="thirds"><thead><tr><th></th><th scope="col">First</th><th scope="col">Last</th><th scope="col">Change</th></tr></thead>
            <tbody>${rows.map(r => `<tr data-row="${r.key}"><th scope="row">${esc(r.label)}</th>
                <td>${show(r, r.values[0])}</td><td>${show(r, r.values[1])}</td>
                <td data-tone="${tone(r)}">${r.change > 0 ? '+' : ''}${r.change.toFixed(1)} %</td></tr>`).join('')}</tbody></table>
            <p class="card__note">The first and the last third of your moving time. Pace per beat that drops, or ground contact and vertical ratio that grow, show tiredness late in the run: durability you can train.</p>`;
    }
}

const CARDS = [
    ['run-curve-card', RunCurveCard, d => runCurveChart(d).model.x.length > 0],
    ['run-grade-card', RunGradeCard, d => {
        const g = dynamicsByGrade(d.samples, d.run, {pauses: d.pauses ?? []});
        return Object.keys(METRICS).some(k => g.has[k] && g.bands.filter(b => b.values[k].some(num)).length >= 2);
    }],
    ['run-thirds-card', RunThirdsCard, d => (thirds(d.samples, d.run, {pauses: d.pauses ?? []}) ?? []).length >= 2],
];
for(const [tag, cls] of CARDS) customElements.define(tag, cls);

class RunInsights extends HTMLElement {
    set data(d) {
        this.innerHTML = '';
        if(!d?.run) { this.hidden = true; return; }
        for(const [tag, , has] of CARDS) {
            let ok = false;
            try { ok = has(d); } catch(e) { console.warn(`:run-insights :${tag}`, e); }
            if(!ok) continue;
            const card = document.createElement(tag);
            card.className = 'card rp-insight';
            this.append(card);
            try { card.data = d; } catch(e) { console.warn(`:run-insights :${tag}`, e); card.remove(); }
        }
        this.hidden = !this.children.length;
    }
}

customElements.define('run-insights', RunInsights);

export { RunInsights, runCurveChart, runGradeChart };
