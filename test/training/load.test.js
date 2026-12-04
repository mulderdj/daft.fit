import { dailyTss, pmc, forecast, formLabel, rampRate, rampStatus, raceForecast, taperGuidance } from '../../src/training/load.js';
import { addDays } from '../../src/training/dates.js';

describe('fitness, fatigue and form', () => {
    test('one 100 TSS day', () => {
        const rows = pmc(new Map([['2026-01-01', 100]]), '2026-01-01', '2026-01-02');
        expect(rows).toHaveLength(2);
        expect(rows[0].atl).toBeCloseTo(100 / 7);
        expect(rows[0].ctl).toBeCloseTo(100 / 42);
        expect(rows[0].tsb).toBe(0); // yesterday's values
        expect(rows[1].tsb).toBeCloseTo(100 / 42 - 100 / 7);
    });

    test('constant load converges', () => {
        const m = new Map();
        let d = '2026-01-01';
        for(let i = 0; i < 400; i++) { m.set(d, 100); d = addDays(d, 1); }
        const last = pmc(m, '2026-01-01', addDays('2026-01-01', 399)).at(-1);
        expect(last.ctl).toBeGreaterThan(99);
        expect(last.atl).toBeCloseTo(100, 3);
    });

    test('forecast decays without plan and rises with plan', () => {
        const rest = forecast({ctl: 60, atl: 80}, new Map(), '2026-01-10', 28);
        expect(rest).toHaveLength(28);
        expect(rest[0].day).toBe('2026-01-11');
        expect(rest[0].tsb).toBeCloseTo(-20);
        expect(rest.at(-1).tsb).toBeGreaterThan(0);
        const busy = forecast({ctl: 60, atl: 80}, new Map([['2026-01-11', 150]]), '2026-01-10', 1);
        expect(busy[0].atl).toBeGreaterThan(80);
    });

    test.each([[30, 'Very fresh'], [25, 'Fresh'], [5, 'Fresh'], [0, 'Neutral'], [-10, 'Neutral'],
               [-11, 'Building'], [-30, 'Building'], [-31, 'Overreaching']])
        ('form %d is %s', (t, label) => expect(formLabel(t)).toBe(label));

    test('daily TSS sums rides and ignores rides without power', () => {
        const m = dailyTss([{day: '2026-01-01', tss: 50}, {day: '2026-01-01', tss: 30}, {day: '2026-01-02', tss: null}]);
        expect(m.get('2026-01-01')).toBe(80);
        expect(m.get('2026-01-02') ?? 0).toBe(0);
    });

    test('rampRate computes 7-day CTL change and rampStatus flags rapid build', () => {
        expect(rampRate([{ctl: 10}, {ctl: 20}])).toBeNull();
        const m = new Map();
        for(let i = 0; i < 14; i++) m.set(addDays('2026-01-01', i), i >= 7 ? 120 : 40);
        const rows = pmc(m, '2026-01-01', '2026-01-14');
        const r = rampRate(rows);
        expect(r).toBeCloseTo(rows.at(-1).ctl - rows.at(-8).ctl);
        expect(r).toBeGreaterThan(8);
        expect(rampStatus(r).level).toBe('danger');
        expect(rampStatus(6.2).level).toBe('warn');
        expect(rampStatus(3.1).level).toBe('ok');
        expect(rampStatus(-6.0).level).toBe('muted');
    });

    test('raceForecast projects race-day form, taper benefit, and fatigued / flat guidance', () => {
        const today = '2026-11-23';
        const raceDay = '2026-12-06'; // 13 days out
        const plan = [{id: 'g1', day: raceDay, kind: 'event', event: {name: 'Winter Road Race', priority: 'A'}}];

        // Over-planned right up to race day -> projected TSB < -5 -> fatigued warning + taper suggestion
        const heavyPlan = new Map();
        for(let i = 1; i < 13; i++) heavyPlan.set(addDays(today, i), 110);
        const fatigued = raceForecast({today, now: {ctl: 65, atl: 80, tsb: -15}, plannedByDay: heavyPlan, plan});
        expect(fatigued.daysToGoal).toBe(13);
        expect(fatigued.projected.tsb).toBeLessThan(-5);
        expect(fatigued.status).toBe('fatigued');
        expect(fatigued.guidance).toMatch(/fatigued|trim load/i);
        expect(fatigued.withIdealTaper.tsb).toBeGreaterThan(fatigued.projected.tsb);

        // Tapered plan -> fresh race-day form (+5..+25) and positive taper gain vs holding load
        const taperedPlan = new Map();
        for(let i = 1; i <= 6; i++) taperedPlan.set(addDays(today, i), 55);
        taperedPlan.set(addDays(today, 8), 35);
        taperedPlan.set(addDays(today, 10), 30);
        taperedPlan.set(addDays(today, 12), 20);
        const ready = raceForecast({today, now: {ctl: 65, atl: 70, tsb: -5}, plannedByDay: taperedPlan, plan});
        expect(ready.projected.tsb).toBeGreaterThanOrEqual(5);
        expect(ready.projected.tsb).toBeLessThanOrEqual(25);
        expect(ready.status).toBe('ready');
        expect(ready.taperGain).toBeGreaterThan(0);

        // Excessive rest from high CTL -> projected TSB > +25 -> flat warning
        const tinyPlan = new Map([[addDays(today, 10), 10]]);
        const flat = raceForecast({today, now: {ctl: 85, atl: 45, tsb: 40}, plannedByDay: tinyPlan, plan});
        expect(flat.projected.tsb).toBeGreaterThan(25);
        expect(flat.status).toBe('flat');
        expect(flat.guidance).toMatch(/flat/i);
        expect(taperGuidance(28).status).toBe('flat');
    });

    test('ideal taper scales the pre-taper load once and keeps planned rest days at rest', () => {
        const today = '2026-11-23';
        const raceDay = '2026-12-21'; // 28 days out
        const plan = [{id: 'g1', day: raceDay, kind: 'event', event: {name: 'Race', priority: 'A'}}];
        const plannedByDay = new Map();
        for(let i = 1; i < 28; i++) {
            const daysBefore = 28 - i;
            // the plan already follows the ideal A taper from 100 TSS, with a rest day 3 days out
            const f = daysBefore === 1 ? 0.3 : daysBefore <= 7 ? 0.45 : daysBefore <= 14 ? 0.7 : 1;
            plannedByDay.set(addDays(today, i), daysBefore === 3 ? 0 : 100 * f);
        }
        const rf = raceForecast({today, now: {ctl: 70, atl: 75, tsb: -5}, plannedByDay, plan});
        // the ideal taper must not shave the already-eased days again nor fill the rest day
        expect(rf.withIdealTaper.tsb).toBeCloseTo(rf.projected.tsb, 6);
    });

    test('raceForecast assumes baseline + taper on unplanned weeks and surfaces earlier B tune-ups', () => {
        const today = '2026-11-23';
        const plan = [
            {id: 'gb', day: '2026-12-06', kind: 'event', event: {name: 'Warm-up Crit', priority: 'B', targetTss: 95}},
            {id: 'ga', day: '2027-01-17', kind: 'event', event: {name: 'Main Gran Fondo', priority: 'A', targetTss: 240}},
        ];
        const rf = raceForecast({today, now: {ctl: 60, atl: 62, tsb: -2}, plannedByDay: new Map(), plan});
        expect(rf.goal.id).toBe('ga');
        expect(rf.assumedUnplanned).toBe(true);
        // Baseline + 2-week taper keeps fitness near 55–60 instead of crashing toward 0
        expect(rf.projected.ctl).toBeGreaterThan(50);
        expect(rf.projected.tsb).toBeGreaterThan(5);
        expect(rf.tuneUp?.goal.id).toBe('gb');

        // Only C goals or goals > 90 days out -> null
        expect(raceForecast({
            today, now: {ctl: 60, atl: 60, tsb: 0}, plannedByDay: new Map(),
            plan: [{id: 'gc', day: '2026-12-01', kind: 'event', event: {name: 'Club Spin', priority: 'C'}}],
        })).toBeNull();
    });
});
