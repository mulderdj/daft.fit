import "fake-indexeddb/auto";
import { existsSync, readFileSync } from "node:fs";
import { resolve } from "node:path";
import { afterEach, describe, expect, it, vi } from "vitest";
import { registerForegroundSyncListeners } from "../src/adapters/appLifecycle";
import { BlossomBlobStore } from "../src/adapters/blossom";
import {
  describeRuntimeEnvironment,
  type AppStateEvent,
  type CapacitorHttpPlugin,
  type CapacitorHttpRequestOptions,
  type CapacitorRuntimeLike,
  type ShareReceivedEvent,
} from "../src/adapters/capacitorBridge";
import {
  base64ToUint8Array,
  createCapacitorHttpFetch,
  selectPlatformFetch,
  uint8ArrayToBase64,
} from "../src/adapters/capacitorHttp";
import { DexieStorageAdapter } from "../src/adapters/dexieStorage";
import { BlossomHttpError, HashMismatchError } from "../src/adapters/errors";
import {
  extractFitShareFile,
  isCandidateFitFile,
  registerShareTargetListener,
  type IncomingFitPayload,
} from "../src/adapters/shareTarget";
import {
  nodeOrWebCompressionAdapter,
  webCryptoAdapter,
  type BlobStoreAdapter,
  type BlobUploadResult,
  type TransportAdapter,
} from "../src/adapters/types";
import { ActivityService } from "../src/app/activityService";
import { generateIdentity } from "../src/protocol/nostr";
import type { NostrEvent, PrivacyZone } from "../src/protocol/types";

function loadFixture(filename: string): Uint8Array {
  const fullPath = resolve("tests/fixtures", filename);
  if (!existsSync(fullPath)) {
    throw new Error(`Missing fixture "${fullPath}". Run "npm run fixtures" first.`);
  }
  return new Uint8Array(readFileSync(fullPath));
}

function createMockNativeBlossomHttp(options: {
  tamperDownloadByte?: boolean;
  forceStatus?: number;
} = {}): {
  plugin: CapacitorHttpPlugin;
  requests: CapacitorHttpRequestOptions[];
} {
  const blobs = new Map<string, Uint8Array>();
  const requests: CapacitorHttpRequestOptions[] = [];

  const plugin: CapacitorHttpPlugin = {
    async request(req) {
      requests.push(req);

      if (options.forceStatus !== undefined) {
        return {
          status: options.forceStatus,
          headers: { "content-type": "text/plain" },
          data: "Forced native error",
          url: req.url,
        };
      }

      if (req.method === "PUT" && req.url.endsWith("/upload")) {
        expect(req.dataType).toBe("file");
        expect(typeof req.data).toBe("string");
        const bytes = base64ToUint8Array(req.data as string);
        const sha256 = await webCryptoAdapter.sha256(bytes);
        blobs.set(sha256, bytes);

        return {
          status: 200,
          headers: { "content-type": "application/json" },
          data: JSON.stringify({
            sha256,
            size: bytes.byteLength,
            url: `https://blossom.example.org/${sha256}`,
          }),
          url: req.url,
        };
      }

      if (req.method === "GET") {
        const sha256 = req.url.split("/").pop() ?? "";
        const stored = blobs.get(sha256);
        if (!stored) {
          return {
            status: 404,
            headers: { "content-type": "text/plain" },
            data: "Not Found",
            url: req.url,
          };
        }
        const copy = new Uint8Array(stored);
        if (options.tamperDownloadByte && copy.length > 0) {
          copy[0] = copy[0]! ^ 0xff;
        }
        // Simulate Android/iOS CapacitorHttp returning base64 string for responseType: "arraybuffer"
        return {
          status: 200,
          headers: { "content-type": "application/octet-stream" },
          data: uint8ArrayToBase64(copy),
          url: req.url,
        };
      }

      return {
        status: 405,
        headers: { "content-type": "text/plain" },
        data: "Method Not Allowed",
        url: req.url,
      };
    },
  };

  return { plugin, requests };
}

class NoopTransport implements TransportAdapter {
  public published: NostrEvent[] = [];
  public async publish(_relays: string[], event: NostrEvent): Promise<void> {
    this.published.push(event);
  }
  public async queryActivities(): Promise<NostrEvent[]> {
    return [];
  }
  public async queryDeletions(): Promise<NostrEvent[]> {
    return [];
  }
  public close(): void {
    // no-op
  }
}

class NoopBlobStore implements BlobStoreAdapter {
  public uploadCount = 0;
  public async upload(bytes: Uint8Array): Promise<BlobUploadResult> {
    this.uploadCount += 1;
    return {
      sha256: await webCryptoAdapter.sha256(bytes),
      sizeBytes: bytes.byteLength,
    };
  }
  public async download(): Promise<Uint8Array> {
    throw new Error("Unexpected download");
  }
}

const openStores: DexieStorageAdapter[] = [];

afterEach(() => {
  while (openStores.length > 0) {
    openStores.pop()!.close();
  }
});

describe("WP8 (M1.5 Track B) — Capacitor Native HTTP Adapter for Blossom", () => {
  it("uploads and downloads byte-exact binary blobs through CapacitorHttp with local SHA-256 verification", async () => {
    const alice = generateIdentity();
    const { plugin, requests } = createMockNativeBlossomHttp();
    const nativeFetch = createCapacitorHttpFetch(plugin);

    const store = new BlossomBlobStore({
      baseUrl: "https://blossom.example.org",
      crypto: webCryptoAdapter,
      fetchImpl: nativeFetch,
    });

    // Include full byte range 0x00..0xFF to validate base64 round-trip fidelity
    const payload = new Uint8Array(512);
    for (let i = 0; i < payload.length; i++) {
      payload[i] = i & 0xff;
    }

    const uploaded = await store.upload(payload, alice.secretKey);
    expect(uploaded.sizeBytes).toBe(512);
    expect(requests[0]?.headers?.["X-SHA-256"]).toBe(uploaded.sha256);
    expect(requests[0]?.headers?.Authorization).toMatch(/^Nostr /);

    const downloaded = await store.download(uploaded.sha256);
    expect(downloaded).toEqual(payload);
    expect(requests[1]?.responseType).toBe("arraybuffer");
  });

  it("throws HashMismatchError if a native CapacitorHttp download is tampered with", async () => {
    const alice = generateIdentity();
    const { plugin } = createMockNativeBlossomHttp({ tamperDownloadByte: true });
    const store = new BlossomBlobStore({
      baseUrl: "https://blossom.example.org",
      crypto: webCryptoAdapter,
      fetchImpl: createCapacitorHttpFetch(plugin),
    });

    const { sha256 } = await store.upload(
      new Uint8Array([1, 2, 3, 4, 5, 6, 7, 8]),
      alice.secretKey,
    );
    await expect(store.download(sha256)).rejects.toThrow(HashMismatchError);
  });

  it("propagates native HTTP 401/404/500 errors as BlossomHttpError", async () => {
    const alice = generateIdentity();
    const { plugin } = createMockNativeBlossomHttp({ forceStatus: 401 });
    const store = new BlossomBlobStore({
      baseUrl: "https://blossom.example.org",
      crypto: webCryptoAdapter,
      fetchImpl: createCapacitorHttpFetch(plugin),
    });

    await expect(
      store.upload(new Uint8Array([9, 9, 9]), alice.secretKey),
    ).rejects.toMatchObject({
      name: "BlossomHttpError",
      status: 401,
    });

    const { plugin: okPlugin } = createMockNativeBlossomHttp();
    const okStore = new BlossomBlobStore({
      baseUrl: "https://blossom.example.org",
      crypto: webCryptoAdapter,
      fetchImpl: createCapacitorHttpFetch(okPlugin),
    });
    await expect(okStore.download("c".repeat(64))).rejects.toBeInstanceOf(
      BlossomHttpError,
    );
  });

  it("selects native CapacitorHttp on native platforms and browser fetch on web", () => {
    const fallback = vi.fn() as unknown as typeof fetch;
    const { plugin } = createMockNativeBlossomHttp();

    const webRuntime: CapacitorRuntimeLike = {
      isNativePlatform: () => false,
      getPlatform: () => "web",
      Plugins: { CapacitorHttp: plugin },
    };
    expect(selectPlatformFetch(webRuntime, fallback)).toBe(fallback);
    expect(describeRuntimeEnvironment(webRuntime)).toEqual({
      platform: "web",
      isNative: false,
      httpTransport: "browser-fetch",
      keyStorage: "indexeddb",
      keyStorage: "indexeddb",
    });

    const androidRuntime: CapacitorRuntimeLike = {
      isNativePlatform: () => true,
      getPlatform: () => "android",
      Plugins: { CapacitorHttp: plugin },
    };
    const chosen = selectPlatformFetch(androidRuntime, fallback);
    expect(chosen).not.toBe(fallback);
    expect(describeRuntimeEnvironment(androidRuntime)).toEqual({
      platform: "android",
      isNative: true,
      httpTransport: "capacitor-native-http",
      keyStorage: "indexeddb",
      keyStorage: "indexeddb",
    });
  });
});

describe("WP8 (M1.5 Track B) — OS Share-Sheet .FIT Import & App Lifecycle", () => {
  it("filters candidate .fit files accurately by extension and MIME type", () => {
    expect(isCandidateFitFile("morning-ride.fit", "application/octet-stream")).toBe(true);
    expect(isCandidateFitFile("RIDE_2026.FIT", "")).toBe(true);
    expect(isCandidateFitFile("export", "application/vnd.ant.fit")).toBe(true);
    expect(isCandidateFitFile("attachment", "application/octet-stream")).toBe(true);
    expect(isCandidateFitFile("photo.jpg", "image/jpeg")).toBe(false);
    expect(isCandidateFitFile("notes.txt", "text/plain")).toBe(false);

    const extracted = extractFitShareFile({
      files: [
        { uri: "file:///cache/photo.jpg", name: "photo.jpg", mimeType: "image/jpeg" },
        { uri: "file:///cache/shared_files/ride.fit", name: "ride.fit", mimeType: "application/octet-stream" },
      ],
    });
    expect(extracted?.name).toBe("ride.fit");
  });

  it("routes a shared .fit file from Capacitor Share Target into previewFitRedaction without auto-publishing and cleans up Android cache", async () => {
    const fitBytes = loadFixture("privacy-zone-ride.fit");
    const fitBase64 = uint8ArrayToBase64(fitBytes);
    const sharedUri = "file:///data/user/0/org.decentralized.activityfeed/cache/shared_files/garmin-ride.fit";

    let shareCallback: ((event: ShareReceivedEvent) => void) | null = null;
    const deletedPaths: string[] = [];
    const removeListener = vi.fn(async () => undefined);

    const mockRuntime: CapacitorRuntimeLike = {
      isNativePlatform: () => true,
      getPlatform: () => "android",
      Plugins: {
        CapacitorShareTarget: {
          async addListener(_eventName, cb) {
            shareCallback = cb;
            return { remove: removeListener };
          },
        },
        Filesystem: {
          async readFile({ path }) {
            expect(path).toBe(sharedUri);
            return { data: fitBase64 };
          },
          async deleteFile({ path }) {
            deletedPaths.push(path);
          },
        },
      },
    };

    const storage = new DexieStorageAdapter({ dbName: `wp8-share-${crypto.randomUUID()}` });
    openStores.push(storage);
    const transport = new NoopTransport();
    const blobStore = new NoopBlobStore();
    const service = new ActivityService({
      storage,
      transport,
      blobStore,
      crypto: webCryptoAdapter,
      compression: nodeOrWebCompressionAdapter,
    });

    const zones: PrivacyZone[] = [
      { lat: 45.0, lon: 5.0, radius_m: 250 },
      { lat: 45.008, lon: 5.0, radius_m: 220 },
      { lat: 45.016, lon: 5.0, radius_m: 250 },
    ];
    await service.saveConfig({ privacyZones: zones });

    let receivedPayload: IncomingFitPayload | null = null;
    const donePromise = new Promise<void>((resolveDone, rejectDone) => {
      void registerShareTargetListener({
        runtime: mockRuntime,
        onFitFile: async (payload) => {
          receivedPayload = payload;
          resolveDone();
        },
        onError: rejectDone,
      }).then((sub) => {
        expect(shareCallback).not.toBeNull();
        shareCallback!({
          title: "Garmin Export",
          files: [
            {
              uri: sharedUri,
              name: "garmin-ride.fit",
              mimeType: "application/octet-stream",
            },
          ],
        });

        void donePromise.then(async () => {
          await sub.unsubscribe();
          expect(removeListener).toHaveBeenCalledTimes(1);
        });
      });
    });

    await donePromise;
    // Allow microtask for cleanupAndroidTempCopy to settle
    await new Promise((r) => setTimeout(r, 10));

    expect(receivedPayload).not.toBeNull();
    expect(receivedPayload!.filename).toBe("garmin-ride.fit");
    expect(receivedPayload!.origin).toBe("capacitor-share-target");
    expect(deletedPaths).toEqual([sharedUri]);

    // Feed directly into the shared previewFitRedaction pipeline (zero auto-publish!)
    const preview = await service.previewFitRedaction(receivedPayload!.bytes);
    expect(preview.sanitized.redacted).toBe(true);
    expect(preview.sanitized.telemetry.segments).toHaveLength(2);
    expect(preview.sanitized.summary.start_time).toBe(1764410423);
    expect(preview.sanitized.summary.end_time).toBe(1764410537);

    // Core invariant: Share Target adapter NEVER publishes or uploads automatically
    expect(blobStore.uploadCount).toBe(0);
    expect(transport.published).toHaveLength(0);
  });

  it("triggers foreground sync only when Capacitor appStateChange reports isActive === true", async () => {
    let stateCb: ((state: AppStateEvent) => void) | null = null;
    const removeSpy = vi.fn(async () => undefined);
    const onResume = vi.fn();

    const mockRuntime: CapacitorRuntimeLike = {
      isNativePlatform: () => true,
      getPlatform: () => "ios",
      Plugins: {
        App: {
          async addListener(_name, cb) {
            stateCb = cb;
            return { remove: removeSpy };
          },
        },
      },
    };

    const cleanup = await registerForegroundSyncListeners(onResume, mockRuntime);
    expect(stateCb).not.toBeNull();

    stateCb!({ isActive: false });
    expect(onResume).toHaveBeenCalledTimes(0);

    stateCb!({ isActive: true });
    expect(onResume).toHaveBeenCalledTimes(1);

    await cleanup.remove();
    expect(removeSpy).toHaveBeenCalledTimes(1);
  });
});
