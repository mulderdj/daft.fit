# Decentralized Activity Network — Starter Bundle (Rev. 2)

A local-first, infrastructure-independent, sport-agnostic activity sharing application built on **Nostr** (`secp256k1` / BIP-340 Schnorr) and **Blossom** (`SHA-256` content-addressed storage).

## Bundle Contents

```text
.
├── README.md                          # Quick-start setup and workflow guide
├── CLAUDE.md                          # Claude Code rules (imports shared workspace rules)
├── docker-compose.dev.yml             # Local Nostr relay + Blossom server sandbox
├── blossom.config.yml                 # Localhost Blossom config (allows binary uploads)
├── .agent/
│   └── rules/
│       └── project-rules.md           # Antigravity workspace guardrails
├── scripts/
│   └── generate-fixtures.ts           # Synthetic FIT fixture generator (zero real GPS)
└── docs/
    ├── PROJECT_DESCRIPTION.md         # Complete architecture, connectors, rollout, GDPR & scaling blueprint
    ├── INVARIANTS.md                  # Permanent protocol invariants (7 rules) & adapter boundaries
    ├── COST_AND_TOKEN_PLAN.md         # Reconciled token scenarios, pricing & calibration sheet
    ├── specs/
    │   └── M1-public-feed.md          # Milestone 1 spec (NormalizedActivity + two-rider public MVP)
    └── prompts/
        ├── WP1-core-protocol.md       # Schemas, <8 KB limit, deterministic telemetry, NIP-01 sign/verify
        ├── WP2-fit-redaction.md       # FIT -> NormalizedActivity, segmented privacy redactor, previews
        ├── WP3-blossom-client.md      # Minimal BUD-01/02/11 upload, download & SHA-256 verification
        ├── WP4-storage-sync.md        # Dexie store, blob-first state machine, diagnostics, foreground sync
        ├── WP5-e2e-gate.md            # Pre-UI unmocked Alice -> Bob E2E gate
        └── WP6-minimal-ui.md          # Minimal no-emoticon browser UI + redaction preview + diagnostics
```

## Quick Start

### 1. Initialize the TypeScript + Vite Workspace
Extract this archive into your project directory (or scaffold Vite first and copy these files over):

```bash
npm create vite@latest . -- --template vanilla-ts
npm install nostr-tools @garmin/fitsdk dexie
npm install -D vitest fake-indexeddb tsx
```

Ensure `tsconfig.json` enables `"strict": true` and add these scripts to `package.json`:

```json
{
  "scripts": {
    "test": "vitest run",
    "test:e2e": "RUN_E2E=1 vitest run tests/wp5.e2e.test.ts",
    "fixtures": "tsx scripts/generate-fixtures.ts"
  }
}
```

### 2. Generate Synthetic FIT Test Fixtures
Run the fixture generator before starting **WP2** (never commit real `.fit` files starting at a real home address):

```bash
npm run fixtures
```

This creates and self-verifies four deterministic fixtures in `tests/fixtures/`:
- `ordinary-outdoor.fit`
- `privacy-zone-ride.fit`
- `indoor-no-gps.fit`
- `malformed-truncated.fit`

### 3. Start the Local Relay & Blossom Sandbox (Required for WP5)
```bash
docker compose -f docker-compose.dev.yml up -d
docker compose -f docker-compose.dev.yml logs -f
```
- Local Nostr relay: `ws://localhost:8080`
- Local Blossom server: `http://localhost:3000` (configured via `blossom.config.yml` to accept `application/octet-stream` on `localhost`)

### 4. Execute Work Packages (Antigravity or Claude Code)
Run **one fresh agent session per Work Package** to avoid quadratic context replay and premature feature creep:

1. Open a fresh session (or run `/clear` in Claude Code).
2. Paste `docs/prompts/WP1-core-protocol.md`.
3. Verify `npx tsc --noEmit` and `npx vitest run` are green, then commit.
4. Record actual token usage and cost after **WP1** and **WP2** in `docs/COST_AND_TOKEN_PLAN.md` to calibrate remaining work packages.
5. Complete **WP3** through **WP5** (unmocked Alice -> Bob E2E gate) before starting **WP6** (UI).
