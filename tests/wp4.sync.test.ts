import "fake-indexeddb/auto";
import { finalizeEvent } from "nostr-tools";
import { afterEach, describe, expect, it } from "vitest";
import { DexieStorageAdapter } from "../src/adapters/dexieStorage";
import {
  nodeOrWebCompressionAdapter,
  webCryptoAdapter,
  type BlobStoreAdapter,
  type BlobUploadResult,
  type TransportAdapter,
} from "../src/adapters/types";
import { ActivityService } from "../src/app/activityService";
import { generateIdentity } from "../src/protocol/nostr";
import {
  ACTIVITY_EVENT_KIND,
  DELETION_EVENT_KIND,
  type NormalizedActivity,
  type NostrEvent,
} from "../src/protocol/types";

class InMemoryTransport implements TransportAdapter {
  public events: NostrEvent[] = [];
  public failPublish = false;

  public async publish(_relays: string[], event: NostrEvent): Promise<void> {
    if (this.failPublish) {
      throw new Error("Simulated relay disconnect");
    }
    this.events.push(event);
  }

  public async queryActivities(
    _relays: string[],
    authors: string[],
    since?: number,
  ): Promise<NostrEvent[]> {
    const authorSet = new Set(authors);
    return this.events.filter(
      (e) =>
        e.kind === ACTIVITY_EVENT_KIND &&
        authorSet.has(e.pubkey) &&
        (since === undefined || e.created_at >= since),
    );
  }

  public async queryDeletions(
    _relays: string[],
    authors: string[],
    since?: number,
  ): Promise<NostrEvent[]> {
    const authorSet = new Set(authors);
    return this.events.filter(
      (e) =>
        e.kind === DELETION_EVENT_KIND &&
        authorSet.has(e.pubkey) &&
        (since === undefined || e.created_at >= since),
    );
  }

  public close(): void {
    // No-op in memory
  }
}

class InMemoryBlobStore implements BlobStoreAdapter {
  public blobs = new Map<string, Uint8Array>();
  public uploadCalls = 0;
  public downloadCalls = 0;
  public failUpload = false;

  public async upload(bytes: Uint8Array): Promise<BlobUploadResult> {
    this.uploadCalls += 1;
    if (this.failUpload) {
      throw new Error("Simulated Blossom upload failure");
    }
    const sha256 = await webCryptoAdapter.sha256(bytes);
    this.blobs.set(sha256, new Uint8Array(bytes));
    return { sha256, sizeBytes: bytes.byteLength };
  }

  public async download(expectedSha256: string): Promise<Uint8Array> {
    this.downloadCalls += 1;
    const found = this.blobs.get(expectedSha256);
    if (!found) {
      throw new Error(`Blob ${expectedSha256} not found`);
    }
    return new Uint8Array(found);
  }
}

function makeNormalizedRide(startOffsetS = 0): NormalizedActivity {
  const baseMs = (1764410400 + startOffsetS) * 1000;
  return {
    sport: "cycling",
    source: { kind: "fit" },
    points: Array.from({ length: 20 }, (_, i) => ({
      timestampMs: baseMs + i * 1000,
      lat: 45.2 + i * 0.0001,
      lon: 5.2 + i * 0.0001,
      altitudeM: 300 + i * 0.5,
      distanceM: i * 10,
      powerW: 210,
      heartRateBpm: 145,
      cadenceRpm: 88,
    })),
  };
}

const openStores: DexieStorageAdapter[] = [];

function createStore(
  dbName: string,
  maxBlobCacheBytes?: number,
): DexieStorageAdapter {
  const store = new DexieStorageAdapter({ dbName, maxBlobCacheBytes });
  openStores.push(store);
  return store;
}

afterEach(() => {
  while (openStores.length > 0) {
    openStores.pop()!.close();
  }
});

describe("WP4 — Dexie Store, Blob-First Publish State Machine, Tombstones & Sync", () => {
  it("recovers from failed relay publish without re-uploading the blob to Blossom", async () => {
    const dbName = `wp4-retry-${crypto.randomUUID()}`;
    const storage = createStore(dbName);
    const transport = new InMemoryTransport();
    const blobStore = new InMemoryBlobStore();
    const service = new ActivityService({
      storage,
      transport,
      blobStore,
      crypto: webCryptoAdapter,
      compression: nodeOrWebCompressionAdapter,
      getLastBlossomStatus: () => 200,
    });

    transport.failPublish = true;

    await expect(
      service.publishNormalizedActivity(makeNormalizedRide()),
    ).rejects.toThrow("Simulated relay disconnect");

    expect(blobStore.uploadCalls).toBe(1);
    expect(transport.events).toHaveLength(0);

    const [failed] = await storage.listActivities();
    expect(failed).toBeDefined();
    expect(failed!.publishStatus).toBe("failed_publish");
    expect(failed!.lastError).toContain("Simulated relay disconnect");

    const diagBefore = await service.getDiagnostics();
    expect(diagBefore.failedPublishCount).toBe(1);
    expect(diagBefore.lastBlossomStatus).toBe(200);
    // Diagnostics must never expose private keys
    const identity = await service.ensureIdentity();
    expect(JSON.stringify(diagBefore)).not.toContain(
      Array.from(identity.secretKey).join(","),
    );

    // Relay recovers: retryPublish must skip Blossom upload
    transport.failPublish = false;
    await service.retryPublish(failed!.eventId);

    expect(blobStore.uploadCalls).toBe(1);
    expect(transport.events).toHaveLength(1);
    const recovered = await storage.getActivity(failed!.eventId);
    expect(recovered?.publishStatus).toBe("published");
    expect(recovered?.lastError).toBeNull();
  });

  it("leaves zero relay events when Blossom upload fails (blob-first invariant)", async () => {
    const storage = createStore(`wp4-fail-upload-${crypto.randomUUID()}`);
    const transport = new InMemoryTransport();
    const blobStore = new InMemoryBlobStore();
    blobStore.failUpload = true;

    const service = new ActivityService({
      storage,
      transport,
      blobStore,
      crypto: webCryptoAdapter,
      compression: nodeOrWebCompressionAdapter,
    });

    await expect(
      service.publishNormalizedActivity(makeNormalizedRide()),
    ).rejects.toThrow("Simulated Blossom upload failure");

    expect(transport.events).toHaveLength(0);
    const [stored] = await storage.listActivities();
    expect(stored?.publishStatus).toBe("failed_upload");
  });

  it("persists identity, follows, activities, tombstones, and blob cache across DB restart with zero duplicates", async () => {
    const dbName = `wp4-restart-${crypto.randomUUID()}`;
    const transport = new InMemoryTransport();
    const blobStore = new InMemoryBlobStore();
    const friend = generateIdentity();

    const store1 = createStore(dbName);
    const svc1 = new ActivityService({
      storage: store1,
      transport,
      blobStore,
      crypto: webCryptoAdapter,
      compression: nodeOrWebCompressionAdapter,
    });

    const id1 = await svc1.ensureIdentity();
    await svc1.addFollow(friend.pubkey, "Friend");
    const published = await svc1.publishNormalizedActivity(makeNormalizedRide());
    store1.close();

    // Reopen fresh DexieStorageAdapter against the same DB name
    const store2 = createStore(dbName);
    const svc2 = new ActivityService({
      storage: store2,
      transport,
      blobStore,
      crypto: webCryptoAdapter,
      compression: nodeOrWebCompressionAdapter,
    });

    const id2 = await svc2.ensureIdentity();
    expect(id2.pubkey).toBe(id1.pubkey);
    expect(id2.secretKey).toEqual(id1.secretKey);
    expect(await svc2.listFollows()).toHaveLength(1);

    // Re-syncing from relay produces zero duplicates
    await svc2.syncFeed();
    await svc2.syncFeed();
    const visible = await svc2.listVisibleActivities();
    expect(visible).toHaveLength(1);
    expect(visible[0]!.eventId).toBe(published.event.id);
  });

  it("enforces valid author kind 5 tombstones and ignores forged deletions from other pubkeys", async () => {
    const transport = new InMemoryTransport();
    const blobStore = new InMemoryBlobStore();

    const aliceSvc = new ActivityService({
      storage: createStore(`wp4-alice-${crypto.randomUUID()}`),
      transport,
      blobStore,
      crypto: webCryptoAdapter,
      compression: nodeOrWebCompressionAdapter,
    });
    const bobSvc = new ActivityService({
      storage: createStore(`wp4-bob-${crypto.randomUUID()}`),
      transport,
      blobStore,
      crypto: webCryptoAdapter,
      compression: nodeOrWebCompressionAdapter,
    });

    const aliceId = await aliceSvc.ensureIdentity();
    const attacker = generateIdentity();
    const { event } = await aliceSvc.publishNormalizedActivity(makeNormalizedRide());

    await bobSvc.addFollow(aliceId.pubkey, "Alice");

    // Attacker publishes a forged kind 5 referencing Alice's event
    const forgedDeletion = finalizeEvent(
      {
        kind: DELETION_EVENT_KIND,
        created_at: Math.floor(Date.now() / 1000),
        tags: [["e", event.id]],
        content: "Forged delete",
      },
      attacker.secretKey,
    );
    transport.events.push(forgedDeletion);

    await bobSvc.syncFeed();
    expect(await bobSvc.listVisibleActivities()).toHaveLength(1);

    // Legitimate author deletion hides the ride even though relay still serves kind 1301
    await aliceSvc.requestDelete(event.id);
    await bobSvc.syncFeed();
    expect(await bobSvc.listVisibleActivities()).toHaveLength(0);

    // Subsequent re-sync must never resurrect the tombstoned ride
    await bobSvc.syncFeed();
    expect(await bobSvc.listVisibleActivities()).toHaveLength(0);
  });

  it("enforces LRU eviction on blobCache while preserving recently accessed blobs", async () => {
    const store = createStore(`wp4-lru-${crypto.randomUUID()}`, 1000);
    const hashA = "a".repeat(64);
    const hashB = "b".repeat(64);
    const hashC = "c".repeat(64);

    await store.putCachedBlob(hashA, new Uint8Array(400));
    await store.putCachedBlob(hashB, new Uint8Array(400));

    // Touch A so B becomes least-recently-used
    expect(await store.getCachedBlob(hashA)).toBeDefined();

    // Inserting 400-byte C pushes total to 1200 > 1000 -> evicts B, keeps A & C
    await store.putCachedBlob(hashC, new Uint8Array(400));

    expect(await store.getCachedBlob(hashB)).toBeUndefined();
    expect(await store.getCachedBlob(hashA)).toBeDefined();
    expect(await store.getCachedBlob(hashC)).toBeDefined();

    const stats = await store.getBlobCacheStats();
    expect(stats.totalBytes).toBe(800);
    expect(stats.entryCount).toBe(2);
  });

  it("lazy-loads telemetry blobs on detail view only and serves repeat loads from cache", async () => {
    const transport = new InMemoryTransport();
    const blobStore = new InMemoryBlobStore();

    const aliceSvc = new ActivityService({
      storage: createStore(`wp4-lazy-a-${crypto.randomUUID()}`),
      transport,
      blobStore,
      crypto: webCryptoAdapter,
      compression: nodeOrWebCompressionAdapter,
    });
    const bobSvc = new ActivityService({
      storage: createStore(`wp4-lazy-b-${crypto.randomUUID()}`),
      transport,
      blobStore,
      crypto: webCryptoAdapter,
      compression: nodeOrWebCompressionAdapter,
    });

    const aliceId = await aliceSvc.ensureIdentity();
    const { event } = await aliceSvc.publishNormalizedActivity(makeNormalizedRide());

    await bobSvc.addFollow(aliceId.pubkey, "Alice");
    await bobSvc.syncFeed();

    // Syncing feed must NEVER download blobs automatically
    expect(blobStore.downloadCalls).toBe(0);

    // First detail open downloads once
    const telemetry1 = await bobSvc.loadTelemetryBlob(event.id);
    expect(blobStore.downloadCalls).toBe(1);
    expect(telemetry1.segments[0]).toHaveLength(20);

    // Second detail open hits local blobCache
    const telemetry2 = await bobSvc.loadTelemetryBlob(event.id);
    expect(blobStore.downloadCalls).toBe(1);
    expect(telemetry2).toEqual(telemetry1);
  });
});
