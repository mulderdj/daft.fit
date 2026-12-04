// @ts-check
//
// Spin-down reminder, per trainer
//
// Trainers with a brake that drifts (Tacx Flux, Flow, Vortex, older Wahoo
// KICKRs, …) need a regular spin-down; self-calibrating ones (Tacx Neo) don't.
// For each connected trainer (keyed by its device id) this counts saved rides
// since the rider last marked a spin-down, and reminds once per connection
// when the count reaches that trainer's threshold. The default threshold is 10
// rides for trainer names known to need spin-downs and off for the rest; the
// rider can change it on the Smart Trainer card. The spin-down itself is done
// in the trainer maker's app; Soigneur only keeps count.
//
// State lives in `sources.spinDownTrainers` (this device's settings):
//   {[trainerId]: {name, every, rides, at}}
//     every  rides between spin-downs (0 = off)
//     rides  saved rides on this trainer since the last spin-down
//     at     YYYY-MM-DD of the last spin-down, or null
//
// Publishes `spin-down:state` = {trainer: {id, name} | null, entry | null}.
//

import { xf as defaultXf } from './functions.js';

const SPIN_DOWN_STEPS = [0, 5, 10, 15, 20, 30];
const DEFAULT_SPIN_DOWN_EVERY = 10;
// Rides shorter than this don't count toward the spin-down interval.
const MIN_RIDE_SEC = 10 * 60;
const CONTROLLABLES = ['ble:controllable', 'ant:controllable'];

// Trainer names that need regular spin-downs. Tacx Neo calibrates itself.
const NEEDS_SPIN_DOWN = /\b(flux|flow|vortex|bushido|satori|genius|kickr|novo|qubo)\b/i;

/** @param {string | null | undefined} name */
function needsSpinDown(name) {
    const n = String(name ?? '');
    return NEEDS_SPIN_DOWN.test(n) && !/\bneo\b/i.test(n);
}

/**
 * The stored entry for a trainer, or its default.
 * @param {any} sources
 * @param {string} id
 * @param {string} [name]
 */
function trainerEntry(sources, id, name = '') {
    const stored = sources?.spinDownTrainers?.[id];
    const every = Number(stored?.every);
    return {
        name: stored?.name || name,
        every: SPIN_DOWN_STEPS.includes(every) ? every : (needsSpinDown(stored?.name || name) ? DEFAULT_SPIN_DOWN_EVERY : 0),
        rides: Math.max(0, Number(stored?.rides) || 0),
        at: typeof stored?.at === 'string' ? stored.at : null,
    };
}

/** @param {number} current */
function nextSpinDownSetting(current) {
    const i = SPIN_DOWN_STEPS.indexOf(current);
    return SPIN_DOWN_STEPS[(i + 1) % SPIN_DOWN_STEPS.length];
}

/** @param {number} every */
function formatSpinDownSetting(every) {
    return every > 0 ? `Every ${every} rides` : 'Off';
}

/** @param {{rides: number, at: string | null}} entry */
function formatSpinDownStatus(entry) {
    const rides = Math.max(0, Number(entry?.rides) || 0);
    const count = `${rides} ${rides === 1 ? 'ride' : 'rides'}`;
    if(!entry?.at) return rides > 0 ? `Not marked · ${count}` : 'Not marked';
    const [y, m, d] = entry.at.split('-').map(Number);
    const date = new Date(y, m - 1, d).toLocaleDateString(undefined, {day: 'numeric', month: 'short'});
    return `${count} since ${date}`;
}

/**
 * The reminder text when a spin-down is due, otherwise null.
 * @param {{every: number, rides: number}} entry
 * @returns {string | null}
 */
function spinDownReminder(entry) {
    if(!(entry?.every > 0) || !(entry.rides >= entry.every)) return null;
    return `${entry.rides} rides since this trainer's last spin-down — calibrate it in the trainer's app before riding, then tap Spin-down done on the Smart Trainer card.`;
}

/** @param {Date} [date] */
function localDay(date = new Date()) {
    const pad = (/** @type {number} */ n) => String(n).padStart(2, '0');
    return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())}`;
}

/**
 * Wires the per-trainer counter, the on-connect reminder and the card's
 * actions (`ui:spinDownEvery`, `ui:spinDownDone`) to `xf`.
 * @param {{ xf?: typeof defaultXf }} [options]
 */
function startSpinDown(options = {}) {
    const bus = options.xf ?? defaultXf;
    const abortController = new AbortController();
    const signal = { signal: abortController.signal };

    /** @type {any} */
    let sources = {};
    /** @type {{id: string, name: string} | null} */
    let trainer = null;
    /** @type {{id: string, name: string} | null} */
    let rideTrainer = null;
    let elapsed = 0;

    function publish() {
        bus.dispatch('spin-down:state', {
            trainer,
            entry: trainer ? trainerEntry(sources, trainer.id, trainer.name) : null,
        });
    }

    /** @param {string} id @param {string} name @param {object} patch */
    function save(id, name, patch) {
        const entry = {...trainerEntry(sources, id, name), ...patch};
        bus.dispatch('sources', {spinDownTrainers: {...(sources.spinDownTrainers ?? {}), [id]: entry}});
    }

    bus.sub('db:sources', s => {
        if(!s) return;
        sources = s;
        publish();
    }, signal);
    // Saving a ride resets elapsed to 0 before 'activity:save:success' reaches
    // us, so keep the last non-zero value of the ride.
    bus.sub('db:elapsed', x => { if(Number(x) > 0) elapsed = Number(x); }, signal);

    bus.sub('sensor:connected', info => {
        if(!info || !CONTROLLABLES.includes(info.identifier)) return;
        const id = String(info.id ?? info.name ?? '');
        if(!id) return;
        trainer = {id, name: String(info.name ?? '')};
        rideTrainer = trainer;
        publish();
        const text = spinDownReminder(trainerEntry(sources, id, trainer.name));
        if(text) bus.dispatch('ui:toast', {text, tone: 'warn', duration: 10000});
    }, signal);

    for(const identifier of CONTROLLABLES) {
        bus.sub(`${identifier}:disconnected`, () => {
            trainer = null;
            publish();
        }, signal);
    }

    bus.sub('activity:save:success', () => {
        if(rideTrainer && elapsed >= MIN_RIDE_SEC) {
            const e = trainerEntry(sources, rideTrainer.id, rideTrainer.name);
            save(rideTrainer.id, rideTrainer.name, {rides: e.rides + 1});
        }
        elapsed = 0;
        rideTrainer = trainer;
    }, signal);

    bus.sub('ui:spinDownEvery', () => {
        if(!trainer) return;
        save(trainer.id, trainer.name, {every: nextSpinDownSetting(trainerEntry(sources, trainer.id, trainer.name).every)});
    }, signal);

    bus.sub('ui:spinDownDone', () => {
        if(!trainer) return;
        save(trainer.id, trainer.name, {rides: 0, at: localDay()});
        bus.dispatch('ui:toast', {text: 'Spin-down marked — counting rides from today.', tone: 'good'});
    }, signal);

    return Object.freeze({ stop: () => abortController.abort() });
}

export {
    SPIN_DOWN_STEPS,
    DEFAULT_SPIN_DOWN_EVERY,
    MIN_RIDE_SEC,
    needsSpinDown,
    trainerEntry,
    nextSpinDownSetting,
    formatSpinDownSetting,
    formatSpinDownStatus,
    spinDownReminder,
    localDay,
    startSpinDown,
};
