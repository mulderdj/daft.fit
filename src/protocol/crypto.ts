import { finalizeEvent, getEventHash, verifyEvent } from "nostr-tools";
import * as nip44 from "nostr-tools/nip44";
import { utf8ByteLength } from "./nostr";
import {
  ACTIVITY_EVENT_KIND,
  assertValidActivityManifestV1,
  assertValidNostrEventShape,
  BLOB_ENCRYPTION_SCHEME_V1,
  ENCRYPTED_ACTIVITY_TYPE,
  isPubkeyHex,
  isRecord,
  isSha256Hex,
  MANIFEST_MAX_BYTES,
  ManifestSizeError,
  ProtocolValidationError,
  type ActivityEvent,
  type ActivityManifestV1,
  type NostrEvent,
} from "./types";

export const AES_256_KEY_BYTES = 32;
export const AES_GCM_NONCE_BYTES = 12;
export const AES_GCM_TAG_BYTES = 16;
export const BLOB_CIPHER_VERSION_V1 = 0x01;

export const EPOCH_WRAP_SCHEME_V1 = "epoch-aes-256-gcm.v1" as const;
export const DIRECT_NIP44_WRAP_SCHEME_V2 = "nip44-direct.v2" as const;

const utf8Encoder = new TextEncoder();
const utf8Decoder = new TextDecoder();

const AAD_BLOB_V1 = utf8Encoder.encode("activity.blob.v1");
const AAD_MANIFEST_V1 = utf8Encoder.encode("activity.manifest.v1");

export type CryptoErrorCode =
  | "CRYPTO_UNAVAILABLE"
  | "INVALID_KEY"
  | "INVALID_NONCE"
  | "INVALID_CIPHERTEXT"
  | "DECRYPT_FAILED"
  | "KEY_MISMATCH"
  | "NO_MATCHING_KEY";

export class CryptoEnvelopeError extends Error {
  public readonly code: CryptoErrorCode;

  constructor(code: CryptoErrorCode, message: string) {
    super(message);
    this.name = "CryptoEnvelopeError";
    this.code = code;
  }
}

export function bytesToBase64(bytes: Uint8Array): string {
  let binary = "";
  const chunkSize = 0x8000;
  for (let i = 0; i < bytes.length; i += chunkSize) {
    const slice = bytes.subarray(i, Math.min(i + chunkSize, bytes.length));
    binary += String.fromCharCode(...slice);
  }
  return btoa(binary);
}

export function base64ToBytes(b64: string): Uint8Array {
  if (typeof b64 !== "string" || !/^[A-Za-z0-9+/]+={0,2}$/.test(b64)) {
    throw new CryptoEnvelopeError(
      "INVALID_CIPHERTEXT",
      "Invalid base64 encoding in cryptographic envelope",
    );
  }
  const binary = atob(b64);
  const bytes = new Uint8Array(binary.length);
  for (let i = 0; i < binary.length; i++) {
    bytes[i] = binary.charCodeAt(i);
  }
  return bytes;
}

function toArrayBufferBacked(bytes: Uint8Array): Uint8Array<ArrayBuffer> {
  const copy = new Uint8Array(bytes.byteLength);
  copy.set(bytes);
  return copy;
}

function getSubtleCrypto(): SubtleCrypto {
  if (!globalThis.crypto?.subtle) {
    throw new CryptoEnvelopeError(
      "CRYPTO_UNAVAILABLE",
      "Web Crypto SubtleCrypto API is unavailable in this runtime",
    );
  }
  return globalThis.crypto.subtle;
}

export function generateAes256Key(): Uint8Array {
  if (!globalThis.crypto?.getRandomValues) {
    throw new CryptoEnvelopeError(
      "CRYPTO_UNAVAILABLE",
      "Web Crypto getRandomValues API is unavailable in this runtime",
    );
  }
  const key = new Uint8Array(AES_256_KEY_BYTES);
  globalThis.crypto.getRandomValues(key);
  return key;
}

export function generateAesGcmNonce(): Uint8Array {
  if (!globalThis.crypto?.getRandomValues) {
    throw new CryptoEnvelopeError(
      "CRYPTO_UNAVAILABLE",
      "Web Crypto getRandomValues API is unavailable in this runtime",
    );
  }
  const nonce = new Uint8Array(AES_GCM_NONCE_BYTES);
  globalThis.crypto.getRandomValues(nonce);
  return nonce;
}

async function importAesGcmKey(
  rawKey: Uint8Array,
  usage: "encrypt" | "decrypt",
): Promise<CryptoKey> {
  if (!(rawKey instanceof Uint8Array) || rawKey.byteLength !== AES_256_KEY_BYTES) {
    throw new CryptoEnvelopeError(
      "INVALID_KEY",
      `Expected ${AES_256_KEY_BYTES}-byte AES-256 key`,
    );
  }
  return getSubtleCrypto().importKey(
    "raw",
    toArrayBufferBacked(rawKey),
    { name: "AES-GCM" },
    false,
    [usage],
  );
}

export async function aesGcmEncrypt(
  plaintext: Uint8Array,
  key: Uint8Array,
  aad?: Uint8Array,
  nonce: Uint8Array = generateAesGcmNonce(),
): Promise<{ nonce: Uint8Array; ciphertext: Uint8Array }> {
  if (!(nonce instanceof Uint8Array) || nonce.byteLength !== AES_GCM_NONCE_BYTES) {
    throw new CryptoEnvelopeError(
      "INVALID_NONCE",
      `Expected ${AES_GCM_NONCE_BYTES}-byte AES-GCM nonce`,
    );
  }
  const cryptoKey = await importAesGcmKey(key, "encrypt");
  const params: AesGcmParams = aad
    ? {
        name: "AES-GCM",
        iv: toArrayBufferBacked(nonce),
        additionalData: toArrayBufferBacked(aad),
      }
    : {
        name: "AES-GCM",
        iv: toArrayBufferBacked(nonce),
      };

  const encrypted = await getSubtleCrypto().encrypt(
    params,
    cryptoKey,
    toArrayBufferBacked(plaintext),
  );
  return {
    nonce: new Uint8Array(nonce),
    ciphertext: new Uint8Array(encrypted),
  };
}

export async function aesGcmDecrypt(
  ciphertext: Uint8Array,
  key: Uint8Array,
  nonce: Uint8Array,
  aad?: Uint8Array,
): Promise<Uint8Array> {
  if (!(nonce instanceof Uint8Array) || nonce.byteLength !== AES_GCM_NONCE_BYTES) {
    throw new CryptoEnvelopeError(
      "INVALID_NONCE",
      `Expected ${AES_GCM_NONCE_BYTES}-byte AES-GCM nonce`,
    );
  }
  if (ciphertext.byteLength < AES_GCM_TAG_BYTES) {
    throw new CryptoEnvelopeError(
      "INVALID_CIPHERTEXT",
      "AES-GCM ciphertext is shorter than authentication tag",
    );
  }
  const cryptoKey = await importAesGcmKey(key, "decrypt");
  const params: AesGcmParams = aad
    ? {
        name: "AES-GCM",
        iv: toArrayBufferBacked(nonce),
        additionalData: toArrayBufferBacked(aad),
      }
    : {
        name: "AES-GCM",
        iv: toArrayBufferBacked(nonce),
      };

  try {
    const decrypted = await getSubtleCrypto().decrypt(
      params,
      cryptoKey,
      toArrayBufferBacked(ciphertext),
    );
    return new Uint8Array(decrypted);
  } catch {
    throw new CryptoEnvelopeError(
      "DECRYPT_FAILED",
      "AES-256-GCM decryption or authentication tag verification failed",
    );
  }
}

/**
 * Encrypts compressed telemetry bytes into an opaque versioned wire blob:
 * [1-byte version 0x01 || 12-byte GCM nonce || AES-256-GCM ciphertext + 16-byte tag].
 * The SHA-256 hash of this ciphertext blob is what gets uploaded to Blossom and
 * referenced in `manifest.blob.hash` (relays & Blossom never see plaintext hashes).
 */
export async function encryptTelemetryBlob(
  gzippedTelemetryBytes: Uint8Array,
  dek: Uint8Array,
): Promise<Uint8Array> {
  const { nonce, ciphertext } = await aesGcmEncrypt(
    gzippedTelemetryBytes,
    dek,
    AAD_BLOB_V1,
  );
  const wire = new Uint8Array(1 + nonce.byteLength + ciphertext.byteLength);
  wire[0] = BLOB_CIPHER_VERSION_V1;
  wire.set(nonce, 1);
  wire.set(ciphertext, 1 + nonce.byteLength);
  return wire;
}

/**
 * Decrypts a versioned encrypted telemetry blob back into gzipped `telemetry.v1` bytes.
 */
export async function decryptTelemetryBlob(
  encryptedBlobBytes: Uint8Array,
  dek: Uint8Array,
): Promise<Uint8Array> {
  const minLen = 1 + AES_GCM_NONCE_BYTES + AES_GCM_TAG_BYTES;
  if (encryptedBlobBytes.byteLength < minLen) {
    throw new CryptoEnvelopeError(
      "INVALID_CIPHERTEXT",
      "Encrypted telemetry blob is truncated",
    );
  }
  if (encryptedBlobBytes[0] !== BLOB_CIPHER_VERSION_V1) {
    throw new CryptoEnvelopeError(
      "INVALID_CIPHERTEXT",
      `Unsupported encrypted blob version byte: ${encryptedBlobBytes[0]}`,
    );
  }
  const nonce = encryptedBlobBytes.subarray(1, 1 + AES_GCM_NONCE_BYTES);
  const ciphertext = encryptedBlobBytes.subarray(1 + AES_GCM_NONCE_BYTES);
  return aesGcmDecrypt(ciphertext, dek, nonce, AAD_BLOB_V1);
}

export interface EpochKeyWrapV1 {
  scheme: typeof EPOCH_WRAP_SCHEME_V1;
  epoch_id: string;
  nonce_b64: string;
  wrapped_dek_b64: string;
}

export interface DirectNip44KeyWrapV2 {
  scheme: typeof DIRECT_NIP44_WRAP_SCHEME_V2;
  recipients: Record<string, string>;
}

export type ActivityKeyWrap = EpochKeyWrapV1 | DirectNip44KeyWrapV2;

export interface EncryptedActivityEnvelopeV1 {
  type: typeof ENCRYPTED_ACTIVITY_TYPE;
  scheme: typeof BLOB_ENCRYPTION_SCHEME_V1;
  audience: "followers";
  key_wrap: ActivityKeyWrap;
  manifest_nonce_b64: string;
  manifest_ciphertext_b64: string;
}

export type DekWrapTarget =
  | {
      mode: "epoch";
      epochId: string;
      epochKey: Uint8Array;
    }
  | {
      mode: "direct-nip44";
      recipientPubkeys: string[];
    };

export type VerifyEncryptedEnvelopeResult =
  | {
      ok: true;
      event: ActivityEvent;
      envelope: EncryptedActivityEnvelopeV1;
      blobHash: string;
      epochId: string | null;
    }
  | {
      ok: false;
      error: ProtocolValidationError;
    };

export interface DecryptedActivityResult {
  manifest: ActivityManifestV1;
  dek: Uint8Array;
}

export interface EnvelopeDecryptionResolver {
  /** Receiver's own secret key (needed for direct NIP-44 wrapped envelopes). */
  recipientSecretKey: Uint8Array;
  /** Receiver's own 64-char hex pubkey. */
  recipientPubkey: string;
  /** Optional direct single-ride DEK (from selective ride-dek.v1 re-sharing). */
  getRideDek?: (eventId: string) => Promise<Uint8Array | undefined>;
  /** Lookup epoch key K_e for `(authorPubkey, epochId)`. */
  getEpochKey?: (
    authorPubkey: string,
    epochId: string,
  ) => Promise<Uint8Array | undefined>;
}

function epochDekAad(epochId: string): Uint8Array {
  return utf8Encoder.encode(`activity.dek.v1:${epochId}`);
}

export function isEncryptedActivityEvent(event: NostrEvent): boolean {
  return (
    event.kind === ACTIVITY_EVENT_KIND &&
    event.tags.some(
      (t) => t.length >= 2 && t[0] === "t" && t[1] === ENCRYPTED_ACTIVITY_TYPE,
    )
  );
}

/**
 * Encrypts a followers-only ActivityManifestV1 into an opaque signed `kind 1301`
 * event whose outer tags and content leak zero sport, metrics, coordinates, or
 * plaintext blob hashes. Enforces the <= 8,192 UTF-8 byte budget (Invariant #7).
 */
export async function createEncryptedActivityEvent(
  manifest: ActivityManifestV1,
  dek: Uint8Array,
  authorSecretKey: Uint8Array,
  wrapTarget: DekWrapTarget,
  createdAt?: number,
): Promise<ActivityEvent> {
  assertValidActivityManifestV1(manifest);
  if (manifest.privacy.mode !== "followers" || manifest.blob.encryption === null) {
    throw new ProtocolValidationError(
      "INVALID_VALUE",
      "Encrypted activity event requires privacy.mode === followers and blob.encryption",
    );
  }
  const dekB64 = bytesToBase64(dek);
  if (manifest.blob.encryption.dek_b64 !== dekB64) {
    throw new CryptoEnvelopeError(
      "KEY_MISMATCH",
      "Provided DEK does not match manifest.blob.encryption.dek_b64",
    );
  }

  const manifestBytes = utf8Encoder.encode(JSON.stringify(manifest));
  const encryptedManifest = await aesGcmEncrypt(
    manifestBytes,
    dek,
    AAD_MANIFEST_V1,
  );

  let keyWrap: ActivityKeyWrap;
  const tags: string[][] = [
    ["t", ENCRYPTED_ACTIVITY_TYPE],
    ["x", manifest.blob.hash],
  ];

  if (wrapTarget.mode === "epoch") {
    if (wrapTarget.epochId.trim().length === 0) {
      throw new ProtocolValidationError(
        "INVALID_VALUE",
        "epochId must be non-empty",
      );
    }
    const wrapped = await aesGcmEncrypt(
      dek,
      wrapTarget.epochKey,
      epochDekAad(wrapTarget.epochId),
    );
    keyWrap = {
      scheme: EPOCH_WRAP_SCHEME_V1,
      epoch_id: wrapTarget.epochId,
      nonce_b64: bytesToBase64(wrapped.nonce),
      wrapped_dek_b64: bytesToBase64(wrapped.ciphertext),
    };
    tags.push(["epoch", wrapTarget.epochId]);
  } else {
    const recipients: Record<string, string> = {};
    for (const rawPk of wrapTarget.recipientPubkeys) {
      const pk = rawPk.trim().toLowerCase();
      if (!isPubkeyHex(pk)) {
        throw new ProtocolValidationError(
          "INVALID_VALUE",
          `Invalid recipient pubkey in direct NIP-44 wrap: "${rawPk}"`,
        );
      }
      const convKey = nip44.v2.utils.getConversationKey(authorSecretKey, pk);
      recipients[pk] = nip44.v2.encrypt(dekB64, convKey);
    }
    if (Object.keys(recipients).length === 0) {
      throw new ProtocolValidationError(
        "INVALID_VALUE",
        "Direct NIP-44 wrap requires at least one recipient pubkey",
      );
    }
    keyWrap = {
      scheme: DIRECT_NIP44_WRAP_SCHEME_V2,
      recipients,
    };
  }

  const envelope: EncryptedActivityEnvelopeV1 = {
    type: ENCRYPTED_ACTIVITY_TYPE,
    scheme: BLOB_ENCRYPTION_SCHEME_V1,
    audience: "followers",
    key_wrap: keyWrap,
    manifest_nonce_b64: bytesToBase64(encryptedManifest.nonce),
    manifest_ciphertext_b64: bytesToBase64(encryptedManifest.ciphertext),
  };

  const content = JSON.stringify(envelope);
  const byteLength = utf8ByteLength(content);
  if (byteLength > MANIFEST_MAX_BYTES) {
    throw new ManifestSizeError(byteLength, MANIFEST_MAX_BYTES);
  }

  const timestamp =
    createdAt !== undefined
      ? Math.floor(createdAt)
      : Math.floor(Date.now() / 1000);
  if (!Number.isInteger(timestamp)) {
    throw new ProtocolValidationError(
      "INVALID_VALUE",
      "createdAt must be a finite Unix epoch second",
    );
  }

  const signed = finalizeEvent(
    {
      kind: ACTIVITY_EVENT_KIND,
      created_at: timestamp,
      tags,
      content,
    },
    authorSecretKey,
  );

  return signed as ActivityEvent;
}

function assertValidEncryptedEnvelope(
  value: unknown,
): asserts value is EncryptedActivityEnvelopeV1 {
  if (!isRecord(value)) {
    throw new ProtocolValidationError(
      "INVALID_TYPE",
      "EncryptedActivityEnvelopeV1 must be an object",
    );
  }
  if (value.type !== ENCRYPTED_ACTIVITY_TYPE) {
    throw new ProtocolValidationError(
      "UNKNOWN_VERSION",
      `Unsupported encrypted envelope type: ${String(value.type)}`,
    );
  }
  if (value.scheme !== BLOB_ENCRYPTION_SCHEME_V1) {
    throw new ProtocolValidationError(
      "UNKNOWN_VERSION",
      `Unsupported encrypted envelope scheme: ${String(value.scheme)}`,
    );
  }
  if (value.audience !== "followers") {
    throw new ProtocolValidationError(
      "UNKNOWN_VERSION",
      `Unsupported audience: ${String(value.audience)}`,
    );
  }
  if (
    typeof value.manifest_nonce_b64 !== "string" ||
    typeof value.manifest_ciphertext_b64 !== "string"
  ) {
    throw new ProtocolValidationError(
      "INVALID_VALUE",
      "Envelope missing manifest_nonce_b64 or manifest_ciphertext_b64",
    );
  }
  if (!isRecord(value.key_wrap)) {
    throw new ProtocolValidationError(
      "INVALID_TYPE",
      "Envelope key_wrap must be an object",
    );
  }

  if (value.key_wrap.scheme === EPOCH_WRAP_SCHEME_V1) {
    if (
      typeof value.key_wrap.epoch_id !== "string" ||
      value.key_wrap.epoch_id.trim().length === 0 ||
      typeof value.key_wrap.nonce_b64 !== "string" ||
      typeof value.key_wrap.wrapped_dek_b64 !== "string"
    ) {
      throw new ProtocolValidationError(
        "INVALID_VALUE",
        "Invalid epoch key_wrap fields",
      );
    }
  } else if (value.key_wrap.scheme === DIRECT_NIP44_WRAP_SCHEME_V2) {
    if (!isRecord(value.key_wrap.recipients)) {
      throw new ProtocolValidationError(
        "INVALID_TYPE",
        "Direct NIP-44 key_wrap.recipients must be an object",
      );
    }
    for (const [pk, ct] of Object.entries(value.key_wrap.recipients)) {
      if (!isPubkeyHex(pk) || typeof ct !== "string" || ct.length === 0) {
        throw new ProtocolValidationError(
          "INVALID_VALUE",
          "Invalid recipient entry in direct NIP-44 key_wrap",
        );
      }
    }
  } else {
    throw new ProtocolValidationError(
      "UNKNOWN_VERSION",
      `Unsupported key_wrap scheme: ${String(value.key_wrap.scheme)}`,
    );
  }
}

/**
 * Verifies the outer NIP-01 signature, <= 8,192-byte budget, tags, and envelope
 * schema of an opaque `activity.enc.v1` event before any decryption is attempted.
 */
export function verifyEncryptedActivityEnvelope(
  event: unknown,
): VerifyEncryptedEnvelopeResult {
  try {
    assertValidNostrEventShape(event);

    if (event.kind !== ACTIVITY_EVENT_KIND) {
      return {
        ok: false,
        error: new ProtocolValidationError(
          "INVALID_KIND",
          `Expected kind ${ACTIVITY_EVENT_KIND}, got ${event.kind}`,
        ),
      };
    }

    const contentBytes = utf8ByteLength(event.content);
    if (contentBytes > MANIFEST_MAX_BYTES) {
      return {
        ok: false,
        error: new ManifestSizeError(contentBytes, MANIFEST_MAX_BYTES),
      };
    }

    const expectedId = getEventHash({
      pubkey: event.pubkey,
      created_at: event.created_at,
      kind: event.kind,
      tags: event.tags,
      content: event.content,
    });
    // Fresh plain 7-field copy prevents nostr-tools verifiedSymbol cache bypass
    const freshEvent = {
      id: event.id,
      pubkey: event.pubkey,
      created_at: event.created_at,
      kind: event.kind,
      tags: event.tags,
      content: event.content,
      sig: event.sig,
    };
    if (expectedId !== event.id || !verifyEvent(freshEvent)) {
      return {
        ok: false,
        error: new ProtocolValidationError(
          "INVALID_SIGNATURE",
          "Encrypted activity event ID or BIP-340 Schnorr signature verification failed",
        ),
      };
    }

    let parsed: unknown;
    try {
      parsed = JSON.parse(event.content);
    } catch (err) {
      const detail = err instanceof Error ? err.message : String(err);
      return {
        ok: false,
        error: new ProtocolValidationError(
          "INVALID_JSON",
          `Failed to parse encrypted envelope JSON: ${detail}`,
        ),
      };
    }

    assertValidEncryptedEnvelope(parsed);

    const hasEncTypeTag = event.tags.some(
      (t) => t.length >= 2 && t[0] === "t" && t[1] === ENCRYPTED_ACTIVITY_TYPE,
    );
    if (!hasEncTypeTag) {
      return {
        ok: false,
        error: new ProtocolValidationError(
          "TAG_MISMATCH",
          `Missing required ["t", "${ENCRYPTED_ACTIVITY_TYPE}"] tag`,
        ),
      };
    }

    const xTags = event.tags.filter((t) => t.length >= 2 && t[0] === "x");
    if (xTags.length !== 1 || !isSha256Hex(xTags[0]![1])) {
      return {
        ok: false,
        error: new ProtocolValidationError(
          "TAG_MISMATCH",
          "Encrypted activity event must include exactly one valid SHA-256 x tag",
        ),
      };
    }

    let epochId: string | null = null;
    if (parsed.key_wrap.scheme === EPOCH_WRAP_SCHEME_V1) {
      epochId = parsed.key_wrap.epoch_id;
      const epochTags = event.tags.filter((t) => t.length >= 2 && t[0] === "epoch");
      if (epochTags.length !== 1 || epochTags[0]![1] !== epochId) {
        return {
          ok: false,
          error: new ProtocolValidationError(
            "TAG_MISMATCH",
            "Event epoch tag must appear once and match key_wrap.epoch_id",
          ),
        };
      }
    }

    return {
      ok: true,
      event: event as ActivityEvent,
      envelope: parsed,
      blobHash: xTags[0]![1]!,
      epochId,
    };
  } catch (err) {
    if (err instanceof ProtocolValidationError) {
      return { ok: false, error: err };
    }
    const detail = err instanceof Error ? err.message : String(err);
    return {
      ok: false,
      error: new ProtocolValidationError("INVALID_VALUE", detail),
    };
  }
}

/**
 * Unwraps the ride DEK (using a direct ride-DEK grant, an Epoch Broadcast Key,
 * or a direct NIP-44 recipient entry) and decrypts the inner ActivityManifestV1.
 * Verifies that inner `manifest.blob.hash` matches the outer `x` tag and DEK.
 */
export async function decryptActivityEnvelope(
  event: ActivityEvent,
  envelope: EncryptedActivityEnvelopeV1,
  outerBlobHash: string,
  resolver: EnvelopeDecryptionResolver,
): Promise<DecryptedActivityResult> {
  let dek: Uint8Array | undefined;

  // Path 1: Selective single-ride DEK grant (zero-cost re-permissioning)
  if (resolver.getRideDek) {
    dek = await resolver.getRideDek(event.id);
  }

  // Path 2: Epoch Broadcast Key K_e
  if (!dek && envelope.key_wrap.scheme === EPOCH_WRAP_SCHEME_V1) {
    const epochKey = resolver.getEpochKey
      ? await resolver.getEpochKey(event.pubkey, envelope.key_wrap.epoch_id)
      : undefined;
    if (epochKey) {
      const wrapNonce = base64ToBytes(envelope.key_wrap.nonce_b64);
      const wrappedDek = base64ToBytes(envelope.key_wrap.wrapped_dek_b64);
      dek = await aesGcmDecrypt(
        wrappedDek,
        epochKey,
        wrapNonce,
        epochDekAad(envelope.key_wrap.epoch_id),
      );
    }
  }

  // Path 3: Direct NIP-44 v2 recipient entry
  if (!dek && envelope.key_wrap.scheme === DIRECT_NIP44_WRAP_SCHEME_V2) {
    const wrappedForSelf =
      envelope.key_wrap.recipients[resolver.recipientPubkey];
    if (wrappedForSelf) {
      try {
        const convKey = nip44.v2.utils.getConversationKey(
          resolver.recipientSecretKey,
          event.pubkey,
        );
        const dekB64 = nip44.v2.decrypt(wrappedForSelf, convKey);
        dek = base64ToBytes(dekB64);
      } catch {
        throw new CryptoEnvelopeError(
          "DECRYPT_FAILED",
          "Failed to unwrap direct NIP-44 v2 ride DEK",
        );
      }
    }
  }

  if (!dek) {
    throw new CryptoEnvelopeError(
      "NO_MATCHING_KEY",
      `No authorized key available to decrypt activity ${event.id}`,
    );
  }

  const manifestNonce = base64ToBytes(envelope.manifest_nonce_b64);
  const manifestCiphertext = base64ToBytes(envelope.manifest_ciphertext_b64);
  const manifestBytes = await aesGcmDecrypt(
    manifestCiphertext,
    dek,
    manifestNonce,
    AAD_MANIFEST_V1,
  );

  let parsed: unknown;
  try {
    parsed = JSON.parse(utf8Decoder.decode(manifestBytes));
  } catch (err) {
    const detail = err instanceof Error ? err.message : String(err);
    throw new ProtocolValidationError(
      "INVALID_JSON",
      `Decrypted manifest is not valid JSON: ${detail}`,
    );
  }

  assertValidActivityManifestV1(parsed);

  if (parsed.blob.hash !== outerBlobHash) {
    throw new ProtocolValidationError(
      "TAG_MISMATCH",
      "Decrypted manifest.blob.hash does not match outer event x tag",
    );
  }
  if (
    parsed.privacy.mode !== "followers" ||
    parsed.blob.encryption === null ||
    parsed.blob.encryption.dek_b64 !== bytesToBase64(dek)
  ) {
    throw new CryptoEnvelopeError(
      "KEY_MISMATCH",
      "Decrypted manifest DEK does not match unwrapping key",
    );
  }

  return {
    manifest: parsed,
    dek,
  };
}
