# WP3 Kickoff Prompt — Minimal Blossom Client

Commit WP2, log WP1+WP2 token usage to `docs/COST_AND_TOKEN_PLAN.md`, start a fresh session (`/clear`), and paste:

```text
Read `docs/INVARIANTS.md`, `docs/specs/M1-public-feed.md`, and `.agent/rules/project-rules.md`.

Implement **WP3 only** (Minimal Blossom client: BUD-11 `kind 24242` upload authorization, `PUT /upload`, `GET /{sha256}`, and local SHA-256 verification). Do not implement BUD-03 server discovery, multi-mirror failover, IndexedDB, or UI.

Create:
1. `src/adapters/errors.ts` — Typed errors: `HashMismatchError` (includes `expected` and `actual` hashes) and `BlossomHttpError` (includes `status`, `url`, and response body snippet).
2. `src/adapters/blossom.ts` — Implement `BlobStoreAdapter` as `BlossomBlobStore`:
   - Constructor accepts `{ baseUrl: string; crypto: CryptoAdapter; fetchImpl?: typeof fetch }` (normalizing trailing slashes on `baseUrl` and allowing injected `fetch` for deterministic unit tests).
   - Helper `createBlossomUploadAuthHeader(sha256: string, baseUrl: string, secretKey: Uint8Array, nowSeconds?: number): string`:
     - Builds and signs a `kind 24242` Nostr event via `nostr-tools` (`finalizeEvent`) with `content: "Upload activity telemetry"` and tags:
       `["t", "upload"]`, `["x", sha256]`, `["expiration", String(now + 300)]`, `["server", new URL(baseUrl).hostname]`.
     - Encodes the UTF-8 JSON string using standard Base64 (compatible with both browser and Node without relying on Node-only `Buffer` globals) and returns `Nostr <base64>`.
   - `upload(bytes: Uint8Array, secretKey: Uint8Array): Promise<{ sha256: string; sizeBytes: number }>`:
     - Computes `localSha256` via `crypto.sha256(bytes)` first.
     - Sends `PUT ${baseUrl}/upload` with body `bytes` and headers: `Content-Type: application/octet-stream`, `X-SHA-256: localSha256`, and `Authorization`.
     - Throws `BlossomHttpError` on non-2xx responses.
     - Treats the JSON response descriptor as untrusted: validates that `descriptor.sha256 === localSha256`, throwing `HashMismatchError` if missing or mismatched.
   - `download(expectedSha256: string): Promise<Uint8Array>`:
     - Validates `expectedSha256` is a 64-char lowercase hex string before requesting `GET ${baseUrl}/${expectedSha256}`.
     - Throws `BlossomHttpError` on non-2xx responses.
     - Recomputes `actualSha256 = await crypto.sha256(bytes)` and throws `HashMismatchError` if `actualSha256 !== expectedSha256`.
3. `tests/wp3.blossom.test.ts` — Unit test suite using an in-memory mock `fetch` simulating a Blossom server:
   - Upload from Client A produces a valid BIP-340 signed `kind 24242` `Authorization` header with exact `t`, `x`, `expiration`, and `server` tags and `X-SHA-256` header.
   - Client B downloads by hash and receives exact matching bytes.
   - Tampering with a single byte in the downloaded response throws `HashMismatchError`.
   - Server returning a mismatched `sha256` in the upload JSON descriptor throws `HashMismatchError`.
   - HTTP 401/404/413/500 responses throw `BlossomHttpError`.

Run `npx tsc --noEmit` and `npx vitest run`. Report test results and file summary when green.
```
