//
// Training history: ride summaries and the plan, stored per rider in
// IndexedDB, filled in for old rides (backfill), and synced with the
// account server when the rider is signed in.
//
// Stores (in the rider's database, see src/db.js):
//   rideSummaries  one summary per ride; never trimmed, unlike the
//                  'activity' store that keeps only the last 7 .fit files
//   plan           PlanEntry {id, day, workout, rideId, updatedAt, deleted, dirty}
//   externalRides  ride summaries from intervals.icu, synced by the account
//                  server; summaries() merges them in without duplicates
//   hiddenRides    {id, hidden, dirty}: rides the rider hid (still listed in
//                  the day dialog, marked hidden: true; see countable())
//
// The account connection is injected with connect({api, linked}) so this
// module stays free of the app's start-up code.
//

import { xf } from '../functions.js';
import { idb } from '../storage/idb.js';
import { uuid } from '../storage/uuid.js';
import { rideSummary, SUMMARY_VERSION } from './summary.js';
import { fitToSamples, readRide } from './fit-records.js';
import { analyseRun, bestEfforts, isRunSport, EFFORT_DISTANCES } from '../analysis/run.js';
import { matchRide } from './plan.js';
import { isGoalEvent, normalizeGoalEvent, goalEventsFromPlan } from './season.js';
import { mergeRides } from './merge.js';
import { effectiveLoad, restingHrOn } from './load-sources.js';

const SUMMARIES = 'rideSummaries';
const PLAN = 'plan';
const EXTERNAL = 'externalRides';
const HIDDEN = 'hiddenRides';
const RATINGS = 'rideRatings';
const INTERVALS = 'rideIntervals';
const WELLNESS = 'wellness';

let remote = {
    api: null, linked: () => false,
    planSince: {get: () => 0, set: () => {}},
    externalSince: {get: () => 0, set: () => {}},
    wellnessSince: {get: () => 0, set: () => {}},
    parseWorkout: null, // .zwo text -> workout (models.workout.parse)
    toZwo: null,        // workout -> .zwo text, for intervals.icu
    thresholds: () => ({cycling: null, running: null}), // threshold heart rate per sport
};

function connect(options = {}) {
    remote = {...remote, ...options};
}

function changed() {
    xf.dispatch('training:changed', Date.now());
}

// --- ride summaries ---------------------------------------------------------

async function ownSummaries() {
    const all = (await idb.getAll(SUMMARIES)) ?? [];
    return all.sort((a, b) => (a.start ?? 0) - (b.start ?? 0));
}

// (a ride deleted on this device stays as {id, deleted, pendingDelete} until
// the server has it, so a sync doesn't bring it back meanwhile)
async function externalRides() {
    try { return ((await idb.getAll(EXTERNAL)) ?? []).filter(r => !r.deleted); } catch(e) { return []; }
}

// every workout: Auuki's own and the external ones, each counted once.
// Each carries its effective load (tss), where it came from (loadSource:
// power, hr, rpe or estimate) and the original (rawTss); hidden rides are
// marked hidden: true
async function summaries() {
    const hidden = await hiddenIds();
    const rated = await ratings();
    const days = await wellnessMap();
    let thresholds = {};
    try { thresholds = remote.thresholds?.() ?? {}; } catch(e) { thresholds = {}; }
    return mergeRides(await ownSummaries(), await externalRides()).map(s => {
        const load = effectiveLoad(s, {rating: rated.get(s.id) ?? null, thresholds, restingHr: restingHrOn(s.day, days)});
        const out = {...s, rawTss: Number.isFinite(s.tss) ? s.tss : null, ...load, rating: rated.get(s.id) ?? null};
        if(hidden.has(s.id)) out.hidden = true;
        return out;
    });
}

// --- health data (from Garmin, through the account server) --------------------

async function wellnessDays() {
    try { return ((await idb.getAll(WELLNESS)) ?? []).sort((a, b) => (a.day < b.day ? -1 : a.day > b.day ? 1 : 0)); } catch(e) { return []; }
}

// health days from the account server (changed since the cursor)
async function pullWellness() {
    if(!remote.linked() || !remote.api) return 0;
    const since = remote.wellnessSince.get() ?? 0;
    const res = await remote.api.get(`/me/wellness?since=${since}`);
    const days = (res?.days ?? []).filter(d => typeof d?.day === 'string');
    for(const d of days) await idb.put(WELLNESS, {...d, id: d.day});
    if(Number.isFinite(res?.now)) remote.wellnessSince.set(res.now);
    if(days.length > 0) changed();
    return days.length;
}

async function wellnessMap() {
    return new Map((await wellnessDays()).map(d => [d.day, d]));
}

// --- how hard a workout felt ---------------------------------------------------

async function ratingRecords() {
    try { return (await idb.getAll(RATINGS)) ?? []; } catch(e) { return []; }
}

async function ratings() {
    return new Map((await ratingRecords()).filter(r => Number.isInteger(r.rpe)).map(r => [r.id, r.rpe]));
}

// rpe 1–10, or null to take the rating away
async function rateRide(id, rpe) {
    const value = Number.isInteger(rpe) && rpe >= 1 && rpe <= 10 ? rpe : null;
    await idb.put(RATINGS, {id, rpe: value, dirty: true});
    changed();
    schedulePush();
}

// push this device's changes, then take the server's list
async function syncRatings() {
    for(const r of await ratingRecords()) {
        if(!r.dirty) continue;
        const path = `/me/ride-ratings/${encodeURIComponent(r.id)}`;
        if(r.rpe === null) await remote.api.delete(path);
        else await remote.api.put(path, {rpe: r.rpe});
        const now = await idb.get(RATINGS, r.id);
        if(now && now.rpe === r.rpe) {
            if(r.rpe === null) await idb.remove(RATINGS, r.id);
            else await idb.put(RATINGS, {...now, dirty: false});
        }
    }
    const res = await remote.api.get('/me/ride-ratings');
    if(!res?.ratings || typeof res.ratings !== 'object') return;
    const server = new Map(Object.entries(res.ratings));
    let any = false;
    for(const r of await ratingRecords()) {
        if(r.dirty) continue;
        if(!server.has(r.id)) { await idb.remove(RATINGS, r.id); any = true; }
    }
    for(const [id, rpe] of server) {
        const mine = await idb.get(RATINGS, id);
        if(mine?.dirty || mine?.rpe === rpe) continue;
        await idb.put(RATINGS, {id, rpe, dirty: false});
        any = true;
    }
    if(any) changed();
}

// --- the intervals a rider chose for a ride or run -------------------------------
// {mode: 'laps' | 'found' | 'km' | 'mile' | 'none' | 'mine', intervals?: [{start, end}]};
// none chosen: found automatically (analysis/intervals.js)

async function intervalRecords() {
    try { return (await idb.getAll(INTERVALS)) ?? []; } catch(e) { return []; }
}

async function rideIntervals(id) {
    try { return (await idb.get(INTERVALS, id))?.choice ?? null; } catch(e) { return null; }
}

// a choice, or null for automatic again
async function setRideIntervals(id, choice) {
    await idb.put(INTERVALS, {id, choice: choice ?? null, dirty: true});
    schedulePush();
}

async function syncRideIntervals() {
    for(const r of await intervalRecords()) {
        if(!r.dirty) continue;
        const path = `/me/ride-intervals/${encodeURIComponent(r.id)}`;
        if(r.choice === null) await remote.api.delete(path);
        else await remote.api.put(path, r.choice);
        const now = await idb.get(INTERVALS, r.id);
        if(now && JSON.stringify(now.choice) === JSON.stringify(r.choice)) {
            if(r.choice === null) await idb.remove(INTERVALS, r.id);
            else await idb.put(INTERVALS, {...now, dirty: false});
        }
    }
    const res = await remote.api.get('/me/ride-intervals');
    if(!res?.choices || typeof res.choices !== 'object') return;
    const server = new Map(Object.entries(res.choices));
    for(const r of await intervalRecords()) if(!r.dirty && !server.has(r.id)) await idb.remove(INTERVALS, r.id);
    for(const [id, choice] of server) {
        const mine = await idb.get(INTERVALS, id);
        if(mine?.dirty || JSON.stringify(mine?.choice) === JSON.stringify(choice)) continue;
        await idb.put(INTERVALS, {id, choice, dirty: false});
    }
}

// --- hidden rides ------------------------------------------------------------

async function hiddenRecords() {
    try { return (await idb.getAll(HIDDEN)) ?? []; } catch(e) { return []; }
}

async function hiddenIds() {
    return new Set((await hiddenRecords()).filter(r => r.hidden).map(r => r.id));
}

async function setHidden(id, hidden) {
    await idb.put(HIDDEN, {id, hidden, dirty: true});
    changed();
    schedulePush();
}

const hideRide = (id) => setHidden(id, true);
const showRide = (id) => setHidden(id, false);

// a ride from outside (intervals.icu, Garmin, an imported .fit): deleted on
// the account too, so other devices and anyone it's shared with lose it, and
// no sync brings it back
async function deleteRide(id) {
    if(!id) return;
    const outside = !!(await idb.get(EXTERNAL, id).catch(() => null)) || /^(icu|garmin|fit)-/.test(id);
    await Promise.all([
        idb.remove('activity', id).catch(() => {}),
        idb.remove(SUMMARIES, id).catch(() => {}),
        outside ? idb.put(EXTERNAL, {id, deleted: true, pendingDelete: true}).catch(() => {}) : idb.remove(EXTERNAL, id).catch(() => {}),
        idb.remove(HIDDEN, id).catch(() => {}),
        idb.remove(RATINGS, id).catch(() => {}),
    ]);
    if(outside) await pushDeletes().catch(() => {}); // else on the next sync
    else if(remote.linked() && remote.api) {
        try { await remote.api.delete(`/me/activities/${encodeURIComponent(id)}`); } catch(_) {}
    }
    changed();
}

// outside rides deleted here: to the account
async function pushDeletes() {
    if(!remote.linked() || !remote.api) return;
    let all = [];
    try { all = (await idb.getAll(EXTERNAL)) ?? []; } catch(e) { return; }
    for(const r of all) {
        if(!r.pendingDelete) continue;
        await remote.api.delete(`/me/external-rides/${encodeURIComponent(r.id)}`);
        await idb.remove(EXTERNAL, r.id);
    }
}

// push this device's changes, then take the server's list
async function syncHidden() {
    for(const r of await hiddenRecords()) {
        if(!r.dirty) continue;
        const path = `/me/hidden-rides/${encodeURIComponent(r.id)}`;
        if(r.hidden) await remote.api.put(path, {});
        else await remote.api.delete(path);
        const now = await idb.get(HIDDEN, r.id);
        if(now && now.hidden === r.hidden) await idb.put(HIDDEN, {...now, dirty: false});
    }
    const res = await remote.api.get('/me/hidden-rides');
    if(!Array.isArray(res?.ids)) return;
    const server = new Set(res.ids);
    let any = false;
    for(const r of await hiddenRecords()) {
        if(r.dirty) continue;
        if(!server.has(r.id)) { await idb.remove(HIDDEN, r.id); any = any || r.hidden; }
        server.delete(r.id);
    }
    for(const id of server) { await idb.put(HIDDEN, {id, hidden: true, dirty: false}); any = true; }
    if(any) changed();
}

// rides intervals.icu has, through the account server (changed since the cursor)
async function pullExternal() {
    if(!remote.linked() || !remote.api) return 0;
    await pushDeletes().catch(e => console.warn(':training :deletes', e));
    const since = remote.externalSince.get() ?? 0;
    const res = await remote.api.get(`/me/external-rides?since=${since}`);
    const rides = (res?.rides ?? []).filter(r => r?.id);
    for(const r of rides) {
        const mine = await idb.get(EXTERNAL, r.id).catch(() => null);
        if(mine?.pendingDelete) continue; // deleted here, not sent yet
        await idb.put(EXTERNAL, r);
    }
    // deleted on another device (or by this one earlier)
    const gone = (res?.deleted ?? []).filter(id => typeof id === 'string');
    for(const id of gone) await idb.remove(EXTERNAL, id).catch(() => {});
    if(gone.length) changed();
    if(Number.isFinite(res?.now)) remote.externalSince.set(res.now);
    if(rides.length > 0) changed();
    await pullWellness().catch(e => console.warn(':training :wellness', e));
    return rides.length;
}

// ask the account server to sync Garmin now (no-op when not connected)
async function requestGarminSync() {
    if(!remote.linked() || !remote.api) return false;
    try { await remote.api.post('/me/garmin/sync', {}); return true; } catch(e) { return false; }
}

// a ride imported from a .fit file: kept with the external rides and sent
// to the account (pendingUpload until the server has it)
async function saveImported(summary) {
    await idb.put(EXTERNAL, {...summary, pendingUpload: true});
    changed();
    await pushImported().catch(() => {}); // retried on the next sync
}

async function pushImported() {
    if(!remote.linked() || !remote.api) return;
    for(const r of await externalRides()) {
        if(!r.pendingUpload) continue;
        const {pendingUpload, ...summary} = r;
        await remote.api.put(`/me/external-rides/${encodeURIComponent(r.id)}`, {summary});
        await idb.put(EXTERNAL, summary);
    }
}

// ask the account server to sync intervals.icu now (no-op when not connected)
async function requestIntervalsSync() {
    if(!remote.linked() || !remote.api) return false;
    try { await remote.api.post('/me/intervals/sync', {}); return true; } catch(e) { return false; }
}

async function saveSummary(summary) {
    await idb.put(SUMMARIES, summary);
    changed();
}

async function toDataView(blob) {
    if(blob instanceof DataView) return blob;
    if(blob instanceof ArrayBuffer) return new DataView(blob);
    if(ArrayBuffer.isView(blob)) return new DataView(blob.buffer, blob.byteOffset, blob.byteLength);
    if(typeof blob?.arrayBuffer === 'function') return new DataView(await blob.arrayBuffer());
    return new Promise((resolve, reject) => {
        const reader = new FileReader();
        reader.onload = () => resolve(new DataView(reader.result));
        reader.onerror = () => reject(reader.error);
        reader.readAsArrayBuffer(blob);
    });
}

// the FTP a ride was ridden with: its .fit's, else what the app saved with it
// (stats.ftp), else the one given (an older summary's, or today's). Never
// today's FTP when the ride says otherwise: a changed FTP doesn't rewrite
// the rides before it.
function rideFtp(read, meta, fallback) {
    const pos = x => (Number.isFinite(x) && x > 0 ? x : null);
    return pos(read?.ftp) ?? pos(meta?.stats?.ftp) ?? fallback;
}

// meta: {id, name, timestamp (end, ms), duration (s), workoutId, stats?}
async function summaryFromFit(blob, meta, {ftp, weight}) {
    let read;
    try {
        read = fitToSamples(await toDataView(blob));
    } catch(e) {
        return null;
    }
    if(read.samples.length === 0) return null;
    const start = read.start ?? ((meta.timestamp ?? Date.now()) - read.samples.length * 1000);
    return rideSummary(read.samples, {
        id: meta.id, start, name: meta.name, workoutId: meta.workoutId ?? null,
        ftp: rideFtp(read, meta, ftp), weight, distance: read.distance,
    });
}

// what the ride's own record knows when its .fit can't be read
function durationOnly(meta, {ftp, weight}) {
    const duration = Number.isFinite(meta.duration) ? meta.duration : 0;
    const start = (meta.timestamp ?? Date.now()) - duration * 1000;
    const s = rideSummary(new Array(duration).fill({power: 0}), {
        id: meta.id, start, name: meta.name, workoutId: meta.workoutId ?? null, ftp, weight, distance: null,
    });
    return {...s, unreadable: true};
}

// summaries for rides that have none of the current version yet: first the
// .fit files on this device, then (signed in) rides only on the server
async function backfill({ftp, weight, onProgress = () => {}} = {}) {
    const have = new Map((await ownSummaries()).map(s => [s.id, s]));
    const isCurrent = id => have.get(id)?.version === SUMMARY_VERSION;
    const local = ((await idb.getAll('activity')) ?? []).filter(r => r?.id && !isCurrent(r.id));

    let serverRides = [];
    if(remote.linked() && remote.api) {
        try {
            serverRides = (await remote.api.get('/me/activities')).activities ?? [];
        } catch(e) {
            serverRides = [];
        }
    }
    // rides the server already has a summary for: take it
    for(const r of serverRides) {
        if(r.training?.version === SUMMARY_VERSION && !isCurrent(r.id)) {
            await idb.put(SUMMARIES, r.training);
            have.set(r.id, r.training);
        }
    }
    const localIds = new Set(local.map(r => r.id));
    const remoteOnly = serverRides.filter(r => !isCurrent(r.id) && !localIds.has(r.id));

    const total = local.length + remoteOnly.length;
    let done = 0, added = 0;
    const skipped = [];
    const progress = () => onProgress({done, total});
    // a ride whose .fit can't be read stays on the calendar with its duration
    const keep = async (s, unreadable) => {
        if(unreadable) skipped.push(s.id);
        await idb.put(SUMMARIES, s);
        have.set(s.id, s);
        added++;
    };

    // a ride with an older summary is read again with what that summary
    // knew (its FTP, weight, name and workout); when it can't be read, the
    // old summary stays (and is tried again next time)
    const known = (id, meta) => {
        const old = have.get(id);
        if(!old) return {meta, opts: {ftp, weight}};
        return {
            meta: {...meta, name: old.name ?? meta.name, workoutId: old.workoutId ?? meta.workoutId ?? null},
            opts: {ftp: old.ftp > 0 ? old.ftp : ftp, weight: old.weight > 0 ? old.weight : weight},
        };
    };
    const settle = async (id, meta, opts, s) => {
        if(s) await keep(s, false);
        else if(!have.has(id)) await keep(durationOnly(meta, opts), true);
    };

    for(const record of local) {
        const {meta, opts} = known(record.id, {...record.summary, id: record.id});
        const s = await summaryFromFit(record.blob, meta, opts);
        await settle(record.id, meta, opts, s);
        done++; progress();
    }
    for(const ride of remoteOnly) {
        const {meta, opts} = known(ride.id, {...ride, id: ride.id});
        let s = null;
        try {
            const res = await remote.api.raw(`/me/activities/${encodeURIComponent(ride.id)}/fit`);
            s = await summaryFromFit(await res.arrayBuffer(), meta, opts);
        } catch(e) {
            s = null;
        }
        await settle(ride.id, meta, opts, s);
        done++; progress();
    }
    // the server keeps summaries too, for the rider's other devices
    if(remote.linked() && remote.api) {
        for(const ride of serverRides) {
            const s = have.get(ride.id);
            if(s?.version === SUMMARY_VERSION && ride.training?.version !== SUMMARY_VERSION) {
                try { await remote.api.patch(`/me/activities/${encodeURIComponent(ride.id)}/summary`, {training: s}); } catch(e) {}
            }
        }
    }
    if(total === 0) progress();
    if(added > 0) changed();
    return {added, skipped};
}

// a ride just saved: summary from the live samples, then match it to the
// plan. meta.planEntryId: the planned workout the rider chose to ride
// ("Ride this workout"), linked and moved to the day it was ridden
async function recordRide(meta, samples) {
    const s = rideSummary(samples, meta);
    await idb.put(SUMMARIES, s);
    const chosen = meta.planEntryId ? await idb.get(PLAN, meta.planEntryId) : null;
    if(chosen && !chosen.deleted && !isGoalEvent(chosen) && !chosen.rideId) {
        await putEntry({...chosen, rideId: s.id, day: s.day});
    } else {
        const entries = await planEntries();
        const entryId = matchRide(s, entries);
        if(entryId) await linkRide(entryId, s.id);
    }
    changed();
    return s;
}

// "Ride this workout": announce the planned entry; the wiring loads its
// workout on the Ride page
async function rideWorkout(entryId) {
    const stored = await idb.get(PLAN, entryId);
    const e = stored && needsSteps(stored) ? readWorkout(stored) : stored;
    if(!e || e.deleted || !e.workout) return false;
    xf.dispatch('training:ride-entry', e);
    return true;
}

// --- plan --------------------------------------------------------------------

async function allPlanEntries() {
    return (await idb.getAll(PLAN)) ?? [];
}

// an intervals.icu entry whose steps weren't read yet (stored before the
// parser was there, or by an older app) is read from its .zwo now
const needsSteps = (e) => e.origin === 'intervals' && e.zwo && e.workout && !(e.workout.intervals?.length > 0);

// a run read once: its normalized graded pace (for rTSS), grade-adjusted
// speed, climbing and best times over 1, 5, 10 km and the half marathon
// 1: NGP, GAP speed, best efforts; 2: best GAP speeds over durations, more
// effort distances, pace:HR decoupling (the running progress cards);
// 3: running dynamics and moving speed (the running form card); 4: GAP from
// the steadied speed, uphill credit to 15 % (its bests were too fast)
const RUN_VERSION = 4;

async function enrichRunFromFit(existing, view, {notify = true} = {}) {
    if((existing.runAnalysed ?? 0) >= RUN_VERSION) return;
    const read = readRide(view);
    const run = read.samples.length ? analyseRun(read.samples, {pauses: read.pauses ?? []}) : null;
    const next = {
        ...existing, runAnalysed: RUN_VERSION,
        ...(run ? {
            ngp: Math.round(run.ngp * 1000) / 1000, gapSpeed: Math.round(run.gapSpeed * 1000) / 1000,
            movingSeconds: run.movingSeconds,
            elevationGain: Number.isFinite(existing.elevationGain) ? existing.elevationGain : run.gain,
            bestEfforts: bestEfforts(read.samples, EFFORT_DISTANCES),
            bestGap: run.bestGap,
            runDecoupling: run.decoupling,
            avgSpeed: Math.round(run.avgSpeed * 1000) / 1000,
            dynamics: run.dynamics,
        } : {}),
    };
    await idb.put(EXTERNAL, next);
    if(notify) changed();
}

// runs from the last `days` days whose file hasn't been read for the
// running progress cards yet: read now, one at a time, through the account
// server (which fetches them from Garmin or intervals.icu). Never throws.
async function backfillRuns({today = new Date().toISOString().slice(0, 10), days = 365, onProgress = () => {}} = {}) {
    if(!remote.linked() || !remote.api) return {read: 0, failed: 0};
    const from = new Date(Date.parse(today) - days * 86400000).toISOString().slice(0, 10);
    const todo = (await externalRides()).filter(r => /^(garmin|icu)-/.test(r.id) && isRunSport(r.sport) &&
        (r.runAnalysed ?? 0) < RUN_VERSION && !r.runUnreadable && String(r.day ?? '') >= from);
    let done = 0, read = 0, failed = 0;
    onProgress({done, total: todo.length});
    for(const r of todo) {
        try {
            const res = await remote.api.raw(`/me/rides/${encodeURIComponent(r.id)}/file`);
            const view = new DataView(await res.arrayBuffer());
            const existing = await idb.get(EXTERNAL, r.id);
            if(existing && !existing.deleted) await enrichRunFromFit(existing, view, {notify: false});
            read++;
        } catch(e) {
            failed++;
            // a file the server refuses (gone at the source) isn't asked for again
            if(e?.status === 404) {
                try { const existing = await idb.get(EXTERNAL, r.id); if(existing) await idb.put(EXTERNAL, {...existing, runUnreadable: true}); } catch(_) {}
            }
        }
        done++;
        onProgress({done, total: todo.length});
    }
    if(read > 0) changed();
    return {read, failed};
}

async function enrichExternalFromFit(id, view) {
    if(!/^(garmin|icu)-/.test(id)) return;
    try {
        const existing = await idb.get(EXTERNAL, id);
        if(!existing || existing.deleted) return;
        if(isRunSport(existing.sport)) { await enrichRunFromFit(existing, view); return; }
        if((existing.sport ?? 'cycling') !== 'cycling') return;
        if(existing.durability !== null && existing.durability !== undefined && existing.decoupling !== null && existing.decoupling !== undefined) return;
        const read = fitToSamples(view);
        if(!read.samples.length) return;
        const s = rideSummary(read.samples, {
            id, start: existing.start ?? read.start ?? Date.now(), name: existing.name,
            ftp: rideFtp(read, null, existing.ftp > 0 ? existing.ftp : 250),
            weight: existing.weight > 0 ? existing.weight : 75,
            distance: existing.distance ?? read.distance,
        });
        const next = {
            ...existing,
            decoupling: s.decoupling ?? existing.decoupling ?? null,
            durability: s.durability ?? existing.durability ?? null,
        };
        if(next.decoupling !== existing.decoupling || JSON.stringify(next.durability) !== JSON.stringify(existing.durability)) {
            await idb.put(EXTERNAL, next);
            changed();
        }
    } catch(e) { /* leave summary as is */ }
}

// a ride's .fit for the ride page: this device's copy (own rides), else the
// account server (which fetches Garmin and intervals.icu rides). Never
// throws: {view} or {reason, message}
async function rideFile(id) {
    try {
        const local = await idb.get('activity', id);
        if(local?.blob) return {view: await toDataView(local.blob)};
    } catch(e) { /* not on this device */ }
    if(!remote.linked() || !remote.api) return {reason: 'not-on-device', message: 'This ride\'s file is not on this device.'};
    try {
        const res = await remote.api.raw(`/me/rides/${encodeURIComponent(id)}/file`);
        const view = new DataView(await res.arrayBuffer());
        await enrichExternalFromFit(id, view);
        return {view};
    } catch(e) {
        return {reason: e.reason ?? (e.status === 0 ? 'offline' : 'refused'), message: e.message};
    }
}

async function planEntries() {
    return (await allPlanEntries())
        .filter(e => !e.deleted)
        .map(e => (needsSteps(e) ? readWorkout(e) : e))
        .sort((a, b) => (a.day < b.day ? -1 : a.day > b.day ? 1 : (a.updatedAt ?? 0) - (b.updatedAt ?? 0)));
}

async function putEntry(entry) {
    const e = {...entry, updatedAt: Math.max(Date.now(), (entry.updatedAt ?? 0) + 1), dirty: true};
    await idb.put(PLAN, e);
    changed();
    schedulePush();
    return e;
}

// the .zwo goes to intervals.icu with the entry; a workout that can't be
// written as .zwo (e.g. some .erg files) is planned without one
function zwoOf(workout) {
    if(!remote.toZwo || !workout) return null;
    try { return remote.toZwo(workout) || null; } catch(e) { return null; }
}

async function addPlanEntry(day, workout) {
    return putEntry({id: uuid(), day, workout: structuredCloneSafe(workout), rideId: null, deleted: false,
                     origin: 'auuki', zwo: zwoOf(workout), name: workout?.meta?.name ?? null});
}

async function goalEvents() {
    return goalEventsFromPlan(await planEntries());
}

async function addGoalEvent(day, event) {
    if(typeof day !== 'string' || !/^\d{4}-\d{2}-\d{2}$/.test(day)) {
        throw new Error('Goal event requires a YYYY-MM-DD day.');
    }
    const norm = normalizeGoalEvent(event);
    return putEntry({
        id: uuid(), day, kind: 'event', event: norm, workout: null, zwo: null,
        rideId: null, deleted: false, origin: 'auuki', name: norm.name,
    });
}

async function updateGoalEvent(id, patch = {}) {
    const e = await idb.get(PLAN, id);
    if(!e || e.deleted) return null;
    const nextDay = typeof patch.day === 'string' && /^\d{4}-\d{2}-\d{2}$/.test(patch.day) ? patch.day : e.day;
    const norm = normalizeGoalEvent({...e.event, ...patch});
    return putEntry({...e, day: nextDay, kind: 'event', event: norm, workout: null, zwo: null, name: norm.name});
}

async function removeGoalEvent(id) {
    return removePlanEntry(id);
}

// an entry planned on intervals.icu: its workout comes from the .zwo
function readWorkout(entry) {
    if(entry.origin !== 'intervals' || !entry.zwo || !remote.parseWorkout) return entry;
    const name = entry.workout?.meta?.name ?? entry.name ?? 'Workout';
    try {
        const w = remote.parseWorkout(entry.zwo);
        if(!w || !(w.intervals?.length > 0)) throw new Error('no steps');
        w.id = entry.workout?.id ?? `icu-${entry.id}`;
        w.meta = {...w.meta, name};
        return {...entry, workout: w, name};
    } catch(e) {
        return {...entry, workout: null, name};
    }
}

async function movePlanEntry(id, day) {
    const e = await idb.get(PLAN, id);
    if(e) await putEntry({...e, day});
}

// readiness: another workout for a planned day (easier, a recovery spin);
// the original is kept once, so it can come back (and syncs back to
// intervals.icu through its .zwo)
async function replacePlanWorkout(id, workout) {
    const e = await idb.get(PLAN, id);
    if(!e) return null;
    const original = e.original ?? {workout: e.workout, zwo: e.zwo ?? null, name: e.name ?? null};
    return putEntry({...e, workout: structuredCloneSafe(workout), zwo: zwoOf(workout), name: workout?.meta?.name ?? null, original});
}

async function restorePlanWorkout(id) {
    const e = await idb.get(PLAN, id);
    if(!e?.original) return e ?? null;
    const {original, ...rest} = e;
    return putEntry({...rest, workout: original.workout, zwo: original.zwo, name: original.name, original: null});
}

async function removePlanEntry(id) {
    const e = await idb.get(PLAN, id);
    if(e) await putEntry({...e, deleted: true});
}

async function linkRide(entryId, rideId) {
    const e = await idb.get(PLAN, entryId);
    if(e) await putEntry({...e, rideId});
}

function structuredCloneSafe(x) {
    return JSON.parse(JSON.stringify(x ?? null));
}

// --- plan sync with the account server ----------------------------------------

let pushTimer = null;

function schedulePush() {
    if(!remote.linked() || !remote.api) return;
    clearTimeout(pushTimer);
    pushTimer = setTimeout(() => { syncPlan().catch(() => {}); }, 1000);
}

function storable(entry) {
    const {id, dirty, updatedAt, deleted, ...data} = entry;
    return data;
}

let syncing = null;

// one sync at a time (the debounced push and the account sync both call it)
function syncPlan() {
    syncing = (syncing ?? Promise.resolve()).then(syncPlanOnce, syncPlanOnce);
    return syncing;
}

async function syncPlanOnce() {
    if(!remote.linked() || !remote.api) return;
    const since = remote.planSince.get() ?? 0;
    const pulled = await remote.api.get(`/me/plan?since=${since}`);
    const local = new Map((await allPlanEntries()).map(e => [e.id, e]));
    let any = false;

    for(const r of pulled.entries ?? []) {
        const mine = local.get(r.id);
        if(mine?.dirty && (mine.updatedAt ?? 0) >= r.updatedAt) continue; // our change is newer
        const entry = r.deleted ?
              {...(mine ?? {id: r.id, day: '', workout: null, rideId: null}), deleted: true, updatedAt: r.updatedAt, dirty: false} :
              readWorkout({...r.data, id: r.id, deleted: false, updatedAt: r.updatedAt, dirty: false});
        await idb.put(PLAN, entry);
        local.set(r.id, entry);
        any = true;
    }
    for(const e of local.values()) {
        if(!e.dirty) continue;
        if(e.deleted) await remote.api.delete(`/me/plan/${encodeURIComponent(e.id)}`);
        else await remote.api.put(`/me/plan/${encodeURIComponent(e.id)}`, {data: storable(e)});
        // changed again while it was being sent: keep it dirty for the next push
        const now = await idb.get(PLAN, e.id);
        if(now && now.updatedAt === e.updatedAt) await idb.put(PLAN, {...now, dirty: false});
    }
    if(Number.isFinite(pulled.now)) remote.planSince.set(pulled.now);
    if(any) changed();
    // hidden rides ride along with the plan; an older server without them is fine
    await syncHidden().catch(e => console.warn(':training :hidden', e));
    await pushImported().catch(e => console.warn(':training :imported', e));
    await syncRatings().catch(e => console.warn(':training :ratings', e));
    await syncRideIntervals().catch(e => console.warn(':training :intervals', e));
}

async function summaryFor(id) {
    return idb.get(SUMMARIES, id);
}

const history = Object.freeze({
    connect,
    summaries,
    hideRide,
    showRide,
    deleteRide,
    hiddenIds,
    rateRide,
    ratings,
    rideIntervals,
    setRideIntervals,
    syncRideIntervals,
    rideWorkout,
    replacePlanWorkout,
    restorePlanWorkout,
    wellnessDays,
    pullWellness,
    requestGarminSync,
    pullExternal,
    requestIntervalsSync,
    saveImported,
    saveSummary,
    summaryFor,
    backfill,
    backfillRuns,
    recordRide,
    planEntries,
    goalEvents,
    rideFile,
    addPlanEntry,
    addGoalEvent,
    updateGoalEvent,
    removeGoalEvent,
    movePlanEntry,
    removePlanEntry,
    linkRide,
    syncPlan,
});

export { history, toDataView };
