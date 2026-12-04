import "fake-indexeddb/auto";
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
  buildPilotInviteUrl,
  encodePilotInviteHash,
  parsePilotInviteHash,
  PILOT_INVITE_VERSION,
  type PilotInviteV1,
} from "../src/protocol/invite";
import {
  decryptSecretKey,
  DEFAULT_NIP49_LOG_N,
  encryptSecretKey,
  NCRYPTSEC_PREFIX,
  Nip49Error,
  normalizePasswordNfkc,
} from "../src/protocol/nip49";
import { generateIdentity } from "../src/protocol/nostr";
import {
  ACTIVITY_EVENT_KIND,
  DELETION_EVENT_KIND,
  ProtocolValidationError,
  type NormalizedActivity,
  type NostrEvent,
} from "../src/protocol/types";

function bytesToHex(bytes: Uint8Array): string {
  return Array.from(bytes, (b) => b.toString(16).padStart(2, "0")).join("");
}

class InMemoryTransport implements TransportAdapter {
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

function makeSampleRide(): NormalizedActivity {
  const baseMs = 1764410400 * 1000;
  return {
    sport: "cycling",
    source: { kind: "fit" },
    points: Array.from({ length: 10 }, (_, i) => ({
      timestampMs: baseMs + i * 1000,
      lat: 45.2 + i * 0.0001,
      lon: 5.2 + i * 0.0001,
      altitudeM: 300 + i,
      distanceM: i * 10,
      powerW: 220,
      heartRateBpm: 150,
      cadenceRpm: 90,
    })),
  };
}

const openStores: DexieStorageAdapter[] = [];

function createStore(dbName: string): DexieStorageAdapter {
  const store = new DexieStorageAdapter({ dbName });
  openStores.push(store);
  return store;
}

afterEach(() => {
  while (openStores.length > 0) {
    openStores.pop()!.close();
  }
});

describe("WP7 (M1.5 Track A) — NIP-49 Key Backup & Recovery", () => {
  it("decrypts the official NIP-49 specification test vector", () => {
    // Official test vector from nostr-protocol/nips/blob/master/49.md (log_n = 16, password = "nostr")
    const officialVector =
      "ncryptsec1qgg9947rlpvqu76pj5ecreduf9jxhselq2nae2kghhvd5g7dgjtcxfqtd67p9m0w57lspw8gsq6yphnm8623nsl8xn9j4jdzz84zm3frztj3z7s35vpzmqf6ksu8r89qk5z2zxfmu5gv8th8wclt0h4p";
    const expectedSecretHex =
      "3501454135014541350145413501453fefb02227e449e57cf4d3a3ce05378683";

    const decrypted = decryptSecretKey(officialVector, "nostr");
    expect(bytesToHex(decrypted.secretKey)).toBe(expectedSecretHex);
    expect(decrypted.pubkey).toMatch(/^[0-9a-f]{64}$/);
  });

  it("normalizes Unicode passwords per the official NIP-49 NFKC vector", () => {
    // Official NIP-49 Unicode NFKC vector:
    // Unnormalized: U+212B U+2126 U+1E9B U+0323 -> Normalized: U+00C5 U+03A9 U+1E69
    const unnormalized = "\u212B\u2126\u1E9B\u0323";
    const normalized = "\u00C5\u03A9\u1E69";

    expect(normalizePasswordNfkc(unnormalized)).toBe(normalized);
    expect(Array.from(new TextEncoder().encode(normalizePasswordNfkc(unnormalized)))).toEqual([
      0xc3, 0x85, 0xce, 0xa9, 0xe1, 0xb9, 0xa9,
    ]);

    const alice = generateIdentity();
    const encryptedWithUnnormalized = encryptSecretKey(
      alice.secretKey,
      unnormalized,
      DEFAULT_NIP49_LOG_N,
    );
    expect(encryptedWithUnnormalized.startsWith(NCRYPTSEC_PREFIX)).toBe(true);

    // Must decrypt cleanly with the NFKC-normalized password
    const restored = decryptSecretKey(encryptedWithUnnormalized, normalized);
    expect(restored.secretKey).toEqual(alice.secretKey);
    expect(restored.pubkey).toBe(alice.pubkey);
  });

  it("produces non-deterministic ciphertexts and rejects wrong passwords, bad prefixes, and out-of-range logN", () => {
    const alice = generateIdentity();
    const enc1 = encryptSecretKey(alice.secretKey, "correct-horse-battery", 16);
    const enc2 = encryptSecretKey(alice.secretKey, "correct-horse-battery", 16);

    // Fresh salt and nonce each call
    expect(enc1).not.toBe(enc2);

    expect(() => decryptSecretKey(enc1, "wrong-password")).toThrow(Nip49Error);
    expect(() => decryptSecretKey("nsec1notanencryptedkey", "pass")).toThrow(Nip49Error);
    expect(() => encryptSecretKey(alice.secretKey, "", 16)).toThrow(Nip49Error);
    expect(() => encryptSecretKey(alice.secretKey, "valid-pass", 21)).toThrow(Nip49Error);
    expect(() => encryptSecretKey(new Uint8Array(16), "valid-pass", 16)).toThrow(Nip49Error);
  });

  it("recovers full signing and deletion authority on a second independent device via ActivityService", async () => {
    const transport = new InMemoryTransport();
    const blobStore = new InMemoryBlobStore();

    // Device 1: Alice publishes a ride and exports a NIP-49 backup
    const device1 = new ActivityService({
      storage: createStore(`wp7-dev1-${crypto.randomUUID()}`),
      transport,
      blobStore,
      crypto: webCryptoAdapter,
      compression: nodeOrWebCompressionAdapter,
    });
    const id1 = await device1.ensureIdentity();
    const published = await device1.publishNormalizedActivity(makeSampleRide());
    const backup = await device1.exportEncryptedBackup("club-pilot-secret-42");

    // Device 2: brand-new empty DB restores Alice's backup
    const device2 = new ActivityService({
      storage: createStore(`wp7-dev2-${crypto.randomUUID()}`),
      transport,
      blobStore,
      crypto: webCryptoAdapter,
      compression: nodeOrWebCompressionAdapter,
    });
    const restored = await device2.restoreIdentityFromBackup(
      backup,
      "club-pilot-secret-42",
    );

    expect(restored.pubkey).toBe(id1.pubkey);
    expect(restored.secretKey).toEqual(id1.secretKey);

    // Device 2 syncs Alice's ride from the relay and can legitimately delete it as the same author
    await device2.syncFeed();
    const visibleBefore = await device2.listVisibleActivities();
    expect(visibleBefore).toHaveLength(1);
    expect(visibleBefore[0]!.eventId).toBe(published.event.id);

    await device2.requestDelete(published.event.id);
    expect(await device2.listVisibleActivities()).toHaveLength(0);
  });
});

describe("WP7 (M1.5 Track A) — Pilot Onboarding Invite Links (#invite=)", () => {
  it("encodes, builds, and parses a #invite= URL cleanly", () => {
    const alice = generateIdentity();
    const invite: PilotInviteV1 = {
      v: PILOT_INVITE_VERSION,
      name: "Grenoble Cycling Pilot",
      relays: ["wss://relay.rides.example.org"],
      blossomUrl: "https://blossom.rides.example.org",
      follows: [{ pubkey: alice.pubkey, alias: "Alice" }],
    };

    const hash = encodePilotInviteHash(invite);
    expect(hash.startsWith("#invite=")).toBe(true);

    const url = buildPilotInviteUrl("https://rides.example.org/", invite);
    expect(url).toBe(`https://rides.example.org/${hash}`);

    const parsed = parsePilotInviteHash(url);
    expect(parsed).toEqual(invite);
    expect(parsePilotInviteHash("https://rides.example.org/")).toBeNull();
    expect(parsePilotInviteHash("#other=123")).toBeNull();
  });

  it("rejects invalid relay schemes, invalid pubkeys, and forbidden secret fields", () => {
    expect(() =>
      encodePilotInviteHash({
        v: 1,
        relays: ["https://not-a-websocket.example.org"],
        blossomUrl: "https://blossom.example.org",
      }),
    ).toThrow(ProtocolValidationError);

    expect(() =>
      encodePilotInviteHash({
        v: 1,
        relays: ["wss://relay.example.org"],
        blossomUrl: "https://blossom.example.org",
        follows: [{ pubkey: "not-a-hex-pubkey" }],
      }),
    ).toThrow(ProtocolValidationError);

    // Craft a raw invite containing a forbidden nsec field
    const forgedPayload = btoa(
      JSON.stringify({
        v: 1,
        relays: ["wss://relay.example.org"],
        blossomUrl: "https://blossom.example.org",
        nsec: "nsec1shouldneverbeinaninvite",
      }),
    )
      .replaceAll("+", "-")
      .replaceAll("/", "_")
      .replace(/=+$/, "");

    expect(() => parsePilotInviteHash(`#invite=${forgedPayload}`)).toThrow(
      ProtocolValidationError,
    );
  });

  it("applies pilot endpoints and club follows while preserving existing privacy zones", async () => {
    const transport = new InMemoryTransport();
    const blobStore = new InMemoryBlobStore();
    const service = new ActivityService({
      storage: createStore(`wp7-invite-${crypto.randomUUID()}`),
      transport,
      blobStore,
      crypto: webCryptoAdapter,
      compression: nodeOrWebCompressionAdapter,
    });

    const selfId = await service.ensureIdentity();
    const captain = generateIdentity();

    await service.saveConfig({
      privacyZones: [{ lat: 45.1885, lon: 5.7245, radius_m: 300 }],
    });

    const result = await service.applyPilotInvite({
      v: 1,
      name: "Club Pilot",
      relays: ["wss://relay.rides.example.org"],
      blossomUrl: "https://blossom.rides.example.org/",
      follows: [
        { pubkey: captain.pubkey, alias: "Captain" },
        { pubkey: selfId.pubkey, alias: "Self (should be skipped)" },
      ],
    });

    expect(result.config.relays).toEqual(["wss://relay.rides.example.org"]);
    expect(result.config.blossomUrl).toBe("https://blossom.rides.example.org");
    // Existing privacy zones must remain untouched
    expect(result.config.privacyZones).toEqual([
      { lat: 45.1885, lon: 5.7245, radius_m: 300 },
    ]);
    expect(result.addedFollows).toBe(1);

    const follows = await service.listFollows();
    expect(follows).toHaveLength(1);
    expect(follows[0]!.pubkey).toBe(captain.pubkey);
    expect(follows[0]!.alias).toBe("Captain");

    // Re-applying the same invite is idempotent
    const second = await service.applyPilotInvite({
      v: 1,
      relays: ["wss://relay.rides.example.org"],
      blossomUrl: "https://blossom.rides.example.org",
      follows: [{ pubkey: captain.pubkey, alias: "Captain" }],
    });
    expect(second.addedFollows).toBe(0);
  });
});
