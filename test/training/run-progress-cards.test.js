/**
 * @jest-environment jsdom
 */
import './browser-stubs.js';
import { UPlotCard } from '../../src/views/training/uplot-chart.js';
import { paceCurveChart, runFitnessChart, runEfficiencyChart, runLoadChart, runFormChart } from '../../src/views/training/run-progress-cards.js';
import { addDays } from '../../src/training/dates.js';
import { paceNudge } from '../../src/views/training/running-card.js';
import { thresholds } from '../../src/training/rider-thresholds.js';

const TODAY = '2026-12-01';
// 60 runs over 120 days: faster at the same heart rate, a hard 5 km now and then, a long run each week
function history() {
    const out = [];
    for(let i = 0; i < 60; i++) {
        const day = addDays(TODAY, -118 + i * 2);
        const v = 3.0 + i * 0.005;
        const hard = i % 10 === 9;
        const long = i % 4 === 3;
        out.push({
            id: `garmin-${i}`, sport: 'running', subSport: 'road', day, start: Date.parse(day), name: hard ? '5 km' : long ? 'Long run' : 'Easy',
            duration: long ? 6000 : 2700, movingSeconds: long ? 6000 : 2700, distance: (long ? 6000 : 2700) * v, elevationGain: 30,
            avgHr: hard ? 172 : 145, maxHr: hard ? 186 : 160, tss: long ? 90 : 45, gapSpeed: hard ? 4.2 : v, ngp: hard ? 4.3 : v,
            runDecoupling: long ? 6 - i * 0.05 : null,
            bestGap: hard ? {180: 4.7, 300: 4.5, 600: 4.35, 1200: 4.2} : {180: v + 0.2, 300: v + 0.1, 600: v, 1200: v},
            avgSpeed: v, dynamics: {cadence: 160 + i * 0.2 + v * 4, stanceTime: 260 - i * 0.3, verticalRatio: 8.4, stepLength: 1.05},
            bestEfforts: hard ? {1000: 225, 1609: 365, 3000: 690, 5000: 1180} : {1000: Math.round(1000 / v)},
        });
    }
    return out;
}

describe('running progress charts', () => {
    const data = {today: TODAY, summaries: history()};

    test('pace curve: pace per duration and a critical speed fit', () => {
        const r = paceCurveChart(data, {});
        expect(r.model.x).toContain(300);
        expect(r.cs).not.toBeNull();
        expect(r.model.series).toHaveLength(3);
        expect(r.model.yFormat(1000 / 240)).toBe('4:00');
        expect(r.readout(0).rows[0].value).toMatch(/\/km/);
    });

    test('fitness: VDOT per week, and critical speed', () => {
        const v = runFitnessChart(data, 'vdot', {});
        expect(v.model.x).toHaveLength(52);
        expect(v.trend.points.at(-1).vdot).toBeGreaterThan(30);
        expect(runFitnessChart(data, 'cs', {}).model.series[0].values.some(x => x !== null)).toBe(true);
    });

    test('efficiency: score, EF and decoupling', () => {
        for(const o of ['score', 'ef', 'decoupling']) {
            const r = runEfficiencyChart(data, o, {});
            expect(r.model.x.length).toBeGreaterThan(0);
            expect(r.readout(0)).toBeTruthy();
        }
    });

    test('load: running fitness over a year', () => {
        const r = runLoadChart(data, {});
        expect(r.model.x).toHaveLength(365);
        // the day's load on the right-hand axis, from zero; fitness and fatigue on the left
        expect(r.model.series.map(x => x.scale ?? 'y')).toEqual(['y2', 'y', 'y']);
        expect(r.model.y2Range[0]).toBe(0);
        expect(r.model.y2Range[1]).toBeGreaterThan(90);
    });

    test('form: each metric at the usual pace, with Garmin\'s band now', () => {
        for(const o of ['cadence', 'stanceTime', 'verticalRatio', 'stepLength']) expect(runFormChart(data, o, {}).model.x.length).toBe(60);
        expect(runFormChart(data, 'cadence', {}).readout(0).rows[0].label).toMatch(/^At \d:\d\d \/km$/);
    });

    test('nothing to show without runs', () => {
        expect(paceCurveChart({today: TODAY, summaries: []}).model.x).toHaveLength(0);
        expect(runLoadChart({today: TODAY, summaries: []}).model.x).toHaveLength(0);
    });
});

describe('running progress cards', () => {
    test('each card renders its chart and notes without gaps in the text', () => {
        const orig = UPlotCard.uPlot;
        const plots = [];
        UPlotCard.uPlot = class {
            constructor(opts, data, root) { this.opts = opts; this.over = document.createElement('div'); root.append(this.over); plots.push(this); }
            setScale() {} setSize() {} destroy() {}
        };
        try {
            const data = {today: TODAY, summaries: history()};
            for(const tag of ['pace-curve-card', 'run-fitness-card', 'run-efficiency-card', 'run-load-card', 'run-form-card']) {
                document.body.innerHTML = `<${tag}></${tag}>`;
                const el = document.querySelector(tag);
                el.data = data;
                expect(el.querySelector('.uc-empty')).toBeNull();
                expect(el.textContent).not.toMatch(/NaN|undefined|null/);
            }
            expect(plots).toHaveLength(5);
            const fit = document.createElement('run-fitness-card');
            document.body.replaceChildren(fit);
            fit.data = data;
            expect(fit.querySelectorAll('[data-k="predict"] tbody tr')).toHaveLength(4);
            expect(fit.querySelector('[data-k="shape"]').textContent).toMatch(/Marathon shape \d+ %/);
            const load = document.createElement('run-load-card');
            document.body.replaceChildren(load);
            load.data = data;
            expect(load.querySelector('[data-k="consistency"]').textContent).toMatch(/ran in \d+ of 12 weeks/);
        } finally {
            UPlotCard.uPlot = orig;
        }
    });
});

describe('threshold-pace prompt on the Running card', () => {
    test('offered when none is set or the estimate is more than 3 % away; Use sets it', () => {
        const summaries = history();
        thresholds.setOwn({running: 170, runningPace: null}, {silent: true});
        const est = paceNudge(summaries, TODAY, null);
        expect(est.pace).toBeGreaterThan(150);
        expect(paceNudge(summaries, TODAY, est.pace + 2)).toBeNull();          // within 3 %
        expect(paceNudge(summaries, TODAY, Math.round(est.pace * 1.1)).pace).toBe(est.pace);

        const orig = UPlotCard.uPlot;
        UPlotCard.uPlot = class { constructor(o, d, root) { this.over = document.createElement('div'); root.append(this.over); } setScale() {} setSize() {} destroy() {} };
        try {
            const el = document.createElement('running-card');
            document.body.replaceChildren(el);
            el.data = {today: TODAY, summaries};
            el.querySelector('[data-use-pace]').click();
            expect(thresholds.own().runningPace).toBe(est.pace);
            expect(thresholds.own().running).toBe(170);
            expect(el.querySelector('[data-use-pace]')).toBeNull();
        } finally {
            UPlotCard.uPlot = orig;
            thresholds.setOwn({running: null, runningPace: null}, {silent: true});
        }
    });
});
