// @ts-check
//
// Auuki's own ride summaries together with rides from outside (Garmin,
// imported .fit files, intervals.icu), without counting a ride twice. An
// outside ride is left out when it is one of Auuki's own uploads
// (auukiRideId), or when it and a ride already kept overlap for at least
// 80 % of the shorter one's duration (the same ride recorded by a head unit
// that started earlier or stopped later). Auuki's own rides are kept first,
// then outside ones by source: Garmin, imported .fit, intervals.icu.
//

const OVERLAP = 0.8;
// a run's fields from its file (see connectors/garmin-files.js)
const RUN_FIELDS = ['gapSpeed', 'ngp', 'bestGap', 'bestPace', 'bestRunPower', 'runPowerDevice', 'bestEfforts', 'runDecoupling', 'movingSeconds', 'runVersion'];

function span(s) {
    const start = Number(s.start) || 0;
    return [start, start + Math.max(0, Number(s.duration) || 0) * 1000];
}

// sport families, so 'trailrun' (stored from intervals.icu before its names
// followed Garmin's) and Garmin's 'run' are one activity
function sportKey(s) {
    const k = String(s?.sport || 'cycling').toLowerCase();
    if(/ride$|cycling|biking/.test(k)) return 'cycling';
    if(/run(ning)?$/.test(k)) return 'run';
    if(/swim(ming)?$/.test(k)) return 'swim';
    return k;
}

function sameRide(a, b) {
    if(sportKey(a) !== sportKey(b)) return false;
    const [a0, a1] = span(a);
    const [b0, b1] = span(b);
    const shorter = Math.min(a1 - a0, b1 - b0);
    if(shorter <= 0) return false;
    return Math.min(a1, b1) - Math.max(a0, b0) >= OVERLAP * shorter;
}

// when one ride comes from several outside sources, the most complete wins
// (one recorded on the rider's phone before all of them); a copy whose
// numbers DAFT.fit read from its file before one with only a service's summary
const PRIORITY = {garmin: 0, fit: 1, intervals: 2};
const rank = (s) => (s.onPhone && !s.source ? -1 : (PRIORITY[s.source] ?? 3) + (hasFile(s) ? 0 : 10));
// whether DAFT.fit worked a copy's numbers out from its file: a ride recorded
// here (no source), an imported file, or a service's activity whose file is here
const hasFile = (s) => !s?.source || s.source === 'fit' || s.hasFit === true;
const bucket = (s) => Math.floor((Number(s.start) || 0) / 86400000);

function mergeRides(own = [], external = []) {
    const ids = new Set(own.map(s => s.id));
    // kept rides by day bucket: a duplicate starts within a day of the other
    const byDay = new Map();
    const keep = (s) => {
        const b = bucket(s);
        if(!byDay.has(b)) byDay.set(b, []);
        byDay.get(b).push(s);
    };
    const duplicateOf = (x) => {
        const b = bucket(x);
        for(const k of [b - 1, b, b + 1]) for(const s of byDay.get(k) ?? []) if(sameRide(s, x)) return s;
        return null;
    };
    // a kept copy with a file has all its numbers from that file; one without
    // takes what it lacks from the dropped copy (e.g. Garmin's list without
    // TSS/power curve, intervals.icu's with them), a load staying that
    // service's (loadFrom)
    const lend = (kept, x) => {
        if(!kept || !x) return;
        if(!Array.isArray(kept.mergedIds)) kept.mergedIds = [kept.id];
        if(x.id && !kept.mergedIds.includes(x.id)) kept.mergedIds.push(x.id);
        for(const extraId of x.mergedIds ?? []) {
            if(extraId && !kept.mergedIds.includes(extraId)) kept.mergedIds.push(extraId);
        }
        if(!hasFile(kept)) lendNumbers(kept, x);
        // a run's own fields from its file, when the kept copy has none (e.g. a run recorded here, Garmin's file dropped)
        if(!kept.bestGap && x.bestGap) {
            for(const k of RUN_FIELDS) if(kept[k] == null && x[k] != null) kept[k] = x[k];
        }
        const noteText = x.notes ?? x.note ?? null;
        if(!kept.notes && typeof noteText === 'string' && noteText.trim()) kept.notes = noteText.trim();
        if(!Number.isInteger(kept.rpe) && Number.isInteger(x.rpe)) kept.rpe = x.rpe;
        if(!Number.isInteger(kept.rating) && Number.isInteger(x.rating)) kept.rating = x.rating;
        if(!kept.workoutId && x.workoutId) kept.workoutId = x.workoutId;
        if(!kept.planEntryId && x.planEntryId) kept.planEntryId = x.planEntryId;
    };
    const lendNumbers = (kept, x) => {
        if(!Number.isFinite(kept.tss) && Number.isFinite(x.tss)) {
            kept.tss = x.tss;
            const from = x.loadFrom ?? (hasFile(x) ? null : x.source);
            if(from) kept.loadFrom = from;
            if(!Number.isFinite(kept.np) && Number.isFinite(x.np)) kept.np = x.np;
            if(!Number.isFinite(kept.if) && Number.isFinite(x.if)) kept.if = x.if;
        }
        if(!Number.isFinite(kept.kj) && Number.isFinite(x.kj)) kept.kj = x.kj;
        if(!Number.isFinite(kept.avgHr) && Number.isFinite(x.avgHr)) kept.avgHr = x.avgHr;
        if(!Number.isFinite(kept.maxHr) && Number.isFinite(x.maxHr)) kept.maxHr = x.maxHr;
        if((!kept.zoneSeconds || !kept.zoneSeconds.some(v => v > 0)) && x.zoneSeconds?.some(v => v > 0)) {
            kept.zoneSeconds = x.zoneSeconds;
        }
        if(x.best && typeof x.best === 'object') {
            const mergedBest = {...(kept.best ?? {})};
            let changed = false;
            for(const [k, v] of Object.entries(x.best)) {
                if(!Number.isFinite(mergedBest[k]) && Number.isFinite(v) && v > 0) { mergedBest[k] = v; changed = true; }
            }
            if(changed) kept.best = mergedBest;
        }
    };
    const mine = own.map(s => ({...s, telemetrySource: s.telemetrySource ?? 'local-fit'}));   // copies: the inputs stay as they are
    const byId = new Map(mine.map(s => [s.id, s]));
    mine.forEach(keep);
    const kept = [];
    for(const x of [...external].sort((a, b) => rank(a) - rank(b))) {
        if(x.auukiRideId && ids.has(x.auukiRideId)) { lend(byId.get(x.auukiRideId), x); continue; }
        const dup = duplicateOf(x);
        if(dup) { lend(dup, x); continue; }
        const defaultTelemetry = x.telemetrySource ?? (x.source === 'garmin' ? (x.hasFit ? 'garmin-fit' : 'garmin') : x.source === 'fit' ? 'imported-fit' : 'intervals-curve');
        const copy = {...x, telemetrySource: defaultTelemetry};
        keep(copy);
        kept.push(copy);
    }
    return [...mine, ...kept].sort((a, b) => (a.start ?? 0) - (b.start ?? 0));
}

// rides recorded in Auuki have no sport: they are cycling
function isCycling(summary) {
    return !summary?.sport || summary.sport === 'cycling';
}

// rides that count for form and progress: all but the ones the rider hid
function countable(summaries = []) {
    return summaries.filter(s => !s.hidden);
}

export { mergeRides, isCycling, sameRide, countable };
