import { Decoder, Stream } from "@garmin/fitsdk";
import {
  isRecord,
  type NormalizedActivity,
  type NormalizedPoint,
} from "../protocol/types";
import { FitParseError } from "./errors";

const SEMICIRCLES_TO_DEGREES = 180 / 2 ** 31;
const FIT_SINT32_INVALID = 0x7fffffff;
/** FIT epoch starts 1989-12-31T00:00:00Z (631065600 seconds after Unix epoch). */
const FIT_EPOCH_OFFSET_MS = 631065600 * 1000;

function readFiniteNumber(value: unknown): number | null {
  return typeof value === "number" && Number.isFinite(value) ? value : null;
}

function parseTimestampMs(value: unknown): number | null {
  if (value instanceof Date) {
    const ms = value.getTime();
    return Number.isFinite(ms) ? ms : null;
  }
  if (typeof value === "number" && Number.isFinite(value)) {
    // Handle raw FIT uint32 seconds or Unix epoch seconds/ms defensively
    if (value > 1e12) {
      return Math.round(value);
    }
    if (value > 1e9) {
      return Math.round(value * 1000);
    }
    if (value >= 0) {
      return Math.round(value * 1000 + FIT_EPOCH_OFFSET_MS);
    }
  }
  return null;
}

function parseSemicircleCoordinate(
  raw: unknown,
  minDeg: number,
  maxDeg: number,
): number | null {
  const num = readFiniteNumber(raw);
  if (num === null) {
    return null;
  }
  if (Math.abs(num) >= FIT_SINT32_INVALID) {
    return null;
  }
  const deg = num * SEMICIRCLES_TO_DEGREES;
  if (!Number.isFinite(deg) || deg < minDeg || deg > maxDeg) {
    return null;
  }
  return deg;
}

function extractSport(messages: Record<string, unknown>): string {
  const candidateLists = [messages.sessionMesgs, messages.sportMesgs];
  for (const list of candidateLists) {
    if (!Array.isArray(list)) {
      continue;
    }
    for (const mesg of list) {
      if (!isRecord(mesg)) {
        continue;
      }
      if (typeof mesg.sport === "string" && mesg.sport.trim().length > 0) {
        return mesg.sport.trim().toLowerCase();
      }
    }
  }
  return "unknown";
}

/**
 * Pure read-only FIT decoder producing a sport-agnostic NormalizedActivity.
 * Explicitly discards file_id.serialNumber, user_profile, and raw lap/session
 * coordinates so sensitive device/biometric/location metadata never enters
 * downstream processing.
 */
export function parseFit(bytes: Uint8Array): NormalizedActivity {
  if (bytes.byteLength === 0) {
    throw new FitParseError("EMPTY_INPUT", "FIT input buffer is empty");
  }

  let isFit = false;
  let integrityOk = false;
  try {
    const checkDecoder = new Decoder(Stream.fromByteArray(bytes));
    isFit = checkDecoder.isFIT();
    if (isFit) {
      integrityOk = checkDecoder.checkIntegrity();
    }
  } catch (err) {
    const detail = err instanceof Error ? err.message : String(err);
    throw new FitParseError(
      "DECODE_FAILED",
      `Failed while inspecting FIT header/CRC: ${detail}`,
    );
  }

  if (!isFit) {
    throw new FitParseError("NOT_FIT", "Input bytes are not a valid FIT file");
  }
  if (!integrityOk) {
    throw new FitParseError(
      "INTEGRITY_FAILED",
      "FIT file failed CRC integrity check",
    );
  }

  let decoded: { messages: unknown; errors: unknown[] };
  try {
    const readDecoder = new Decoder(Stream.fromByteArray(bytes));
    decoded = readDecoder.read({
      applyScaleAndOffset: true,
      expandSubFields: true,
      expandComponents: true,
      convertTypesToStrings: true,
      convertDateTimesToDates: true,
      mergeHeartRates: true,
    });
  } catch (err) {
    const detail = err instanceof Error ? err.message : String(err);
    throw new FitParseError("DECODE_FAILED", `FIT decode threw error: ${detail}`);
  }

  if (Array.isArray(decoded.errors) && decoded.errors.length > 0) {
    const first = decoded.errors[0];
    const detail = first instanceof Error ? first.message : String(first);
    throw new FitParseError(
      "DECODE_FAILED",
      `FIT decoder reported errors: ${detail}`,
    );
  }

  if (!isRecord(decoded.messages)) {
    throw new FitParseError("DECODE_FAILED", "FIT decoder returned invalid messages object");
  }

  const recordMesgs = decoded.messages.recordMesgs;
  if (!Array.isArray(recordMesgs) || recordMesgs.length === 0) {
    throw new FitParseError("NO_RECORDS", "FIT file contains no record messages");
  }

  const points: NormalizedPoint[] = [];

  for (const rawRecord of recordMesgs) {
    if (!isRecord(rawRecord)) {
      continue;
    }

    const timestampMs = parseTimestampMs(rawRecord.timestamp);
    if (timestampMs === null) {
      continue;
    }

    let lat = parseSemicircleCoordinate(rawRecord.positionLat, -90, 90);
    let lon = parseSemicircleCoordinate(rawRecord.positionLong, -180, 180);
    if (lat === null || lon === null) {
      lat = null;
      lon = null;
    }

    const altitudeM =
      readFiniteNumber(rawRecord.enhancedAltitude) ??
      readFiniteNumber(rawRecord.altitude);
    const distanceM = readFiniteNumber(rawRecord.distance);
    const powerW = readFiniteNumber(rawRecord.power);
    const heartRateBpm = readFiniteNumber(rawRecord.heartRate);
    const cadenceRpm = readFiniteNumber(rawRecord.cadence);

    points.push({
      timestampMs,
      lat,
      lon,
      altitudeM,
      distanceM,
      powerW,
      heartRateBpm,
      cadenceRpm,
    });
  }

  if (points.length === 0) {
    throw new FitParseError(
      "NO_RECORDS",
      "FIT file contains no valid timestamped record messages",
    );
  }

  points.sort((a, b) => a.timestampMs - b.timestampMs);

  return {
    sport: extractSport(decoded.messages),
    points,
    source: {
      kind: "fit",
    },
  };
}
