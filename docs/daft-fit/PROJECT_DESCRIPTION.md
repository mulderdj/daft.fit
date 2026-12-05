# Project Description — Open, Decentralized Activity Network (Rev. 2)

> **Status (2026-12-05): partly superseded by the local-first turn.** Phases 1–3 made the app local-first: data lives on the rider's own devices, the account server is gone, and a computer gets a read-only copy from the rider's phone over pinned pairing v2 (see `docs/superpowers/roadmap-2026-11.md`, "Where we are").
>
> - **Superseded:** the operator-run pilot stack as the place riders' data lives. This covers Milestone 1.5's private allowlisted relay + Blossom server, and the Phase 1/Phase 2 controller split in §6.4.
> - **Still in the app:** the identity key, NIP-49 backup and recovery, and the Nostr + Blossom publishing code with the relay/Blossom settings. They are not part of the current daily flow.
> - **Removed:** the server-side connectors (Garmin, intervals.icu).
> - **Superseded by the local-first roadmap:** the server-era Milestones 1–4 (§7) give way to Phases 4–8 in `docs/superpowers/roadmap-2026-11.md`. Private sharing, the public feed and bring-your-own storage (Milestones 2–3) come back as Phase 8, built on the local-first identity and sync engine. Segments (Milestone 4) are not scheduled.

## 1. Executive Summary & Core Thesis

This project is a **local-first, infrastructure-independent social fitness application**—starting with cycling, engineered sport-agnostically from day one—that eliminates the need for a central application backend.

### Decentralization Without Consensus
Traditional blockchains solve global transaction ordering across untrusted parties via consensus. A social fitness feed does not need global ordering; putting 1 Hz GPS, power, and heart-rate files on-chain is slow, bloated, and misaligned with the problem.

What a decentralized Strava-like network actually requires is:
1. **Cryptographic identity:** Users own their keypairs and follow graphs independently of any app operator.
2. **Verifiable data ownership:** Every workout manifest is cryptographically signed by its author, and every telemetry blob is content-addressed by `SHA-256`.
3. **Asynchronous availability:** Because phones and browsers go offline immediately after a workout, untrusted, interchangeable mailboxes (Nostr relays and Blossom/BYOS mirrors) buffer signed events and immutable blobs until followers reconnect.
4. **Local-first execution:** Clients maintain a local SQLite/IndexedDB store, sync only the slice of the network relevant to their social graph, and verify all signatures and hashes independently.

### Hosting Costs vs. Maintenance Costs (Honest Assessment)
"Zero-server" means **infrastructure-independent from the application operator**, not infrastructure-free:
- **What drops to near zero:** Operator hosting bills ($0/month for static frontend hosting at 10 users or 100,000 users), 24/7 database/Ops on-call duty, and central custody of users' raw GPS tracks.
- **What increases:** Client engineering complexity (sync state machines, backwards-compatible parsing of immutable events, defensive handling of messy third-party relays/CORS, and blind remote debugging without central server logs).
- **Operational consequence:** Built-in **Sync & Connection Diagnostics** are a first-class product feature, not an afterthought.

---

## 2. Five-Layer Modular Architecture

| Layer | Responsibility | Milestone 1 Concrete Choice | Future Evolution (M1.5–M4) |
|---|---|---|---|
| **1. Identity & Trust** | Keypairs, signing, verification, follow graph, tombstones | Nostr `secp256k1` (BIP-340 Schnorr) via `nostr-tools` | NIP-49 encrypted backup (`LOG_N = 16`) in M1.5, external signers (NIP-46/NIP-55), M4 trust tiers |
| **2. Event Distribution** | Lightweight manifest pub/sub, deletion requests | Nostr `kind 1301` + `kind 5` over WebSockets | NIP-65 outbox routing, NIP-77 Negentropy reconciliation with `since`/`until` fallback |
| **3. Content Storage** | Immutable telemetry blobs, historical archives | Blossom (`PUT /upload`, `GET /{sha256}`, BUD-11 auth) | BUD-03 mirror lists, `R >= 2` replication, BYOS (Cloudflare R2, S3, WebDAV, home NAS), monthly Zstd archives |
| **4. Computation & Ingestion** | Normalized ingestion, local redaction, spatial discovery | Pure TS `@garmin/fitsdk` -> `NormalizedActivity` -> Haversine redactor | Capacitor Share Sheet (M1.5), Garmin BYOK / Wahoo PKCE (M2), phone GPS/BLE recorder (M3), H3 + segments (M4) |
| **5. Local-First Applications** | Offline persistence, LRU caching, explicit foreground sync, UI | Dexie (IndexedDB), TypeScript, Vite | Svelte/Preact + MapLibre GL JS (OpenFreeMap/PMTiles) + uPlot + Capacitor mobile wrapper |

### Why Path A (Ecosystem-Native TypeScript) Was Locked In
Mixing `Ed25519` + `BLAKE3` + custom CBOR + Rust/WASM + Iroh on top of Nostr and Blossom creates unnecessary translation layers: Blossom addresses blobs strictly by **SHA-256** and authenticates uploads with **secp256k1 Schnorr** `kind 24242` events, while browsers cannot open raw UDP sockets for Iroh hole-punching.

Standardizing on **TypeScript + `secp256k1` + `SHA-256` + Nostr + Blossom** aligns directly with deployed libraries (`nostr-tools`, official `@garmin/fitsdk`, `MapLibre GL JS`, `uPlot`), ships instantly to a test group as a static PWA, and preserves long-term transport/storage independence via thin adapter interfaces (`TransportAdapter`, `BlobStoreAdapter`, `StorageAdapter`, `CryptoAdapter`, `CompressionAdapter`). Heavy compute modules (e.g., M4 dense GPS segment matching) can be swapped to Rust/WASM behind the same interfaces only if measurements justify it.

---

## 3. Seven Non-Negotiable Schema Invariants

Locking seven invariants on day one ensures the data model scales from 10 riders to 1M+ without breaking migrations:

1. **Independent Immutable Events:** No `prev` chain or per-user DAG. Eliminates offline fork conflicts across devices.
2. **Hash-Only Blob References:** Signed manifests reference only the `SHA-256` of exact uploaded bytes—never hardcoded URLs—allowing seamless storage-provider migration.
3. **Versioned Schemas & Crypto Envelopes:** Explicit `"type": "activity.v1"`, `"schema": "telemetry.v1"`, and `"encryption": null | { ... }` fields.
4. **Inline Preview vs. Raw Blob Split:** Feed cards render from downsampled segmented previews inside the manifest; raw 1 Hz blobs (50 KB–2 MB) lazy-load on detail view (~99% feed bandwidth reduction).
5. **Deterministic Inner Telemetry + NIP-01 Outer Signing:** Fixed key order, explicit units/rounding, and ascending timestamps in `telemetry.v1`; preserve full signed Nostr events intact for cross-client verification.
6. **Explicit Deletion & Tombstone Semantics:** Verified local signed tombstones + optional NIP-09 `kind 5` requests applied as a read-time filter so old relays/archives never resurrect deleted activities.
7. **Published Manifest Size Budget:** Target `< 4 KB` serialized UTF-8 `content`; **hard limit `<= 8 KB`** enforced during both signing and verification to protect relay compatibility against feature creep.

---

## 4. Generalized Ingestion Architecture & Connectors

Rather than coupling the core protocol to `.fit` files, every ingestion path converts into a time-aligned, sport-agnostic `NormalizedActivity` (`timestampMs` in UTC milliseconds plus local-only `source: { kind, provider? }` stripped before publication):

```text
FIT Import (M1) ──┐
Share Sheet (M1.5)┼──> NormalizedActivity ──> Shared Core (redact -> preview -> gzip -> SHA-256) ──> Blossom -> Nostr
API Adapters (M2) ┤
Phone Rec. (M3) ──┘
```

**Core Boundary Rule:** Ingestion adapters must never independently redact, sign, or publish.

### 4.1 FIT Parsing & Privacy Redaction
- Never re-encode binary `.fit` files in TypeScript. Keep originals locally; decode `record` messages read-only via `@garmin/fitsdk`, discarding `file_id.serialNumber`, `user_profile`, and raw `lap`/`session` coordinates.
- `redactActivity()` drops points inside configured privacy circles (start, end, or mid-ride pass-through), splits tracks into disconnected `segments: TrackPoint[][]` (renderers must never bridge across redacted gaps), and recomputes `start_time`, `end_time`, `duration_s`, `distance_m`, `elevation_gain_m`, sensor averages, bounding box, and preview polylines strictly from surviving segments.

### 4.2 Device & Cloud Connector Analysis
| Source | Mechanism | Zero-Server Fit | Constraints & Positioning |
|---|---|---|---|
| **Local `.fit` / OS Share Sheet** | File picker (M1) + Capacitor incoming file intent (M1.5) | **Native** | Universal fallback for Garmin, Wahoo, Hammerhead, indoor trainers |
| **Garmin Personal API (BYOK)** | User generates own key in Garmin Connect Web -> 24 h OAuth2 Bearer token; pull-only `.FIT`/JSON | **High (individual use)** | Garmin restricts Personal API to individual use (not commercial multi-user SaaS). Keys expire in 30–365 days and grant read access to all 26 personal endpoints: store strictly in native OS Keychain/Keystore; requires Capacitor native HTTP, browser extension, or local script to bypass browser CORS |
| **Garmin Business API (Starter / Enterprise)** | Organizational OAuth 2.0 PKCE + central webhook server (Starter: free, ~1,000 users, push-only, no backfill; Enterprise: $1,000 entry + negotiated per-MAU fee, Ping/Pull + backfill) | **Clashes with zero-server** | Requires an always-on public HTTPS webhook server, temporarily holds unredacted GPS/tokens centrally, and reintroduces per-MAU scaling bills. Only viable as an optional, separately funded hosted bridge—never part of the core protocol |
| **Wahoo Cloud API** | Standard OAuth 2.0 with PKCE (`confidential = No`); pull `.FIT` from Wahoo CDN | **High** | Requires Developer Portal Sandbox + Production approval; 2 h tokens, single-use refresh tokens, 10-unrevoked-token limit |

### 4.3 Direct Phone Recording Lifecycle (Milestone 3)
Live recording is stateful (`idle | recording | paused | interrupted | finalizing | complete`):
- Persist raw GPS and BLE observations independently to local storage during the ride (a dropped HR sample never invalidates a GPS fix).
- Standard `@capacitor/geolocation` does not provide native background tracking; use a dedicated background geolocation plugin (e.g., `@capgo/background-geolocation`) and prove GPS-only reliability on iOS and Android before adding BLE sensors.
- Resample/merge independent streams into `NormalizedActivity` only during `finalizing`, and **never publish live tracks prior to full-ride privacy redaction**.

---

## 5. Frontend Strategy (PWA -> Capacitor)

- **Milestone 1 (WP6):** Thin vanilla TypeScript + Vite view layer over `ActivityService` with inline SVG segmented previews, live pre-publish redaction preview, activity detail view, and Sync Diagnostics. Zero emoticons; functional SVG icons only; system dark/light theme.
- **Test Group -> Public Release:** Upgrade view components to a lightweight framework (**Svelte 5** or **Preact**), keep inline `<svg>` on feed cards (zero tile requests while scrolling), use **MapLibre GL JS** + **OpenFreeMap** (or static **PMTiles**) for detail maps (`MultiLineString` layers), and **uPlot** (Canvas) for 10,000+ point 1 Hz telemetry charts.
- **Mobile Wrapper:** Ship as a static PWA (Cloudflare Pages / GitHub Pages) for the small test group; wrap the exact Vite bundle in **Capacitor** for public release to unlock OS Share-Sheet `.fit` import, native HTTP (CORS-free BYOK connectors), Keychain/Keystore credential storage, and durable native SQLite (avoiding iOS Safari's 7-day IndexedDB eviction).

---

## 6. Security, Privacy, Availability & GDPR Posture

### 6.1 Key Management & Recovery (Pulled Forward to M1.5)
Single-key browser storage risks permanent identity loss on phone loss or cache clear. Ship **NIP-49 (`ncryptsec`)** encrypted export/import in Milestone 1.5 before opening the 10–30 rider pilot:
- Use `scrypt` work factor **`LOG_N = 16` (64 MiB, ~100 ms)**—safe across mobile Safari and Android WebViews (avoid `LOG_N = 20`, which requires 1 GiB RAM).
- Validate against official NIP-49 NFKC Unicode password and decryption test vectors, plus a real second-device recovery test.
- Call `navigator.storage.persist()` on web startup. Defer complex multi-device delegation PKIs (which fail on backdated timestamps without a global clock) in favor of external Nostr signers (NIP-46/NIP-55).

### 6.2 Staged Cryptography (Milestone 2)
- **Opaque Private Rides:** Encrypt the entire private manifest *and* telemetry blob; hash the **ciphertext** so relays see neither metrics nor plaintext `.fit` hashes.
- **Random Per-Ride DEK (AES-256-GCM via Web Crypto):** Provides key separation, selective single-ride sharing, and zero-cost re-permissioning (re-wrap a 32-byte DEK without re-uploading a 1 MB blob). Note: DEK wrapping does not provide forward secrecy if a wrapping key is compromised.
- **Audience Key Distribution:** Direct per-recipient NIP-44 v2 wrapping for small audiences -> **Epoch Broadcast Keys** ($K_e$) per tier with lazy rotation on unfollow ($O(1)$ publish size; $O(F)$ amortized over unfollows) -> **MLS (Marmot)** strictly for small interactive clubs.

### 6.3 Availability & Replication Policy (Phase 2 / M3)
Content hashing proves byte integrity, not liveness. In Phase 2, formalize a client-side replication policy (not a centralized SLA):
- **Target replication factor:** `R >= 2` independent Blossom mirrors listed in the user's BUD-03 (`kind 10063`) mirror list.
- **Client-controlled mirroring & repair:** Upload to primary + secondary mirrors (or BUD-13 / provider mirroring where supported), and run lightweight `HEAD /<sha256>` health checks inside the Diagnostics view with one-click re-upload from local cache or a surviving mirror if a host drops a file.
- **Three-Tier Storage Economics:** ~45 MB/rider/year (~45 TB/year primary at 1M users) stays sustainable through **Managed Default** (optional paid host), **Community / Club Mirrors**, and **Personal BYOS** (Cloudflare R2, S3, WebDAV, home NAS).

### 6.4 GDPR & Erasure Posture (EU Markets)
Aligned with **EDPB Guidelines 02/2025 (Version 2.0, July 2026)** on decentralized personal data processing:
- Public keys, content hashes, and encrypted telemetry remain personal data whenever linkable to an identifiable rider.
- Because this design rejects an immutable blockchain, cooperating relays (`kind 5`) and Blossom servers (`DELETE /<sha256>`) can perform real server-side erasure; the remaining limitation is only that third-party relays or followers who already copied a *public* ride cannot be compelled to delete local copies.
- **Phase 1 vs. Phase 2 Controller Split:** During the Phase 1 pilot on your allowlisted Docker stack, you operate the infrastructure and can honor full deletion requests directly. In Phase 2, when users run an open-source client against their own chosen relays/BYOS hosts, you hold zero user data; the client UI provides clear pre-publish disclosure about public ride persistence, privacy-by-default geofencing, and M2 encryption for private rides.

---

## 7. Scalability, Rollout & Milestone Roadmap

### Complexity Targets
- Personal feed sync: $O(F + E_{	ext{new}})$ via NIP-65 outbox routing + Negentropy (with `since`/`until` fallback).
- Ride publishing: $O(1)$ manifest payload (`< 4 KB` target / `<= 8 KB` hard limit).
- Historical profiles: Hot relays (30–90 days) + immutable monthly Zstandard archive chunks with tombstone read-time overlays.
- Decentralized segments (M4): **H3** hexagonal cells for spatial discovery; `(segment_cid, time_bucket)` partitioning for effort claims; social leaderboards ($O(F)$) plus independent regional indexers publishing signed Top-$K$ snapshots with Merkle inclusion proofs and tiered verification (Level 0 self-signed -> Level 1 physics plausibility -> Level 2 cross-sensor -> Level 3 hardware attestation).

### Two-Phase Launch & Milestone Sequence
1. **Milestone 1 — Public Feed MVP (Current):** Local `.fit` import -> `NormalizedActivity` -> segmented redaction -> minimal Blossom + Nostr `kind 1301` -> pre-UI unmocked E2E -> minimal browser UI.
2. **Milestone 1.5 — Pilot Readiness (10–30 Riders):** Capacitor Share-Sheet `.fit` import + NIP-49 (`LOG_N = 16`) encrypted key backup/recovery, running on a private pubkey-allowlisted Docker relay + Blossom stack.
3. **Milestone 2 — Private Sharing & Connectors:** Encrypted manifests + AES-256-GCM blobs, NIP-44 wrapping, Epoch Broadcast Keys, optional BYOK Garmin Personal API (native Keychain + Capacitor HTTP), Wahoo OAuth 2.0 PKCE.
4. **Milestone 3 — Public Release, Social & BYOS:** Remove operator server as default public write target; onboard users onto BUD-03 mirrors / BYOS / managed storage; NIP-65 outbox routing + `R >= 2` mirror health checks; mutable kudos/comments; monthly Zstd archive chunks; native phone GPS recording (followed by BLE).
5. **Milestone 4 — Decentralized Segments & Trust Model:** Signed segments, H3 discovery, local GPS track matching, anti-cheat physics audit & trust architecture, federated regional leaderboard indexers.
