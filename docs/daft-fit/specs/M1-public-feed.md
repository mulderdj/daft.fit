# Milestone 1 Specification — Two-Rider Public Activity Feed (Rev. 2)

## Objective & Acceptance Gate
Deliver a local-first, zero-server activity feed verified by one non-mocked two-device acceptance test:
1. **Alice** imports a `.fit` file into `NormalizedActivity`, strips GPS privacy zones locally, gzips and uploads the sanitized telemetry blob to Blossom, and publishes a signed `kind 1301` Nostr event referencing the blob `SHA-256`.
2. **Bob** follows Alice's pubkey on a second client instance, syncs from the relay, verifies Alice's signature and `< 8 KB` manifest size limit, downloads the blob by hash, verifies `SHA-256` locally, decompresses it, and renders the ride with zero leaked private coordinates or metadata.

## Explicitly Deferred (Do Not Implement in M1)
Capacitor Share-Sheet import and NIP-49 key backup (M1.5), private/encrypted rides (DEKs, NIP-44, AES-GCM, epoch keys, MLS), Garmin/Wahoo API connectors, native phone GPS/BLE recording, NIP-06 mnemonics, multi-device delegation/revocation, Blossom BUD-03 server discovery or failover, NIP-65 outbox routing, Negentropy, archive compaction, H3 indexing, segments/leaderboards, Iroh/P2P, Rust/WASM, and binary `.fit` re-encoding.

---

## 1. Ingestion Architecture (Milestone 1: FIT Only)

All ingestion adapters must produce `NormalizedActivity`:
- **FIT adapter (M1):** `parseFit(bytes: Uint8Array) -> NormalizedActivity`
- **Share-Sheet adapter (M1.5):** external `.fit` file intent -> `parseFit()` -> `NormalizedActivity`
- **Provider connectors (M2):** Garmin BYOK / Wahoo PKCE -> `NormalizedActivity`
- **Phone recorder (M3):** persisted GPS + BLE session -> resampled on `finalizing` -> `NormalizedActivity`

```ts
export interface NormalizedPoint {
  timestampMs: number; // UTC milliseconds
  lat: number | null;
  lon: number | null;
  altitudeM: number | null;
  distanceM: number | null;
  powerW: number | null;
  heartRateBpm: number | null;
  cadenceRpm: number | null;
  gpsAccuracyM?: number | null;
}

export interface NormalizedActivity {
  sport: string;
  points: NormalizedPoint[];
  source: {
    kind: "fit" | "phone" | "api";
    provider?: string;
  };
}
```

The shared pure core accepts `NormalizedActivity` and exclusively owns validation, privacy redaction, segment construction, metric recomputation, preview generation, telemetry serialization, compression, hashing, and publishing. `source` metadata is strictly local for diagnostics and must **never** be included in published manifests or telemetry blobs.

---

## 2. Data Contracts

### 2.1 Outer Nostr Event (`kind 1301`)
Sign with `finalizeEvent`, verify with `verifyEvent`:
- `kind`: `1301`
- `created_at`: Unix epoch seconds (integer)
- `tags`:
  - `["t", "activity.v1"]`
  - `["sport", "<sport>"]` (e.g., `"cycling"`)
  - `["x", "<64-char-lowercase-sha256>"]`
- `content`: UTF-8 JSON string of `ActivityManifestV1`.
- **Size Budget (Invariant #7):** Target `< 4096` UTF-8 bytes; **hard limit `<= 8192` UTF-8 bytes** enforced in both `createActivityEvent` and `verifyActivityEvent`.

### 2.2 Inner Manifest (`activity.v1`)
Use explicit units, integers or fixed-precision numbers, and `null` (never `undefined` or `NaN`) for missing fields:

```json
{
  "type": "activity.v1",
  "sport": "cycling",
  "start_time": 1764410400,
  "end_time": 1764418040,
  "duration_s": 7640,
  "distance_m": 64200,
  "elevation_gain_m": 1180,
  "preview": {
    "segments": [
      [[45.37120, 5.62140], [45.37280, 5.62310]]
    ],
    "bbox": [45.35100, 5.61000, 45.41200, 5.68900]
  },
  "extensions": {
    "cycling": {
      "avg_power_w": 205,
      "avg_hr_bpm": 148,
      "avg_cadence_rpm": 86
    }
  },
  "blob": {
    "hash": "7d3f...88e1",
    "size_bytes": 184320,
    "encoding": "gzip",
    "schema": "telemetry.v1",
    "encryption": null
  },
  "privacy": {
    "mode": "public",
    "redacted": true
  }
}
```
- Indoor / no-GPS rides: `preview.segments = []`, `preview.bbox = null`.
- Downsample `preview.segments` per segment via Douglas-Peucker so total points stay under 150 and serialized manifest stays under 4 KB.

### 2.3 Sanitized Telemetry Blob (`telemetry.v1`)
Serialized deterministically, then gzipped before hashing:

```json
{
  "schema": "telemetry.v1",
  "sport": "cycling",
  "start_time": 1764410400,
  "segments": [
    [
      {
        "t": 1764410400,
        "lat": 45.37120,
        "lon": 5.62140,
        "alt_m": 312.5,
        "dist_m": 0.0,
        "pwr_w": 195,
        "hr_bpm": 132,
        "cad_rpm": 84
      }
    ]
  ]
}
```
- **Determinism:** Emit object keys in exact schema order. Convert `timestampMs` to integer Unix seconds (`Math.floor(timestampMs / 1000)`). Round `lat`/`lon` to 5 decimal places, `alt_m`/`dist_m` to 1 decimal place, and `t`/`pwr_w`/`hr_bpm`/`cad_rpm` to integers (or `null`). Sort points ascending by `t`.
- **Hash boundary:** `blob.hash` is the `SHA-256` of the exact gzipped bytes produced at publish time. Receivers verify `SHA-256` on the downloaded bytes before gunzipping. Never expect cross-runtime re-compression to match the original gzip hash.

---

## 3. FIT Parsing & Privacy Redaction
Keep parsing and redaction as separate pure functions:

1. **`parseFit(bytes: Uint8Array): NormalizedActivity`**
   - Decode via `@garmin/fitsdk` (`Stream.fromByteArray`, `Decoder`).
   - Verify `isFIT()` and `checkIntegrity()`; throw typed `FitParseError` on corrupt/truncated inputs.
   - Normalize `record` messages into `NormalizedPoint[]` (`timestampMs` UTC ms, semicircles to WGS84 degrees, meters, watts, bpm, rpm). Ignore unknown/developer messages cleanly.
   - Set `source: { kind: "fit" }`. Never expose raw `file_id.serialNumber`, `user_profile`, or raw `lap`/`session` coordinates downstream.

2. **`redactActivity(activity: NormalizedActivity, zones: PrivacyZone[]): SanitizedActivity`**
   - Drop every point inside any `{ lat, lon, radius_m }` circle (Haversine distance) at start, end, or mid-ride pass-through.
   - Start a new segment in `segments: TrackPoint[][]` whenever consecutive points are cut or GPS drops. Renderers must never bridge across segments.
   - If the activity has no valid GPS points, preserve non-spatial telemetry in one segment (`lat: null, lon: null`).
   - Recompute `start_time`, `end_time`, `duration_s`, `distance_m`, `elevation_gain_m`, sensor averages, `preview.bbox`, and `preview.segments` strictly from surviving points.
   - Strip `activity.source` completely from outputs.

---

## 4. Minimal Blossom Client & Publish State Machine

### Blossom Endpoints (Single Configured Base URL)
- **`PUT {baseUrl}/upload`:**
  - Body: gzipped `telemetry.v1` bytes.
  - Headers:
    - `Content-Type: application/octet-stream`
    - `X-SHA-256: <sha256>`
    - `Authorization: Nostr <standard-base64-encoded-event>` (`kind 24242` signed event with tags `["t", "upload"]`, `["x", "<sha256>"]`, `["expiration", "<now_s + 300>"]`, `["server", "<hostname>"]`).
  - Treat server JSON as untrusted: reject if returned `sha256` differs from locally computed `sha256`.
- **`GET {baseUrl}/{sha256}`:**
  - Download raw bytes, recompute `SHA-256` locally, and throw `HashMismatchError` on mismatch before decompression.

### Publish State Machine (Blob-First, Event-Second)
1. `local`: Persist sanitized manifest + compressed blob in IndexedDB.
2. `blob_uploaded`: Upload to Blossom and verify response `sha256` (on error -> `failed_upload`).
3. `published`: Sign and publish `kind 1301` to configured relays (on error -> `failed_publish`; retry skips blob re-upload).

---

## 5. IndexedDB Schema, Foreground Sync & Diagnostics
Dexie tables:
- `identity`: `{ id: "self", secretKey: Uint8Array, pubkey: string }`
- `config`: `{ id: "default", relays: string[], blossomUrl: string, privacyZones: PrivacyZone[] }`
- `follows`: `{ pubkey: string, alias: string, addedAt: number }`
- `activities`: primary `eventId`; indexes `pubkey`, `startTime`, `publishStatus`; stores full signed Nostr event + parsed manifest + status + `lastError`
- `tombstones`: `{ targetEventId: string, authorPubkey: string, deletionEventId: string, createdAt: number }`
- `blobCache`: `{ sha256: string, bytes: Uint8Array, sizeBytes: number, lastAccessedAt: number }` (100 MB LRU cap)

Foreground sync triggers: app open, manual refresh, `online` event, post-publish. Verify signatures and `< 8 KB` manifest limit on all fetched events; apply `kind 5` tombstones only when `deletion.pubkey === target.pubkey` and signature is valid. Lazy-load telemetry blobs only on detail view open.

Expose `getDiagnostics()` returning configured relays, last sync timestamp/status, last Blossom HTTP status, failed publish queue count, and blob cache byte usage (never containing private keys or provider credentials).

---

## 6. Required Fixtures (`tests/fixtures/`)
1. `ordinary-outdoor.fit` — Outdoor ride with GPS, power, HR, cadence.
2. `privacy-zone-ride.fit` — Ride intersecting a privacy zone (assert zero leaked points, split segments, recomputed timestamps/bbox).
3. `indoor-no-gps.fit` — Trainer ride with zero GPS records.
4. `malformed-truncated.fit` — Corrupt/truncated FIT file (assert `FitParseError`).

---

## 7. Work Packages & Exit Criteria

| WP | Scope | Exit Criterion |
|---|---|---|
| **WP1** | Core schemas (`NormalizedActivity`, `activity.v1`, `telemetry.v1`), `< 8 KB` limit, deterministic serialization, NIP-01 sign/verify | Two independent client instances agree on event ID and signature validity; oversized/invalid payloads rejected |
| **WP2** | FIT parser -> `NormalizedActivity` + segmented privacy redactor + Douglas-Peucker preview | All 4 fixture tests pass; zero leaked coords, `source`, or raw start/end metadata |
| **WP3** | Minimal Blossom client (BUD-11 auth, upload, download, local hash check) | Upload on A, download and verify exact bytes on B; tampered bytes throw `HashMismatchError` |
| **WP4** | Dexie store, blob-first publish state machine, tombstone filter, LRU cache, foreground sync, diagnostics | Restart/reconnect preserves state without duplicates, orphans, or resurrected tombstones |
| **WP5** | **Pre-UI Two-Device E2E Test** against local Docker relay + Blossom | Unmocked Alice -> Bob ride flow passes with verified signature, verified blob hash, and zero privacy leaks |
| **WP6** | Minimal Web UI (clean, no emoticons; functional icons only; live redaction preview + Sync Diagnostics) | Two browser profiles exchange and render a redacted ride with segmented track preview and detail view |
