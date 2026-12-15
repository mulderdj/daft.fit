// @ts-check
//
// Activity import on the Training page (.fit, and .gpx / .tcx recordings):
// rides intervals.icu can't provide (Strava-sourced, or Garmin's when its
// API access is blocked). Each readable activity becomes a ride summary with
// id fit-<start>, kept with the external rides and sent to the account; a
// .fit file is kept on this device too (the ride page reads it), as Garmin's are.
//

import { history, toDataView } from './history.js';
import { fitToSamplesAsync } from '../workers/crypto-client.js';
import { activityFromTrack } from './track-activity.js';
import { rideSummary } from './summary.js';
import { t } from '../i18n/index.js';
import { idb } from '../storage/idb.js';
import { IMPORTED_FIT } from './ride-files.js';
import { decodeFit } from '../fit/decoder.js';
import { localDay } from './dates.js';

const SAME_START_MS = 120000; // a ride already there that started within 2 min is the same ride
const positive = (x) => (Number.isFinite(x) && x > 0 ? x : undefined);

/** A file's text (FileReader where Blob.text is missing). @param {Blob} file @returns {Promise<string>} */
function textOf(file) {
    if(typeof file.text === 'function') return file.text();
    return new Promise((resolve, reject) => {
        const reader = new FileReader();
        reader.onload = () => resolve(String(reader.result ?? ''));
        reader.onerror = () => reject(reader.error);
        reader.readAsText(file);
    });
}

function baseName(name = '') {
    return String(name).replace(/\.(fit|gpx|tcx)$/i, '') || 'Imported ride';
}

// the workout the ride followed, by its name in the file (DAFT.fit and Garmin write it)
function workoutName(view) {
    try {
        const w = (decodeFit(view) ?? []).find(r => r?.type === 'data' && r.name === 'workout');
        const name = String(w?.fields?.wkt_name ?? '').trim();
        return name || null;
    } catch {
        return null;
    }
}

// an imported .fit, kept for the ride page (deleting the ride removes it)
async function keepFile(id, name, start, duration, view) {
    const bytes = new Uint8Array(view.buffer, view.byteOffset, view.byteLength).slice();
    await idb.put('activity', {
        id, source: IMPORTED_FIT, blob: new Blob([bytes]),
        summary: {id, name: name ?? null, timestamp: start, duration: duration ?? 0},
    });
}

async function importFitFiles(files = [], {ftp = undefined, weight = undefined} = {}) {
    const added = [], skipped = [], unreadable = [];
    const starts = (await history.summaries()).map(s => Number(s.start)).filter(Number.isFinite);

    for(const file of files) {
        let read, view = null;
        try {
            read = /\.(gpx|tcx)$/i.test(file.name ?? '')
                ? activityFromTrack(await textOf(file), file.name)
                : await fitToSamplesAsync(view = await toDataView(file));
        } catch(e) {
            read = null;
        }
        if(!read || read.samples.length === 0 || !Number.isFinite(read.start)) {
            unreadable.push(file.name);
            continue;
        }
        if(starts.some(s => Math.abs(s - read.start) < SAME_START_MS)) {
            // imported before, when files weren't kept: its file now
            const id = `fit-${read.start}`, row = view ? await idb.get('externalRides', id) : null;
            if(row && !(await idb.get('activity', id))) {
                const named = workoutName(view);
                if(named && row.name === baseName(file.name)) await history.saveImported({...row, name: named});
                await keepFile(id, named ?? row.name, read.start, row.duration, view);
            }
            if(row) await history.linkToPlan(row);   // imported before rides were matched to the plan
            skipped.push(file.name);
            continue;
        }
        const s = rideSummary(read.samples, {
            id: `fit-${read.start}`, start: read.start, name: (view && workoutName(view)) || baseName(file.name), workoutId: null,
            // the rider's FTP the day it was ridden, not the one its device had
            ftp: positive(history.thresholdsOn?.(localDay(read.start))?.ftp) ?? ftp ?? read.ftp, weight, distance: read.distance,
        });
        if(view) await keepFile(s.id, s.name, read.start, s.duration, view);
        await history.saveImported({...s, ...(read.sport ? {sport: read.sport} : {}), source: 'fit'});   // an imported file, whichever kind
        starts.push(read.start);
        added.push(file.name);
    }
    return {added, skipped, unreadable};
}

function importMessage({added = [], skipped = [], unreadable = []} = {}) {
    const n = (k, one, many) => (k === 1 ? t(one) : t(many, {n: k}));
    if(!added.length && !skipped.length && !unreadable.length) return t('imp.none');
    const parts = [];
    if(added.length) parts.push(n(added.length, 'imp.addedOne', 'imp.addedMany'));
    if(skipped.length) parts.push(added.length ?
        n(skipped.length, 'imp.thereOne', 'imp.thereMany') :
        n(skipped.length, 'imp.noNewOne', 'imp.noNewMany'));
    if(unreadable.length) parts.push(t('imp.unreadable', {files: unreadable.join(', ')}));
    return parts.join(' ');
}

export { importFitFiles, importMessage, SAME_START_MS };
