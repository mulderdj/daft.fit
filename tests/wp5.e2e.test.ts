import "fake-indexeddb/auto";
import { existsSync, readFileSync } from "node:fs";
import { resolve } from "node:path";
import { afterAll, beforeAll, describe, expect, it } from "vitest";
import { BlossomBlobStore } from "../src/adapters/blossom";
import { DexieStorageAdapter } from "../src/adapters/dexieStorage";
import { NostrTransportAdapter } from "../src/adapters/nostrTransport";
import {
  nodeOrWebCompressionAdapter,
  webCryptoAdapter,
} from "../src/adapters/types";
import { ActivityService } from "../src/app/activityService";
import { isInsideAnyPrivacyZone } from "../src/fit/redactActivity";
import { utf8ByteLength, verifyActivityEvent } from "../src/protocol/nostr";
import {
  MANIFEST_TARGET_BYTES,
  type PrivacyZone,
} from "../src/protocol/types";

const RUN_E2E = process.env.RUN_E2E === "1";
const RELAY_URL = process.env.RELAY_URL ?? "ws://localhost:8080";
const BLOSSOM_URL = process.env.BLOSSOM_URL ?? "http://localhost:3000";

const PRIVACY_ZONES: PrivacyZone[] = [
  { lat: 45.0, lon: 5.0, radius_m: 250 },
  { lat: 45.008, lon: 5.0, radius_m: 220 },
  { lat: 45.016, lon: 5.0, radius_m: 250 },
];

function loadFixture(filename: string): Uint8Array {
  const fullPath = resolve("tests/fixtures", filename);
  if (!existsSync(fullPath)) {
    throw new Error(
      `Missing fixture "${fullPath}". Run "npm run fixtures" before running E2E tests.`,
    );
  }
  return new Uint8Array(readFileSync(fullPath));
}

async function assertBlossomReachable(url: string): Promise<void> {
  const controller = new AbortController();
  const timeout = setTimeout(() => controller.abort(), 3000);
  try {
    await fetch(url, { method: "GET", signal: controller.signal });
  } catch (err) {
    const detail = err instanceof Error ? err.message : String(err);
    throw new Error(
      `Local Blossom server unreachable at ${url} (${detail}). Start the sandbox first: docker compose -f docker-compose.dev.yml up -d`,
    );
  } finally {
    clearTimeout(timeout);
  }
}

async function assertRelayReachable(wsUrl: string): Promise<void> {
  await new Promise<void>((resolvePromise, rejectPromise) => {
    const ws = new WebSocket(wsUrl);
    const timeout = setTimeout(() => {
      ws.close();
      rejectPromise(
        new Error(
          `Local Nostr relay unreachable at ${wsUrl} (timeout). Start the sandbox first: docker compose -f docker-compose.dev.yml up -d`,
        ),
      );
    }, 3000);

    ws.addEventListener("open", () => {
      clearTimeout(timeout);
      ws.close();
      resolvePromise();
    });

    ws.addEventListener("error", () => {
      clearTimeout(timeout);
      rejectPromise(
        new Error(
          `Local Nostr relay unreachable at ${wsUrl}. Start the sandbox first: docker compose -f docker-compose.dev.yml up -d`,
        ),
      );
    });
  });
}

describe.skipIf(!RUN_E2E)(
  "WP5 — Unmocked Two-Device E2E Gate (Local Docker Relay + Blossom)",
  () => {
    let aliceStorage: DexieStorageAdapter;
    let bobStorage: DexieStorageAdapter;
    let aliceTransport: NostrTransportAdapter;
    let bobTransport: NostrTransportAdapter;
    let aliceService: ActivityService;
    let bobService: ActivityService;

    beforeAll(async () => {
      await Promise.all([
        assertBlossomReachable(BLOSSOM_URL),
        assertRelayReachable(RELAY_URL),
      ]);

      const runSuffix = crypto.randomUUID();
      aliceStorage = new DexieStorageAdapter({ dbName: `alice-e2e-${runSuffix}` });
      bobStorage = new DexieStorageAdapter({ dbName: `bob-e2e-${runSuffix}` });

      aliceTransport = new NostrTransportAdapter();
      bobTransport = new NostrTransportAdapter();

      const aliceBlossom = new BlossomBlobStore({
        baseUrl: BLOSSOM_URL,
        crypto: webCryptoAdapter,
      });
      const bobBlossom = new BlossomBlobStore({
        baseUrl: BLOSSOM_URL,
        crypto: webCryptoAdapter,
      });

      aliceService = new ActivityService({
        storage: aliceStorage,
        transport: aliceTransport,
        blobStore: aliceBlossom,
        crypto: webCryptoAdapter,
        compression: nodeOrWebCompressionAdapter,
        getLastBlossomStatus: () => aliceBlossom.lastHttpStatus,
      });

      bobService = new ActivityService({
        storage: bobStorage,
        transport: bobTransport,
        blobStore: bobBlossom,
        crypto: webCryptoAdapter,
        compression: nodeOrWebCompressionAdapter,
        getLastBlossomStatus: () => bobBlossom.lastHttpStatus,
      });

      await aliceService.saveConfig({
        relays: [RELAY_URL],
        blossomUrl: BLOSSOM_URL,
        privacyZones: PRIVACY_ZONES,
      });
      await bobService.saveConfig({
        relays: [RELAY_URL],
        blossomUrl: BLOSSOM_URL,
        privacyZones: [],
      });
    }, 15000);

    afterAll(() => {
      aliceTransport?.close();
      bobTransport?.close();
      aliceStorage?.close();
      bobStorage?.close();
    });

    it(
      "completes unmocked Alice -> Bob public ride flow, indoor round-trip, idempotent re-sync, and deletion tombstone",
      async () => {
        const aliceIdentity = await aliceService.ensureIdentity();
        await bobService.ensureIdentity();

        // 1. Alice imports & publishes privacy-zone-ride.fit
        const privacyFit = loadFixture("privacy-zone-ride.fit");
        const published = await aliceService.importAndPublishFit(privacyFit);

        const aliceStored = await aliceStorage.getActivity(published.event.id);
        expect(aliceStored?.publishStatus).toBe("published");
        expect(utf8ByteLength(published.event.content)).toBeLessThan(
          MANIFEST_TARGET_BYTES,
        );

        // 2. Bob follows Alice and syncs feed (lazy-loading: blob NOT cached yet)
        await bobService.addFollow(aliceIdentity.pubkey, "Alice");
        const sync1 = await bobService.syncFeed();
        expect(sync1.storedActivities).toBeGreaterThanOrEqual(1);

        const bobVisible1 = await bobService.listVisibleActivities();
        const bobReceived = bobVisible1.find(
          (a) => a.eventId === published.event.id,
        );
        expect(bobReceived).toBeDefined();
        expect(verifyActivityEvent(bobReceived!.event).ok).toBe(true);

        // Confirm lazy loading: blob is NOT downloaded during syncFeed
        expect(
          await bobStorage.getCachedBlob(published.sha256),
        ).toBeUndefined();

        // 3. Bob downloads from real Blossom, verifies SHA-256 locally, and decompresses
        const telemetry = await bobService.loadTelemetryBlob(published.event.id);
        expect(
          await bobStorage.getCachedBlob(published.sha256),
        ).toBeDefined();

        // 4. Zero-leak privacy verification on Bob's received manifest & telemetry
        expect(telemetry.segments).toHaveLength(2);
        expect(bobReceived!.manifest.preview.segments).toHaveLength(2);
        expect(bobReceived!.manifest.start_time).toBe(1764410423);
        expect(bobReceived!.manifest.end_time).toBe(1764410537);

        for (const seg of telemetry.segments) {
          for (const pt of seg) {
            expect(pt.lat).not.toBeNull();
            expect(pt.lon).not.toBeNull();
            expect(isInsideAnyPrivacyZone(pt.lat!, pt.lon!, PRIVACY_ZONES)).toBe(
              false,
            );
          }
        }
        for (const seg of bobReceived!.manifest.preview.segments) {
          for (const [lat, lon] of seg) {
            expect(isInsideAnyPrivacyZone(lat, lon, PRIVACY_ZONES)).toBe(false);
          }
        }

        const serializedManifest = JSON.stringify(bobReceived!.manifest);
        const serializedTelemetry = JSON.stringify(telemetry);
        for (const payload of [serializedManifest, serializedTelemetry]) {
          expect(payload).not.toContain("999888777");
          expect(payload).not.toContain("72.5");
          expect(payload).not.toContain('"source"');
        }

        // 5. Indoor ride round-trip
        const indoorFit = loadFixture("indoor-no-gps.fit");
        const publishedIndoor = await aliceService.importAndPublishFit(indoorFit);

        await bobService.syncFeed();
        const bobIndoor = (await bobService.listVisibleActivities()).find(
          (a) => a.eventId === publishedIndoor.event.id,
        );
        expect(bobIndoor).toBeDefined();
        expect(bobIndoor!.manifest.preview.segments).toEqual([]);
        expect(bobIndoor!.manifest.preview.bbox).toBeNull();
        expect(bobIndoor!.manifest.extensions.cycling?.avg_power_w).toBeGreaterThan(
          200,
        );
        expect(bobIndoor!.manifest.extensions.cycling?.avg_hr_bpm).toBeGreaterThan(
          145,
        );
        expect(bobIndoor!.manifest.extensions.cycling?.avg_cadence_rpm).toBe(90);

        const indoorTelemetry = await bobService.loadTelemetryBlob(
          publishedIndoor.event.id,
        );
        expect(indoorTelemetry.segments).toHaveLength(1);
        expect(indoorTelemetry.segments[0]).toHaveLength(90);

        // 6. Idempotent re-sync & NIP-09 deletion tombstone
        const countBeforeResync = (await bobService.listVisibleActivities()).length;
        await bobService.syncFeed();
        expect(await bobService.listVisibleActivities()).toHaveLength(
          countBeforeResync,
        );

        await aliceService.requestDelete(publishedIndoor.event.id);
        await bobService.syncFeed();

        const bobAfterDelete = await bobService.listVisibleActivities();
        expect(
          bobAfterDelete.some((a) => a.eventId === publishedIndoor.event.id),
        ).toBe(false);
        expect(
          bobAfterDelete.some((a) => a.eventId === published.event.id),
        ).toBe(true);
      },
      20000,
    );
  },
);
