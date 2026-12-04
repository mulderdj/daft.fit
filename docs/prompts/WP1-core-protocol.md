# WP1 Kickoff Prompt — Core Schemas & NIP-01 Signing

Paste into a fresh Antigravity or Claude Code session:

```text
Read `docs/INVARIANTS.md`, `docs/specs/M1-public-feed.md`, and `.agent/rules/project-rules.md`.

Implement **WP1 only** (Core schemas, `NormalizedActivity` types, `< 8 KB` manifest size enforcement, deterministic telemetry serialization, and NIP-01 signing/verification). Do not implement FIT parsing, Blossom HTTP calls, IndexedDB, or UI.

Create:
1. `src/adapters/types.ts` — Clean interfaces for `CryptoAdapter`, `CompressionAdapter`, `TransportAdapter`, `BlobStoreAdapter`, and `StorageAdapter`, plus default `webCryptoAdapter` (Web Crypto SHA-256) and `nodeOrWebCompressionAdapter` (gzip/gunzip).
2. `src/protocol/types.ts` — Strict TypeScript types and runtime validators for `NormalizedPoint`, `NormalizedActivity`, `ActivityManifestV1`, `TelemetryBlobV1`, `TrackPoint`, `PrivacyZone`, and `ActivityEvent` (`kind 1301`). Export `MANIFEST_TARGET_BYTES = 4096` and `MANIFEST_MAX_BYTES = 8192`. Enforce explicit `null` (reject `undefined`/`NaN`) and reject unknown `type`/`schema` versions.
3. `src/protocol/telemetry.ts` — `serializeTelemetryV1(blob: TelemetryBlobV1): string` (deterministic exact key order, rounding lat/lon to 5 decimals, alt_m/dist_m to 1 decimal, integer t/pwr_w/hr_bpm/cad_rpm, ascending sort by `t`) and `parseTelemetryV1(json: string): TelemetryBlobV1`.
4. `src/protocol/nostr.ts` — Keypair generation (`generateIdentity`), `createActivityEvent(manifest, secretKey)` (`kind 1301` with `t`, `sport`, and `x` tags; throws a typed error if serialized UTF-8 `content` exceeds `MANIFEST_MAX_BYTES = 8192`), and `verifyActivityEvent(event)` (verifies NIP-01 event ID, BIP-340 Schnorr signature, `kind === 1301`, UTF-8 `content` byte length `<= 8192`, `x` tag matching `manifest.blob.hash`, and schema validity).
5. `tests/wp1.protocol.test.ts` — Vitest suite verifying:
   - Two independent client instances produce and agree on identical event IDs and valid signatures.
   - Tampering with `content`, `tags`, `pubkey`, or `sig` fails verification.
   - Mismatched `x` tag vs `manifest.blob.hash` fails verification.
   - Manifests exceeding 8,192 UTF-8 bytes are rejected by both `createActivityEvent` and `verifyActivityEvent`.
   - Deterministic telemetry serialization produces byte-identical UTF-8 JSON regardless of input key insertion order, and enforces coordinate/metric rounding and `t` ordering.
   - Round-trip `gzip` -> `sha256` -> verify -> `gunzip` -> `parseTelemetryV1` passes.

Run `npx tsc --noEmit` and `npx vitest run`. Report the test results and file summary when green.
```
