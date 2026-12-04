import type {
  ActivityPreview,
  BoundingBox,
  CoordinatePair,
  TrackPoint,
} from "../protocol/types";

function roundCoord(value: number): number {
  const rounded = Math.round(value * 1e5) / 1e5;
  return Object.is(rounded, -0) ? 0 : rounded;
}

function perpendicularDistance(
  point: CoordinatePair,
  lineStart: CoordinatePair,
  lineEnd: CoordinatePair,
): number {
  const dx = lineEnd[0] - lineStart[0];
  const dy = lineEnd[1] - lineStart[1];
  if (dx === 0 && dy === 0) {
    return Math.hypot(point[0] - lineStart[0], point[1] - lineStart[1]);
  }
  const t =
    ((point[0] - lineStart[0]) * dx + (point[1] - lineStart[1]) * dy) /
    (dx * dx + dy * dy);
  const clampedT = Math.max(0, Math.min(1, t));
  const projX = lineStart[0] + clampedT * dx;
  const projY = lineStart[1] + clampedT * dy;
  return Math.hypot(point[0] - projX, point[1] - projY);
}

function douglasPeucker(
  points: CoordinatePair[],
  epsilon: number,
): CoordinatePair[] {
  if (points.length <= 2) {
    return points.slice();
  }

  const stack: Array<[number, number]> = [[0, points.length - 1]];
  const keep = new Uint8Array(points.length);
  keep[0] = 1;
  keep[points.length - 1] = 1;

  while (stack.length > 0) {
    const [start, end] = stack.pop()!;
    let maxDist = -1;
    let index = start;

    for (let i = start + 1; i < end; i++) {
      const dist = perpendicularDistance(points[i]!, points[start]!, points[end]!);
      if (dist > maxDist) {
        maxDist = dist;
        index = i;
      }
    }

    if (maxDist > epsilon && index !== start && index !== end) {
      keep[index] = 1;
      stack.push([start, index]);
      stack.push([index, end]);
    }
  }

  const out: CoordinatePair[] = [];
  for (let i = 0; i < points.length; i++) {
    if (keep[i] === 1) {
      out.push(points[i]!);
    }
  }
  return out;
}

function simplifyToBudget(
  coords: CoordinatePair[],
  budget: number,
): CoordinatePair[] {
  if (coords.length <= budget) {
    return coords;
  }
  if (budget <= 1) {
    return [coords[0]!];
  }
  if (budget === 2) {
    return [coords[0]!, coords[coords.length - 1]!];
  }

  let low = 0;
  let high = 1.0; // degrees (~111 km)
  let best = [coords[0]!, coords[coords.length - 1]!];

  for (let iter = 0; iter < 32; iter++) {
    const mid = (low + high) / 2;
    const candidate = douglasPeucker(coords, mid);
    if (candidate.length <= budget) {
      best = candidate;
      high = mid;
    } else {
      low = mid;
    }
  }

  return best;
}

function allocateBudgets(lengths: number[], maxTotalPoints: number): number[] {
  const total = lengths.reduce((sum, n) => sum + n, 0);
  if (total <= maxTotalPoints) {
    return lengths.slice();
  }

  const budgets = lengths.map((len) => Math.min(len, len >= 2 ? 2 : 1));
  let allocated = budgets.reduce((sum, n) => sum + n, 0);

  // If even minimum endpoints exceed budget, cap each segment proportionally
  if (allocated >= maxTotalPoints) {
    let remaining = maxTotalPoints;
    return lengths.map((len) => {
      if (remaining <= 0) {
        return 0;
      }
      const take = Math.min(len, Math.min(remaining, len >= 2 && remaining >= 2 ? 2 : 1));
      remaining -= take;
      return take;
    });
  }

  const extraAvailable = maxTotalPoints - allocated;
  const extraCapacity = lengths.reduce(
    (sum, len, i) => sum + Math.max(0, len - budgets[i]!),
    0,
  );

  if (extraCapacity > 0 && extraAvailable > 0) {
    for (let i = 0; i < lengths.length; i++) {
      const cap = Math.max(0, lengths[i]! - budgets[i]!);
      const share = Math.floor((cap / extraCapacity) * extraAvailable);
      budgets[i] = budgets[i]! + share;
      allocated += share;
    }

    // Distribute rounding remainder to segments with remaining capacity
    let remainder = maxTotalPoints - allocated;
    for (let i = 0; i < lengths.length && remainder > 0; i++) {
      if (budgets[i]! < lengths[i]!) {
        budgets[i] = budgets[i]! + 1;
        remainder -= 1;
      }
    }
  }

  return budgets;
}

/**
 * Builds a downsampled segmented preview and bounding box strictly from
 * surviving GPS TrackPoints. Never merges or bridges across segment boundaries.
 */
export function buildPreview(
  segments: TrackPoint[][],
  maxTotalPoints = 150,
): ActivityPreview {
  const gpsSegments: CoordinatePair[][] = [];

  let minLat = Number.POSITIVE_INFINITY;
  let minLon = Number.POSITIVE_INFINITY;
  let maxLat = Number.NEGATIVE_INFINITY;
  let maxLon = Number.NEGATIVE_INFINITY;

  for (const segment of segments) {
    const coords: CoordinatePair[] = [];
    for (const pt of segment) {
      if (pt.lat !== null && pt.lon !== null) {
        const lat = roundCoord(pt.lat);
        const lon = roundCoord(pt.lon);
        coords.push([lat, lon]);
        if (lat < minLat) minLat = lat;
        if (lon < minLon) minLon = lon;
        if (lat > maxLat) maxLat = lat;
        if (lon > maxLon) maxLon = lon;
      }
    }
    if (coords.length > 0) {
      gpsSegments.push(coords);
    }
  }

  if (gpsSegments.length === 0) {
    return {
      segments: [],
      bbox: null,
    };
  }

  const budgets = allocateBudgets(
    gpsSegments.map((s) => s.length),
    Math.max(2, Math.floor(maxTotalPoints)),
  );

  const previewSegments: CoordinatePair[][] = [];
  for (let i = 0; i < gpsSegments.length; i++) {
    const budget = budgets[i]!;
    if (budget <= 0) {
      continue;
    }
    const simplified = simplifyToBudget(gpsSegments[i]!, budget);
    if (simplified.length > 0) {
      previewSegments.push(simplified);
    }
  }

  const bbox: BoundingBox = [
    roundCoord(minLat),
    roundCoord(minLon),
    roundCoord(maxLat),
    roundCoord(maxLon),
  ];

  return {
    segments: previewSegments,
    bbox,
  };
}
