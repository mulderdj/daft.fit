// @ts-check
//
// Intervals on foot, and the laps that are intervals.
//
//   pressedLaps(laps)        the laps a rider pressed: a watch's automatic laps
//                            (every km, every few minutes, at a place) are splits,
//                            not intervals. Laps with no trigger (older files,
//                            this app's own) count as before.
//   detectRunIntervals(gap)  work stretches from grade-adjusted speed: clearly
//                            faster than the run's easy pace, 20 s or more, with
//                            the recoveries between them
//   classifyLaps(ivs, gap)   pressed laps on a run: work or recovery by their speed
//   groupSets(ivs, samples)  similar reps in a row: "6 × 800 m @ 3:42 /km, 90 s jog"
//
// Pure. Speeds in m/s per sample (null where unknown), times in samples.
//

const AUTO = new Set(['time', 'distance', 'position_start', 'position_lap', 'position_waypoint', 'position_marked']);
const SMOOTH = 30;          // s, centred rolling mean: a trail's rocks and turns don't make reps
const BASE_PCT = 0.5;       // the run's usual pace: its median speed
const FASTER = 1.2;         // work: 20 % faster than usual…
const CONTRAST = 1.15;      // …and 15 % faster than the 90 s before and after it (a recovery between)
const AROUND = 90;          // s
const MIN_WORK = 30;        // s
const MIN_REP_SPEED = 2.2;  // m/s grade-adjusted (7:30 /km): slower is a hike, however it compares with the run
const MIN_REP_MOVING = 1.8; // m/s over the ground (9:15 /km): a steep hike's GAP can pass the first, never this
const MERGE_GAP = 15;       // s: a stumble or a corner doesn't split a rep
const MIN_REST = 10;        // s
const MIN_REPS = 3;         // a session: three reps, or one block of
const MIN_BLOCK = 480;      // s: a tempo block (2 × 10 min) needs no set around it
const REST_LIKE = 0.5;      // recoveries within 50 % of each other: a set, not a trail's surges
const REST_MAX = 3;         // and no longer than 3 reps…
const REST_MAX_S = 300;     // …or 5 minutes
const HR_RISE = 4;          // bpm: heart rate rising in a rep, or falling after it (it lags: never rep against recovery averages)
const HR_AFTER = 60;        // s
const AUTO_LENGTHS = [1000, 1609.34, 5000, 8046.7, 10000];   // m: a watch's usual automatic laps
const AUTO_NEAR = 0.03;     // laps within 3 % of one…
const AUTO_SHARE = 0.75;    // …for three quarters of them: automatic laps
const LIKE = 0.25;          // reps within 25 % of each other's length are alike
const EASY_PCT = 0.25;      // for sorting laps: the slow quarter
const SAME = 0.2;           // reps within 20 % of each other's length are one set

const num = x => typeof x === 'number' && Number.isFinite(x);
const inPause = (t, pauses) => pauses.some(p => t >= p.start && t < p.end);
const pausedIn = (a, b, pauses) => pauses.reduce((n, p) => n + Math.max(0, Math.min(b, p.end) - Math.max(a, p.start)), 0);

// laps of a watch's automatic length (1 km, 1 mile, 5 km…), but for the last:
// automatic laps from a file that doesn't say so (intervals.icu's)
function evenLaps(laps, samples) {
    const full = laps.slice(0, -1);
    if(full.length < 3 || !samples.length) return false;
    const at = t => { for(let k = Math.min(t, samples.length - 1); k >= 0; k--) if(num(samples[k]?.distance)) return samples[k].distance; return null; };
    const lengths = full.map(l => { const a = at(l.start), b = at(l.end); return num(a) && num(b) ? b - a : null; });
    return AUTO_LENGTHS.some(km => lengths.filter(x => num(x) && Math.abs(x - km) <= AUTO_NEAR * km).length >= AUTO_SHARE * full.length);
}

/**
 * @param {Array<{start: number, end: number, trigger?: string | null}>} laps
 * @param {Array<Record<string, any>>} [samples] for laps without a trigger: their lengths
 * @returns {Array<{start: number, end: number}>}
 */
function pressedLaps(laps = [], samples = []) {
    if(!laps.some(l => AUTO.has(String(l.trigger ?? '')))) return evenLaps(laps, samples) ? [] : laps;   // no automatic laps: all of them
    // with automatic laps in between: the stretches between the presses
    const out = [];
    let from = laps[0]?.start ?? 0;
    for(const l of laps) {
        if(l.trigger === 'manual') { out.push({start: from, end: l.end}); from = l.end; }
    }
    const last = laps.at(-1);
    if(out.length && last && last.end > from) out.push({start: from, end: last.end});
    return out.length >= 2 ? out : [];
}

function smooth(values, pauses) {
    const n = values.length, half = Math.floor(SMOOTH / 2);
    const out = new Array(n).fill(null);
    let sum = 0, count = 0;
    const ok = t => t >= 0 && t < n && !inPause(t, pauses) && num(values[t]) && values[t] > 0;
    for(let t = -half; t < n + half; t++) {
        const add = t + half, drop = t - half - 1;
        if(ok(add)) { sum += values[add]; count++; }
        if(ok(drop)) { sum -= values[drop]; count--; }
        if(t >= 0 && t < n && ok(t) && count > 0) out[t] = sum / count;
    }
    return out;
}

function percentile(xs, p) {
    const s = xs.filter(num).sort((a, b) => a - b);
    return s.length ? s[Math.min(s.length - 1, Math.floor(p * s.length))] : null;
}

/**
 * @param {Array<number | null>} gap grade-adjusted speed per sample
 * @param {{pauses?: Array<{start: number, end: number}>, hr?: Array<number | null>, speed?: Array<number | null>}} [opts]
 *   hr: heart rate per sample; speed: speed over the ground per sample
 */
function detectRunIntervals(gap = [], {pauses = [], hr = [], speed = []} = {}) {
    const sm = smooth(gap, pauses);
    const moving = sm.filter(v => num(v) && v > 0.5);
    if(moving.length < 120) return [];
    const line = percentile(moving, BASE_PCT) * FASTER;
    const efforts = [];
    let s = null;
    for(let t = 0; t <= sm.length; t++) {
        const on = t < sm.length && num(sm[t]) && sm[t] >= line;
        if(on && s === null) s = t;
        else if(!on && s !== null) { efforts.push({start: s, end: t}); s = null; }
    }
    const merged = [];
    for(const e of efforts) {
        const last = merged.at(-1);
        if(last && e.start - last.end <= MERGE_GAP && pausedIn(last.end, e.start, pauses) === 0) last.end = e.end;
        else merged.push({...e});
    }
    // long enough, and clearly faster than what's around it (not a fast stretch in a fast run)
    const around = (e, all) => {
        const xs = [];
        for(let t = Math.max(0, e.start - AROUND); t < e.start; t++) if(num(sm[t]) && !all.some(o => t >= o.start && t < o.end)) xs.push(sm[t]);
        for(let t = e.end; t < Math.min(sm.length, e.end + AROUND); t++) if(num(sm[t]) && !all.some(o => t >= o.start && t < o.end)) xs.push(sm[t]);
        return xs.length >= 20 ? xs.reduce((a, b) => a + b, 0) / xs.length : null;
    };
    const long = merged.filter(e => e.end - e.start >= MIN_WORK);
    let work = long.filter(e => {
        const v = meanSpeed(sm, e.start, e.end), base = around(e, long);
        const ground = speed.length ? meanSpeed(speed, e.start, e.end) : null;
        return num(v) && v >= MIN_REP_SPEED && (ground === null || ground >= MIN_REP_MOVING) && (base === null || v >= base * CONTRAST);
    });
    // a session: three or more reps in a row of about one length with about one
    // recovery between them (a trail's random surges aren't), or long blocks;
    // a "rep" taking most of the run is the run
    const keep = new Set();
    let group = [];
    // heart rate around one moment (5 s)
    const hrAt = (t, before = true) => {
        const xs = [];
        for(let k = before ? t - 5 : t; k < (before ? t : t + 5); k++) if(num(hr[k]) && hr[k] > 0) xs.push(hr[k]);
        return xs.length >= 3 ? xs.reduce((x, y) => x + y, 0) / xs.length : null;
    };
    // with heart rate: in a real set it rises during a rep or falls in the minute
    // after it (a trail's surges do neither); without, the pace has to do
    const effort = g => {
        const moves = g.map((w, i) => {
            const end = hrAt(w.end), start = hrAt(w.start, false);
            const after = hrAt(Math.min(g[i + 1]?.start ?? Infinity, w.end + HR_AFTER));
            const rise = num(end) && num(start) ? end - start : null, fall = num(end) && num(after) ? end - after : null;
            return rise === null && fall === null ? null : Math.max(rise ?? -Infinity, fall ?? -Infinity);
        }).filter(num);
        if(moves.length < g.length / 2) return true;
        return moves.reduce((a, b) => a + b, 0) / moves.length >= HR_RISE;
    };
    const close = () => { if(group.length >= MIN_REPS && effort(group)) group.forEach(w => keep.add(w)); group = []; };
    for(const w of work) {
        const first = group[0], prev = group.at(-1);
        const len = w.end - w.start;
        const alikeLen = first && Math.abs(len - (first.end - first.start)) <= LIKE * (first.end - first.start);
        const gap = prev ? w.start - prev.end : null;
        const firstGap = group.length >= 2 ? group[1].start - group[0].end : null;
        const shortRest = gap === null || gap <= Math.max(REST_MAX * len, REST_MAX_S);
        const alikeRest = shortRest && (firstGap === null || Math.abs(gap - firstGap) <= REST_LIKE * Math.max(firstGap, 30));
        if(first && alikeLen && alikeRest) group.push(w);
        else { close(); group = [w]; }
    }
    close();
    for(const w of work) if(w.end - w.start >= MIN_BLOCK) keep.add(w);
    work = work.filter(w => keep.has(w));
    if(!work.length) return [];
    const total = moving.length;
    if(work.length === 1 && work[0].end - work[0].start > 0.6 * total) return [];
    const out = [];
    work.forEach((w, i) => {
        out.push({start: w.start, end: w.end, kind: 'work', rep: i + 1});
        const next = work[i + 1];
        if(next && next.start - w.end >= MIN_REST) out.push({start: w.end, end: next.start, kind: 'rest'});
    });
    return out;
}

const meanSpeed = (gap, a, b) => {
    let sum = 0, n = 0;
    for(let t = a; t < b; t++) if(num(gap[t]) && gap[t] > 0) { sum += gap[t]; n++; }
    return n ? sum / n : null;
};

/**
 * Pressed laps on a run: work when faster than halfway between its slow laps
 * and its fastest, recovery otherwise; numbered reps. Laps all at one pace
 * (none 15 % faster than the slow ones) stay laps.
 */
function classifyLaps(intervals = [], gap = []) {
    const laps = intervals.filter(iv => iv.kind === 'lap' && num(iv.start) && num(iv.end));
    if(laps.length < 3) return intervals;
    const speeds = laps.map(l => meanSpeed(gap, l.start, l.end));
    const known = speeds.filter(num);
    if(known.length < 3) return intervals;
    const slow = percentile(known, 0.25), fast = Math.max(...known);
    if(!(fast >= slow * FASTER)) return intervals;
    // halfway between the slow laps and the fastest: a warm-up isn't a rep
    const line = (slow + fast) / 2;
    let rep = 0;
    return intervals.map(iv => {
        if(iv.kind !== 'lap') return iv;
        const v = speeds[laps.indexOf(iv)];
        const work = num(v) && v >= line;
        return {...iv, kind: work ? 'work' : 'rest', ...(work ? {rep: ++rep} : {})};
    });
}

const distanceAt = (samples, t) => {
    for(let k = Math.min(t, samples.length - 1); k >= 0; k--) if(num(samples[k]?.distance)) return samples[k].distance;
    return null;
};

const clock = s => { const t = Math.round(s), m = Math.floor(t / 60), x = t % 60; return `${m}:${String(x).padStart(2, '0')}`; };
const lengthLabel = m => (m < 1000 ? `${Math.round(m / 100) * 100} m` : `${(Math.round(m / 100) / 10).toFixed(1).replace(/\.0$/, '')} km`);

/**
 * Similar reps in a row, as sets: {count, label, distance, duration, speed,
 * rest, fade (%: how much slower the last rep than the first), reps}.
 */
function groupSets(intervals = [], samples = []) {
    const reps = intervals.filter(iv => iv.kind === 'work' && num(iv.start) && num(iv.end) && iv.end > iv.start).map(iv => {
        const d0 = distanceAt(samples, iv.start), d1 = distanceAt(samples, iv.end - 1);
        const distance = num(d0) && num(d1) && d1 > d0 ? d1 - d0 : null;
        const duration = iv.end - iv.start;
        return {iv, duration, distance, speed: distance ? distance / duration : null};
    });
    const sets = [];
    let cur = [];
    const close = () => { if(cur.length >= 2) sets.push(cur); cur = []; };
    for(const r of reps) {
        const ref = cur[0];
        const like = ref && (Math.abs(r.duration - ref.duration) <= SAME * ref.duration ||
            (r.distance && ref.distance && Math.abs(r.distance - ref.distance) <= SAME / 2 * ref.distance));
        if(ref && !like) close();
        cur.push(r);
    }
    close();
    return sets.map(set => {
        const ds = set.map(r => r.distance).filter(num);
        const meanD = ds.length === set.length ? ds.reduce((a, b) => a + b, 0) / ds.length : null;
        const meanT = set.reduce((a, r) => a + r.duration, 0) / set.length;
        // by distance when the reps match in distance better than in time (a track session), else by time
        const spread = xs => { const m = xs.reduce((a, b) => a + b, 0) / xs.length; return Math.sqrt(xs.reduce((a, x) => a + (x - m) ** 2, 0) / xs.length) / m; };
        const byDistance = meanD && (spread(ds) <= spread(set.map(r => r.duration)) || spread(ds) < 0.04);
        const rests = set.slice(1).map((r, i) => r.iv.start - set[i].iv.end).sort((a, b) => a - b);
        const rest = rests.length ? rests[Math.floor(rests.length / 2)] : null;
        const speeds = set.map(r => r.speed).filter(num);
        const speed = speeds.length ? speeds.reduce((a, b) => a + b, 0) / speeds.length : null;
        const first = set[0].speed, last = set.at(-1).speed;
        const fade = num(first) && num(last) && first > 0 ? Math.round((first - last) / first * 1000) / 10 : null;
        const label = byDistance ? lengthLabel(meanD) : clock(Math.round(meanT / 5) * 5);
        return {count: set.length, label, distance: meanD, duration: meanT, speed, rest, fade, from: set[0].iv.rep ?? null};
    });
}

export { pressedLaps, detectRunIntervals, classifyLaps, groupSets, AUTO };
