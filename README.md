# Decentralized Activity Feed

A local-first, user-owned, host-portable fitness activity feed built on **Nostr** (`secp256k1` / BIP-340 Schnorr) and **Blossom** (`SHA-256` content-addressed object storage). All `.fit` parsing, GPS privacy redaction, signing, verification, and encryption run strictly on the client device; relays and Blossom servers act as untrusted, swappable mailboxes for asynchronous delivery.

---

## Implemented Scope

| Track | Deliverables | Key Files | Tests |
|---|---|---|---|
| **Milestone 1 (WP1–WP6)** | Core schemas, `< 8 KB` manifest guard, deterministic `telemetry.v1`, `.fit` -> `NormalizedActivity` parser, segmented Haversine privacy redactor, Blossom BUD-01/02/11 client, Dexie store + blob-first state machine, unmocked Docker E2E gate, and utilitarian browser UI | `src/protocol/{types,telemetry,nostr}.ts`, `src/fit/*`, `src/adapters/{blossom,dexieStorage,nostrTransport}.ts`, `src/app/activityService.ts`, `src/ui/*` | `tests/wp1`–`wp6` |
| **Milestone 1.5 — Track A (Pilot Readiness)** | NIP-49 (`ncryptsec`) encrypted key backup & recovery (`LOG_N = 16`, 64 MiB, NFKC), one-tap `#invite=` onboarding links, and hardened VPS Caddy + allowlisted relay/Blossom deployment stack | `src/protocol/{nip49,invite}.ts`, `deploy/pilot/*` | `tests/wp7.pilot.test.ts` |
| **Milestone 1.5 — Track B (Capacitor Mobile)** | Capacitor 8 wrapper, CORS-free native `CapacitorHttp` fetch adapter for Blossom, OS Share-Sheet `.fit` import (`@capgo/capacitor-share-target` + PWA `launchQueue`), and foreground `appStateChange` sync hooks | `capacitor.config.ts`, `public/manifest.webmanifest`, `src/adapters/{capacitorBridge,capacitorHttp,shareTarget,appLifecycle}.ts`, `mobile/*` | `tests/wp8.mobile.test.ts` |
| **Milestone 2 — Track C (Private Rides)** | Opaque followers-only rides (`activity.enc.v1`), per-ride random AES-256-GCM DEKs, ciphertext-hashed Blossom blobs, NIP-44 v2 `kind 1303` Epoch Broadcast Keys with revocation rotation, zero-cost selective single-ride re-sharing, and NIP-49 multi-device private ride recovery | `src/protocol/{crypto,epochs}.ts`, `docs/specs/M2-private-encryption.md` | `tests/wp9.encryption.test.ts` |
| **Milestone 2.1 — Track D (Security Hardening)** | NIP-59 Gift-Wrapped key grants (`kind 1059`) hiding social-graph metadata, native iOS Keychain / Android Keystore `SecureKeyStorageAdapter` with automatic IndexedDB migration, and GitHub Actions CI (unit + Docker WP5 E2E) | `src/protocol/epochs.ts`, `src/adapters/secureKeyStorage.ts`, `.github/workflows/ci.yml` | `tests/wp10.security.test.ts` |

---

## Quick Start (Local Verification)

This archive is turnkey — all source files, TypeScript/Vite configs, and pre-generated synthetic `.fit` fixtures are already in place.

### 1. Install Dependencies, Typecheck, Unit Tests & Build
```bash
npm install
npm run typecheck
npm test
npm run build
```

> **Re-generating fixtures (optional):** Four synthetic `.fit` fixtures (`ordinary-outdoor.fit`, `privacy-zone-ride.fit`, `indoor-no-gps.fit`, `malformed-truncated.fit`) are included in `tests/fixtures/`. You can regenerate and self-verify them anytime with `npm run fixtures`. Never commit real `.fit` files starting at a real home address.

### 2. Run the Unmocked Two-Device E2E Gate (WP5)
Start the local `nostr-rs-relay` (`ws://localhost:8080`) and `blossom-server` (`http://localhost:3000`) Docker sandbox:

```bash
docker compose -f docker-compose.dev.yml up -d
docker compose -f docker-compose.dev.yml logs -f
```

Run the unmocked Alice -> Bob acceptance test in a second terminal:

```bash
npm run test:e2e
```

### 3. Run the Browser UI Locally
```bash
npm run dev
```

Open two separate browser profiles (e.g., regular window + incognito) at `http://localhost:5173` to test publishing, redaction previews, followers-only encryption, key backup/restore, and syncing end-to-end against your local Docker sandbox.

---

## Deployment & Mobile Guides

* **Pilot VPS Deployment (10–30 Riders):** See [`deploy/pilot/README.md`](deploy/pilot/README.md) for Caddy automatic Let's Encrypt HTTPS/WSS, pubkey-allowlisted `nostr-rs-relay` (`nostr-relay.toml`, whitelisting kinds `1301`, `1303`, `5`, `10002`, `10063`) and `blossom-server` (`blossom.pilot.config.yml`), `#invite=` onboarding, daily volume backups, and GDPR operator erasure.
* **Android & iOS Capacitor 8 Wrapper:** See [`mobile/README.md`](mobile/README.md) for `npx cap add android` / `ios`, Android `ACTION_SEND` / `ACTION_VIEW` `.fit` intent filters (`mobile/android-intent-filter.snippet.xml`), and the iOS Share Extension (`mobile/ios-ShareViewController.swift`).

---

## Architecture & Protocol Documentation

* [`docs/INVARIANTS.md`](docs/INVARIANTS.md) — The seven non-negotiable protocol invariants, ingestion boundary (`NormalizedActivity`), and strict module boundaries.
* [`docs/specs/M1-public-feed.md`](docs/specs/M1-public-feed.md) — Milestone 1 public activity manifest (`activity.v1`), deterministic telemetry (`telemetry.v1`), and privacy-redaction specification.
* [`docs/specs/M2-private-encryption.md`](docs/specs/M2-private-encryption.md) — Milestone 2 opaque followers-only encryption (`activity.enc.v1`), AES-256-GCM blob encryption, NIP-44 v2 `kind 1303` key grants, Epoch Broadcast Key rotation, and selective single-ride re-sharing.
* [`docs/PROJECT_DESCRIPTION.md`](docs/PROJECT_DESCRIPTION.md) — Full architectural blueprint, connectors, rollout roadmap, and GDPR posture.
* [`docs/COST_AND_TOKEN_PLAN.md`](docs/COST_AND_TOKEN_PLAN.md) — Original token budget and calibration worksheet.
* [`docs/prompts/`](docs/prompts/) — Original WP1–WP6 work-package prompts and [`.agent/rules/project-rules.md`](.agent/rules/project-rules.md) / [`CLAUDE.md`](CLAUDE.md) workspace rules.

---

## Operational Notes Before Going Public

1. **Pin container images once verified:** `docker-compose.dev.yml` and `deploy/pilot/docker-compose.pilot.yml` reference `ghcr.io/hzrd149/blossom-server:latest`. Check `docker compose logs blossom` on first startup to verify config schema compatibility (`upload.enabled: true`, `databasePath`, and `publicDomain` matching the BUD-11 `server` tag), then pin an explicit image digest.
2. **NIP-101e `kind 1301` alignment (post-pilot):** On a private allowlisted pilot relay, our JSON `activity.v1` / `activity.enc.v1` `kind 1301` format works cleanly without interference. Before publishing to open public Nostr relays, decide whether to align plaintext public rides with the draft **NIP-101e** workout tag convention (used by RUNSTR and Amethyst) or move to a dedicated kind so public clients do not render raw JSON.
3. **`nostr-tools` signature verification cache:** `nostr-tools` attaches a hidden `verifiedSymbol` property on finalized events. All signature checks (`src/protocol/nostr.ts`, `src/protocol/crypto.ts`, `src/protocol/epochs.ts`, and `src/app/activityService.ts`) verify a freshly constructed plain 7-field event object so shallow copies cannot bypass BIP-340 Schnorr verification.
