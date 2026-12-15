// @ts-check
//
// The Android patch (Capacitor), loaded by src/platform/index.js only in the
// app. Bluetooth goes through the native plugin, GPS too, every ride keeps
// going in the background (a foreground service), the screen stays on (the WebView may have no Screen Wake
// Lock), and full screen hides the system bars and steps around the camera
// hole.
//

import { Capacitor, registerPlugin, SystemBars, SystemBarsStyle } from '@capacitor/core';
import { barStyleFor } from './bar-style.js';
import { KeepAwake } from '@capacitor-community/keep-awake';
import { xf } from '../../functions.js';
import { lock } from '../../lock.js';
import { fileHandler } from '../../file.js';
import { setNativeSpeechPlugin } from '../../voice-coach/speech.js';
import { installNativeBluetooth } from './bluetooth.js';
import { installNativeGeolocation } from './gps.js';
import { installRideService } from './ride-service.js';
import { startCutout, shareNativeFile } from './cutout.js';
import { receiveDeepLink } from '../../daft-backend/deep-links.js';
import { t } from '../../i18n/index.js';
import { Preferences } from '@capacitor/preferences';
import { durable } from '../../storage/durable.js';

// settings, riders and keys: mirrored to Preferences, which the OS doesn't
// evict like the WebView's storage; what the WebView lost comes back before
// the app starts. Resolves to the number of keys restored.
async function restoreStorage() {
    durable.useMirror(Preferences);
    return durable.restore();
}

function initAndroidPlatform() {
    if(!Capacitor.isNativePlatform()) return false;

    if(Capacitor.isPluginAvailable('NativeTts')) {
        setNativeSpeechPlugin(registerPlugin('NativeTts'));
    }

    try {
        installNativeBluetooth();
    } catch(e) {
        console.warn(':native :bluetooth', e);
    }

    installNativeGeolocation();
    try {
        installRideService();
    } catch(e) {
        console.warn(':native :ride-service', e);
    }
    startCutout();
    fileHandler.setExporter(shareNativeFile);

    // Keep the screen awake while any hold (active/paused ride or phone pairing) is held
    const syncWake = active => {
        (active ? KeepAwake.keepAwake() : KeepAwake.allowSleep())
            .catch(e => console.warn(':native :keep-awake', e));
    };
    xf.sub('wake:active', syncWake);
    lock.useNativeWakeLock(true);
    syncWake(lock.isHeld());

    // Keep system status/navigation bar icons legible across dark and light themes
    const syncBarStyle = mode => {
        const style = /** @type {SystemBarsStyle} */ (barStyleFor(mode, navigator.userAgent));
        SystemBars.setStyle({style}).catch(err => console.warn(':native :system-bars', err));
    };
    const isLight = document.body?.classList.contains('white-theme') || document.body?.classList.contains('outdoor-theme') ||
        (document.body?.classList.contains('auto-theme') &&
            typeof matchMedia === 'function' && matchMedia('(prefers-color-scheme: light)').matches);
    syncBarStyle(isLight ? 'light' : 'dark');
    window.addEventListener('theme:changed', e => {
        const mode = /** @type {CustomEvent} */ (e).detail?.mode;
        if(mode === 'light' || mode === 'dark') syncBarStyle(mode);
    });

    // Full screen hides Android's status and navigation bars too (a swipe from the edge shows them for a moment)
    window.addEventListener('app:fullscreen', e => {
        const full = /** @type {CustomEvent} */ (e).detail === true;
        (full ? SystemBars.hide() : SystemBars.show()).catch(err => console.warn(':native :system-bars', err));
    });

    // Cold-start & warm-start daftfit:// intents routed cleanly through MainActivity & CutoutPlugin
    /** @type {any} */ (window).__daftDeepLinkReady = true;
    window.addEventListener('daft:deeplink', e => {
        const url = /** @type {CustomEvent} */ (e).detail;
        if(typeof url === 'string') receiveDeepLink(url);
    });
    const Cutout = /** @type {any} */ (registerPlugin('Cutout'));
    Cutout?.takeDeepLink?.().then((/** @type {any} */ res) => {
        if(res?.url) receiveDeepLink(res.url);
    }).catch(() => {});

    // a .fit / .gpx / .tcx file opened with the app or shared to it (MainActivity): Activity or Workout?
    const takeFile = () => Cutout?.takeOpenedFile?.().then((/** @type {any} */ res) => {
        if(!res?.data || !res?.name) return;
        return import('../../views/open-file.js').then(m => m.openFile(m.fileFromBase64(res.data, res.name)));
    }).catch((/** @type {any} */ e) => {
        console.warn(':native :open-file', e);
        xf.dispatch('ui:toast', {text: t('open.failed'), tone: 'warn', duration: 5000});
    });
    window.addEventListener('daft:openfile', takeFile);
    takeFile();

    // notifications (NotifyPlugin.java): one channel per kind; a tap opens the app where it points
    const Notify = /** @type {any} */ (registerPlugin('Notify'));
    import('../../notify/index.js').then(({useNotifyBackend, openTarget}) => {
        useNotifyBackend({plugin: Notify});
        window.addEventListener('daft:notifyopen', e => openTarget(/** @type {CustomEvent} */ (e).detail));
        Notify?.takeOpened?.().then((/** @type {any} */ res) => { if(res?.open) openTarget(res.open); }).catch(() => {});
    }).catch(e => console.warn(':native :notify', e));

    return true;
}

initAndroidPlatform();

export { restoreStorage, initAndroidPlatform };
