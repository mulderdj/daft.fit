import {
  getCapacitorRuntime,
  isNativeCapacitorRuntime,
  type CapacitorRuntimeLike,
} from "./capacitorBridge";

export interface LifecycleCleanup {
  remove(): Promise<void>;
}

/**
 * Wires explicit foreground resume hooks (no background daemons):
 * - Web/PWA: `window` `online` and `document` `visibilitychange` -> visible
 * - Capacitor Native (iOS/Android): `App.addListener("appStateChange")` -> `isActive === true`
 */
export async function registerForegroundSyncListeners(
  onForegroundResume: () => void,
  runtime: CapacitorRuntimeLike | null = getCapacitorRuntime(),
): Promise<LifecycleCleanup> {
  const cleanups: Array<() => Promise<void>> = [];

  if (typeof window !== "undefined") {
    const onOnline = (): void => {
      onForegroundResume();
    };
    window.addEventListener("online", onOnline);
    cleanups.push(async () => {
      window.removeEventListener("online", onOnline);
    });
  }

  if (typeof document !== "undefined") {
    const onVisibility = (): void => {
      if (document.visibilityState === "visible") {
        onForegroundResume();
      }
    };
    document.addEventListener("visibilitychange", onVisibility);
    cleanups.push(async () => {
      document.removeEventListener("visibilitychange", onVisibility);
    });
  }

  if (isNativeCapacitorRuntime(runtime) && runtime?.Plugins?.App) {
    const handle = await runtime.Plugins.App.addListener(
      "appStateChange",
      (state) => {
        if (state.isActive) {
          onForegroundResume();
        }
      },
    );
    cleanups.push(() => handle.remove());
  }

  return {
    async remove(): Promise<void> {
      for (const fn of cleanups) {
        await fn();
      }
    },
  };
}
