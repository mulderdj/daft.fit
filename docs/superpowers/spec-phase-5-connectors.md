# Phase 5: Local-First Garmin Personal API & intervals.icu Connectors

Date: 2026-12-06
Status: active implementation (zero-server, on-device)

## 1. Goals & Constraints

- Restore Garmin Personal API (activities, `.fit` files, daily wellness, LTHR zones) and `intervals.icu` (activities, power curves, daily wellness, two-way planned workouts) directly on the athlete's device with **no central account server**.
- **Zero plaintext secrets at rest:** API keys and short-lived bearer tokens are sealed before storage via platform sealers (`keystore` on Android, `safeStorage` on Electron desktop, non-extractable `AES-GCM` `CryptoKey` in IndexedDB on web). Secrets are never logged, never persisted in plaintext `localStorage`, and wiped from both storage and memory on disconnect or revocation.
- **Deletion & replica isolation:** Deleting a synced external ride locally records its identifier in `ignoredExternalIds` so future pulls skip it, without writing tombstones into `daftfit-replica`.
- **Telemetry & wellness precedence:**
  - Rides deduplicate by `auukiRideId` / `external_id` or `>= 80%` time-window overlap with priority `local trainer .fit > Garmin > imported .fit > intervals.icu`, lending missing metrics, notes, RPE ratings, and plan links to the kept summary.
  - Daily wellness in IndexedDB `wellness` is keyed by `(rider, day)` (`${rider}:${day}`) with strict per-metric precedence: `manual > garmin > intervals`.

## 2. Module Layout

- `src/connectors/vault.js` — Per-rider sealed credential vault (`createConnectorVault`), wrapping `Sealer` instances from `src/storage/key-vault.js`. Stores `{ v: 1, service, meta, sealed: { kind, data } }` and enforces `assertNoPlaintextSecrets`.
- `src/connectors/wellness-store.js` — `upsertWellnessDay` / `upsertWellnessBatch` / `getWellnessDays` over IndexedDB `wellness` keyed by `${rider}:${day}`, enforcing `manual (3) > garmin (2) > intervals (1)` per metric (`hrv`, `restingHr` / `restingHR`, `sleepSeconds` / `sleep` / `sleepScore`, `bodyBattery`, `stress`, `spo2`, `weight`, `vo2max`).
- `src/connectors/garmin.js` — Garmin Personal API client, token exchange (`POST /personalapitoken-service/personal-api/personal-api-key/token`), JWT expiry caching, 28-day wellness pulls, activity search, `.fit`/ZIP extraction, LTHR threshold extraction, and status derivation (`active`, `expiring-soon`, `revoked`, `rate-limited`, `disconnected`).
- `src/connectors/garmin-files.js` — Which Garmin activities miss their `.fit` (`missing`), and keeping a downloaded one (`keep`): bytes in IndexedDB `activity` under the activity's own id with `source: 'garmin-fit'`, figures from the file on its `externalRides` row (power for cycling, pace figures for runs). Every sync fills gaps newest first (25 files in the background, all on **Sync Now**); opening an activity gets its file at once (`ensureRideFile`). `fitStatus: 'none'` marks an activity without a `.fit` at Garmin: asked for again only when opened. `src/training/ride-files.js` keeps these files out of the recorded rides (list, "rides kept", own summaries).
- `src/connectors/transport.js` — `connectorFetch`: the Electron main process (`electron/connector-http.cjs`, two hosts allowed, bodies as bytes) on desktop, `fetch` elsewhere (patched by CapacitorHttp on Android, which streams a GET untouched). A browser tab is subject to CORS.
- `src/connectors/intervals.js` — `intervals.icu` Basic-auth client (`API_KEY:<key>`, `athleteId`), activity + power-curve + wellness pulls, and deterministic two-way workout/plan sync (`external_id = daftfit:<entryId>` / `intervals:<eventId>`, `uid = daftfit-<entryId>`, completion linking via `paired_activity_id` <-> `rideId`).
- `src/connectors/index.js` — Singleton & factory orchestrator (`createConnectorSync`, `connectors`) coordinating startup/background throttling, `429` exponential backoff, `ignoredExternalIds` filtering, and event dispatch (`connectors:status`, `training:changed`).
- `src/views/connectors-settings.js` — Light-DOM `<connectors-settings>` custom element mounted in Settings (`src/index.html`, `src/css/settings.css`) with `en`, `fr`, and `nl` i18n keys.

## 3. Security & Error States

- **Personal-use notice:** Displayed inline in the Garmin connector form ("Personal use only: Garmin Personal API keys are issued for your own account and data on your own device.").
- **Expiry warning (`expiring-soon`):** Surfaced when `expiresOn` is within 7 days (or past due).
- **Revocation (`401`/`403`):** Immediately wipes sealed API key and cached token, sets status to `revoked`, and preserves previously synced rides and wellness data.
- **Rate limits (`429`):** Keeps the whole `Retry-After` (seconds or a date; up to a minute is sat out, longer ends the sync), else exponential backoff (`baseDelayMs * 2^(attempt - 1)`); surfaces `rate-limited` status with retry timestamp, and resumes cleanly on the next run. A background sync that failed waits a minute before the next.
- **Key changes during a sync:** A renewed token is stored, and a refusal counts, only while the key it belongs to is still the stored one, so a wiped key never comes back and a new key is never wiped for the old one. An `intervals.icu` `403` on one optional item says nothing about the key.
- **Deleting a merged ride** deletes every copy of it (recorded here, Garmin, `intervals.icu`) and ignores the external ones from then on.
