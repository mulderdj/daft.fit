// @ts-check
//
// What the Feed's circle section and the circle ride page both need: a shared
// ride's link, its rider and circle, and its figures. Without the charts, so
// the Feed stays light.
//

import { shareCircles } from '../daft-backend/index.js';
import { circlePostCoordinate } from '../daft-protocol/circles.js';
import { models } from '../models/models.js';
import { t, dateLocale } from '../i18n/index.js';
import { fmtDuration } from './training/format.js';

/** @typedef {import('../daft-backend/share-circles.js').CircleRide} CircleRide */
/** @typedef {import('../daft-backend/share-circles.js').CircleNote} CircleNote */

const MILE = 1609.344;
const FOOT = 0.3048;
const PREFIX = 'circle:';

/** The ride's (or note's) id in a link (#ride=circle:…). @param {{circle: string, author: string, post: string}} r */
const circleRideId = (r) => `${PREFIX}${r.circle}:${r.author}:${r.post}`;
/** @param {unknown} id */
const isCircleRide = (id) => typeof id === 'string' && id.startsWith(PREFIX);
/** A ride, or a note (a post that isn't a ride): both open on the ride page. @param {string} id @returns {CircleRide | CircleNote | null} */
const findCircleRide = (id) => [...shareCircles.rides(), ...shareCircles.notes()].find((r) => circleRideId(r) === id) ?? null;
/** @param {CircleRide | CircleNote | null} r @returns {r is CircleNote} */
const isNote = (r) => !!r && 'type' in r;

/** A note's photo, decrypted, as a link for <img>; kept while the app runs. @type {Map<string, Promise<string>>} */
const photos = new Map();
/** @param {{sha256: string, key: string}} photo */
function photoUrl(photo) {
    let url = photos.get(photo.sha256);
    if(!url) {
        url = shareCircles.fetchFile(photo).then(bytes => URL.createObjectURL(new Blob([/** @type {BlobPart} */ (bytes)], {type: 'image/jpeg'})));
        url.catch(() => photos.delete(photo.sha256));
        photos.set(photo.sha256, url);
    }
    return url;
}

const imperial = () => (models.measurement.restore() || models.measurement.default) === 'imperial';
/** @param {number} m */
const fmtDistance = (m) => (imperial() ? `${(m / MILE).toFixed(1)} mi` : `${(m / 1000).toFixed(1)} km`);
/** @param {number} m */
const fmtClimb = (m) => (imperial() ? `${Math.round(m / FOOT)} ft` : `${Math.round(m)} m`);
/** The comments on a ride or note, oldest first. @param {CircleRide | CircleNote} r @param {ReturnType<typeof shareCircles.comments>} [all] */
const commentsOn = (r, all = shareCircles.comments()) => all.get(circlePostCoordinate(r)) ?? [];
/** @param {{by: string, author: string}} r */
const whoOf = (r) => r.by || `${r.author.slice(0, 8)}…${r.author.slice(-4)}`;
/** @param {{circle: string}} r */
const circleOf = (r) => shareCircles.get(r.circle)?.name ?? '';
/** @param {number} ms @param {Intl.DateTimeFormatOptions} opts */
const fmtDate = (ms, opts) => new Date(ms).toLocaleDateString(dateLocale(), opts);

/** What was shared, as [label, value]; fields that weren't shared are left out. @param {CircleRide['summary']} s */
function statsOf(s) {
    /** @type {[string, number | null | undefined, (n: number) => string][]} */
    const all = [
        ['cfeed.distance', s.distanceM || null, fmtDistance],
        ['cfeed.time', s.durationS, fmtDuration],
        ['cfeed.climb', s.elevationGainM || null, fmtClimb],
        ['cfeed.avgPower', s.avgPowerW, n => `${Math.round(n)} W`],
        ['cfeed.np', s.normalizedPowerW, n => `${Math.round(n)} W`],
        ['cfeed.avgHr', s.avgHrBpm, n => `${Math.round(n)} bpm`],
        ['cfeed.maxHr', s.maxHrBpm, n => `${Math.round(n)} bpm`],
        ['cfeed.load', s.tss, n => `${Math.round(n)} TSS`],
    ];
    return all.flatMap(([key, n, fmt]) => (typeof n === 'number' ? [[t(key), fmt(n)]] : []));
}

export { circleRideId, isCircleRide, findCircleRide, isNote, photoUrl, commentsOn, imperial, fmtDistance, fmtClimb, fmtDate, whoOf, circleOf, statsOf };
