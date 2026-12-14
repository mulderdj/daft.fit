// @ts-check
//
// Activity import on the Training page (.fit, and .gpx / .tcx recordings):
// rides intervals.icu can't provide (Strava-sourced, or Garmin's when its
// API access is blocked). Each readable activity becomes a ride summary with
// id fit-<start>, kept with the external rides and sent to the account; the
// file itself is not kept.
//

import { history, toDataView } from './history.js';
import { fitToSamplesAsync } from '../workers/crypto-client.js';
import { activityFromTrack } from './track-activity.js';
import { rideSummary } from './summary.js';
import { t } from '../i18n/index.js';

const SAME_START_MS = 120000; // a ride already there that started within 2 min is the same ride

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

async function importFitFiles(files = [], {ftp = undefined, weight = undefined} = {}) {
    const added = [], skipped = [], unreadable = [];
    const starts = (await history.summaries()).map(s => Number(s.start)).filter(Number.isFinite);

    for(const file of files) {
        let read;
        try {
            read = /\.(gpx|tcx)$/i.test(file.name ?? '')
                ? activityFromTrack(await textOf(file), file.name)
                : await fitToSamplesAsync(await toDataView(file));
        } catch(e) {
            read = null;
        }
        if(!read || read.samples.length === 0 || !Number.isFinite(read.start)) {
            unreadable.push(file.name);
            continue;
        }
        if(starts.some(s => Math.abs(s - read.start) < SAME_START_MS)) {
            skipped.push(file.name);
            continue;
        }
        const s = rideSummary(read.samples, {
            id: `fit-${read.start}`, start: read.start, name: baseName(file.name), workoutId: null,
            ftp: read.ftp ?? ftp, weight, distance: read.distance,
        });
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
