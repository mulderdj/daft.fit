import {
  assertValidTelemetryBlobV1,
  ProtocolValidationError,
  TELEMETRY_SCHEMA_VERSION,
  type TelemetryBlobV1,
  type TrackPoint,
} from "./types";

function normalizeZero(value: number): number {
  return Object.is(value, -0) ? 0 : value;
}

function roundDecimal(value: number, decimals: number): number {
  const factor = 10 ** decimals;
  return normalizeZero(Math.round(value * factor) / factor);
}

function roundNullableDecimal(
  value: number | null,
  decimals: number,
): number | null {
  return value === null ? null : roundDecimal(value, decimals);
}

function roundNullableInt(value: number | null): number | null {
  return value === null ? null : normalizeZero(Math.round(value));
}

function canonicalizePoint(point: TrackPoint): TrackPoint {
  // Emit properties in exact schema order for byte-identical JSON output
  return {
    t: normalizeZero(Math.round(point.t)),
    lat: roundNullableDecimal(point.lat, 5),
    lon: roundNullableDecimal(point.lon, 5),
    alt_m: roundNullableDecimal(point.alt_m, 1),
    dist_m: roundNullableDecimal(point.dist_m, 1),
    pwr_w: roundNullableInt(point.pwr_w),
    hr_bpm: roundNullableInt(point.hr_bpm),
    cad_rpm: roundNullableInt(point.cad_rpm),
  };
}

/**
 * Deterministically serializes a TelemetryBlobV1 payload into canonical UTF-8 JSON.
 * - Enforces exact schema key ordering at top level and per TrackPoint.
 * - Rounds lat/lon to 5 decimal places, alt_m/dist_m to 1 decimal place, and
 *   t/pwr_w/hr_bpm/cad_rpm to integers (normalizing -0 to 0).
 * - Sorts points ascending by `t` within each segment.
 */
export function serializeTelemetryV1(blob: TelemetryBlobV1): string {
  assertValidTelemetryBlobV1(blob, "pre-serialize");

  const canonicalSegments: TrackPoint[][] = blob.segments.map((segment) =>
    segment
      .map(canonicalizePoint)
      .sort((a, b) => a.t - b.t),
  );

  const canonicalBlob: TelemetryBlobV1 = {
    schema: TELEMETRY_SCHEMA_VERSION,
    sport: blob.sport,
    start_time: normalizeZero(Math.round(blob.start_time)),
    segments: canonicalSegments,
  };

  return JSON.stringify(canonicalBlob);
}

/**
 * Parses and strictly validates a serialized TelemetryBlobV1 JSON string.
 */
export function parseTelemetryV1(json: string): TelemetryBlobV1 {
  let parsed: unknown;
  try {
    parsed = JSON.parse(json);
  } catch (err) {
    const detail = err instanceof Error ? err.message : String(err);
    throw new ProtocolValidationError(
      "INVALID_JSON",
      `Failed to parse telemetry JSON: ${detail}`,
    );
  }

  assertValidTelemetryBlobV1(parsed, "strict");
  return parsed;
}
