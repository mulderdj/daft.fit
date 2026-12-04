import "./styles.css";
import { registerForegroundSyncListeners } from "./adapters/appLifecycle";
import { BlossomBlobStore } from "./adapters/blossom";
import { selectPlatformFetch } from "./adapters/capacitorHttp";
import { DexieStorageAdapter } from "./adapters/dexieStorage";
import { SecureKeyStorageAdapter } from "./adapters/secureKeyStorage";
import { NostrTransportAdapter } from "./adapters/nostrTransport";
import { registerShareTargetListener } from "./adapters/shareTarget";
import {
  nodeOrWebCompressionAdapter,
  webCryptoAdapter,
} from "./adapters/types";
import { ActivityService, DEFAULT_APP_CONFIG } from "./app/activityService";
import { ActivityApp } from "./ui/app";

async function bootstrap(): Promise<void> {
  const root = document.getElementById("app");
  if (!root) {
    throw new Error('Root mount element "#app" not found');
  }

  // Best-effort durable storage request to mitigate browser IndexedDB eviction
  if (typeof navigator !== "undefined" && navigator.storage?.persist) {
    void navigator.storage.persist().catch(() => undefined);
  }

  const storage = new SecureKeyStorageAdapter(new DexieStorageAdapter());
  const savedConfig = await storage.getConfig();
  const initialBlossomUrl =
    savedConfig?.blossomUrl ?? DEFAULT_APP_CONFIG.blossomUrl;

  const transport = new NostrTransportAdapter();
  const platformFetch = selectPlatformFetch();

  const blobStore = new BlossomBlobStore({
    baseUrl: initialBlossomUrl,
    crypto: webCryptoAdapter,
    fetchImpl: platformFetch,
  });

  const service = new ActivityService({
    storage,
    transport,
    blobStore,
    crypto: webCryptoAdapter,
    compression: nodeOrWebCompressionAdapter,
    getLastBlossomStatus: () => blobStore.lastHttpStatus,
  });

  const app = new ActivityApp(root, service, {
    onBlossomUrlChanged: (nextUrl) => {
      blobStore.setBaseUrl(nextUrl);
    },
  });

  await app.mount();

  // Wire Capacitor native App resume & visibility foreground sync
  await registerForegroundSyncListeners(() => {
    app.triggerForegroundSync();
  });

  // Wire OS Share Sheet (.fit from Garmin/Wahoo/Files) & PWA file handler into redaction preview
  await registerShareTargetListener({
    onFitFile: async (payload) => {
      await app.receiveSharedFit(payload.filename, payload.bytes);
    },
    onError: (err) => {
      console.error("Incoming share target error:", err);
    },
    fetchImpl: platformFetch,
  });
}

void bootstrap();
