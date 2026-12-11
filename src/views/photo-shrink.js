// @ts-check
//
// A photo made small enough for a circle post: at most 1600 px on its long
// side and about 400 KB, as JPEG. Drawn again on a canvas, so nothing of the
// original file goes along: no place, time or camera (EXIF), only pixels.
// Turned upright first, as the camera meant it.
//

const LONG_SIDE = 1600;
const TARGET_BYTES = 400_000;

/** The size to draw at: the long side at most `max`. @param {number} w @param {number} h @param {number} max */
function fit(w, h, max) {
    const k = Math.min(1, max / Math.max(w, h));
    return {w: Math.max(1, Math.round(w * k)), h: Math.max(1, Math.round(h * k))};
}

/**
 * @param {Blob} file a photo the rider picked
 * @returns {Promise<{bytes: Uint8Array, w: number, h: number}>}
 */
async function shrinkPhoto(file) {
    if(!/^image\//.test(file.type)) throw new Error('Not a photo');
    const bitmap = await createImageBitmap(file, {imageOrientation: 'from-image'});
    try {
        // smaller and less sharp until it fits; a photo rarely needs more than two tries
        for(const [max, quality] of /** @type {[number, number][]} */ ([[LONG_SIDE, 0.82], [LONG_SIDE, 0.7], [1280, 0.7], [1024, 0.65], [800, 0.6]])) {
            const {w, h} = fit(bitmap.width, bitmap.height, max);
            const canvas = document.createElement('canvas');
            canvas.width = w;
            canvas.height = h;
            const ctx = /** @type {CanvasRenderingContext2D} */ (canvas.getContext('2d'));
            ctx.drawImage(bitmap, 0, 0, w, h);
            const blob = await new Promise((resolve, reject) => canvas.toBlob(b => (b ? resolve(b) : reject(new Error('The photo could not be read'))), 'image/jpeg', quality));
            if(/** @type {Blob} */ (blob).size <= TARGET_BYTES) return {bytes: new Uint8Array(await /** @type {Blob} */ (blob).arrayBuffer()), w, h};
        }
        throw new Error('The photo is too large');
    } finally {
        bitmap.close();
    }
}

/**
 * Several photos made small, one after the other, at most `max`; a file that is not a photo is left out.
 * @param {Blob[]} files @param {number} [max]
 */
async function shrinkPhotos(files, max = 6) {
    const out = [];
    for(const f of files.filter(x => /^image\//.test(x.type)).slice(0, max)) out.push(await shrinkPhoto(f));
    return out;
}

export { shrinkPhoto, shrinkPhotos, fit };
