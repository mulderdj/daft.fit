import { finalizeEvent, getEventHash, verifyEvent } from "nostr-tools";
import type {
  AppConfig,
  BlobStoreAdapter,
  CompressionAdapter,
  CryptoAdapter,
  EpochKeyRecord,
  FollowRecord,
  IdentityRecord,
  StorageAdapter,
  StoredActivity,
  TransportAdapter,
} from "../adapters/types";
import { parseFit } from "../fit/parseFit";
import { redactActivity, type SanitizedActivity } from "../fit/redactActivity";
import {
  base64ToBytes,
  bytesToBase64,
  createEncryptedActivityEvent,
  decryptActivityEnvelope,
  decryptTelemetryBlob,
  encryptTelemetryBlob,
  generateAes256Key,
  isEncryptedActivityEvent,
  verifyEncryptedActivityEnvelope,
} from "../protocol/crypto";
import {
  createEpochKeyGrantEvent,
  createFollowerEpoch,
  createGiftWrappedEpochKeyGrant,
  createGiftWrappedRideDekGrant,
  createRideDekGrantEvent,
  verifyAndUnwrapKeyGrant,
} from "../protocol/epochs";
import {
  validatePilotInvite,
  type PilotInviteV1,
} from "../protocol/invite";
import {
  decryptSecretKey,
  DEFAULT_NIP49_LOG_N,
  encryptSecretKey,
} from "../protocol/nip49";
import {
  createActivityEvent,
  generateIdentity,
  verifyActivityEvent,
} from "../protocol/nostr";
import {
  parseTelemetryV1,
  serializeTelemetryV1,
} from "../protocol/telemetry";
import {
  ACTIVITY_MANIFEST_TYPE,
  assertValidNostrEventShape,
  BLOB_ENCRYPTION_SCHEME_V1,
  DELETION_EVENT_KIND,
  isPubkeyHex,
  ProtocolValidationError,
  TELEMETRY_SCHEMA_VERSION,
  type ActivityEvent,
  type ActivityManifestV1,
  type ActivityPrivacyMode,
  type NormalizedActivity,
  type PrivacyZone,
  type TelemetryBlobV1,
} from "../protocol/types";

const utf8Encoder = new TextEncoder();
const utf8Decoder = new TextDecoder();

export const DEFAULT_APP_CONFIG: AppConfig = {
  id: "default",
  relays: ["ws://localhost:8080"],
  blossomUrl: "http://localhost:3000",
  privacyZones: [],
};

export interface ActivityServiceDeps {
  storage: StorageAdapter;
  transport: TransportAdapter;
  blobStore: BlobStoreAdapter;
  crypto: CryptoAdapter;
  compression: CompressionAdapter;
  getLastBlossomStatus?: () => number | null;
  /** Wrap kind 1303 key grants in NIP-59 kind 1059 Gift Wraps (default: true). */
  useGiftWrapGrants?: boolean;
}

export interface PublishActivityOptions {
  visibility?: ActivityPrivacyMode;
}

export interface PublishActivityResult {
  event: ActivityEvent;
  manifest: ActivityManifestV1;
  sha256: string;
}

export interface FitRedactionPreview {
  sanitized: SanitizedActivity;
  privacyZonesCount: number;
}

export interface SyncFeedResult {
  fetchedActivities: number;
  storedActivities: number;
  appliedDeletions: number;
  skippedInvalid: number;
}

export interface ApplyPilotInviteResult {
  config: AppConfig;
  addedFollows: number;
}

export interface DiagnosticsSnapshot {
  relays: string[];
  blossomUrl: string;
  lastSyncAt: number | null;
  lastSyncError: string | null;
  lastBlossomStatus: number | null;
  failedPublishCount: number;
  blobCacheBytes: number;
  blobCacheCount: number;
}

function errorToMessage(err: unknown): string {
  return err instanceof Error ? err.message : String(err);
}

function isValidDeletionEvent(raw: unknown): raw is {
  id: string;
  pubkey: string;
  created_at: number;
  kind: number;
  tags: string[][];
  content: string;
  sig: string;
} {
  try {
    assertValidNostrEventShape(raw);
    if (raw.kind !== DELETION_EVENT_KIND) {
      return false;
    }
    const expectedId = getEventHash({
      pubkey: raw.pubkey,
      created_at: raw.created_at,
      kind: raw.kind,
      tags: raw.tags,
      content: raw.content,
    });
    return (
      expectedId === raw.id &&
      verifyEvent({
        id: raw.id,
        pubkey: raw.pubkey,
        created_at: raw.created_at,
        kind: raw.kind,
        tags: raw.tags,
        content: raw.content,
        sig: raw.sig,
      })
    );
  } catch {
    return false;
  }
}

export class ActivityService {
  private readonly storage: StorageAdapter;
  private readonly transport: TransportAdapter;
  private readonly blobStore: BlobStoreAdapter;
  private readonly crypto: CryptoAdapter;
  private readonly compression: CompressionAdapter;
  private readonly getLastBlossomStatus?: () => number | null;
  private readonly useGiftWrapGrants: boolean;

  private lastSyncAt: number | null = null;
  private lastSyncError: string | null = null;

  constructor(deps: ActivityServiceDeps) {
    this.storage = deps.storage;
    this.transport = deps.transport;
    this.blobStore = deps.blobStore;
    this.crypto = deps.crypto;
    this.compression = deps.compression;
    this.getLastBlossomStatus = deps.getLastBlossomStatus;
    this.useGiftWrapGrants = deps.useGiftWrapGrants ?? true;
  }

  public async ensureIdentity(): Promise<IdentityRecord> {
    const existing = await this.storage.getIdentity();
    if (existing) {
      return existing;
    }
    const generated = generateIdentity();
    const record: IdentityRecord = {
      id: "self",
      secretKey: generated.secretKey,
      pubkey: generated.pubkey,
    };
    await this.storage.saveIdentity(record);
    return record;
  }

  public async getConfig(): Promise<AppConfig> {
    const existing = await this.storage.getConfig();
    if (existing) {
      return existing;
    }
    await this.storage.saveConfig(DEFAULT_APP_CONFIG);
    return {
      ...DEFAULT_APP_CONFIG,
      relays: DEFAULT_APP_CONFIG.relays.slice(),
      privacyZones: [],
    };
  }

  public async saveConfig(
    partial: Partial<Omit<AppConfig, "id">>,
  ): Promise<AppConfig> {
    const current = await this.getConfig();
    const next: AppConfig = {
      id: "default",
      relays: partial.relays ? partial.relays.slice() : current.relays,
      blossomUrl: partial.blossomUrl ?? current.blossomUrl,
      privacyZones: partial.privacyZones
        ? partial.privacyZones.map((z: PrivacyZone) => ({ ...z }))
        : current.privacyZones,
    };
    await this.storage.saveConfig(next);
    return next;
  }

  public async listFollows(): Promise<FollowRecord[]> {
    return this.storage.listFollows();
  }

  public async addFollow(pubkey: string, alias = ""): Promise<FollowRecord> {
    const normalized = pubkey.trim().toLowerCase();
    if (!isPubkeyHex(normalized)) {
      throw new ProtocolValidationError(
        "INVALID_VALUE",
        `Follow pubkey must be 64-char lowercase hex, got "${pubkey}"`,
      );
    }
    const record: FollowRecord = {
      pubkey: normalized,
      alias: alias.trim(),
      addedAt: Math.floor(Date.now() / 1000),
    };
    await this.storage.upsertFollow(record);
    return record;
  }

  public async removeFollow(pubkey: string): Promise<void> {
    await this.storage.removeFollow(pubkey.trim().toLowerCase());
  }

  /**
   * Returns the rider's currently active owned Followers Epoch (or null if none created yet).
   */
  public async getCurrentFollowerEpoch(): Promise<EpochKeyRecord | null> {
    const identity = await this.ensureIdentity();
    const owned = await this.storage.listEpochKeys(identity.pubkey);
    return owned.find((e) => e.isCurrent === 1) ?? owned[0] ?? null;
  }

  /**
   * Ensures the rider has an active Followers Epoch and publishes a self-wrapped
   * NIP-44 v2 `kind 1303` backup grant so second-device NIP-49 recovery restores
   * access to all historical private rides automatically.
   */
  public async ensureOwnedFollowerEpoch(): Promise<EpochKeyRecord> {
    const existing = await this.getCurrentFollowerEpoch();
    if (existing) {
      return existing;
    }

    const identity = await this.ensureIdentity();
    const config = await this.getConfig();
    const epoch = createFollowerEpoch(identity.pubkey, 1, []);
    const record: EpochKeyRecord = {
      epochId: epoch.epochId,
      ownerPubkey: identity.pubkey,
      version: epoch.version,
      keyBytes: epoch.keyBytes,
      memberPubkeys: [],
      createdAt: epoch.createdAt,
      isCurrent: 1,
    };
    await this.storage.upsertEpochKey(record);

    const selfGrant = this.useGiftWrapGrants
      ? createGiftWrappedEpochKeyGrant(epoch, identity.pubkey, identity.secretKey)
      : createEpochKeyGrantEvent(epoch, identity.pubkey, identity.secretKey);
    await this.transport.publish(config.relays, selfGrant);
    return record;
  }

  /**
   * Grants a follower access to the rider's current Followers Epoch by sending
   * them a NIP-44 v2 wrapped `kind 1303` key grant.
   */
  public async grantFollowerAccess(followerPubkey: string): Promise<EpochKeyRecord> {
    const normalized = followerPubkey.trim().toLowerCase();
    if (!isPubkeyHex(normalized)) {
      throw new ProtocolValidationError(
        "INVALID_VALUE",
        `Follower pubkey must be 64-char lowercase hex, got "${followerPubkey}"`,
      );
    }

    const identity = await this.ensureIdentity();
    if (normalized === identity.pubkey) {
      return this.ensureOwnedFollowerEpoch();
    }

    const config = await this.getConfig();
    const current = await this.ensureOwnedFollowerEpoch();

    const updatedMembers = current.memberPubkeys.includes(normalized)
      ? current.memberPubkeys
      : [...current.memberPubkeys, normalized];

    const updated: EpochKeyRecord = {
      ...current,
      memberPubkeys: updatedMembers,
    };
    await this.storage.upsertEpochKey(updated);

    const grantEvent = this.useGiftWrapGrants
      ? createGiftWrappedEpochKeyGrant(updated, normalized, identity.secretKey)
      : createEpochKeyGrantEvent(updated, normalized, identity.secretKey);
    await this.transport.publish(config.relays, grantEvent);
    return updated;
  }

  /**
   * Revokes a follower's access by rotating to a brand-new random Epoch Broadcast
   * Key (version + 1) and distributing NIP-44 v2 grants only to remaining members
   * plus a self-grant for multi-device recovery. The revoked follower cannot
   * decrypt any future followers-only rides.
   */
  public async revokeFollowerAccess(followerPubkey: string): Promise<EpochKeyRecord> {
    const normalized = followerPubkey.trim().toLowerCase();
    if (!isPubkeyHex(normalized)) {
      throw new ProtocolValidationError(
        "INVALID_VALUE",
        `Follower pubkey must be 64-char lowercase hex, got "${followerPubkey}"`,
      );
    }

    const identity = await this.ensureIdentity();
    const config = await this.getConfig();
    const current = await this.ensureOwnedFollowerEpoch();

    const remainingMembers = current.memberPubkeys.filter(
      (pk) => pk !== normalized,
    );

    // Retire previous epoch (keep its key stored locally so historical rides stay readable)
    await this.storage.upsertEpochKey({
      ...current,
      isCurrent: 0,
    });

    const nextEpoch = createFollowerEpoch(
      identity.pubkey,
      current.version + 1,
      remainingMembers,
    );
    const nextRecord: EpochKeyRecord = {
      epochId: nextEpoch.epochId,
      ownerPubkey: identity.pubkey,
      version: nextEpoch.version,
      keyBytes: nextEpoch.keyBytes,
      memberPubkeys: remainingMembers,
      createdAt: nextEpoch.createdAt,
      isCurrent: 1,
    };
    await this.storage.upsertEpochKey(nextRecord);

    // Publish self-grant + grants to all remaining authorized followers
    const recipients = [identity.pubkey, ...remainingMembers];
    for (const recipient of recipients) {
      const grantEvent = this.useGiftWrapGrants
        ? createGiftWrappedEpochKeyGrant(nextRecord, recipient, identity.secretKey)
        : createEpochKeyGrantEvent(nextRecord, recipient, identity.secretKey);
      await this.transport.publish(config.relays, grantEvent);
    }

    return nextRecord;
  }

  /**
   * Zero-cost selective single-ride sharing: re-wraps only the ride's 32-byte
   * DEK to `recipientPubkey` via NIP-44 v2 (`kind 1303`), without re-uploading
   * the telemetry blob to Blossom or adding the recipient to the followers epoch.
   */
  public async sharePrivateRideWith(
    eventId: string,
    recipientPubkey: string,
  ): Promise<void> {
    const normalized = recipientPubkey.trim().toLowerCase();
    if (!isPubkeyHex(normalized)) {
      throw new ProtocolValidationError(
        "INVALID_VALUE",
        `Recipient pubkey must be 64-char lowercase hex, got "${recipientPubkey}"`,
      );
    }

    const identity = await this.ensureIdentity();
    const config = await this.getConfig();
    const record = await this.storage.getActivity(eventId);
    if (!record) {
      throw new Error(`Activity ${eventId} not found in local store`);
    }
    if (record.pubkey !== identity.pubkey) {
      throw new Error("Only the activity author can share a private ride DEK");
    }
    if (
      record.manifest.privacy.mode !== "followers" ||
      record.manifest.blob.encryption === null
    ) {
      throw new Error("Activity is already public; selective DEK sharing applies only to private rides");
    }

    const dekBytes = base64ToBytes(record.manifest.blob.encryption.dek_b64);
    const grantEvent = this.useGiftWrapGrants
      ? createGiftWrappedRideDekGrant(
          record.eventId,
          record.manifest.blob.hash,
          dekBytes,
          normalized,
          identity.secretKey,
        )
      : createRideDekGrantEvent(
          record.eventId,
          record.manifest.blob.hash,
          dekBytes,
          normalized,
          identity.secretKey,
        );
    await this.transport.publish(config.relays, grantEvent);
  }

  /**
   * Pure preview helper for UI pre-publish verification: parses FIT bytes and
   * applies stored privacy zones without persisting or uploading anything.
   */
  public async previewFitRedaction(
    fitBytes: Uint8Array,
  ): Promise<FitRedactionPreview> {
    const config = await this.getConfig();
    const normalized = parseFit(fitBytes);
    const sanitized = redactActivity(normalized, config.privacyZones);
    return {
      sanitized,
      privacyZonesCount: config.privacyZones.length,
    };
  }

  /**
   * Core blob-first, event-second publish pipeline accepting any NormalizedActivity.
   * 1. Persist local record (`local`) + cache compressed blob
   * 2. Upload blob to Blossom -> `blob_uploaded` (or `failed_upload`)
   * 3. Publish signed kind 1301 to relays -> `published` (or `failed_publish`)
   */
  public async publishNormalizedActivity(
    activity: NormalizedActivity,
    options: PublishActivityOptions = {},
  ): Promise<PublishActivityResult> {
    const visibility: ActivityPrivacyMode = options.visibility ?? "public";
    const identity = await this.ensureIdentity();
    const config = await this.getConfig();

    const sanitized = redactActivity(activity, config.privacyZones);
    const telemetryJson = serializeTelemetryV1(sanitized.telemetry);
    const gzippedBytes = await this.compression.gzip(
      utf8Encoder.encode(telemetryJson),
    );

    let wireBlobBytes: Uint8Array = gzippedBytes;
    let manifest: ActivityManifestV1;
    let event: ActivityEvent;
    let sha256: string;

    if (visibility === "followers") {
      const activeEpoch = await this.ensureOwnedFollowerEpoch();
      const dek = generateAes256Key();
      wireBlobBytes = await encryptTelemetryBlob(gzippedBytes, dek);
      // Invariant #2 + M2 §6.2: hash strictly over ciphertext bytes so neither
      // relays nor Blossom ever see plaintext hashes
      sha256 = await this.crypto.sha256(wireBlobBytes);

      manifest = {
        type: ACTIVITY_MANIFEST_TYPE,
        sport: sanitized.summary.sport,
        start_time: sanitized.summary.start_time,
        end_time: sanitized.summary.end_time,
        duration_s: sanitized.summary.duration_s,
        distance_m: sanitized.summary.distance_m,
        elevation_gain_m: sanitized.summary.elevation_gain_m,
        preview: sanitized.preview,
        extensions: sanitized.extensions,
        blob: {
          hash: sha256,
          size_bytes: wireBlobBytes.byteLength,
          encoding: "gzip",
          schema: TELEMETRY_SCHEMA_VERSION,
          encryption: {
            scheme: BLOB_ENCRYPTION_SCHEME_V1,
            dek_b64: bytesToBase64(dek),
          },
        },
        privacy: {
          mode: "followers",
          redacted: sanitized.redacted,
        },
      };

      event = await createEncryptedActivityEvent(
        manifest,
        dek,
        identity.secretKey,
        {
          mode: "epoch",
          epochId: activeEpoch.epochId,
          epochKey: activeEpoch.keyBytes,
        },
      );
    } else {
      sha256 = await this.crypto.sha256(gzippedBytes);

      manifest = {
        type: ACTIVITY_MANIFEST_TYPE,
        sport: sanitized.summary.sport,
        start_time: sanitized.summary.start_time,
        end_time: sanitized.summary.end_time,
        duration_s: sanitized.summary.duration_s,
        distance_m: sanitized.summary.distance_m,
        elevation_gain_m: sanitized.summary.elevation_gain_m,
        preview: sanitized.preview,
        extensions: sanitized.extensions,
        blob: {
          hash: sha256,
          size_bytes: gzippedBytes.byteLength,
          encoding: "gzip",
          schema: TELEMETRY_SCHEMA_VERSION,
          encryption: null,
        },
        privacy: {
          mode: "public",
          redacted: sanitized.redacted,
        },
      };

      event = createActivityEvent(manifest, identity.secretKey);
    }

    // State 1: local
    const storedRecord: StoredActivity = {
      eventId: event.id,
      pubkey: event.pubkey,
      startTime: manifest.start_time,
      publishStatus: "local",
      event,
      manifest,
      lastError: null,
    };
    await this.storage.upsertActivity(storedRecord);
    await this.storage.putCachedBlob(sha256, wireBlobBytes);

    // State 2: blob_uploaded (blob-first invariant)
    try {
      await this.blobStore.upload(wireBlobBytes, identity.secretKey);
      await this.storage.updateActivityStatus(event.id, "blob_uploaded", null);
    } catch (err) {
      await this.storage.updateActivityStatus(
        event.id,
        "failed_upload",
        errorToMessage(err),
      );
      throw err;
    }

    // State 3: published (event-second invariant)
    try {
      await this.transport.publish(config.relays, event);
      await this.storage.updateActivityStatus(event.id, "published", null);
    } catch (err) {
      await this.storage.updateActivityStatus(
        event.id,
        "failed_publish",
        errorToMessage(err),
      );
      throw err;
    }

    return { event, manifest, sha256 };
  }

  public async importAndPublishFit(
    fitBytes: Uint8Array,
    options: PublishActivityOptions = {},
  ): Promise<PublishActivityResult> {
    const normalized = parseFit(fitBytes);
    return this.publishNormalizedActivity(normalized, options);
  }

  public async retryPublish(eventId: string): Promise<PublishActivityResult> {
    const record = await this.storage.getActivity(eventId);
    if (!record) {
      throw new Error(`Cannot retry publish: activity ${eventId} not found`);
    }
    const identity = await this.ensureIdentity();
    const config = await this.getConfig();
    const sha256 = record.manifest.blob.hash;

    if (record.publishStatus === "published") {
      return {
        event: record.event as ActivityEvent,
        manifest: record.manifest,
        sha256,
      };
    }

    if (
      record.publishStatus === "local" ||
      record.publishStatus === "failed_upload"
    ) {
      const cachedBlob = await this.storage.getCachedBlob(sha256);
      if (!cachedBlob) {
        throw new Error(
          `Cannot retry upload for ${eventId}: compressed blob ${sha256} is missing from local cache`,
        );
      }
      try {
        await this.blobStore.upload(cachedBlob, identity.secretKey);
        await this.storage.updateActivityStatus(eventId, "blob_uploaded", null);
      } catch (err) {
        await this.storage.updateActivityStatus(
          eventId,
          "failed_upload",
          errorToMessage(err),
        );
        throw err;
      }
    }

    // For `blob_uploaded` or `failed_publish`, skip Blossom upload and only publish event
    try {
      await this.transport.publish(config.relays, record.event);
      await this.storage.updateActivityStatus(eventId, "published", null);
    } catch (err) {
      await this.storage.updateActivityStatus(
        eventId,
        "failed_publish",
        errorToMessage(err),
      );
      throw err;
    }

    return {
      event: record.event as ActivityEvent,
      manifest: record.manifest,
      sha256,
    };
  }

  /**
   * Explicit foreground sync: fetches kind 5 deletions and kind 1301 activities
   * for self + follows, verifies all signatures and schemas, applies author-matched
   * tombstones, deduplicates by event ID, and never auto-downloads blobs.
   */
  public async syncFeed(): Promise<SyncFeedResult> {
    const identity = await this.ensureIdentity();
    const config = await this.getConfig();
    const follows = await this.storage.listFollows();

    const authors = Array.from(
      new Set([identity.pubkey, ...follows.map((f) => f.pubkey)]),
    );

    let appliedDeletions = 0;
    let fetchedActivities = 0;
    let storedActivities = 0;
    let skippedInvalid = 0;

    try {
      const [rawDeletions, rawActivities, rawGrants] = await Promise.all([
        this.transport.queryDeletions(config.relays, authors),
        this.transport.queryActivities(config.relays, authors),
        this.transport.queryKeyGrants
          ? this.transport.queryKeyGrants(config.relays, identity.pubkey, authors)
          : Promise.resolve([]),
      ]);

      const authorSet = new Set(authors);
      // Process verified NIP-59 kind 1059 & NIP-44 kind 1303 key grants
      for (const rawGrant of rawGrants) {
        const grant = verifyAndUnwrapKeyGrant(
          rawGrant,
          identity.secretKey,
          identity.pubkey,
        );
        if (!grant || !authorSet.has(grant.ownerPubkey)) {
          skippedInvalid += 1;
          continue;
        }
        if (grant.kind === "epoch") {
          const existingEpoch = await this.storage.getEpochKey(grant.epochId);
          if (!existingEpoch) {
            await this.storage.upsertEpochKey({
              epochId: grant.epochId,
              ownerPubkey: grant.ownerPubkey,
              version: grant.version,
              keyBytes: grant.keyBytes,
              memberPubkeys: [],
              createdAt: grant.createdAt,
              isCurrent: 0,
            });
          }
        } else {
          await this.storage.upsertRideKey({
            eventId: grant.targetEventId,
            ownerPubkey: grant.ownerPubkey,
            blobHash: grant.blobHash,
            dekBytes: grant.dekBytes,
            createdAt: grant.createdAt,
          });
        }
      }

      // Apply verified kind 5 tombstones keyed by (targetEventId, authorPubkey)
      for (const del of rawDeletions) {
        if (!isValidDeletionEvent(del)) {
          skippedInvalid += 1;
          continue;
        }
        for (const tag of del.tags) {
          if (tag.length >= 2 && tag[0] === "e" && tag[1]) {
            await this.storage.putTombstone({
              targetEventId: tag[1],
              authorPubkey: del.pubkey,
              deletionEventId: del.id,
              createdAt: del.created_at,
            });
            appliedDeletions += 1;
          }
        }
      }

      const tombstones = await this.storage.listTombstones();
      const tombstoneKeys = new Set(
        tombstones.map((t) => `${t.targetEventId}:${t.authorPubkey}`),
      );

      fetchedActivities = rawActivities.length;
      const seenEventIds = new Set<string>();

      for (const raw of rawActivities) {
        let event: ActivityEvent;
        let manifest: ActivityManifestV1;

        if (isEncryptedActivityEvent(raw)) {
          const verifiedEnc = verifyEncryptedActivityEnvelope(raw);
          if (!verifiedEnc.ok) {
            skippedInvalid += 1;
            continue;
          }

          if (seenEventIds.has(verifiedEnc.event.id)) {
            continue;
          }
          if (tombstoneKeys.has(`${verifiedEnc.event.id}:${verifiedEnc.event.pubkey}`)) {
            seenEventIds.add(verifiedEnc.event.id);
            continue;
          }
          const existingEnc = await this.storage.getActivity(verifiedEnc.event.id);
          if (existingEnc) {
            seenEventIds.add(verifiedEnc.event.id);
            continue;
          }

          try {
            const decrypted = await decryptActivityEnvelope(
              verifiedEnc.event,
              verifiedEnc.envelope,
              verifiedEnc.blobHash,
              {
                recipientSecretKey: identity.secretKey,
                recipientPubkey: identity.pubkey,
                getRideDek: async (targetId) => {
                  const rk = await this.storage.getRideKey(targetId);
                  return rk && rk.ownerPubkey === verifiedEnc.event.pubkey
                    ? rk.dekBytes
                    : undefined;
                },
                getEpochKey: async (ownerPk, epochId) => {
                  const ek = await this.storage.getEpochKey(epochId);
                  return ek && ek.ownerPubkey === ownerPk
                    ? ek.keyBytes
                    : undefined;
                },
              },
            );
            event = verifiedEnc.event;
            manifest = decrypted.manifest;
          } catch {
            // Unauthorized viewer (or rotated epoch): skip opaque event cleanly
            skippedInvalid += 1;
            continue;
          }
        } else {
          const verified = verifyActivityEvent(raw);
          if (!verified.ok) {
            skippedInvalid += 1;
            continue;
          }
          event = verified.event;
          manifest = verified.manifest;
        }
        if (seenEventIds.has(event.id)) {
          continue;
        }
        seenEventIds.add(event.id);

        if (tombstoneKeys.has(`${event.id}:${event.pubkey}`)) {
          continue;
        }

        const existing = await this.storage.getActivity(event.id);
        if (existing) {
          continue;
        }

        await this.storage.upsertActivity({
          eventId: event.id,
          pubkey: event.pubkey,
          startTime: manifest.start_time,
          publishStatus:
            event.pubkey === identity.pubkey ? "published" : "remote",
          event,
          manifest,
          lastError: null,
        });
        storedActivities += 1;
      }

      this.lastSyncAt = Math.floor(Date.now() / 1000);
      this.lastSyncError = null;
    } catch (err) {
      this.lastSyncError = errorToMessage(err);
      throw err;
    }

    return {
      fetchedActivities,
      storedActivities,
      appliedDeletions,
      skippedInvalid,
    };
  }

  public async listVisibleActivities(): Promise<StoredActivity[]> {
    const [activities, tombstones] = await Promise.all([
      this.storage.listActivities(),
      this.storage.listTombstones(),
    ]);

    const tombstoned = new Set(
      tombstones.map((t) => `${t.targetEventId}:${t.authorPubkey}`),
    );

    return activities.filter(
      (act) => !tombstoned.has(`${act.eventId}:${act.pubkey}`),
    );
  }

  /**
   * Lazy-loads telemetry for a specific activity: serves from local LRU cache on
   * hit, otherwise downloads from Blossom (with SHA-256 verification), caches,
   * decompresses, and strictly parses telemetry.v1.
   */
  public async loadTelemetryBlob(eventId: string): Promise<TelemetryBlobV1> {
    const activity = await this.storage.getActivity(eventId);
    if (!activity) {
      throw new Error(`Activity ${eventId} not found in local store`);
    }

    const expectedSha256 = activity.manifest.blob.hash;
    let wireBlobBytes = await this.storage.getCachedBlob(expectedSha256);

    if (!wireBlobBytes) {
      wireBlobBytes = await this.blobStore.download(expectedSha256);
      await this.storage.putCachedBlob(expectedSha256, wireBlobBytes);
    }

    let gzippedBytes: Uint8Array;
    if (activity.manifest.blob.encryption !== null) {
      const dek = base64ToBytes(activity.manifest.blob.encryption.dek_b64);
      gzippedBytes = await decryptTelemetryBlob(wireBlobBytes, dek);
    } else {
      gzippedBytes = wireBlobBytes;
    }

    const rawJsonBytes = await this.compression.gunzip(gzippedBytes);
    const jsonText = utf8Decoder.decode(rawJsonBytes);
    return parseTelemetryV1(jsonText);
  }

  /**
   * Signs a NIP-09 kind 5 deletion request, stores a local tombstone immediately,
   * and best-effort publishes kind 5 to configured relays.
   */
  public async requestDelete(eventId: string): Promise<void> {
    const identity = await this.ensureIdentity();
    const config = await this.getConfig();
    const record = await this.storage.getActivity(eventId);

    if (!record) {
      throw new Error(`Cannot delete activity ${eventId}: not found locally`);
    }
    if (record.pubkey !== identity.pubkey) {
      throw new Error("Cannot request deletion for an activity owned by another pubkey");
    }

    const deletionEvent = finalizeEvent(
      {
        kind: DELETION_EVENT_KIND,
        created_at: Math.floor(Date.now() / 1000),
        tags: [["e", eventId]],
        content: "Activity deletion request",
      },
      identity.secretKey,
    );

    await this.storage.putTombstone({
      targetEventId: eventId,
      authorPubkey: identity.pubkey,
      deletionEventId: deletionEvent.id,
      createdAt: deletionEvent.created_at,
    });

    try {
      await this.transport.publish(config.relays, deletionEvent);
    } catch {
      // Best-effort relay notification; local tombstone is already authoritative
    }
  }

  /**
   * Exports the local secp256k1 secret key as a password-encrypted NIP-49
   * `ncryptsec1...` string (defaults to LOG_N = 16 / 64 MiB for mobile safety).
   */
  public async exportEncryptedBackup(
    password: string,
    logN: number = DEFAULT_NIP49_LOG_N,
  ): Promise<string> {
    const identity = await this.ensureIdentity();
    return encryptSecretKey(identity.secretKey, password, logN);
  }

  /**
   * Decrypts a NIP-49 `ncryptsec1...` backup and replaces the active local
   * identity in IndexedDB so the rider can recover on a new device/browser.
   */
  public async restoreIdentityFromBackup(
    ncryptsec: string,
    password: string,
  ): Promise<IdentityRecord> {
    const decrypted = decryptSecretKey(ncryptsec, password);
    const restored: IdentityRecord = {
      id: "self",
      secretKey: decrypted.secretKey,
      pubkey: decrypted.pubkey,
    };
    await this.storage.saveIdentity(restored);
    return restored;
  }

  /**
   * Applies a validated pilot invite: updates relay and Blossom endpoints while
   * preserving existing privacy zones, and adds any new club follows.
   */
  public async applyPilotInvite(
    invite: PilotInviteV1,
  ): Promise<ApplyPilotInviteResult> {
    const validated = validatePilotInvite(invite);
    const identity = await this.ensureIdentity();
    const config = await this.saveConfig({
      relays: validated.relays,
      blossomUrl: validated.blossomUrl,
    });

    let addedFollows = 0;
    if (validated.follows && validated.follows.length > 0) {
      const existing = await this.storage.listFollows();
      const existingSet = new Set(existing.map((f) => f.pubkey));
      for (const follow of validated.follows) {
        if (follow.pubkey === identity.pubkey || existingSet.has(follow.pubkey)) {
          continue;
        }
        await this.addFollow(follow.pubkey, follow.alias ?? "");
        existingSet.add(follow.pubkey);
        addedFollows += 1;
      }
    }

    return { config, addedFollows };
  }

  public async getDiagnostics(): Promise<DiagnosticsSnapshot> {
    const [config, activities, cacheStats] = await Promise.all([
      this.getConfig(),
      this.storage.listActivities(),
      this.storage.getBlobCacheStats(),
    ]);

    const failedPublishCount = activities.filter(
      (a) =>
        a.publishStatus === "failed_upload" ||
        a.publishStatus === "failed_publish",
    ).length;

    return {
      relays: config.relays.slice(),
      blossomUrl: config.blossomUrl,
      lastSyncAt: this.lastSyncAt,
      lastSyncError: this.lastSyncError,
      lastBlossomStatus: this.getLastBlossomStatus
        ? this.getLastBlossomStatus()
        : null,
      failedPublishCount,
      blobCacheBytes: cacheStats.totalBytes,
      blobCacheCount: cacheStats.entryCount,
    };
  }
}
