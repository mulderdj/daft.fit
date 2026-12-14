/**
 * @jest-environment jsdom
 */
import '../training/browser-stubs.js';
import { analyseRun, bestEfforts, gapFactor, paceOf, fmtPace, isRunSport } from '../../src/analysis/run.js';
import { estimateThresholdPace, parsePace } from '../../src/training/run-threshold.js';
import { effectiveLoad, paceLoad, mergeThresholds } from '../../src/training/load-sources.js';
import { normalThresholds } from '../../src/training/thresholds.js';
import { weeklyRunning, bestRuns } from '../../src/training/running.js';
import { RideChart } from '../../src/views/analysis/ride-chart.js';
import '../../src/views/analysis/run-cards.js';

// a run at `speed` m/s along sections of [metres, gradient %], 1 s samples
function runAlong(sections, {speed = 3.33, hr = t => 150, cadence = 85, dyn = true} = {}) {
    const samples = [];
    let d = 0, alt = 50, t = 0;
    for(const [metres, grade] of sections) {
        const end = d + metres;
        while(d < end) {
            samples.push({t, distance: d, altitude: alt, speed, heartRate: hr(t), cadence, power: 0,
                ...(dyn ? {stanceTime: 240, verticalOscillation: 85, stepLength: 1180, verticalRatio: 7.2, stanceTimeBalance: 49.6} : {})});
            t++; d += speed; alt += speed * grade / 100;
        }
    }
    return samples;
}

describe('pace helpers', () => {
    test('pace from speed and back to text', () => {
        expect(paceOf(1000 / 300)).toBeCloseTo(300, 5);
        expect(paceOf(0.4)).toBeNull();                      // standing
        expect(fmtPace(292)).toBe('4:52');
        expect(fmtPace(null)).toBe('–');
        expect(isRunSport('run')).toBe(true);
        expect(isRunSport('trail_running')).toBe(true);
        expect(isRunSport('cycling')).toBe(false);
        expect(parsePace('4:45')).toBe(285);
        expect(parsePace('5.05')).toBe(305);
        expect(parsePace('4:75')).toBeNull();
        expect(parsePace('1:30')).toBeNull();
    });

    test('grade-adjusted cost: flat 1, uphill more, downhill a little less, never below 0.8', () => {
        expect(gapFactor(0)).toBeCloseTo(1, 5);
        expect(gapFactor(0.05)).toBeGreaterThan(1.25);
        expect(gapFactor(0.10)).toBeGreaterThan(gapFactor(0.05));
        expect(gapFactor(-0.03)).toBeLessThan(1);
        expect(gapFactor(-0.2)).toBe(0.8);
        // steeper than 15 % is hiking: no more credit than at 15 %
        expect(gapFactor(0.21)).toBe(gapFactor(0.15));
        expect(gapFactor(0.15)).toBeLessThan(2.1);
    });
});

describe('a run analysed', () => {
    test('a flat 5 km: pace, GAP equal to pace, five splits, dynamics in their units', () => {
        const r = analyseRun(runAlong([[5000, 0]], {speed: 1000 / 300}));
        expect(r.pace).toBeCloseTo(300, 0);
        expect(r.gapPace).toBeCloseTo(300, 0);
        expect(r.ngpPace).toBeCloseTo(300, 0);
        expect(r.splits).toHaveLength(5);
        expect(r.splits[2].pace).toBeCloseTo(300, -1);
        expect(r.dynamics).toEqual({cadence: 170, stepLength: 1.18, stanceTime: 240, verticalOscillation: 8.5, verticalRatio: 7.2, stanceBalance: 49.6});
        expect(r.rtss).toBeNull();                           // no threshold pace given
    });

    test('a GPS blip on a steep climb, or a jump in the GPS distance, is no pace', () => {
        // 2.6 m/s up 21 %, the watch's speed jumping to 3.8 for three seconds (the distance doesn't)
        const samples = runAlong([[1500, 21]], {speed: 2.6});
        for(const t of [300, 301, 302]) samples[t].speed = 3.8;
        const run = analyseRun(samples);
        const top = Math.max(...run.series.gap.filter(Number.isFinite));
        expect(top).toBeLessThan(2.6 * gapFactor(0.15) * 1.05);           // about the climb's own GAP, not 3.8 × 2.6
        expect(run.series.speed[301]).toBe(3.8);                          // the speed line still shows what the watch said
        expect(run.series.steadySpeed[301]).toBeCloseTo(2.6, 1);          // KF + RTS strips the 3 s blip
        // the GPS distance jumping 60 m (an underpass) on the flat: GAP stays the pace
        const flat = runAlong([[2000, 0]], {speed: 3.4});
        for(let t = 400; t < flat.length; t++) flat[t].distance += 60;
        const flatRun = analyseRun(flat);
        expect(Math.max(...flatRun.series.gap.filter(Number.isFinite))).toBeCloseTo(3.4, 1);
    });

    test('uphill: GAP faster than pace; the climb shows in the splits', () => {
        const r = analyseRun(runAlong([[1000, 0], [2000, 6], [1000, 0]], {speed: 2.8}));
        expect(r.gapPace).toBeLessThan(r.pace - 20);
        expect(r.gain).toBeGreaterThan(100);
        expect(r.gain).toBeLessThan(130);
        const hilly = r.splits[1];
        expect(hilly.gapPace).toBeLessThan(hilly.pace - 40);
        expect(hilly.gain).toBeGreaterThan(40);
    });

    test('an hour at threshold pace is 100 rTSS', () => {
        const speed = 1000 / 270;
        const r = analyseRun(runAlong([[speed * 3600, 0]], {speed}), {thresholdSpeed: speed});
        expect(r.intensity).toBeCloseTo(1, 2);
        expect(r.rtss).toBeGreaterThan(98);
        expect(r.rtss).toBeLessThan(102);
    });

    test('pace:HR decoupling on a long steady run; none on a short one', () => {
        const drift = runAlong([[3.0 * 3600, 0]], {speed: 3.0, hr: t => 140 + t / 3600 * 10});
        expect(analyseRun(drift).decoupling).toBeGreaterThan(2);
        expect(analyseRun(runAlong([[3000, 0]])).decoupling).toBeNull();
    });

    test('pauses and standing still are left out of moving time', () => {
        const s = runAlong([[2000, 0]], {speed: 4});
        for(let i = 100; i < 160; i++) s[i] = {...s[i], speed: 0};
        const r = analyseRun(s, {pauses: [{start: 200, end: 260}]});
        expect(r.movingSeconds).toBe(s.length - 120);
    });

    test('best efforts over distances within a run', () => {
        const s = runAlong([[6000, 0]], {speed: 4});
        const best = bestEfforts(s);
        expect(best[1000]).toBe(250);
        expect(best[5000]).toBe(1250);
        expect(best[10000]).toBeUndefined();
    });

    test('too little moving: nothing to say', () => {
        expect(analyseRun(runAlong([[100, 0]]))).toBeNull();
    });
});

describe('running threshold pace and load', () => {
    const today = '2026-12-01';
    // runs where speed rises with heart rate: 3.0 m/s at 140, 3.5 at 160 → 3.75 at 170
    const runs = [140, 145, 150, 155, 160, 150].map((hr, i) => ({
        id: `r${i}`, sport: 'run', day: `2026-11-${String(10 + i).padStart(2, '0')}`, duration: 2400,
        avgHr: hr, gapSpeed: 3.0 + (hr - 140) * 0.025, distance: 8000,
    }));

    test('estimated from heart rate against grade-adjusted pace', () => {
        const est = estimateThresholdPace(runs, {lthr: 170, today});
        expect(est.speed).toBeCloseTo(3.75, 2);
        expect(est.pace).toBe(Math.round(1000 / 3.75));
        expect(est.runs).toBe(6);
    });

    test('no estimate with too few runs, no threshold heart rate, or too far beyond the runs', () => {
        expect(estimateThresholdPace(runs.slice(0, 4), {lthr: 170, today})).toBeNull();
        expect(estimateThresholdPace(runs, {lthr: null, today})).toBeNull();
        expect(estimateThresholdPace(runs, {lthr: 185, today})).toBeNull();
        expect(estimateThresholdPace(runs.map(r => ({...r, sport: 'cycling'})), {lthr: 170, today})).toBeNull();
    });

    test('hilly runs without grade-adjusted speed are left out', () => {
        const hilly = runs.map(r => ({...r, gapSpeed: undefined, elevationGain: 400}));
        expect(estimateThresholdPace(hilly, {lthr: 170, today})).toBeNull();
    });

    test('threshold pace is kept with the thresholds and merged', () => {
        expect(normalThresholds({cycling: 165, running: 172, runningPace: '285'})).toEqual({cycling: 165, running: 172, runningPace: 285});
        expect(normalThresholds({runningPace: 60}).runningPace).toBeNull();
        expect(mergeThresholds({runningPace: 285}, {running: 170}).runningPace).toBe(285);
    });

    test('a run\'s load from pace comes before heart rate; flat-enough runs use average pace', () => {
        const th = {running: 170, runningPace: 300};
        const run = {sport: 'run', duration: 3600, ngp: 1000 / 300, avgHr: 150};
        expect(effectiveLoad(run, {thresholds: th})).toEqual({tss: 100, loadSource: 'pace'});
        const flat = {sport: 'run', duration: 3000, distance: 10000, elevationGain: 40, avgHr: 150};
        expect(effectiveLoad(flat, {thresholds: th}).loadSource).toBe('pace');
        const hilly = {...flat, elevationGain: 400};
        expect(effectiveLoad(hilly, {thresholds: th}).loadSource).toBe('hr');
        expect(paceLoad({sport: 'cycling', duration: 3600, ngp: 4}, th, 1)).toBeNull();
        expect(effectiveLoad(run, {thresholds: {running: 170}}).loadSource).toBe('hr');
    });
});

describe('running over time', () => {
    test('weekly km and the best times, recent against ever', () => {
        const s = [
            {id: 'a', sport: 'run', day: '2026-11-30', distance: 10000, duration: 3000, bestEfforts: {1000: 260, 5000: 1400}},
            {id: 'b', sport: 'run', day: '2026-06-01', distance: 21100, duration: 6600, bestEfforts: {1000: 250, 5000: 1350, 10000: 2800, 21097: 6200}},
            {id: 'c', sport: 'cycling', day: '2026-11-30', distance: 40000, duration: 3600},
            {id: 'd', sport: 'run', day: '2026-11-29', distance: 5000, duration: 1500, hidden: true},
        ];
        const weeks = weeklyRunning(s, '2026-12-01', 4);
        expect(weeks.at(-1)).toMatchObject({km: 10, runs: 1});
        expect(weeks.at(-2)).toMatchObject({km: 0, runs: 0});
        const best = bestRuns(s, {today: '2026-12-01'});
        expect(best.map(b => b.label)).toEqual(['1 km', '5 km', '10 km', 'Half marathon']);
        expect(best[0].recent.seconds).toBe(260);
        expect(best[0].ever.seconds).toBe(250);
        expect(best[2].recent).toBeNull();
    });
});

describe('a run on the activity page', () => {
    test('the cards show pace, dynamics and splits; a split zooms the chart', () => {
        const run = analyseRun(runAlong([[3200, 0]], {speed: 1000 / 300}), {thresholdSpeed: 1000 / 280});
        document.body.innerHTML = '<run-cards></run-cards>';
        const el = document.querySelector('run-cards');
        el.data = {run};
        expect(el.querySelector('[data-card="run-pace"] [data-l="Pace"]').textContent).toMatch(/5:00/);
        expect(el.querySelector('[data-l="rTSS"]')).toBeTruthy();
        expect(el.querySelector('[data-l="Cadence"]').textContent).toMatch(/170/);
        expect(el.querySelectorAll('.rs-table tbody tr')).toHaveLength(4);       // 3 km and the last 200 m
        expect(el.textContent).not.toMatch(/NaN|undefined|null/);
        const zooms = [];
        el.addEventListener('interval-zoom', e => zooms.push(e.detail));
        el.querySelector('.rs-km').click();
        expect(zooms[0].start).toBe(0);
    });

    test('splits per mile with pace /mi and the gradient; the rider\'s unit first, a tap switches', () => {
        const run = analyseRun(runAlong([[1609.344, 4], [1609.344, -4]], {speed: 1000 / 300}));
        document.body.innerHTML = '<run-cards></run-cards>';
        const el = document.querySelector('run-cards');
        el.data = {run, unit: 'mile'};
        const rows = [...el.querySelectorAll('.rs-table tbody tr')];
        expect(rows).toHaveLength(2);
        expect(rows[0].textContent).toMatch(/8:0\d/);                     // 5:00 /km is about 8:03 /mi
        expect(el.querySelector('.rs-table thead').textContent).toMatch(/\/mi/);
        const grades = rows.map(r => Number(r.querySelectorAll('td')[r.querySelectorAll('td').length - 2].textContent));
        expect(grades[0]).toBeGreaterThan(2);
        expect(grades[1]).toBeLessThan(-2);
        el.querySelector('[data-unit="km"]').click();
        expect(el.querySelector('.rs-table thead').textContent).toMatch(/\/km/);
        expect(el.querySelectorAll('.rs-table tbody tr').length).toBe(4);
    });

    test('the run\'s shoe: the default of its day unless the rider chose one', async () => {
        const run = analyseRun(runAlong([[2000, 0]]));
        document.body.innerHTML = '<run-cards></run-cards>';
        const el = document.querySelector('run-cards');
        const chosen = [];
        el.data = {run, shoes: {rideId: 'r1', load: async () => ({shoes: [{id: 'a', name: 'Daily'}, {id: 'b', name: 'Race'}], chosen: null, counts: 'a'}),
            choose: async (id, shoe) => chosen.push([id, shoe])}};
        await new Promise(r => setTimeout(r, 0));
        const select = el.querySelector('[data-shoe]');
        expect(select.options[0].textContent).toMatch(/Daily/);
        select.value = 'b';
        select.dispatchEvent(new Event('change'));
        await new Promise(r => setTimeout(r, 0));
        expect(chosen).toEqual([['r1', 'b']]);
    });

    test('the chart shows pace (faster up) instead of speed, and steps per minute', () => {
        const made = [];
        RideChart.uPlot = class {
            constructor(opts, data, el) { this.opts = opts; this.data = data; el.append(document.createElement('div')); this.scales = {x: {}}; this.over = document.createElement('div'); made.push(this); }
            destroy() {} setSize() {} setSeries() {} setScale() {} setData() {} valToPos(v) { return v; }
        };
        global.ResizeObserver ??= class { observe() {} disconnect() {} };
        const samples = runAlong([[2000, 0]], {speed: 1000 / 300});
        const run = analyseRun(samples);
        document.body.innerHTML = '<ride-chart></ride-chart>';
        document.querySelector('ride-chart').data = {samples, analysis: {hasPower: false, target: null, wbal: null, intervals: [], climbs: []}, ftp: 250, run};
        const labels = [...document.querySelectorAll('.rc-chip')].map(b => b.textContent.trim());
        expect(labels).toEqual(expect.arrayContaining(['Pace', 'GAP', 'Heart rate', 'Cadence', 'Ground contact', 'Vertical oscillation', 'Step length']));
        expect(labels).not.toContain('Speed');
        const top = made.find(p => p.opts.scales.pace);
        expect(top.opts.scales.pace.dir).toBe(-1);
        expect(top.opts.axes[1].values(top, [300, 330])).toEqual(['5:00', '5:30']);
        const other = made.find(p => p.opts.scales.spm);
        expect(other).toBeTruthy();
    });
});

describe('Phase 8: altitude spikes, stops and curves', () => {
    test('a barometer spike on a flat run changes neither GAP nor the climb', () => {
        const clean = runAlong([[5000, 0]]);
        const noisy = clean.map((s, i) => (i % 400 === 200 ? {...s, altitude: s.altitude + 40} : s));
        const a = analyseRun(clean), b = analyseRun(noisy);
        expect(b.gapSpeed).toBeCloseTo(a.gapSpeed, 3);
        expect(b.gain).toBeLessThanOrEqual(a.gain + 1);
    });

    test('a gradient beyond 45 % counts as unknown, not as a huge correction', () => {
        const s = runAlong([[2000, 0]]);
        // a step of 60 m up and down over 100 m: GPS altitude, not a hill a runner ran
        const step = s.map(x => (x.distance > 1000 && x.distance < 1100 ? {...x, altitude: x.altitude + 60} : x));
        const r = analyseRun(step);
        expect(r.gapSpeed / r.avgSpeed).toBeLessThan(1.05);
    });

    test('hilly GAP is faster than the pace on the climb', () => {
        const r = analyseRun(runAlong([[1000, 0], [2000, 6], [1000, 0]]));
        expect(r.gapSpeed).toBeGreaterThan(r.avgSpeed);
    });

    test('best efforts never join seconds across a stop of more than 10 s', () => {
        // 6 × 2 min fast, 60 s standing between: no 5-min best at the fast speed
        const samples = [];
        let t = 0, d = 0;
        for(let rep = 0; rep < 6; rep++) {
            for(let k = 0; k < 120; k++) { samples.push({t, distance: d, altitude: 50, speed: 5, heartRate: 160}); t++; d += 5; }
            for(let k = 0; k < 60; k++) { samples.push({t, distance: d, altitude: 50, speed: 0, heartRate: 120}); t++; }
        }
        const r = analyseRun(samples);
        expect(r.bestGap[120]).toBeCloseTo(5, 1);
        expect(r.bestGap[300]).toBeUndefined();
        expect(r.bestPace[120]).toBeCloseTo(5, 1);
    });

    test('a short stop (traffic light) keeps the effort whole', () => {
        const samples = [];
        let t = 0, d = 0;
        for(let k = 0; k < 400; k++) {
            const stop = k >= 200 && k < 205;
            samples.push({t, distance: d, altitude: 50, speed: stop ? 0 : 4, heartRate: 150});
            t++; if(!stop) d += 4;
        }
        expect(analyseRun(samples).bestGap[300]).toBeCloseTo(4, 1);
    });

    test('running power gets its own curve; none without power', () => {
        const withPower = runAlong([[4000, 0]]).map(s => ({...s, power: 280}));
        expect(analyseRun(withPower).bestRunPower[600]).toBe(280);
        expect(analyseRun(runAlong([[4000, 0]])).bestRunPower).toEqual({});
    });

    test('Kalman + RTS preserves 15 s and 30 s sprints and rejects 2 s power spikes', () => {
        const samples = runAlong([[1800, 0]], {speed: 3.0}).map(s => ({...s, power: 280}));
        for(let i = 200; i < 215; i++) {
            samples[i].speed = 5.0;
            samples[i].power = 440;
        }
        // Inject an isolated 2 s watch power spike outside the sprint
        samples[50].power = 900;
        samples[51].power = 900;
        const r = analyseRun(samples);
        expect(r.bestPace[15]).toBeGreaterThanOrEqual(4.75);
        expect(r.bestGap[15]).toBeGreaterThanOrEqual(4.75);
        expect(r.bestPace[30]).toBeGreaterThan(3.85);
        expect(r.bestGap[30]).toBeGreaterThan(3.85);
        expect(r.bestRunPower[15]).toBe(440);
        expect(r.bestRunPower[30]).toBe(360);
    });

    test('rTSS: an hour at threshold pace is 100', () => {
        const r = analyseRun(runAlong([[3.33 * 3600, 0]]), {thresholdSpeed: 3.33});
        expect(r.rtss).toBeGreaterThan(97);
        expect(r.rtss).toBeLessThan(103);
    });
});
