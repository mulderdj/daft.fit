import {
  assertValidNormalizedActivity,
  assertValidPrivacyZone,
  TELEMETRY_SCHEMA_VERSION,
  type ActivityExtensions,
  type ActivityPreview,
  type NormalizedActivity,
  type NormalizedPoint,
  type PrivacyZone,
  type TelemetryBlobV1,
  type TrackPoint,
} from "../protocol/types";
import { RedactionEmptyError } from "./errors";
import { buildPreview } from "./preview";

const EARTH_RADIUS_M = 6371000;

export interface ActivitySummary {
  sport: string;
  start_time: number;
  end_time: number;
  duration_s: number;
  distance_m: number;
  elevation_gain_m: number;
}

export interface SanitizedActivity {
  telemetry: TelemetryBlobV1;
  summary: ActivitySummary;
  preview: ActivityPreview;
  extensions: ActivityExtensions;
  redacted: boolean;
}

function toRadians(deg: number): number {
  return (deg * Math.PI) / 180;
}

function normalizeZero(value: number): number {
  return Object.is(value, -0) ? 0 : value;
}

function roundNullableDecimal(
  value: number | null,
  decimals: number,
): number | null {
  if (value === null) {
    return null;
  }
  const factor = 10 ** decimals;
  return normalizeZero(Math.round(value * factor) / factor);
}

function roundNullableInt(value: number | null): number | null {
  return value === null ? null : normalizeZero(Math.round(value));
}

export function haversineMeters(
  lat1: number,
  lon1: number,
  lat2: number,
  lon2: number,
): number {
  const phi1 = toRadians(lat1);
  const phi2 = toRadians(lat2);
  const dPhi = toRadians(lat2 - lat1);
  const dLambda = toRadians(lon2 - lon1);

  const a =
    Math.sin(dPhi / 2) ** 2 +
    Math.cos(phi1) * Math.cos(phi2) * Math.sin(dLambda / 2) ** 2;
  const c = 2 * Math.atan2(Math.sqrt(a), Math.sqrt(Math.max(0, 1 - a)));
  return EARTH_RADIUS_M * c;
}

export function isInsideAnyPrivacyZone(
  lat: number,
  lon: number,
  zones: readonly PrivacyZone[],
): boolean {
  for (const zone of zones) {
    if (haversineMeters(lat, lon, zone.lat, zone.lon) <= zone.radius_m) {
      return true;
    }
  }
  return false;
}

function toTrackPoint(point: NormalizedPoint): TrackPoint {
  return {
    t: Math.floor(point.timestampMs / 1000),
    lat: roundNullableDecimal(point.lat, 5),
    lon: roundNullableDecimal(point.lon, 5),
    alt_m: roundNullableDecimal(point.altitudeM, 1),
    dist_m: roundNullableDecimal(point.distanceM, 1),
    pwr_w: roundNullableInt(point.powerW),
    hr_bpm: roundNullableInt(point.heartRateBpm),
    cad_rpm: roundNullableInt(point.cadenceRpm),
  };
}

function computeAverageInt(values: number[]): number | null {
  if (values.length === 0) {
    return null;
  }
  const total = values.reduce((sum, v) => sum + v, 0);
  return Math.round(total / values.length);
}

/**
 * Pure privacy-redaction and metric-recomputation core accepting any
 * NormalizedActivity (FIT, future API connectors, future phone recorder).
 * - Drops all GPS points inside any privacy circle (start, end, or mid-ride).
 * - Splits into disconnected TrackPoint[][] segments across cuts or GPS drops.
 * - Preserves indoor/no-GPS activities as a single non-spatial segment.
 * - Recomputes all summary metrics, averages, bbox, and preview strictly from
 *   surviving segments and strips local-only `activity.source` metadata.
 */
export function redactActivity(
  activity: NormalizedActivity,
  zones: readonly PrivacyZone[],
): SanitizedActivity {
  assertValidNormalizedActivity(activity);
  for (let i = 0; i < zones.length; i++) {
    assertValidPrivacyZone(zones[i], `zones[${i}]`);
  }

  if (activity.points.length === 0) {
    throw new RedactionEmptyError("NormalizedActivity contains zero points");
  }

  const sortedPoints = activity.points
    .slice()
    .sort((a, b) => a.timestampMs - b.timestampMs);

  const hasAnyGps = sortedPoints.some((pt) => pt.lat !== null && pt.lon !== null);

  let segments: TrackPoint[][] = [];
  let redacted = false;

  if (!hasAnyGps) {
    // Indoor / non-GPS activity: keep all non-spatial telemetry in one segment
    segments = [
      sortedPoints.map((pt) => ({
        ...toTrackPoint(pt),
        lat: null,
        lon: null,
      })),
    ];
  } else {
    let currentSegment: TrackPoint[] = [];

    for (const pt of sortedPoints) {
      if (pt.lat === null || pt.lon === null) {
        // GPS dropout splits the track so renderers never bridge across missing fixes
        if (currentSegment.length > 0) {
          segments.push(currentSegment);
          currentSegment = [];
        }
        continue;
      }

      if (isInsideAnyPrivacyZone(pt.lat, pt.lon, zones)) {
        redacted = true;
        if (currentSegment.length > 0) {
          segments.push(currentSegment);
          currentSegment = [];
        }
        continue;
      }

      currentSegment.push(toTrackPoint(pt));
    }

    if (currentSegment.length > 0) {
      segments.push(currentSegment);
    }
  }

  if (segments.length === 0) {
    throw new RedactionEmptyError(
      "All GPS points fell inside configured privacy zones",
    );
  }

  // Recompute all summary metrics strictly from surviving segments
  const firstSegment = segments[0]!;
  const lastSegment = segments[segments.length - 1]!;
  const startTime = firstSegment[0]!.t;
  const endTime = lastSegment[lastSegment.length - 1]!.t;

  let durationS = 0;
  let distanceM = 0;
  let elevationGainM = 0;

  const powerSamples: number[] = [];
  const hrSamples: number[] = [];
  const cadenceSamples: number[] = [];

  for (const seg of segments) {
    if (seg.length === 0) {
      continue;
    }
    durationS += Math.max(0, seg[seg.length - 1]!.t - seg[0]!.t);

    for (let i = 0; i < seg.length; i++) {
      const curr = seg[i]!;
      if (curr.pwr_w !== null) powerSamples.push(curr.pwr_w);
      if (curr.hr_bpm !== null) hrSamples.push(curr.hr_bpm);
      if (curr.cad_rpm !== null) cadenceSamples.push(curr.cad_rpm);

      if (i > 0) {
        const prev = seg[i - 1]!;
        if (curr.dist_m !== null && prev.dist_m !== null) {
          const delta = curr.dist_m - prev.dist_m;
          if (delta > 0) {
            distanceM += delta;
          }
        } else if (
          curr.lat !== null &&
          curr.lon !== null &&
          prev.lat !== null &&
          prev.lon !== null
        ) {
          distanceM += haversineMeters(prev.lat, prev.lon, curr.lat, curr.lon);
        }

        if (curr.alt_m !== null && prev.alt_m !== null) {
          const climb = curr.alt_m - prev.alt_m;
          if (climb > 0) {
            elevationGainM += climb;
          }
        }
      }
    }
  }

  const preview: ActivityPreview = hasAnyGps
    ? buildPreview(segments, 150)
    : { segments: [], bbox: null };

  const extensions: ActivityExtensions = {};
  if (
    activity.sport === "cycling" ||
    powerSamples.length > 0 ||
    hrSamples.length > 0 ||
    cadenceSamples.length > 0
  ) {
    extensions.cycling = {
      avg_power_w: computeAverageInt(powerSamples),
      avg_hr_bpm: computeAverageInt(hrSamples),
      avg_cadence_rpm: computeAverageInt(cadenceSamples),
    };
  }

  const telemetry: TelemetryBlobV1 = {
    schema: TELEMETRY_SCHEMA_VERSION,
    sport: activity.sport,
    start_time: startTime,
    segments,
  };

  return {
    telemetry,
    summary: {
      sport: activity.sport,
      start_time: startTime,
      end_time: endTime,
      duration_s: Math.round(durationS),
      distance_m: Math.round(distanceM),
      elevation_gain_m: Math.round(elevationGainM),
    },
    preview,
    extensions,
    redacted,
  };
}
