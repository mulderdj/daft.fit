/**
 * @jest-environment jsdom
 */
import '../training/browser-stubs.js';
import { analyseRun, gapFactor } from '../../src/analysis/run.js';
import { analyseRide } from '../../src/analysis/ride.js';
import { pressedLaps, detectRunIntervals, classifyLaps, groupSets } from '../../src/analysis/run-intervals.js';
import { hrRecovery, reps } from '../../src/analysis/insights.js';
import { runPaceCurve, dynamicsByGrade, thirds } from '../../src/analysis/run-insights.js';
import { UPlotCard } from '../../src/views/training/uplot-chart.js';
import { rideCurveChart } from '../../src/views/charts/insight-models.js';
import '../../src/views/analysis/interval-table.js';
import '../../src/views/analysis/run-insights.js';
import '../../src/views/analysis/ride-insights.js';

// a run from stretches of [seconds, speed m/s, heart rate, grade %], 1 s samples
function runOf(stretches, {dyn = true, hr = true} = {}) {
    const samples = [];
    let d = 0, alt = 100, t = 0;
    for(const [seconds, speed, heart, grade = 0] of stretches) {
        for(let i = 0; i < seconds; i++) {
            const tired = t / 3600;                              // form fades a little over the run
            samples.push({t, distance: d, altitude: alt, speed, heartRate: hr ? heart : null, power: null,
                cadence: 80 + speed * 2 + grade * 0.3, ...(dyn ? {stepLength: speed * 330, stanceTime: 300 - speed * 15 + tired * 20,
                verticalRatio: 8 - speed * 0.3 + tired, verticalOscillation: 80} : {})});
            t++; d += speed; alt += speed * grade / 100;
        }
    }
    return samples;
}

// warm up, 6 × 800 m (each a little slower) with 90 s jogs, cool down
const repSpeed = i => 4.4 - i * 0.02;
const repSeconds = i => Math.round(800 / repSpeed(i));
const REP = repSeconds(0);
const starts = Array.from({length: 6}, (_, i) => 600 + Array.from({length: i}, (_, k) => repSeconds(k) + 90).reduce((a, b) => a + b, 0));
const session = () => runOf([
    [600, 2.8, 135],
    ...Array.from({length: 6}, (_, i) => [[repSeconds(i), repSpeed(i), 170 + i], [90, 2.2, 140]]).flat(),
    [600, 2.8, 138],
]);

describe('laps', () => {
    test('a watch\'s automatic km laps aren\'t intervals; pressed laps are', () => {
        const auto = Array.from({length: 8}, (_, i) => ({start: i * 300, end: (i + 1) * 300, trigger: 'distance'}));
        expect(pressedLaps(auto)).toEqual([]);
        const pressed = [{start: 0, end: 600, trigger: 'manual'}, {start: 600, end: 800, trigger: 'manual'}, {start: 800, end: 1000, trigger: 'session_end'}];
        expect(pressedLaps(pressed)).toHaveLength(3);
        // presses among automatic laps: the stretches between the presses
        const mixed = [{start: 0, end: 300, trigger: 'distance'}, {start: 300, end: 420, trigger: 'manual'},
            {start: 420, end: 600, trigger: 'manual'}, {start: 600, end: 900, trigger: 'distance'}];
        expect(pressedLaps(mixed)).toEqual([{start: 0, end: 420}, {start: 420, end: 600}, {start: 600, end: 900}]);
        // laps without a trigger (older files, the app's own): all of them, as before
        expect(pressedLaps([{start: 0, end: 60}, {start: 60, end: 120}])).toHaveLength(2);
    });
});

describe('intervals from pace', () => {
    test('an interval session: six reps with their recoveries', () => {
        const samples = session();
        const run = analyseRun(samples);
        const ivs = detectRunIntervals(run.series.gap);
        const work = ivs.filter(iv => iv.kind === 'work');
        expect(work).toHaveLength(6);
        for(const [i, w] of work.entries()) {
            expect(Math.abs(w.start - starts[i])).toBeLessThanOrEqual(10);
            expect(Math.abs((w.end - w.start) - repSeconds(i))).toBeLessThanOrEqual(15);
        }
        expect(ivs.filter(iv => iv.kind === 'rest')).toHaveLength(5);
    });

    test('a steady run, or a hilly one, has none (grade-adjusted pace)', () => {
        expect(detectRunIntervals(analyseRun(runOf([[3000, 3.0, 145]])).series.gap)).toEqual([]);
        // up and down at an even effort: the same grade-adjusted pace
        const even = g => 3.0 / gapFactor(g / 100);
        const hills = runOf(Array.from({length: 10}, () => [[150, even(8), 150, 8], [150, even(-8), 148, -8]]).flat());
        expect(detectRunIntervals(analyseRun(hills).series.gap).filter(iv => iv.kind === 'work').length).toBeLessThanOrEqual(1);
    });

    test('the set in one line: 6 × 800 m, the recovery, how much the last rep faded', () => {
        const samples = session();
        const run = analyseRun(samples);
        const a = analyseRide({samples, gap: run.series.gap, ftp: 250});
        expect(a.intervalSource).toBe('detected-pace');
        expect(a.sets).toHaveLength(1);
        const [set] = a.sets;
        expect(set.count).toBe(6);
        expect(set.label).toBe('800 m');
        expect(set.rest).toBeGreaterThan(75);
        expect(set.rest).toBeLessThan(110);
        expect(set.fade).toBeGreaterThan(1);                   // the last rep 0.1 m/s slower
    });

    test('pressed laps on a run: work and recovery by pace, then heart-rate recovery after each rep', () => {
        const samples = session();
        const laps = [{start: 0, end: 600, trigger: 'manual'}];
        for(let i = 0; i < 6; i++) {
            const s = starts[i], e = s + repSeconds(i);
            laps.push({start: s, end: e, trigger: 'manual'}, {start: e, end: e + 90, trigger: 'manual'});
        }
        laps.push({start: laps.at(-1).end, end: samples.length, trigger: 'session_end'});
        const run = analyseRun(samples);
        const a = analyseRide({samples, laps, gap: run.series.gap, ftp: 250});
        expect(a.intervalSource).toBe('laps');
        expect(a.intervals.filter(iv => iv.kind === 'work')).toHaveLength(6);
        // heart rate falls from ~170 to the jog's 140 in the minute after each rep
        const rec = hrRecovery(samples, a, 250);
        expect(rec.length).toBeGreaterThanOrEqual(5);
        expect(rec.every(r => r.drop >= 20)).toBe(true);
    });

    test('a run without heart rate still finds its reps', () => {
        const samples = session().map(s => ({...s, heartRate: null}));
        expect(detectRunIntervals(analyseRun(samples).series.gap).filter(iv => iv.kind === 'work')).toHaveLength(6);
    });

    test('a ride keeps power-based detection (no gap): no pace intervals', () => {
        const a = analyseRide({samples: runOf([[600, 8, 140]]).map(s => ({...s, power: 150})), ftp: 250});
        expect(a.intervalSource).not.toBe('detected-pace');
        expect(a.sets).toEqual([]);
    });
});

describe('the run page\'s extra cards', () => {
    test('pace curve: 15 s to the run\'s length, against the 90 days before', () => {
        const samples = session();
        const run = analyseRun(samples);
        const summaries = [{id: 'old', sport: 'running', day: '2026-11-10', name: 'Track', bestGap: {300: 4.6, 60: 5.0}},
                           {id: 'older', sport: 'running', day: '2026-06-01', bestGap: {300: 9}}];
        const c = runPaceCurve(run, samples, {summaries, day: '2026-12-01', id: 'this'});
        const at = d => c.run[c.durations.indexOf(d)];
        expect(c.durations[0]).toBe(15);
        expect(at(15)).toBeGreaterThan(4.3);
        expect(at(30)).toBeGreaterThan(4.3);
        expect(at(60)).toBeGreaterThan(4.3);
        expect(c.before[c.durations.indexOf(300)].speed).toBe(4.6);    // June is more than 90 days back
    });

    test('pace curve never dips: fast, walk, fast counts for the shorter times too', () => {
        const samples = runOf([[600, 3.0, 150], [60, 5.0, 175], [60, 1.4, 160], [60, 5.0, 178], [600, 3.0, 150]]);
        const c = runPaceCurve(analyseRun(samples), samples, {});
        const pts = c.run.filter(Number.isFinite);
        for(let i = 1; i < pts.length; i++) expect(pts[i]).toBeLessThanOrEqual(pts[i - 1] + 1e-9);
    });

    test('form by gradient: bands with enough running, first half and second', () => {
        const hills = runOf(Array.from({length: 8}, () => [[180, 2.6, 150, 7], [180, 3.4, 140, -7], [180, 3.0, 145, 0]]).flat());
        const run = analyseRun(hills);
        const g = dynamicsByGrade(hills, run);
        const band = k => g.bands.find(b => b.key === k);
        expect(band('steep-up').values.cadence[0]).toBeGreaterThan(0);
        expect(band('flat').seconds).toBeGreaterThan(600);
        expect(g.has.stanceTime).toBe(true);
        expect(dynamicsByGrade(runOf([[1200, 3, 140]], {dyn: false}), analyseRun(runOf([[1200, 3, 140]], {dyn: false}))).has.stanceTime).toBe(false);
    });

    test('first third against last: slower per beat and longer contact show', () => {
        const fade = runOf([[1200, 3.2, 140], [1200, 3.1, 146], [1200, 3.0, 152]]);
        const rows = thirds(fade, analyseRun(fade));
        const row = k => rows.find(r => r.key === k);
        expect(row('ef').change).toBeLessThan(-5);
        expect(row('stanceTime').change).toBeGreaterThan(0);
        expect(thirds(runOf([[300, 3, 140]]), analyseRun(runOf([[300, 3, 140]])))).toBeNull();   // too short
    });

    test('rep by rep on a run: pace, not watts', () => {
        const samples = session();
        const run = analyseRun(samples);
        const a = analyseRide({samples, gap: run.series.gap, ftp: 250});
        for(const iv of a.intervals) if(iv.stats) iv.stats.pace = 1000 / 4.4;
        expect(reps(a, 250).every(r => r.pace > 0 && r.power === null)).toBe(true);
    });
});

describe('on the run page', () => {
    test('the interval table says the set in one line', () => {
        const samples = session();
        const run = analyseRun(samples);
        const a = analyseRide({samples, gap: run.series.gap, ftp: 250});
        for(const iv of a.intervals) if(iv.stats) iv.stats.pace = 1000 / 4.4;
        document.body.innerHTML = '<interval-table></interval-table>';
        const el = document.querySelector('interval-table');
        el.data = {analysis: a, ftp: 250};
        expect(el.querySelector('[data-k="sets"]').textContent).toMatch(/^6 × 800 m @ \d:\d\d \/km, 1:\d\d recovery, last \d+ % slower than the first$/);
        expect(el.textContent).toMatch(/grade-adjusted pace/);
    });

    test('<run-insights> shows the cards the run has data for', () => {
        const orig = UPlotCard.uPlot;
        UPlotCard.uPlot = class { constructor(o, d, root) { this.over = document.createElement('div'); root.append(this.over); } setScale() {} setSize() {} destroy() {} };
        try {
            const hills = runOf(Array.from({length: 8}, () => [[180, 2.6, 150, 7], [180, 3.4, 140, -7], [180, 3.0, 145, 0]]).flat());
            document.body.innerHTML = '<run-insights></run-insights>';
            const el = document.querySelector('run-insights');
            el.data = {samples: hills, run: analyseRun(hills), summaries: [], day: '2026-12-01', id: 'x'};
            expect([...el.children].map(c => c.tagName.toLowerCase())).toEqual(['run-curve-card', 'run-grade-card', 'run-thirds-card']);
            expect(el.querySelectorAll('[data-k="thirds"] tbody tr').length).toBeGreaterThanOrEqual(4);
            expect(el.textContent).not.toMatch(/NaN|undefined/);
            // no running dynamics, no heart rate: only the pace curve (pace alone isn't a first/last comparison)
            const bare = runOf([[1500, 3.0, 0]], {dyn: false, hr: false}).map(s => ({...s, cadence: null}));
            el.data = {samples: bare, run: analyseRun(bare), summaries: [], day: '2026-12-01', id: 'y'};
            expect([...el.children].map(c => c.tagName.toLowerCase())).toEqual(['run-curve-card']);
        } finally {
            UPlotCard.uPlot = orig;
        }
    });
});

describe('power curve on the run page', () => {
    test('a run\'s power isn\'t compared with the bike\'s; a ride\'s comparison has no gaps', () => {
        const samples = Array.from({length: 1800}, (_, t) => ({t, power: 400 + (t % 60 === 0 ? 100 : 0), heartRate: 170}));
        const rides = [{id: 'b1', sport: 'cycling', day: '2026-11-20', best: {5: 900, 60: 450, 1200: 300}}];   // only some durations, like older summaries
        const asRun = rideCurveChart({samples, summaries: rides, today: '2026-12-01', id: 'x', run: {}});
        expect(asRun.model.series.map(s => s.label)).toEqual(['This run']);
        expect(asRun.model.x[0]).toBe(5);
        const asRide = rideCurveChart({samples, summaries: rides, today: '2026-12-01', id: 'x'});
        expect(asRide.model.x[0]).toBe(1);
        const ninety = asRide.model.series.find(s => s.label === 'Last 90 days');
        const at = d => ninety.values[asRide.model.x.indexOf(d)];
        expect(at(30)).toBe(450);              // the 1-min best counts for 30 s too: no gap
        expect(at(300)).toBe(300);
        expect(ninety.spanGaps).toBe(true);
    });

    test('running power curve strips 1-2 s power spikes and never bridges across pauses', () => {
        const samples = Array.from({length: 120}, (_, t) => ({t, power: 280, heartRate: 155}));
        // Two 2 s sensor spikes
        samples[20].power = 900; samples[21].power = 900;
        const despiked = rideCurveChart({samples, summaries: [], today: '2026-12-01', id: 'x', run: {}});
        expect(despiked.model.x[0]).toBe(5);
        expect(despiked.mine[5]).toBe(280);
        expect(despiked.mine[15]).toBe(280);

        // Two 30 s reps at 400 W separated by a 60 s pause: no 60 s best at 400 W
        const pausedSamples = Array.from({length: 120}, (_, t) => ({t, power: 400, heartRate: 165}));
        const pausedCurve = rideCurveChart({
            samples: pausedSamples,
            pauses: [{start: 30, end: 90}],
            summaries: [],
            today: '2026-12-01',
            id: 'x',
            run: {},
        });
        expect(pausedCurve.mine[30]).toBe(400);
        expect(pausedCurve.mine[60]).toBeNull();
    });
});

describe('intervals you choose', () => {
    const samples = session();
    const run = analyseRun(samples);
    const autoLaps = Array.from({length: 9}, (_, i) => ({start: i * 300, end: Math.min(samples.length, (i + 1) * 300), trigger: 'distance'}));
    const choose = choice => analyseRide({samples, laps: autoLaps, gap: run.series.gap, ftp: 250, choice});

    test('laps: every lap, also a watch\'s automatic ones', () => {
        const a = choose({mode: 'laps'});
        expect(a.intervalSource).toBe('laps');
        expect(a.intervalChoice).toBe('laps');
        expect(a.intervals).toHaveLength(9);
    });
    test('every km or mile, from the distance', () => {
        const km = choose({mode: 'km'});
        expect(km.intervalSource).toBe('splits');
        const total = samples.at(-1).distance;
        expect(km.intervals.length).toBe(Math.floor(total / 1000) + (total % 1000 > 0 ? 1 : 0));
        expect(choose({mode: 'mile'}).intervals.length).toBeLessThan(km.intervals.length);
    });
    test('found, or none', () => {
        expect(choose({mode: 'found'}).intervals.filter(iv => iv.kind === 'work')).toHaveLength(6);
        expect(choose({mode: 'none'}).intervals).toEqual([]);
    });
    test('your own: numbered reps with the recoveries between them', () => {
        const a = choose({mode: 'mine', intervals: [{start: 2000, end: 2100}, {start: 600, end: 780}]});
        expect(a.intervalSource).toBe('mine');
        expect(a.intervals.map(iv => [iv.kind, iv.start, iv.rep ?? null])).toEqual([['work', 600, 1], ['rest', 780, null], ['work', 2000, 2]]);
    });
    test('nothing chosen: found automatically as before', () => {
        expect(choose(null).intervalSource).toBe('detected-pace');
        expect(choose(null).intervalChoice).toBeNull();
    });
});

describe('editing on the Intervals card', () => {
    const mount = (analysis, extra = {}) => {
        document.body.innerHTML = '<interval-table></interval-table>';
        const el = document.querySelector('interval-table');
        el.data = {analysis, ftp: 250, run: true, ...extra};
        const got = [];
        el.addEventListener('intervals-choice', e => got.push(e.detail.choice));
        return {el, got};
    };
    const base = () => analyseRide({samples: session(), gap: analyseRun(session()).series.gap, ftp: 250});

    test('Edit shows where intervals come from; picking one says so', () => {
        const {el, got} = mount(base());
        el.querySelector('[data-edit]').click();
        expect([...el.querySelectorAll('[data-mode]')].map(b => b.textContent)).toEqual(['Automatic', 'Laps', 'Found', 'Every km', 'Every mile', 'My own', 'None']);
        expect(el.querySelector('[data-mode="auto"]').getAttribute('aria-pressed')).toBe('true');
        el.querySelector('[data-mode="km"]').click();
        el.querySelector('[data-mode="auto"]').click();
        expect(got).toEqual([{mode: 'km'}, null]);
    });

    test('my own: starts from what was found, then two taps on the chart mark one, × removes one', () => {
        const a = base();
        const {el, got} = mount(a);
        el.querySelector('[data-edit]').click();
        el.querySelector('[data-mode="mine"]').click();
        expect(got[0].mode).toBe('mine');
        expect(got[0].intervals).toHaveLength(6);                       // the found reps, to correct
        // the page analyses again with the choice
        const mine = analyseRide({samples: session(), gap: analyseRun(session()).series.gap, ftp: 250, choice: got[0]});
        el.data = {analysis: mine, ftp: 250, run: true};
        expect(el.querySelector('[data-k="mark"]').textContent).toMatch(/where an interval starts/);
        expect(el.pick(3000)).toBe(true);
        expect(el.querySelector('[data-k="mark"]').textContent).toMatch(/where it ends/);
        el.pick(2950);
        expect(got[1].intervals).toHaveLength(7);
        expect(got[1].intervals.at(-1)).toEqual({start: 2950, end: 3001});
        el.querySelector('[data-remove-iv]').click();
        expect(got[2].intervals).toHaveLength(5);
        // not editing: a tap on the chart opens an interval as before
        el.editing = false;
        expect(el.pick(3000)).toBe(false);
    });

    test('my own from laps (every km): starts from the laps shown', () => {
        const steady = runOf([[3000, 3.0, 145]]);
        const km = analyseRide({samples: steady, gap: analyseRun(steady).series.gap, ftp: 250, choice: {mode: 'km'}});
        expect(km.intervals.every(iv => iv.kind === 'lap')).toBe(true);
        const {el, got} = mount(km);
        el.querySelector('[data-edit]').click();
        el.querySelector('[data-mode="mine"]').click();
        expect(got[0].intervals.length).toBe(km.intervals.length);
    });

    test('a coach looking at an athlete\'s run can\'t edit', () => {
        const {el} = mount(base(), {readOnly: true});
        expect(el.querySelector('[data-edit]')).toBeNull();
    });
});

describe('a session like 9 September', () => {
    // 10 × 55 s at 4.9 m/s, 65 s walking at 1.4 m/s; heart rate lags: it keeps rising into the walk
    function session9() {
        const samples = [];
        let t = 0, d = 0, hr = 140;
        const push = (n, v, target) => { for(let i = 0; i < n; i++) { hr += (target - hr) / 25; samples.push({t, distance: d, altitude: 200, speed: v, heartRate: Math.round(hr), cadence: 80, power: 300}); t++; d += v; } };
        push(900, 2.7, 150);
        for(let r = 0; r < 10; r++) { push(55, 4.9, 186); push(15, 1.4, 186); push(50, 1.4, 168); }
        push(700, 2.7, 160);
        return samples;
    }
    test('ten reps found though heart rate is about as high in the walk as in the rep', () => {
        const samples = session9();
        const run = analyseRun(samples);
        // a lap pressed before the session and one after it
        const laps = [{start: 0, end: 900, trigger: 'manual'}, {start: 900, end: 2100, trigger: 'manual'}, {start: 2100, end: samples.length, trigger: 'session_end'}];
        const a = analyseRide({samples, laps, gap: run.series.gap, ftp: 250});
        expect(a.intervalSource).toBe('detected-pace');                  // the set beats three pressed laps
        expect(a.intervals.filter(iv => iv.kind === 'work')).toHaveLength(10);
        expect(a.sets[0].count).toBe(10);
    });
    test('a steep hike\'s short pushes are no reps', () => {
        // 45 s at 1.4 m/s up 18 %, 30 s standing still-ish, three times, in a slow mountain run
        const hike = runOf([[1800, 2.0, 140, 5], ...Array.from({length: 3}, () => [[45, 1.4, 165, 18], [30, 0.8, 160, 18]]).flat(), [1800, 2.0, 140, -5]]);
        const run = analyseRun(hike);
        expect(detectRunIntervals(run.series.gap, {speed: hike.map(s => s.speed), hr: hike.map(s => s.heartRate)}).filter(iv => iv.kind === 'work')).toHaveLength(0);
    });
});

test('a run\'s lap details: no % FTP, cadence in steps a minute', () => {
    const a = analyseRide({samples: session(), gap: analyseRun(session()).series.gap, ftp: 250});
    for(const iv of a.intervals) if(iv.stats) { iv.stats.pace = 220; iv.stats.np = 350; iv.stats.avgCadence = 82; }
    document.body.innerHTML = '<interval-table></interval-table>';
    const el = document.querySelector('interval-table');
    el.data = {analysis: {...a, hasPower: true}, ftp: 250, run: true};
    el.querySelector('[data-toggle="0"], [data-toggle]').click();
    expect(el.querySelector('[data-l="% FTP"]')).toBeNull();
    expect(el.querySelector('[data-l="Cadence"]').textContent).toBe('164 spm');
});

describe('curves and legends on the ride page', () => {
    test('this ride\'s power curve never dips (stops between reps)', () => {
        // 60 s at 400 W, 60 s stopped (0 W), ten times: 5 min can average more than 3 min
        const samples = [];
        for(let r = 0; r < 10; r++) for(let i = 0; i < 120; i++) samples.push({t: samples.length, power: i < 60 ? 400 : 0, heartRate: 160});
        const c = rideCurveChart({samples, summaries: [], today: '2026-12-01', id: 'x', run: {}});
        const vals = c.model.series.find(s => s.label === 'This run').values.filter(Number.isFinite);
        for(let i = 1; i < vals.length; i++) expect(vals[i]).toBeLessThanOrEqual(vals[i - 1]);
    });

    test('rep by rep and heart-rate recovery say what their lines are', () => {
        const UP = UPlotCard.uPlot;
        UPlotCard.uPlot = class { constructor(o, d, root) { this.over = document.createElement('div'); root.append(this.over); } setScale() {} setSize() {} destroy() {} };
        try {
            const samples = session();
            const run = analyseRun(samples);
            const a = analyseRide({samples, gap: run.series.gap, ftp: 250});
            for(const iv of a.intervals) if(iv.stats) iv.stats.pace = 220;
            document.body.innerHTML = '<ride-insights></ride-insights>';
            const el = document.querySelector('ride-insights');
            el.data = {samples, pauses: [], analysis: a, ftp: 250, summaries: [], day: '2026-12-01', id: 'x', run};
            expect(el.querySelector('reps-card .rc-legend').textContent).toMatch(/Pace.*Average heart rate.*Highest heart rate/);
            expect(el.querySelector('reps-card .rc-key--dash')).not.toBeNull();
            expect(el.querySelector('recovery-card .rc-legend').textContent).toMatch(/Drop in the 60 s after the rep/);
        } finally {
            UPlotCard.uPlot = UP;
        }
    });
});
