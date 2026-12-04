import "./styles.css";
import { BlossomBlobStore } from "./adapters/blossom";
import { DexieStorageAdapter } from "./adapters/dexieStorage";
import { NostrTransportAdapter } from "./adapters/nostrTransport";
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

  const storage = new DexieStorageAdapter();
  const savedConfig = await storage.getConfig();
  const initialBlossomUrl =
    savedConfig?.blossomUrl ?? DEFAULT_APP_CONFIG.blossomUrl;

  const transport = new NostrTransportAdapter();
  const blobStore = new BlossomBlobStore({
    baseUrl: initialBlossomUrl,
    crypto: webCryptoAdapter,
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
}

void bootstrap();
