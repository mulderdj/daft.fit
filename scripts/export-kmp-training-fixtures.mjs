// Exports deterministic golden fixtures for Slice 4 (:core:training) without
// touching scripts/export-kmp-fixtures.mjs or kmp/test-fixtures/daft-protocol.json.
// Run with: TZ=UTC npx tsx scripts/export-kmp-training-fixtures.mjs

import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

// Minimal localStorage stub so modules that reference globalThis.localStorage at
// import time (e.g. i18n/index.js) default cleanly to English.
if (typeof globalThis.localStorage === 'undefined') {
    const store = new Map();
    globalThis.localStorage = {
        getItem: (k) => (store.has(k) ? store.get(k) : null),
        setItem: (k, v) => { store.set(String(k), String(v)); },
        removeItem: (k) => { store.delete(k); },
        clear: () => { store.clear(); },
    };
}

import { decodeFit } from '../src/fit/decoder.js';
import { localActivity } from '../src/fit/local-activity.js';
import { FitWriter } from '../src/fit/codec.js';
import { MESG_NUM } from '../src/fit/profile.js';

import { samplesFromRecords, workoutOf, fitSubSportOf, fitToSamples, readRide } from '../src/training/fit-records.js';
import { workoutFromFit } from '../src/training/fit-workout.js';
import { cropFit, cropTimeline } from '../src/training/crop-ride.js';
import { ridePreview } from '../src/training/ride-preview.js';
import {
    rideSummary, SUMMARY_VERSION, BEST_SECONDS, DURATIONS, bestPowers,
    decouplingOf, durabilityPowers,
} from '../src/training/summary.js';
import { mergeRides, isCycling, sameRide, countable } from '../src/training/merge.js';
import { effectiveLoad, mergeThresholds, restingHrOn, thresholdFor, paceLoad, tssOrigin } from '../src/training/load-sources.js';
import {
    dailyTss, pmc, forecast, formLabel, rampRate, rampStatus,
    taperFactor, taperGuidance, projectGoalForm, raceForecast,
} from '../src/training/load.js';
import {
    meanMaximal, fitCp, cpTrend, cpChange, effective, offer, powerProfile, currentModel,
} from '../src/training/rider-model.js';
import { hrvRange, hrvRangeOn, hrvState, latestNight, restingTrend } from '../src/training/wellness.js';
import { readiness, isHard, easier, recoverySpin, nextFreeDay } from '../src/training/readiness.js';
import {
    isGoalEvent, eventTypeLabel, normalizeGoalEvent, goalEventsFromPlan,
    eventLoadTss, phaseFromWeeksOut, phaseForWeek, weeklyPhases,
} from '../src/training/season.js';
import { routeForEvent, eventRoutePoints, readEventRoute } from '../src/training/event-route.js';
import { workoutSteps, plannedTss, planStatus, matchRide, autoSelectWorkout } from '../src/training/plan.js';
import { weeklyVolume, weekCompare, powerCurve, ftpEstimates, zoneTotals } from '../src/training/progress.js';
import { pbOverview } from '../src/training/personal-bests.js';
import {
    runSpeed, paceCurve, criticalSpeed, csMissing, runningCp, csTrend,
    vdot, raceTime, vdotTrend, effectiveVdot, effortVdot,
    marathonShape, predictions, efficiencyTrend, decouplingTrend,
    runLoad, spikes, consistency, formTrend, formBand,
} from '../src/training/run-progress.js';
import { estimateThresholdPace, parsePace } from '../src/training/run-threshold.js';
import { weeklyRunning, bestRuns } from '../src/training/running.js';
import {
    bikeProblem, newBike, withDefaultBike, retiredBike, defaultBikeOn, bikeOf, bikeTotals,
} from '../src/training/bikes.js';
import {
    shoeProblem, newShoe, withDefault, retired, defaultOn, shoeOf, shoeTotals,
} from '../src/training/shoes.js';
import { createThresholdHistory } from '../src/training/threshold-history.js';
import { normalizeWellnessMetrics, mergeWellnessRecord } from '../src/connectors/wellness-store.js';

import {
    latLonToEnu, enuToLatLon, despikeHampel, smoothScalarRTS, smoothTrack2DKF, createLiveGpsFilter,
} from '../src/analysis/gps-kalman.js';
import { detectClimbs, gradeAlong, categoryOf } from '../src/analysis/climbs.js';
import {
    intervalsFromSteps, intervalsFromLaps, detectIntervals, pickIntervals, distanceSplits, markedIntervals,
} from '../src/analysis/intervals.js';
import { pressedLaps, detectRunIntervals, classifyLaps, groupSets } from '../src/analysis/run-intervals.js';
import { rideWorkout } from '../src/analysis/ride-workout.js';
import { analyseRide, intervalStats, plannedVsActual } from '../src/analysis/ride.js';
import { withPace, analyseRun, bestEfforts, bestMeans, gapFactor, paceOf } from '../src/analysis/run.js';
import { runPaceCurve, dynamicsByGrade, thirds } from '../src/analysis/run-insights.js';
import {
    efforts, reps, hrRecovery, rideCurve, powerHr,
    efficiency, decouplingTrend as rideDecouplingTrend, durabilityTrend, readinessPairs, polarised,
    classifyIntensity, planCompliance, plannedDuration, weeklySummary,
    pearson, weekOf, weightTrend,
} from '../src/analysis/insights.js';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const repoRoot = path.resolve(__dirname, '..');
const outPath = path.join(repoRoot, 'kmp', 'test-fixtures', 'training-and-analysis.json');

// Helper: deterministic pseudo-random generator (Mulberry32)
function makeRng(seed) {
    let a = seed >>> 0;
    return () => {
        a |= 0;
        a = (a + 0x6d2b79f5) | 0;
        let t = Math.imul(a ^ (a >>> 15), 1 | a);
        t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t;
        return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
    };
}

function toView(bytes) {
    const u8 = bytes instanceof Uint8Array ? bytes : new Uint8Array(bytes);
    return new DataView(u8.buffer, u8.byteOffset, u8.byteLength);
}

// Sanitize JSON (replace NaN/Infinity with null, preserve structure)
function cleanJson(val) {
    if (typeof val === 'number') return Number.isFinite(val) ? val : null;
    if (val === undefined) return null;
    if (Array.isArray(val)) return val.map(cleanJson);
    if (val && typeof val === 'object') {
        const out = {};
        for (const [k, v] of Object.entries(val)) {
            if (v !== undefined) out[k] = cleanJson(v);
        }
        return out;
    }
    return val;
}

// ---------------------------------------------------------------------------
// 1. fitRecords
// ---------------------------------------------------------------------------
const baseMs = Date.parse('2026-04-10T08:00:00Z');
const rawRecords = [
    { timestamp: baseMs, power: 180, heart_rate: 132, cadence: 85, speed: 8.0, distance: 0, altitude: 100.0, temperature: 16, left_right_balance: 50, stance_time: 235, vertical_oscillation: 82, step_length: 1.05, vertical_ratio: 7.8, stance_time_balance: 50.2, saturated_hemoglobin_percent: 68.5, total_hemoglobin_conc: 12.1, core_temperature: 37.2, respiration_rate: 28 },
    { timestamp: baseMs + 1000, power: 190, heart_rate: 134, cadence: 86, speed: 8.2, distance: 8.2, altitude: 100.4, temperature: 16 },
    // 2s gap (held)
    { timestamp: baseMs + 4000, power: 210, heart_rate: 138, cadence: 88, speed: 8.5, distance: 33.0, altitude: 101.2 },
    // 20s gap (paused via event)
    { timestamp: baseMs + 24000, power: 250, heart_rate: 150, cadence: 92, speed: 9.0, distance: 50.0, altitude: 103.0 },
    { timestamp: baseMs + 25000, power: 260, heart_rate: 152, cadence: 93, speed: 9.1, distance: 59.1, altitude: 103.3 },
    { timestamp: baseMs + 26000, power: null, heart_rate: null, cadence: null, speed: 0, distance: 59.1, altitude: 103.3 },
];
const rawEvents = [
    { timestamp: baseMs, event: 'timer', event_type: 'start' },
    { timestamp: baseMs + 5000, event: 'timer', event_type: 'stop_all' },
    { timestamp: baseMs + 24000, event: 'timer', event_type: 'start' },
    { timestamp: baseMs + 26000, event: 'timer', event_type: 'stop_all' },
];
const rawLaps = [
    { start_time: baseMs, timestamp: baseMs + 5000 },
    { start_time: baseMs + 24000, timestamp: baseMs + 26000 },
];
const fitRecordsOut = samplesFromRecords(rawRecords, rawLaps, rawEvents);

const fitRoundtripBytes = fs.readFileSync(path.join(repoRoot, 'kmp/test-fixtures/fit-roundtrip.fit'));
const fitRoundtripMsgs = decodeFit(toView(fitRoundtripBytes));
const fitRoundtripSamples = fitToSamples(toView(fitRoundtripBytes));
const fitRoundtripRead = readRide(toView(fitRoundtripBytes));
const fitRoundtripWorkout = workoutOf(
    fitRoundtripMsgs.filter((m) => m?.type === 'data' && m.name === 'workout').map((m) => m.fields),
    fitRoundtripMsgs.filter((m) => m?.type === 'data' && m.name === 'workout_step').map((m) => m.fields),
);

const subSportCases = [
    { sport: 'cycling', sub_sport: 'virtual_activity' },
    { sport: 'cycling', sub_sport: 'indoor_cycling' },
    { sport: 'cycling', sub_sport: 'gravel_cycling' },
    { sport: 'cycling', sub_sport: 'mountain' },
    { sport: 'cycling', sub_sport: 'cyclocross' },
    { sport: 'cycling', sub_sport: 'track_cycling' },
    { sport: 'cycling', sub_sport: 'e_bike_fitness' },
    { sport: 'cycling', sub_sport: 'road' },
    { sport: 'running', sub_sport: 'trail' },
    { sport: 'running', sub_sport: 'treadmill' },
    { sport: 'running', sub_sport: 'track' },
    { sport: 'running', sub_sport: 'virtual_activity' },
    { sport: 'running', sub_sport: 'generic' },
];

const fitRecordsSection = {
    inputRecords: rawRecords,
    inputEvents: rawEvents,
    inputLaps: rawLaps,
    samplesFromRecords: fitRecordsOut,
    fitRoundtripWorkout,
    fitRoundtripSamples,
    fitRoundtripRead,
    subSportCases: subSportCases.map((s) => ({ input: s, result: fitSubSportOf(s.sub_sport, s.sport) })),
};

// ---------------------------------------------------------------------------
// 2. fitWorkout (repeat steps, zones, watts+1000, ramps, open step)
// ---------------------------------------------------------------------------
const wkEnc = new FitWriter();
wkEnc.onMesg(MESG_NUM.FILE_ID, { type: 'workout', manufacturer: 'development', product: 1, timeCreated: 1144656000 });
wkEnc.onMesg(MESG_NUM.WORKOUT, { wktName: 'Golden FIT Workout', sport: 'cycling', numValidSteps: 7 });
wkEnc.onMesg(MESG_NUM.WORKOUT_STEP, { messageIndex: 0, wktStepName: 'Warmup', durationType: 'time', durationValue: 300000, targetType: 'power', customTargetValueLow: 1100, customTargetValueHigh: 1175, intensity: 'warmup' });
wkEnc.onMesg(MESG_NUM.WORKOUT_STEP, { messageIndex: 1, wktStepName: 'Hard', durationType: 'time', durationValue: 120000, targetType: 'power', targetValue: 5, intensity: 'active' });
wkEnc.onMesg(MESG_NUM.WORKOUT_STEP, { messageIndex: 2, wktStepName: 'Easy', durationType: 'time', durationValue: 60000, targetType: 'power', customTargetValueLow: 1120, customTargetValueHigh: 1120, intensity: 'rest' });
wkEnc.onMesg(MESG_NUM.WORKOUT_STEP, { messageIndex: 3, durationType: 'repeatUntilStepsCmplt', durationValue: 1, targetValue: 3 });
wkEnc.onMesg(MESG_NUM.WORKOUT_STEP, { messageIndex: 4, wktStepName: 'Threshold', durationType: 'time', durationValue: 180000, targetType: 'power', customTargetValueLow: 1245, customTargetValueHigh: 1255, intensity: 'active' });
wkEnc.onMesg(MESG_NUM.WORKOUT_STEP, { messageIndex: 5, wktStepName: 'Open', durationType: 'open', targetType: 'open', intensity: 'active' });
wkEnc.onMesg(MESG_NUM.WORKOUT_STEP, { messageIndex: 6, wktStepName: 'Cooldown', durationType: 'time', durationValue: 240000, targetType: 'power', customTargetValueLow: 1100, customTargetValueHigh: 1180, intensity: 'cooldown' });
const wkBytes = wkEnc.close();
const wkView = toView(wkBytes);
const fitWorkoutSection = {
    ftp: 250,
    fitBase64: Buffer.from(wkBytes).toString('base64'),
    workout: workoutFromFit(wkView, { ftp: 250 }),
};

// ---------------------------------------------------------------------------
// 3. analysisRide (+ intervals, plannedVsActual, climbs, rideWorkout)
// ---------------------------------------------------------------------------
const rideFtp = 250;
const rideWeight = 72;
const rideSamples = [];
const rngRide = makeRng(42);
// 300s warmup (150W) + 3x(240s @ 300W + 180s @ 130W) + 180s cooldown (140W) + 60s hard finish (340W -> open match)
const segments = [
    { len: 300, p: 150, hr: 125, cad: 85, spd: 8.0, target: 150 },
    { len: 240, p: 300, hr: 168, cad: 95, spd: 10.5, target: 300 },
    { len: 180, p: 130, hr: 138, cad: 82, spd: 7.5, target: 130 },
    { len: 240, p: 295, hr: 171, cad: 94, spd: 10.4, target: 300 },
    { len: 180, p: 130, hr: 140, cad: 81, spd: 7.4, target: 130 },
    { len: 240, p: 305, hr: 174, cad: 96, spd: 10.6, target: 300 },
    { len: 180, p: 130, hr: 142, cad: 80, spd: 7.3, target: 130 },
    { len: 180, p: 140, hr: 130, cad: 84, spd: 7.8, target: 140 },
    { len: 60, p: 340, hr: 176, cad: 98, spd: 11.2, target: 320 },
];
let dist = 0;
let alt = 100;
for (const seg of segments) {
    for (let i = 0; i < seg.len; i++) {
        const noise = Math.round((rngRide() - 0.5) * 8);
        const power = Math.max(0, seg.p + noise);
        const hr = Math.round(seg.hr + (i / seg.len) * 6 + (rngRide() - 0.5) * 2);
        const cad = Math.round(seg.cad + (rngRide() - 0.5) * 3);
        const spd = seg.spd;
        dist += spd;
        alt += (seg.p > 250 ? 0.55 : -0.15);
        rideSamples.push({
            t: rideSamples.length,
            power,
            heartRate: hr,
            cadence: cad,
            speed: Number(spd.toFixed(3)),
            distance: Number(dist.toFixed(2)),
            altitude: Number(alt.toFixed(2)),
            grade: seg.p > 250 ? 5.2 : -1.5,
            target: seg.target,
        });
    }
}
const ridePauses = [{ start: 720, end: 730 }];
const rideLaps = [
    { start: 0, end: 300 },
    { start: 300, end: 540 },
    { start: 540, end: 720 },
    { start: 720, end: 960 },
    { start: 960, end: 1140 },
    { start: 1140, end: 1380 },
    { start: 1380, end: rideSamples.length },
];
const plannedSteps = [
    { duration: 300, power: 150 },
    { duration: 240, power: 300 },
    { duration: 180, power: 130 },
    { duration: 240, power: 300 },
    { duration: 180, power: 130 },
    { duration: 240, power: 300 },
    { duration: 180, power: 130 },
    { duration: 180, power: 140 },
];
const plannedWorkout = {
    meta: { name: '3x4 VO2' },
    intervals: plannedSteps.map((s) => ({ duration: s.duration, steps: [s] })),
};
const rideAnalysis = analyseRide({
    samples: rideSamples,
    pauses: ridePauses,
    laps: rideLaps,
    workout: plannedWorkout,
    ftp: rideFtp,
    weight: rideWeight,
    wprime: 20000,
    cp: 245,
    lthr: 168,
});
const rideDetected = detectIntervals(rideSamples, rideFtp, ridePauses);
const rideFromSteps = intervalsFromSteps(plannedWorkout, rideSamples, { ftp: rideFtp, pauses: ridePauses, laps: rideLaps });
const rideFromLaps = intervalsFromLaps(rideLaps, ridePauses, rideSamples);
const ridePicked = pickIntervals({ workout: plannedWorkout, laps: rideLaps, samples: rideSamples, pauses: ridePauses, ftp: rideFtp });
const ridePva = plannedVsActual(rideFromSteps?.intervals ?? [], rideSamples);
const rideWk = rideWorkout({ id: 'sum-1', workoutId: 'wk-1' }, [{ rideId: 'sum-1', workout: plannedWorkout }], []);

// Synthetic climb profile (distance 0..6000m, flat -> 7% climb -> flat)
const climbSamples = [];
for (let i = 0; i <= 600; i++) {
    const d = i * 10;
    const a = d < 1000 ? 100 : d <= 5000 ? 100 + (d - 1000) * 0.07 : 380;
    climbSamples.push({ distance: d, altitude: Number(a.toFixed(2)), power: d >= 1000 && d <= 5000 ? 290 : 180, heartRate: d >= 1000 && d <= 5000 ? 165 : 132 });
}
const climbsOut = detectClimbs(climbSamples);

const analysisRideSection = {
    ftp: rideFtp,
    weight: rideWeight,
    wprime: 20000,
    cp: 245,
    lthr: 168,
    samples: rideSamples,
    pauses: ridePauses,
    laps: rideLaps,
    plannedSteps,
    plannedWorkout,
    analysis: rideAnalysis,
    detectedIntervals: rideDetected,
    intervalsFromSteps: rideFromSteps,
    intervalsFromLaps: rideFromLaps,
    pickedIntervals: ridePicked,
    plannedVsActual: ridePva,
    rideWorkout: rideWk,
    climbSamples,
    climbs: climbsOut,
    categoryChecks: [
        { lengthM: 1000, gradePct: 4.5, result: categoryOf(1000, 4.5) },
        { lengthM: 2500, gradePct: 6.0, result: categoryOf(2500, 6.0) },
        { lengthM: 5000, gradePct: 7.0, result: categoryOf(5000, 7.0) },
        { lengthM: 8000, gradePct: 7.5, result: categoryOf(8000, 7.5) },
        { lengthM: 12000, gradePct: 8.5, result: categoryOf(12000, 8.5) },
    ],
};

// ---------------------------------------------------------------------------
// 4. analysisRun (+ run intervals, Minetti, GAP, bestEfforts)
// ---------------------------------------------------------------------------
const runSamples = [];
const rngRun = makeRng(99);
let rDist = 0;
let rAlt = 50;
let rLat = 48.8566;
let rLon = 2.3522;
for (let i = 0; i < 1200; i++) {
    // 300s easy (incl. +4% uphill 50..250) + 3x(120s @ 4.6 m/s + 90s @ 2.8 m/s) flat + cooldown (incl. -3% downhill 950..1150)
    const repStart = (i >= 300 && i < 420) ? 300 : (i >= 510 && i < 630) ? 510 : (i >= 720 && i < 840) ? 720 : -1;
    const isFast = repStart >= 0;
    const isJog = (i >= 420 && i < 510) || (i >= 630 && i < 720) || (i >= 840 && i < 930);
    const spd = isFast ? 4.6 : isJog ? 2.8 : 3.2;
    const hr = isFast
        ? Math.round(154 + ((i - repStart) / 120) * 24)
        : isJog
            ? Math.round(176 - (((i - 420) % 210) / 90) * 30)
            : Math.round(145 + (rngRun() - 0.5) * 2);
    const cad = Math.round(isFast ? 186 + (rngRun() - 0.5) * 2 : 174 + (rngRun() - 0.5) * 2);
    const grade = i >= 50 && i < 250 ? 0.04 : i >= 950 && i < 1150 ? -0.03 : 0.0;
    rDist += spd;
    rAlt += spd * grade;
    const altVal = i === 150 ? rAlt + 35 : rAlt; // single altitude spike on uphill
    rLat += 0.000025 * (spd / 3.3);
    rLon += 0.000012 * (spd / 3.3);
    runSamples.push({
        speed: spd,
        distance: Number(rDist.toFixed(2)),
        altitude: Number(altVal.toFixed(2)),
        heartRate: hr,
        cadence: cad,
        lat: Number(rLat.toFixed(7)),
        lon: Number(rLon.toFixed(7)),
        stanceTime: isFast ? 215 : 242,
        verticalOscillation: isFast ? 78 : 88,
        stepLength: isFast ? 1.40 : 1.12,
        verticalRatio: isFast ? 5.6 : 7.8,
        power: isFast ? 320 : 240,
    });
}
const runLaps = [
    { start: 0, end: 300 },
    { start: 300, end: 420 },
    { start: 420, end: 510 },
    { start: 510, end: 630 },
    { start: 630, end: 720 },
    { start: 720, end: 840 },
    { start: 840, end: 1200 },
];
const runAnalysis = analyseRun(runSamples, {
    pauses: [],
    thresholdSpeed: 1000 / 255,
});
const runDetected = detectRunIntervals(runAnalysis.series.gap, {
    pauses: [],
    hr: runSamples.map((s) => s.heartRate),
    speed: runAnalysis.series.speed,
});
const runPressed = pressedLaps(runLaps, runSamples);
const runClassified = classifyLaps(runPressed, runAnalysis.series.gap);
const runGroups = groupSets(runDetected, runSamples);
const runPaceCurveOut = runPaceCurve(runAnalysis, runSamples, { pauses: [] });
const runDynGrade = dynamicsByGrade(runSamples, runAnalysis, { pauses: [] });
const runThirdsOut = thirds(runSamples, runAnalysis, { pauses: [] });

const analysisRunSection = {
    inputSamples: runSamples,
    laps: runLaps,
    lthr: 170,
    thresholdPace: 255,
    hrMax: 192,
    gapFactors: [-0.30, -0.25, -0.10, 0.0, 0.05, 0.10, 0.15, 0.25].map((g) => ({ grade: g, factor: gapFactor(g) })),
    analysis: runAnalysis,
    detectedIntervals: runDetected,
    classifiedLaps: runClassified,
    groupedSets: runGroups,
    runPaceCurve: runPaceCurveOut,
    dynamicsByGrade: runDynGrade,
    thirds: runThirdsOut,
};

// ---------------------------------------------------------------------------
// 5. gpsKalman
// ---------------------------------------------------------------------------
const refLat = 48.8566;
const refLon = 2.3522;
const enuPoint = latLonToEnu(48.8576, 2.3532, refLat, refLon);
const roundtripLatLon = enuToLatLon(enuPoint.x, enuPoint.y, refLat, refLon);
const noisySeries = [100, 100.2, 100.4, 100.5, 145.0, 100.8, 101.0, 101.2, null, 101.6, 101.8, 102.0];
const despiked = despikeHampel(noisySeries, { halfWindow: 2, minDelta: 8, nSigma: 3.0 });
const rtsSmoothed = smoothScalarRTS(noisySeries, {
    dt: 1.0,
    hampel: true,
    hampelHalf: 2,
    hampelMinDelta: 8,
    hampelSigma: 3.0,
    processNoise: 0.04,
    measNoise: 1.2,
});
const trackPts = [];
for (let i = 0; i < 20; i++) {
    const spike = i === 10 ? 0.0025 : 0; // ~278m jump
    trackPts.push({
        tMs: baseMs + i * 1000,
        lat: Number((refLat + i * 0.00009 + spike).toFixed(7)),
        lon: Number((refLon + i * 0.00005).toFixed(7)),
    });
}
const smoothedTrack = smoothTrack2DKF(trackPts);
const liveFilter = createLiveGpsFilter();
const liveOutputs = trackPts.map((p, i) => liveFilter.update({
    lat: p.lat,
    lon: p.lon,
    timestamp: p.tMs,
    accuracy: i === 10 ? 50 : 5,
    altitude: 100 + i * 0.2 + (i === 10 ? 40 : 0),
}));

const gpsKalmanSection = {
    refLat,
    refLon,
    enuInput: { lat: 48.8576, lon: 2.3532 },
    enuPoint,
    roundtripLatLon,
    noisySeries,
    despiked,
    rtsSmoothed,
    trackPts,
    smoothedTrack,
    liveOutputs,
};

// ---------------------------------------------------------------------------
// 6. analysisInsights
// ---------------------------------------------------------------------------
const recentRides = [
    { id: 'r1', day: '2026-04-01', duration: 3600, tss: 65, np: 205, avgHr: 142, ef: 1.44, decoupling: 2.1, avgCadence: 88, sport: 'cycling' },
    { id: 'r2', day: '2026-04-04', duration: 5400, tss: 95, np: 212, avgHr: 146, ef: 1.45, decoupling: 3.4, avgCadence: 89, sport: 'cycling' },
    { id: 'r3', day: '2026-04-07', duration: 4200, tss: 78, np: 218, avgHr: 149, ef: 1.46, decoupling: 4.0, avgCadence: 90, sport: 'cycling' },
];
const analysisInsightsSection = {
    recentRides,
    efforts: efforts(rideAnalysis, rideFtp),
    reps: reps(rideAnalysis, rideFtp),
    hrRecovery: hrRecovery(rideSamples, rideAnalysis, rideFtp, ridePauses),
    rideCurve: rideCurve(rideSamples, { pauses: ridePauses }),
    powerHr: powerHr(rideSamples, ridePauses, 30),
    efficiency: efficiency(recentRides),
    decouplingTrend: rideDecouplingTrend(recentRides),
    polarised: polarised(recentRides, '2026-04-10', 4),
    classifyIntensity: classifyIntensity(recentRides, '2026-04-10', { weeks: 4 }),
    pearsonCheck: pearson([{ x: 1, y: 2 }, { x: 2, y: 4 }, { x: 3, y: 6 }, { x: 4, y: 8 }]),
    weekOfCheck: weekOf('2026-04-10'),
};

// ---------------------------------------------------------------------------
// 7. trainingMerge
// ---------------------------------------------------------------------------
const t0 = Date.parse('2026-04-05T07:00:00Z');
const ownMerge = [
    { id: 'own-1', day: '2026-04-05', start: t0, duration: 3600, tss: 72, sport: 'cycling', name: 'Morning Trainer' },
];
const extMerge = [
    // Matches own-1 by auukiRideId
    { id: 'garmin-1', source: 'garmin', hasFit: true, auukiRideId: 'own-1', day: '2026-04-05', start: t0 + 1000, duration: 3600, tss: 70, sport: 'cycling', name: 'Garmin dup' },
    // 80% overlap with own-1 (should merge into own-1)
    { id: 'icu-80', source: 'intervals', hasFit: false, day: '2026-04-05', start: t0 + 720 * 1000, duration: 3600, tss: 68, sport: 'cycling', name: 'ICU 80%' },
    // 79% overlap with own-1 (should stay separate!)
    { id: 'icu-79', source: 'intervals', hasFit: false, day: '2026-04-05', start: t0 + 756 * 1000, duration: 3600, tss: 68, sport: 'cycling', name: 'ICU 79%' },
    // Same ride across garmin (with fit), fit, intervals -> garmin with fit wins
    { id: 'garmin-2', source: 'garmin', hasFit: true, day: '2026-04-06', start: t0 + 86400_000, duration: 3600, tss: 80, sport: 'cycling', name: 'Garmin Fit' },
    { id: 'fit-2', source: 'fit', hasFit: true, day: '2026-04-06', start: t0 + 86400_000, duration: 3600, tss: 82, sport: 'cycling', name: 'Imported Fit' },
    { id: 'icu-2', source: 'intervals', hasFit: false, day: '2026-04-06', start: t0 + 86400_000, duration: 3600, tss: 79, sport: 'cycling', name: 'ICU Summary' },
    // Garmin summary without fit vs imported fit -> fit wins
    { id: 'garmin-3', source: 'garmin', hasFit: false, day: '2026-04-07', start: t0 + 2 * 86400_000, duration: 3600, tss: 60, sport: 'cycling', name: 'Garmin NoFit' },
    { id: 'fit-3', source: 'fit', hasFit: true, day: '2026-04-07', start: t0 + 2 * 86400_000, duration: 3600, tss: 64, sport: 'cycling', name: 'Fit Beats NoFit' },
    // Same time, different sport family (cycling vs run) -> both kept
    { id: 'run-1', source: 'garmin', hasFit: true, day: '2026-04-05', start: t0, duration: 3600, tss: 65, sport: 'running', name: 'Concurrent Run' },
];
const mergedOut = mergeRides(ownMerge, extMerge);
const trainingMergeSection = {
    own: ownMerge,
    external: extMerge,
    merged: mergedOut,
    countableCheck: countable([...mergedOut, { id: 'hidden-1', hidden: true }]),
    sportChecks: [
        { s: { sport: 'cycling' }, isCycling: isCycling({ sport: 'cycling' }) },
        { s: { sport: 'running' }, isCycling: isCycling({ sport: 'running' }) },
        { s: {}, isCycling: isCycling({}) },
    ],
};

// ---------------------------------------------------------------------------
// 8. trainingLoad (+ load-sources, summary, plan)
// ---------------------------------------------------------------------------
const loadCases = [
    { label: 'power_own', summary: { id: 'l1', duration: 3600, tss: 85, sport: 'cycling' }, opts: { thresholds: { ftp: 250, cycling: 168 } } },
    { label: 'garmin_tss', summary: { id: 'l2', source: 'garmin', hasFit: false, duration: 3600, tss: 74, sport: 'cycling' }, opts: {} },
    { label: 'intervals_tss', summary: { id: 'l3', source: 'intervals', hasFit: false, duration: 3600, tss: 62, sport: 'cycling' }, opts: {} },
    { label: 'pace_ngp', summary: { id: 'l4', duration: 3600, tss: null, sport: 'running', ngp: 3.92 }, opts: { thresholds: { runningPace: 255, running: 170 } } },
    { label: 'pace_flat', summary: { id: 'l5', duration: 3000, distance: 11000, elevationGain: 60, tss: null, sport: 'running' }, opts: { thresholds: { runningPace: 255 } } },
    { label: 'hr_cycling', summary: { id: 'l6', duration: 3600, avgHr: 150, tss: null, sport: 'cycling' }, opts: { thresholds: { cycling: 168 }, restingHr: 52 } },
    { label: 'rpe_only', summary: { id: 'l7', duration: 3600, tss: null, sport: 'cycling' }, opts: { rating: 7 } },
    { label: 'estimate_hike', summary: { id: 'l8', duration: 7200, tss: null, sport: 'hike' }, opts: {} },
];
const loadResults = loadCases.map((c) => ({
    label: c.label,
    result: effectiveLoad(c.summary, c.opts),
}));
const pmcSummaries = [
    { id: 'p1', day: '2026-03-20', duration: 3600, tss: 70, sport: 'cycling' },
    { id: 'p2', day: '2026-03-22', duration: 5400, tss: 110, sport: 'cycling' },
    { id: 'p3', day: '2026-03-25', duration: 3600, tss: 85, sport: 'running' },
    { id: 'p4', day: '2026-03-28', duration: 7200, tss: 140, sport: 'cycling' },
    { id: 'p5', day: '2026-04-01', duration: 3600, tss: 60, sport: 'cycling' },
    { id: 'p6', day: '2026-04-03', duration: 4800, tss: 95, sport: 'cycling' },
    { id: 'p7', day: '2026-04-05', duration: 3600, tss: 80, sport: 'cycling' },
];
const pmcPlan = [
    { id: 'pl1', day: '2026-04-06', workout: { meta: { name: 'Endurance 60' }, intervals: [{ duration: 3600, steps: [{ duration: 3600, power: 180 }] }] } },
    { id: 'pl2', day: '2026-04-08', workout: { meta: { name: 'Sweet Spot' }, intervals: [{ duration: 3600, steps: [{ duration: 1200, power: 160 }, { duration: 1800, power: 225 }, { duration: 600, power: 140 }] }] } },
    { id: 'evA', day: '2026-04-19', kind: 'event', event: { name: 'Spring Gran Fondo', priority: 'A', eventType: 'gran-fondo', targetDurationS: 14400, targetTss: 280 } },
    { id: 'evB', day: '2026-04-12', kind: 'event', event: { name: 'Local Crit', priority: 'B', eventType: 'crit', targetDurationS: 3600 } },
];
const tssByDay = dailyTss(pmcSummaries);
const loadSeries = pmc(tssByDay, '2026-03-20', '2026-04-05');
const plannedByDay = new Map();
for (const e of pmcPlan) {
    if (e.workout) {
        plannedByDay.set(e.day, (plannedByDay.get(e.day) ?? 0) + plannedTss(e.workout, 250));
    }
}
const lastPmc = loadSeries[loadSeries.length - 1];
const forecastOut = forecast(lastPmc, plannedByDay, '2026-04-05', 28);
const raceForecastOut = raceForecast({ today: '2026-04-05', now: lastPmc, plannedByDay, plan: pmcPlan, locale: 'en' });
const rate = rampRate(loadSeries);
// race-day form over fitness, plan coverage, priority and distance to the goal
const raceForecastCases = [];
for (const now of [{ ctl: 60, atl: 85, tsb: -25 }, { ctl: 45, atl: 20, tsb: 25 }, { ctl: 3, atl: 2, tsb: 1 }]) {
    for (const goals of [[['A', 1]], [['B', 2]], [['B', 10]], [['A', 21]], [['A', 60], ['B', 30], ['C', 12]], [['A', 0]], [['A', 120]], [['C', 5]]]) {
        for (const covered of [false, true]) {
            const today = '2026-04-05';
            const dayIn = (n) => new Date(Date.parse(`${today}T12:00:00Z`) + n * 86400000).toISOString().slice(0, 10);
            const planned = covered ? { [dayIn(1)]: 70, [dayIn(3)]: 110, [dayIn(6)]: 150, [dayIn(9)]: 60 } : {};
            const plan = goals.map(([priority, n]) => ({ id: `g${priority}${n}`, day: dayIn(n), kind: 'event', event: { name: `Goal ${priority}`, priority, targetDurationS: 7200 } }));
            const rf = raceForecast({ today, now, plannedByDay: new Map(Object.entries(planned)), plan, locale: 'en' });
            const flat = (g) => (g ? { ...g, forecastByDay: Object.fromEntries(g.forecastByDay) } : null);
            raceForecastCases.push({ now, planned, plan, result: rf ? { ...flat(rf), tuneUp: flat(rf.tuneUp) } : null });
        }
    }
}
const summaryOut = rideSummary(rideSamples, {
    id: 'sum-1',
    start: baseMs,
    name: 'Golden Ride',
    workoutId: 'wk-1',
    ftp: rideFtp,
    weight: rideWeight,
    distance: dist,
    sport: 'cycling',
    subSport: 'indoor',
    lthr: 168,
});

const trainingLoadSection = {
    loadCases,
    loadResults,
    restingHrTest: restingHrOn('2026-04-05', new Map([['2026-04-03', { restingHr: 51 }], ['2026-04-05', { restingHr: 54 }]])),
    pmcSummaries,
    pmcPlan,
    dailyTss: Object.fromEntries(tssByDay.entries()),
    pmc: loadSeries,
    forecast: forecastOut,
    raceForecast: raceForecastOut,
    raceForecastCases,
    rampRate: rate,
    rampStatus: rampStatus(rate, 'en'),
    formLabels: [-35, -15, -5, 5, 20].map((tsb) => ({ tsb, label: formLabel(tsb, 'en') })),
    taperFactors: [0, 3, 7, 12, 20].map((d) => ({ days: d, A: taperFactor(d, 'A'), B: taperFactor(d, 'B'), C: taperFactor(d, 'C') })),
    planStatuses: pmcPlan.map((e) => ({ id: e.id, status: planStatus(e, '2026-04-07') })),
    plannedTssCheck: plannedTss(pmcPlan[1].workout, 250),
    plannedDurationCheck: plannedDuration(pmcPlan[1].workout),
    planCompliance: planCompliance(pmcPlan, pmcSummaries, '2026-04-05', { weeks: 4, blockWeeks: 2, ftp: 250 }),
    weeklySummary: weeklySummary({ summaries: pmcSummaries, plan: pmcPlan, today: '2026-04-05', ftp: 250 }),
    matchRideCheck: matchRide({ id: 'm1', day: '2026-04-06', workoutId: null, sport: 'cycling', duration: 3600 }, pmcPlan),
    autoSelectCheck: autoSelectWorkout({ entries: pmcPlan, today: '2026-04-06', watchStatus: 'stopped', handPickedDay: null }),
    rideSummary: summaryOut,
    summaryVersion: SUMMARY_VERSION,
};

// ---------------------------------------------------------------------------
// 9. riderModel
// ---------------------------------------------------------------------------
const rmSummaries = [
    { id: 'rm1', day: '2026-03-01', sport: 'cycling', weight: 72, best: { 5: 1050, 30: 680, 60: 540, 120: 410, 180: 365, 300: 325, 600: 295, 1200: 278, 3600: 252 } },
    { id: 'rm2', day: '2026-03-20', sport: 'cycling', weight: 72, best: { 5: 1080, 30: 690, 60: 545, 180: 370, 300: 332, 600: 298, 1200: 280 } },
    { id: 'rm3', day: '2026-04-02', sport: 'running', weight: 72, best: { 5: 9999, 300: 9999, 1200: 9999 } }, // must be ignored!
];
const rmMmp = meanMaximal(rmSummaries, '2026-04-05');
const rmFit = fitCp(rmMmp);
const rmCurrent = currentModel({ summaries: rmSummaries, today: '2026-04-05', ftp: 260, typedWprime: 19000, settings: { mode: 'ask', use: null, table: 'men' } });
const rmProfile = powerProfile(rmSummaries, '2026-04-05', { weight: 72, table: 'men' });
const rmTrend = cpTrend(rmSummaries, '2026-04-05', 4);
const riderModelSection = {
    summaries: rmSummaries,
    today: '2026-04-05',
    meanMaximal: rmMmp,
    fitCp: rmFit,
    currentModel: rmCurrent,
    powerProfile: rmProfile,
    cpTrend: rmTrend,
    offerCheck: offer({ fit: { ok: true, cp: 270, wprime: 21500 }, current: { cp: 260, wprime: 20000 } }),
    effectiveCheck: effective({ fitted: rmFit, ftp: 260, typedWprime: 19000, settings: { mode: 'auto', use: null } }),
};

// ---------------------------------------------------------------------------
// 10. readinessAndSeason (+ wellness, eventRoute)
// ---------------------------------------------------------------------------
const wellnessDays = [];
for (let i = 35; i >= 1; i--) {
    const d = new Date(Date.parse('2026-04-05T12:00:00Z') - i * 86400_000).toISOString().slice(0, 10);
    wellnessDays.push({
        day: d,
        hrv: 60 + (i % 5) * 2,
        rhr: 50 + (i % 3),
        restingHr: 50 + (i % 3),
        sleepSeconds: 7.5 * 3600,
        bodyBattery: 75,
    });
}
// Today: low HRV, elevated RHR, short sleep, low body battery
wellnessDays.push({ day: '2026-04-04', hrv: 44, rhr: 56, restingHr: 56, sleepSeconds: 5.5 * 3600, bodyBattery: 32 });
wellnessDays.push({ day: '2026-04-05', hrv: 42, rhr: 58, restingHr: 58, sleepSeconds: 5.2 * 3600, bodyBattery: 28 });

const rdOut = readiness({ today: '2026-04-05', days: wellnessDays, summaries: pmcSummaries, ftp: 250, locale: 'en' });
const rdNoNight = readiness({ today: '2026-04-06', days: wellnessDays, summaries: pmcSummaries, ftp: 250, locale: 'en' });
const sampleTrack = [
    { lat: 48.8566, lon: 2.3522, altitude: 35 },
    { lat: 48.8600, lon: 2.3600, altitude: 48 },
    { lat: 48.8650, lon: 2.3700, altitude: 62 },
    { lat: 48.8700, lon: 2.3800, altitude: 55 },
];
const evRoute = routeForEvent(sampleTrack, { name: 'Paris Loop', distanceM: 3200, climbM: 27 });
const evRoutePts = eventRoutePoints(evRoute);

const readinessAndSeasonSection = {
    wellnessDays,
    today: '2026-04-05',
    readiness: rdOut,
    readinessNoNight: rdNoNight,
    hrvRange: hrvRange(wellnessDays, '2026-04-05'),
    hrvState: hrvState(wellnessDays, '2026-04-05'),
    latestNight: latestNight(wellnessDays, '2026-04-05'),
    restingTrend: restingTrend(wellnessDays, '2026-04-05'),
    nextFreeDay: nextFreeDay(pmcPlan, '2026-04-05'),
    isHardCheck: isHard(pmcPlan[1].workout, 250),
    easierCheck: easier(pmcPlan[1].workout),
    goalEvents: goalEventsFromPlan(pmcPlan),
    phaseForWeek: phaseForWeek(pmcPlan, '2026-04-07'),
    weeklyPhases: weeklyPhases(pmcPlan, '2026-03-30', '2026-04-20'),
    eventLoadChecks: [
        eventLoadTss({ priority: 'A', targetTss: 280 }),
        eventLoadTss({ priority: 'B', targetDurationS: 3600 }),
        eventLoadTss({ priority: 'C', targetDurationS: 3600 }),
    ],
    eventTypeLabels: ['road-race', 'gran-fondo', 'tt', 'custom-race'].map((k) => ({ key: k, label: eventTypeLabel(k, 'en') })),
    eventRoute: evRoute,
    eventRoutePoints: evRoutePts,
};

// ---------------------------------------------------------------------------
// 11. runningTraining (+ progress, personalBests)
// ---------------------------------------------------------------------------
const runSummaries = [];
for (let i = 0; i < 8; i++) {
    const day = new Date(Date.parse('2026-02-15T12:00:00Z') + i * 7 * 86400_000).toISOString().slice(0, 10);
    const spd = 3.3 + i * 0.08;
    const hr = 148 + i * 2;
    const distM = 10000 + (i === 7 ? 6000 : i * 500);
    runSummaries.push({
        id: `run-${i}`,
        day,
        start: Date.parse(`${day}T08:00:00Z`),
        sport: 'running',
        subSport: i === 6 ? 'trail' : 'road',
        name: `Run ${i}`,
        duration: Math.round(distM / spd),
        distance: distM,
        elevationGain: i === 6 ? 450 : 40,
        avgHr: hr,
        maxHr: hr + 20,
        gapSpeed: spd + 0.05,
        ngp: spd + 0.08,
        runDecoupling: i % 2 === 0 ? 3.2 : 5.1,
        tss: 55 + i * 5,
        bestGap: { 180: spd + 0.9, 300: spd + 0.7, 600: spd + 0.45, 1200: spd + 0.25 },
        bestEfforts: { 1000: 235 - i * 2, 1609: 390 - i * 3, 5000: 1320 - i * 10, 10000: 2760 - i * 15 },
        bestRunPower: { 120: 360, 300: 315, 600: 292, 1200: 280 },
        runPowerDevice: 'stryd',
        dynamics: { cadence: 174 + i, stanceTime: 245 - i, verticalRatio: 7.8 - i * 0.1, stepLength: 1.15 + i * 0.02 },
    });
}
const allProgSummaries = [...rmSummaries, ...runSummaries, ...pmcSummaries];
const csPoints = [{ seconds: 180, speed: 4.5 }, { seconds: 300, speed: 4.2 }, { seconds: 600, speed: 3.9 }, { seconds: 1200, speed: 3.7 }];
const runningTrainingSection = {
    runSummaries,
    today: '2026-04-05',
    paceCurve: paceCurve(runSummaries, '2026-04-05'),
    criticalSpeed: criticalSpeed(csPoints),
    csMissingChecks: [
        csMissing([]),
        csMissing([{ seconds: 600, speed: 3.9 }]),
        csMissing([{ seconds: 180, speed: 4.5 }]),
        csMissing([{ seconds: 180, speed: 4.5 }, { seconds: 600, speed: 3.9 }]),
        csMissing(csPoints),
    ],
    runningCp: runningCp(runSummaries, '2026-04-05'),
    vdot5k: vdot(5000, 1200),
    raceTime10k: raceTime(vdot(5000, 1200), 10000),
    vdotTrend: vdotTrend(runSummaries, '2026-04-05', { weeks: 4 }),
    marathonShape: marathonShape(runSummaries, '2026-04-05', 49.8),
    predictions: predictions(49.8, 0.55),
    efficiencyTrend: efficiencyTrend(runSummaries),
    decouplingTrend: decouplingTrend(runSummaries),
    runLoad: runLoad(runSummaries, '2026-04-05', 14),
    spikes: spikes(runSummaries, '2026-04-05', 60),
    consistency: consistency(runSummaries, '2026-04-05', 8),
    formTrendCadence: formTrend(runSummaries, 'cadence', '2026-04-05'),
    formBands: [
        { metric: 'cadence', value: 185, band: formBand('cadence', 185) },
        { metric: 'stanceTime', value: 240, band: formBand('stanceTime', 240) },
        { metric: 'verticalRatio', value: 9.0, band: formBand('verticalRatio', 9.0) },
        { metric: 'stepLength', value: 1.2, band: formBand('stepLength', 1.2) },
    ],
    thresholdPace: estimateThresholdPace(runSummaries, { lthr: 165, today: '2026-04-05' }),
    parsePaceChecks: ['4:52', '4.52', '3:05', '1:59', 'bad'].map((s) => ({ input: s, result: parsePace(s) })),
    weeklyRunning: weeklyRunning(runSummaries, '2026-04-05', 4),
    bestRuns: bestRuns(runSummaries, { today: '2026-04-05', days: 90 }),
    pbRun: pbOverview(allProgSummaries, { sport: 'run', today: '2026-04-05', days: 30 }),
    pbRide: pbOverview(allProgSummaries, { sport: 'ride', today: '2026-04-05', days: 42 }),
    weeklyVolume: weeklyVolume(allProgSummaries, '2026-04-05', 4),
    weekCompare: weekCompare(allProgSummaries, '2026-04-05'),
    powerCurve: powerCurve(allProgSummaries, '2026-04-05', { compare: 'prior', weight: 72 }),
    ftpEstimates: ftpEstimates(allProgSummaries, '2026-04-05', 4),
};

// ---------------------------------------------------------------------------
// 12. ridePreviewAndCrop
// ---------------------------------------------------------------------------
const cropRecords = [];
const cropStartMs = Date.parse('2026-04-10T10:00:00Z');
for (let i = 0; i < 180; i++) {
    cropRecords.push({
        timestamp: cropStartMs + i * 1000,
        power: i < 30 ? 100 : i < 150 ? 250 : 120,
        heartRate: 120 + Math.floor(i / 4),
        cadence: 85,
        speed: 8.5,
        distance: i * 8.5,
        altitude: 100 + i * 0.1,
    });
}
const cropInput = {
    records: cropRecords,
    laps: [
        { start_time: cropStartMs, timestamp: cropStartMs + 90_000, total_elapsed_time: 90, total_timer_time: 90 },
        { start_time: cropStartMs + 90_000, timestamp: cropStartMs + 179_000, total_elapsed_time: 89, total_timer_time: 89 },
    ],
    events: [
        { timestamp: cropStartMs, start_time: cropStartMs, event: 'timer', event_type: 'start' },
        { timestamp: cropStartMs + 179_000, event: 'timer', event_type: 'stop_all' },
    ],
    ftp: 250,
    sport: 'cycling',
    subSport: 'road',
};
const originalCropView = localActivity.encode(cropInput);
const originalCropBytes = new Uint8Array(originalCropView.buffer, originalCropView.byteOffset, originalCropView.byteLength);
const croppedView = cropFit(toView(originalCropBytes), cropStartMs + 30_000, cropStartMs + 150_000);
const croppedBytes = new Uint8Array(croppedView.buffer, croppedView.byteOffset, croppedView.byteLength);
const croppedSamples = fitToSamples(croppedView);
const timeline = cropTimeline(toView(originalCropBytes));
const previewOut = ridePreview(rideSamples, { points: 120, trackPoints: 200 });

const ridePreviewAndCropSection = {
    preview: previewOut,
    originalFitBase64: Buffer.from(originalCropBytes).toString('base64'),
    cropFromMs: cropStartMs + 30_000,
    cropToMs: cropStartMs + 150_000,
    timeline,
    croppedLength: croppedBytes.length,
    croppedSampleCount: croppedSamples.samples.length,
    croppedStart: croppedSamples.start,
    croppedFirstPower: croppedSamples.samples[0]?.power ?? null,
    croppedLastPower: croppedSamples.samples[croppedSamples.samples.length - 1]?.power ?? null,
};

// ---------------------------------------------------------------------------
// 13. gearAndWellness
// ---------------------------------------------------------------------------
const b1 = newBike({ id: 'b1', name: 'Road Bike', type: 'road', startDate: '2026-01-01', initialKm: 1000, serviceKm: 1500, today: '2026-01-01' });
const b2 = newBike({ id: 'b2', name: 'Trainer', type: 'indoor', startDate: '2026-01-01', initialKm: 500, serviceKm: 1000, today: '2026-01-01' });
let bikes = [b1, b2];
bikes = bikes.map((b) => withDefaultBike(bikes, 'b1', '2026-01-01').find((x) => x.id === b.id) ?? b);
bikes = bikes.map((b) => withDefaultBike(bikes, 'b2', '2026-01-01').find((x) => x.id === b.id) ?? b);
const gearRides = [
    { id: 'gr1', day: '2026-04-01', start: t0, sport: 'cycling', subSport: 'road', distance: 100_000, duration: 10800 },
    { id: 'gr2', day: '2026-04-02', start: t0 + 86400_000, sport: 'cycling', subSport: 'indoor', distance: 40_000, duration: 3600 },
    { id: 'gr3', day: '2026-04-03', start: t0 + 2 * 86400_000, sport: 'running', subSport: 'road', distance: 10_000, duration: 2700 },
    { id: 'gr4', day: '2026-04-04', start: t0 + 3 * 86400_000, sport: 'running', subSport: 'road', distance: 15_000, duration: 4000, hidden: true },
];
const s1 = newShoe({ id: 's1', name: 'Daily Trainer', brand: 'Nike', startMeters: 500_000, retireMeters: 700_000, isDefault: true, olderRuns: true, today: '2026-01-01' });
const shoes = [s1];

const wNorm1 = normalizeWellnessMetrics({ hrv: 62, restingHR: 51, sleep: 7.5, bodyBattery: 82 });
const wMerged1 = mergeWellnessRecord(null, { rider: 'default', day: '2026-04-05', source: 'intervals', metrics: { hrv: 55, restingHR: 54, sleep: 6.5 }, now: 1000 });
const wMerged2 = mergeWellnessRecord(wMerged1, { rider: 'default', day: '2026-04-05', source: 'garmin', metrics: { hrv: 60, bodyBattery: 78 }, now: 2000 });
const wMerged3 = mergeWellnessRecord(wMerged2, { rider: 'default', day: '2026-04-05', source: 'manual', metrics: { restingHR: 50 }, now: 3000 });
// Lower precedence must NOT overwrite higher precedence field
const wMerged4 = mergeWellnessRecord(wMerged3, { rider: 'default', day: '2026-04-05', source: 'intervals', metrics: { restingHR: 99, hrv: 99, weight: 71.5 }, now: 4000 });

const gearAndWellnessSection = {
    bikes,
    shoes,
    gearRides,
    bikeTotals: bikeTotals(bikes, gearRides),
    shoeTotals: shoeTotals(shoes, gearRides),
    wellnessNormalized: wNorm1,
    wellnessMergeSteps: [wMerged1, wMerged2, wMerged3, wMerged4],
};

// ---------------------------------------------------------------------------
// 14. thresholdHistory
// ---------------------------------------------------------------------------
const mem = new Map();
const fakeStorage = {
    getItem: (k) => (mem.has(k) ? mem.get(k) : null),
    setItem: (k, v) => { mem.set(k, String(v)); },
};
const th = createThresholdHistory({
    key: (k) => `test:${k}`,
    today: () => '2026-04-10',
    storage: () => fakeStorage,
});
const seededNow = th.seed(
    [
        { day: '2026-01-10', start: 100, sport: 'cycling', ftp: 240, lthr: 165 },
        { day: '2026-02-15', start: 200, sport: 'cycling', ftp: 250, lthr: 166 },
        { day: '2026-03-01', start: 300, sport: 'running', lthr: 172, runningPace: 260 },
    ],
    { ftp: 255, cycling: 166, running: 172, runningPace: 255 },
);
const recordedNow = th.record({ ftp: 260, runningPace: 250 }, '2026-04-05');
const thresholdHistorySection = {
    seededNow,
    recordedNow,
    entries: th.list(),
    queries: ['2025-12-01', '2026-01-10', '2026-02-14', '2026-02-15', '2026-03-01', '2026-04-04', '2026-04-05', '2026-04-10'].map((d) => ({
        day: d,
        values: th.on(d),
    })),
};

// ---------------------------------------------------------------------------
// Emit JSON
// ---------------------------------------------------------------------------
const fixture = cleanJson({
    timeZone: 'UTC',
    fitRecords: fitRecordsSection,
    fitWorkout: fitWorkoutSection,
    analysisRide: analysisRideSection,
    analysisRun: analysisRunSection,
    gpsKalman: gpsKalmanSection,
    analysisInsights: analysisInsightsSection,
    trainingMerge: trainingMergeSection,
    trainingLoad: trainingLoadSection,
    riderModel: riderModelSection,
    readinessAndSeason: readinessAndSeasonSection,
    runningTraining: runningTrainingSection,
    ridePreviewAndCrop: ridePreviewAndCropSection,
    gearAndWellness: gearAndWellnessSection,
    thresholdHistory: thresholdHistorySection,
});

fs.writeFileSync(outPath, JSON.stringify(fixture, null, 2) + '\n', 'utf8');
console.log(`Wrote ${outPath} (${(fs.statSync(outPath).size / 1024).toFixed(1)} KB)`);
