//
// Training history: ride summaries and the plan, stored per rider in
// IndexedDB and filled in for old rides (backfill). This device is the only
// source of truth: nothing here talks to a server.
//
// Stores (in the rider's database, see src/db.js):
//   rideSummaries  one summary per ride; never trimmed, unlike the .fit
//                  files in 'activity' (recorded here, and Garmin's: ride-files.js)
//   plan           PlanEntry {id, day, workout, rideId, updatedAt, deleted, dirty}
//   externalRides  ride summaries from outside: imported .fit files (and those
//                  an earlier version brought in from intervals.icu or Garmin);
//                  summaries() merges them in without duplicates
//   hiddenRides    {id, hidden, dirty}: rides the rider hid (still listed in
//                  the day dialog, marked hidden: true; see countable())
//
// The app's own helpers are injected with connect({thresholds, parseWorkout,
// toZwo, phone}) so this module stays free of the app's start-up code.
//
// On a computer paired with the rider's phone (`phone`, daft-backend/
// phone-layer.js) there are two more layers: the phone's copy and the changes
// it hasn't confirmed. They are read along with this computer's own stores and
// never written into them. New plan entries then belong to the phone; those
// this computer had before stay here.
//

import { xf } from '../functions.js';
import { idb } from '../storage/idb.js';
import { uuid } from '../storage/uuid.js';
import { riders } from '../riders.js';
import { upsertWellnessDay, getWellnessDays, wellnessRecordId } from '../connectors/wellness-store.js';
import { healthOver, withHealth } from '../daft-backend/phone-records.js';
import { rideSummary, SUMMARY_VERSION } from './summary.js';
import { fitToSamples } from './fit-records.js';
import { cropFit } from './crop-ride.js';
import { matchRide } from './plan.js';
import { isGoalEvent, normalizeGoalEvent, goalEventsFromPlan } from './season.js';
import { mergeRides } from './merge.js';
import { isRecordedHere } from './ride-files.js';
import { effectiveLoad, restingHrOn } from './load-sources.js';
import { shoeTotals, withDefault, retired, newShoe, closed } from './shoes.js';
import { bikeTotals, withDefaultBike, retiredBike, newBike } from './bikes.js';
import { AI_NOTES_MAX } from './ai-notes.js';
import { today as todayDay, localDay } from './dates.js';

const SUMMARIES = 'rideSummaries';
const PLAN = 'plan';
const EXTERNAL = 'externalRides';
const HIDDEN = 'hiddenRides';
const RATINGS = 'rideRatings';
const INTERVALS = 'rideIntervals';
const WELLNESS = 'wellness';
const IGNORED_EXTERNAL = 'ignoredExternalIds';
const SHOES = 'shoes';
const BIKES = 'bikes';

/** @type {Set<string>} fallback when a test opens idb without IGNORED_EXTERNAL */
const memoryIgnoredExternal = new Set();

let remote = {
    parseWorkout: null, // .zwo text -> workout (models.workout.parse)
    toZwo: null,        // workout -> .zwo text, for intervals.icu
    thresholds: () => ({cycling: null, running: null}), // threshold heart rate per sport
    thresholdsOn: null, // day -> the rider's thresholds then {ftp, cycling, running, runningPace} (threshold-history.js)
    phone: null,        // the rider's phone, on a computer paired with it
};

const phone = () => (remote.phone?.active() ? remote.phone : null);

function connect(options = {}) {
    remote = {...remote, ...options};
    readVersion += 1;
}

// --- reads shared between callers ---------------------------------------------
// One change (training:changed) has many screens and services read the rides
// and health days at once: they share one read while nothing was written
// (idb.writes()) and no change was announced. Not on a computer paired with
// the phone (its layers change by themselves), and only briefly: another
// window may write the same database.

// longer in the app on a phone (one window); read again when it comes back to
// the front or another page of the app (the background worker) says so
const native = () => Boolean(/** @type {any} */ (globalThis).Capacitor?.isNativePlatform?.());
const SHARED_MS = native() ? 30_000 : 2000;
let readVersion = 0;
for(const topic of ['training:changed', 'training:threshold-history', 'training:thresholds', 'db:ftp', 'db:weight']) {
    xf.sub(topic, () => { readVersion += 1; });
}
globalThis.document?.addEventListener?.('visibilitychange', () => { if(document.visibilityState === 'visible') readVersion += 1; });
globalThis.addEventListener?.('storage', () => { readVersion += 1; });

/** What the stored rides are now: changes with every write and announced change; null when not known (paired with the phone). */
function changeKey() {
    if(typeof idb.writes !== 'function' || phone()) return null;
    return `${readVersion}:${idb.writes()}:${riders.current?.()?.id ?? ''}`;
}

/** @template T @param {() => Promise<T>} read @returns {() => Promise<T>} */
function shared(read) {
    /** @type {{key: string, at: number, promise: Promise<T>} | null} */
    let entry = null;
    const key = changeKey;
    return () => {
        const k = key(), now = Date.now();
        if(k === null) return read();
        if(entry && entry.key === k && now - entry.at < SHARED_MS) return entry.promise;
        const e = {key: k, at: now, promise: read()};
        entry = e;
        // kept only when nothing changed while it was read
        e.promise.then(() => { if(entry === e && key() !== k) entry = null; }, () => { if(entry === e) entry = null; });
        return e.promise;
    };
}

// each caller its own objects, with their own lists of ids, zones and notes
// and best powers: they may be changed (what else they hold is only read)
const NESTED = ['mergedIds', 'zoneSeconds', 'aiNotes'];
function copyOf(x) {
    const out = {...x};
    for(const k of NESTED) if(Array.isArray(out[k])) out[k] = out[k].slice();
    if(out.best && typeof out.best === 'object') out.best = {...out.best};
    return out;
}
const copies = (list) => list.map(copyOf);

function changed() {
    xf.dispatch('training:changed', Date.now());
}

// the rider's thresholds on a day (today's when there is no history)
function thresholdsOn(day) {
    let th = null;
    try { th = remote.thresholdsOn?.(day) ?? null; } catch { th = null; }
    if(th) return th;
    try { return remote.thresholds?.() ?? {}; } catch { return {}; }
}

// --- ride summaries ---------------------------------------------------------

async function ownSummaries() {
    const all = (await idb.getAll(SUMMARIES)) ?? [];
    return all.sort((a, b) => (a.start ?? 0) - (b.start ?? 0));
}

async function ignoredExternalIds() {
    const out = new Set(memoryIgnoredExternal);
    try {
        const rows = (await idb.getAll(IGNORED_EXTERNAL)) ?? [];
        for(const r of rows) {
            if(r?.id) out.add(String(r.id));
            if(r?.externalId) out.add(String(r.externalId));
        }
    } catch(e) {}
    return out;
}

async function externalRides() {
    try {
        const ignored = await ignoredExternalIds();
        return ((await idb.getAll(EXTERNAL)) ?? []).filter(r => !r.deleted && !ignored.has(String(r.id)));
    } catch(e) { return []; }
}

// this device's rides and the phone's, each once
const sharedMergedRides = shared(readMergedRides);
async function mergedRides() {
    return copies(await sharedMergedRides());
}

async function readMergedRides() {
    const own = await ownSummaries();
    const external = await externalRides();
    const p = phone();
    if(!p) return mergeRides(own, external);
    const ids = new Set(own.map(s => s.id));
    const there = (await p.rides()).filter(r => !ids.has(r.id));
    for(const r of there) ids.add(r.id);
    return mergeRides(own, [...there, ...external.filter(r => !ids.has(r.id))]);
}

// every workout: DAFT.fit's own and the external ones, each counted once.
// Each carries its effective load (tss), where it came from (loadSource:
// power, garmin, intervals, pace, hr, rpe or estimate; heart rate and pace
// against the rider's thresholds of that day) and the original (rawTss); hidden rides are
// marked hidden: true. Ratings and notes on deduplicated secondary IDs
// carry over to the winning ride summary.
const sharedSummaries = shared(readSummaries);
async function summaries() {
    return copies(await sharedSummaries());
}

async function readSummaries() {
    const hidden = await hiddenIds();
    const rated = await ratings();
    const noteMap = await notesByRide();
    const aiNoted = await aiNotesByRide();
    const days = await wellnessMap();
    let thresholds = {};
    try { thresholds = remote.thresholds?.() ?? {}; } catch(e) { thresholds = {}; }
    const byDay = new Map();
    const thresholdsFor = day => {
        if(!remote.thresholdsOn || !day) return thresholds;
        if(!byDay.has(day)) byDay.set(day, thresholdsOn(day));
        return byDay.get(day);
    };
    return (await sharedMergedRides()).map(s => {
        const candidateIds = [s.id, ...(Array.isArray(s.mergedIds) ? s.mergedIds : [])];
        let rpeVal = null;
        for(const cid of candidateIds) {
            if(rated.has(cid)) { rpeVal = rated.get(cid); break; }
        }
        if(rpeVal === null && Number.isInteger(s.rating)) rpeVal = s.rating;
        if(rpeVal === null && Number.isInteger(s.rpe)) rpeVal = s.rpe;

        let resolvedNotes = s.notes || null;
        for(const cid of candidateIds) {
            if(noteMap.has(cid)) { resolvedNotes = noteMap.get(cid); break; }
        }

        const isAnyHidden = candidateIds.some(cid => hidden.has(cid));
        const load = effectiveLoad(s, {rating: rpeVal, thresholds: thresholdsFor(s.day), restingHr: restingHrOn(s.day, days)});
        const out = {...s, rawTss: Number.isFinite(s.tss) ? s.tss : null, ...load, rating: rpeVal, notes: resolvedNotes};
        if(isAnyHidden) out.hidden = true;
        const aiNotes = [...new Set(candidateIds)].flatMap(cid => aiNoted.get(cid) ?? []).sort((a, b) => a.at - b.at);
        if(aiNotes.length) out.aiNotes = aiNotes;
        return out;
    });
}

// Local rides eligible for phone -> desktop replica sync (excludes external
// Garmin / intervals.icu connector pulls so deleting external rides locally
// never pollutes daftfit-replica sync tombstones). Throws when a store can't
// be read: a ride missing here counts as deleted on the computer.
async function replicaSyncRides() {
    const own = await idb.read(SUMMARIES);
    const ignored = await ignoredExternalIds();
    const importedFits = (await idb.read(EXTERNAL)).filter(r => r.source === 'fit' && !r.deleted && !ignored.has(String(r.id)));
    return mergeRides(own, importedFits);
}

// --- health data (keyed per rider & date; manual > Garmin > intervals.icu) ---

const sharedWellness = shared(() => readWellnessDays());
async function wellnessDays(riderId = undefined) {
    return riderId === undefined ? copies(await sharedWellness()) : readWellnessDays(riderId);
}

async function readWellnessDays(riderId = undefined) {
    try {
        const current = riders.current?.()?.id ?? 'default';
        const r = riderId ?? current;
        const own = await getWellnessDays({rider: r, idb});
        const p = phone();
        if(!p || r !== current) return own;
        // value by value the best source; of the same source, the phone's
        const byDay = new Map(own.map(d => [d.day, d]));
        for(const [day, there] of await p.wellness()) {
            const mine = byDay.get(day);
            const values = withHealth(there, healthOver(there, mine));
            byDay.set(day, {...(mine ?? {id: wellnessRecordId(r, day), rider: r, day}), ...values,
                ...(values.restingHr != null ? {restingHR: values.restingHr} : {}), ...(values.sleepSeconds != null ? {sleep: values.sleepSeconds} : {})});
        }
        return [...byDay.values()].sort((a, b) => (a.day < b.day ? -1 : a.day > b.day ? 1 : 0));
    } catch(e) { return []; }
}

async function upsertWellness(day, metrics, {source = 'manual', rider = undefined} = {}) {
    const r = rider ?? riders.current?.()?.id ?? 'default';
    const saved = await upsertWellnessDay({
        rider: r,
        day,
        source: /** @type {'manual' | 'garmin' | 'intervals'} */ (source),
        metrics,
        idb,
    });
    changed();
    return saved;
}

async function wellnessMap() {
    return new Map((await sharedWellness()).map(d => [d.day, d]));   // only read
}

// --- how hard a workout felt ---------------------------------------------------

async function ratingRecords() {
    let own = [];
    try { own = (await idb.getAll(RATINGS)) ?? []; } catch(e) {}
    const p = phone();
    if(!p) return own;
    const there = await p.ratings();
    return [...own.filter(r => !there.has(r.id)), ...there.values()];
}

// a ride on the phone has its rating there; one recorded here keeps it here too
// (its notes go to the phone for any ride: the phone gets Garmin rides by itself)
async function putRating(id, patch) {
    const p = phone();
    const own = await Promise.resolve(idb.get(RATINGS, id)).catch(() => null);
    const isNote = 'notes' in patch || 'aiNotes' in patch;
    const there = p ? await p.hasRide(id) || (await p.ratings()).has(id) || (isNote && !!p.sharesNotes?.()) : false;
    const existing = there ? (await ratingRecords()).find(r => r.id === id) : own;
    // what the phone's app doesn't know yet stays here, and it gets the rating without
    const unknown = there ? [['shoeId', p.sharesShoes], ['bikeId', p.sharesBikes], ['aiNotes', p.sharesNotes]].filter(([, knows]) => !knows?.()).map(([k]) => k) : [];
    const kept = Object.fromEntries(unknown.filter(k => own?.[k] != null).map(k => [k, own[k]]));
    const record = {rpe: null, ...(existing ?? {}), ...kept, id, ...patch, dirty: true};
    if(there) {
        const sent = Object.fromEntries(Object.entries(record).filter(([k]) => !unknown.includes(k)));
        await p.change([{collection: 'ratings', id, record: sent}]);
    }
    if(!there || own || await idb.get(SUMMARIES, id) || await idb.get(EXTERNAL, id)) await idb.put(RATINGS, record);
    changed();
}

async function ratings() {
    return new Map((await ratingRecords()).filter(r => Number.isInteger(r.rpe)).map(r => [r.id, r.rpe]));
}

async function notesByRide() {
    return new Map(
        (await ratingRecords())
            .filter(r => typeof r.notes === 'string' && r.notes.trim() !== '')
            .map(r => [r.id, r.notes.trim()]),
    );
}

// rpe 1–10, or null to take the rating away (preserving any user notes on the record)
async function rateRide(id, rpe) {
    await putRating(id, {rpe: Number.isInteger(rpe) && rpe >= 1 && rpe <= 10 ? rpe : null});
}

async function setRideNotes(id, notes) {
    if(!id) return;
    const text = typeof notes === 'string' && notes.trim() ? notes.trim() : null;
    await putRating(id, {notes: text});
    if(text) return;
    // taken away: not back from another copy of the ride, or from its description on intervals.icu
    const ids = await copiesOf(id);
    const noted = await notesByRide();
    for(const other of ids) if(other !== id && noted.has(other)) await putRating(other, {notes: null});
    for(const other of ids) {
        const ext = await Promise.resolve(idb.get(EXTERNAL, other)).catch(() => null);
        if(ext?.notes) await idb.put(EXTERNAL, {...ext, notes: ''});
    }
    changed();
}

async function copiesOf(id) {
    const s = (await sharedMergedRides()).find(r => r.id === id || r.mergedIds?.includes?.(id)); // only read: no copy
    return [...new Set([id, s?.id, ...(s?.mergedIds ?? [])].filter(Boolean))];
}

// --- what an AI app wrote on a ride (add_ride_note) ------------------------------
// {id, at, text} in aiNotes of the ride's rating record, apart from the rider's
// own notes. Next to a phone that doesn't know them, they stay on this computer.

async function aiNotesByRide() {
    let own = [];
    try { own = (await idb.getAll(RATINGS)) ?? []; } catch(e) {}
    const p = phone();
    const there = p?.sharesNotes?.() ? await p.ratings() : new Map();
    return new Map([...own.filter(r => !there.has(r.id)), ...there.values()]
        .filter(r => Array.isArray(r.aiNotes) && r.aiNotes.length).map(r => [r.id, r.aiNotes]));
}

async function putAiNotes(id, list) {
    const aiNotes = list.length ? list : null;
    const p = phone();
    if(p && !p.sharesNotes?.()) {
        const own = await Promise.resolve(idb.get(RATINGS, id)).catch(() => null);
        await idb.put(RATINGS, {rpe: null, ...(own ?? {}), id, aiNotes});
        changed();
        return;
    }
    await putRating(id, {aiNotes});
}

/** @param {string} id @param {string} text @returns {Promise<{id: string, at: number, text: string} | null>} null: the ride has as many as it can hold */
async function addAiNote(id, text) {
    const noted = await aiNotesByRide();
    const all = (await copiesOf(id)).flatMap(i => noted.get(i) ?? []);
    const same = all.find(n => n.text === text);
    if(same) return same;
    if(all.length >= AI_NOTES_MAX) return null;
    const note = {id: globalThis.crypto.randomUUID(), at: Date.now(), text};
    await putAiNotes(id, [...(noted.get(id) ?? []), note]);
    return note;
}

/** @param {string} id the ride @param {string} noteId */
async function removeAiNote(id, noteId) {
    const noted = await aiNotesByRide();
    for(const i of await copiesOf(id)) {
        const list = noted.get(i) ?? [];
        if(list.some(n => n.id === noteId)) await putAiNotes(i, list.filter(n => n.id !== noteId));
    }
}

// --- running shoes (training/shoes.js) ---------------------------------------------
// On a computer paired with a phone that knows shoes, the phone's shoes are
// the shoes: changes made here go to it (and show at once). Otherwise this
// device's own 'shoes' store.

const phoneShoes = () => { const p = phone(); return p?.sharesShoes?.() ? p : null; };

async function shoes() {
    let own = [];
    try { own = (await idb.getAll(SHOES)) ?? []; } catch(e) {}
    const p = phoneShoes();
    if(!p) return own;
    const there = await p.shoes();
    const ids = new Set(there.map(s => s.id));
    return [...there, ...own.filter(s => !ids.has(s.id))];
}

/** @param {Array<Record<string, any>>} list shoes to store as they are */
async function putShoes(list) {
    if(!list.length) return;
    const at = Date.now();
    const p = phoneShoes();
    if(p) await p.change(list.map(s => ({collection: 'shoes', id: s.id, record: s})));
    else for(const s of list) await idb.put(SHOES, {...s, updatedAt: at});
    changed();
}

/** @param {{name: string, brand?: string, startMeters?: number, retireMeters?: number, isDefault?: boolean, olderRuns?: boolean}} o */
async function addShoe(o) {
    const today = todayDay();
    const shoe = newShoe({...o, id: uuid(), isDefault: false, today});
    const all = [...(await shoes()), shoe];
    const defaults = o.isDefault ? withDefault(all, shoe.id, today) : [];
    if(o.isDefault && o.olderRuns) {
        // the new default also counts for the older runs no default covered
        const i = defaults.findIndex(s => s.id === shoe.id);
        if(i >= 0) defaults[i] = {...defaults[i], defaults: [{from: '0000-01-01', to: null}]};
    }
    await putShoes(defaults.some(s => s.id === shoe.id) ? defaults : [shoe, ...defaults]);
    return shoe.id;
}

/** name, brand, start and retire distance @param {string} id @param {Record<string, any>} patch */
async function editShoe(id, patch) {
    const s = (await shoes()).find(x => x.id === id);
    if(!s) return;
    const allowed = ['name', 'brand', 'startMeters', 'retireMeters'];
    await putShoes([{...s, ...Object.fromEntries(Object.entries(patch).filter(([k]) => allowed.includes(k)))}]);
}

/** the default from today on; null: no default @param {string | null} id */
async function setDefaultShoe(id) {
    await putShoes(withDefault(await shoes(), id, todayDay()));
}

/** @param {string} id */
async function retireShoe(id) {
    const s = (await shoes()).find(x => x.id === id);
    if(s && !s.retiredAt) await putShoes([retired(s, todayDay())]);
}

/** the shoes the rider chose for runs: ride id -> shoe id or 'none' */
async function chosenShoes() {
    let own = [];
    try { own = (await idb.getAll(RATINGS)) ?? []; } catch(e) {}
    const out = new Map(own.filter(r => typeof r.shoeId === 'string' && r.shoeId).map(r => [r.id, r.shoeId]));
    if(phoneShoes()) for(const r of (await phone().ratings()).values()) if(typeof r.shoeId === 'string' && r.shoeId) out.set(r.id, r.shoeId);
    return out;
}

/**
 * The shoe of a run: a shoe's id, 'none', or null for the default of its day.
 * Next to a phone that doesn't know shoes, it stays on this computer.
 * @param {string} id @param {string | null} shoeId
 */
async function setRunShoe(id, shoeId) {
    const p = phone();
    if(p && !p.sharesShoes?.()) {
        const own = await Promise.resolve(idb.get(RATINGS, id)).catch(() => null);
        await idb.put(RATINGS, {rpe: null, ...(own ?? {}), id, shoeId: shoeId || null});
        changed();
        return;
    }
    await putRating(id, {shoeId: shoeId || null});
}

/** each shoe with its distance, runs and warning */
async function shoeReport() {
    return shoeTotals(await shoes(), await summaries(), await chosenShoes());
}

// --- bikes (training/bikes.js) --------------------------------------------------
// As shoes: on a computer paired with a phone that knows bikes, the phone's
// bikes are the bikes. Otherwise this device's own 'bikes' store.

const phoneBikes = () => { const p = phone(); return p?.sharesBikes?.() ? p : null; };

async function bikes() {
    let own = [];
    try { own = (await idb.getAll(BIKES)) ?? []; } catch(e) {}
    const p = phoneBikes();
    if(!p) return own;
    const there = await p.bikes();
    const ids = new Set(there.map(b => b.id));
    return [...there, ...own.filter(b => !ids.has(b.id))];
}

/** @param {Array<Record<string, any>>} list bikes to store as they are */
async function putBikes(list) {
    if(!list.length) return;
    const at = Date.now();
    const p = phoneBikes();
    if(p) await p.change(list.map(b => ({collection: 'bikes', id: b.id, record: b})));
    else for(const b of list) await idb.put(BIKES, {...b, updatedAt: at});
    changed();
}

/** @param {{name: string, type?: string, startDate?: string, initialKm?: number, serviceKm?: number | null, isDefault?: boolean, olderRides?: boolean}} o */
async function addBike(o) {
    const today = todayDay();
    const bike = newBike({...o, id: uuid(), today});
    const all = [...(await bikes()), bike];
    const changes = o.isDefault ? withDefaultBike(all, bike.id, today, !!o.olderRides) : [];
    await putBikes(changes.some(b => b.id === bike.id) ? changes : [bike, ...changes]);
    return bike.id;
}

/** name, type, start date, start km and service interval @param {string} id @param {Record<string, any>} patch */
async function editBike(id, patch) {
    const b = (await bikes()).find(x => x.id === id);
    if(!b) return;
    const allowed = ['name', 'type', 'startDate', 'initialKm', 'serviceKm'];
    const next = {...b, ...Object.fromEntries(Object.entries(patch).filter(([k]) => allowed.includes(k)))};
    // a bike moved to the other slot is no longer the default of its old one
    const moved = next.isDefault && (next.type === 'indoor') !== (b.type === 'indoor');
    await putBikes([moved ? {...next, isDefault: false, defaults: closed(next.defaults ?? [], todayDay())} : next]);
}

/** the default of its slot from today on @param {string} id */
async function setDefaultBike(id) {
    await putBikes(withDefaultBike(await bikes(), id, todayDay()));
}

/** @param {string} id */
async function retireBike(id) {
    const b = (await bikes()).find(x => x.id === id);
    if(b && !b.retiredAt) await putBikes([retiredBike(b, todayDay())]);
}

/**
 * Log service: the km since service count from now. Returns the time it
 * replaced, for Undo (undoService).
 * @param {string} id @returns {Promise<number | null | undefined>}
 */
async function logService(id) {
    const b = (await bikes()).find(x => x.id === id);
    if(!b) return undefined;
    await putBikes([{...b, servicedAt: Date.now()}]);
    return b.servicedAt ?? null;
}

/** @param {string} id @param {number | null} servicedAt what logService returned */
async function undoService(id, servicedAt) {
    const b = (await bikes()).find(x => x.id === id);
    if(b) await putBikes([{...b, servicedAt: servicedAt ?? null}]);
}

/** the bikes the rider chose for rides: ride id -> bike id or 'none' */
async function chosenBikes() {
    let own = [];
    try { own = (await idb.getAll(RATINGS)) ?? []; } catch(e) {}
    const out = new Map(own.filter(r => typeof r.bikeId === 'string' && r.bikeId).map(r => [r.id, r.bikeId]));
    if(phoneBikes()) for(const r of (await phone().ratings()).values()) if(typeof r.bikeId === 'string' && r.bikeId) out.set(r.id, r.bikeId);
    return out;
}

/**
 * The bike of a ride: a bike's id, 'none', or null for the default of its day.
 * Next to a phone that doesn't know bikes, it stays on this computer.
 * @param {string} id @param {string | null} bikeId
 */
async function setRideBike(id, bikeId) {
    const p = phone();
    if(p && !p.sharesBikes?.()) {
        const own = await Promise.resolve(idb.get(RATINGS, id)).catch(() => null);
        await idb.put(RATINGS, {rpe: null, ...(own ?? {}), id, bikeId: bikeId || null});
        changed();
        return;
    }
    await putRating(id, {bikeId: bikeId || null});
}

// the bike picked before a ride (Ride header): kept until the ride is recorded
const nextBikeKey = () => riders.key('training:nextBike');

/** the bike the next ride counts for: a bike's id, 'none', or null for the default */
function nextRideBike() {
    try { return globalThis.localStorage?.getItem(nextBikeKey()) || null; } catch(e) { return null; }
}

/** @param {string | null} bikeId */
function setNextRideBike(bikeId) {
    try {
        if(bikeId) globalThis.localStorage?.setItem(nextBikeKey(), bikeId);
        else globalThis.localStorage?.removeItem(nextBikeKey());
    } catch(e) {}
}

/** each bike with its km, hours, rides and service warning */
async function bikeReport() {
    return bikeTotals(await bikes(), await summaries(), await chosenBikes());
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
}

// --- hidden rides ------------------------------------------------------------

async function hiddenRecords() {
    try { return (await idb.getAll(HIDDEN)) ?? []; } catch(e) { return []; }
}

async function hiddenIds() {
    const records = await hiddenRecords();
    const hidden = new Set(records.filter(r => r.hidden).map(r => r.id));
    const p = phone();
    if(p) {
        // deleted on the phone: one recorded here is hidden, unless the rider shows it again
        const shown = new Set(records.filter(r => !r.hidden).map(r => r.id));
        for(const id of await p.goneRides()) if(!shown.has(id)) hidden.add(id);
    }
    return hidden;
}

async function setHidden(id, hidden) {
    await idb.put(HIDDEN, {id, hidden, dirty: true});
    changed();
}

const hideRide = (id) => setHidden(id, true);
const showRide = (id) => setHidden(id, false);

async function rememberIgnoredExternal(strId) {
    const ext = await Promise.resolve(idb.get(EXTERNAL, strId)).catch(() => null);
    if(!ext && !/^(garmin|icu|fit)-/.test(strId)) return;
    memoryIgnoredExternal.add(strId);
    if(ext?.remote?.externalId) memoryIgnoredExternal.add(String(ext.remote.externalId));
    await Promise.resolve(idb.put(IGNORED_EXTERNAL, {
        id: strId,
        source: ext?.source ?? (strId.startsWith('garmin-') ? 'garmin' : strId.startsWith('icu-') ? 'intervals' : 'fit'),
        externalId: ext?.remote?.externalId ? String(ext.remote.externalId) : null,
        deletedAt: Date.now(),
    })).catch(() => {});
}

// deletes a ride and everything kept with it from this device, also the
// copies of it merged into the one the rider sees (Garmin's, intervals.icu's);
// external IDs are recorded in ignoredExternalIds without touching daftfit-replica.
// A ride on the rider's phone stays there: here it is hidden
async function deleteRide(id) {
    if(!id) return;
    const p = phone();
    const shown = (await mergedRides()).find(s => s.id === id);
    for(const strId of new Set([id, ...(shown?.mergedIds ?? [])].map(String))) {
        await rememberIgnoredExternal(strId);
        await Promise.all([
            Promise.resolve(idb.remove('activity', strId)).catch(() => {}),
            Promise.resolve(idb.remove(SUMMARIES, strId)).catch(() => {}),
            Promise.resolve(idb.remove(EXTERNAL, strId)).catch(() => {}),
            Promise.resolve(idb.remove(HIDDEN, strId)).catch(() => {}),
            Promise.resolve(idb.remove(RATINGS, strId)).catch(() => {}),
        ]);
        if(p) {
            await p.dropRide(strId);
            if(await p.hasRide(strId)) await idb.put(HIDDEN, {id: strId, hidden: true, dirty: true});
        }
    }
    changed();
}

// a ride imported from a .fit file: kept with the external rides (deliberate re-import clears ignore)
async function saveImported(summary) {
    if(summary?.id) {
        memoryIgnoredExternal.delete(String(summary.id));
        await Promise.resolve(idb.remove(IGNORED_EXTERNAL, String(summary.id))).catch(() => {});
    }
    await idb.put(EXTERNAL, summary);
    await linkToPlan(summary);
    changed();
}

// a ride from elsewhere (an imported file): the day's planned workout it was,
// as recordRide does for a ride recorded here; never one already linked
async function linkToPlan(summary) {
    if(!summary?.id || !summary.day) return null;
    const entries = await planEntries();
    if(entries.some(e => !e.deleted && e.rideId === summary.id)) return null;
    const entryId = matchRide(summary, entries);
    if(entryId) { await linkRide(entryId, summary.id); changed(); }
    return entryId;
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

// today's thresholds stand in only for a ride of the last few days: an older ride keeps its own,
// or none, so a challenge with a heart rate or pace limit fails closed rather than judging
// last spring with today's numbers
const FRESH_RIDE_MS = 3 * 86_400_000;
function frozenThresholdsFor(sport, existing = {}, start = Date.now()) {
    let th = {};
    if(!(Number.isFinite(start) && Date.now() - start > FRESH_RIDE_MS)) {
        try { th = remote.thresholds?.() ?? {}; } catch(e) { th = {}; }
    }
    const isRun = typeof sport === 'string' && /run|walk|hike/i.test(sport);
    const lthr = Number.isFinite(existing.lthr) && existing.lthr > 0
        ? existing.lthr
        : (isRun ? th.running : th.cycling);
    const runningPace = Number.isFinite(existing.runningPace) && existing.runningPace > 0
        ? existing.runningPace
        : (isRun ? th.runningPace : null);
    return {
        ...(Number.isFinite(lthr) && lthr > 0 ? {lthr: Math.round(lthr)} : {}),
        ...(Number.isFinite(runningPace) && runningPace > 0 ? {runningPace: Math.round(runningPace)} : {}),
    };
}

// meta: {id, name, timestamp (end, ms), duration (s), workoutId, stats?};
// outside: a file from elsewhere, read with the rider's FTP of its day, not its own
/** @param {any} blob @param {Record<string, any>} meta @param {{ftp?: number, weight?: number, lthr?: number, runningPace?: number, outside?: boolean}} [o] */
async function summaryFromFit(blob, meta, {ftp, weight, lthr, runningPace, outside = false} = {}) {
    let read;
    try {
        read = fitToSamples(await toDataView(blob));
    } catch(e) {
        return null;
    }
    if(read.samples.length === 0) return null;
    const start = read.start ?? ((meta.timestamp ?? Date.now()) - read.samples.length * 1000);
    const sport = meta.sport ?? read.sport ?? null;
    const subSport = meta.subSport ?? read.subSport ?? null;
    const frozen = frozenThresholdsFor(sport, {lthr: lthr ?? meta.lthr, runningPace: runningPace ?? meta.runningPace}, start);
    const pos = x => (Number.isFinite(x) && x > 0 ? x : null);
    return rideSummary(read.samples, {
        id: meta.id, start, name: meta.name, workoutId: meta.workoutId ?? null,
        ftp: outside ? (pos(thresholdsOn(localDay(start))?.ftp) ?? ftp ?? pos(read.ftp) ?? undefined) : rideFtp(read, meta, ftp), weight, distance: read.distance,
        ...(sport ? {sport} : {}), ...(subSport ? {subSport} : {}), ...frozen,
    });
}

// what the ride's own record knows when its .fit can't be read
function durationOnly(meta, {ftp, weight, lthr, runningPace} = {}) {
    const duration = Number.isFinite(meta.duration) ? meta.duration : 0;
    const start = (meta.timestamp ?? Date.now()) - duration * 1000;
    const frozen = frozenThresholdsFor(meta.sport, {lthr: lthr ?? meta.lthr, runningPace: runningPace ?? meta.runningPace}, start);
    const s = rideSummary(new Array(duration).fill({power: 0}), {
        id: meta.id, start, name: meta.name, workoutId: meta.workoutId ?? null, ftp, weight, distance: null, ...frozen,
    });
    return {...s, unreadable: true};
}

// --- crop -----------------------------------------------------------------------

// the summary of a ride again from its (cropped or restored) .fit, with what
// the old one knew: name, workout, sport, FTP, weight and frozen thresholds;
// kept where the old one was (this device's rides or the imported ones)
async function resummarize(id, blob) {
    const own = await idb.get(SUMMARIES, id);
    const old = own ?? await idb.get(EXTERNAL, id);
    if(!old) return null;
    const meta = {id, name: old.name ?? null, workoutId: old.workoutId ?? null,
        ...(old.sport ? {sport: old.sport} : {}), ...(old.subSport ? {subSport: old.subSport} : {})};
    const s = await summaryFromFit(blob, meta, {ftp: old.ftp > 0 ? old.ftp : undefined, weight: old.weight > 0 ? old.weight : undefined,
        ...(old.lthr > 0 ? {lthr: old.lthr} : {}), ...(old.runningPace > 0 ? {runningPace: old.runningPace} : {}), outside: !own});
    if(!s) return null;
    const next = {...old, ...s, id};
    await idb.put(own ? SUMMARIES : EXTERNAL, next);
    return next;
}

// keeps only fromMs..toMs of a ride whose .fit is on this device; the
// original stays with it, so the crop can be undone (a second crop starts
// from the cropped file, the undo still goes back to the very first)
async function cropRide(id, fromMs, toMs) {
    const rec = await idb.get('activity', id);
    if(!rec?.blob) throw new Error('Only an activity whose file is on this device can be cropped');
    const view = cropFit(await toDataView(rec.blob), fromMs, toMs);
    const blob = new Blob([new Uint8Array(view.buffer, view.byteOffset, view.byteLength)], {type: 'application/octet-stream'});
    const durationS = Math.round((toMs - fromMs) / 1000);
    await idb.put('activity', {...rec, blob, original: rec.original ?? rec.blob, originalSummary: rec.original ? rec.originalSummary : rec.summary,
        cropped: {fromMs, toMs}, ...(rec.summary ? {summary: {...rec.summary, timestamp: toMs, duration: durationS}} : {})});
    const s = await resummarize(id, blob);
    changed();
    return s;
}

// the ride as it was recorded, before any crop
async function uncropRide(id) {
    const rec = await idb.get('activity', id);
    if(!rec?.original) return null;
    const {original, originalSummary, cropped, ...rest} = rec;
    await idb.put('activity', {...rest, blob: original, ...(originalSummary ? {summary: originalSummary} : {})});
    const s = await resummarize(id, original);
    changed();
    return s;
}

// whether a ride can be cropped here, and whether it was
async function cropState(id) {
    const rec = await idb.get('activity', id).catch(() => null);
    return {canCrop: Boolean(rec?.blob), cropped: rec?.cropped ?? null};
}

// summaries for rides that have none of the current version yet, from the
// .fit files on this device
async function backfill({ftp, weight, onProgress = () => {}} = {}) {
    const have = new Map((await ownSummaries()).map(s => [s.id, s]));
    const isCurrent = id => have.get(id)?.version === SUMMARY_VERSION;
    const local = ((await idb.getAll('activity')) ?? []).filter(r => r?.id && isRecordedHere(r) && !isCurrent(r.id));

    const total = local.length;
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
    // knew (its FTP, weight, name, workout, and frozen thresholds); when it
    // can't be read, the old summary stays (and is tried again next time)
    const known = (id, meta) => {
        const old = have.get(id);
        if(!old) return {meta, opts: {ftp, weight}};
        return {
            meta: {...meta, name: old.name ?? meta.name, workoutId: old.workoutId ?? meta.workoutId ?? null,
                ...(old.sport ? {sport: old.sport} : {}), ...(old.subSport ? {subSport: old.subSport} : {})},
            opts: {ftp: old.ftp > 0 ? old.ftp : ftp, weight: old.weight > 0 ? old.weight : weight,
                ...(old.lthr > 0 ? {lthr: old.lthr} : {}), ...(old.runningPace > 0 ? {runningPace: old.runningPace} : {})},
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
    if(total === 0) progress();
    if(added > 0) changed();
    return {added, skipped};
}

// a ride just saved: summary from the live samples, then match it to the
// plan. meta.planEntryId: the planned workout the rider chose to ride
// ("Ride this workout"), linked and moved to the day it was ridden
async function recordRide(meta, samples) {
    const frozen = frozenThresholdsFor(meta.sport, meta);
    const s = rideSummary(samples, {...meta, ...frozen});
    await idb.put(SUMMARIES, s);
    const chosen = meta.planEntryId ? await planEntry(meta.planEntryId) : null;
    if(chosen && !chosen.deleted && !isGoalEvent(chosen) && !chosen.rideId) {
        await putEntry({...chosen, rideId: s.id, day: s.day});
    } else {
        const entries = await planEntries();
        const entryId = matchRide(s, entries);
        if(entryId) await linkRide(entryId, s.id);
    }
    await phone()?.sendRide(s).catch(e => console.warn(':training :phone', e));
    changed();
    return s;
}

// "Ride this workout": announce the planned entry; the wiring loads its
// workout on the Ride page
async function rideWorkout(entryId) {
    const stored = await planEntry(entryId);
    const e = stored && needsSteps(stored) ? readWorkout(stored) : stored;
    if(!e || e.deleted || !e.workout) return false;
    xf.dispatch('training:ride-entry', e);
    return true;
}

// --- plan --------------------------------------------------------------------

// with a phone: its entries, and this computer's own. An intervals.icu event
// both devices know is one entry, the phone's
async function allPlanEntries() {
    const own = (await idb.getAll(PLAN)) ?? [];
    const p = phone();
    if(!p) return own;
    const {records, gone} = await p.plan();
    const events = new Set([...records.values()].map(e => e.intervalsEventId).filter(Boolean).map(String));
    const there = id => records.has(id) || gone.has(id);
    return [...records.values(), ...own.filter(e => !there(e.id) && !(e.intervalsEventId && events.has(String(e.intervalsEventId))) &&
        !there(String(e.externalId ?? '').replace(/^daftfit:/, '')))];
}

async function planEntry(id) {
    return phone() ? (await allPlanEntries()).find(e => e.id === id) : idb.get(PLAN, id);
}

// whether an entry is the phone's: it has it, or it is new
async function isPhoneEntry(p, id) {
    const {records, gone} = await p.plan();
    return records.has(id) || gone.has(id) || !(await idb.get(PLAN, id));
}

// an intervals.icu entry whose steps weren't read yet (stored before the
// parser was there, or by an older app) is read from its .zwo now
const needsSteps = (e) => e.origin === 'intervals' && e.zwo && e.workout && !(e.workout.intervals?.length > 0);

// a ride's .fit for the ride page, from this device. Prefers local trainer .fit,
// then merged Garmin / imported .fit fallback. Never throws: {view, source?}
// or {reason, message}
async function rideFile(id) {
    const p = phone();
    const fromPhone = async cid => {
        const view = p ? await p.rideFile(cid) : null;
        return view ? {view, source: 'phone-fit'} : null;
    };
    try {
        const direct = await idb.get('activity', id);
        if(direct?.blob) {
            return {view: await toDataView(direct.blob), source: direct.source ?? 'local-fit'};
        }
        const there = await fromPhone(id);
        if(there) return there;
        const canonical = (await sharedMergedRides()) // only read: no copy
            .find(s => s.id === id || s.mergedIds?.includes?.(id));
        if(canonical) {
            const candidates = [canonical.id, ...(canonical.mergedIds ?? [])];
            for(const cid of candidates) {
                if(cid === id) continue;
                const alt = await idb.get('activity', cid);
                if(alt?.blob) {
                    return {view: await toDataView(alt.blob), source: alt.source ?? (cid.startsWith('garmin-') ? 'garmin-fit' : 'local-fit')};
                }
                const altThere = await fromPhone(cid);
                if(altThere) return altThere;
            }
        }
    } catch(e) { /* not on this device */ }
    return {reason: 'not-on-device', message: 'This ride\'s file is not on this device.'};
}

async function planEntries() {
    const merged = await sharedMergedRides(); // only read: no copy
    const canonicalRideId = new Map();
    for(const s of merged) {
        canonicalRideId.set(s.id, s.id);
        for(const mid of s.mergedIds ?? []) canonicalRideId.set(mid, s.id);
    }
    return (await allPlanEntries())
        .filter(e => !e.deleted)
        .map(e => {
            const withSteps = needsSteps(e) ? readWorkout(e) : e;
            if(withSteps.rideId && canonicalRideId.has(withSteps.rideId)) {
                return {...withSteps, rideId: canonicalRideId.get(withSteps.rideId)};
            }
            return withSteps;
        })
        .sort((a, b) => (a.day < b.day ? -1 : a.day > b.day ? 1 : (a.updatedAt ?? 0) - (b.updatedAt ?? 0)));
}

async function putEntry(entry) {
    const e = {...entry, updatedAt: Math.max(Date.now(), (entry.updatedAt ?? 0) + 1), dirty: true};
    const p = phone();
    if(p && await isPhoneEntry(p, e.id)) await p.change([{collection: 'plan', id: e.id, record: e.deleted ? null : e}]);
    else await idb.put(PLAN, e);
    changed();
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

// what the plan says, as text: the same plan gives the same text, whatever a
// sync noted on its entries. Deleted ones count: putting one back is a change
const revisionOf = entries => entries.map(e => JSON.stringify([String(e.id), e.day, !!e.deleted, e.rideId ?? null, e.name ?? null, e.event ?? null,
    e.deleted ? null : (e.workout?.intervals ?? null)])).sort().join('\n');

async function planRevision() {
    return revisionOf(await allPlanEntries());
}

// several changes to the plan at once, for the AI tools (src/coach): all of
// them, or none (false) when the plan isn't at `revision` any more
async function changePlan({revision, add = [], move = [], remove = []}) {
    const made = add.map(({id, day, workout}) => ({id, day, workout: structuredCloneSafe(workout), rideId: null, deleted: false,
                                                   origin: 'ai', zwo: zwoOf(workout), name: workout?.meta?.name ?? null}));
    const p = phone();
    if(p) return changePlanWithPhone(p, {revision, made, move, remove});
    const written = await idb.change(PLAN, all => {
        if(revisionOf(all) !== revision) return null;
        const byId = new Map(all.map(e => [e.id, e]));
        const edit = (id, patch) => {
            if(!byId.has(id)) throw new Error(`No plan entry ${id}`);
            return {...byId.get(id), ...patch};
        };
        return [...made, ...move.map(m => edit(m.id, {day: m.day})), ...remove.map(id => edit(id, {deleted: true}))]
            .map(e => ({...e, updatedAt: Math.max(Date.now(), (e.updatedAt ?? 0) + 1), dirty: true}));
    });
    if(written) changed();
    return written;
}

// the same with a phone: its entries through the queue, this computer's own here
async function changePlanWithPhone(p, {revision, made, move, remove}) {
    const all = await allPlanEntries();
    if(revisionOf(all) !== revision) return false;
    const byId = new Map(all.map(e => [e.id, e]));
    const edit = (id, patch) => {
        if(!byId.has(id)) throw new Error(`No plan entry ${id}`);
        return {...byId.get(id), ...patch};
    };
    const entries = [...made, ...move.map(m => edit(m.id, {day: m.day})), ...remove.map(id => edit(id, {deleted: true}))]
        .map(e => ({...e, updatedAt: Math.max(Date.now(), (e.updatedAt ?? 0) + 1), dirty: true}));
    const there = [], here = [];
    for(const e of entries) (await isPhoneEntry(p, e.id) ? there : here).push(e);
    if(here.length) {
        // this computer's own, as they were a moment ago
        const before = new Map(all.map(e => [e.id, revisionOf([e])]));
        if(!await idb.change(PLAN, own => (here.every(h => own.some(e => e.id === h.id && revisionOf([e]) === before.get(e.id))) ? here : null))) return false;
    }
    if(there.length) await p.change(there.map(e => ({collection: 'plan', id: e.id, record: e.deleted ? null : e})));
    changed();
    return true;
}

async function goalEvents() {
    return goalEventsFromPlan(await planEntries());
}

// groupRide: the circle's group ride this entry stands for, if any
async function addGoalEvent(day, event, groupRide = null) {
    if(typeof day !== 'string' || !/^\d{4}-\d{2}-\d{2}$/.test(day)) {
        throw new Error('Goal event requires a YYYY-MM-DD day.');
    }
    const norm = normalizeGoalEvent(event);
    return putEntry({
        id: uuid(), day, kind: 'event', event: norm, workout: null, zwo: null,
        rideId: null, deleted: false, origin: 'auuki', name: norm.name, ...(groupRide ? {groupRide} : {}),
    });
}

async function updateGoalEvent(id, patch = {}) {
    const e = await planEntry(id);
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
    const e = await planEntry(id);
    if(e) await putEntry({...e, day});
}

// readiness: another workout for a planned day (easier, a recovery spin);
// the original is kept once, so it can come back (and syncs back to
// intervals.icu through its .zwo)
async function replacePlanWorkout(id, workout) {
    const e = await planEntry(id);
    if(!e) return null;
    const original = e.original ?? {workout: e.workout, zwo: e.zwo ?? null, name: e.name ?? null};
    return putEntry({...e, workout: structuredCloneSafe(workout), zwo: zwoOf(workout), name: workout?.meta?.name ?? null, original});
}

async function restorePlanWorkout(id) {
    const e = await planEntry(id);
    if(!e?.original) return e ?? null;
    const {original, ...rest} = e;
    return putEntry({...rest, workout: original.workout, zwo: original.zwo, name: original.name, original: null});
}

async function removePlanEntry(id) {
    const e = await planEntry(id);
    if(e) await putEntry({...e, deleted: true});
}

async function linkRide(entryId, rideId) {
    const e = await planEntry(entryId);
    if(!e) return;
    await putEntry({...e, rideId});
    xf.dispatch('plan:matched', {entryId, rideId, name: e.workout?.meta?.name || e.name || ''});
}

function structuredCloneSafe(x) {
    return JSON.parse(JSON.stringify(x ?? null));
}

async function summaryFor(id) {
    return idb.get(SUMMARIES, id);
}

const history = Object.freeze({
    connect,
    changeKey,
    /** how long (ms) an unchanged changeKey may be trusted: on a computer another window may write unannounced */
    changeKeyLasts: native() ? Infinity : SHARED_MS,
    summaries,
    ownRides: ownSummaries,
    thresholdsOn,
    replicaSyncRides,
    hideRide,
    showRide,
    deleteRide,
    hiddenIds,
    rateRide,
    setRideNotes,
    addAiNote,
    removeAiNote,
    ratings,
    shoes,
    addShoe,
    editShoe,
    setDefaultShoe,
    retireShoe,
    setRunShoe,
    chosenShoes,
    shoeReport,
    bikes,
    addBike,
    editBike,
    setDefaultBike,
    retireBike,
    logService,
    undoService,
    setRideBike,
    chosenBikes,
    bikeReport,
    nextRideBike,
    setNextRideBike,
    rideIntervals,
    setRideIntervals,
    rideWorkout,
    replacePlanWorkout,
    restorePlanWorkout,
    wellnessDays,
    upsertWellness,
    ignoredExternalIds,
    clearIgnoredMemory: () => { memoryIgnoredExternal.clear(); readVersion += 1; },
    saveImported,
    linkToPlan,
    saveSummary,
    summaryFor,
    backfill,
    recordRide,
    cropRide,
    uncropRide,
    cropState,
    planEntries,
    planRevision,
    changePlan,
    goalEvents,
    rideFile,
    addPlanEntry,
    addGoalEvent,
    updateGoalEvent,
    removeGoalEvent,
    movePlanEntry,
    removePlanEntry,
    linkRide,
});

export { history, summaryFromFit, toDataView };
