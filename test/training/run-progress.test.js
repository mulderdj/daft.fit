import {
    paceCurve, criticalSpeed, csMissing, runningCp, csTrend, vdot, raceTime, vdotTrend, effectiveVdot, effortVdot,
    marathonShape, predictions, efficiencyTrend, decouplingTrend, runLoad, spikes, consistency, runSpeed, formTrend, formBand,
} from '../../src/training/run-progress.js';
import { bestMeans, RUN_DURATIONS } from '../../src/analysis/run.js';
const RUN_DURATIONS_600 = () => RUN_DURATIONS.indexOf(600);
import { addDays } from '../../src/training/dates.js';

const TODAY = '2026-12-01';
let n = 0;
const run = (day, o = {}) => ({id: `garmin-${++n}`, sport: 'running', subSport: 'road', day, start: Date.parse(day) + 8 * 3600e3,
    duration: 3000, distance: 10000, avgHr: 150, maxHr: 175, elevationGain: 20, ...o});

describe('VDOT', () => {
    test('Daniels: 5 km in 20:00 is about VDOT 49.8, and back', () => {
        expect(vdot(5000, 1200)).toBeCloseTo(49.8, 0);
        expect(raceTime(vdot(5000, 1200), 5000)).toBeCloseTo(1200, -1);
        // a faster time is a higher VDOT; a marathon takes longer than a half
        expect(vdot(5000, 1100)).toBeGreaterThan(vdot(5000, 1200));
        expect(raceTime(50, 42195)).toBeGreaterThan(2 * raceTime(50, 21097));
    });

    test('predictions carry readiness from marathon shape', () => {
        const p = predictions(50, 0.5);
        expect(p.map(x => x.label)).toEqual(['5 km', '10 km', 'Half marathon', 'Marathon']);
        expect(p[0].ready).toBe(1);
        expect(p[3].ready).toBe(0.5);
        expect(predictions(null)).toEqual([]);
    });

    test('effective VDOT from pace and heart rate; best effort as VDOT', () => {
        const s = run('2026-11-20', {gapSpeed: 3.33, avgHr: 150});
        const v = effectiveVdot(s, 185);
        expect(v).toBeGreaterThan(30);
        expect(v).toBeLessThan(70);
        expect(effectiveVdot({...s, avgHr: 90}, 185)).toBeNull();          // under 60 % of max: not used
        expect(effectiveVdot({...s, subSport: 'treadmill'}, 185)).toBeNull();
        expect(effortVdot({...s, bestEfforts: {1000: 200, 5000: 1200}}).metres).toBe(5000);
    });

    test('weekly trend rises when the same heart rate runs faster', () => {
        const list = [];
        for(let i = 0; i < 84; i += 3) list.push(run(addDays(TODAY, -83 + i), {gapSpeed: 3.0 + i * 0.004, avgHr: 150, maxHr: 185}));
        const t = vdotTrend(list, TODAY, {weeks: 12});
        const vals = t.points.map(p => p.vdot).filter(v => v !== null);
        expect(t.hrMax).toBe(185);
        expect(vals.at(-1)).toBeGreaterThan(vals[0]);
    });
});

describe('critical speed', () => {
    test('a straight distance–time line gives CS and D′ back', () => {
        const cs = 4, dp = 200;
        const pts = [180, 300, 600, 1200].map(seconds => ({seconds, speed: cs + dp / seconds}));
        const fit = criticalSpeed(pts);
        expect(fit.cs).toBeCloseTo(4, 2);
        expect(fit.dprime).toBe(200);
        expect(fit.pace).toBe(250);
    });

    test('flat bests (easy runs only) and too few points give none', () => {
        expect(criticalSpeed([180, 300, 600, 1200].map(seconds => ({seconds, speed: 3})))).toBeNull();
        expect(criticalSpeed([{seconds: 300, speed: 4.5}, {seconds: 600, speed: 4.3}])).toBeNull();
    });

    test('the pace curve: recent and ever, longer bests fill shorter ones; trend per week', () => {
        const old = run('2026-06-01', {bestGap: {180: 5.0, 300: 4.8, 600: 4.5, 1200: 4.3}});
        const recent = run('2026-11-25', {bestGap: {180: 4.6, 300: 4.5, 600: 4.6, 1200: 4.2}});
        const treadmill = run('2026-11-26', {subSport: 'treadmill', bestGap: {180: 9}});
        const c = paceCurve([old, recent, treadmill], TODAY);
        const i = d => c.durations.indexOf(d);
        expect(c.allTime[i(180)].speed).toBe(5.0);
        expect(c.recent[i(180)].speed).toBe(4.6);
        expect(c.recent[i(300)].speed).toBe(4.6);   // the 10-min best is faster: it fills 5 min
        const t = csTrend([old, recent], TODAY, {weeks: 4});
        expect(t).toHaveLength(4);
    });
});

describe('efficiency and decoupling', () => {
    test('a run at the usual pace with a lower heart rate scores above 100', () => {
        const list = [];
        for(let i = 0; i < 8; i++) list.push(run(addDays(TODAY, -20 + i * 2), {gapSpeed: 3 + (i % 3) * 0.2, avgHr: 140 + (i % 3) * 8}));
        list.push(run(TODAY, {gapSpeed: 3.2, avgHr: 138}));
        const t = efficiencyTrend(list);
        expect(t.at(-1).score).toBeGreaterThan(100);
        expect(t[0].score).toBeNull();                      // nothing before it
        expect(t.at(-1).ef).toBeCloseTo(3.2 * 60 / 138, 3);
    });

    test('plain speed only on flat road runs', () => {
        expect(runSpeed(run(TODAY, {elevationGain: 20}))).toBeCloseTo(10000 / 3000, 5);
        expect(runSpeed(run(TODAY, {elevationGain: 400}))).toBeNull();
        expect(runSpeed(run(TODAY, {subSport: 'trail'}))).toBeNull();
        expect(runSpeed(run(TODAY, {subSport: 'trail', gapSpeed: 2.9}))).toBe(2.9);
    });

    test('decoupling on long runs only', () => {
        const t = decouplingTrend([run(TODAY, {runDecoupling: 4.2, movingSeconds: 3600}), run(TODAY, {runDecoupling: 9, movingSeconds: 1800})]);
        expect(t).toHaveLength(1);
        expect(t[0].decoupling).toBe(4.2);
    });
});

describe('load, spikes, consistency', () => {
    test('marathon shape: weekly km and long runs against a VDOT', () => {
        const list = [];
        for(let w = 0; w < 26; w++) list.push(run(addDays(TODAY, -7 * w), {distance: 40000}));
        const s = marathonShape(list, TODAY, 50);
        expect(s.weeklyKm).toBeCloseTo(40, 0);
        expect(s.long).toBeGreaterThan(0);
        expect(s.shape).toBeGreaterThan(0.4);
        expect(marathonShape(list, TODAY, null)).toBeNull();
    });

    test('a run more than 10 % longer than the longest of the 30 days before is a spike', () => {
        const list = [run('2026-11-10', {distance: 10000}), run('2026-11-20', {distance: 10500}), run('2026-11-28', {distance: 13000})];
        const s = spikes(list, TODAY);
        expect(s.runs.map(r => r.spike)).toEqual([false, false, true]);
        expect(s.runs[2].pct).toBe(24);
        expect(s.cap).toBeCloseTo(14.3, 1);
    });

    test('run fitness from run load only', () => {
        const list = [run(TODAY, {tss: 60}), {id: 'r', sport: 'cycling', day: TODAY, tss: 200}];
        const l = runLoad(list, TODAY, 10);
        expect(l).toHaveLength(10);
        expect(l.at(-1).tss).toBe(60);
        expect(l.at(-1).atl).toBeGreaterThan(l.at(-1).ctl);
    });

    test('consistency: weeks with a run, longest break, streak', () => {
        const list = [run('2026-11-30'), run('2026-11-24'), run('2026-11-10'), run('2026-11-03')];
        const c = consistency(list, TODAY, 4);
        expect(c.weeksRun).toBe(3);
        expect(c.longestBreak).toBe(13);
        expect(c.sinceLast).toBe(1);
        expect(c.streak).toBe(2);
    });
});

test('bestMeans: the best mean over each duration', () => {
    const v = [...Array(200).fill(3), ...Array(60).fill(5), ...Array(200).fill(3)];
    const b = bestMeans(v, [60, 120, 600]);
    expect(b[60]).toBe(5);
    expect(b[120]).toBe(4);
    expect(b[600]).toBeUndefined();
});

describe('running form', () => {
    test('Garmin bands: higher cadence, lower contact and vertical ratio are better', () => {
        expect(formBand('cadence', 185)).toBe('purple');
        expect(formBand('cadence', 168)).toBe('green');
        expect(formBand('stanceTime', 230)).toBe('blue');
        expect(formBand('verticalRatio', 11)).toBe('red');
        expect(formBand('stepLength', 1.1)).toBeNull();
    });

    test('each run moved to the usual pace: a faster run\'s higher cadence isn\'t progress', () => {
        // cadence rises 10 spm per m/s, the same form throughout; then a better form at the end
        const list = [];
        for(let i = 0; i < 12; i++) {
            const v = 2.8 + (i % 4) * 0.2;
            list.push(run(addDays(TODAY, -60 + i * 4), {avgSpeed: v, dynamics: {cadence: 150 + 10 * v}}));
        }
        list.push(run(TODAY, {avgSpeed: 3.6, dynamics: {cadence: 150 + 10 * 3.6 + 4}}));
        const t = formTrend(list, 'cadence', TODAY);
        expect(t.runs).toHaveLength(13);
        const flat = t.runs.slice(0, 12).map(p => p.value);
        expect(Math.max(...flat) - Math.min(...flat)).toBeLessThan(2);      // speed taken out (the last run tilts the line a little)
        expect(t.runs.at(-1).value - flat[0]).toBeGreaterThan(2);           // the real change stays
        expect(t.pace).toBeGreaterThan(250);
        expect(formTrend([], 'cadence', TODAY).runs).toEqual([]);
    });
});

describe('Phase 8: critical speed envelope and running CP', () => {
    const CS = 4, DP = 200;
    const hard = s => ({seconds: s, speed: CS + DP / s});

    test('known CS and D′ come back from hard efforts', () => {
        const fit = criticalSpeed([180, 300, 420, 600, 900, 1200].map(hard));
        expect(fit.cs).toBeCloseTo(CS, 2);
        expect(fit.dprime).toBeCloseTo(DP, -1);
    });

    test('easy bests under the envelope do not pull CS down', () => {
        const pts = [180, 300, 600, 1200].map(hard).concat([{seconds: 420, speed: 3.2}, {seconds: 720, speed: 3.1}]);
        const fit = criticalSpeed(pts);
        expect(fit.cs).toBeCloseTo(CS, 1);
    });

    test('says what is missing', () => {
        expect(csMissing([])).toMatch(/No hard runs/);
        expect(csMissing([600, 900, 1200].map(hard))).toMatch(/3 to 5 minutes/);
        expect(csMissing([180, 240, 300].map(hard))).toMatch(/10 to 20 minutes/);
        expect(csMissing([180, 300, 600].map(hard))).toBeNull();
    });

    test('running CP from one device only, the one with most runs', () => {
        const power = (cp, wp) => Object.fromEntries([120, 180, 300, 420, 600, 900, 1200].map(d => [d, cp + wp / d]));
        const list = [
            run('2026-11-20', {bestRunPower: power(300, 15000), runPowerDevice: 'garmin:1'}),
            run('2026-11-22', {bestRunPower: power(300, 15000), runPowerDevice: 'garmin:1'}),
            run('2026-11-25', {bestRunPower: power(380, 15000), runPowerDevice: 'stryd:2'}),
        ];
        const r = runningCp(list, TODAY);
        expect(r.device).toBe('garmin:1');
        expect(r.cp).toBeCloseTo(300, -1);
        expect(r.wprime).toBeCloseTo(15000, -3);
        expect(runningCp([run('2026-11-20')], TODAY).missing).toMatch(/No runs with power/);
    });

    test('the curve can show plain pace and power', () => {
        const list = [run('2026-11-20', {bestGap: {600: 4.2}, bestPace: {600: 4.0}, bestRunPower: {600: 290}})];
        expect(paceCurve(list, TODAY, {field: 'bestPace'}).recent[RUN_DURATIONS_600()].speed).toBe(4.0);
        expect(paceCurve(list, TODAY, {field: 'bestRunPower'}).recent[RUN_DURATIONS_600()].speed).toBe(290);
    });
});
