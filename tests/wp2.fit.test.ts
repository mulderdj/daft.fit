import { existsSync, readFileSync } from "node:fs";
import { resolve } from "node:path";
import { describe, expect, it } from "vitest";
import { FitParseError } from "../src/fit/errors";
import { parseFit } from "../src/fit/parseFit";
import {
  isInsideAnyPrivacyZone,
  redactActivity,
} from "../src/fit/redactActivity";
import { utf8ByteLength } from "../src/protocol/nostr";
import {
  parseTelemetryV1,
  serializeTelemetryV1,
} from "../src/protocol/telemetry";
import {
  MANIFEST_TARGET_BYTES,
  type ActivityManifestV1,
  type PrivacyZone,
} from "../src/protocol/types";

function loadFixture(filename: string): Uint8Array {
  const fullPath = resolve("tests/fixtures", filename);
  if (!existsSync(fullPath)) {
    throw new Error(
      `Missing fixture "${fullPath}". Generate fixtures first via: npm run fixtures`,
    );
  }
  return new Uint8Array(readFileSync(fullPath));
}

const TEST_ZONES: PrivacyZone[] = [
  { lat: 45.0, lon: 5.0, radius_m: 250 },
  { lat: 45.008, lon: 5.0, radius_m: 220 },
  { lat: 45.016, lon: 5.0, radius_m: 250 },
];

describe("WP2 — FIT Parser (NormalizedActivity) & Segmented Privacy Redactor", () => {
  it("parses ordinary-outdoor.fit cleanly and keeps preview < 150 points and manifest < 4 KB", () => {
    const bytes = loadFixture("ordinary-outdoor.fit");
    const normalized = parseFit(bytes);

    expect(normalized.sport).toBe("cycling");
    expect(normalized.source).toEqual({ kind: "fit" });
    expect(normalized.points).toHaveLength(120);

    const sanitized = redactActivity(normalized, []);
    expect(sanitized.redacted).toBe(false);
    expect(sanitized.telemetry.segments).toHaveLength(1);
    expect(sanitized.telemetry.segments[0]).toHaveLength(120);

    const totalPreviewPoints = sanitized.preview.segments.reduce(
      (sum, seg) => sum + seg.length,
      0,
    );
    expect(totalPreviewPoints).toBeGreaterThan(0);
    expect(totalPreviewPoints).toBeLessThanOrEqual(150);
    expect(sanitized.preview.bbox).not.toBeNull();

    const canonicalTelemetry = serializeTelemetryV1(sanitized.telemetry);
    const parsedBack = parseTelemetryV1(canonicalTelemetry);
    expect(parsedBack.segments[0]).toHaveLength(120);

    const manifest: ActivityManifestV1 = {
      type: "activity.v1",
      sport: sanitized.summary.sport,
      start_time: sanitized.summary.start_time,
      end_time: sanitized.summary.end_time,
      duration_s: sanitized.summary.duration_s,
      distance_m: sanitized.summary.distance_m,
      elevation_gain_m: sanitized.summary.elevation_gain_m,
      preview: sanitized.preview,
      extensions: sanitized.extensions,
      blob: {
        hash: "a".repeat(64),
        size_bytes: canonicalTelemetry.length,
        encoding: "gzip",
        schema: "telemetry.v1",
        encryption: null,
      },
      privacy: {
        mode: "public",
        redacted: sanitized.redacted,
      },
    };
    expect(utf8ByteLength(JSON.stringify(manifest))).toBeLessThan(
      MANIFEST_TARGET_BYTES,
    );
  });

  it("redacts start, mid-ride, and end privacy zones cleanly with zero leaked metadata", () => {
    const bytes = loadFixture("privacy-zone-ride.fit");
    const normalized = parseFit(bytes);
    const sanitized = redactActivity(normalized, TEST_ZONES);

    expect(sanitized.redacted).toBe(true);

    // Exactly 2 surviving segments (i=23..60 and i=100..137), no bridge across mid-ride cut
    expect(sanitized.telemetry.segments).toHaveLength(2);
    expect(sanitized.telemetry.segments[0]).toHaveLength(38);
    expect(sanitized.telemetry.segments[1]).toHaveLength(38);
    expect(sanitized.preview.segments).toHaveLength(2);

    // Zero points inside any privacy zone in telemetry or preview
    for (const seg of sanitized.telemetry.segments) {
      for (const pt of seg) {
        expect(pt.lat).not.toBeNull();
        expect(pt.lon).not.toBeNull();
        expect(isInsideAnyPrivacyZone(pt.lat!, pt.lon!, TEST_ZONES)).toBe(false);
      }
    }
    for (const seg of sanitized.preview.segments) {
      for (const [lat, lon] of seg) {
        expect(isInsideAnyPrivacyZone(lat, lon, TEST_ZONES)).toBe(false);
      }
    }

    // Recomputed start/end timestamps reflect strictly surviving points
    expect(sanitized.summary.start_time).toBe(1764410423);
    expect(sanitized.summary.end_time).toBe(1764410537);

    // Duration and distance exclude the redacted 39-second mid-ride gap
    expect(sanitized.summary.duration_s).toBe(74);
    expect(sanitized.summary.distance_m).toBe(822);
    expect(sanitized.summary.elevation_gain_m).toBe(37);

    // Preview bounding box sits strictly outside Zone A (start) and Zone C (end)
    expect(sanitized.preview.bbox).not.toBeNull();
    const [minLat, minLon, maxLat, maxLon] = sanitized.preview.bbox!;
    expect(isInsideAnyPrivacyZone(minLat, minLon, TEST_ZONES)).toBe(false);
    expect(isInsideAnyPrivacyZone(maxLat, maxLon, TEST_ZONES)).toBe(false);
    expect(minLat).toBeGreaterThan(45.0022);
    expect(maxLat).toBeLessThan(45.0138);

    // Zero leaked serial number (999888777), user weight (72.5), or local source metadata
    const dumped = JSON.stringify(sanitized);
    expect(dumped).not.toContain("999888777");
    expect(dumped).not.toContain("72.5");
    expect(dumped).not.toContain('"source"');
  });

  it("handles indoor-no-gps.fit with single non-spatial segment and preserved metrics", () => {
    const bytes = loadFixture("indoor-no-gps.fit");
    const normalized = parseFit(bytes);
    const sanitized = redactActivity(normalized, TEST_ZONES);

    expect(sanitized.redacted).toBe(false);
    expect(sanitized.telemetry.segments).toHaveLength(1);
    expect(sanitized.telemetry.segments[0]).toHaveLength(90);
    for (const pt of sanitized.telemetry.segments[0]!) {
      expect(pt.lat).toBeNull();
      expect(pt.lon).toBeNull();
    }

    expect(sanitized.preview.segments).toEqual([]);
    expect(sanitized.preview.bbox).toBeNull();
    expect(sanitized.extensions.cycling?.avg_power_w).toBeGreaterThan(200);
    expect(sanitized.extensions.cycling?.avg_hr_bpm).toBeGreaterThan(145);
    expect(sanitized.extensions.cycling?.avg_cadence_rpm).toBe(90);
  });

  it("throws FitParseError on malformed-truncated.fit", () => {
    const bytes = loadFixture("malformed-truncated.fit");
    expect(() => parseFit(bytes)).toThrow(FitParseError);
  });
});
