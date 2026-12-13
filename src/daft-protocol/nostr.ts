import {
  finalizeEvent,
  generateSecretKey,
  getEventHash,
  getPublicKey,
  verifyEvent,
} from "nostr-tools";
import {
  ACTIVITY_EVENT_KIND,
  ACTIVITY_MANIFEST_TYPE,
  assertValidActivityManifestV1,
  assertValidNostrEventShape,
  MANIFEST_MAX_BYTES,
  ManifestSizeError,
  ProtocolValidationError,
  type ActivityEvent,
  type ActivityManifestV1,
  type NostrEvent,
} from "./types";

const utf8Encoder = new TextEncoder();

export interface Identity {
  secretKey: Uint8Array;
  pubkey: string;
}

export type VerifyActivityEventResult =
  | {
      ok: true;
      event: ActivityEvent;
      manifest: ActivityManifestV1;
    }
  | {
      ok: false;
      error: ProtocolValidationError;
    };

export function utf8ByteLength(value: string): number {
  return utf8Encoder.encode(value).byteLength;
}

export function generateIdentity(): Identity {
  const secretKey = generateSecretKey();
  const pubkey = getPublicKey(secretKey);
  return { secretKey, pubkey };
}

export function derivePublicKey(secretKey: Uint8Array): string {
  return getPublicKey(secretKey);
}

/**
 * Validates an ActivityManifestV1, enforces the <= 8 KB UTF-8 hard size budget
 * (Invariant #7), and signs a NIP-01 kind 1301 Nostr event.
 */
export function createActivityEvent(
  manifest: ActivityManifestV1,
  secretKey: Uint8Array,
  createdAt?: number,
): ActivityEvent {
  assertValidActivityManifestV1(manifest);
  if (manifest.privacy.mode !== "public" || manifest.blob.encryption !== null) {
    throw new ProtocolValidationError(
      "INVALID_VALUE",
      "Refusing to publish non-public manifest as plaintext kind 1301; use createEncryptedActivityEvent()",
    );
  }

  const content = JSON.stringify(manifest);
  const byteLength = utf8ByteLength(content);
  if (byteLength > MANIFEST_MAX_BYTES) {
    throw new ManifestSizeError(byteLength, MANIFEST_MAX_BYTES);
  }

  const timestamp =
    createdAt !== undefined ? Math.floor(createdAt) : Math.floor(Date.now() / 1000);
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
      tags: [
        ["t", ACTIVITY_MANIFEST_TYPE],
        ["sport", manifest.sport],
        ["x", manifest.blob.hash],
      ],
      content,
    },
    secretKey,
  );

  return signed as ActivityEvent;
}

/**
 * Verifies a received kind 1301 activity event:
 * 1. Event structure and kind === 1301
 * 2. Serialized UTF-8 content <= 8,192 bytes (Invariant #7, checked before JSON parse)
 * 3. NIP-01 event ID hash and BIP-340 Schnorr signature
 * 4. Strict ActivityManifestV1 schema validity
 * 5. Required `t`, `sport`, and `x` tags matching manifest fields
 */
export function verifyActivityEvent(event: unknown): VerifyActivityEventResult {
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
    // Verify a fresh plain copy: nostr-tools caches a hidden `verifiedSymbol`
    // flag on event objects, and `{...event}` copies carry it along, which
    // would let a tampered signature skip real Schnorr verification.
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
          "Nostr event ID or BIP-340 Schnorr signature verification failed",
        ),
      };
    }

    let parsedContent: unknown;
    try {
      parsedContent = JSON.parse(event.content);
    } catch (err) {
      const detail = err instanceof Error ? err.message : String(err);
      return {
        ok: false,
        error: new ProtocolValidationError(
          "INVALID_JSON",
          `Failed to parse manifest JSON: ${detail}`,
        ),
      };
    }

    assertValidActivityManifestV1(parsedContent);
    if (parsedContent.privacy.mode !== "public" || parsedContent.blob.encryption !== null) {
      return {
        ok: false,
        error: new ProtocolValidationError(
          "INVALID_VALUE",
          "Plaintext activity.v1 event must declare privacy.mode === public and blob.encryption === null",
        ),
      };
    }

    const hasTypeTag = event.tags.some(
      (tag) => tag.length >= 2 && tag[0] === "t" && tag[1] === ACTIVITY_MANIFEST_TYPE,
    );
    if (!hasTypeTag) {
      return {
        ok: false,
        error: new ProtocolValidationError(
          "TAG_MISMATCH",
          `Missing required ["t", "${ACTIVITY_MANIFEST_TYPE}"] tag`,
        ),
      };
    }

    const sportTags = event.tags.filter((tag) => tag.length >= 2 && tag[0] === "sport");
    if (sportTags.length === 0 || !sportTags.some((tag) => tag[1] === parsedContent.sport)) {
      return {
        ok: false,
        error: new ProtocolValidationError(
          "TAG_MISMATCH",
          `Event sport tag does not match manifest.sport ("${parsedContent.sport}")`,
        ),
      };
    }

    const xTags = event.tags.filter((tag) => tag.length >= 2 && tag[0] === "x");
    if (
      xTags.length !== 1 ||
      xTags[0]![1] !== parsedContent.blob.hash
    ) {
      return {
        ok: false,
        error: new ProtocolValidationError(
          "TAG_MISMATCH",
          "Event x tag must appear once and match manifest.blob.hash",
        ),
      };
    }

    return {
      ok: true,
      event: event as ActivityEvent,
      manifest: parsedContent,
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
 * Validates Nostr event shape, copies fields into a fresh object (stripping
 * nostr-tools's cached `verifiedSymbol`), checks the NIP-01 event ID hash, and
 * verifies the BIP-340 Schnorr signature. Returns the clean verified event or null.
 */
export function verifySignedEvent(raw: unknown): NostrEvent | null {
  try {
    assertValidNostrEventShape(raw);
    const clean: NostrEvent = {
      id: raw.id,
      pubkey: raw.pubkey,
      created_at: raw.created_at,
      kind: raw.kind,
      tags: raw.tags.map((t) => [...t]),
      content: raw.content,
      sig: raw.sig,
    };
    const expectedId = getEventHash({
      pubkey: clean.pubkey,
      created_at: clean.created_at,
      kind: clean.kind,
      tags: clean.tags,
      content: clean.content,
    });
    if (expectedId !== clean.id) return null;
    return verifyEvent(clean) ? clean : null;
  } catch {
    return null;
  }
}
