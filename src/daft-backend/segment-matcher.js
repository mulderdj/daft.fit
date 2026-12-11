// @ts-check
//
// Pure GPS segment matching (Challenge Studio Slice 1).
//
//   1. Crosses the start gate within `gateM` (default 25 m) in the segment's
//      direction.
//   2. Follows the segment in order, staying within `corridorM` (default 40 m)
//      for at least `minCoveragePct` (default 90 %) of the segment's length,
//      without skipping across hairpins.
//   3. Crosses the finish gate in the finish direction.
//
// The corridor is the segment's "worm": a band `corridorM` to each side of its
// line. GPS is forgiven twice: after drifting out, the ride is found again
// further along (as far as it could have got, from the distance ridden); and
// between two points far apart (a watch recording every few seconds, a tunnel)
// the stretch counts as ridden when both ends are in the worm and the speed
// between them is a rider's (not a shortcut).
//
// Elapsed time runs from start crossing to finish crossing (interpolated to
// tenths of a second), stops included. When ridden more than once in the same
// activity, the fastest valid pass counts.

import { bearingDeg, decodePolyline, encodePolyline, INLINE_ASSET_MAX_BYTES } from '../daft-protocol/challenges.js';

const EARTH_R = 6371008.8;
const RAD = Math.PI / 180;
const REF_STEP_M = 10;
const TRACK_STEP_M = 5;
const EDGE_EXTRAPOLATE_MAX_S = 5;
// a gap between two points in the worm counts as ridden up to this far, this long, this fast
const GAP_FILL_MAX_M = 200;
const GAP_FILL_MAX_S = 20;
const GAP_FILL_MAX_MPS = 25;

/** @typedef {{lat: number, lon: number}} LatLon */
/** @typedef {{t?: number, lat?: number | null, lon?: number | null}} TrackSample */
/**
 * @typedef {{
 *   elapsedS: number,
 *   startOffsetS: number,
 *   finishOffsetS: number,
 *   coveragePct: number,
 * }} SegmentPass
 */

/** @param {number} x */
const round1 = (x) => Math.round(x * 10) / 10;

/** @param {LatLon} a @param {LatLon} b */
function haversineM(a, b) {
  const dLat = (b.lat - a.lat) * RAD;
  const dLon = (b.lon - a.lon) * RAD;
  const s = Math.sin(dLat / 2) ** 2 + Math.cos(a.lat * RAD) * Math.cos(b.lat * RAD) * Math.sin(dLon / 2) ** 2;
  return 2 * EARTH_R * Math.asin(Math.min(1, Math.sqrt(s)));
}

/**
 * Total length along a track in metres.
 * @param {ReadonlyArray<LatLon>} points
 */
function polylineLengthM(points) {
  let sum = 0;
  for (let i = 1; i < points.length; i++) sum += haversineM(points[i - 1], points[i]);
  return Math.round(sum);
}

/**
 * Thins a dense GPS track using Douglas-Peucker in local metres so an inline
 * polyline stays compact without shifting gates or corners.
 * @param {ReadonlyArray<LatLon>} points
 * @param {number} [toleranceM]
 * @returns {LatLon[]}
 */
function simplifyTrack(points, toleranceM = 2.5) {
  if (points.length <= 2) return [...points];
  const lat0 = points[Math.floor(points.length / 2)].lat;
  const lon0 = points[Math.floor(points.length / 2)].lon;
  const cos0 = Math.cos(lat0 * RAD);
  const xy = points.map((p) => ({
    x: (p.lon - lon0) * RAD * EARTH_R * cos0,
    y: (p.lat - lat0) * RAD * EARTH_R,
  }));
  const keep = new Uint8Array(points.length);
  keep[0] = 1;
  keep[points.length - 1] = 1;
  /** @type {Array<[number, number]>} */
  const stack = [[0, points.length - 1]];
  const tol2 = toleranceM * toleranceM;
  while (stack.length) {
    const [a, b] = /** @type {[number, number]} */ (stack.pop());
    if (b - a <= 1) continue;
    const ax = xy[a].x, ay = xy[a].y;
    const dx = xy[b].x - ax, dy = xy[b].y - ay;
    const len2 = dx * dx + dy * dy;
    let bestD2 = -1, bestIdx = -1;
    for (let i = a + 1; i < b; i++) {
      const px = xy[i].x - ax, py = xy[i].y - ay;
      const u = len2 > 0 ? Math.max(0, Math.min(1, (px * dx + py * dy) / len2)) : 0;
      const ex = px - u * dx, ey = py - u * dy;
      const d2 = ex * ex + ey * ey;
      if (d2 > bestD2) { bestD2 = d2; bestIdx = i; }
    }
    if (bestD2 > tol2 && bestIdx > a) {
      keep[bestIdx] = 1;
      stack.push([a, bestIdx], [bestIdx, b]);
    }
  }
  return points.filter((_, i) => keep[i] === 1);
}

/**
 * Builds segment geometry metadata from a raw track (.gpx / .tcx / .fit).
 * @param {ReadonlyArray<LatLon>} rawPoints
 * @param {{gateM?: number, corridorM?: number, minCoveragePct?: number}} [opts]
 */
function segmentFromTrack(rawPoints, opts = {}) {
  const valid = (rawPoints ?? []).filter(
    (p) => p && Number.isFinite(p.lat) && Number.isFinite(p.lon) && Math.abs(p.lat) <= 90 && Math.abs(p.lon) <= 180 && !(p.lat === 0 && p.lon === 0),
  );
  if (valid.length < 2) throw new Error('Segment needs at least 2 GPS points');
  const lengthM = polylineLengthM(valid);
  if (lengthM < 50) throw new Error('Segment must be at least 50 m long');

  // Measure initial/final bearing over ~15 m so single-point GPS jitter at the start/end doesn't skew the gate
  let secondIdx = 1;
  while (secondIdx < valid.length - 1 && haversineM(valid[0], valid[secondIdx]) < 15) secondIdx++;
  let preLastIdx = valid.length - 2;
  while (preLastIdx > 0 && haversineM(valid[preLastIdx], valid[valid.length - 1]) < 15) preLastIdx--;

  const startBearingDeg = bearingDeg(valid[0], valid[secondIdx]);
  const finishBearingDeg = bearingDeg(valid[preLastIdx], valid[valid.length - 1]);

  let simplified = simplifyTrack(valid, 2.5);
  let polyline = encodePolyline(simplified);
  if (new TextEncoder().encode(polyline).length > INLINE_ASSET_MAX_BYTES) {
    simplified = simplifyTrack(valid, 6);
    polyline = encodePolyline(simplified);
  }
  const utf8Bytes = new TextEncoder().encode(polyline);
  const inline = utf8Bytes.length <= INLINE_ASSET_MAX_BYTES;

  return {
    points: simplified,
    polyline,
    inline,
    assetBytes: inline ? null : utf8Bytes,
    lengthM,
    startBearingDeg,
    finishBearingDeg,
    gateM: opts.gateM ?? 25,
    corridorM: opts.corridorM ?? 40,
    minCoveragePct: opts.minCoveragePct ?? 90,
  };
}

/**
 * Resamples ENU polyline into evenly spaced reference points (~10 m).
 * @param {Array<{x: number, y: number}>} pts
 */
function resampleEnu(pts) {
  /** @type {Array<{x: number, y: number, s: number}>} */
  const out = [{ x: pts[0].x, y: pts[0].y, s: 0 }];
  let total = 0;
  for (let i = 1; i < pts.length; i++) {
    const a = pts[i - 1], b = pts[i];
    const segLen = Math.hypot(b.x - a.x, b.y - a.y);
    if (segLen <= 0) continue;
    const steps = Math.max(1, Math.ceil(segLen / REF_STEP_M));
    for (let k = 1; k <= steps; k++) {
      const f = k / steps;
      out.push({
        x: a.x + f * (b.x - a.x),
        y: a.y + f * (b.y - a.y),
        s: total + f * segLen,
      });
    }
    total += segLen;
  }
  return { ref: out, totalLen: total };
}

/**
 * Checks whether segment A -> B crosses gate G with forward unit normal u.
 * @param {{x: number, y: number, t: number}} a
 * @param {{x: number, y: number, t: number}} b
 * @param {{x: number, y: number}} gate
 * @param {{x: number, y: number}} u
 * @param {number} gateM
 * @param {'normal' | 'start-edge' | 'finish-edge'} [edgeMode]
 * @returns {{t: number, alpha: number, x: number, y: number} | null}
 */
function gateCrossing(a, b, gate, u, gateM, edgeMode = 'normal') {
  const moveDot = (b.x - a.x) * u.x + (b.y - a.y) * u.y;
  if (moveDot <= 0) return null; // wrong direction or stationary
  const pA = (a.x - gate.x) * u.x + (a.y - gate.y) * u.y;
  const pB = (b.x - gate.x) * u.x + (b.y - gate.y) * u.y;

  if (pA <= 0 && pB >= 0 && pB > pA) {
    const alpha = Math.max(0, Math.min(1, -pA / (pB - pA)));
    const cx = a.x + alpha * (b.x - a.x);
    const cy = a.y + alpha * (b.y - a.y);
    if (Math.hypot(cx - gate.x, cy - gate.y) <= gateM) {
      return { t: a.t + alpha * (b.t - a.t), alpha, x: cx, y: cy };
    }
  }

  // Edge tolerance when recording starts right past the start line or stops right before the finish line
  const dt = b.t - a.t;
  const v = dt > 0 ? moveDot / dt : 0;
  if (edgeMode === 'start-edge' && pA > 0 && pA <= gateM * 0.6 && Math.hypot(a.x - gate.x, a.y - gate.y) <= gateM && v >= 0.5) {
    const backS = Math.min(EDGE_EXTRAPOLATE_MAX_S, pA / v);
    return { t: a.t - backS, alpha: 0, x: a.x, y: a.y };
  }
  if (edgeMode === 'finish-edge' && pB < 0 && pB >= -gateM * 0.6 && Math.hypot(b.x - gate.x, b.y - gate.y) <= gateM && v >= 0.5) {
    const fwdS = Math.min(EDGE_EXTRAPOLATE_MAX_S, -pB / v);
    return { t: b.t + fwdS, alpha: 1, x: b.x, y: b.y };
  }
  return null;
}

/** Where a pass first left the worm (metres along it), or null when it never did. @param {Uint8Array} covered */
function firstOut(covered) {
  const r = covered.indexOf(0);
  return r < 0 ? null : r * REF_STEP_M;
}

/**
 * Matches a ride's GPS samples against a segment definition.
 *
 * @param {{
 *   points?: ReadonlyArray<LatLon>,
 *   polyline?: string,
 *   startBearingDeg?: number,
 *   finishBearingDeg?: number,
 *   gateM?: number,
 *   corridorM?: number,
 *   minCoveragePct?: number,
 * }} segment
 * @param {ReadonlyArray<TrackSample>} samples
 * @returns {{matched: boolean, best: SegmentPass | null, passes: SegmentPass[], reason: string | null, coveragePct?: number, leftAtM?: number | null}}
 *   coveragePct, leftAtM: when no pass counted, how much of the worm the best try stayed in, and where it first left it
 */
function matchSegment(segment, samples) {
  const segPts = segment.points ?? (segment.polyline ? decodePolyline(segment.polyline) : null);
  if (!segPts || segPts.length < 2) return { matched: false, best: null, passes: [], reason: 'bad-segment' };

  const fixes = [];
  for (let i = 0; i < (samples?.length ?? 0); i++) {
    const s = samples[i];
    if (!s || !Number.isFinite(s.lat) || !Number.isFinite(s.lon) || (s.lat === 0 && s.lon === 0)) continue;
    const t = Number.isFinite(s.t) ? /** @type {number} */ (s.t) : i;
    fixes.push({ lat: /** @type {number} */ (s.lat), lon: /** @type {number} */ (s.lon), t });
  }
  if (fixes.length < 2) return { matched: false, best: null, passes: [], reason: 'no-gps' };

  const gateM = segment.gateM ?? 25;
  const corridorM = segment.corridorM ?? 40;
  const minCoveragePct = segment.minCoveragePct ?? 90;

  const mid = segPts[Math.floor(segPts.length / 2)];
  const cos0 = Math.cos(mid.lat * RAD);
  /** @param {LatLon} p */
  const toXY = (p) => ({
    x: (p.lon - mid.lon) * RAD * EARTH_R * cos0,
    y: (p.lat - mid.lat) * RAD * EARTH_R,
  });

  const segXY = segPts.map(toXY);
  const { ref, totalLen } = resampleEnu(segXY);
  if (ref.length < 2 || totalLen < 20) return { matched: false, best: null, passes: [], reason: 'bad-segment' };

  const startDeg = segment.startBearingDeg ?? bearingDeg(segPts[0], segPts[1]);
  const finishDeg = segment.finishBearingDeg ?? bearingDeg(segPts[segPts.length - 2], segPts[segPts.length - 1]);
  const uStart = { x: Math.sin(startDeg * RAD), y: Math.cos(startDeg * RAD) };
  const uFinish = { x: Math.sin(finishDeg * RAD), y: Math.cos(finishDeg * RAD) };
  const startGate = ref[0];
  const finishGate = ref[ref.length - 1];

  const trackXY = fixes.map((f) => ({ ...toXY(f), t: f.t }));
  const corridor2 = corridorM * corridorM;
  // Max forward jump across temporary GPS drift without letting hairpin shortcuts skip intermediate sections
  const maxJumpSteps = Math.max(
    Math.ceil((corridorM * 2.5) / REF_STEP_M),
    Math.ceil(Math.min(200, totalLen * 0.14) / REF_STEP_M),
  );
  const finishReadyIdx = Math.max(0, ref.length - 1 - maxJumpSteps);

  /** @type {SegmentPass[]} */
  const passes = [];
  let sawStart = false;
  let bestCoverageFailed = 0;
  /** where the best failed pass first left the worm, metres along it */
  let leftAtM = null;

  let k = 0;
  while (k < trackXY.length - 1) {
    const startHit = gateCrossing(
      trackXY[k],
      trackXY[k + 1],
      startGate,
      uStart,
      gateM,
      k === 0 ? 'start-edge' : 'normal',
    );
    if (!startHit) {
      k++;
      continue;
    }
    sawStart = true;

    const covered = new Uint8Array(ref.length);
    covered[0] = 1;
    let cursor = 0;
    let completedThisPass = false;
    // since the ride was last in the worm: when, and how far it went
    let lastInT = startHit.t;
    let riddenSince = 0;
    let prev = { x: startHit.x, y: startHit.y };

    /** @param {number} px @param {number} py @param {number} t */
    const stepPoint = (px, py, t) => {
      riddenSince += Math.hypot(px - prev.x, py - prev.y);
      prev = { x: px, y: py };
      const hi = Math.min(ref.length - 1, cursor + maxJumpSteps);
      const lo = Math.max(0, cursor - 3);
      // the nearest point of the line in the worm, not the furthest: on switchbacks closer
      // together than the worm is wide, the next leg is within reach near a turn, and jumping
      // to it left the rest of this leg behind (a wide worm failed where a narrow one passed)
      const d2 = (/** @type {number} */ r) => (px - ref[r].x) ** 2 + (py - ref[r].y) ** 2;
      let hitMax = -1, nearest = Infinity;
      for (let r = lo; r <= hi; r++) {
        const d = d2(r);
        if (d <= corridor2 && d < nearest) { nearest = d; hitMax = r; }
      }
      // covered: the stretch of line around it that is in the worm, unbroken (never another leg)
      if (hitMax >= 0) {
        for (let r = hitMax; r >= lo && d2(r) <= corridor2; r--) covered[r] = 1;
        for (let r = hitMax + 1; r <= hi && d2(r) <= corridor2; r++) covered[r] = 1;
      }
      // out of the worm for a while: found again further along, no further than it could have ridden
      if (hitMax < 0) {
        const far = Math.min(ref.length - 1, hi + Math.ceil((riddenSince * 1.25) / REF_STEP_M));
        for (let r = hi + 1; r <= far; r++) {
          const dx = px - ref[r].x, dy = py - ref[r].y;
          if (dx * dx + dy * dy <= corridor2) { covered[r] = 1; hitMax = r; break; }
        }
      }
      if (hitMax < 0) return;
      if (hitMax > cursor + 1) {
        // a gap between two points in the worm: ridden, when short and at a rider's speed
        const alongM = (hitMax - cursor) * REF_STEP_M, dt = Math.max(1, t - lastInT);
        if (alongM <= GAP_FILL_MAX_M && dt <= GAP_FILL_MAX_S && alongM / dt <= GAP_FILL_MAX_MPS) {
          for (let r = cursor; r <= hitMax; r++) covered[r] = 1;
        }
      }
      cursor = Math.max(cursor, hitMax);
      lastInT = t;
      riddenSince = 0;
    };

    for (let j = k; j < trackXY.length - 1; j++) {
      const p0 = j === k ? { x: startHit.x, y: startHit.y, t: startHit.t } : trackXY[j];
      const p1 = trackXY[j + 1];

      // Check finish crossing once the rider has progressed near the end of the segment
      let finishHit = null;
      if (cursor >= finishReadyIdx) {
        finishHit = gateCrossing(
          p0,
          p1,
          finishGate,
          uFinish,
          gateM,
          j === trackXY.length - 2 ? 'finish-edge' : 'normal',
        );
      }

      const endX = finishHit ? finishHit.x : p1.x;
      const endY = finishHit ? finishHit.y : p1.y;
      const segDist = Math.hypot(endX - p0.x, endY - p0.y);
      const endT = finishHit ? finishHit.t : p1.t;
      // points close together: the line between them is ridden; far apart (a bend cut short by a
      // watch recording every few seconds): only the points are, the gap filled in stepPoint
      const subSteps = segDist > corridorM * 1.5 ? 1 : Math.max(1, Math.ceil(segDist / TRACK_STEP_M));
      for (let s = 1; s <= subSteps; s++) {
        const f = s / subSteps;
        stepPoint(p0.x + f * (endX - p0.x), p0.y + f * (endY - p0.y), p0.t + f * (endT - p0.t));
      }

      if (finishHit && finishHit.t > startHit.t) {
        covered[ref.length - 1] = 1;
        let covCount = 0;
        for (let r = 0; r < ref.length; r++) covCount += covered[r];
        const coveragePct = Math.round((covCount / ref.length) * 100);
        if (coveragePct >= minCoveragePct) {
          const startOffsetS = Math.max(0, round1(startHit.t));
          const finishOffsetS = round1(finishHit.t);
          const elapsedS = round1(finishHit.t - startHit.t);
          if (elapsedS >= 1) {
            passes.push({ elapsedS, startOffsetS, finishOffsetS, coveragePct });
            completedThisPass = true;
            k = Math.max(k + 1, j + 1);
          }
        } else if (coveragePct > bestCoverageFailed) {
          bestCoverageFailed = coveragePct;
          leftAtM = firstOut(covered);
        }
        break;
      }

      // If rider U-turns back across the start gate in reverse or starts a fresh forward attempt later, don't block later start crossings
      if (j > k + 2 && cursor < ref.length * 0.5) {
        const reStart = gateCrossing(trackXY[j], trackXY[j + 1], startGate, uStart, gateM, 'normal');
        if (reStart) break;
      }
    }

    if (!completedThisPass) {
      let covCount = 0;
      for (let r = 0; r < ref.length; r++) covCount += covered[r];
      const pct = Math.round((covCount / ref.length) * 100);
      if (pct > bestCoverageFailed) { bestCoverageFailed = pct; leftAtM = firstOut(covered); }
      k++;
    }
  }

  if (!passes.length) {
    return {
      matched: false,
      best: null,
      passes: [],
      reason: !sawStart ? 'missed-start' : bestCoverageFailed > 0 && bestCoverageFailed < minCoveragePct ? 'off-course' : 'missed-finish',
      ...(sawStart ? { coveragePct: bestCoverageFailed, leftAtM } : {}),
    };
  }

  const sorted = [...passes].sort(
    (a, b) => a.elapsedS - b.elapsedS || b.coveragePct - a.coveragePct || a.startOffsetS - b.startOffsetS,
  );
  return { matched: true, best: sorted[0], passes: sorted, reason: null };
}

export { matchSegment, segmentFromTrack, polylineLengthM, simplifyTrack, haversineM };
