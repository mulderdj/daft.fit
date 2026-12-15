// @ts-check
//
// The platform the app runs on, and its patch: one code base, a thin layer
// per platform.
//
//   web      the browser (Docker, the PWA): nothing to patch
//   android  the Capacitor app: native Bluetooth, GPS, camera hole, screen
//            kept on (src/platform/android/), loaded only there
//   desktop  the Electron app (electron/main.cjs): Web Bluetooth works as
//            on the web, through app://daft; the OS keychain seals the key
//
// startPlatform() before the app starts; the rest of the app asks
// `platform` (kind, native) instead of checking for Capacitor or Electron.
//

/** @returns {'web' | 'android' | 'desktop'} */
function detect() {
    if(typeof window === 'undefined') return 'web';
    // Capacitor's bridge is in the page before any script runs
    const cap = /** @type {any} */ (window).Capacitor;
    if(cap?.isNativePlatform?.() || cap?.getPlatform?.() === 'android') return 'android';
    // the Android app's page without a window (src/background.html): its own small bridge
    if(/** @type {any} */ (window).DaftHeadless) return 'android';
    if(location.protocol === 'app:') return 'desktop';
    return 'web';
}

const kind = detect();

const platform = Object.freeze({
    kind,
    /** an app that carries its own files (no service worker, no same-origin server) */
    native: kind !== 'web',
    android: kind === 'android',
    desktop: kind === 'desktop',
});

let started = null;

/** loads the platform's patch once; resolves when it is in place */
function startPlatform() {
    started ??= (async () => {
        if(platform.android) {
            try {
                const android = await import('./android/index.js');
                // riders and settings were read before the restore: start again with them
                if(await android.restoreStorage() > 0) {
                    location.reload();
                    return new Promise(() => {});
                }
            } catch(e) { console.error(':platform :android', e); }
        } else if(platform.desktop) {
            try { await import('./desktop.js'); } catch(e) { console.error(':platform :desktop', e); }
        }
        return platform;
    })();
    return started;
}

export { platform, startPlatform, detect };
