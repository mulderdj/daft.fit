# Protocol & Architecture Invariants

Permanent rules across all milestones. Do not violate these invariants without an explicit architecture decision.

## Seven Non-Negotiable Invariants
1. **Independent immutable events:** Activities are standalone signed events. Never add `prev` chains or DAG parent pointers.
2. **Hash-only blob references:** Signed manifests reference only the `SHA-256` hash of the exact uploaded blob bytes. Never embed storage URLs inside signed events.
3. **Versioned schemas and crypto envelopes:** Every manifest (`activity.v1`), telemetry blob (`telemetry.v1`), and future encryption block carries an explicit version/scheme identifier.
4. **Preview vs. raw blob split:** Feed-rendering summaries and downsampled segmented track previews live inline in the manifest. Full time-series tracks live in content-addressed blobs and are lazy-loaded.
5. **Deterministic inner data + NIP-01 outer signing:** Serialize inner telemetry deterministically; rely on NIP-01 (`finalizeEvent` / `verifyEvent`) for outer signature verification and preserve complete signed Nostr events intact in local storage.
6. **Explicit tombstone semantics:** Deletion is modeled as a verified local tombstone (plus optional NIP-09 `kind 5` request). Never assume remote erasure of already-synced public copies.
7. **Published manifest size budget:** Target `< 4 KB` serialized UTF-8 `content` (enforced by preview downsampling); hard limit `< 8 KB` enforced inside both event creation and event verification validators.

## Ingestion Boundary Invariant
- All ingestion sources (FIT files, future API connectors, future phone recorder) must output `NormalizedActivity` using UTC milliseconds (`timestampMs`) and local-only `source` metadata.
- Ingestion adapters must **never** independently implement privacy redaction, manifest construction, signing, or publishing.
- Activity `source` metadata (`kind`, `provider`) and any provider credentials must **never** enter published manifests, telemetry blobs, or diagnostics logs.

## Locked Tech Stack (Milestone 1)
- **Language & Tooling:** TypeScript (`strict: true`), Vite, Vitest
- **Identity & Transport:** Nostr `secp256k1` (BIP-340 Schnorr) via `nostr-tools` v2 (latest 2.26.x)
- **Hashing & Compression:** `SHA-256` (Web Crypto), `gzip` (`CompressionStream` / Node `zlib` behind adapters)
- **Blob Storage:** Blossom (`PUT /upload`, `GET /{sha256}`, BUD-11 `kind 24242` auth)
- **FIT Decoding:** `@garmin/fitsdk` (latest 21.221.x; read-only decoding in `src/`, never re-encode binary `.fit`)
- **Local Persistence:** IndexedDB via `dexie` (`fake-indexeddb` in Vitest)

## Mandatory Module Boundaries
Protocol and domain logic in `src/protocol/` and `src/fit/` must remain pure and platform-agnostic. Isolate all I/O behind thin interfaces in `src/adapters/`:
- `TransportAdapter` (Nostr relay publish/query)
- `BlobStoreAdapter` (Blossom upload/download)
- `StorageAdapter` (IndexedDB persistence)
- `CryptoAdapter` (`sha256` over `Uint8Array`)
- `CompressionAdapter` (`gzip` / `gunzip` over `Uint8Array`)
