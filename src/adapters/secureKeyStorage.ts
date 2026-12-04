import { derivePublicKey } from "../protocol/nostr";
import {
  getCapacitorRuntime,
  isNativeCapacitorRuntime,
  type CapacitorRuntimeLike,
  type CapacitorSecureStoragePlugin,
} from "./capacitorBridge";
import { base64ToUint8Array, uint8ArrayToBase64 } from "./capacitorHttp";
import type {
  AppConfig,
  BlobCacheStats,
  EpochKeyRecord,
  FollowRecord,
  IdentityRecord,
  PublishStatus,
  RideKeyRecord,
  StorageAdapter,
  StoredActivity,
  TombstoneRecord,
} from "./types";

export const SECURE_IDENTITY_KEY_NAME = "activity_feed_secp256k1_sk_v1" as const;

/**
 * StorageAdapter decorator that stores the rider's 32-byte secp256k1 secret key
 * inside iOS Keychain / Android Keystore (`SecureStoragePlugin`) on native
 * Capacitor builds while delegating all non-secret tables to Dexie IndexedDB.
 *
 * - On native builds, IndexedDB only ever receives a zero-length placeholder
 *   for `secretKey` alongside `pubkey`, keeping raw private key material out of
 *   the WebView database.
 * - If a legacy secret key already exists in IndexedDB when upgrading to native,
 *   `getIdentity()` automatically migrates it into Keychain/Keystore and wipes
 *   the raw bytes from IndexedDB.
 * - On web PWAs and Node/Vitest, delegates transparently to the inner store.
 */
export class SecureKeyStorageAdapter implements StorageAdapter {
  private readonly inner: StorageAdapter;
  private readonly securePlugin: CapacitorSecureStoragePlugin | null;

  constructor(
    inner: StorageAdapter,
    runtime: CapacitorRuntimeLike | null = getCapacitorRuntime(),
  ) {
    this.inner = inner;
    this.securePlugin =
      isNativeCapacitorRuntime(runtime) && runtime?.Plugins?.SecureStoragePlugin
        ? runtime.Plugins.SecureStoragePlugin
        : null;
  }

  public get isHardwareBacked(): boolean {
    return this.securePlugin !== null;
  }

  public async getIdentity(): Promise<IdentityRecord | undefined> {
    if (!this.securePlugin) {
      return this.inner.getIdentity();
    }

    try {
      const { value } = await this.securePlugin.get({
        key: SECURE_IDENTITY_KEY_NAME,
      });
      if (typeof value === "string" && value.length > 0) {
        const secretKey = base64ToUint8Array(value);
        if (secretKey.byteLength === 32) {
          return {
            id: "self",
            secretKey,
            pubkey: derivePublicKey(secretKey),
          };
        }
      }
    } catch {
      // Key does not exist yet in native Keychain/Keystore
    }

    // One-time migration from legacy IndexedDB secretKey if present
    const legacy = await this.inner.getIdentity();
    if (legacy && legacy.secretKey.byteLength === 32) {
      await this.saveIdentity(legacy);
      return legacy;
    }

    return undefined;
  }

  public async saveIdentity(identity: IdentityRecord): Promise<void> {
    if (!this.securePlugin) {
      await this.inner.saveIdentity(identity);
      return;
    }

    await this.securePlugin.set({
      key: SECURE_IDENTITY_KEY_NAME,
      value: uint8ArrayToBase64(identity.secretKey),
    });

    // Store only public metadata in IndexedDB; never persist raw secret bytes there
    await this.inner.saveIdentity({
      id: "self",
      secretKey: new Uint8Array(0),
      pubkey: identity.pubkey,
    });
  }

  public getConfig(): Promise<AppConfig | undefined> {
    return this.inner.getConfig();
  }

  public saveConfig(config: AppConfig): Promise<void> {
    return this.inner.saveConfig(config);
  }

  public listFollows(): Promise<FollowRecord[]> {
    return this.inner.listFollows();
  }

  public upsertFollow(follow: FollowRecord): Promise<void> {
    return this.inner.upsertFollow(follow);
  }

  public removeFollow(pubkey: string): Promise<void> {
    return this.inner.removeFollow(pubkey);
  }

  public getActivity(eventId: string): Promise<StoredActivity | undefined> {
    return this.inner.getActivity(eventId);
  }

  public listActivities(): Promise<StoredActivity[]> {
    return this.inner.listActivities();
  }

  public upsertActivity(record: StoredActivity): Promise<void> {
    return this.inner.upsertActivity(record);
  }

  public updateActivityStatus(
    eventId: string,
    status: PublishStatus,
    lastError?: string | null,
  ): Promise<void> {
    return this.inner.updateActivityStatus(eventId, status, lastError);
  }

  public listTombstones(): Promise<TombstoneRecord[]> {
    return this.inner.listTombstones();
  }

  public putTombstone(record: TombstoneRecord): Promise<void> {
    return this.inner.putTombstone(record);
  }

  public getCachedBlob(sha256: string): Promise<Uint8Array | undefined> {
    return this.inner.getCachedBlob(sha256);
  }

  public putCachedBlob(sha256: string, bytes: Uint8Array): Promise<void> {
    return this.inner.putCachedBlob(sha256, bytes);
  }

  public getBlobCacheStats(): Promise<BlobCacheStats> {
    return this.inner.getBlobCacheStats();
  }

  public getEpochKey(epochId: string): Promise<EpochKeyRecord | undefined> {
    return this.inner.getEpochKey(epochId);
  }

  public listEpochKeys(ownerPubkey?: string): Promise<EpochKeyRecord[]> {
    return this.inner.listEpochKeys(ownerPubkey);
  }

  public upsertEpochKey(record: EpochKeyRecord): Promise<void> {
    return this.inner.upsertEpochKey(record);
  }

  public getRideKey(eventId: string): Promise<RideKeyRecord | undefined> {
    return this.inner.getRideKey(eventId);
  }

  public upsertRideKey(record: RideKeyRecord): Promise<void> {
    return this.inner.upsertRideKey(record);
  }

  public close(): void {
    this.inner.close();
  }
}
