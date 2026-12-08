// @ts-check
//
// Voice coach: decides what to say and when. No audio here.
//
// Fed one snapshot per ride second while a workout runs; returns the lines to
// speak, each with a priority for the speech layer:
//   high    interrupts whatever is being said (next interval, go, done)
//   normal  queued behind the current line (recap, halfway, last minute)
//   low     dropped when something is already being said (motivation, nudges)
//
// Chattiness: 0 off, 1 intervals, 2 + recap after intervals, 3 + during.
//

import { phrase, cleanTone } from './phrases.js';
import { t as tr, dateLocale } from '../i18n/index.js';

// how much the coach says, each with its name in the rider's language (vc.chat.<key>)
const CHATTINESS = Object.freeze(/** @type {const} */ ([0, 1, 2, 3]).map(key =>
    Object.freeze({key, get label() { return tr(`vc.chat.${key}`); }})));

const WATTS_FROM = 10;          // like models.ftp.toAbsolute: below 10 is relative to FTP
const WORK_IF = 0.75;           // intervals at or above this share of FTP count as work
const WORK_SLOPE = 3;           // ... or at or above this grade (%)
const ANNOUNCE_AT = 10;         // seconds before the next interval
const RECAP_DELAY = 3;          // seconds after an interval ends
const RECAP_MIN = 30;           // shortest interval that gets a recap (s)
const HALFWAY_MIN = 120;
const LAST_MINUTE_MIN = 180;
const MOTIVATION_MIN = 300;
const ON_TARGET = 0.03;         // recap: within ±3 % is on target
const DRIFT = 0.05;             // nudge when the 10 s average is more than 5 % off ...
const DRIFT_SECONDS = 20;       // ... for this long
const NUDGE_GAP = 60;           // at most one nudge a minute
const SETTLE = 15;              // ignore the first seconds of an interval for nudges

/** @param {number} chattiness */
function cleanChattiness(chattiness) {
    const c = Math.round(Number(chattiness));
    return c >= 0 && c <= 3 ? c : 0;
}

/** @param {number} chattiness */
function chattinessLabel(chattiness) {
    return CHATTINESS[cleanChattiness(chattiness)].label;
}

/** @param {number} seconds */
function speakDuration(seconds) {
    const s = Math.max(0, Math.round(seconds));
    const m = Math.floor(s / 60);
    const r = s % 60;
    const mins = m === 1 ? tr('vc.minute') : tr('vc.minutes', {n: m});
    if(m === 0) return tr('vc.seconds', {n: r});
    if(r === 0) return mins;
    return `${mins} ${tr('vc.seconds', {n: r})}`;
}

/** @param {number} p @param {number} ftp */
const toWatts = (p, ftp) => (p >= WATTS_FROM ? p : p * ftp);
/** @param {number} w */
const round5 = w => Math.round(w / 5) * 5;

/**
 * What an interval asks for: duration, target watts, grade, whether it's work,
 * and how to say it.
 * @param {any} interval
 * @param {number} ftp
 */
function describeInterval(interval, ftp) {
    const steps = Array.isArray(interval?.steps) ? interval.steps : [];
    const duration = Number(interval?.duration) || steps.reduce((t, s) => t + (Number(s?.duration) || 0), 0);
    const powered = steps.filter(s => Number.isFinite(s?.power) && s.power > 0);
    const sloped = steps.filter(s => Number.isFinite(s?.slope));

    let target = null;
    let first = null;
    let last = null;
    if(powered.length > 0) {
        let sum = 0, dur = 0;
        for(const s of powered) {
            const d = Number(s.duration) || 1;
            sum += toWatts(s.power, ftp) * d;
            dur += d;
        }
        target = Math.round(sum / dur);
        first = Math.round(toWatts(powered[0].power, ftp));
        last = Math.round(toWatts(powered.at(-1).power, ftp));
    }
    const slope = sloped.length > 0 ? sloped.reduce((t, s) => t + s.slope, 0) / sloped.length : null;

    let what = '';
    if(target !== null && first !== null && last !== null && Math.abs(last - first) > 0.1 * Math.max(first, last)) {
        what = tr('vc.ramp', {a: round5(first), b: round5(last)});
    } else if(target !== null) {
        what = tr('vc.atWatts', {w: round5(target)});
    } else if(slope !== null) {
        what = tr('vc.atPercent', {p: (Math.round(slope * 10) / 10).toLocaleString(dateLocale() ?? 'en-US')});
    }
    const work = (target !== null && ftp > 0 && target / ftp >= WORK_IF) || (target === null && slope !== null && slope >= WORK_SLOPE);
    return {
        duration,
        target,
        slope,
        work,
        desc: [speakDuration(duration), what].filter(Boolean).join(' '),
    };
}

/**
 * @typedef {object} CoachSnapshot
 * @property {number} elapsed        ride seconds
 * @property {number} intervalIndex
 * @property {number} lapTime        seconds left in the interval
 * @property {any[]} intervals       the workout's intervals
 * @property {number} ftp
 * @property {number} power          current power (1 s)
 * @property {number} [powerTarget]  current target watts (follows ramps)
 */

/**
 * @typedef {{moment: import('./phrases.js').Moment, text: string, priority: 'high' | 'normal' | 'low'}} CoachLine
 */

/**
 * @param {{chattiness?: number, tone?: number, rng?: () => number}} [options]
 */
function createCoach(options = {}) {
    let chattiness = cleanChattiness(options.chattiness ?? 0);
    let tone = cleanTone(options.tone ?? 3);
    const rng = options.rng ?? Math.random;
    const lastVariant = new Map();

    /** @type {any} */
    let cur = null;
    /** @type {{at: number, values: Record<string, number>, moment: any} | null} */
    let pendingRecap = null;
    let lastTalk = -Infinity;
    let lastElapsed = -1;

    /** @returns {CoachLine} */
    function line(moment, priority, values = {}) {
        return {moment, priority, text: phrase(tone, moment, values, {rng, last: lastVariant})};
    }

    function reset() {
        cur = null;
        pendingRecap = null;
        lastTalk = -Infinity;
        lastElapsed = -1;
    }

    /** @param {{chattiness?: number, tone?: number}} next */
    function configure(next) {
        if(next.chattiness !== undefined) chattiness = cleanChattiness(next.chattiness);
        if(next.tone !== undefined) tone = cleanTone(next.tone);
    }

    function recapFor(c) {
        if(!c || !c.info.work || c.info.target === null || c.info.duration < RECAP_MIN || c.n === 0) return null;
        const avg = Math.round(c.sum / c.n);
        const ratio = avg / c.info.target;
        const moment = ratio > 1 + ON_TARGET ? 'recapOver' : ratio < 1 - ON_TARGET ? 'recapUnder' : 'recapOn';
        return {moment, values: {avg, target: round5(c.info.target), pct: Math.round(ratio * 100)}};
    }

    /**
     * @param {CoachSnapshot} snap
     * @returns {CoachLine[]}
     */
    function tick(snap) {
        /** @type {CoachLine[]} */
        const out = [];
        // One call per second, plus one when the interval changes mid-second.
        if(snap.elapsed === lastElapsed && cur && cur.index === snap.intervalIndex) return out;
        lastElapsed = snap.elapsed;
        const intervals = Array.isArray(snap.intervals) ? snap.intervals : [];
        const ftp = snap.ftp > 0 ? snap.ftp : 200;
        const idx = snap.intervalIndex;
        if(!(idx >= 0 && idx < intervals.length)) return out;

        if(!cur || cur.index !== idx) {
            const prev = cur;
            const info = describeInterval(intervals[idx], ftp);
            cur = {index: idx, info, sum: 0, n: 0, window: [], off: 0, lastNudge: -Infinity, nextMotivation: 150 + Math.floor(rng() * 30)};
            if(chattiness >= 2) {
                const r = recapFor(prev);
                pendingRecap = r ? {...r, at: snap.elapsed + RECAP_DELAY} : null;
            }
            if(chattiness >= 1) {
                if(!prev) out.push(line(info.work ? 'next' : 'nextEasy', 'high', {desc: info.desc}));
                else if(info.work) out.push(line('go', 'high'));
            }
        }

        const info = cur.info;
        const remaining = Math.max(0, Number(snap.lapTime) || 0);
        const secsIn = info.duration - remaining;
        const power = Number.isFinite(snap.power) && snap.power > 0 ? snap.power : 0;
        cur.sum += power;
        cur.n += 1;

        if(chattiness >= 1 && remaining === ANNOUNCE_AT && idx + 1 < intervals.length) {
            const next = describeInterval(intervals[idx + 1], ftp);
            out.push(line(next.work ? 'next' : 'nextEasy', 'high', {desc: next.desc}));
        }

        if(pendingRecap && snap.elapsed >= pendingRecap.at) {
            out.push(line(pendingRecap.moment, 'normal', pendingRecap.values));
            pendingRecap = null;
        }

        if(chattiness >= 3 && info.work) {
            if(info.duration >= HALFWAY_MIN && secsIn === Math.round(info.duration / 2)) {
                out.push(line('halfway', 'normal'));
            } else if(info.duration >= LAST_MINUTE_MIN && remaining === 60) {
                out.push(line('lastMinute', 'normal'));
            } else if(info.duration >= MOTIVATION_MIN && secsIn >= cur.nextMotivation && remaining > 30 &&
                      snap.elapsed - lastTalk >= 20) {
                out.push(line('motivation', 'low'));
                cur.nextMotivation = secsIn + 150 + Math.floor(rng() * 30);
            }

            const target = Number(snap.powerTarget) > 0 ? Number(snap.powerTarget) : info.target;
            if(target && power > 0 && secsIn >= SETTLE) {
                cur.window.push(power);
                if(cur.window.length > 10) cur.window.shift();
                const avg = cur.window.reduce((a, b) => a + b, 0) / cur.window.length;
                const off = avg / target - 1;
                cur.off = Math.abs(off) > DRIFT ? cur.off + 1 : 0;
                if(cur.off >= DRIFT_SECONDS && snap.elapsed - cur.lastNudge >= NUDGE_GAP && remaining > 10) {
                    out.push(line(off > 0 ? 'driftHigh' : 'driftLow', 'low'));
                    cur.lastNudge = snap.elapsed;
                    cur.off = 0;
                }
            }
        }

        if(out.length > 0) lastTalk = snap.elapsed;
        return out;
    }

    /** @returns {CoachLine[]} */
    function done() {
        const out = [];
        if(chattiness >= 2) {
            const r = recapFor(cur);
            if(r) out.push(line(r.moment, 'high', r.values));
        }
        if(chattiness >= 1) out.push(line('done', out.length ? 'normal' : 'high'));
        reset();
        return out;
    }

    return Object.freeze({tick, done, reset, configure});
}

export {
    CHATTINESS,
    cleanChattiness,
    chattinessLabel,
    speakDuration,
    describeInterval,
    createCoach,
};
