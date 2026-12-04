# WP5 Kickoff Prompt — Pre-UI Unmocked Two-Device E2E Gate

Prerequisite: Start the local Docker sandbox first:
```bash
docker compose -f docker-compose.dev.yml up -d
```

Commit WP4, start a fresh session (`/clear`), and paste:

```text
Read `docs/INVARIANTS.md`, `docs/specs/M1-public-feed.md`, and `.agent/rules/project-rules.md`.

Implement **WP5 only** (Pre-UI Unmocked Two-Device E2E Acceptance Test). Do not implement any UI code.

Create:
1. `tests/wp5.e2e.test.ts` — An **unmocked** Vitest E2E suite gated by `process.env.RUN_E2E === "1"` (use `describe.skipIf(process.env.RUN_E2E !== "1")` so normal offline `npx vitest run` stays fast, and add `"test:e2e": "RUN_E2E=1 vitest run tests/wp5.e2e.test.ts"` to `package.json`).
   - Targets configurable endpoints via env vars defaulting to `RELAY_URL=ws://localhost:8080` and `BLOSSOM_URL=http://localhost:3000`.
   - In `beforeAll`, perform a fast reachability check against both endpoints; if unreachable, fail immediately with a clear message instructing to run `docker compose -f docker-compose.dev.yml up -d`.
   - Instantiate two completely independent clients (**Alice** and **Bob**) using real `NostrTransportAdapter`, real `BlossomBlobStore` (real `fetch`), real `DexieStorageAdapter` with distinct random `dbName`s (`fake-indexeddb`), real `webCryptoAdapter`, and real `nodeOrWebCompressionAdapter`. Zero mocks anywhere.
   - Configure Alice with the 3 privacy zones from `tests/fixtures/privacy-zone-ride.fit`:
     `{ lat: 45.00000, lon: 5.00000, radius_m: 250 }`,
     `{ lat: 45.00800, lon: 5.00000, radius_m: 220 }`,
     `{ lat: 45.01600, lon: 5.00000, radius_m: 250 }`.
   - Assert the complete acceptance flow:
     1. **Alice publishes `privacy-zone-ride.fit`:** `importAndPublishFit` transitions cleanly to `published` and returns a verified `kind 1301` event ID and blob `sha256` with serialized `content` under 4 KB.
     2. **Bob syncs feed:** Bob adds Alice's pubkey to `follows`, calls `syncFeed()`, and receives Alice's ride with a valid BIP-340 signature. Verify Bob's `blobCache` does **not** yet contain the blob (lazy loading confirmed).
     3. **Bob loads and verifies telemetry:** Bob calls `loadTelemetryBlob(eventId)`, fetching real gzipped bytes from `http://localhost:3000/{sha256}`, verifying SHA-256 locally, and decompressing `telemetry.v1`.
     4. **Zero-leak privacy verification on Bob's received data:**
        - Zero coordinates in `manifest.preview.segments` or `telemetry.segments` fall inside any of the 3 privacy zones.
        - Exactly 2 segments exist (no bridge line across the mid-ride cut).
        - `start_time === 1764410423` and `end_time === 1764410537`.
        - Neither serialized manifest nor serialized telemetry contains `999888777`, `72.5`, or `"source"`.
     5. **Indoor ride round-trip:** Alice imports and publishes `tests/fixtures/indoor-no-gps.fit`; Bob syncs and loads telemetry; assert `preview.segments` is `[]`, `preview.bbox` is `null`, and power/HR/cadence survive intact.
     6. **Idempotent re-sync & deletion tombstone:** Bob calls `syncFeed()` again -> zero duplicate activities. Alice calls `requestDelete` on the indoor ride -> Bob re-syncs -> indoor ride is hidden from Bob's visible feed.
   - In `afterAll`, cleanly close both `NostrTransportAdapter` pools and both `DexieStorageAdapter` databases so Vitest exits immediately with no hanging handles.

Run `npx tsc --noEmit`, `npx vitest run`, and `npm run test:e2e`. Report results and any real-world Blossom header/MIME adjustments discovered against the live container.
```
