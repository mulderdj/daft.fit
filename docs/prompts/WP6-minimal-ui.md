# WP6 Kickoff Prompt — Minimal Browser UI

Prerequisite: WP5 (`npm run test:e2e`) must be green before starting WP6.
Commit WP5, start a fresh session (`/clear`), and paste:

```text
Read `docs/INVARIANTS.md`, `docs/specs/M1-public-feed.md`, and `.agent/rules/project-rules.md`.

Implement **WP6 only** (Minimal, clean, no-emoticon browser UI wired directly to `ActivityService`). Keep all protocol, redaction, and sync logic inside existing modules—UI files must remain thin view controllers. Do not add CSS frameworks or extra npm packages.

Design rules:
- Clean, technical, high-contrast layout (dark/light via `prefers-color-scheme`).
- Functional inline SVG icons are allowed; never use emoticons or emoji anywhere in copy, labels, or status badges.
- Render GPS tracks with independent `<polyline>` elements per segment inside `<svg>` (never connect across redacted segment gaps).

Create / update:
1. `src/ui/trackSvg.ts` — Pure helper rendering `segments: [number, number][][]` into a scaled SVG with one `<polyline>` per segment and clean aspect-ratio preservation (handles empty/indoor tracks gracefully with a clear "No GPS track" label). Optional overlay for privacy-zone circles in the pre-publish preview.
2. `src/ui/telemetryChart.ts` — Minimal lightweight SVG sparkline/chart rendering elevation, power, and heart-rate traces from verified `TelemetryBlobV1` segments (breaking lines cleanly across segment gaps).
3. `src/ui/app.ts`, `src/styles.css`, and `index.html` — Single-page interface with four focused panels/tabs:
   - **Feed:** Manual "Sync" button, explicit foreground sync on load and `window.addEventListener("online", ...)`, activity cards showing author alias/short pubkey, sport, timestamp, distance, duration, elevation, avg power/HR, segmented SVG preview, verification status badge (`Verified signature`), and retry button if `publishStatus` is `failed_upload` or `failed_publish`.
   - **Import:** Drag-and-drop / file picker for `.fit` files. Calls `previewFitRedaction(bytes)` first to display a **live visual redaction preview** (surviving segments, recomputed distance/duration, active privacy zones count, and explicit public-persistence notice) before the user clicks **Publish**. Shows clear step progress (`Parsing -> Redacting -> Uploading blob -> Publishing event`) and typed error feedback.
   - **Activity Detail View:** Triggered on card click; lazy-loads and verifies the Blossom blob via `loadTelemetryBlob(eventId)`, displays verified `SHA-256` badge, full segmented track SVG, telemetry chart, summary metrics, and an owner-only "Request deletion" button (explicitly labeled as a deletion request—previously synced public copies may persist).
   - **Settings & Diagnostics:**
     - Displays own hex pubkey with copy button.
     - Add/remove followed pubkeys (with optional alias).
     - Configure relay WebSocket URLs (default `ws://localhost:8080`) and Blossom base URL (default `http://localhost:3000`).
     - Add/remove privacy zones (`lat`, `lon`, `radius_m`).
     - **Sync & Connection Diagnostics panel** powered by `getDiagnostics()` with a "Copy report" button (relay list, last sync timestamp/error, last Blossom HTTP status, failed publish queue count, blob cache usage).
4. `src/main.ts` — Boots `DexieStorageAdapter`, `NostrTransportAdapter`, `BlossomBlobStore`, `webCryptoAdapter`, `nodeOrWebCompressionAdapter`, and `ActivityService`, auto-creating an identity on first load and calling `navigator.storage?.persist?.()` best-effort.

Verify:
- Run `npx tsc --noEmit`, `npx vitest run`, and `npm run build`.
- Confirm zero TypeScript errors, zero new dependencies, and zero emoticons in `src/` and `index.html`.
```
