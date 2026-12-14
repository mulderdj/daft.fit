// @ts-check
//
// A .fit / .gpx / .tcx file the app was opened with ("Open with" or "Share
// to" on Android): a small menu asks whether it is an activity (a ride or run
// done: imported into history, as Training's import button does) or a
// workout (planned: added to the workout library). A .fit workout file's steps
// are read here; anything else goes the way of the library's own upload
// (courses, routes).
//

import { xf } from '../functions.js';
import { db } from '../db.js';
import { t } from '../i18n/index.js';
import { confirmAction } from './confirm.js';
import { importFitFiles, importMessage } from '../training/fit-import.js';
import { workoutFromFit } from '../training/fit-workout.js';

const positive = (/** @type {any} */ x) => (Number(x) > 0 ? Number(x) : undefined);

/** A file's bytes (FileReader where Blob.arrayBuffer is missing). @param {Blob} file @returns {Promise<ArrayBuffer>} */
function bytesOf(file) {
    if(typeof file.arrayBuffer === 'function') return file.arrayBuffer();
    return new Promise((resolve, reject) => {
        const reader = new FileReader();
        reader.onload = () => resolve(/** @type {ArrayBuffer} */ (reader.result));
        reader.onerror = () => reject(reader.error);
        reader.readAsArrayBuffer(file);
    });
}

/** @param {string} text @param {'info' | 'warn'} [tone] */
const toast = (text, tone = 'info') => xf.dispatch('ui:toast', {text, tone, duration: 5000});

/**
 * @param {File} file
 * @param {{choose?: (name: string) => Promise<boolean | 'alt'>}} [deps]
 * @returns {Promise<'activity' | 'workout' | null>} what it was opened as
 */
async function openFile(file, {choose} = {}) {
    const pick = choose ?? (name => confirmAction({
        title: t('open.title'), message: t('open.message', {name}),
        confirmLabel: t('open.activity'), altLabel: t('open.workout'),
    }));
    const answer = await pick(file.name);
    const ftp = positive(db.ftp), weight = positive(db.weight);
    if(answer === true) {
        try {
            const result = await importFitFiles([file], {ftp, weight});
            xf.dispatch('ui:page-set', 'training');
            toast(importMessage(result), result.added.length ? 'info' : 'warn');
        } catch(e) {
            console.warn(':open-file :activity', e);
            toast(t('tp.importFailed'), 'warn');
        }
        return 'activity';
    }
    if(answer === 'alt') {
        const workout = /\.fit$/i.test(file.name) ? workoutFromFit(await bytesOf(file), {ftp, name: file.name}) : null;
        if(workout) {
            xf.dispatch('ui:workout:save', workout);
            toast(t('open.workoutAdded', {name: workout.meta.name}));
        } else {
            xf.dispatch('ui:workout:upload', [file]); // a course or route; tells what it couldn't read
        }
        xf.dispatch('ui:page-set', 'workouts');
        return 'workout';
    }
    return null;
}

/** @param {string} base64 @param {string} name */
function fileFromBase64(base64, name) {
    const bin = atob(base64);
    const bytes = new Uint8Array(bin.length);
    for(let i = 0; i < bin.length; i++) bytes[i] = bin.charCodeAt(i);
    return new File([bytes], name, {type: 'application/octet-stream'});
}

export { openFile, fileFromBase64, bytesOf };
