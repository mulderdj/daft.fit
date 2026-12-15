// @ts-check
//
// The rider model (cycling): best power over the last 90 days, critical
// power (CP) and W′ fitted from it, which CP and W′ W′bal uses, and the
// power profile.
//
//   meanMaximal(summaries, today, days)  → {seconds: {watts, id, day, name} | null}
//   fitCp(meanMax)                       → {ok, cp, wprime, r2, points} | {ok: false, missing}
//   effective({fit, settings, ftp, typedWprime}) → {cp, wprime, source: 'model' | 'settings'}
//   offer({fit, current})                → {cp, wprime} | null
//   powerProfile({meanMax, ftp, weight, table}) → {rows, sentence} | {needsWeight: true}
//   cpTrend(summaries, today, weeks)     → [{week, end, cp, wprime, r2}] (null: no valid fit)
//   cpChange(trend, weeks)               → {dCp, dWprime, …} | null
//

import { DURATIONS } from './summary.js';
import { isCycling } from './merge.js';
import { t as tr } from '../i18n/index.js';

// why there is no fit: English for AI apps (missing), the key for the rider's language (why)
/** @returns {{ok: false, missing: string, why: [string, object], points?: any[], cp?: undefined, wprime?: undefined, r2?: undefined}} */
const miss = (key, params = undefined, extra = {}) => ({ok: false, ...extra, missing: tr(key, params, 'en'), why: [key, params ?? {}]});

const DAY_MS = 86400000;
const FIT_FROM = 120, FIT_TO = 1200;                 // 2–20 min
const SHORT_MAX = 300, LONG_MIN = 720;
const WPRIME_MIN = 5000, WPRIME_MAX = 60000;
const OFFER_WPRIME = 1000, OFFER_CP = 0.03;
const TREND_WEEKS = 52;                              // the trend: a year of weeks

const addDays = (day, n) => new Date(Date.parse(day) + n * DAY_MS).toISOString().slice(0, 10);
const weekOf = day => {
    const d = new Date(`${day}T00:00:00Z`);
    return addDays(day, -((d.getUTCDay() + 6) % 7));
};
const has = x => Number.isFinite(x) && x > 0;

function meanMaximal(summaries = [], today, days = 90) {
    const from = Number.isFinite(days) ? addDays(today, -(days - 1)) : '';   // Infinity: all time
    const out = Object.fromEntries(DURATIONS.map(d => [d, null]));
    for(const s of summaries) {
        if(!s?.day || s.day < from || s.day > today || !isCycling(s)) continue;
        for(const d of DURATIONS) {
            const w = s.best?.[d];
            if(!has(w)) continue;
            const cur = out[d];
            // an equal best keeps the earlier ride
            if(!cur || w > cur.watts || (w === cur.watts && s.day < cur.day)) out[d] = {watts: w, id: s.id, day: s.day, name: s.name ?? null};
        }
    }
    return out;
}

// upper-envelope + power-space (P = CP + W′/t) fit over the 2–20 min bests.
// Using the upper convex hull in work-time space prevents non-maximal
// durations (e.g. 15–20 min polluted by cooldown after a 3 + 12 min test)
// from dragging CP down, and fitting in Power vs 1/t avoids 100× leverage
// bias at long durations.
function fitCp(meanMax = {}) {
    const points = DURATIONS.filter(d => d >= FIT_FROM && d <= FIT_TO && meanMax[d])
        .map(d => ({seconds: d, ...meanMax[d]}));
    if(!points.length) return miss('rm.noPower');
    if(!points.some(p => p.seconds <= SHORT_MAX)) return miss('rm.needShort', {}, {points});
    if(!points.some(p => p.seconds >= LONG_MIN)) return miss('rm.needLong', {}, {points});
    if(points.length < 3) return miss('rm.needMore', {}, {points});

    // upper convex hull of (t, W = P·t)
    const hull = [];
    for(const p of points) {
        const w = p.watts * p.seconds;
        while(hull.length >= 2) {
            const a = hull[hull.length - 2], b = hull[hull.length - 1];
            const cross = (b.seconds - a.seconds) * (w - a.work) - (b.work - a.work) * (p.seconds - a.seconds);
            if(cross >= 0) hull.pop(); else break;
        }
        hull.push({...p, work: w});
    }

    // pick the best physiological hull edge spanning short → long (or widest valid edge)
    let env = null;
    for(let i = 0; i < hull.length - 1; i++) {
        const a = hull[i], b = hull[i + 1];
        const cp = (b.work - a.work) / (b.seconds - a.seconds);
        const wprime = a.work - cp * a.seconds;
        if(!(cp > 0) || wprime < WPRIME_MIN || wprime > WPRIME_MAX) continue;
        const spans = a.seconds <= SHORT_MAX && b.seconds >= LONG_MIN;
        const span = b.seconds - a.seconds;
        if(!env || (spans && !env.spans) || (spans === env.spans && span > env.span)) {
            env = {cp, wprime, spans, span};
        }
    }

    // keep points within 5 % of the upper envelope; fall back to all points when no valid edge exists
    const used = env ? points.filter(p => {
        const pred = env.cp + env.wprime / p.seconds;
        return pred > 0 && p.watts >= pred * 0.95;
    }) : points;
    const fitPts = used.length >= 2 ? used : points;

    // Power-space OLS: P = CP + W′ · (1 / t)
    const xs = fitPts.map(p => 1 / p.seconds), ys = fitPts.map(p => p.watts);
    const n = xs.length, mx = xs.reduce((a, b) => a + b, 0) / n, my = ys.reduce((a, b) => a + b, 0) / n;
    let sxy = 0, sxx = 0, syy = 0;
    for(let i = 0; i < n; i++) { sxy += (xs[i] - mx) * (ys[i] - my); sxx += (xs[i] - mx) ** 2; syy += (ys[i] - my) ** 2; }
    const wprime = sxx > 0 ? sxy / sxx : 0;
    const cp = my - wprime * mx;
    const r2 = sxx > 0 && syy > 0 ? (sxy * sxy) / (sxx * syy) : 0;
    if(!(cp > 0) || wprime < WPRIME_MIN || wprime > WPRIME_MAX) {
        return miss('rm.noFit', {wp: (wprime / 1000).toFixed(1)}, {points});
    }
    return {ok: true, cp: Math.round(cp), wprime: Math.round(wprime), r2: Math.round(r2 * 1000) / 1000, points: fitPts};
}

function effective({fit, settings = /** @type {{mode?: string, use?: {cp: number, wprime: number} | null}} */ ({}), ftp, typedWprime}) {
    const own = {cp: ftp, wprime: typedWprime, source: 'settings'};
    if(settings.mode === 'auto') return fit?.ok ? {cp: fit.cp, wprime: fit.wprime, source: 'model'} : own;
    const use = settings.use;
    return use && has(use.cp) && has(use.wprime) ? {cp: use.cp, wprime: use.wprime, source: 'model'} : own;
}

function offer({fit, current}) {
    if(!fit?.ok || !current) return null;
    const differs = Math.abs(fit.wprime - current.wprime) > OFFER_WPRIME || Math.abs(fit.cp - current.cp) / current.cp > OFFER_CP;
    return differs ? {cp: fit.cp, wprime: fit.wprime} : null;
}

// --- power profile -------------------------------------------------------------
// lower bounds of each category, W/kg: the CTS classification chart, based on
// Allen & Coggan's power profile
const CATEGORIES = ['Untrained', 'Fair', 'Moderate', 'Good', 'Very good', 'Excellent', 'Exceptional', 'World class'];
const CATEGORY_KEYS = ['untrained', 'fair', 'moderate', 'good', 'veryGood', 'excellent', 'exceptional', 'worldClass'];
const TABLES = {
    men: {
        5:    [0, 11, 12.5, 14.5, 16.5, 18.3, 20.5, 22],
        60:   [0, 5.3, 6, 7, 8.1, 9, 10, 10.9],
        300:  [0, 3, 3.5, 4.1, 4.7, 5.4, 6.3, 7.1],
        ftp:  [0, 2.5, 3, 3.5, 4, 4.5, 5.3, 6],
    },
    women: {
        5:    [0, 8.6, 10.1, 11.7, 13.1, 14.9, 16.6, 18.5],
        60:   [0, 4, 4.6, 5.4, 6.1, 6.9, 7.9, 8.8],
        300:  [0, 2.5, 2.9, 3.4, 3.9, 4.5, 5.1, 5.7],
        ftp:  [0, 2.3, 2.6, 3.1, 3.5, 3.9, 4.7, 5.3],
    },
};
const PROFILE = [{key: 5, label: '5 s'}, {key: 60, label: '1 min'}, {key: 300, label: '5 min'}, {key: 'ftp', label: 'FTP'}];

// where a value sits: the category's index plus how far into it (0–1)
function place(wkg, bounds) {
    let i = bounds.length - 1;
    while(i > 0 && wkg < bounds[i]) i--;
    const next = bounds[i + 1];
    const frac = next ? (wkg - bounds[i]) / (next - bounds[i]) : 0.5;
    return {index: i, score: i + Math.max(0, Math.min(1, frac))};
}

function powerProfile({meanMax = {}, ftp, weight, table = 'men', locale = 'en'}) {
    if(!has(weight)) return {needsWeight: true};
    const say = (key, params) => tr(key, params, locale);
    const t = TABLES[table] ?? TABLES.men;
    const rows = PROFILE.map(p => {
        const watts = p.key === 'ftp' ? (has(ftp) ? ftp : null) : meanMax[p.key]?.watts ?? null;
        if(!has(watts)) return {label: p.label, watts: null, wkg: null, category: null, score: null};
        const wkg = watts / weight;
        const at = place(wkg, t[p.key]);
        return {label: p.label, watts: Math.round(watts), wkg: Math.round(wkg * 100) / 100, category: say(`rm.cat.${CATEGORY_KEYS[at.index]}`), score: at.score};
    });
    const scored = rows.filter(r => r.score !== null);
    let sentence = '';
    if(scored.length >= 2) {
        const top = scored.reduce((a, b) => (b.score > a.score ? b : a));
        const low = scored.reduce((a, b) => (b.score < a.score ? b : a));
        sentence = top.score - low.score < 0.5 ?
            say('rm.even', {cat: top.category.toLowerCase()}) :
            say('rm.strongest', {top: top.label, topCat: top.category.toLowerCase(), low: low.label, lowCat: low.category.toLowerCase()});
    }
    return {rows, sentence, table};
}

// --- CP and W′ trend ------------------------------------------------------------
// a fit depends only on the watts of 2–20 min: per day, the best of each of
// those durations (in FIT_KEYS order); a window's bests are then the days'
const FIT_KEYS = DURATIONS.filter(d => d >= FIT_FROM && d <= FIT_TO);
const dayBests = summaries => {
    const out = new Map();
    for(const s of summaries) {
        let day = out.get(s.day);
        FIT_KEYS.forEach((d, k) => {
            const w = s.best?.[d];
            if(!has(w)) return;
            if(!day) { day = FIT_KEYS.map(() => 0); out.set(s.day, day); }
            if(w > day[k]) day[k] = w;
        });
    }
    return out;
};

// weeks whose bests did not change (most of them, from one render to the
// next) are not fitted again
const fitCache = new Map();
function cachedFit(watts) {
    const key = watts.join(',');
    let fit = fitCache.get(key);
    if(!fit) {
        const f = fitCp(Object.fromEntries(FIT_KEYS.map((d, k) => [d, watts[k] > 0 ? {watts: watts[k]} : null])));
        fit = f.ok ? {cp: f.cp, wprime: f.wprime, r2: f.r2} : {cp: null, wprime: null, r2: null};
        if(fitCache.size >= 1000) fitCache.clear();
        fitCache.set(key, fit);
    }
    return fit;
}

// rolling 90-day fitted CP and W′ per week (oldest first, ending this week);
// a week without a valid fit (fitCp's rules) is null, a gap
function cpTrend(summaries = [], today, weeks = 24, days = 90) {
    if(!today || !(weeks > 0)) return [];
    const daily = dayBests(summaries.filter(s => s?.day && s.day <= today && isCycling(s)));
    const sorted = [...daily.keys()].sort();
    const current = weekOf(today);
    const out = [];
    for(let i = weeks - 1; i >= 0; i--) {
        const week = addDays(current, -7 * i);
        const sun = addDays(week, 6);
        const end = sun < today ? sun : today;
        const from = addDays(end, -(days - 1));
        const watts = FIT_KEYS.map(() => 0);
        for(const day of sorted) {
            if(day < from) continue;
            if(day > end) break;
            const b = daily.get(day);
            for(let k = 0; k < watts.length; k++) if(b[k] > watts[k]) watts[k] = b[k];
        }
        out.push({week, end, ...cachedFit(watts)});
    }
    return out;
}

// the change over the last `weeks` weeks: this week's fit against the fit
// that many weeks before; null when either is a gap
function cpChange(rows = [], weeks = 6) {
    const last = rows.at(-1), base = rows.at(-1 - weeks);
    if(!last || !base || last.cp === null || base.cp === null) return null;
    return {weeks, cp: last.cp, wprime: last.wprime, dCp: last.cp - base.cp, dWprime: last.wprime - base.wprime, from: base.week};
}

// everything the app needs at once
function currentModel({summaries, today, ftp, typedWprime, settings}) {
    const meanMax = meanMaximal(summaries, today);
    const fit = fitCp(meanMax);
    const eff = effective({fit, settings, ftp, typedWprime});
    const trend = today ? cpTrend(summaries, today, TREND_WEEKS) : [];
    return {meanMax, fit, effective: eff, offer: settings?.mode === 'auto' ? null : offer({fit, current: eff}), trend, settings};
}

export { meanMaximal, fitCp, cpTrend, cpChange, TREND_WEEKS, effective, offer, powerProfile, currentModel, CATEGORIES, TABLES };
