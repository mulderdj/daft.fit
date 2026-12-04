import { Dexie, type Table } from "dexie";
import type {
  AppConfig,
  BlobCacheStats,
  CachedBlobRecord,
  EpochKeyRecord,
  FollowRecord,
  IdentityRecord,
  PublishStatus,
  RideKeyRecord,
  StorageAdapter,
  StoredActivity,
  TombstoneRecord,
} from "./types";

const DEFAULT_DB_NAME = "activity-feed-m1";
const DEFAULT_MAX_BLOB_CACHE_BYTES = 100 * 1024 * 1024; // 100 MB

class ActivityFeedDatabase extends Dexie {
  public identity!: Table<IdentityRecord, "self">;
  public config!: Table<AppConfig, "default">;
  public follows!: Table<FollowRecord, string>;
  public activities!: Table<StoredActivity, string>;
  public tombstones!: Table<TombstoneRecord, [string, string]>;
  public blobCache!: Table<CachedBlobRecord, string>;
  public epochKeys!: Table<EpochKeyRecord, string>;
  public rideKeys!: Table<RideKeyRecord, string>;

  constructor(
    dbName: string,
    indexedDBImpl?: IDBFactory,
    IDBKeyRangeImpl?: typeof IDBKeyRange,
  ) {
    if (indexedDBImpl !== undefined) {
      super(dbName, {
        indexedDB: indexedDBImpl,
        IDBKeyRange: IDBKeyRangeImpl,
      });
    } else {
      super(dbName);
    }

    this.version(1).stores({
      identity: "id",
      config: "id",
      follows: "pubkey, addedAt",
      activities: "eventId, pubkey, startTime, publishStatus",
      tombstones: "[targetEventId+authorPubkey], targetEventId, authorPubkey, createdAt",
      blobCache: "sha256, lastAccessedAt",
    });

    this.version(2).stores({
      identity: "id",
      config: "id",
      follows: "pubkey, addedAt",
      activities: "eventId, pubkey, startTime, publishStatus",
      tombstones: "[targetEventId+authorPubkey], targetEventId, authorPubkey, createdAt",
      blobCache: "sha256, lastAccessedAt",
      epochKeys: "epochId, ownerPubkey, [ownerPubkey+isCurrent]",
      rideKeys: "eventId, ownerPubkey",
    });
  }
}

export interface DexieStorageOptions {
  dbName?: string;
  maxBlobCacheBytes?: number;
  indexedDB?: IDBFactory;
  IDBKeyRange?: typeof IDBKeyRange;
}

function toUint8Array(value: Uint8Array): Uint8Array {
  return value instanceof Uint8Array ? value : new Uint8Array(value);
}

export class DexieStorageAdapter implements StorageAdapter {
  private readonly db: ActivityFeedDatabase;
  private readonly maxBlobCacheBytes: number;
  private lastAccessTick = 0;

  constructor(options: DexieStorageOptions = {}) {
    const dbName = options.dbName ?? DEFAULT_DB_NAME;
    this.maxBlobCacheBytes =
      options.maxBlobCacheBytes ?? DEFAULT_MAX_BLOB_CACHE_BYTES;
    this.db = new ActivityFeedDatabase(
      dbName,
      options.indexedDB,
      options.IDBKeyRange,
    );
  }

  private nextAccessTick(): number {
    const now = Date.now();
    this.lastAccessTick = now > this.lastAccessTick ? now : this.lastAccessTick + 1;
    return this.lastAccessTick;
  }

  public async getIdentity(): Promise<IdentityRecord | undefined> {
    const rec = await this.db.identity.get("self");
    if (!rec) {
      return undefined;
    }
    return {
      ...rec,
      secretKey: toUint8Array(rec.secretKey),
    };
  }

  public async saveIdentity(identity: IdentityRecord): Promise<void> {
    await this.db.identity.put({
      id: "self",
      secretKey: new Uint8Array(identity.secretKey),
      pubkey: identity.pubkey,
    });
  }

  public async getConfig(): Promise<AppConfig | undefined> {
    return this.db.config.get("default");
  }

  public async saveConfig(config: AppConfig): Promise<void> {
    await this.db.config.put({
      id: "default",
      relays: config.relays.slice(),
      blossomUrl: config.blossomUrl,
      privacyZones: config.privacyZones.map((z) => ({ ...z })),
    });
  }

  public async listFollows(): Promise<FollowRecord[]> {
    return this.db.follows.orderBy("addedAt").toArray();
  }

  public async upsertFollow(follow: FollowRecord): Promise<void> {
    await this.db.follows.put({ ...follow });
  }

  public async removeFollow(pubkey: string): Promise<void> {
    await this.db.follows.delete(pubkey);
  }

  public async getActivity(eventId: string): Promise<StoredActivity | undefined> {
    return this.db.activities.get(eventId);
  }

  public async listActivities(): Promise<StoredActivity[]> {
    return this.db.activities.orderBy("startTime").reverse().toArray();
  }

  public async upsertActivity(record: StoredActivity): Promise<void> {
    await this.db.activities.put(record);
  }

  public async updateActivityStatus(
    eventId: string,
    status: PublishStatus,
    lastError: string | null = null,
  ): Promise<void> {
    await this.db.activities.update(eventId, {
      publishStatus: status,
      lastError,
    });
  }

  public async listTombstones(): Promise<TombstoneRecord[]> {
    return this.db.tombstones.toArray();
  }

  public async putTombstone(record: TombstoneRecord): Promise<void> {
    await this.db.tombstones.put({ ...record });
  }

  public async getCachedBlob(sha256: string): Promise<Uint8Array | undefined> {
    const rec = await this.db.blobCache.get(sha256);
    if (!rec) {
      return undefined;
    }
    await this.db.blobCache.update(sha256, {
      lastAccessedAt: this.nextAccessTick(),
    });
    return toUint8Array(rec.bytes);
  }

  public async putCachedBlob(sha256: string, bytes: Uint8Array): Promise<void> {
    if (bytes.byteLength > this.maxBlobCacheBytes) {
      return;
    }

    const tick = this.nextAccessTick();
    await this.db.transaction("rw", this.db.blobCache, async () => {
      await this.db.blobCache.put({
        sha256,
        bytes: new Uint8Array(bytes),
        sizeBytes: bytes.byteLength,
        lastAccessedAt: tick,
      });

      const entries = await this.db.blobCache.orderBy("lastAccessedAt").toArray();
      let totalBytes = entries.reduce((sum, item) => sum + item.sizeBytes, 0);

      for (const entry of entries) {
        if (totalBytes <= this.maxBlobCacheBytes) {
          break;
        }
        if (entry.sha256 === sha256) {
          continue;
        }
        await this.db.blobCache.delete(entry.sha256);
        totalBytes -= entry.sizeBytes;
      }
    });
  }

  public async getBlobCacheStats(): Promise<BlobCacheStats> {
    const entries = await this.db.blobCache.toArray();
    return {
      totalBytes: entries.reduce((sum, e) => sum + e.sizeBytes, 0),
      entryCount: entries.length,
    };
  }

  public async getEpochKey(epochId: string): Promise<EpochKeyRecord | undefined> {
    const rec = await this.db.epochKeys.get(epochId);
    if (!rec) {
      return undefined;
    }
    return {
      ...rec,
      keyBytes: toUint8Array(rec.keyBytes),
      memberPubkeys: rec.memberPubkeys.slice(),
    };
  }

  public async listEpochKeys(ownerPubkey?: string): Promise<EpochKeyRecord[]> {
    const records =
      ownerPubkey !== undefined
        ? await this.db.epochKeys.where("ownerPubkey").equals(ownerPubkey).toArray()
        : await this.db.epochKeys.toArray();
    return records
      .map((rec) => ({
        ...rec,
        keyBytes: toUint8Array(rec.keyBytes),
        memberPubkeys: rec.memberPubkeys.slice(),
      }))
      .sort((a, b) => b.version - a.version);
  }

  public async upsertEpochKey(record: EpochKeyRecord): Promise<void> {
    await this.db.epochKeys.put({
      ...record,
      keyBytes: new Uint8Array(record.keyBytes),
      memberPubkeys: record.memberPubkeys.slice(),
    });
  }

  public async getRideKey(eventId: string): Promise<RideKeyRecord | undefined> {
    const rec = await this.db.rideKeys.get(eventId);
    if (!rec) {
      return undefined;
    }
    return {
      ...rec,
      dekBytes: toUint8Array(rec.dekBytes),
    };
  }

  public async upsertRideKey(record: RideKeyRecord): Promise<void> {
    await this.db.rideKeys.put({
      ...record,
      dekBytes: new Uint8Array(record.dekBytes),
    });
  }

  public close(): void {
    this.db.close();
  }
}
