import { finalizeEvent, getEventHash, verifyEvent } from "nostr-tools";
import * as nip44 from "nostr-tools/nip44";
import * as nip59 from "nostr-tools/nip59";
import {
  AES_256_KEY_BYTES,
  base64ToBytes,
  bytesToBase64,
  CryptoEnvelopeError,
  generateAes256Key,
} from "./crypto";
import {
  assertValidNostrEventShape,
  isPubkeyHex,
  isRecord,
  isSha256Hex,
  GIFT_WRAP_EVENT_KIND,
  KEY_GRANT_EVENT_KIND,
  ProtocolValidationError,
  type NostrEvent,
} from "./types";

export const EPOCH_KEY_GRANT_TYPE = "epoch-key.v1" as const;
export const RIDE_DEK_GRANT_TYPE = "ride-dek.v1" as const;

export interface EpochDescriptor {
  epochId: string;
  ownerPubkey: string;
  version: number;
  keyBytes: Uint8Array;
  memberPubkeys: string[];
  createdAt: number;
}

export interface EpochKeyGrantPayloadV1 {
  type: typeof EPOCH_KEY_GRANT_TYPE;
  epoch_id: string;
  version: number;
  key_b64: string;
  created_at: number;
}

export interface RideDekGrantPayloadV1 {
  type: typeof RIDE_DEK_GRANT_TYPE;
  event_id: string;
  blob_hash: string;
  dek_b64: string;
  created_at: number;
}

export type DecryptedKeyGrant =
  | {
      kind: "epoch";
      grantEventId: string;
      ownerPubkey: string;
      epochId: string;
      version: number;
      keyBytes: Uint8Array;
      createdAt: number;
    }
  | {
      kind: "ride-dek";
      grantEventId: string;
      ownerPubkey: string;
      targetEventId: string;
      blobHash: string;
      dekBytes: Uint8Array;
      createdAt: number;
    };

function randomHexSuffix(byteCount = 4): string {
  const bytes = new Uint8Array(byteCount);
  globalThis.crypto.getRandomValues(bytes);
  return Array.from(bytes, (b) => b.toString(16).padStart(2, "0")).join("");
}

/**
 * Generates a fresh Epoch Broadcast Key K_e (32 random AES-256 bytes) for a
 * rider's followers tier. Rotating on unfollow creates a brand-new random key
 * with incremented `version`, blocking revoked followers from all future rides.
 */
export function createFollowerEpoch(
  ownerPubkey: string,
  version: number,
  memberPubkeys: readonly string[],
  nowSeconds: number = Math.floor(Date.now() / 1000),
): EpochDescriptor {
  const normalizedOwner = ownerPubkey.trim().toLowerCase();
  if (!isPubkeyHex(normalizedOwner)) {
    throw new ProtocolValidationError(
      "INVALID_VALUE",
      `Invalid owner pubkey for epoch: "${ownerPubkey}"`,
    );
  }
  if (!Number.isInteger(version) || version < 1) {
    throw new ProtocolValidationError(
      "INVALID_VALUE",
      `Epoch version must be a positive integer, got ${version}`,
    );
  }

  const members = Array.from(
    new Set(
      memberPubkeys
        .map((pk) => pk.trim().toLowerCase())
        .filter((pk) => pk !== normalizedOwner),
    ),
  );
  for (const pk of members) {
    if (!isPubkeyHex(pk)) {
      throw new ProtocolValidationError(
        "INVALID_VALUE",
        `Invalid member pubkey in epoch: "${pk}"`,
      );
    }
  }

  return {
    epochId: `ep_v${version}_${randomHexSuffix(4)}`,
    ownerPubkey: normalizedOwner,
    version,
    keyBytes: generateAes256Key(),
    memberPubkeys: members,
    createdAt: Math.floor(nowSeconds),
  };
}

/**
 * Wraps an Epoch Broadcast Key K_e to a specific recipient (or to the author's
 * own pubkey for multi-device NIP-49 recovery) inside a NIP-44 v2 encrypted
 * `kind 1303` event.
 */
export function createEpochKeyGrantEvent(
  epoch: Pick<EpochDescriptor, "epochId" | "version" | "keyBytes" | "createdAt">,
  recipientPubkey: string,
  authorSecretKey: Uint8Array,
  createdAt: number = Math.floor(Date.now() / 1000),
): NostrEvent {
  const normalizedRecipient = recipientPubkey.trim().toLowerCase();
  if (!isPubkeyHex(normalizedRecipient)) {
    throw new ProtocolValidationError(
      "INVALID_VALUE",
      `Invalid recipient pubkey for epoch grant: "${recipientPubkey}"`,
    );
  }
  if (epoch.keyBytes.byteLength !== AES_256_KEY_BYTES) {
    throw new CryptoEnvelopeError(
      "INVALID_KEY",
      `Epoch key must be ${AES_256_KEY_BYTES} bytes`,
    );
  }

  const payload: EpochKeyGrantPayloadV1 = {
    type: EPOCH_KEY_GRANT_TYPE,
    epoch_id: epoch.epochId,
    version: epoch.version,
    key_b64: bytesToBase64(epoch.keyBytes),
    created_at: epoch.createdAt,
  };

  const convKey = nip44.v2.utils.getConversationKey(
    authorSecretKey,
    normalizedRecipient,
  );
  const encryptedContent = nip44.v2.encrypt(JSON.stringify(payload), convKey);

  return finalizeEvent(
    {
      kind: KEY_GRANT_EVENT_KIND,
      created_at: Math.floor(createdAt),
      tags: [
        ["t", EPOCH_KEY_GRANT_TYPE],
        ["p", normalizedRecipient],
        ["epoch", epoch.epochId],
      ],
      content: encryptedContent,
    },
    authorSecretKey,
  ) as NostrEvent;
}

/**
 * Wraps a single ride's 32-byte DEK to a specific recipient inside a NIP-44 v2
 * `kind 1303` event — enabling zero-cost selective single-ride sharing without
 * re-uploading the telemetry blob to Blossom.
 */
export function createRideDekGrantEvent(
  targetEventId: string,
  blobHash: string,
  dekBytes: Uint8Array,
  recipientPubkey: string,
  authorSecretKey: Uint8Array,
  createdAt: number = Math.floor(Date.now() / 1000),
): NostrEvent {
  const normalizedRecipient = recipientPubkey.trim().toLowerCase();
  if (!isSha256Hex(targetEventId)) {
    throw new ProtocolValidationError(
      "INVALID_VALUE",
      `Invalid target eventId for ride DEK grant: "${targetEventId}"`,
    );
  }
  if (!isSha256Hex(blobHash)) {
    throw new ProtocolValidationError(
      "INVALID_VALUE",
      `Invalid blobHash for ride DEK grant: "${blobHash}"`,
    );
  }
  if (!isPubkeyHex(normalizedRecipient)) {
    throw new ProtocolValidationError(
      "INVALID_VALUE",
      `Invalid recipient pubkey for ride DEK grant: "${recipientPubkey}"`,
    );
  }
  if (dekBytes.byteLength !== AES_256_KEY_BYTES) {
    throw new CryptoEnvelopeError(
      "INVALID_KEY",
      `Ride DEK must be ${AES_256_KEY_BYTES} bytes`,
    );
  }

  const payload: RideDekGrantPayloadV1 = {
    type: RIDE_DEK_GRANT_TYPE,
    event_id: targetEventId,
    blob_hash: blobHash,
    dek_b64: bytesToBase64(dekBytes),
    created_at: Math.floor(createdAt),
  };

  const convKey = nip44.v2.utils.getConversationKey(
    authorSecretKey,
    normalizedRecipient,
  );
  const encryptedContent = nip44.v2.encrypt(JSON.stringify(payload), convKey);

  return finalizeEvent(
    {
      kind: KEY_GRANT_EVENT_KIND,
      created_at: Math.floor(createdAt),
      tags: [
        ["t", RIDE_DEK_GRANT_TYPE],
        ["p", normalizedRecipient],
        ["e", targetEventId],
      ],
      content: encryptedContent,
    },
    authorSecretKey,
  ) as NostrEvent;
}

/**
 * Verifies a received `kind 1303` key-grant event (fresh plain-copy NIP-01
 * signature check + `p` tag check) and decrypts its NIP-44 v2 payload.
 * Returns `null` if the grant is invalid, forged, or addressed to someone else.
 */
export function verifyAndDecryptKeyGrantEvent(
  rawEvent: unknown,
  recipientSecretKey: Uint8Array,
  recipientPubkey: string,
): DecryptedKeyGrant | null {
  try {
    assertValidNostrEventShape(rawEvent);
    if (rawEvent.kind !== KEY_GRANT_EVENT_KIND) {
      return null;
    }

    const expectedId = getEventHash({
      pubkey: rawEvent.pubkey,
      created_at: rawEvent.created_at,
      kind: rawEvent.kind,
      tags: rawEvent.tags,
      content: rawEvent.content,
    });
    const fresh = {
      id: rawEvent.id,
      pubkey: rawEvent.pubkey,
      created_at: rawEvent.created_at,
      kind: rawEvent.kind,
      tags: rawEvent.tags,
      content: rawEvent.content,
      sig: rawEvent.sig,
    };
    if (expectedId !== rawEvent.id || !verifyEvent(fresh)) {
      return null;
    }

    const addressedToSelf = rawEvent.tags.some(
      (t) => t.length >= 2 && t[0] === "p" && t[1] === recipientPubkey,
    );
    if (!addressedToSelf) {
      return null;
    }

    const convKey = nip44.v2.utils.getConversationKey(
      recipientSecretKey,
      rawEvent.pubkey,
    );
    const decryptedText = nip44.v2.decrypt(rawEvent.content, convKey);
    const parsed: unknown = JSON.parse(decryptedText);
    if (!isRecord(parsed)) {
      return null;
    }

    if (parsed.type === EPOCH_KEY_GRANT_TYPE) {
      if (
        typeof parsed.epoch_id !== "string" ||
        parsed.epoch_id.trim().length === 0 ||
        typeof parsed.version !== "number" ||
        !Number.isInteger(parsed.version) ||
        parsed.version < 1 ||
        typeof parsed.key_b64 !== "string" ||
        typeof parsed.created_at !== "number"
      ) {
        return null;
      }
      const hasMatchingEpochTag = rawEvent.tags.some(
        (t) => t.length >= 2 && t[0] === "epoch" && t[1] === parsed.epoch_id,
      );
      if (!hasMatchingEpochTag) {
        return null;
      }
      const keyBytes = base64ToBytes(parsed.key_b64);
      if (keyBytes.byteLength !== AES_256_KEY_BYTES) {
        return null;
      }
      return {
        kind: "epoch",
        grantEventId: rawEvent.id,
        ownerPubkey: rawEvent.pubkey,
        epochId: parsed.epoch_id,
        version: parsed.version,
        keyBytes,
        createdAt: Math.floor(parsed.created_at),
      };
    }

    if (parsed.type === RIDE_DEK_GRANT_TYPE) {
      if (
        !isSha256Hex(parsed.event_id) ||
        !isSha256Hex(parsed.blob_hash) ||
        typeof parsed.dek_b64 !== "string" ||
        typeof parsed.created_at !== "number"
      ) {
        return null;
      }
      const hasMatchingEventTag = rawEvent.tags.some(
        (t) => t.length >= 2 && t[0] === "e" && t[1] === parsed.event_id,
      );
      if (!hasMatchingEventTag) {
        return null;
      }
      const dekBytes = base64ToBytes(parsed.dek_b64);
      if (dekBytes.byteLength !== AES_256_KEY_BYTES) {
        return null;
      }
      return {
        kind: "ride-dek",
        grantEventId: rawEvent.id,
        ownerPubkey: rawEvent.pubkey,
        targetEventId: parsed.event_id,
        blobHash: parsed.blob_hash,
        dekBytes,
        createdAt: Math.floor(parsed.created_at),
      };
    }

    return null;
  } catch {
    return null;
  }
}

/**
 * Wraps an Epoch Broadcast Key K_e inside a NIP-59 Gift Wrap (`kind 1059`):
 *   Rumor (kind 1303, unsigned) -> Seal (kind 13, NIP-44) -> Gift Wrap (kind 1059, ephemeral key)
 * Public relays see only an ephemeral sender pubkey and randomized timestamp,
 * hiding the social graph (`authorPubkey` <-> `recipientPubkey`).
 */
export function createGiftWrappedEpochKeyGrant(
  epoch: Pick<EpochDescriptor, "epochId" | "version" | "keyBytes" | "createdAt">,
  recipientPubkey: string,
  authorSecretKey: Uint8Array,
  createdAt: number = Math.floor(Date.now() / 1000),
): NostrEvent {
  const normalizedRecipient = recipientPubkey.trim().toLowerCase();
  if (!isPubkeyHex(normalizedRecipient)) {
    throw new ProtocolValidationError(
      "INVALID_VALUE",
      `Invalid recipient pubkey for gift-wrapped epoch grant: "${recipientPubkey}"`,
    );
  }
  if (epoch.keyBytes.byteLength !== AES_256_KEY_BYTES) {
    throw new CryptoEnvelopeError(
      "INVALID_KEY",
      `Epoch key must be ${AES_256_KEY_BYTES} bytes`,
    );
  }

  const payload: EpochKeyGrantPayloadV1 = {
    type: EPOCH_KEY_GRANT_TYPE,
    epoch_id: epoch.epochId,
    version: epoch.version,
    key_b64: bytesToBase64(epoch.keyBytes),
    created_at: epoch.createdAt,
  };

  const wrapped = nip59.wrapEvent(
    {
      kind: KEY_GRANT_EVENT_KIND,
      created_at: Math.floor(createdAt),
      tags: [
        ["t", EPOCH_KEY_GRANT_TYPE],
        ["p", normalizedRecipient],
        ["epoch", epoch.epochId],
      ],
      content: JSON.stringify(payload),
    },
    authorSecretKey,
    normalizedRecipient,
  );

  return wrapped as NostrEvent;
}

/**
 * Wraps a single-ride DEK grant (`ride-dek.v1`) inside a NIP-59 Gift Wrap (`kind 1059`)
 * so relays cannot observe who received selective access to a private ride.
 */
export function createGiftWrappedRideDekGrant(
  targetEventId: string,
  blobHash: string,
  dekBytes: Uint8Array,
  recipientPubkey: string,
  authorSecretKey: Uint8Array,
  createdAt: number = Math.floor(Date.now() / 1000),
): NostrEvent {
  const normalizedRecipient = recipientPubkey.trim().toLowerCase();
  if (!isSha256Hex(targetEventId)) {
    throw new ProtocolValidationError(
      "INVALID_VALUE",
      `Invalid target eventId for gift-wrapped ride DEK grant: "${targetEventId}"`,
    );
  }
  if (!isSha256Hex(blobHash)) {
    throw new ProtocolValidationError(
      "INVALID_VALUE",
      `Invalid blobHash for gift-wrapped ride DEK grant: "${blobHash}"`,
    );
  }
  if (!isPubkeyHex(normalizedRecipient)) {
    throw new ProtocolValidationError(
      "INVALID_VALUE",
      `Invalid recipient pubkey for gift-wrapped ride DEK grant: "${recipientPubkey}"`,
    );
  }
  if (dekBytes.byteLength !== AES_256_KEY_BYTES) {
    throw new CryptoEnvelopeError(
      "INVALID_KEY",
      `Ride DEK must be ${AES_256_KEY_BYTES} bytes`,
    );
  }

  const payload: RideDekGrantPayloadV1 = {
    type: RIDE_DEK_GRANT_TYPE,
    event_id: targetEventId,
    blob_hash: blobHash,
    dek_b64: bytesToBase64(dekBytes),
    created_at: Math.floor(createdAt),
  };

  const wrapped = nip59.wrapEvent(
    {
      kind: KEY_GRANT_EVENT_KIND,
      created_at: Math.floor(createdAt),
      tags: [
        ["t", RIDE_DEK_GRANT_TYPE],
        ["p", normalizedRecipient],
        ["e", targetEventId],
      ],
      content: JSON.stringify(payload),
    },
    authorSecretKey,
    normalizedRecipient,
  );

  return wrapped as NostrEvent;
}

function parseGrantPayloadFromRumor(
  grantEventId: string,
  ownerPubkey: string,
  tags: string[][],
  jsonText: string,
): DecryptedKeyGrant | null {
  const parsed: unknown = JSON.parse(jsonText);
  if (!isRecord(parsed)) {
    return null;
  }

  if (parsed.type === EPOCH_KEY_GRANT_TYPE) {
    if (
      typeof parsed.epoch_id !== "string" ||
      parsed.epoch_id.trim().length === 0 ||
      typeof parsed.version !== "number" ||
      !Number.isInteger(parsed.version) ||
      parsed.version < 1 ||
      typeof parsed.key_b64 !== "string" ||
      typeof parsed.created_at !== "number"
    ) {
      return null;
    }
    const hasMatchingEpochTag = tags.some(
      (t) => t.length >= 2 && t[0] === "epoch" && t[1] === parsed.epoch_id,
    );
    if (!hasMatchingEpochTag) {
      return null;
    }
    const keyBytes = base64ToBytes(parsed.key_b64);
    if (keyBytes.byteLength !== AES_256_KEY_BYTES) {
      return null;
    }
    return {
      kind: "epoch",
      grantEventId,
      ownerPubkey,
      epochId: parsed.epoch_id,
      version: parsed.version,
      keyBytes,
      createdAt: Math.floor(parsed.created_at),
    };
  }

  if (parsed.type === RIDE_DEK_GRANT_TYPE) {
    if (
      !isSha256Hex(parsed.event_id) ||
      !isSha256Hex(parsed.blob_hash) ||
      typeof parsed.dek_b64 !== "string" ||
      typeof parsed.created_at !== "number"
    ) {
      return null;
    }
    const hasMatchingEventTag = tags.some(
      (t) => t.length >= 2 && t[0] === "e" && t[1] === parsed.event_id,
    );
    if (!hasMatchingEventTag) {
      return null;
    }
    const dekBytes = base64ToBytes(parsed.dek_b64);
    if (dekBytes.byteLength !== AES_256_KEY_BYTES) {
      return null;
    }
    return {
      kind: "ride-dek",
      grantEventId,
      ownerPubkey,
      targetEventId: parsed.event_id,
      blobHash: parsed.blob_hash,
      dekBytes,
      createdAt: Math.floor(parsed.created_at),
    };
  }

  return null;
}

/**
 * Unwraps and verifies either a NIP-59 Gift Wrap (`kind 1059`) containing a
 * `kind 1303` rumor, or a direct NIP-44 `kind 1303` key grant event.
 * Always verifies outer NIP-01 signatures on a fresh plain 7-field object.
 */
export function verifyAndUnwrapKeyGrant(
  rawEvent: unknown,
  recipientSecretKey: Uint8Array,
  recipientPubkey: string,
): DecryptedKeyGrant | null {
  try {
    assertValidNostrEventShape(rawEvent);

    if (rawEvent.kind === KEY_GRANT_EVENT_KIND) {
      return verifyAndDecryptKeyGrantEvent(
        rawEvent,
        recipientSecretKey,
        recipientPubkey,
      );
    }

    if (rawEvent.kind !== GIFT_WRAP_EVENT_KIND) {
      return null;
    }

    const expectedId = getEventHash({
      pubkey: rawEvent.pubkey,
      created_at: rawEvent.created_at,
      kind: rawEvent.kind,
      tags: rawEvent.tags,
      content: rawEvent.content,
    });
    const freshWrap = {
      id: rawEvent.id,
      pubkey: rawEvent.pubkey,
      created_at: rawEvent.created_at,
      kind: rawEvent.kind,
      tags: rawEvent.tags,
      content: rawEvent.content,
      sig: rawEvent.sig,
    };
    if (expectedId !== rawEvent.id || !verifyEvent(freshWrap)) {
      return null;
    }

    const addressedToSelf = rawEvent.tags.some(
      (t) => t.length >= 2 && t[0] === "p" && t[1] === recipientPubkey,
    );
    if (!addressedToSelf) {
      return null;
    }

    const rumor = nip59.unwrapEvent(freshWrap, recipientSecretKey);
    if (rumor.kind !== KEY_GRANT_EVENT_KIND || !isPubkeyHex(rumor.pubkey)) {
      return null;
    }

    return parseGrantPayloadFromRumor(
      rumor.id || rawEvent.id,
      rumor.pubkey,
      rumor.tags,
      rumor.content,
    );
  } catch {
    return null;
  }
}
