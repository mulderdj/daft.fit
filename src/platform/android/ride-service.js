// @ts-check
//
// In the Android app every ride keeps going in the background: while a ride
// records (started or paused) the native RideService runs in the foreground
// with a partial wake lock, so Bluetooth sensors, GPS and the WebView keep
// running with the screen off or another app in front. Its notification
// shows elapsed time, power and heart rate (about once a second, only when
// they changed) with Pause/Resume and Lap, which do what the ride's own
// buttons do. The service stops once the ride is saved or discarded.
//

import { registerPlugin } from '@capacitor/core';
import { xf } from '../../functions.js';
import { t } from '../../i18n/index.js';

const MIN_GAP_MS = 900;   // about once a second, the clock's tick never skipped

/** @type {{plugin: any, running: boolean} | null} */
let installed = null;

/**
 * @param {{plugin?: any, bus?: {sub: Function, dispatch: Function}, now?: () => number}} [deps]
 */
function installRideService(deps = {}) {
    const plugin = deps.plugin ?? registerPlugin('Ride');
    const bus = deps.bus ?? xf;
    const now = deps.now ?? (() => Date.now());

    let status = 'stopped';
    let running = false;
    let elapsed = 0;
    /** @type {number | null} */
    let power = null;
    /** @type {number | null} */
    let hr = null;
    /** @type {string | null} */
    let workoutName = null;
    let workoutStatus = 'stopped';
    let lastKey = '';
    let lastAt = -Infinity;

    const state = {plugin, running: false};
    installed = state;

    const title = () => (workoutStatus !== 'stopped' && workoutName) ? workoutName : t('rideSvc.title');
    const labels = () => ({
        title: title(),
        channel: t('rideSvc.channel'),
        pause: t('rideSvc.pause'),
        resume: t('rideSvc.resume'),
        lap: t('rideSvc.lap'),
        paused: t('rideSvc.paused'),
    });

    /** @param {boolean} [force] a status change: now, not after the gap */
    function push(force = false) {
        if(!running) return;
        const payload = {
            elapsed: Math.max(0, Math.floor(elapsed)),
            power: power === null ? -1 : power,
            hr: hr === null ? -1 : hr,
            paused: status === 'paused',
            title: title(),
        };
        const key = JSON.stringify(payload);
        if(key === lastKey) return;
        const at = now();
        if(!force && at - lastAt < MIN_GAP_MS) return;
        lastKey = key;
        lastAt = at;
        Promise.resolve(plugin.update(payload)).catch(e => console.warn(':native :ride-service', e));
    }

    function start() {
        if(running) return;
        running = state.running = true;
        lastKey = '';
        Promise.resolve(plugin.start(labels())).catch(e => console.warn(':native :ride-service', e));
    }

    function stop() {
        if(!running) return;
        running = state.running = false;
        Promise.resolve(plugin.stop()).catch(e => console.warn(':native :ride-service', e));
    }

    bus.sub('db:watchStatus', (/** @type {string} */ s) => {
        status = s;
        if(s === 'started' || s === 'paused') {
            start();
            push(true);
        }
        // stopped: the ride is being saved, the service goes once that's done
    });
    bus.sub('activity:save:success', stop);
    bus.sub('activity:save:fail', stop);
    bus.sub('activity:discarded', stop);

    bus.sub('db:elapsed', (/** @type {number} */ s) => { elapsed = Number(s) || 0; push(); });
    bus.sub('db:power1s', (/** @type {number} */ w) => {
        power = Number.isFinite(Number(w)) ? Math.round(Number(w)) : null;
        push();
    });
    bus.sub('db:heartRate', (/** @type {number} */ b) => {
        const n = Math.round(Number(b));
        hr = Number.isFinite(n) && n > 0 ? n : null;
        push();
    });
    bus.sub('db:workout', (/** @type {any} */ w) => { workoutName = w?.meta?.name ?? null; push(true); });
    bus.sub('db:workoutStatus', (/** @type {string} */ s) => { workoutStatus = s ?? 'stopped'; push(true); });

    // the notification's buttons: as the ride view's Pause, Resume and Lap
    Promise.resolve(plugin.addListener?.('action', (/** @type {{action?: string}} */ e) => {
        const action = e?.action;
        if(action === 'pause' && status === 'started') {
            bus.dispatch('ui:watchPause');
        } else if(action === 'resume' && status === 'paused') {
            bus.dispatch('ui:watchStart');
            bus.dispatch('ui:workoutStart');
        } else if(action === 'lap' && status === 'started') {
            bus.dispatch('ui:watchLap');
        }
    })).catch(e => console.warn(':native :ride-service', e));

    return {start, stop, push};
}

/**
 * Once GPS is on (its permission maybe only just granted), the running
 * service starts again so it also runs as a location service.
 */
function refreshRideService() {
    if(!installed?.running) return;
    Promise.resolve(installed.plugin.start({})).catch(e => console.warn(':native :ride-service', e));
}

export { installRideService, refreshRideService, MIN_GAP_MS };
