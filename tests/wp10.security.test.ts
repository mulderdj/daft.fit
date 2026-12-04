import "fake-indexeddb/auto";
import { afterEach, describe, expect, it } from "vitest";
import {
  describeRuntimeEnvironment,
  type CapacitorRuntimeLike,
  type CapacitorSecureStoragePlugin,
} from "../src/adapters/capacitorBridge";
import { DexieStorageAdapter } from "../src/adapters/dexieStorage";
import {
  SECURE_IDENTITY_KEY_NAME,
  SecureKeyStorageAdapter,
} from "../src/adapters/secureKeyStorage";
import {
  nodeOrWebCompressionAdapter,
  webCryptoAdapter,
  type BlobStoreAdapter,
  type BlobUploadResult,
  type TransportAdapter,
} from "../src/adapters/types";
import { ActivityService } from "../src/app/activityService";
import { generateAes256Key } from "../src/protocol/crypto";
import {
  createFollowerEpoch,
  createGiftWrappedEpochKeyGrant,
  createGiftWrappedRideDekGrant,
  verifyAndUnwrapKeyGrant,
} from "../src/protocol/epochs";
import { generateIdentity } from "../src/protocol/nostr";
import {
  ACTIVITY_EVENT_KIND,
  DELETION_EVENT_KIND,
  GIFT_WRAP_EVENT_KIND,
  KEY_GRANT_EVENT_KIND,
  type NormalizedActivity,
  type NostrEvent,
} from "../src/protocol/types";

class InMemoryGiftWrapTransport implements TransportAdapter {
  public events: NostrEvent[] = [];

  public async publish(_relays: string[], event: NostrEvent): Promise<void> {
    this.events.push(event);
  }

  public async queryActivities(
    _relays: string[],
    authors: string[],
  ): Promise<NostrEvent[]> {
    const set = new Set(authors);
    return this.events.filter(
      (e) => e.kind === ACTIVITY_EVENT_KIND && set.has(e.pubkey),
    );
  }

  public async queryDeletions(
    _relays: string[],
    authors: string[],
  ): Promise<NostrEvent[]> {
    const set = new Set(authors);
    return this.events.filter(
      (e) => e.kind === DELETION_EVENT_KIND && set.has(e.pubkey),
    );
  }

  public async queryKeyGrants(
    _relays: string[],
    recipientPubkey: string,
    authors?: string[],
  ): Promise<NostrEvent[]> {
    const set = authors ? new Set(authors) : null;
    return this.events.filter((e) => {
      const toSelf = e.tags.some(
        (t) => t.length >= 2 && t[0] === "p" && t[1] === recipientPubkey,
      );
      if (!toSelf) return false;
      if (e.kind === GIFT_WRAP_EVENT_KIND) return true;
      return e.kind === KEY_GRANT_EVENT_KIND && (!set || set.has(e.pubkey));
    });
  }

  public close(): void {
    // No-op
  }
}

class InMemoryBlobStore implements BlobStoreAdapter {
  public blobs = new Map<string, Uint8Array>();

  public async upload(bytes: Uint8Array): Promise<BlobUploadResult> {
    const sha256 = await webCryptoAdapter.sha256(bytes);
    this.blobs.set(sha256, new Uint8Array(bytes));
    return { sha256, sizeBytes: bytes.byteLength };
  }

  public async download(expectedSha256: string): Promise<Uint8Array> {
    const found = this.blobs.get(expectedSha256);
    if (!found) {
      throw new Error(`Missing blob ${expectedSha256}`);
    }
    return new Uint8Array(found);
  }
}

function createMockSecureStoragePlugin(): {
  plugin: CapacitorSecureStoragePlugin;
  vault: Map<string, string>;
} {
  const vault = new Map<string, string>();
  const plugin: CapacitorSecureStoragePlugin = {
    async get({ key }) {
      const val = vault.get(key);
      if (val === undefined) {
        throw new Error(`Item with key "${key}" does not exist`);
      }
      return { value: val };
    },
    async set({ key, value }) {
      vault.set(key, value);
      return { value: true };
    },
    async remove({ key }) {
      return { value: vault.delete(key) };
    },
  };
  return { plugin, vault };
}

function makeSampleRide(): NormalizedActivity {
  const baseMs = 1764410400 * 1000;
  return {
    sport: "cycling",
    source: { kind: "fit" },
    points: Array.from({ length: 12 }, (_, i) => ({
      timestampMs: baseMs + i * 1000,
      lat: 45.2 + i * 0.0001,
      lon: 5.2 + i * 0.0001,
      altitudeM: 250 + i,
      distanceM: i * 12,
      powerW: 235,
      heartRateBpm: 152,
      cadenceRpm: 89,
    })),
  };
}

const openStores: DexieStorageAdapter[] = [];

afterEach(() => {
  while (openStores.length > 0) {
    openStores.pop()!.close();
  }
});

describe("WP10 (M2.1 Track D) — NIP-59 Gift-Wrapped Key Grants (Social-Graph Privacy)", () => {
  it("hides author pubkey on the wire via ephemeral kind 1059 sender while letting Bob unwrap and decrypt", async () => {
    const alice = generateIdentity();
    const bob = generateIdentity();
    const eve = generateIdentity();

    const epoch = createFollowerEpoch(alice.pubkey, 1, [bob.pubkey]);
    const wrapped = createGiftWrappedEpochKeyGrant(
      epoch,
      bob.pubkey,
      alice.secretKey,
    );

    // Outer event must be kind 1059 signed by a one-time ephemeral key (NOT Alice)
    expect(wrapped.kind).toBe(GIFT_WRAP_EVENT_KIND);
    expect(wrapped.pubkey).not.toBe(alice.pubkey);
    expect(JSON.stringify(wrapped)).not.toContain(alice.pubkey);
    expect(JSON.stringify(wrapped)).not.toContain(epoch.epochId);

    // Bob unwraps and recovers Alice's verified real pubkey + epoch key
    const unwrapped = verifyAndUnwrapKeyGrant(wrapped, bob.secretKey, bob.pubkey);
    expect(unwrapped).not.toBeNull();
    expect(unwrapped!.kind).toBe("epoch");
    if (unwrapped!.kind === "epoch") {
      expect(unwrapped!.ownerPubkey).toBe(alice.pubkey);
      expect(unwrapped!.epochId).toBe(epoch.epochId);
      expect(unwrapped!.keyBytes).toEqual(epoch.keyBytes);
    }

    // Eve cannot unwrap Bob's gift wrap
    expect(verifyAndUnwrapKeyGrant(wrapped, eve.secretKey, eve.pubkey)).toBeNull();

    // Tampered outer signature is rejected (verifiedSymbol-safe)
    const flippedSig =
      (wrapped.sig[0] === "0" ? "1" : "0") + wrapped.sig.slice(1);
    expect(
      verifyAndUnwrapKeyGrant(
        { ...wrapped, sig: flippedSig },
        bob.secretKey,
        bob.pubkey,
      ),
    ).toBeNull();
  });

  it("wraps single-ride DEK grants in NIP-59 kind 1059 and delivers end-to-end via ActivityService", async () => {
    const transport = new InMemoryGiftWrapTransport();
    const blobStore = new InMemoryBlobStore();

    const aliceDb = new DexieStorageAdapter({ dbName: `wp10-alice-${crypto.randomUUID()}` });
    const bobDb = new DexieStorageAdapter({ dbName: `wp10-bob-${crypto.randomUUID()}` });
    openStores.push(aliceDb, bobDb);

    const aliceSvc = new ActivityService({
      storage: aliceDb,
      transport,
      blobStore,
      crypto: webCryptoAdapter,
      compression: nodeOrWebCompressionAdapter,
    });
    const bobSvc = new ActivityService({
      storage: bobDb,
      transport,
      blobStore,
      crypto: webCryptoAdapter,
      compression: nodeOrWebCompressionAdapter,
    });

    const aliceId = await aliceSvc.ensureIdentity();
    const bobId = await bobSvc.ensureIdentity();

    await aliceSvc.grantFollowerAccess(bobId.pubkey);
    const published = await aliceSvc.publishNormalizedActivity(makeSampleRide(), {
      visibility: "followers",
    });

    // Confirm all published key grants on the relay are kind 1059 (zero plaintext kind 1303)
    const giftWraps = transport.events.filter((e) => e.kind === GIFT_WRAP_EVENT_KIND);
    const plainGrants = transport.events.filter((e) => e.kind === KEY_GRANT_EVENT_KIND);
    expect(giftWraps.length).toBeGreaterThanOrEqual(2); // self + Bob
    expect(plainGrants).toHaveLength(0);
    for (const gw of giftWraps) {
      expect(gw.pubkey).not.toBe(aliceId.pubkey);
    }

    await bobSvc.addFollow(aliceId.pubkey, "Alice");
    await bobSvc.syncFeed();

    const bobFeed = await bobSvc.listVisibleActivities();
    expect(bobFeed).toHaveLength(1);
    expect(bobFeed[0]!.eventId).toBe(published.event.id);
    const telemetry = await bobSvc.loadTelemetryBlob(published.event.id);
    expect(telemetry.segments[0]![0]!.pwr_w).toBe(235);

    // Direct ride-dek.v1 gift wrap round-trip check
    const dek = generateAes256Key();
    const wrappedDek = createGiftWrappedRideDekGrant(
      published.event.id,
      published.sha256,
      dek,
      bobId.pubkey,
      aliceId.secretKey,
    );
    const unwrappedDek = verifyAndUnwrapKeyGrant(
      wrappedDek,
      bobId.secretKey,
      bobId.pubkey,
    );
    expect(unwrappedDek?.kind).toBe("ride-dek");
    if (unwrappedDek?.kind === "ride-dek") {
      expect(unwrappedDek.dekBytes).toEqual(dek);
      expect(unwrappedDek.ownerPubkey).toBe(aliceId.pubkey);
    }
  });
});

describe("WP10 (M2.1 Track D) — Native Keychain / Keystore SecureKeyStorageAdapter", () => {
  it("stores raw secret keys exclusively in native Keychain/Keystore and keeps IndexedDB free of secret bytes", async () => {
    const inner = new DexieStorageAdapter({ dbName: `wp10-native-${crypto.randomUUID()}` });
    openStores.push(inner);

    const { plugin, vault } = createMockSecureStoragePlugin();
    const nativeRuntime: CapacitorRuntimeLike = {
      isNativePlatform: () => true,
      getPlatform: () => "ios",
      Plugins: { SecureStoragePlugin: plugin },
    };

    expect(describeRuntimeEnvironment(nativeRuntime).keyStorage).toBe(
      "native-keychain-keystore",
    );

    const secureStore = new SecureKeyStorageAdapter(inner, nativeRuntime);
    expect(secureStore.isHardwareBacked).toBe(true);

    const generated = generateIdentity();
    await secureStore.saveIdentity({
      id: "self",
      secretKey: generated.secretKey,
      pubkey: generated.pubkey,
    });

    // Secret key lives in native Keychain/Keystore vault
    expect(vault.has(SECURE_IDENTITY_KEY_NAME)).toBe(true);

    // Underlying IndexedDB must NOT contain the 32-byte secret key
    const rawDbRecord = await inner.getIdentity();
    expect(rawDbRecord?.pubkey).toBe(generated.pubkey);
    expect(rawDbRecord?.secretKey.byteLength).toBe(0);

    // Reading through SecureKeyStorageAdapter recovers the exact 32-byte key + pubkey
    const loaded = await secureStore.getIdentity();
    expect(loaded?.pubkey).toBe(generated.pubkey);
    expect(loaded?.secretKey).toEqual(generated.secretKey);
  });

  it("automatically migrates a legacy IndexedDB secret key into native Keychain/Keystore on upgrade", async () => {
    const inner = new DexieStorageAdapter({ dbName: `wp10-migrate-${crypto.randomUUID()}` });
    openStores.push(inner);

    // Pre-populate legacy IndexedDB record (as created by M1 web build)
    const legacy = generateIdentity();
    await inner.saveIdentity({
      id: "self",
      secretKey: legacy.secretKey,
      pubkey: legacy.pubkey,
    });

    const { plugin, vault } = createMockSecureStoragePlugin();
    const androidRuntime: CapacitorRuntimeLike = {
      isNativePlatform: () => true,
      getPlatform: () => "android",
      Plugins: { SecureStoragePlugin: plugin },
    };

    const secureStore = new SecureKeyStorageAdapter(inner, androidRuntime);
    const migrated = await secureStore.getIdentity();

    expect(migrated?.pubkey).toBe(legacy.pubkey);
    expect(migrated?.secretKey).toEqual(legacy.secretKey);
    expect(vault.has(SECURE_IDENTITY_KEY_NAME)).toBe(true);

    // Legacy raw bytes are now wiped from IndexedDB
    const afterDb = await inner.getIdentity();
    expect(afterDb?.secretKey.byteLength).toBe(0);
  });
});
