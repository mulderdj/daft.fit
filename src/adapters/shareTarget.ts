import {
  getCapacitorRuntime,
  isNativeCapacitorRuntime,
  type CapacitorFilesystemPlugin,
  type CapacitorRuntimeLike,
  type SharedFileItem,
  type ShareReceivedEvent,
} from "./capacitorBridge";
import { base64ToUint8Array } from "./capacitorHttp";

export interface IncomingFitPayload {
  filename: string;
  bytes: Uint8Array;
  origin: "capacitor-share-target" | "pwa-launch-queue";
}

export interface ShareTargetRegistrationOptions {
  onFitFile: (payload: IncomingFitPayload) => void | Promise<void>;
  onError?: (error: Error) => void;
  runtime?: CapacitorRuntimeLike | null;
  fetchImpl?: typeof fetch;
}

export interface UnsubscribeHandle {
  unsubscribe(): Promise<void>;
}

const FIT_MIME_TYPES = new Set([
  "application/vnd.ant.fit",
  "application/fit",
  "application/x-fit",
]);

const GENERIC_BINARY_MIMES = new Set([
  "",
  "application/octet-stream",
  "binary/octet-stream",
]);

function extractBasename(uriOrName: string): string {
  const clean = uriOrName.split("?")[0]!.split("#")[0]!;
  const parts = clean.split("/");
  const last = parts[parts.length - 1] ?? "";
  try {
    return decodeURIComponent(last);
  } catch {
    return last;
  }
}

/**
 * Determines whether a shared OS file is a candidate `.fit` activity file.
 * Accepts explicit `.fit` extensions (case-insensitive) or known ANT/FIT MIME types.
 * Generic `application/octet-stream` shares are accepted only when the filename ends in `.fit`
 * or has no conflicting non-FIT extension (Garmin/Wahoo mobile exports often omit extensions).
 */
export function isCandidateFitFile(
  name?: string,
  mimeType?: string,
  uri?: string,
): boolean {
  const effectiveName = (name?.trim() || (uri ? extractBasename(uri) : "")).toLowerCase();
  const normalizedMime = (mimeType ?? "").trim().toLowerCase().split(";")[0]!;

  if (effectiveName.endsWith(".fit")) {
    return true;
  }
  if (FIT_MIME_TYPES.has(normalizedMime)) {
    return true;
  }
  if (
    GENERIC_BINARY_MIMES.has(normalizedMime) &&
    effectiveName.length > 0 &&
    !effectiveName.includes(".")
  ) {
    return true;
  }
  return false;
}

/**
 * Picks the first candidate `.fit` file from a `@capgo/capacitor-share-target` event.
 */
export function extractFitShareFile(
  event: ShareReceivedEvent,
): SharedFileItem | null {
  if (!Array.isArray(event.files) || event.files.length === 0) {
    return null;
  }
  for (const file of event.files) {
    if (
      file &&
      typeof file.uri === "string" &&
      file.uri.trim().length > 0 &&
      isCandidateFitFile(file.name, file.mimeType, file.uri)
    ) {
      return file;
    }
  }
  return null;
}

/**
 * Reads raw bytes from a shared native file URI via `@capacitor/filesystem`
 * (primary path on iOS/Android) or `Capacitor.convertFileSrc` + `fetch` fallback.
 */
export async function readSharedFileBytes(
  uri: string,
  filesystem?: CapacitorFilesystemPlugin,
  runtime?: CapacitorRuntimeLike | null,
  fetchImpl: typeof fetch = globalThis.fetch.bind(globalThis),
): Promise<Uint8Array> {
  if (filesystem) {
    const result = await filesystem.readFile({ path: uri });
    if (typeof result.data === "string") {
      return base64ToUint8Array(result.data);
    }
    if (typeof Blob !== "undefined" && result.data instanceof Blob) {
      return new Uint8Array(await result.data.arrayBuffer());
    }
  }

  if (runtime?.convertFileSrc) {
    const webUrl = runtime.convertFileSrc(uri);
    const res = await fetchImpl(webUrl);
    if (!res.ok) {
      throw new Error(`Failed to read shared file (${res.status}): ${uri}`);
    }
    return new Uint8Array(await res.arrayBuffer());
  }

  throw new Error(
    "Cannot read shared file URI: @capacitor/filesystem plugin is unavailable",
  );
}

/**
 * Cleans up temporary copies created under Android's `shared_files` cache directory
 * by `@capgo/capacitor-share-target` so repeated ride shares do not accumulate disk usage.
 */
async function cleanupAndroidTempCopy(
  uri: string,
  filesystem?: CapacitorFilesystemPlugin,
): Promise<void> {
  if (!filesystem?.deleteFile) {
    return;
  }
  if (!uri.includes("/shared_files/")) {
    return;
  }
  try {
    await filesystem.deleteFile({ path: uri });
  } catch {
    // Best-effort cleanup; plugin also prunes files older than 24h
  }
}

interface LaunchQueueFileHandleLike {
  name?: string;
  getFile(): Promise<File>;
}

interface LaunchParamsLike {
  files?: LaunchQueueFileHandleLike[];
}

interface LaunchQueueLike {
  setConsumer(consumer: (params: LaunchParamsLike) => void): void;
}

function getWindowLaunchQueue(): LaunchQueueLike | null {
  if (typeof window === "undefined") {
    return null;
  }
  const w = window as unknown as Record<string, unknown>;
  const lq = w.launchQueue;
  if (
    typeof lq === "object" &&
    lq !== null &&
    typeof (lq as Record<string, unknown>).setConsumer === "function"
  ) {
    return lq as LaunchQueueLike;
  }
  return null;
}

/**
 * Registers incoming `.fit` file handlers for:
 * 1. Capacitor native OS Share Sheet (`@capgo/capacitor-share-target` on iOS/Android)
 * 2. PWA File Handling API (`window.launchQueue`) when installed as a desktop/Android PWA
 *
 * Invariant compliance: this adapter NEVER redacts, signs, or publishes. It only
 * reads raw bytes and delivers them to the UI preview confirmation pipeline.
 */
export async function registerShareTargetListener(
  options: ShareTargetRegistrationOptions,
): Promise<UnsubscribeHandle> {
  const runtime =
    options.runtime !== undefined ? options.runtime : getCapacitorRuntime();
  const cleanups: Array<() => Promise<void>> = [];

  // 1. Native Capacitor Share Target listener (iOS & Android)
  if (
    isNativeCapacitorRuntime(runtime) &&
    runtime?.Plugins?.CapacitorShareTarget
  ) {
    const sharePlugin = runtime.Plugins.CapacitorShareTarget;
    const filesystem = runtime.Plugins.Filesystem;

    const handle = await sharePlugin.addListener("shareReceived", (event) => {
      void (async () => {
        try {
          const candidate = extractFitShareFile(event);
          if (!candidate) {
            return;
          }
          const bytes = await readSharedFileBytes(
            candidate.uri,
            filesystem,
            runtime,
            options.fetchImpl,
          );
          const filename =
            candidate.name?.trim() ||
            extractBasename(candidate.uri) ||
            "shared-activity.fit";
          await options.onFitFile({
            filename,
            bytes,
            origin: "capacitor-share-target",
          });
          await cleanupAndroidTempCopy(candidate.uri, filesystem);
        } catch (err) {
          const wrapped = err instanceof Error ? err : new Error(String(err));
          options.onError?.(wrapped);
        }
      })();
    });

    cleanups.push(() => handle.remove());
  }

  // 2. Installed PWA File Handling API (window.launchQueue)
  const launchQueue = getWindowLaunchQueue();
  if (launchQueue) {
    launchQueue.setConsumer((params) => {
      void (async () => {
        try {
          const handles = params.files ?? [];
          for (const handle of handles) {
            const file = await handle.getFile();
            if (!isCandidateFitFile(file.name, file.type)) {
              continue;
            }
            const bytes = new Uint8Array(await file.arrayBuffer());
            await options.onFitFile({
              filename: file.name || "opened-activity.fit",
              bytes,
              origin: "pwa-launch-queue",
            });
            break;
          }
        } catch (err) {
          const wrapped = err instanceof Error ? err : new Error(String(err));
          options.onError?.(wrapped);
        }
      })();
    });
  }

  return {
    async unsubscribe(): Promise<void> {
      for (const fn of cleanups) {
        await fn();
      }
    },
  };
}
