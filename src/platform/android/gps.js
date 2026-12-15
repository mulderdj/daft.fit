// @ts-check
//
// In the Android app, GPS comes from the phone's location service through
// @capacitor-community/background-geolocation instead of the WebView. It
// asks for no notification of its own: while a ride records, the ride's
// foreground service (ride-service.js, also of type location) keeps the
// fixes coming with the screen off or another app in front, with one
// notification. It stands in for navigator.geolocation's watchPosition /
// clearWatch, so gps.js is unchanged.
//

import { registerPlugin } from '@capacitor/core';
import { refreshRideService } from './ride-service.js';

/** @type {any} */
const BackgroundGeolocation = registerPlugin('BackgroundGeolocation');

/** @param {any} loc */
function toPosition(loc) {
    return {
        coords: {
            latitude: loc.latitude,
            longitude: loc.longitude,
            accuracy: loc.accuracy,
            altitude: loc.altitude ?? null,
            altitudeAccuracy: loc.altitudeAccuracy ?? null,
            heading: loc.bearing ?? null,
            speed: loc.speed ?? null,
            speedAccuracy: loc.speedAccuracy ?? null,
        },
        timestamp: loc.time ?? Date.now(),
    };
}

/** @param {any} err as GeolocationPositionError's codes: 1 denied, 2 unavailable */
function toError(err) {
    return {code: err?.code === 'NOT_AUTHORIZED' ? 1 : 2, message: err?.message ?? String(err)};
}

let next = 1;
const watchers = new Map();   // our id -> Promise of the plugin's watcher id

const nativeGeolocation = {
    /**
     * @param {(pos: any) => void} onPosition
     * @param {(err: any) => void} [onError]
     */
    watchPosition(onPosition, onError) {
        const id = next++;
        const pending = BackgroundGeolocation.addWatcher({
            requestPermissions: true,
            stale: false,
            distanceFilter: 1,
        }, (loc, err) => {
            if(!watchers.has(id)) return;
            if(err) onError?.(toError(err));
            else if(loc) onPosition(toPosition(loc));
        }).catch(err => { onError?.(toError(err)); return null; });
        watchers.set(id, pending);
        // the permission may be new: a recording ride's service becomes a location one too
        pending.then(wid => { if(wid) refreshRideService(); });
        return id;
    },

    /** @param {number} id */
    clearWatch(id) {
        const pending = watchers.get(id);
        watchers.delete(id);
        pending?.then(wid => wid && BackgroundGeolocation.removeWatcher({id: wid})).catch(() => {});
    },

    /**
     * @param {(pos: any) => void} onPosition
     * @param {(err: any) => void} [onError]
     * @param {{timeout?: number}} [options]
     */
    getCurrentPosition(onPosition, onError, options) {
        const rawTimeout = options?.timeout;
        const timeoutMs = rawTimeout === Infinity ? Infinity
            : (typeof rawTimeout === 'number' && Number.isFinite(rawTimeout) && rawTimeout > 0) ? rawTimeout
            : 15_000;
        let settled = false;
        /** @type {number | null} */
        let id = null;
        /** @type {ReturnType<typeof setTimeout> | null} */
        let timer = null;
        const finish = (cb, arg) => {
            if(settled) return;
            settled = true;
            if(timer !== null) { clearTimeout(timer); timer = null; }
            if(id !== null) this.clearWatch(id);
            cb?.(arg);
        };
        id = this.watchPosition(
            pos => finish(onPosition, pos),
            err => finish(onError, err),
        );
        if(settled && id !== null) {
            this.clearWatch(id);
        } else if(Number.isFinite(timeoutMs)) {
            timer = setTimeout(() => {
                finish(onError, {code: 3, message: 'Position timeout'});
            }, timeoutMs);
            /** @type {any} */ (timer)?.unref?.();
        }
    },
};

function installNativeGeolocation() {
    Object.defineProperty(navigator, 'geolocation', {value: nativeGeolocation, configurable: true});
}

export { installNativeGeolocation, nativeGeolocation, toPosition, toError };
