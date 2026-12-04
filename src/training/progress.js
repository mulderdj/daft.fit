// @ts-check
//
// Progress statistics over ride summaries: weekly volume, this week vs.
// last week, power curve, estimated FTP and time in zones.
//

import { addDays, daysBetween, weekStart, monthStart } from './dates.js';
import { isCycling } from './merge.js';
import { isWhere } from './sports.js';

// volume counts every sport, split into cycling, running and other; kJ
// (pedal work) only cycling; power curve, FTP and zones only cycling

import { DURATIONS } from './summary.js';

const WINDOWS = DURATIONS;
const RECENT_DAYS = 42;

function num(x) {
    return Number.isFinite(x) ? x : 0;
}

const SPORT_GROUPS = ['cycling', 'running', 'other'];
const sportGroup = s => (isCycling(s) ? 'cycling' : /run/.test(String(s.sport ?? '')) ? 'running' : 'other');

function part(list) {
    return {
        count: list.length,
        hours: list.reduce((a, s) => a + num(s.duration), 0) / 3600,
        tss:   list.reduce((a, s) => a + num(s.tss), 0),
    };
}

// rides: every activity (the name is kept for older readers)
function totals(list) {
    const all = part(list);
    const sports = Object.fromEntries(SPORT_GROUPS.map(g => [g, part(list.filter(s => sportGroup(s) === g))]));
    return {
        rides: all.count,
        hours: all.hours,
        tss:   all.tss,
        kj:    list.filter(isCycling).reduce((a, s) => a + num(s.kj), 0),
        sports,
    };
}

function between(summaries, from, to) {
    return summaries.filter(s => s.day >= from && s.day <= to);
}

// the last `weeks` Monday-starting weeks, oldest first, ending with this week
function weekStarts(today, weeks) {
    const current = weekStart(today);
    return Array.from({length: weeks}, (_, i) => addDays(current, -7 * (weeks - 1 - i)));
}

function weeklyVolume(summaries, today, weeks = 12) {
    return weekStarts(today, weeks).map(week => ({week, ...totals(between(summaries, week, addDays(week, 6)))}));
}

function weekCompare(summaries, today) {
    const monday = weekStart(today);
    const upTo = daysBetween(monday, today);
    const lastMonday = addDays(monday, -7);
    return {
        current:  totals(between(summaries, monday, today)),
        previous: totals(between(summaries, lastMonday, addDays(lastMonday, upTo))),
    };
}

// the best per window, and the ride that set it (an equal best keeps the
// earlier ride); W/kg is its own best, by the ride's weight, else `weight`
function bests(list, weight = null) {
    const watts = WINDOWS.map(() => null);
    const wkg = WINDOWS.map(() => null);
    const from = WINDOWS.map(() => null);
    for(const s of list) {
        WINDOWS.forEach((w, i) => {
            const b = s.best?.[w];
            if(Number.isFinite(b) && b > 0 && (watts[i] === null || b > watts[i])) {
                watts[i] = b;
                from[i] = {id: s.id, day: s.day, name: s.name ?? null};
            }
            const kg = s.weight > 0 ? s.weight : weight > 0 ? weight : null;
            if(Number.isFinite(b) && b > 0 && kg && (wkg[i] === null || b / kg > wkg[i])) wkg[i] = b / kg;
        });
    }
    return {watts, wkg, from};
}

// a best over a longer time is also one over every shorter time: rides that
// carry only some durations (older Garmin activities) never leave a shorter
// duration below a longer one (durations nobody measured stay empty)
function envelope(b) {
    let w = null, k = null, from = null;
    for(let i = WINDOWS.length - 1; i >= 0; i--) {
        if(b.watts[i] !== null) {
            if(w !== null && b.watts[i] < w) { b.watts[i] = w; b.from[i] = from; }
            else { w = b.watts[i]; from = b.from[i]; }
        }
        if(b.wkg[i] !== null) {
            if(k !== null && b.wkg[i] < k) b.wkg[i] = k;
            else k = b.wkg[i];
        }
    }
    return b;
}

// where: 'all', 'indoor' (virtual and trainer rides) or 'outdoor'
function powerCurve(all, today, {recentDays = RECENT_DAYS, compare = 'all', weight = null, where = 'all'} = {}) {
    const summaries = all.filter(s => isCycling(s) && isWhere(s, where));
    const seasonStart = `${String(today).slice(0, 4)}-01-01`;
    const recent = envelope(bests(between(summaries, addDays(today, -(recentDays - 1)), today), weight));
    const allTime = envelope(bests(summaries.filter(s => s.day <= today), weight));
    if(compare === 'prior') {
        const priorSeason = envelope(bests(summaries.filter(s => s.day < seasonStart), weight));
        return {windows: WINDOWS, recent, allTime, priorSeason};
    }
    return {windows: WINDOWS, recent, allTime};
}

// FTP from the best 20 minutes (× 0.95) or 60 minutes, whichever is
// higher, with the effort that decided it
function ftpEstimateDetail(list) {
    const {watts, from} = bests(list);
    const i20 = WINDOWS.indexOf(1200), i60 = WINDOWS.indexOf(3600);
    const b20 = watts[i20], b60 = watts[i60];
    if(b20 === null && b60 === null) return {ftp: null, from: null, factor: null};
    const by20 = b20 === null ? 0 : 0.95 * b20;
    const use60 = b60 !== null && b60 >= by20;
    const [seconds, i, factor] = use60 ? [3600, i60, 1] : [1200, i20, 0.95];
    return {ftp: use60 ? b60 : by20, factor, from: {seconds, watts: watts[i], ...from[i]}};
}

function ftpEstimate(list) {
    return ftpEstimateDetail(list).ftp;
}

function ftpEstimates(all, today, weeks = 12) {
    const summaries = all.filter(isCycling);
    return weekStarts(today, weeks).map(week => {
        const end = addDays(week, 6) < today ? addDays(week, 6) : today;
        return {week, ...ftpEstimateDetail(between(summaries, addDays(end, -(RECENT_DAYS - 1)), end))};
    });
}

function sumZones(list) {
    const seconds = Array(7).fill(0);
    for(const s of list) (s.zoneSeconds ?? []).forEach((x, i) => { if(i < 7) seconds[i] += num(x); });
    return seconds;
}

function zoneTotals(all, today, by = 'week', count = 12) {
    const summaries = all.filter(isCycling);
    if(by === 'month') {
        const months = [monthStart(today)];
        while(months.length < count) months.unshift(monthStart(addDays(months[0], -1)));
        return months.map((period, i) => {
            const next = months[i + 1] ?? addDays(monthStart(addDays(period, 31)), 0);
            return {period, seconds: sumZones(summaries.filter(s => s.day >= period && s.day < next && s.day <= today))};
        });
    }
    return weekStarts(today, count).map(period =>
        ({period, seconds: sumZones(between(summaries, period, addDays(period, 6)))}));
}

export { weeklyVolume, weekCompare, powerCurve, ftpEstimates, zoneTotals, WINDOWS, RECENT_DAYS, SPORT_GROUPS, sportGroup };
