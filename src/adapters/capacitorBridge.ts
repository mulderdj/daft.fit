/**
 * Strict, dependency-free runtime bridge to Capacitor 8 native plugins.
 * Works seamlessly in browser PWAs, Vitest (Node/jsdom), and Capacitor Android/iOS
 * WebViews without pulling native-only runtime code into pure protocol modules.
 */

export interface PluginListenerHandle {
  remove(): Promise<void>;
}

export interface CapacitorHttpRequestOptions {
  url: string;
  method?: string;
  headers?: Record<string, string>;
  data?: string | Record<string, unknown>;
  dataType?: "file" | "formData" | "text" | "json";
  responseType?: "arraybuffer" | "blob" | "json" | "text" | "document";
}

export interface CapacitorHttpResponse {
  data: unknown;
  status: number;
  headers: Record<string, string>;
  url: string;
}

export interface CapacitorHttpPlugin {
  request(options: CapacitorHttpRequestOptions): Promise<CapacitorHttpResponse>;
}

export interface AppStateEvent {
  isActive: boolean;
}

export interface CapacitorAppPlugin {
  addListener(
    eventName: "appStateChange",
    listenerFunc: (state: AppStateEvent) => void,
  ): Promise<PluginListenerHandle>;
}

export interface SharedFileItem {
  uri: string;
  name?: string;
  mimeType?: string;
}

export interface ShareReceivedEvent {
  title?: string;
  texts?: string[];
  files?: SharedFileItem[];
}

export interface CapacitorShareTargetPlugin {
  addListener(
    eventName: "shareReceived",
    listenerFunc: (event: ShareReceivedEvent) => void,
  ): Promise<PluginListenerHandle>;
}

export interface CapacitorFilesystemPlugin {
  readFile(options: { path: string }): Promise<{ data: string | Blob }>;
  deleteFile?(options: { path: string }): Promise<void>;
}

/**
 * Matches `capacitor-secure-storage-plugin` (v0.14+, Capacitor 8) backed by
 * iOS Keychain and Android Keystore (AES-GCM).
 */
export interface CapacitorSecureStoragePlugin {
  get(options: { key: string }): Promise<{ value: string }>;
  set(options: { key: string; value: string }): Promise<{ value: boolean }>;
  remove(options: { key: string }): Promise<{ value: boolean }>;
}

export interface CapacitorPluginsMap {
  CapacitorHttp?: CapacitorHttpPlugin;
  App?: CapacitorAppPlugin;
  CapacitorShareTarget?: CapacitorShareTargetPlugin;
  Filesystem?: CapacitorFilesystemPlugin;
  SecureStoragePlugin?: CapacitorSecureStoragePlugin;
}

export interface CapacitorRuntimeLike {
  isNativePlatform(): boolean;
  getPlatform(): string;
  convertFileSrc?(filePath: string): string;
  Plugins?: CapacitorPluginsMap;
}

function isObject(value: unknown): value is Record<string, unknown> {
  return typeof value === "object" && value !== null;
}

/**
 * Reads the global `Capacitor` runtime injected by Capacitor's native bridge
 * (returns null when executing in a standard browser PWA or Node/Vitest).
 */
export function getCapacitorRuntime(): CapacitorRuntimeLike | null {
  const g = globalThis as Record<string, unknown>;
  const cap = g.Capacitor;
  if (!isObject(cap)) {
    return null;
  }
  if (
    typeof cap.isNativePlatform !== "function" ||
    typeof cap.getPlatform !== "function"
  ) {
    return null;
  }
  return cap as unknown as CapacitorRuntimeLike;
}

export function isNativeCapacitorRuntime(
  runtime: CapacitorRuntimeLike | null = getCapacitorRuntime(),
): boolean {
  if (!runtime) {
    return false;
  }
  try {
    return runtime.isNativePlatform() === true;
  } catch {
    return false;
  }
}

export interface RuntimeEnvironmentSummary {
  platform: string;
  isNative: boolean;
  httpTransport: "capacitor-native-http" | "browser-fetch";
  keyStorage: "native-keychain-keystore" | "indexeddb";
}

export function describeRuntimeEnvironment(
  runtime: CapacitorRuntimeLike | null = getCapacitorRuntime(),
): RuntimeEnvironmentSummary {
  const native = isNativeCapacitorRuntime(runtime);
  const hasNativeHttp = native && Boolean(runtime?.Plugins?.CapacitorHttp);
  const hasSecureStorage = native && Boolean(runtime?.Plugins?.SecureStoragePlugin);
  return {
    platform: native && runtime ? runtime.getPlatform() : "web",
    isNative: native,
    httpTransport: hasNativeHttp ? "capacitor-native-http" : "browser-fetch",
    keyStorage: hasSecureStorage ? "native-keychain-keystore" : "indexeddb",
  };
}
