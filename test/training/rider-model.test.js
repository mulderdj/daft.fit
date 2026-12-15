/**
 * @jest-environment jsdom
 */
import { meanMaximal, fitCp, cpTrend, cpChange, effective, offer, powerProfile, CATEGORIES, currentModel } from '../../src/training/rider-model.js';
import { modelSettings } from '../../src/training/rider-model-settings.js';
import { DURATIONS } from '../../src/training/summary.js';

const today = '2026-11-24';
const addDays = (d, n) => new Date(Date.parse(d) + n * 86400000).toISOString().slice(0, 10);
// a rider exactly on the model: P = CP + W′/t (capped below 2 min like a real curve)
const curve = (cp, wprime, scale = 1) => Object.fromEntries(DURATIONS.map(d => [d, Math.round((cp + wprime / Math.max(d, 60)) * scale)]));
const ride = (id, daysAgo, best, extra = {}) => ({id, day: addDays(today, -daysAgo), name: `Ride ${id}`, best, sport: 'cycling', ...extra});

describe('best power over the last 90 days', () => {
    test('the best per duration, with the ride it came from; older than 90 days and runs left out', () => {
        const mm = meanMaximal([
            ride('a', 10, {300: 320, 1200: 270}),
            ride('b', 30, {300: 330, 1200: 260}),
            ride('old', 120, {300: 400}),
            ride('run', 5, {300: 500}, {sport: 'run'}),
            ride('legacy', 3, {5: 900}),                              // an old summary with five durations
        ], today);
        expect(mm[300]).toEqual({watts: 330, id: 'b', day: addDays(today, -30), name: 'Ride b'});
        expect(mm[1200].watts).toBe(270);
        expect(mm[5].watts).toBe(900);
        expect(mm[120]).toBeNull();
    });
});

describe('fitting CP and W′', () => {
    test('a rider on the model: CP and W′ recovered, a good fit', () => {
        const f = fitCp(meanMaximal([ride('a', 5, curve(260, 20000))], today));
        expect(f.ok).toBe(true);
        expect(f.cp).toBeCloseTo(260, -1);
        expect(f.wprime).toBeGreaterThan(18000);
        expect(f.wprime).toBeLessThan(22000);
        expect(f.r2).toBeGreaterThan(0.99);
        expect(f.points.map(p => p.seconds)).toEqual([120, 180, 240, 300, 420, 600, 720, 900, 1200]);
        expect(f.points[0]).toMatchObject({id: 'a', name: 'Ride a'});
    });
    test('3 + 12 min test with easy cooldown recovers CP and W′ without 15/20 min drag', () => {
        // true CP = 300 W, W′ = 18 kJ: 180 s @ 400 W, 720 s @ 325 W, followed by easy cooldown
        const best = {120: 400, 180: 400, 240: 325, 300: 325, 420: 325, 600: 325, 720: 325, 900: 284, 1200: 243};
        const f = fitCp(meanMaximal([ride('test', 2, best)], today));
        expect(f.ok).toBe(true);
        expect(f.cp).toBeGreaterThan(292);
        expect(f.cp).toBeLessThan(308);
        expect(f.wprime).toBeGreaterThan(16500);
        expect(f.wprime).toBeLessThan(19500);
    });
    test('what is missing, in words', () => {
        expect(fitCp(meanMaximal([], today))).toMatchObject({ok: false, missing: expect.stringMatching(/No power data/)});
        expect(fitCp(meanMaximal([ride('a', 5, {600: 280, 900: 270, 1200: 265})], today)).missing).toMatch(/2–5 minutes/);
        expect(fitCp(meanMaximal([ride('a', 5, {120: 400, 180: 360, 300: 320})], today)).missing).toMatch(/12–20 minutes/);
        expect(fitCp(meanMaximal([ride('a', 5, {300: 320, 1200: 270})], today)).missing).toMatch(/more efforts/i);
        const flat = fitCp(meanMaximal([ride('a', 5, Object.fromEntries(DURATIONS.map(d => [d, 250])))], today));
        expect(flat.ok).toBe(false);
        expect(flat.missing).toMatch(/all-out/);
    });
});

describe('which CP and W′ W′bal uses', () => {
    const fit = {ok: true, cp: 265, wprime: 23500};
    test('automatically: the fit when there is one, else FTP and the typed W′', () => {
        expect(effective({fit, settings: {mode: 'auto'}, ftp: 250, typedWprime: 20000})).toEqual({cp: 265, wprime: 23500, source: 'model'});
        expect(effective({fit: {ok: false}, settings: {mode: 'auto'}, ftp: 250, typedWprime: 20000})).toEqual({cp: 250, wprime: 20000, source: 'settings'});
    });
    test('ask me: only what the rider accepted', () => {
        expect(effective({fit, settings: {mode: 'ask', use: null}, ftp: 250, typedWprime: 20000})).toEqual({cp: 250, wprime: 20000, source: 'settings'});
        expect(effective({fit, settings: {mode: 'ask', use: {cp: 262, wprime: 22000}}, ftp: 250, typedWprime: 20000})).toEqual({cp: 262, wprime: 22000, source: 'model'});
    });
    test('the offer: when W′ differs by more than 1 kJ or CP by more than 3 %', () => {
        expect(offer({fit, current: {cp: 250, wprime: 20000}})).toEqual({cp: 265, wprime: 23500});
        expect(offer({fit, current: {cp: 262, wprime: 23000}})).toBeNull();
        expect(offer({fit: {ok: false}, current: {cp: 250, wprime: 20000}})).toBeNull();
    });
});

describe('the power profile', () => {
    test('categories from the men\'s and women\'s tables', () => {
        const mm = {5: {watts: 1050}, 60: {watts: 525}, 300: {watts: 330}};
        const p = powerProfile({meanMax: mm, ftp: 262, weight: 75, table: 'men'});
        expect(p.rows.map(r => [r.label, r.wkg, r.category])).toEqual([
            ['5 s', 14, 'Moderate'], ['1 min', 7, 'Good'], ['5 min', 4.4, 'Good'], ['FTP', 3.49, 'Moderate'],
        ]);
        expect(p.sentence).toMatch(/Strongest at (1 min|5 min)/);
        expect(p.sentence).toMatch(/limiter/);
        const w = powerProfile({meanMax: mm, ftp: 262, weight: 75, table: 'women'});
        expect(w.rows.find(r => r.label === '1 min').category).toBe('Excellent');
    });
    test('boundaries and edges: world class at the top, untrained at the bottom', () => {
        const top = powerProfile({meanMax: {5: {watts: 2000}}, ftp: 500, weight: 70, table: 'men'});
        expect(top.rows[0].category).toBe('World class');
        expect(top.rows[3].category).toBe('World class');
        expect(CATEGORIES).toHaveLength(8);
    });
    test('no weight: asks for it; no data: says so; no NaN', () => {
        expect(powerProfile({meanMax: {}, ftp: 250, weight: null, table: 'men'})).toMatchObject({needsWeight: true});
        const p = powerProfile({meanMax: {}, ftp: 250, weight: 75, table: 'men'});
        expect(p.rows.filter(r => r.wkg !== null).map(r => r.label)).toEqual(['FTP']);
        expect(JSON.stringify(p)).not.toMatch(/NaN|Infinity/);
    });
});

describe('the settings, per rider', () => {
    beforeEach(() => localStorage.clear());
    test('Ask me and the men\'s table by default; saved and read back', () => {
        expect(modelSettings.get()).toEqual({mode: 'ask', use: null, table: 'men'});
        modelSettings.set({mode: 'auto'});
        modelSettings.set({table: 'women'});
        expect(modelSettings.get()).toEqual({mode: 'auto', use: null, table: 'women'});
    });
    test('nonsense in storage gives the defaults', () => {
        localStorage.setItem('riderModel', '{"mode":"sometimes","use":{"cp":-1}}');
        expect(modelSettings.get()).toEqual({mode: 'ask', use: null, table: 'men'});
    });
});

describe('the model now, for the app', () => {
    test('fit, what W′bal uses and the offer, from summaries and settings', () => {
        const m = currentModel({summaries: [ride('a', 5, curve(270, 22000))], today, ftp: 250, typedWprime: 20000, settings: {mode: 'ask', use: null, table: 'men'}});
        expect(m.fit.ok).toBe(true);
        expect(m.effective).toEqual({cp: 250, wprime: 20000, source: 'settings'});
        expect(m.offer.cp).toBeCloseTo(270, -1);
        const auto = currentModel({summaries: [ride('a', 5, curve(270, 22000))], today, ftp: 250, typedWprime: 20000, settings: {mode: 'auto', use: null, table: 'men'}});
        expect(auto.effective.source).toBe('model');
        expect(auto.offer).toBeNull();
    });
    test('efforts aging out of 90 days in auto mode: back to FTP and the typed W′', () => {
        const m = currentModel({summaries: [ride('a', 100, curve(270, 22000))], today, ftp: 250, typedWprime: 20000, settings: {mode: 'auto', use: null, table: 'men'}});
        expect(m.fit.ok).toBe(false);
        expect(m.effective).toEqual({cp: 250, wprime: 20000, source: 'settings'});
    });
    test('currentModel includes the 52-week rolling CP/W′ trend', () => {
        const m = currentModel({summaries: [ride('a', 5, curve(270, 22000))], today, ftp: 250, typedWprime: 20000, settings: {mode: 'ask', use: null, table: 'men'}});
        expect(m.trend).toHaveLength(52);
        expect(m.trend.at(-1).cp).toBeCloseTo(270, -1);
    });
});

describe('rolling CP and W′ trend', () => {
    test('weekly 90-day fits track rising CP/W′, ignore runs, and leave unfitted weeks null', () => {
        const rides = [
            ride('early', 42, curve(250, 18000)),
            ride('recent', 3, curve(275, 22000)),
            ride('run', 2, curve(400, 30000), {sport: 'run'}),
            ride('future', -5, curve(350, 30000)),
        ];
        const rows = cpTrend(rides, today, 10, 90);
        expect(rows).toHaveLength(10);
        expect(rows[0].week < rows[9].week).toBe(true);
        expect(rows[0].cp).toBeNull();                          // before early ride
        const mid = rows.find(r => r.week === '2026-10-12');    // after early, before recent
        expect(mid.cp).toBeCloseTo(250, -1);
        expect(mid.wprime).toBeGreaterThan(16500);
        expect(mid.wprime).toBeLessThan(19500);
        expect(mid.r2).toBeGreaterThan(0.99);
        const last = rows.at(-1);
        expect(last.end).toBe(today);
        expect(last.cp).toBeCloseTo(275, -1);                   // higher recent curve, run/future ignored
        expect(last.wprime).toBeGreaterThan(20500);
    });

    test('a year of weeks from known curves: each week recovers its CP and W′; sparse weeks are gaps, not zeros', () => {
        // CP 240 → 280 W and W′ 16 → 24 kJ over the year, one ride a week,
        // except 20 weeks (~5 months) without riding in the middle
        const rides = [];
        for(let w = 52; w >= 0; w--) {
            if(w >= 20 && w < 40) continue;
            const k = (52 - w) / 52;
            rides.push(ride(`w${w}`, w * 7, curve(240 + 40 * k, 16000 + 8000 * k)));
        }
        const rows = cpTrend(rides, today, 52, 90);
        expect(rows).toHaveLength(52);
        // a full window: its best is the latest (highest) curve in it, so the fit is that week's own model
        const last = rows.at(-1);
        expect(last.cp).toBeCloseTo(280, -0.5);
        expect(last.wprime / 1000).toBeCloseTo(24, 0);
        // 90 days after the last ride before the break the window is empty: gaps
        const gaps = rows.filter(r => r.cp === null);
        expect(gaps.length).toBeGreaterThan(4);
        expect(gaps.every(r => r.wprime === null && r.r2 === null)).toBe(true);
        expect(rows.every(r => r.cp === null || r.cp > 200)).toBe(true);
    });

    test('a week with only short efforts (no 12+ min best) is a gap', () => {
        const short = Object.fromEntries(Object.entries(curve(260, 20000)).filter(([d]) => Number(d) <= 300));
        const rows = cpTrend([ride('short', 3, short)], today, 2, 90);
        expect(rows.map(r => r.cp)).toEqual([null, null]);
    });

    test('the same as fitting each week from scratch (meanMaximal + fitCp)', () => {
        const rides = [];
        for(let i = 0; i < 120; i++) {
            const k = Math.sin(i / 9) * 0.08 + 1;
            rides.push(ride(`r${i}`, i * 3, curve(250 * k, 19000 * (2 - k)), i % 7 === 0 ? {sport: 'run'} : {}));
        }
        const rows = cpTrend(rides, today, 52, 90);
        for(const r of rows) {
            const f = fitCp(meanMaximal(rides, r.end, 90));
            expect([r.cp, r.wprime, r.r2]).toEqual(f.ok ? [f.cp, f.wprime, f.r2] : [null, null, null]);
        }
        expect(cpTrend(rides, today, 52, 90)).toEqual(rows);         // again: from the cache, unchanged
    });

    test('the change over the last 6 weeks; null when either end is a gap', () => {
        const row = (cp, wprime) => ({week: 'w', end: 'e', cp, wprime, r2: cp === null ? null : 0.99});
        const rows = [row(250, 20000), row(255, 20500), row(null, null), row(260, 21000), row(262, 21000), row(264, 21500), row(266, 21800)];
        expect(cpChange(rows, 6)).toMatchObject({dCp: 16, dWprime: 1800, cp: 266});
        expect(cpChange(rows.slice(1), 6)).toBeNull();                // too few weeks
        expect(cpChange([...rows.slice(0, -1), row(null, null)], 6)).toBeNull();
        expect(cpChange([row(null, null), ...rows.slice(1)], 6)).toBeNull();
    });

    test('empty or invalid arguments return []', () => {
        expect(cpTrend([], null)).toEqual([]);
        expect(cpTrend([], today, 0)).toEqual([]);
        const empty = cpTrend([], today, 4);
        expect(empty).toHaveLength(4);
        expect(empty.every(r => r.cp === null && r.wprime === null && r.r2 === null)).toBe(true);
    });
});
