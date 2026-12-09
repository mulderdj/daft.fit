// @ts-check
//
// A segment cropped from one of the rider's own activities: the activity's GPS
// fixes as a track measured along the way, and the stretch between two
// distances cut out of it. Pure and offline; the Studio builds the segment
// from the cropped points exactly as from an uploaded file.

import { haversineM } from './segment-matcher.js';

/**
 * @typedef {{lat: number, lon: number, d: number, t: number | null, alt: number | null}} TrackPoint
 */

/**
 * The activity's GPS fixes, with the distance covered at each one (from the fixes,
 * so a watch's own distance stream is not needed).
 * @param {ReadonlyArray<any>} samples
 * @returns {TrackPoint[]}
 */
function trackOf(samples) {
  /** @type {TrackPoint[]} */
  const out = [];
  for (let i = 0; i < (samples?.length ?? 0); i++) {
    const s = samples[i];
    if (!s || !Number.isFinite(s.lat) || !Number.isFinite(s.lon) || (s.lat === 0 && s.lon === 0)) continue;
    const prev = out[out.length - 1];
    const d = prev ? prev.d + haversineM(prev, s) : 0;
    out.push({
      lat: s.lat, lon: s.lon, d,
      t: Number.isFinite(s.t) ? s.t : i,
      alt: Number.isFinite(s.altitude) ? s.altitude : null,
    });
  }
  return out;
}

/** Climb with a little hysteresis, so GPS and barometer noise does not add up. @param {ReadonlyArray<TrackPoint>} pts */
function climbOf(pts) {
  let climb = 0;
  let base = null;
  for (const p of pts) {
    if (p.alt === null) continue;
    if (base === null || base - p.alt >= 3) base = p.alt;          // a real dip: climb counts from there
    else if (p.alt - base >= 3) { climb += p.alt - base; base = p.alt; }
  }
  return Math.round(climb);
}

/**
 * The stretch between two distances along the track.
 * @param {ReadonlyArray<TrackPoint>} track
 * @param {number} fromM
 * @param {number} toM
 * @returns {{points: TrackPoint[], lengthM: number, climbM: number, elapsedS: number | null}}
 */
function cropTrack(track, fromM, toM) {
  const total = track.length ? track[track.length - 1].d : 0;
  const a = Math.max(0, Math.min(fromM, total));
  const b = Math.max(a, Math.min(toM, total));
  const points = track.filter((p) => p.d >= a && p.d <= b);
  const first = points[0];
  const last = points[points.length - 1];
  return {
    points,
    lengthM: first && last ? Math.round(last.d - first.d) : 0,
    climbM: climbOf(points),
    elapsedS: first && last && first.t !== null && last.t !== null ? Math.round(last.t - first.t) : null,
  };
}

/**
 * The stretch's altitude in whole metres at `n` even steps along it, for the segment's
 * profile; null without an altimeter.
 * @param {ReadonlyArray<TrackPoint>} points @param {number} [n]
 * @returns {number[] | null}
 */
function elevationSamples(points, n = 100) {
  const pts = points.filter((p) => p.alt !== null);
  if (pts.length < 2) return null;
  const d0 = pts[0].d, len = pts[pts.length - 1].d - d0;
  if (!(len > 0)) return null;
  const out = [];
  let j = 0;
  for (let i = 0; i < n; i++) {
    const at = d0 + (len * i) / (n - 1);
    while (j < pts.length - 2 && pts[j + 1].d < at) j++;
    const a = pts[j], b = pts[j + 1];
    const f = b.d > a.d ? Math.min(1, Math.max(0, (at - a.d) / (b.d - a.d))) : 0;
    out.push(Math.round(/** @type {number} */ (a.alt) + f * (/** @type {number} */ (b.alt) - /** @type {number} */ (a.alt))));
  }
  return out;
}

export { trackOf, cropTrack, elevationSamples };
