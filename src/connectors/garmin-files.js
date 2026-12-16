// @ts-check
//
// The original .fit files of activities from Garmin and intervals.icu: which
// activities still miss theirs, and keeping a downloaded one. The bytes go
// into the 'activity' store (where the ride page looks, see
// history.rideFile); the activity's row in externalRides keeps its id and
// gets its figures from the file. Imported .fit files (source 'fit') are read
// again the same way when the maths or the rider's thresholds change.
//
// Once its file is here, an activity's numbers are DAFT.fit's own, read with
// the rider's FTP of the day it was ridden (threshold-history.js), never the
// one in the file (the watch's) or the service's; the service's own load,
// power, zones and FTP are dropped. Until then they show, labelled as the
// service's (training/load-sources.js).
//

import { fitToSamples, readRide } from '../training/fit-records.js';
import { rideSummary } from '../training/summary.js';
import { localDay } from '../training/dates.js';
import { GARMIN_FIT, IMPORTED_FIT, INTERVALS_FIT } from '../training/ride-files.js';
import { isCycling, sameRide } from '../training/merge.js';
import { analyseRun, bestEfforts, isRunSport, EFFORT_DISTANCES, RUN_VERSION } from '../analysis/run.js';

// where a row's file comes from, by the row's source
/** @type {Record<string, string>} */
const FILE_SOURCES = { garmin: GARMIN_FIT, intervals: INTERVALS_FIT, fit: IMPORTED_FIT };
// how a row was read from its file; 1: with the rider's FTP of the day, the service's figures dropped
const FILE_VERSION = 2;
const RECALC_NOTIFY = 25;   // the screens follow after this many rows read again

/** @param {any} x */
const positive = (x) => (Number.isFinite(x) && x > 0 ? x : undefined);

/** @param {any} record */
async function bytesOf(record) {
    return new Uint8Array(await record.blob.arrayBuffer());
}

// the file's start, unless the service says otherwise by more than a day (a
// device clock gone wrong): then the service's
const DAY_MS = 86400000;
/** @param {any} fromFile @param {any} fromService */
function startFrom(fromFile, fromService) {
    if (!Number.isFinite(fromFile)) return fromService;
    return Number.isFinite(fromService) && Math.abs(fromFile - fromService) > DAY_MS ? fromService : fromFile;
}

/** @typedef {{ ftp?: number, weight?: number }} Profile */

// the day an activity counts on: the service's (its local day), else the
// start's here; the same for reading it and for checking it is read with
// that day's FTP, or a ride near midnight in another time zone is read
// again on every start
/** @param {Record<string, any>} row @param {any} [start] */
const rideDay = (row, start = row.start) => (typeof row.day === 'string' && row.day ? row.day : localDay(start));

/**
 * The activity's row with what its file says. Power counts for cycling only:
 * a watch's running power says nothing against the rider's cycling FTP.
 * @param {Record<string, any>} row
 * @param {Uint8Array} bytes
 * @param {Profile | ((day: string) => Profile)} [profile] the rider's, or the rider's on a day
 * @param {string} [telemetrySource]
 */
function summaryWithFit(row, bytes, profile = {}, telemetrySource = FILE_SOURCES[row.source] ?? GARMIN_FIT) {
    const view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);
    /** @type {Record<string, any>} */
    const out = {
        ...row, hasFit: true, fitStatus: null, telemetrySource, fileVersion: FILE_VERSION,
        // the service's own figures: DAFT.fit's from the file, or none
        tss: null, if: null, np: null, avgPower: null, kj: null, zoneSeconds: Array(7).fill(0), decoupling: null, durability: null,
    };
    delete out.loadFrom;
    const read = fitToSamples(view);
    if (read.samples.length === 0) return out;

    const start = startFrom(read.start, row.start);
    const p = (typeof profile === 'function' ? profile(rideDay(row, start)) : profile) ?? {};
    const s = rideSummary(read.samples, {
        id: row.id,
        start,
        name: row.name,
        workoutId: row.workoutId ?? null,
        // the rider's FTP that day; the file's only when the rider's isn't known
        ftp: positive(p.ftp) ?? positive(read.ftp) ?? positive(row.ftp),
        weight: positive(row.weight) ?? positive(p.weight),
        distance: read.distance,
    });
    out.start = s.start;
    out.distance = s.distance ?? row.distance ?? null;
    out.avgHr = s.avgHr ?? row.avgHr ?? null;
    out.maxHr = s.maxHr ?? row.maxHr ?? null;

    if (isCycling(row)) {
        out.duration = s.duration;
        const { version, tss, np, avgPower, kj, zoneSeconds, best, decoupling, durability, ftp, weight } = s;
        Object.assign(out, { version, tss, if: s.if, np, avgPower, kj, zoneSeconds, best, decoupling, durability, ftp, weight });
        out.bestEfforts = bestEfforts(read.samples, [10000, 20000, 40000, 100000]);
    } else {
        out.ftp = null;
        if (isRunSport(row.sport)) {
            out.runVersion = RUN_VERSION;   // read with these maths, also when there was nothing to read
            const ride = readRide(view);
            const run = analyseRun(ride.samples, { pauses: ride.pauses });
            if (run) {
                Object.assign(out, {
                    gapSpeed: run.gapSpeed,
                    ngp: run.ngp,
                    bestGap: run.bestGap,
                    bestPace: run.bestPace,
                    bestRunPower: run.bestRunPower,
                    runPowerDevice: Object.keys(run.bestRunPower).length ? ride.device : null,
                    runVersion: RUN_VERSION,
                    bestEfforts: bestEfforts(ride.samples, EFFORT_DISTANCES),
                    runDecoupling: run.decoupling,
                    movingSeconds: run.movingSeconds,
                });
            }
        }
    }
    return out;
}

/**
 * @param {{
 *   idb: typeof import('../storage/idb.js').idb,
 *   profile: (day?: string) => Profile,
 * }} options profile: the rider's FTP and weight, on a day when one is given
 */
function createGarminFiles({ idb, profile }) {
    /** @param {string} day */
    const profileOn = (day) => profile(day) ?? {};

    /** @param {string} id */
    async function fileOf(id) {
        const record = await idb.get('activity', id);
        return record?.blob ? record : null;
    }

    /**
     * Whether a row whose file is here was read with older maths or another
     * FTP than the rider's of that day.
     * @param {Record<string, any>} row
     */
    function stale(row) {
        if (row.fileVersion !== FILE_VERSION) return true;
        if (isRunSport(row.sport) && row.runVersion !== RUN_VERSION) return true;
        if (isCycling(row) && Number.isFinite(row.avgPower)) {
            const ftp = positive(profileOn(rideDay(row)).ftp);
            if (ftp && ftp !== row.ftp) return true;
        }
        return false;
    }

    /**
     * Keeps a file and links it to its activity. False when the activity was
     * deleted meanwhile. A file already here is never replaced.
     * @param {string} id
     * @param {Uint8Array} bytes
     */
    async function keep(id, bytes) {
        const row = await idb.get('externalRides', id);
        if (!row?.id) return false;
        const have = await fileOf(id);
        const source = have?.source ?? FILE_SOURCES[row.source] ?? GARMIN_FIT;
        if (!have) {
            await idb.put('activity', {
                id,
                source,
                blob: new Blob([/** @type {any} */ (bytes)]),
                summary: { id, name: row.name ?? null, timestamp: row.start ?? null, duration: row.duration ?? 0 },
            });
        }
        await idb.put('externalRides', summaryWithFit(row, have ? await bytesOf(have) : bytes, profileOn, source));
        return true;
    }

    /** Links a file that is here to its activity. @param {string} id */
    async function relink(id) {
        const have = await fileOf(id);
        return have ? keep(id, await bytesOf(have)) : false;
    }

    /** The service has no (readable) .fit for it: not asked for again by itself. @param {string} id */
    async function markNone(id) {
        const row = await idb.get('externalRides', id);
        if (row?.id) await idb.put('externalRides', { ...row, fitStatus: 'none' });
    }

    /**
     * A service's activities without their file here, newest first. Not the
     * ones the rider deleted, those the service has no file for, those also
     * recorded on this device with their own .fit, and intervals.icu's copies
     * of activities whose Garmin file is here or that were imported from a
     * file. Those whose file is here but was read with older maths or another
     * FTP come back too, to be read again.
     * @param {(row: Record<string, any>) => boolean} isIgnored
     * @param {'garmin' | 'intervals'} [source]
     * @returns {Promise<string[]>}
     */
    async function missing(isIgnored, source = 'garmin') {
        const rows = ((await idb.getAll('externalRides')) ?? [])
            .filter((/** @type {any} */ r) => r?.source === source && !r.deleted && r.fitStatus !== 'none' && !isIgnored(r))
            .sort((/** @type {any} */ a, /** @type {any} */ b) => (b.start ?? 0) - (a.start ?? 0));
        const own = (await idb.getAll('rideSummaries')) ?? [];
        // intervals.icu's copy of an activity whose Garmin file is here, or that was imported from its file, isn't needed
        const garminWithFile = source === 'intervals'
            ? ((await idb.getAll('externalRides')) ?? []).filter((/** @type {any} */ r) => !r?.deleted && ((r?.source === 'garmin' && r.hasFit) || r?.source === 'fit'))
            : [];
        const out = [];
        for (const row of rows) {
            const here = await fileOf(row.id);
            if (here && row.hasFit && !stale(row)) continue;
            if (!here) {
                let recorded = false;
                for (const s of own) {
                    if (sameRide(s, row) && await fileOf(s.id)) { recorded = true; break; }
                }
                if (!recorded && garminWithFile.some((/** @type {any} */ g) => sameRide(g, row))) recorded = true;
                if (recorded) continue;
            }
            out.push(row.id);
        }
        return out;
    }

    /**
     * Reads again, from the file already here, every activity (Garmin's,
     * intervals.icu's, imported) read with older maths or another FTP than
     * the rider's of its day, so the numbers follow without waiting for the
     * service. Local only, newest first, a pause between them so the app
     * stays responsive; onBatch after every few and at the end. Returns how
     * many were updated.
     * @param {{ pauseMs?: number, onBatch?: () => void }} [options]
     */
    async function recalc({ pauseMs = 20, onBatch = () => {} } = {}) {
        const rows = ((await idb.getAll('externalRides')) ?? [])
            .filter((/** @type {any} */ r) => r?.id && FILE_SOURCES[r.source] && !r.deleted && (r.hasFit || r.source === 'fit') && stale(r))
            .sort((/** @type {any} */ a, /** @type {any} */ b) => (b.start ?? 0) - (a.start ?? 0));
        let n = 0;
        try {
            for (const row of rows) {
                let done = false;
                try { done = await relink(row.id); } catch { /* a file that can't be read stays as it was */ }
                if (!done) continue;
                n += 1;
                if (n % RECALC_NOTIFY === 0) onBatch();
                if (pauseMs > 0) await new Promise((r) => setTimeout(r, pauseMs));
            }
        } finally {
            if (n % RECALC_NOTIFY !== 0) onBatch();
        }
        return n;
    }

    return Object.freeze({ fileOf, keep, relink, markNone, missing, recalc, recalcRuns: recalc });
}

export { createGarminFiles, summaryWithFit, FILE_VERSION };
