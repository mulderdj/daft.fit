// @ts-check
//
// Garmin's original .fit files: which activities still miss theirs, and
// keeping a downloaded one. The bytes go into the 'activity' store (where the
// ride page looks, see history.rideFile); the activity's row in externalRides
// keeps its id and gets its figures from the file.
//

import { fitToSamples, readRide } from '../training/fit-records.js';
import { rideSummary } from '../training/summary.js';
import { GARMIN_FIT } from '../training/ride-files.js';
import { isCycling, sameRide } from '../training/merge.js';
import { analyseRun, bestEfforts, isRunSport, RUN_VERSION } from '../analysis/run.js';

/** @param {any} x */
const positive = (x) => (Number.isFinite(x) && x > 0 ? x : undefined);

/** @param {any} record */
async function bytesOf(record) {
    return new Uint8Array(await record.blob.arrayBuffer());
}

/**
 * The activity's row with what its file says. Power counts for cycling only:
 * a watch's running power says nothing against the rider's cycling FTP.
 * @param {Record<string, any>} row
 * @param {Uint8Array} bytes
 * @param {{ ftp?: number, weight?: number }} [profile]
 */
// the file's start, unless Garmin says otherwise by more than a day (a
// device clock gone wrong): then Garmin's
const DAY_MS = 86400000;
/** @param {any} fromFile @param {any} fromGarmin */
function startFrom(fromFile, fromGarmin) {
    if (!Number.isFinite(fromFile)) return fromGarmin;
    return Number.isFinite(fromGarmin) && Math.abs(fromFile - fromGarmin) > DAY_MS ? fromGarmin : fromFile;
}

function summaryWithFit(row, bytes, profile = {}) {
    const view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);
    /** @type {Record<string, any>} */
    const out = { ...row, hasFit: true, fitStatus: null, telemetrySource: GARMIN_FIT };
    const read = fitToSamples(view);
    if (read.samples.length === 0) return out;

    const s = rideSummary(read.samples, {
        id: row.id,
        start: startFrom(read.start, row.start),
        name: row.name,
        workoutId: row.workoutId ?? null,
        ftp: positive(read.ftp) ?? positive(row.ftp) ?? positive(profile.ftp),
        weight: positive(row.weight) ?? positive(profile.weight),
        distance: read.distance,
    });
    out.start = s.start;
    out.distance = s.distance ?? row.distance ?? null;
    out.avgHr = s.avgHr ?? row.avgHr ?? null;
    out.maxHr = s.maxHr ?? row.maxHr ?? null;

    if (isCycling(row)) {
        out.duration = s.duration;
        if (s.avgPower !== null) {
            const { version, tss, np, avgPower, kj, zoneSeconds, best, decoupling, durability, ftp, weight } = s;
            Object.assign(out, { version, tss, if: s.if, np, avgPower, kj, zoneSeconds, best, decoupling, durability, ftp, weight });
        }
    } else if (isRunSport(row.sport)) {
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
                bestEfforts: bestEfforts(ride.samples),
                runDecoupling: run.decoupling,
                movingSeconds: run.movingSeconds,
            });
        }
    }
    return out;
}

/**
 * @param {{
 *   idb: typeof import('../storage/idb.js').idb,
 *   profile: () => { ftp?: number, weight?: number },
 * }} options
 */
function createGarminFiles({ idb, profile }) {
    /** @param {string} id */
    async function fileOf(id) {
        const record = await idb.get('activity', id);
        return record?.blob ? record : null;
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
        if (!have) {
            await idb.put('activity', {
                id,
                source: GARMIN_FIT,
                blob: new Blob([/** @type {any} */ (bytes)]),
                summary: { id, name: row.name ?? null, timestamp: row.start ?? null, duration: row.duration ?? 0 },
            });
        }
        await idb.put('externalRides', summaryWithFit(row, have ? await bytesOf(have) : bytes, profile()));
        return true;
    }

    /** Links a file that is here to its activity. @param {string} id */
    async function relink(id) {
        const have = await fileOf(id);
        return have ? keep(id, await bytesOf(have)) : false;
    }

    /** Garmin has no (readable) .fit for it: not asked for again by itself. @param {string} id */
    async function markNone(id) {
        const row = await idb.get('externalRides', id);
        if (row?.id) await idb.put('externalRides', { ...row, fitStatus: 'none' });
    }

    /**
     * The Garmin activities without their file here, newest first. Not the
     * ones the rider deleted, those Garmin has no file for, and those also
     * recorded on this device with their own .fit. Runs whose file is here
     * but was read with older maths come back too, to be read again.
     * @param {(row: Record<string, any>) => boolean} isIgnored
     * @returns {Promise<string[]>}
     */
    async function missing(isIgnored) {
        const rows = ((await idb.getAll('externalRides')) ?? [])
            .filter((/** @type {any} */ r) => r?.source === 'garmin' && !r.deleted && r.fitStatus !== 'none' && !isIgnored(r))
            .sort((/** @type {any} */ a, /** @type {any} */ b) => (b.start ?? 0) - (a.start ?? 0));
        const own = (await idb.getAll('rideSummaries')) ?? [];
        const out = [];
        for (const row of rows) {
            const here = await fileOf(row.id);
            // a run read with older maths is read again from the file it has
            if (here && row.hasFit && !(isRunSport(row.sport) && row.runVersion !== RUN_VERSION)) continue;
            if (!here) {
                let recorded = false;
                for (const s of own) {
                    if (sameRide(s, row) && await fileOf(s.id)) { recorded = true; break; }
                }
                if (recorded) continue;
            }
            out.push(row.id);
        }
        return out;
    }

    /**
     * Reads again, from the file already here, every Garmin run stored with
     * older maths (runVersion), so Progress has the new pace and power curves
     * without waiting for Garmin. Local only, newest first, a pause between
     * runs so the app stays responsive. Returns how many were updated.
     * @param {{ pauseMs?: number }} [options]
     */
    async function recalcRuns({ pauseMs = 20 } = {}) {
        const rows = ((await idb.getAll('externalRides')) ?? [])
            .filter((/** @type {any} */ r) => r?.source === 'garmin' && !r.deleted && r.hasFit && isRunSport(r.sport) && r.runVersion !== RUN_VERSION)
            .sort((/** @type {any} */ a, /** @type {any} */ b) => (b.start ?? 0) - (a.start ?? 0));
        let n = 0;
        for (const row of rows) {
            try { if (await relink(row.id)) n += 1; } catch { /* a file that can't be read stays as it was */ }
            if (pauseMs > 0) await new Promise((r) => setTimeout(r, pauseMs));
        }
        return n;
    }

    return Object.freeze({ fileOf, keep, relink, markNone, missing, recalcRuns });
}

export { createGarminFiles, summaryWithFit };
