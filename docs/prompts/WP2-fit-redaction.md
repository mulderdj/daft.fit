# WP2 Kickoff Prompt — FIT Parser (`NormalizedActivity`) & Segmented Privacy Redactor

Prerequisite: Run `npm run fixtures` (`npx tsx scripts/generate-fixtures.ts`) so all 4 files exist in `tests/fixtures/`.
Commit WP1, start a fresh session (`/clear`), and paste:

```text
Read `docs/INVARIANTS.md`, `docs/specs/M1-public-feed.md`, and `.agent/rules/project-rules.md`.

Implement **WP2 only** (FIT parsing into `NormalizedActivity`, deterministic privacy-zone redaction, and segmented preview generation). Do not implement Blossom HTTP calls, IndexedDB, or UI. Do not import `@garmin/fitsdk` `Encoder` anywhere in `src/`.

Create:
1. `src/fit/errors.ts` — Typed `FitParseError` (for non-FIT headers, failed CRC integrity checks, or empty/unreadable record streams).
2. `src/fit/parseFit.ts` — Pure function `parseFit(bytes: Uint8Array): NormalizedActivity`:
   - Decodes via `@garmin/fitsdk` (`Stream.fromByteArray`, `Decoder`).
   - Validates `decoder.isFIT()` and `decoder.checkIntegrity()`, throwing `FitParseError` on failure.
   - Extracts sport (normalized lowercase string, default `"unknown"` if missing) and normalized `record` messages into `NormalizedPoint[]`: `timestampMs` (UTC epoch milliseconds), `lat`/`lon` (semicircles converted via `raw * (180 / 2 ** 31)` or `null`), `altitudeM` (`enhancedAltitude ?? altitude ?? null`), `distanceM` (`distance ?? null`), `powerW` (`power ?? null`), `heartRateBpm` (`heartRate ?? null`), `cadenceRpm` (`cadence ?? null`).
   - Sets `source: { kind: "fit" }`. Ignores unknown/developer messages cleanly.
   - Explicitly discards `file_id.serialNumber`, `user_profile`, and raw `lap`/`session` start/end coordinates so they never enter `NormalizedActivity`.
3. `src/fit/preview.ts` — Pure Douglas-Peucker downsampler `buildPreview(segments: TrackPoint[][], maxTotalPoints = 150)`:
   - Simplifies each segment independently (never merges across segment boundaries).
   - Computes `bbox: [minLat, minLon, maxLat, maxLon]` strictly from surviving coordinates, or `null` if no GPS points exist.
   - Rounds preview coordinates to 5 decimal places and ensures resulting manifest stays under `MANIFEST_TARGET_BYTES` (4 KB).
4. `src/fit/redactActivity.ts` — Pure function `redactActivity(activity: NormalizedActivity, zones: PrivacyZone[]): SanitizedActivity`:
   - Uses Haversine distance to drop any point falling inside any `{ lat, lon, radius_m }` circle (start, end, or mid-ride pass-through).
   - Converts `timestampMs` to integer Unix seconds (`Math.floor(timestampMs / 1000)`) for `TrackPoint.t`.
   - Splits `segments: TrackPoint[][]` whenever one or more consecutive points are removed or GPS drops. Drops empty segments.
   - If the activity has no valid GPS points at all, preserves all non-spatial points inside a single segment (`lat: null, lon: null`) with `preview: { segments: [], bbox: null }`.
   - Recomputes `start_time`, `end_time`, `duration_s` (sum of per-segment elapsed durations so redacted gaps do not leak), `distance_m` (sum of per-segment distance deltas, never subtracting across a redacted gap), `elevation_gain_m` (sum of positive intra-segment altitude deltas), and cycling averages (`avg_power_w`, `avg_hr_bpm`, `avg_cadence_rpm`) exclusively from surviving points.
   - Strips `activity.source` completely so it never leaks into `telemetry`, `summary`, or `manifest`.
   - Returns `{ telemetry: TelemetryBlobV1, summary, preview, extensions, redacted: boolean }`.
5. `tests/wp2.fit.test.ts` — Vitest suite exercising all 4 fixtures in `tests/fixtures/`:
   - `ordinary-outdoor.fit`: parses into `NormalizedActivity`, redacts cleanly, single segment, preview < 150 points, serialized manifest < 4 KB, serialized `telemetry.v1` passes WP1's `parseTelemetryV1`.
   - `privacy-zone-ride.fit` with the 3 test zones (`{ lat: 45.00000, lon: 5.00000, radius_m: 250 }`, `{ lat: 45.00800, lon: 5.00000, radius_m: 220 }`, `{ lat: 45.01600, lon: 5.00000, radius_m: 250 }`):
     - Zero points in `telemetry.segments` or `preview.segments` fall inside any zone.
     - Exactly 2 surviving segments exist (no bridge line across the mid-ride cut).
     - `start_time` equals `1764410423` and `end_time` equals `1764410537` (raw start/end timestamps do not leak).
     - `preview.bbox` falls strictly outside Zone A and Zone C.
     - `duration_s` and `distance_m` reflect only the two surviving segments, not the redacted gap.
     - Stringified output contains neither `999888777` nor `72.5` nor `"source"` metadata.
   - `indoor-no-gps.fit`: succeeds with 1 segment (`lat: null, lon: null`), non-null power/HR/cadence averages, `preview.segments: []`, `preview.bbox: null`.
   - `malformed-truncated.fit`: throws `FitParseError`.

Run `npx tsc --noEmit` and `npx vitest run`. Report the test results and file summary when green.
```
