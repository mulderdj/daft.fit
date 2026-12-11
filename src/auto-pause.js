// @ts-check
//
// Auto-pause: when the ride stops, the clock does too; when it goes on, so
// does the clock. What tells it (Settings > Ride behaviour):
//   auto     power while a power source gives some, else speed (outdoors),
//            else cadence; none of them: never
//   power    the trainer or power meter gives 0 W
//   cadence  the pedals stop
//   speed    below the speed the rider chose (km/h)
// Paused after STOP_S seconds stopped; going on after GO_S seconds moving
// (power: at once, above RESUME_W). A pause the rider made is theirs: only an
// auto-pause goes on by itself. Ticked once a second (watch.js).
//

const STOP_S = 4;
const GO_S = 2;
const RESUME_W = 40;
const BY = /** @type {const} */ (['auto', 'power', 'cadence', 'speed']);
const SPEED_DEFAULT_KMH = 3;

/**
 * @param {{pause: () => void, resume: () => void}} actions
 */
function createAutoPause({pause, resume}) {
    let by = /** @type {string} */ ('auto');
    let kmh = SPEED_DEFAULT_KMH;
    let speed = 0, cadence = 0;
    const seen = {power: false, speed: false, cadence: false};
    let stoppedFor = 0, goingFor = 0, autoPaused = false;

    /** What tells, now. @returns {'power' | 'cadence' | 'speed' | null} */
    function signal() {
        if(by === 'power' || by === 'cadence' || by === 'speed') return by;
        return seen.power ? 'power' : seen.speed ? 'speed' : seen.cadence ? 'cadence' : null;
    }

    return {
        /** @param {{autoPauseBy?: unknown, autoPauseKmh?: unknown}} sources */
        configure(sources) {
            if(BY.includes(/** @type {any} */ (sources?.autoPauseBy))) by = /** @type {string} */ (sources.autoPauseBy);
            const k = Number(sources?.autoPauseKmh);
            if(Number.isFinite(k) && k >= 0 && k <= 30) kmh = k;
        },
        /** @param {number} mps */
        speed(mps) { speed = Number(mps) || 0; if(speed > 0) seen.speed = true; },
        /** @param {number} rpm */
        cadence(rpm) { cadence = Number(rpm) || 0; if(cadence > 0) seen.cadence = true; },
        /** A new ride: what was seen goes. */
        reset() {
            seen.power = seen.speed = seen.cadence = false;
            stoppedFor = goingFor = 0;
            autoPaused = false;
        },
        /** The rider paused or went on by hand: theirs. */
        manual() { autoPaused = false; stoppedFor = goingFor = 0; },
        /**
         * Once a second.
         * @param {{watts: number, started: boolean, paused: boolean, enabled: boolean}} now
         */
        tick({watts, started, paused, enabled}) {
            if(watts > 0) seen.power = true;
            if(!enabled) { stoppedFor = goingFor = 0; return; }
            const s = signal();
            if(!s) return;
            const kmhNow = speed * 3.6;
            const stopped = s === 'power' ? watts === 0 : s === 'cadence' ? cadence === 0 : kmhNow < kmh;
            const going = s === 'power' ? watts > RESUME_W : s === 'cadence' ? cadence > 0 : kmhNow >= Math.max(kmh, 0.5);
            if(started) {
                stoppedFor = stopped ? stoppedFor + 1 : 0;
                if(stoppedFor >= STOP_S) { stoppedFor = 0; autoPaused = true; pause(); }
            } else if(paused && autoPaused) {
                goingFor = going ? goingFor + 1 : 0;
                if(goingFor >= (s === 'power' ? 1 : GO_S)) { goingFor = 0; autoPaused = false; resume(); }
            }
        },
        get by() { return by; },
        get kmh() { return kmh; },
    };
}

export { createAutoPause, BY as AUTO_PAUSE_BY, SPEED_DEFAULT_KMH };
