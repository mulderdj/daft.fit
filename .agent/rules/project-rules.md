# Workspace Rules

1. **Always obey `docs/INVARIANTS.md` and `docs/specs/M1-public-feed.md`.**
2. **Scope strictly to the active Work Package.** Never implement deferred Milestone 1.5–4 features (Capacitor plugins, NIP-49 backup, encryption/DEKs, Garmin/Wahoo connectors, phone recording, NIP-65, BUD-03, Negentropy, H3, segments, Iroh, Rust/WASM).
3. **Locked dependencies only.** Do not add npm packages outside `nostr-tools`, `@garmin/fitsdk`, `dexie`, `vitest`, `fake-indexeddb`, `tsx`, and Vite/TypeScript tooling without explicit user approval.
4. **TypeScript strictness.** Keep `strict: true`, avoid `any`, and return typed errors for parse, validation, signature, and hash failures.
5. **Preserve module boundaries.** Keep `src/protocol/` and `src/fit/` free of direct network, DOM, or IndexedDB calls. Adapters must produce `NormalizedActivity` and never independently redact, sign, or publish. Never import `@garmin/fitsdk`'s `Encoder` inside `src/`.
6. **Verify before finishing.** Run `npx tsc --noEmit` and `npx vitest run` before concluding any task. Do not start WP6 (UI) until WP5 (unmocked E2E) passes.
7. **UI style (WP6).** Clean, technical, no-nonsense UI. Functional inline SVG icons are allowed; never use emoticons or emoji in UI copy, labels, or status badges.
