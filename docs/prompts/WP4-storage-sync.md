# WP4 Kickoff Prompt — Dexie Store, Publish State Machine, Diagnostics & Sync

Commit WP3, start a fresh session (`/clear`), and paste:

```text
Read `docs/INVARIANTS.md`, `docs/specs/M1-public-feed.md`, and `.agent/rules/project-rules.md`.

Implement **WP4 only** (IndexedDB persistence via Dexie, blob-first publish state machine, tombstone filtering, LRU blob cache, foreground Nostr sync, redaction preview helper, and Sync Diagnostics). Do not build UI or live-Docker E2E tests yet.

Create:
1. `src/adapters/dexieStorage.ts` — Implement `StorageAdapter` as `DexieStorageAdapter`:
   - Constructor accepts `{ dbName?: string; maxBlobCacheBytes?: number }` (default `dbName = "activity-feed-m1"`, `maxBlobCacheBytes = 100 * 1024 * 1024`). Configurable `dbName` is required so two independent clients (Alice & Bob) can run side-by-side in tests.
   - Tables matching `M1-public-feed.md`: `identity`, `config`, `follows`, `activities`, `tombstones`, `blobCache`.
   - Enforce LRU eviction in `putCachedBlob`: update `lastAccessedAt` on reads (`getCachedBlob`) and evict least-recently-used blobs whenever total cached bytes exceed `maxBlobCacheBytes` (skip caching single blobs larger than `maxBlobCacheBytes`).
   - Provide a `close()` method for clean test teardown.
2. `src/adapters/nostrTransport.ts` — Implement `TransportAdapter` as `NostrTransportAdapter` wrapping `nostr-tools` `SimplePool`:
   - `publish(relays, event)`: resolves when at least one relay accepts (`Promise.any`), throwing an aggregated error only if all configured relays fail.
   - `queryActivities(relays, authors, since?)`: queries `kind 1301` events via `pool.querySync`.
   - `queryDeletions(relays, authors, since?)`: queries `kind 5` events via `pool.querySync`.
   - `close(relays)`: cleanly closes WebSocket connections so Vitest does not hang.
3. `src/app/activityService.ts` — Core local-first coordinator taking injected `{ storage, transport, blobStore, crypto, compression }`:
   - `previewFitRedaction(fitBytes: Uint8Array)`: pure preview helper running `parseFit` -> `redactActivity` against stored `config.privacyZones` without uploading or persisting (for WP6 live redaction confirmation).
   - `publishNormalizedActivity(activity: NormalizedActivity)`:
     - Runs `redactActivity` -> `serializeTelemetryV1` -> `compression.gzip` -> `crypto.sha256` -> builds `ActivityManifestV1` -> signs `kind 1301` event.
     - Enforces **blob-first, event-second**:
       1. Save local record (`status: "local"`) + cache compressed blob locally.
       2. Upload to Blossom -> update `status: "blob_uploaded"` (on failure -> `status: "failed_upload"`, store `lastError`, rethrow).
       3. Publish signed `kind 1301` to relays -> update `status: "published"` (on failure -> `status: "failed_publish"`, store `lastError`, rethrow).
   - `importAndPublishFit(fitBytes: Uint8Array)`: thin wrapper calling `parseFit(fitBytes)` -> `publishNormalizedActivity(activity)`.
   - `retryPublish(eventId: string)`:
     - If `failed_upload` or `local`, uploads cached blob then publishes event.
     - If `failed_publish` or `blob_uploaded`, skips Blossom upload and only publishes the already-signed Nostr event.
   - `syncFeed()`:
     - Queries `kind 1301` and `kind 5` for `[selfPubkey, ...follows]`.
     - Verifies every `kind 1301` via WP1 `verifyActivityEvent` (silently skips invalid signatures, schemas, or `> 8 KB` manifests).
     - Verifies every `kind 5` signature and applies tombstone only when `deletion.pubkey === target.pubkey`.
     - Deduplicates by `event.id`; never auto-downloads blobs during `syncFeed`.
   - `loadTelemetryBlob(eventId: string): Promise<TelemetryBlobV1>`:
     - Checks `blobCache` first; on cache miss, downloads from `blobStore.download(manifest.blob.hash)`, stores in `blobCache`, gunzips, and parses via `parseTelemetryV1`.
   - `requestDelete(eventId: string)`:
     - Verifies ownership, signs a `kind 5` event referencing `["e", eventId]`, stores local tombstone immediately, and best-effort publishes `kind 5` to relays.
   - `getDiagnostics()`:
     - Returns a safe, copyable diagnostic snapshot (`relays`, `blossomUrl`, `lastSyncAt`, `lastSyncError`, `lastBlossomStatus`, `failedPublishCount`, `blobCacheBytes`, `blobCacheCount`) containing zero private keys or credentials.
4. `tests/wp4.sync.test.ts` — Vitest suite using `fake-indexeddb` and in-memory mock `TransportAdapter` / `BlobStoreAdapter`:
   - Blob-first failure recovery: simulate relay failure after Blossom upload -> assert status is `failed_publish` -> call `retryPublish` -> assert Blossom `upload` call count stays `1` and status becomes `published`.
   - Failed Blossom upload leaves zero events published to relays and sets `failed_upload`.
   - Restart persistence: close and reopen `DexieStorageAdapter` on the same `dbName` -> identity, follows, activities, tombstones, and blob cache survive with zero duplicates after re-sync.
   - Tombstone enforcement: valid author `kind 5` hides activity even when relays re-serve the original `kind 1301`; forged `kind 5` from a different pubkey is ignored.
   - LRU blob cache: with a small byte cap (e.g. 1,000 bytes), inserting blobs triggers eviction of the least-recently-used entry while preserving recently accessed entries.
   - Lazy loading: `syncFeed()` never calls `blobStore.download`; `loadTelemetryBlob()` fetches once and serves subsequent calls from cache.
   - `getDiagnostics()` reflects accurate counts and never leaks secret key material.

Run `npx tsc --noEmit` and `npx vitest run`. Report test results and file summary when green.
```
