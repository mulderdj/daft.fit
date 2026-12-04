import { finalizeEvent, getEventHash, verifyEvent } from "nostr-tools";
import type {
  AppConfig,
  BlobStoreAdapter,
  CompressionAdapter,
  CryptoAdapter,
  FollowRecord,
  IdentityRecord,
  StorageAdapter,
  StoredActivity,
  TransportAdapter,
} from "../adapters/types";
import { parseFit } from "../fit/parseFit";
import { redactActivity, type SanitizedActivity } from "../fit/redactActivity";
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
  DELETION_EVENT_KIND,
  isPubkeyHex,
  ProtocolValidationError,
  TELEMETRY_SCHEMA_VERSION,
  type ActivityEvent,
  type ActivityManifestV1,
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
    return expectedId === raw.id && verifyEvent(raw);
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

  private lastSyncAt: number | null = null;
  private lastSyncError: string | null = null;

  constructor(deps: ActivityServiceDeps) {
    this.storage = deps.storage;
    this.transport = deps.transport;
    this.blobStore = deps.blobStore;
    this.crypto = deps.crypto;
    this.compression = deps.compression;
    this.getLastBlossomStatus = deps.getLastBlossomStatus;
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
  ): Promise<PublishActivityResult> {
    const identity = await this.ensureIdentity();
    const config = await this.getConfig();

    const sanitized = redactActivity(activity, config.privacyZones);
    const telemetryJson = serializeTelemetryV1(sanitized.telemetry);
    const gzippedBytes = await this.compression.gzip(
      utf8Encoder.encode(telemetryJson),
    );
    const sha256 = await this.crypto.sha256(gzippedBytes);

    const manifest: ActivityManifestV1 = {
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

    const event = createActivityEvent(manifest, identity.secretKey);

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
    await this.storage.putCachedBlob(sha256, gzippedBytes);

    // State 2: blob_uploaded (blob-first invariant)
    try {
      await this.blobStore.upload(gzippedBytes, identity.secretKey);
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
  ): Promise<PublishActivityResult> {
    const normalized = parseFit(fitBytes);
    return this.publishNormalizedActivity(normalized);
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
      const [rawDeletions, rawActivities] = await Promise.all([
        this.transport.queryDeletions(config.relays, authors),
        this.transport.queryActivities(config.relays, authors),
      ]);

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
        const verified = verifyActivityEvent(raw);
        if (!verified.ok) {
          skippedInvalid += 1;
          continue;
        }

        const { event, manifest } = verified;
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
    let gzippedBytes = await this.storage.getCachedBlob(expectedSha256);

    if (!gzippedBytes) {
      gzippedBytes = await this.blobStore.download(expectedSha256);
      await this.storage.putCachedBlob(expectedSha256, gzippedBytes);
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
