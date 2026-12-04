# Milestone 2 Specification — Followers-Only Encryption (`activity.enc.v1`)

## Objective
Enable end-to-end encrypted **followers-only** rides without breaking any Milestone 1 invariant:
- Relays and Blossom servers learn **zero** sport type, timestamps inside the manifest, distance, duration, elevation, coordinates, power/HR/cadence averages, or plaintext `.fit` / `telemetry.v1` hashes.
- Publishing remains **$O(1)$ payload size** (`< 4 KB` target / `<= 8,192` UTF-8 bytes hard limit — Invariant #7) regardless of follower count via **Epoch Broadcast Keys** ($K_e$).
- Revoking a follower rotates to a new random epoch key so revoked keys cannot decrypt future rides.
- Single rides can be shared selectively (e.g., with a coach or guest) by wrapping only the ride's 32-byte DEK — **zero Blossom blob re-upload required**.
- Restoring an identity from a **NIP-49 (`ncryptsec`)** backup on a fresh device automatically recovers historical private rides across epoch rotations.

Implemented in `src/protocol/crypto.ts`, `src/protocol/epochs.ts`, `src/protocol/types.ts`, `src/adapters/dexieStorage.ts`, `src/adapters/nostrTransport.ts`, and `src/app/activityService.ts`, verified by `tests/wp9.encryption.test.ts`.

---

## 1. Cryptographic Primitives & Constants

| Constant / Primitive | Value | Module |
|---|---|---|
| Per-ride Data Encryption Key (DEK) | Random 32-byte AES-256 key (`crypto.getRandomValues`) | `src/protocol/crypto.ts` |
| Symmetric cipher | AES-256-GCM (Web Crypto `SubtleCrypto`, 12-byte random nonce, 16-byte auth tag) | `src/protocol/crypto.ts` |
| Peer key wrapping | NIP-44 v2 (`nostr-tools/nip44` conversation key over `secp256k1` ECDH) | `src/protocol/crypto.ts`, `src/protocol/epochs.ts` |
| Activity event kind | `1301` (`ACTIVITY_EVENT_KIND`), tagged `["t", "activity.enc.v1"]` | `src/protocol/types.ts` |
| Key grant event kind | `1303` (`KEY_GRANT_EVENT_KIND`) | `src/protocol/types.ts` |
| Blob cipher wire version | `0x01` (`BLOB_CIPHER_VERSION_V1`) | `src/protocol/crypto.ts` |
| Blob encryption scheme | `"aes-256-gcm.v1"` (`BLOB_ENCRYPTION_SCHEME_V1`) | `src/protocol/types.ts` |
| Epoch DEK wrap scheme | `"epoch-aes-256-gcm.v1"` (`EPOCH_WRAP_SCHEME_V1`) | `src/protocol/crypto.ts` |
| Direct DEK wrap scheme | `"nip44-direct.v2"` (`DIRECT_NIP44_WRAP_SCHEME_V2`) | `src/protocol/crypto.ts` |

---

## 2. Wire Contracts

### 2.1 Encrypted Telemetry Blob (Blossom Payload)
Before uploading to Blossom, gzipped canonical `telemetry.v1` bytes are encrypted with the ride's fresh 32-byte `DEK`:

```text
+---------------+--------------------+--------------------------------------+
| version (1 B) | GCM nonce (12 B)   | AES-256-GCM ciphertext + tag (>=16B) |
|     0x01      | random per ride    | AAD = UTF-8("activity.blob.v1")      |
+---------------+--------------------+--------------------------------------+
```

- **Ciphertext-only hashing (Invariant #2):** `manifest.blob.hash` and the outer Nostr `x` tag hold the lowercase 64-char hex `SHA-256` of the **encrypted wire blob**, never the plaintext gzip or `.fit` bytes.
- Blossom `PUT /upload` and `GET /{sha256}` remain unchanged; Blossom verifies the BUD-11 `kind 24242` auth event against the ciphertext hash, and receiving clients verify `SHA-256` over the ciphertext bytes before attempting AES-GCM decryption and `gunzip`.

### 2.2 Inner Decrypted Manifest (`ActivityManifestV1`)
The decrypted inner manifest retains the exact `activity.v1` schema with two coordinated fields:
- `privacy.mode`: `"followers"` (instead of `"public"`)
- `blob.encryption`:
  ```json
  {
    "scheme": "aes-256-gcm.v1",
    "dek_b64": "<standard base64 of 32-byte DEK>"
  }
  ```

**Plaintext Leak Guardrail:** `assertValidActivityManifestV1()` enforces that `"public"` manifests have `blob.encryption === null` and `"followers"` manifests carry a valid `BlobEncryptionV1`. `createActivityEvent()` and `verifyActivityEvent()` strictly refuse non-public manifests so a followers-only ride can never be emitted as plaintext `activity.v1`.

### 2.3 Outer Opaque Activity Event (`kind 1301`, `activity.enc.v1`)
Outer Nostr tags deliberately omit `sport`, summary metrics, and route data:

- `kind`: `1301`
- `tags`:
  - `["t", "activity.enc.v1"]`
  - `["x", "<ciphertext_sha256>"]`
  - `["epoch", "<epoch_id>"]` (present when `key_wrap.scheme === "epoch-aes-256-gcm.v1"`)
- `content`: UTF-8 JSON of `EncryptedActivityEnvelopeV1` (hard limit `<= 8,192` UTF-8 bytes enforced on creation and verification):

```json
{
  "type": "activity.enc.v1",
  "scheme": "aes-256-gcm.v1",
  "audience": "followers",
  "key_wrap": {
    "scheme": "epoch-aes-256-gcm.v1",
    "epoch_id": "ep_v1_a1b2c3d4",
    "nonce_b64": "<12-byte GCM nonce>",
    "wrapped_dek_b64": "<AES-256-GCM(K_e, DEK, AAD='activity.dek.v1:<epoch_id>')>"
  },
  "manifest_nonce_b64": "<12-byte GCM nonce>",
  "manifest_ciphertext_b64": "<AES-256-GCM(DEK, UTF-8(manifest), AAD='activity.manifest.v1')>"
}
```

Alternatively, `key_wrap` supports direct small-audience wrapping (`nip44-direct.v2`):

```json
{
  "scheme": "nip44-direct.v2",
  "recipients": {
    "<recipient_pubkey_hex>": "<nip44.v2.encrypt(dek_b64, convKey)>"
  }
}
```

**Verification order (`verifyEncryptedActivityEnvelope` + `decryptActivityEnvelope`):**
1. Validate Nostr event shape, `kind === 1301`, and `utf8ByteLength(event.content) <= 8192` before JSON parsing.
2. Recompute NIP-01 `getEventHash` and verify BIP-340 Schnorr signature on a freshly built plain 7-field object (`verifiedSymbol`-safe).
3. Validate envelope schema, `t=activity.enc.v1`, single `x` tag, and matching `epoch` tag (for epoch-wrapped envelopes).
4. Unwrap `DEK` in priority order: (a) local selective `ride-dek.v1` grant for `event.id`, (b) Epoch Broadcast Key $K_e$ for `(event.pubkey, epoch_id)`, or (c) direct NIP-44 entry for `recipientPubkey`.
5. Decrypt manifest with AAD `"activity.manifest.v1"`, validate `ActivityManifestV1`, and assert that `manifest.blob.hash === outerXTag` and `manifest.blob.encryption.dek_b64 === base64(DEK)`.

### 2.4 Key Grant Events (`kind 1303`, NIP-44 v2)
Key distribution uses NIP-44 v2 encrypted `kind 1303` events signed by the activity author (`src/protocol/epochs.ts`):

#### Epoch Broadcast Key Grant (`epoch-key.v1`)
- `kind`: `1303`
- `tags`: `[["t", "epoch-key.v1"], ["p", "<recipient_pubkey>"], ["epoch", "<epoch_id>"]]`
- `content`: `nip44.v2.encrypt(JSON.stringify(EpochKeyGrantPayloadV1), convKey(authorSk, recipientPk))`
- Decrypted JSON payload:
  ```json
  {
    "type": "epoch-key.v1",
    "epoch_id": "ep_v1_a1b2c3d4",
    "version": 1,
    "key_b64": "<base64 of 32-byte K_e>",
    "created_at": 1764410400
  }
  ```

#### Selective Single-Ride DEK Grant (`ride-dek.v1`)
- `kind`: `1303`
- `tags`: `[["t", "ride-dek.v1"], ["p", "<recipient_pubkey>"], ["e", "<target_event_id>"]]`
- `content`: `nip44.v2.encrypt(JSON.stringify(RideDekGrantPayloadV1), convKey(authorSk, recipientPk))`
- Decrypted JSON payload:
  ```json
  {
    "type": "ride-dek.v1",
    "event_id": "<target_1301_event_id>",
    "blob_hash": "<ciphertext_sha256>",
    "dek_b64": "<base64 of 32-byte DEK>",
    "created_at": 1764410400
  }
  ```

---

## 3. Key Lifecycle & Operational Flows

1. **Epoch Initialization & Self-Grant (`ensureOwnedFollowerEpoch`):**
   - When a rider authorizes their first follower or publishes their first followers-only ride, the client creates Epoch `v1` (`ep_v1_<random8hex>`) with a random 32-byte $K_1$.
   - The client immediately publishes a **self-wrapped** `kind 1303` grant (`p = ownPubkey`). When the rider later recovers their identity on a second device via NIP-49 (`ncryptsec`), `syncFeed()` fetches all self-wrapped epoch grants (`v1`, `v2`, ...) and decrypts the full historical private feed automatically.
2. **Authorizing a Follower (`grantFollowerAccess`):**
   - Appends `followerPubkey` to the active epoch's local `memberPubkeys` list and publishes a NIP-44 v2 `kind 1303` grant for the current epoch key $K_e$.
3. **Revoking a Follower (`revokeFollowerAccess`):**
   - Marks the old epoch `isCurrent = 0` (retaining $K_e$ locally so the author's own historical rides stay readable).
   - Generates a fresh random 32-byte key $K_{e+1}$ (`version + 1`, new `epochId`) with the revoked pubkey excluded.
   - Publishes `kind 1303` grants for $K_{e+1}$ to `self` and all remaining authorized followers.
   - All subsequent private rides wrap their DEKs under $K_{e+1}$, so the revoked follower can no longer decrypt new rides.
4. **Zero-Cost Selective Re-Sharing (`sharePrivateRideWith`):**
   - Reads the 32-byte DEK from the locally stored `manifest.blob.encryption.dek_b64` and publishes one `ride-dek.v1` `kind 1303` grant to the recipient.
   - Requires zero Blossom upload and grants access to strictly that single ride without exposing other rides in the epoch.
5. **Foreground Sync & Lazy Telemetry Loading (`syncFeed`, `loadTelemetryBlob`):**
   - `syncFeed()` fetches `kind 5` deletions, `kind 1301` activities, and `kind 1303` key grants (`#p: [selfPubkey]`) in parallel, ingests verified grants into Dexie first, and then decrypts authorized `activity.enc.v1` events into local storage. Unauthorized events are skipped cleanly without erroring the feed.
   - `loadTelemetryBlob()` fetches the ciphertext blob lazily on detail view, verifies `SHA-256` against the ciphertext hash, decrypts with `manifest.blob.encryption.dek_b64` (AAD `"activity.blob.v1"`), and then `gunzip`s and parses `telemetry.v1`.

---

## 4. Local Persistence (`Dexie` Schema v2)

`src/adapters/dexieStorage.ts` upgrades IndexedDB cleanly from `version(1)` to `version(2)` without migrating or altering existing tables:
- `epochKeys`: `"epochId, ownerPubkey, [ownerPubkey+isCurrent]"` — stores both owned epochs (`isCurrent: 1 | 0`, with `memberPubkeys`) and received remote follower epochs (`isCurrent: 0`).
- `rideKeys`: `"eventId, ownerPubkey"` — stores received single-ride DEK grants (`ride-dek.v1`).

---

## 5. Security Properties & Known Trade-Offs

- **What is protected:** Relays and Blossom hosts cannot read sport type, coordinates, distance, duration, power/HR/cadence, or correlate identical `.fit` files via plaintext hashes. GCM authentication tags + domain-separated AAD (`activity.blob.v1`, `activity.manifest.v1`, `activity.dek.v1:<epochId>`) prevent ciphertext tampering and cross-context replay.
- **No retroactive erasure of already-shared history:** Revoking a follower prevents them from decrypting *future* rides ($K_{e+1}$), but a revoked follower who already received $K_e$ retains the mathematical ability to decrypt rides previously published under $K_e$ (matching how real-world screenshots/exports work).
- **No forward secrecy on compromised wrapping keys:** If an epoch key $K_e$ or a user's long-term `secp256k1` secret key is compromised, ciphertexts wrapped under that key can be decrypted. Small high-sensitivity groups needing continuous forward secrecy and post-compromise security remain slated for **MLS (Marmot)** in a later milestone.
- **Metadata visibility:** Outer Nostr `pubkey`, `created_at`, and `epoch` tag remain visible to relays for routing and indexing.

---

## 6. Verification Checklist (`tests/wp9.encryption.test.ts`)

1. Encrypted `kind 1301` outer payload stays `< 4 KB` and leaks zero sport, coordinates, sensor metrics, or local `source` metadata; Blossom blob is opaque ciphertext (fails raw `gunzip`).
2. Authorized follower syncs `kind 1303` grant, decrypts manifest during `syncFeed()` with zero automatic blob downloads, and lazy-loads + decrypts full telemetry on detail open.
3. Follower revocation rotates `epochId` and `version`, allowing remaining followers to decrypt new rides while blocking the revoked follower.
4. Selective single-ride sharing lets an outside recipient decrypt only the shared ride with zero Blossom re-uploads.
5. Fresh second device restored via NIP-49 (`ncryptsec`) recovers self-wrapped epoch grants across rotations and decrypts all historical private rides.
6. Tampered blob GCM tags, unauthorized direct NIP-44 decryptors, flipped-signature `kind 1303` grants (`verifiedSymbol`-safe), and oversized (`> 8,192` bytes) encrypted envelopes are rejected.
