// @ts-check
//
// Pure data preparation, decimation, and scale helpers for <live-chart>.
// Kept free of DOM / uPlot so it can be unit-tested directly and stays cheap
// during 1 Hz live ride updates.
//

import { t } from '../../i18n/index.js';
const MAX_LIVE_POINTS = 1200;

const RANGES = [
    {key: '5',   label: '5 min',      seconds: 300},
    {key: '20',  label: '20 min',     seconds: 1200},
    {key: 'all', i18n: 'dash.wholeRide', get label() { return t('dash.wholeRide'); }, seconds: Infinity},
];

const SERIES = [
    {key: 'power',   i18n: 'ride.power', get label() { return t('ride.power'); }},
    {key: 'target',  i18n: 'ride.target', get label() { return t('ride.target'); }},
    {key: 'hr',      i18n: 'analysis.heartRate', get label() { return t('analysis.heartRate'); }},
    {key: 'cadence', i18n: 'ride.cadence', get label() { return t('ride.cadence'); }},
    {key: 'wbal',    i18n: 'ride.wbal', get label() { return t('ride.wbal'); }},
];

function fmtTime(seconds) {
    seconds = Math.max(0, Math.round(seconds));
    const h = Math.floor(seconds / 3600);
    const m = Math.floor((seconds % 3600) / 60);
    const s = seconds % 60;
    const mm = String(m).padStart(h > 0 ? 2 : 1, '0');
    const ss = String(s).padStart(2, '0');
    return h > 0 ? `${h}:${mm}:${ss}` : `${mm}:${ss}`;
}

function powerMax(ftp, dataMax) {
    const base = Math.max((ftp > 0 ? ftp : 200) * 1.3, Number.isFinite(dataMax) ? dataMax : 0);
    return Math.ceil(base / 50) * 50;
}

function powerSplits(ftp, scaleMax) {
    if(!(ftp > 0)) return [0, Math.round(scaleMax / 2), scaleMax];
    return [0.5, 0.75, 1.0, 1.25]
        .map(f => ftp * f)
        .filter(v => v <= scaleMax);
}

// a run's pace axis, over speed (m/s) so that faster is higher: a little above and
// below what was run, standing left out
function speedBounds(min, max) {
    if(!Number.isFinite(min) || !Number.isFinite(max) || !(max > 0)) return [1000 / 480, 1000 / 240];
    const lo = Math.max(1000 / 900, min * 0.95), hi = Math.max(max * 1.05, lo + 0.5);
    return [lo, hi];
}

// whole half minutes per km (or mile), at most five of them
function paceSplits(lo, hi, perUnit = 1000) {
    if(!(lo > 0) || !(hi > lo)) return [];
    const fast = perUnit / hi, slow = perUnit / lo;
    const step = [15, 30, 60, 120, 300].find(s => (slow - fast) / s <= 5) ?? 600;
    const out = [];
    for(let p = Math.floor(slow / step) * step; p >= fast; p -= step) out.push(perUnit / p);
    return out;
}

function hrBounds(min, max) {
    if(!Number.isFinite(min) || !Number.isFinite(max) || max <= 0) return [80, 190];
    const hMin = Math.max(40, Math.floor((min - 10) / 10) * 10);
    const hMax = Math.max(hMin + 40, Math.ceil((max + 10) / 10) * 10);
    return [hMin, hMax];
}

function hrTicks(hMin, hMax, plotHeightPx) {
    if(!Number.isFinite(hMin) || !Number.isFinite(hMax)) return [];
    return plotHeightPx > 120 ? [hMin, Math.round((hMin + hMax) / 2), hMax] : [hMin, hMax];
}

function windowFor(count, rangeKey) {
    const range = RANGES.find(r => r.key === rangeKey) ?? RANGES[1];
    const windowSec = Number.isFinite(range.seconds) ? range.seconds : Math.max(count, 300);
    const start = Math.max(0, count - windowSec);
    return {start, end: count, windowSec, xMin: start, xMax: start + windowSec};
}

/**
 * Slice and (when span > maxPoints) decimate SessionStats arrays into uPlot's
 * columnar AlignedData format: [x, power, wbal, target, cadence, hr].
 * Zero values in power, target, cadence, and hr become `null` so lines break
 * cleanly over dropouts / pauses.
 *
 * A run (`run`) has speed (m/s) and its target in the places of power and target,
 * drawn as pace, and no W′bal.
 */
function buildLiveData(session, rangeKey, maxPoints = MAX_LIVE_POINTS, run = false) {
    const lead = (run ? session?.speed : session?.power) ?? [];
    const aim = (run ? session?.speedTarget : session?.target) ?? [];
    const count = session?.count ?? 0;
    const win = windowFor(count, rangeKey);
    const span = win.end - win.start;

    if(span <= 0) {
        return {
            ...win,
            step: 1,
            hasHr: false,
            data: [[], [], [], [], [], []],
        };
    }

    const xs = [];
    const power = [];
    const wbal = [];
    const target = [];
    const cadence = [];
    const hr = [];
    let hasHr = false;

    const cap = Math.max(1, Math.floor(maxPoints));
    if(span <= cap) {
        for(let i = win.start; i < win.end; i++) {
            const p = lead[i];
            const t = aim[i];
            const h = session.hr[i];
            const c = session.cadence[i];
            const wb = run ? null : session.wbalSeries[i] ?? 0;
            xs.push(i);
            power.push(p > 0 ? p : null);
            wbal.push(wb);
            target.push(t > 0 ? t : null);
            cadence.push(c > 0 ? c : null);
            if(h > 0) { hr.push(h); hasHr = true; } else { hr.push(null); }
        }
        return {...win, step: 1, hasHr, data: [xs, power, wbal, target, cadence, hr]};
    }

    const per = span / cap;
    for(let bIdx = 0; bIdx * per < span; bIdx++) {
        const a = win.start + Math.floor(bIdx * per);
        const b = Math.min(win.end, win.start + Math.floor((bIdx + 1) * per));
        if(b <= a) continue;
        let p = 0, t = 0, tc = 0, h = 0, hc = 0, cd = 0, cc = 0, wb = 0;
        for(let i = a; i < b; i++) {
            p += lead[i] ?? 0;
            wb += session.wbalSeries[i] ?? 0;
            if(aim[i] > 0) { t += aim[i]; tc++; }
            if(session.hr[i] > 0) { h += session.hr[i]; hc++; }
            if(session.cadence[i] > 0) { cd += session.cadence[i]; cc++; }
        }
        const len = b - a;
        const avgP = p / len;
        xs.push(a);
        power.push(avgP > 0 ? avgP : null);
        wbal.push(run ? null : wb / len);
        target.push(tc ? t / tc : null);
        cadence.push(cc ? cd / cc : null);
        if(hc) { hr.push(h / hc); hasHr = true; } else { hr.push(null); }
    }

    return {...win, step: per, hasHr, data: [xs, power, wbal, target, cadence, hr]};
}

export {
    MAX_LIVE_POINTS,
    RANGES,
    SERIES,
    fmtTime,
    powerMax,
    powerSplits,
    speedBounds,
    paceSplits,
    hrBounds,
    hrTicks,
    windowFor,
    buildLiveData,
};
