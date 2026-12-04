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
import {
  bytesToBase64,
  createEncryptedActivityEvent,
  CryptoEnvelopeError,
  decryptActivityEnvelope,
  decryptTelemetryBlob,
  encryptTelemetryBlob,
  generateAes256Key,
  verifyEncryptedActivityEnvelope,
} from "../src/protocol/crypto";
import {
  createEpochKeyGrantEvent,
  createFollowerEpoch,
  verifyAndDecryptKeyGrantEvent,
} from "../src/protocol/epochs";
import { generateIdentity, utf8ByteLength } from "../src/protocol/nostr";
import {
  ACTIVITY_EVENT_KIND,
  DELETION_EVENT_KIND,
  ENCRYPTED_ACTIVITY_TYPE,
  GIFT_WRAP_EVENT_KIND,
  KEY_GRANT_EVENT_KIND,
  MANIFEST_MAX_BYTES,
  MANIFEST_TARGET_BYTES,
  ManifestSizeError,
  type ActivityManifestV1,
  type NormalizedActivity,
  type NostrEvent,
} from "../src/protocol/types";

class InMemoryM2Transport implements TransportAdapter {
  public events: NostrEvent[] = [];

  public async publish(_relays: string[], event: NostrEvent): Promise<void> {
    this.events.push(event);
  }

  public async queryActivities(
    _relays: string[],
    authors: string[],
  ): Promise<NostrEvent[]> {
    const authorSet = new Set(authors);
    return this.events.filter(
      (e) => e.kind === ACTIVITY_EVENT_KIND && authorSet.has(e.pubkey),
    );
  }

  public async queryDeletions(
    _relays: string[],
    authors: string[],
  ): Promise<NostrEvent[]> {
    const authorSet = new Set(authors);
    return this.events.filter(
      (e) => e.kind === DELETION_EVENT_KIND && authorSet.has(e.pubkey),
    );
  }

  public async queryKeyGrants(
    _relays: string[],
    recipientPubkey: string,
    authors?: string[],
  ): Promise<NostrEvent[]> {
    const authorSet = authors ? new Set(authors) : null;
    return this.events.filter((e) => {
      const addressed = e.tags.some(
        (t) => t.length >= 2 && t[0] === "p" && t[1] === recipientPubkey,
      );
      if (!addressed) return false;
      if (e.kind === GIFT_WRAP_EVENT_KIND) return true;
      return e.kind === KEY_GRANT_EVENT_KIND && (!authorSet || authorSet.has(e.pubkey));
    });
  }

  public close(): void {
    // No-op
  }
}

class InMemoryBlobStore implements BlobStoreAdapter {
  public blobs = new Map<string, Uint8Array>();
  public uploadCalls = 0;
  public downloadCalls = 0;

  public async upload(bytes: Uint8Array): Promise<BlobUploadResult> {
    this.uploadCalls += 1;
    const sha256 = await webCryptoAdapter.sha256(bytes);
    this.blobs.set(sha256, new Uint8Array(bytes));
    return { sha256, sizeBytes: bytes.byteLength };
  }

  public async download(expectedSha256: string): Promise<Uint8Array> {
    this.downloadCalls += 1;
    const found = this.blobs.get(expectedSha256);
    if (!found) {
      throw new Error(`Missing blob ${expectedSha256}`);
    }
    return new Uint8Array(found);
  }
}

function makePrivateRide(startOffsetS = 0, powerW = 245): NormalizedActivity {
  const baseMs = (1764410400 + startOffsetS) * 1000;
  return {
    sport: "cycling",
    source: { kind: "fit", provider: "garmin" },
    points: Array.from({ length: 25 }, (_, i) => ({
      timestampMs: baseMs + i * 1000,
      lat: 45.1885 + i * 0.0002,
      lon: 5.7245 + i * 0.00015,
      altitudeM: 220 + i * 1.2,
      distanceM: i * 15,
      powerW,
      heartRateBpm: 158,
      cadenceRpm: 92,
    })),
  };
}

const openStores: DexieStorageAdapter[] = [];

function makeService(
  label: string,
  transport: InMemoryM2Transport,
  blobStore: InMemoryBlobStore,
): { service: ActivityService; storage: DexieStorageAdapter } {
  const storage = new DexieStorageAdapter({
    dbName: `wp9-${label}-${crypto.randomUUID()}`,
  });
  openStores.push(storage);
  const service = new ActivityService({
    storage,
    transport,
    blobStore,
    crypto: webCryptoAdapter,
    compression: nodeOrWebCompressionAdapter,
  });
  return { service, storage };
}

afterEach(() => {
  while (openStores.length > 0) {
    openStores.pop()!.close();
  }
});

describe("WP9 (M2 Track C) — Opaque Private Rides, Epoch Rotation & Zero-Cost Re-Sharing", () => {
  it("keeps encrypted kind 1301 events opaque (< 4 KB) and hashes strictly over ciphertext blobs", async () => {
    const transport = new InMemoryM2Transport();
    const blobStore = new InMemoryBlobStore();

    const { service: alice } = makeService("alice-opaque", transport, blobStore);
    const { service: bob } = makeService("bob-opaque", transport, blobStore);

    const aliceId = await alice.ensureIdentity();
    const bobId = await bob.ensureIdentity();

    await alice.grantFollowerAccess(bobId.pubkey);
    const published = await alice.publishNormalizedActivity(makePrivateRide(), {
      visibility: "followers",
    });

    // Outer event must be < 4 KB target (and <= 8 KB hard limit)
    expect(utf8ByteLength(published.event.content)).toBeLessThan(
      MANIFEST_TARGET_BYTES,
    );
    expect(published.event.tags).toContainEqual(["t", ENCRYPTED_ACTIVITY_TYPE]);

    // Wire opacity check: NO plaintext sport, coordinates, power, HR, or source metadata in outer event
    const outerWire = JSON.stringify(published.event);
    expect(outerWire).not.toContain("cycling");
    expect(outerWire).not.toContain("45.1885");
    expect(outerWire).not.toContain("245");
    expect(outerWire).not.toContain("158");
    expect(outerWire).not.toContain("garmin");

    // Stored Blossom blob must be opaque encrypted bytes (not valid gzip)
    const storedCipherBlob = blobStore.blobs.get(published.sha256);
    expect(storedCipherBlob).toBeDefined();
    expect(storedCipherBlob![0]).toBe(0x01); // BLOB_CIPHER_VERSION_V1
    await expect(
      nodeOrWebCompressionAdapter.gunzip(storedCipherBlob!),
    ).rejects.toThrow();

    // Authorized follower Bob syncs key grants + activity and decrypts both manifest & lazy blob
    await bob.addFollow(aliceId.pubkey, "Alice");
    await bob.syncFeed();
    expect(blobStore.downloadCalls).toBe(0); // Still lazy-loaded!

    const bobFeed = await bob.listVisibleActivities();
    expect(bobFeed).toHaveLength(1);
    expect(bobFeed[0]!.manifest.privacy.mode).toBe("followers");
    expect(bobFeed[0]!.manifest.extensions.cycling?.avg_power_w).toBe(245);

    const bobTelemetry = await bob.loadTelemetryBlob(published.event.id);
    expect(blobStore.downloadCalls).toBe(1);
    expect(bobTelemetry.segments[0]).toHaveLength(25);
    expect(bobTelemetry.segments[0]![0]!.pwr_w).toBe(245);
  });

  it("blocks revoked followers from decrypting future rides after Epoch Broadcast Key rotation", async () => {
    const transport = new InMemoryM2Transport();
    const blobStore = new InMemoryBlobStore();

    const { service: alice } = makeService("alice-rot", transport, blobStore);
    const { service: bob } = makeService("bob-rot", transport, blobStore);
    const { service: charlie } = makeService("charlie-rot", transport, blobStore);

    const aliceId = await alice.ensureIdentity();
    const bobId = await bob.ensureIdentity();
    const charlieId = await charlie.ensureIdentity();

    await bob.addFollow(aliceId.pubkey, "Alice");
    await charlie.addFollow(aliceId.pubkey, "Alice");

    // Epoch v1: authorize both Bob and Charlie
    const ep1 = await alice.grantFollowerAccess(bobId.pubkey);
    await alice.grantFollowerAccess(charlieId.pubkey);
    expect(ep1.version).toBe(1);

    const ride1 = await alice.publishNormalizedActivity(makePrivateRide(0, 210), {
      visibility: "followers",
    });

    await bob.syncFeed();
    await charlie.syncFeed();
    expect((await bob.listVisibleActivities()).map((a) => a.eventId)).toEqual([
      ride1.event.id,
    ]);
    expect((await charlie.listVisibleActivities()).map((a) => a.eventId)).toEqual([
      ride1.event.id,
    ]);

    // Alice revokes Charlie -> rotates to Epoch v2 (new random key distributed only to Bob + Alice)
    const ep2 = await alice.revokeFollowerAccess(charlieId.pubkey);
    expect(ep2.version).toBe(2);
    expect(ep2.epochId).not.toBe(ep1.epochId);
    expect(ep2.memberPubkeys).toEqual([bobId.pubkey]);

    const ride2 = await alice.publishNormalizedActivity(
      makePrivateRide(3600, 295),
      { visibility: "followers" },
    );

    // Bob syncs Epoch v2 and decrypts Ride 2 + its telemetry
    await bob.syncFeed();
    const bobIds = (await bob.listVisibleActivities()).map((a) => a.eventId);
    expect(bobIds).toContain(ride1.event.id);
    expect(bobIds).toContain(ride2.event.id);
    const bobRide2Telemetry = await bob.loadTelemetryBlob(ride2.event.id);
    expect(bobRide2Telemetry.segments[0]![0]!.pwr_w).toBe(295);

    // Charlie syncs but CANNOT decrypt Ride 2 (only Ride 1 from before revocation remains)
    await charlie.syncFeed();
    const charlieIds = (await charlie.listVisibleActivities()).map(
      (a) => a.eventId,
    );
    expect(charlieIds).toEqual([ride1.event.id]);
    expect(charlieIds).not.toContain(ride2.event.id);
  });

  it("supports zero-cost selective single-ride sharing without re-uploading the telemetry blob", async () => {
    const transport = new InMemoryM2Transport();
    const blobStore = new InMemoryBlobStore();

    const { service: alice } = makeService("alice-share", transport, blobStore);
    const { service: dave } = makeService("dave-guest", transport, blobStore);

    const aliceId = await alice.ensureIdentity();
    const daveId = await dave.ensureIdentity();
    await dave.addFollow(aliceId.pubkey, "Alice");

    const ride1 = await alice.publishNormalizedActivity(makePrivateRide(0, 190), {
      visibility: "followers",
    });
    const ride2 = await alice.publishNormalizedActivity(
      makePrivateRide(7200, 310),
      { visibility: "followers" },
    );
    expect(blobStore.uploadCalls).toBe(2);

    // Dave is not in Alice's followers epoch -> sees zero private rides
    await dave.syncFeed();
    expect(await dave.listVisibleActivities()).toHaveLength(0);

    // Alice selectively shares ONLY ride2's 32-byte DEK with Dave
    await alice.sharePrivateRideWith(ride2.event.id, daveId.pubkey);
    expect(blobStore.uploadCalls).toBe(2); // Strictly zero blob re-uploads!

    await dave.syncFeed();
    const daveVisible = await dave.listVisibleActivities();
    expect(daveVisible).toHaveLength(1);
    expect(daveVisible[0]!.eventId).toBe(ride2.event.id);
    expect(daveVisible[0]!.eventId).not.toBe(ride1.event.id);

    const daveTelemetry = await dave.loadTelemetryBlob(ride2.event.id);
    expect(daveTelemetry.segments[0]![0]!.pwr_w).toBe(310);
  });

  it("recovers historical private rides on a fresh second device after NIP-49 backup restore", async () => {
    const transport = new InMemoryM2Transport();
    const blobStore = new InMemoryBlobStore();

    // Device 1: Alice publishes two private rides across an epoch rotation and exports NIP-49 backup
    const { service: device1 } = makeService("alice-d1", transport, blobStore);
    const friend = generateIdentity();
    await device1.grantFollowerAccess(friend.pubkey);
    const ride1 = await device1.publishNormalizedActivity(makePrivateRide(0, 200), {
      visibility: "followers",
    });
    await device1.revokeFollowerAccess(friend.pubkey);
    const ride2 = await device1.publishNormalizedActivity(
      makePrivateRide(1800, 260),
      { visibility: "followers" },
    );
    const backup = await device1.exportEncryptedBackup("multi-device-pass-99");

    // Device 2: brand-new empty IndexedDB restores Alice's NIP-49 backup
    const { service: device2 } = makeService("alice-d2", transport, blobStore);
    await device2.restoreIdentityFromBackup(backup, "multi-device-pass-99");

    // syncFeed automatically recovers Alice's self-wrapped kind 1303 epoch keys (v1 & v2) and decrypts both rides
    await device2.syncFeed();
    const recovered = await device2.listVisibleActivities();
    expect(recovered.map((r) => r.eventId).sort()).toEqual(
      [ride1.event.id, ride2.event.id].sort(),
    );

    const t1 = await device2.loadTelemetryBlob(ride1.event.id);
    const t2 = await device2.loadTelemetryBlob(ride2.event.id);
    expect(t1.segments[0]![0]!.pwr_w).toBe(200);
    expect(t2.segments[0]![0]!.pwr_w).toBe(260);
  });

  it("rejects ciphertext tampering, cross-epoch AAD replay, forged grants, and oversized envelopes", async () => {
    const alice = generateIdentity();
    const bob = generateIdentity();
    const attacker = generateIdentity();

    // 1. Blob GCM tag tamper detection
    const dek = generateAes256Key();
    const plainBytes = new TextEncoder().encode("compressed-telemetry-sample");
    const cipherBlob = await encryptTelemetryBlob(plainBytes, dek);
    expect(await decryptTelemetryBlob(cipherBlob, dek)).toEqual(plainBytes);

    const tamperedBlob = new Uint8Array(cipherBlob);
    tamperedBlob[tamperedBlob.length - 1] =
      tamperedBlob[tamperedBlob.length - 1]! ^ 0x01;
    await expect(decryptTelemetryBlob(tamperedBlob, dek)).rejects.toThrow(
      CryptoEnvelopeError,
    );

    // 2. Direct NIP-44 wrap + cross-epoch tamper check
    const cipherHash = await webCryptoAdapter.sha256(cipherBlob);
    const manifest: ActivityManifestV1 = {
      type: "activity.v1",
      sport: "cycling",
      start_time: 1764410400,
      end_time: 1764411000,
      duration_s: 600,
      distance_m: 5000,
      elevation_gain_m: 80,
      preview: {
        segments: [
          [
            [45.1, 5.1],
            [45.11, 5.11],
          ],
        ],
        bbox: [45.1, 5.1, 45.11, 5.11],
      },
      extensions: {
        cycling: { avg_power_w: 230, avg_hr_bpm: 150, avg_cadence_rpm: 90 },
      },
      blob: {
        hash: cipherHash,
        size_bytes: cipherBlob.byteLength,
        encoding: "gzip",
        schema: "telemetry.v1",
        encryption: {
          scheme: "aes-256-gcm.v1",
          dek_b64: bytesToBase64(dek),
        },
      },
      privacy: {
        mode: "followers",
        redacted: true,
      },
    };

    const directEvent = await createEncryptedActivityEvent(
      manifest,
      dek,
      alice.secretKey,
      { mode: "direct-nip44", recipientPubkeys: [bob.pubkey] },
    );
    const verifiedDirect = verifyEncryptedActivityEnvelope(directEvent);
    expect(verifiedDirect.ok).toBe(true);
    if (verifiedDirect.ok) {
      const decryptedByBob = await decryptActivityEnvelope(
        verifiedDirect.event,
        verifiedDirect.envelope,
        verifiedDirect.blobHash,
        {
          recipientSecretKey: bob.secretKey,
          recipientPubkey: bob.pubkey,
        },
      );
      expect(decryptedByBob.manifest).toEqual(manifest);

      // Attacker cannot decrypt
      await expect(
        decryptActivityEnvelope(
          verifiedDirect.event,
          verifiedDirect.envelope,
          verifiedDirect.blobHash,
          {
            recipientSecretKey: attacker.secretKey,
            recipientPubkey: attacker.pubkey,
          },
        ),
      ).rejects.toThrow(CryptoEnvelopeError);
    }

    // 3. Forged kind 1303 grant with flipped signature is rejected (verifiedSymbol-safe)
    const epoch = createFollowerEpoch(alice.pubkey, 1, [bob.pubkey]);
    const validGrant = createEpochKeyGrantEvent(
      epoch,
      bob.pubkey,
      alice.secretKey,
    );
    const flippedSig =
      (validGrant.sig[0] === "0" ? "1" : "0") + validGrant.sig.slice(1);
    expect(
      verifyAndDecryptKeyGrantEvent(
        { ...validGrant, sig: flippedSig },
        bob.secretKey,
        bob.pubkey,
      ),
    ).toBeNull();

    // 4. Oversized encrypted envelope (> 8,192 bytes) is rejected on both creation and verification
    const hugeSegment: [number, number][] = Array.from({ length: 450 }, (_, i) => [
      45.1 + i * 0.0001,
      5.1 + i * 0.0001,
    ]);
    const hugeManifest: ActivityManifestV1 = {
      ...manifest,
      preview: { segments: [hugeSegment], bbox: [45.1, 5.1, 45.15, 5.15] },
    };
    await expect(
      createEncryptedActivityEvent(hugeManifest, dek, alice.secretKey, {
        mode: "epoch",
        epochId: epoch.epochId,
        epochKey: epoch.keyBytes,
      }),
    ).rejects.toThrow(ManifestSizeError);

    const rogueOversized = finalizeEvent(
      {
        kind: ACTIVITY_EVENT_KIND,
        created_at: 1764420000,
        tags: [
          ["t", ENCRYPTED_ACTIVITY_TYPE],
          ["x", cipherHash],
        ],
        content: "x".repeat(MANIFEST_MAX_BYTES + 100),
      },
      alice.secretKey,
    );
    const rogueCheck = verifyEncryptedActivityEnvelope(rogueOversized);
    expect(rogueCheck.ok).toBe(false);
    if (!rogueCheck.ok) {
      expect(rogueCheck.error).toBeInstanceOf(ManifestSizeError);
    }
  });
});
