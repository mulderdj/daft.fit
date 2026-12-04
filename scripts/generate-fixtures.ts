import { mkdirSync, writeFileSync } from "node:fs";
import { resolve } from "node:path";
import { Decoder, Encoder, Profile, Stream } from "@garmin/fitsdk";
import type {
  ActivityMesg,
  Mesg,
  Types,
  EventMesg,
  FileIdMesg,
  LapMesg,
  RecordMesg,
  SessionMesg,
  UserProfileMesg,
} from "@garmin/fitsdk";

const OUT_DIR = resolve("tests/fixtures");
mkdirSync(OUT_DIR, { recursive: true });

const DEG_TO_SEMICIRCLES = 2 ** 31 / 180;
const toSemicircles = (deg: number): number => Math.round(deg * DEG_TO_SEMICIRCLES);

// Fictional coordinates around 45.00000, 5.00000 (1e-4 deg lat ≈ 11.11 m)
const BASE_UNIX_S = 1764410400; // 2025-11-29T10:00:00Z

interface SyntheticPoint {
  offsetS: number;
  lat?: number;
  lon?: number;
  altM: number;
  distM: number;
  powerW: number;
  hrBpm: number;
  cadRpm: number;
}

/** Checks a message literal against its specific FIT message type. */
const typedMesg = <T extends Mesg>(mesg: T): Mesg => mesg;

function buildFitBytes(points: SyntheticPoint[], sport: Types.Sport): Uint8Array {
  const encoder = new Encoder();
  const startDate = new Date(BASE_UNIX_S * 1000);
  const last = points[points.length - 1];
  const endDate = new Date((BASE_UNIX_S + last.offsetS) * 1000);

  // Deliberately include sensitive metadata that WP2 must strip
  encoder.onMesg(Profile.MesgNum.FILE_ID, typedMesg<FileIdMesg>({
    type: "activity",
    manufacturer: "development",
    product: 1,
    serialNumber: 999888777,
    timeCreated: startDate,
  }));

  encoder.onMesg(Profile.MesgNum.USER_PROFILE, typedMesg<UserProfileMesg>({
    weight: 72.5,
    restingHeartRate: 48,
  }));

  encoder.onMesg(Profile.MesgNum.EVENT, typedMesg<EventMesg>({
    timestamp: startDate,
    event: "timer",
    eventType: "start",
  }));

  for (const p of points) {
    const rec: RecordMesg = {
      timestamp: new Date((BASE_UNIX_S + p.offsetS) * 1000),
      enhancedAltitude: p.altM,
      distance: p.distM,
      power: p.powerW,
      heartRate: p.hrBpm,
      cadence: p.cadRpm,
    };
    if (p.lat !== undefined && p.lon !== undefined) {
      rec.positionLat = toSemicircles(p.lat);
      rec.positionLong = toSemicircles(p.lon);
    }
    encoder.onMesg(Profile.MesgNum.RECORD, rec);
  }

  encoder.onMesg(Profile.MesgNum.EVENT, typedMesg<EventMesg>({
    timestamp: endDate,
    event: "timer",
    eventType: "stopAll",
  }));

  const first = points[0];
  const lapSessionCoords: Pick<
    LapMesg,
    "startPositionLat" | "startPositionLong" | "endPositionLat" | "endPositionLong"
  > =
    first.lat !== undefined &&
    first.lon !== undefined &&
    last.lat !== undefined &&
    last.lon !== undefined
      ? {
          startPositionLat: toSemicircles(first.lat),
          startPositionLong: toSemicircles(first.lon),
          endPositionLat: toSemicircles(last.lat),
          endPositionLong: toSemicircles(last.lon),
        }
      : {};

  encoder.onMesg(Profile.MesgNum.LAP, typedMesg<LapMesg>({
    timestamp: endDate,
    startTime: startDate,
    totalElapsedTime: last.offsetS,
    totalTimerTime: last.offsetS,
    totalDistance: last.distM,
    ...lapSessionCoords,
  }));

  encoder.onMesg(Profile.MesgNum.SESSION, typedMesg<SessionMesg>({
    timestamp: endDate,
    startTime: startDate,
    sport,
    totalElapsedTime: last.offsetS,
    totalTimerTime: last.offsetS,
    totalDistance: last.distM,
    ...lapSessionCoords,
  }));

  encoder.onMesg(Profile.MesgNum.ACTIVITY, typedMesg<ActivityMesg>({
    timestamp: endDate,
    totalTimerTime: last.offsetS,
    numSessions: 1,
    type: "manual",
  }));

  return encoder.close();
}

function writeAndVerify(filename: string, bytes: Uint8Array, expectValid: boolean): void {
  const fullPath = resolve(OUT_DIR, filename);
  writeFileSync(fullPath, bytes);

  const decoder = new Decoder(Stream.fromByteArray(bytes));
  const ok = decoder.isFIT() && decoder.checkIntegrity();
  if (ok !== expectValid) {
    throw new Error(`Fixture ${filename} verification mismatch: expected valid=${expectValid}, got ${ok}`);
  }
  console.log(`Generated ${filename} (${bytes.byteLength} bytes, valid=${ok})`);
}

// 1. ordinary-outdoor.fit: 120s gentle curve with elevation climb
const ordinaryPoints: SyntheticPoint[] = Array.from({ length: 120 }, (_, i) => ({
  offsetS: i,
  lat: 45.10000 + i * 0.00009,
  lon: 5.10000 + Math.sin(i / 20) * 0.0005,
  altM: 300 + i * 0.4,
  distM: i * 10.0,
  powerW: 200 + (i % 20),
  hrBpm: 140 + Math.floor(i / 10),
  cadRpm: 85 + (i % 5),
}));
const ordinaryBytes = buildFitBytes(ordinaryPoints, "cycling");
writeAndVerify("ordinary-outdoor.fit", ordinaryBytes, true);

// 2. privacy-zone-ride.fit: 161s straight north (45.00000 -> 45.01600, lon 5.00000)
// Designed for 3 test zones:
//   Start zone:    { lat: 45.00000, lon: 5.00000, radius_m: 250 } -> drops i=0..22
//   Mid-ride zone: { lat: 45.00800, lon: 5.00000, radius_m: 220 } -> drops i=61..99
//   End zone:      { lat: 45.01600, lon: 5.00000, radius_m: 250 } -> drops i=138..160
// Leaves exactly 2 surviving segments: i=23..60 and i=100..137.
const privacyPoints: SyntheticPoint[] = Array.from({ length: 161 }, (_, i) => ({
  offsetS: i,
  lat: 45.00000 + i * 0.0001,
  lon: 5.00000,
  altM: 250 + i * 0.5,
  distM: i * 11.11,
  powerW: 210,
  hrBpm: 148,
  cadRpm: 88,
}));
writeAndVerify("privacy-zone-ride.fit", buildFitBytes(privacyPoints, "cycling"), true);

// 3. indoor-no-gps.fit: 90s trainer workout without GPS fields
const indoorPoints: SyntheticPoint[] = Array.from({ length: 90 }, (_, i) => ({
  offsetS: i,
  altM: 0,
  distM: i * 8.5,
  powerW: 220 + (i % 15),
  hrBpm: 150 + Math.floor(i / 15),
  cadRpm: 90,
}));
writeAndVerify("indoor-no-gps.fit", buildFitBytes(indoorPoints, "cycling"), true);

// 4. malformed-truncated.fit: truncated header/payload with broken CRC
const truncated = ordinaryBytes.slice(0, 64);
truncated[truncated.length - 1] ^= 0xff;
writeAndVerify("malformed-truncated.fit", truncated, false);
