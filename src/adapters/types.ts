import type {
  ActivityManifestV1,
  NostrEvent,
  PrivacyZone,
} from "../protocol/types";

export interface CryptoAdapter {
  /** Computes lowercase 64-character hex SHA-256 over the exact input bytes. */
  sha256(bytes: Uint8Array): Promise<string>;
}

export interface CompressionAdapter {
  gzip(bytes: Uint8Array): Promise<Uint8Array>;
  gunzip(bytes: Uint8Array): Promise<Uint8Array>;
}

export interface TransportAdapter {
  publish(relays: string[], event: NostrEvent): Promise<void>;
  queryActivities(
    relays: string[],
    authors: string[],
    since?: number,
  ): Promise<NostrEvent[]>;
  queryDeletions(
    relays: string[],
    authors: string[],
    since?: number,
  ): Promise<NostrEvent[]>;
  /** Optional (M2): queries NIP-44 wrapped kind 1303 key grants addressed to recipientPubkey. */
  queryKeyGrants?(
    relays: string[],
    recipientPubkey: string,
    authors?: string[],
    since?: number,
  ): Promise<NostrEvent[]>;
  close(relays?: string[]): void;
}

export interface BlobUploadResult {
  sha256: string;
  sizeBytes: number;
}

export interface BlobStoreAdapter {
  upload(bytes: Uint8Array, secretKey: Uint8Array): Promise<BlobUploadResult>;
  download(expectedSha256: string): Promise<Uint8Array>;
}

export interface IdentityRecord {
  id: "self";
  secretKey: Uint8Array;
  pubkey: string;
}

export interface AppConfig {
  id: "default";
  relays: string[];
  blossomUrl: string;
  privacyZones: PrivacyZone[];
}

export interface FollowRecord {
  pubkey: string;
  alias: string;
  addedAt: number;
}

export type PublishStatus =
  | "local"
  | "blob_uploaded"
  | "published"
  | "failed_upload"
  | "failed_publish"
  | "remote";

export interface StoredActivity {
  eventId: string;
  pubkey: string;
  startTime: number;
  publishStatus: PublishStatus;
  event: NostrEvent;
  manifest: ActivityManifestV1;
  lastError: string | null;
}

export interface TombstoneRecord {
  targetEventId: string;
  authorPubkey: string;
  deletionEventId: string;
  createdAt: number;
}

export interface CachedBlobRecord {
  sha256: string;
  bytes: Uint8Array;
  sizeBytes: number;
  lastAccessedAt: number;
}

export interface BlobCacheStats {
  totalBytes: number;
  entryCount: number;
}

export interface EpochKeyRecord {
  epochId: string;
  ownerPubkey: string;
  version: number;
  keyBytes: Uint8Array;
  memberPubkeys: string[];
  createdAt: number;
  isCurrent: number; // 1 = active owned epoch, 0 = historical / remote
}

export interface RideKeyRecord {
  eventId: string;
  ownerPubkey: string;
  blobHash: string;
  dekBytes: Uint8Array;
  createdAt: number;
}

export interface StorageAdapter {
  getIdentity(): Promise<IdentityRecord | undefined>;
  saveIdentity(identity: IdentityRecord): Promise<void>;

  getConfig(): Promise<AppConfig | undefined>;
  saveConfig(config: AppConfig): Promise<void>;

  listFollows(): Promise<FollowRecord[]>;
  upsertFollow(follow: FollowRecord): Promise<void>;
  removeFollow(pubkey: string): Promise<void>;

  getActivity(eventId: string): Promise<StoredActivity | undefined>;
  listActivities(): Promise<StoredActivity[]>;
  upsertActivity(record: StoredActivity): Promise<void>;
  updateActivityStatus(
    eventId: string,
    status: PublishStatus,
    lastError?: string | null,
  ): Promise<void>;

  listTombstones(): Promise<TombstoneRecord[]>;
  putTombstone(record: TombstoneRecord): Promise<void>;

  getCachedBlob(sha256: string): Promise<Uint8Array | undefined>;
  putCachedBlob(sha256: string, bytes: Uint8Array): Promise<void>;
  getBlobCacheStats(): Promise<BlobCacheStats>;

  getEpochKey(epochId: string): Promise<EpochKeyRecord | undefined>;
  listEpochKeys(ownerPubkey?: string): Promise<EpochKeyRecord[]>;
  upsertEpochKey(record: EpochKeyRecord): Promise<void>;

  getRideKey(eventId: string): Promise<RideKeyRecord | undefined>;
  upsertRideKey(record: RideKeyRecord): Promise<void>;

  close(): void;
}

function bytesToHex(bytes: Uint8Array): string {
  let hex = "";
  for (let i = 0; i < bytes.length; i++) {
    hex += bytes[i]!.toString(16).padStart(2, "0");
  }
  return hex;
}

function toArrayBufferBacked(bytes: Uint8Array): Uint8Array<ArrayBuffer> {
  const copy = new Uint8Array(bytes.byteLength);
  copy.set(bytes);
  return copy;
}

export const webCryptoAdapter: CryptoAdapter = {
  async sha256(bytes: Uint8Array): Promise<string> {
    if (!globalThis.crypto?.subtle) {
      throw new Error("Web Crypto SubtleCrypto API is not available in this runtime");
    }
    const digest = await globalThis.crypto.subtle.digest(
      "SHA-256",
      toArrayBufferBacked(bytes),
    );
    return bytesToHex(new Uint8Array(digest));
  },
};

async function pipeThroughTransform(
  input: Uint8Array,
  transform: TransformStream<Uint8Array, Uint8Array>,
): Promise<Uint8Array> {
  const writer = transform.writable.getWriter();
  const reader = transform.readable.getReader();
  const safeInput = toArrayBufferBacked(input);

  const writePromise = (async () => {
    try {
      await writer.write(safeInput);
      await writer.close();
    } catch (err) {
      await writer.abort(err).catch(() => undefined);
      throw err;
    }
  })();

  const readPromise = (async () => {
    const chunks: Uint8Array[] = [];
    let totalLength = 0;
    try {
      while (true) {
        const { done, value } = await reader.read();
        if (done) {
          break;
        }
        chunks.push(value);
        totalLength += value.byteLength;
      }
    } finally {
      reader.releaseLock();
    }

    const result = new Uint8Array(totalLength);
    let offset = 0;
    for (const chunk of chunks) {
      result.set(chunk, offset);
      offset += chunk.byteLength;
    }
    return result;
  })();

  const [, output] = await Promise.all([writePromise, readPromise]);
  return output;
}

export const nodeOrWebCompressionAdapter: CompressionAdapter = {
  async gzip(bytes: Uint8Array): Promise<Uint8Array> {
    if (typeof CompressionStream === "undefined") {
      throw new Error("CompressionStream API is not available in this runtime");
    }
    const stream = new CompressionStream("gzip") as unknown as TransformStream<
      Uint8Array,
      Uint8Array
    >;
    return pipeThroughTransform(bytes, stream);
  },

  async gunzip(bytes: Uint8Array): Promise<Uint8Array> {
    if (typeof DecompressionStream === "undefined") {
      throw new Error("DecompressionStream API is not available in this runtime");
    }
    const stream = new DecompressionStream("gzip") as unknown as TransformStream<
      Uint8Array,
      Uint8Array
    >;
    return pipeThroughTransform(bytes, stream);
  },
};
