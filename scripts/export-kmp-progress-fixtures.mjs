// Exports the golden fixture behind the KMP Progress metrics: rows shaped as the
// web app stores them and what its own code makes of them (merging, effective
// load, insights, power profile, health smoothing, reading a .fit).
// Run with: TZ=UTC npx tsx scripts/export-kmp-progress-fixtures.mjs

import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

if (typeof globalThis.localStorage === 'undefined') {
    const store = new Map();
    globalThis.localStorage = {
        getItem: (k) => (store.has(k) ? store.get(k) : null),
        setItem: (k, v) => { store.set(String(k), String(v)); },
        removeItem: (k) => { store.delete(k); },
        clear: () => { store.clear(); },
    };
}

const { mergeRides } = await import('../src/training/merge.js');
const { effectiveLoad, restingHrOn } = await import('../src/training/load-sources.js');
const { meanMaximal, powerProfile, cpTrend } = await import('../src/training/rider-model.js');
const { hrvRangeOn } = await import('../src/training/wellness.js');
const { readiness } = await import('../src/training/readiness.js');
const { efficiency, decouplingTrend, durabilityTrend, readinessPairs, polarised, classifyIntensity } = await import('../src/analysis/insights.js');
const { summaryWithFit } = await import('../src/connectors/garmin-files.js');
const { localActivity } = await import('../src/fit/local-activity.js');

const outPath = path.join(path.dirname(fileURLToPath(import.meta.url)), '..', 'kmp', 'test-fixtures', 'training-progress.json');
const TODAY = '2026-04-05';
const DAY = 86400000;
const dayAt = (back) => new Date(Date.parse(`${TODAY}T12:00:00Z`) - back * DAY).toISOString().slice(0, 10);

let seed = 7;
const rnd = () => { seed = (seed * 16807) % 2147483647; return seed / 2147483647; };
const between = (a, b, d = 0) => Math.round((a + rnd() * (b - a)) * 10 ** d) / 10 ** d;

// --- rows, as the web app stores them ---
const own = [], external = [];
for (let back = 200; back >= 0; back -= 2) {
    const day = dayAt(back);
    const start = Date.parse(`${day}T07:00:00Z`);
    const k = (200 - back) / 2;
    const base = { day, start, name: `Activity ${k}` };
    const run = k % 4 === 3;
    if (run) {
        const speed = between(2.6, 3.4, 2), duration = between(1800, 5400);
        // Garmin's list has no run figures; intervals.icu's copy, read from its file, has them
        external.push({ ...base, id: `garmin-${k}`, source: 'garmin', sport: 'run', hasFit: false, duration, distance: Math.round(speed * duration),
            tss: null, avgHr: between(140, 165), maxHr: 180, elevationGain: 20, zoneSeconds: [0, 0, 0, 0, 0, 0, 0], best: {} });
        if (k % 8 === 3) external.push({ ...base, id: `icu-${k}`, source: 'intervals', sport: 'run', hasFit: true, start: start + 20000, duration: duration - 30,
            distance: Math.round(speed * duration), tss: null, avgHr: 150, zoneSeconds: [0, 0, 0, 0, 0, 0, 0], best: null,
            ngp: speed, gapSpeed: speed, bestGap: { 300: between(3.4, 4, 2), 600: 3.4, 1200: null }, bestPace: { 300: 3.6 }, bestEfforts: { 1000: 270, 5000: 1500 },
            runDecoupling: 3.2, movingSeconds: duration - 40, runVersion: 4 });
        continue;
    }
    const np = between(150, 230), avgPower = Math.round(np / between(1.02, 1.14, 2)), ftp = 250;
    const duration = between(2400, 9000);
    const z = [0.2, 0.45, 0.12, 0.1, 0.07, 0.04, 0.02].map((x) => Math.round(x * duration * between(0.7, 1.3, 2)));
    const best = { 5: between(700, 1000), 60: between(380, 480), 120: between(320, 380), 300: between(280, 330), 600: between(260, 290), 1200: between(240, 270), 3600: between(200, 240), 7200: null };
    const full = { sport: 'cycling', duration, distance: duration * 8, tss: between(40, 150, 1), if: Math.round(np / ftp * 1000) / 1000, np, avgPower,
        kj: Math.round(avgPower * duration / 1000), zoneSeconds: z, best, decoupling: between(-2, 9, 1), avgHr: between(125, 155), maxHr: 178, ftp, weight: 72,
        durability: k % 3 === 0 ? { 1000: { 300: between(240, 300), 1200: between(210, 250) } } : null };
    if (k % 4 === 0) own.push({ ...base, id: `own-${k}`, ...full });
    if (k % 4 === 1) external.push({ ...base, id: `icu-${k}`, source: 'intervals', hasFit: false, ...full });
    if (k % 4 !== 2) continue;
    // the same ride twice: Garmin's list without numbers, intervals.icu's with them
    external.push({ ...base, id: `garmin-${k}`, source: 'garmin', hasFit: false, sport: 'cycling', duration, distance: duration * 8, tss: null, if: null, np: null,
        avgPower: null, kj: null, zoneSeconds: [0, 0, 0, 0, 0, 0, 0], best: {}, avgHr: full.avgHr });
    external.push({ ...base, id: `icu-${k}`, source: 'intervals', hasFit: false, start: start + 5000, ...full, rpe: 5 });
}
const wellness = [];
for (let back = 210; back >= 0; back--) {
    if (back % 9 === 4) continue;
    const w = { day: dayAt(back), hrv: between(45, 75), restingHr: between(44, 56), sleepSeconds: between(15500, 30000) };
    if (back % 3) w.bodyBattery = between(20, 95);
    if (back < 20) w.hrvBaseline = { low: 52, high: 66 };
    wellness.push(w);
}
const thresholds = { ftp: 250, cycling: 168, running: 172, runningPace: 285 };

// --- what the web app makes of them ---
const byDay = new Map(wellness.map((d) => [d.day, d]));
const merged = mergeRides(own, external);
const counted = merged.map((s) => ({ ...s, ...effectiveLoad(s, { rating: s.rpe ?? null, thresholds, restingHr: restingHrOn(s.day, byDay) }) }));
const meanMax = meanMaximal(counted, TODAY);
const withRolling = (list) => list.map((p, i) => ({ ...p, rolling: list.rolling[i] }));

// chart-models.js' rollingWellness (it lives with the charts, which need a browser)
const rolling = (key, days) => wellness.map((d) => {
    const from = Date.parse(d.day) - (days - 1) * DAY;
    const vals = wellness.filter((x) => Date.parse(x.day) >= from && x.day <= d.day && x[key] > 0).map((x) => x[key]);
    return vals.length ? Math.round(vals.reduce((a, b) => a + b, 0) / vals.length * 10) / 10 : null;
});

// --- a ride and a run, read from their .fit ---
const fitOf = (sport, n) => {
    const start = Date.parse('2026-04-04T06:00:00Z');
    let distance = 0;
    const records = [];
    for (let i = 0; i < n; i++) {
        const speed = sport === 'running' ? 3 + Math.sin(i / 60) * 0.3 : 9;
        distance += speed;
        records.push({ timestamp: start + i * 1000, power: 200 + (i % 40), heartRate: 140 + (i % 10), cadence: sport === 'running' ? 86 : 90,
            speed, distance, altitude: 50 + Math.sin(i / 200) * 5 });
    }
    const end = start + (n - 1) * 1000;
    const view = localActivity.encode({ records, sport, ftp: 300, laps: [{ start_time: start, timestamp: end, total_elapsed_time: n - 1, total_timer_time: n - 1 }],
        events: [{ timestamp: start, start_time: start, event: 'timer', event_type: 'start' }, { timestamp: end, event: 'timer', event_type: 'stop_all' }] });
    return new Uint8Array(view.buffer, view.byteOffset, view.byteLength);
};
const files = [['cycling', 'cycling'], ['running', 'run']].map(([sport, rowSport]) => {
    const bytes = fitOf(sport, 1500);
    const row = { id: `garmin-${rowSport}`, source: 'garmin', sport: rowSport, day: '2026-04-04', start: Date.parse('2026-04-04T06:00:00Z'), name: 'From a file',
        duration: 1500, distance: 1, tss: 999, np: 999, avgHr: 1, hasFit: false };
    return { row, fit: Buffer.from(bytes).toString('base64'), summary: summaryWithFit(row, bytes, { ftp: 250, weight: 72 }) };
});

const fixture = {
    today: TODAY, thresholds, own, external, wellness,
    merged: counted,
    efficiency: withRolling(efficiency(counted)),
    decoupling: withRolling(decouplingTrend(counted)),
    durability: durabilityTrend(counted, TODAY, { kj: 1000, duration: 300, weeks: 30 }),
    readinessHrv: readinessPairs(counted, wellness, 'hrv').points,
    readinessSleep: readinessPairs(counted, wellness, 'sleep').points,
    polarised: polarised(counted, TODAY, 30),
    pattern: classifyIntensity(counted, TODAY).pattern,
    cpTrend: cpTrend(counted, TODAY, 30),
    profileMen: powerProfile({ meanMax, ftp: 250, weight: 72, table: 'men' }).rows,
    profileWomen: powerProfile({ meanMax, ftp: 250, weight: 72, table: 'women' }).rows,
    hrvRanges: wellness.map((d) => hrvRangeOn(d.day, wellness)).map((r) => (r ? { low: r.low, high: r.high } : null)),
    hrv7: rolling('hrv', 7),
    resting14: rolling('restingHr', 14),
    readiness: Array.from({ length: 200 }, (_, back) => {
        const day = dayAt(back);
        const { state, basis, reasons } = readiness({ today: day, days: wellness, summaries: counted.filter((s) => s.day <= day), ftp: 250 });
        return { day, state, basis, reasons };
    }),
    files,
};
fs.writeFileSync(outPath, `${JSON.stringify(fixture)}\n`, 'utf8');
console.log(`Wrote ${outPath} (${(fs.statSync(outPath).size / 1024).toFixed(1)} KB)`);
