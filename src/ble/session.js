// @ts-check
//
// BLE Role Session & Trainer Control Lifecycle Manager
//

import { xf as defaultXf, clamp } from '../functions.js';
import { models } from '../models/models.js';
import { Status, ControlMode } from './enums.js';
import {
    ServiceUUIDs,
    CharacteristicUUIDs,
    createGattQueue,
} from './web-ble.js';
import {
    decodeIndoorBikeData,
    decodeTreadmillData,
    encodeTargetSpeed,
    encodeTargetInclination,
    decodeSupportedSpeedRange,
    decodeSupportedInclinationRange,
    encodeRequestControl,
    encodeReset,
    encodeStartOrResume,
    encodeResistancePercent,
    encodeTargetPower,
    encodeIndoorBikeSimulation,
    decodeSupportedPowerRange,
    decodeSupportedResistanceRange,
    decodeFitnessMachineStatus,
    decodeControlPointResponse,
    FtmsOpCode,
    FtmsResultCode,
} from './protocols/ftms.js';
import { bleLog } from './ble-log.js';
import { createTrainerControl, withTimeout, CONTROL_TIMEOUT_MS } from './trainer-control.js';
import {
    decodeFecFrame,
    encodeFecBasicResistance,
    encodeFecTargetPower,
    encodeFecTrackResistance,
} from './protocols/fec.js';
import { createCyclingPowerDecoder } from './protocols/cps.js';
import { createCscDecoder } from './protocols/csc.js';
import { decodeHeartRateMeasurement } from './protocols/heart-rate.js';
import { decodeRscMeasurement } from './protocols/rsc.js';
import { decodeBatteryLevel } from './protocols/battery.js';
import { decodeMoxyMeasurement } from './protocols/moxy.js';
import { decodeCoreTemperature } from './protocols/core-temp.js';
import { decodeOpenBikeControlButtonState } from './obc/controls.js';

const DEFAULT_RECONNECT_DELAYS_MS = [300, 800, 1800, 4000, 8000, 15000, 30000];   // about a minute
const LOST_AFTER_MS = 3000;         // a drop this long is told to the rider ('<identifier>:lost')
const GOODBYE_MS = 1500;            // the most Disconnect waits for the trainer to let go
const REGAIN_PAUSE_MS = 5000;       // between asking for control back, so two apps don't fight over it

const OP_NAMES = Object.fromEntries(Object.entries(FtmsOpCode).map(([name, code]) => [code, name]));
const RESULT_NAMES = Object.fromEntries(Object.entries(FtmsResultCode).map(([name, code]) => [code, name]));

/** @param {any} e */
function errorText(e) {
    return e?.message || e?.name || String(e ?? 'unknown error');
}

/**
 * Write bytes to a Web Bluetooth characteristic using the best supported method.
 *
 * @param {any} characteristic
 * @param {Uint8Array} bytes
 */
async function writeCharacteristic(characteristic, bytes) {
    if (!characteristic) return;
    if (typeof characteristic.writeValueWithResponse === 'function') {
        await characteristic.writeValueWithResponse(bytes);
    } else if (typeof characteristic.writeValue === 'function') {
        await characteristic.writeValue(bytes);
    } else if (typeof characteristic.writeValueWithoutResponse === 'function') {
        await characteristic.writeValueWithoutResponse(bytes);
    }
}

/**
 * Try to retrieve a primary GATT service, returning `null` when absent.
 *
 * @param {any} server
 * @param {string} uuid
 * @returns {Promise<any | null>}
 */
async function tryGetService(server, uuid) {
    if (!server || typeof server.getPrimaryService !== 'function') return null;
    try {
        return await server.getPrimaryService(uuid);
    } catch (_) {
        return null;
    }
}

/**
 * Try to retrieve a GATT characteristic, returning `null` when absent.
 *
 * @param {any} service
 * @param {string} uuid
 * @returns {Promise<any | null>}
 */
async function tryGetCharacteristic(service, uuid) {
    if (!service || typeof service.getCharacteristic !== 'function') return null;
    try {
        return await service.getCharacteristic(uuid);
    } catch (_) {
        return null;
    }
}

/**
 * Decode a UTF-8 string from a DataView (e.g. GAP Device Name 0x2A00).
 *
 * @param {DataView | ArrayBuffer | ArrayBufferView} raw
 * @returns {string}
 */
function decodeUtf8(raw) {
    const bytes = raw instanceof DataView
        ? new Uint8Array(raw.buffer, raw.byteOffset, raw.byteLength)
        : ArrayBuffer.isView(raw)
            ? new Uint8Array(raw.buffer, raw.byteOffset, raw.byteLength)
            : new Uint8Array(raw);
    return new TextDecoder('utf-8').decode(bytes).replace(/\0+$/g, '').trim();
}

/**
 * Create a managed Web Bluetooth session for one logical sensor role
 * (e.g. `ble:controllable`, `ble:powerMeter`, `ble:heartRateMonitor`, ...).
 *
 * @param {{
 *   identifier: string,
 *   filter: object,
 *   controllable?: boolean,
 *   xf?: typeof defaultXf,
 *   bluetooth?: any,
 *   isSource?: (metric: string, identifier: string) => boolean,
 *   reconnectDelaysMs?: number[],
 *   lostAfterMs?: number,
 *   controlTimeoutMs?: number,
 *   log?: ReturnType<typeof import('./ble-log.js').createBleLog>,
 * }} config
 */
function createBleSession(config) {
    const {
        identifier,
        filter,
        controllable = false,
    } = config;
    const bus = config.xf ?? defaultXf;
    const isSource = config.isSource ?? ((metric, id) => models.sources.isSource(metric, id));
    const reconnectDelaysMs = config.reconnectDelaysMs ?? DEFAULT_RECONNECT_DELAYS_MS;
    const lostAfterMs = config.lostAfterMs ?? LOST_AFTER_MS;
    const controlTimeoutMs = config.controlTimeoutMs ?? CONTROL_TIMEOUT_MS;
    const logger = config.log ?? bleLog;
    /** @param {string} kind @param {string} text */
    const log = (kind, text) => logger.add(identifier, kind, text);

    const getBluetooth = () => {
        if (config.bluetooth !== undefined) return config.bluetooth;
        return typeof navigator !== 'undefined' ? /** @type {any} */ (navigator).bluetooth : undefined;
    };

    const abortController = new AbortController();
    const signal = { signal: abortController.signal };
    const gattQueue = createGattQueue();

    const cpsDecoder = createCyclingPowerDecoder();
    const cscDecoder = createCscDecoder();

    /** @type {string} */
    let status = Status.disconnected;
    let userDisconnected = false;
    let recovering = false;
    let settingUp = false;
    let connectionToken = 0;
    /** @type {Promise<any>} the last disconnect, still releasing the trainer */
    let goodbye = Promise.resolve();

    /** @type {any | null} */
    let device = null;
    /** @type {Array<() => void>} */
    let charUnsubs = [];
    /** @type {(() => void) | null} */
    let disconnectUnsub = null;

    // Trainer control characteristics & supported ranges
    /** @type {{ ftms: boolean, channel: ReturnType<typeof createTrainerControl>, unsubs: Array<() => void> } | null} */
    let control = null;
    let regainedAt = -Infinity;
    /** @type {{ min: number, max: number, increment: number } | null} */
    let supportedPowerRange = null;
    /** @type {{ min: number, max: number, increment: number } | null} */
    let supportedResistanceRange = null;
    /** @type {{ min: number, max: number, increment: number } | null} km/h */
    let supportedSpeedRange = null;
    /** @type {{ min: number, max: number, increment: number } | null} % */
    let supportedInclinationRange = null;
    // a treadmill (FTMS Treadmill Data): steered by belt speed and incline, not watts
    let treadmill = false;

    // Live trainer control state
    /** @type {string} */
    let mode = ControlMode.erg;
    let powerTarget = 0;
    let powerMatchOffset = 0;
    let powerMatchActive = false;
    let resistanceTarget = 0;
    let slopeTarget = 0;
    let speedTarget = 0;        // m/s, a run's step on a treadmill
    let inclineTarget = 0;      // %
    let released = false;       // the ride stopped: no resistance until there is a new target
    let stopping = false;       // what the stop itself sets is not a new target

    function emitMetric(metric, value) {
        if (!Number.isFinite(value)) return;
        bus.dispatch(`${identifier}:${metric}`, value);
        if (isSource(metric, identifier)) {
            bus.dispatch(metric, value);
        }
    }

    function emitPower(watts) {
        if (!Number.isFinite(watts)) return;
        const clean = clamp(0, 2500, Math.round(watts));
        bus.dispatch(`${identifier}:power`, clean);
        if (isSource('power', identifier)) {
            bus.dispatch('power', clean);
        }
    }

    function emitCadence(rpm) {
        if (!Number.isFinite(rpm)) return;
        const clean = clamp(0, 255, Math.round(rpm));
        bus.dispatch(`${identifier}:cadence`, clean);
        if (isSource('cadence', identifier)) {
            bus.dispatch('cadence', clean);
        }
    }

    function emitSpeed(mps) {
        if (!Number.isFinite(mps)) return;
        const clean = clamp(0, 120, mps);
        bus.dispatch(`${identifier}:speed`, clean);
        if (isSource('speed', identifier)) {
            bus.dispatch('speed', clean);
            // GPS (gps.js) stands back while a sensor gives the speed
            bus.dispatch('speed:sensor', Date.now());
        }
    }

    function emitHeartRate(bpm, rrIntervals) {
        if (Number.isFinite(bpm) && bpm > 0) {
            const clean = clamp(0, 255, Math.round(bpm));
            bus.dispatch(`${identifier}:heartRate`, clean);
            if (isSource('heartRate', identifier)) {
                bus.dispatch('heartRate', clean);
            }
        }
        if (Array.isArray(rrIntervals) && rrIntervals.length > 0 && isSource('heartRate', identifier)) {
            bus.dispatch('rrInterval', rrIntervals);
        }
    }

    function clearCharacteristicListeners() {
        while (charUnsubs.length > 0) {
            const fn = charUnsubs.pop();
            try { fn?.(); } catch (_) {}
        }
        if (control) closeControl(control);
        control = null;
        supportedPowerRange = null;
        supportedResistanceRange = null;
        cpsDecoder.reset();
        cscDecoder.reset();
    }

    /** @param {NonNullable<typeof control>} c */
    function closeControl(c) {
        c.channel.close();
        for (const off of c.unsubs) off();
    }

    /**
     * The command channel over this characteristic.
     *
     * @param {any} characteristic
     * @param {boolean} ftms FTMS answers each command, FE-C doesn't
     */
    function openControl(characteristic, ftms) {
        const channel = createTrainerControl({
            replies: ftms,
            timeoutMs: controlTimeoutMs,
            log: (kind, text) => log(kind, kind === 'control' ? `${text} (${ftms ? 'FTMS' : 'FE-C'})` : text),
            write: bytes => gattQueue.enqueue(() => {
                logger.packet(identifier, characteristic.uuid ?? '', bytes, 'out');
                // a write that never ends must not hold up the queue
                return withTimeout(writeCharacteristic(characteristic, bytes), controlTimeoutMs);
            }),
        });
        control = { ftms, channel, unsubs: [] };
        return control;
    }

    function clearDeviceListener() {
        if (disconnectUnsub) {
            try { disconnectUnsub(); } catch (_) {}
            disconnectUnsub = null;
        }
    }

    /**
     * Subscribe to notifications on a GATT characteristic inside the sequential GATT queue.
     *
     * @param {any} characteristic
     * @param {(view: DataView) => void} onValue
     * @param {Array<() => void>} [unsubs]
     */
    async function subscribeCharacteristic(characteristic, onValue, unsubs = charUnsubs) {
        if (!characteristic) return false;
        let failed = false;
        const handler = (event) => {
            const value = event?.target?.value ?? characteristic.value;
            if (!value) return;
            logger.packet(identifier, characteristic.uuid ?? '', value);
            try {
                onValue(value);
            } catch (e) {
                if (!failed) log('error', `Packet not understood: ${errorText(e)}`);
                failed = true;
            }
        };
        characteristic.addEventListener?.('characteristicvaluechanged', handler);
        unsubs.push(() => {
            characteristic.removeEventListener?.('characteristicvaluechanged', handler);
        });
        if (typeof characteristic.startNotifications === 'function') {
            await gattQueue.enqueue(() => characteristic.startNotifications());
        }
        return true;
    }

    function canControlTrainer() {
        if (!controllable || status !== Status.connected) return false;
        if (!control) return false;
        // Control defaults to ble:controllable unless explicitly reassigned
        return isSource('control', identifier) || !isSource('control', 'ant:controllable');
    }

    function effectiveErgWatts() {
        const base = Number.isFinite(powerTarget) && powerTarget > 0 ? powerTarget : 0;
        if (base <= 0) return 0;
        const offset = powerMatchActive && Number.isFinite(powerMatchOffset) ? powerMatchOffset : 0;
        return Math.max(0, Math.round(base + offset));
    }

    /**
     * @param {Uint8Array} ftmsBytes
     * @param {Uint8Array} fecBytes
     * @param {string} [what] the command in words, for the connection log
     */
    function sendTrainerCommand(ftmsBytes, fecBytes, what = 'command') {
        if (!control || !canControlTrainer()) return Promise.resolve(false);
        return control.channel.target({ bytes: control.ftms ? ftmsBytes : fecBytes, what });
    }

    /** The lowest resistance; a level road on a trainer without resistance control. */
    function releaseTrainer() {
        if (!control || !canControlTrainer()) return Promise.resolve(false);
        // a treadmill's belt is never started, stopped or slowed by the app: the runner's own keys do that
        if (treadmill) return Promise.resolve(false);
        return control.channel.target(control.ftms ? {
            bytes: encodeResistancePercent(0, supportedResistanceRange),
            what: 'Release resistance',
            fallback: { bytes: encodeIndoorBikeSimulation({ grade: 0 }), what: 'Release: level road' },
        } : { bytes: encodeFecBasicResistance(0), what: 'Release resistance' });
    }

    /** @param {boolean} real a target to ride against, not a reset to 0 */
    function onTarget(real) {
        if (stopping) return;
        if (real) released = false;
        if (!released) applyCurrentControlTarget();
    }

    function onRideStopped() {
        released = true;
        if (stopping) return;
        stopping = true;
        // stopping also puts the workout back at its first step, with that step's target
        setTimeout(() => {
            stopping = false;
            if (released) releaseTrainer();
        }, 0);
    }

    function applyCurrentControlTarget() {
        if (!canControlTrainer()) return Promise.resolve(false);
        if (treadmill) {
            // a stopped run leaves the belt to the rider: no speed is sent, the treadmill's own stop key rules
            if (released || !(speedTarget > 0)) return Promise.resolve(false);
            // one after the other: the channel keeps only the newest of two waiting targets
            return sendTrainerCommand(
                encodeTargetSpeed(speedTarget, supportedSpeedRange),
                encodeTargetSpeed(speedTarget, supportedSpeedRange),
                `Speed ${(speedTarget * 3.6).toFixed(1)} km/h`,
            ).then(() => sendTrainerCommand(
                encodeTargetInclination(inclineTarget, supportedInclinationRange),
                encodeTargetInclination(inclineTarget, supportedInclinationRange),
                `Incline ${Math.round(inclineTarget * 10) / 10} %`,
            ));
        }
        if (released) return releaseTrainer();
        if (mode === ControlMode.resistance) {
            return sendTrainerCommand(
                encodeResistancePercent(resistanceTarget, supportedResistanceRange),
                encodeFecBasicResistance(resistanceTarget),
                `Resistance ${Math.round(resistanceTarget)} %`,
            );
        }
        if (mode === ControlMode.sim) {
            return sendTrainerCommand(
                encodeIndoorBikeSimulation({ grade: slopeTarget, windSpeed: 0, crr: 0.004, cw: 0.51 }),
                encodeFecTrackResistance({ grade: slopeTarget, crr: 0.004 }),
                `Slope ${Math.round(slopeTarget * 10) / 10} %`,
            );
        }
        const watts = effectiveErgWatts();
        return sendTrainerCommand(
            encodeTargetPower(watts, supportedPowerRange),
            encodeFecTargetPower(watts),
            `ERG ${watts} W`,
        );
    }

    function resetTrainer() {
        if (!control?.ftms || !canControlTrainer() || treadmill) return Promise.resolve(false);
        log('control', 'Reset trainer (FTMS)');
        return control.channel.again([encodeRequestControl(), encodeReset(), encodeRequestControl()]);
    }

    /**
     * Discover services and bind all relevant GATT characteristics on `server`.
     *
     * @param {any} bleDevice
     * @param {any} server
     * @param {number} token
     */
    async function setupGattServices(bleDevice, server, token) {
        clearCharacteristicListeners();
        /** @type {typeof subscribeCharacteristic} */
        const subscribe = (...args) => {
            // a newer connection took over: its listeners are not ours to add to
            if (token !== connectionToken) throw new Error('Connection cancelled');
            return subscribeCharacteristic(...args);
        };

        // Resolve device display name (preferring `bleDevice.name`, falling back to GAP 0x2A00)
        let resolvedName = bleDevice?.name?.trim() || '';
        if (!resolvedName) {
            const gapService = await tryGetService(server, ServiceUUIDs.genericAccess);
            const nameChar = await tryGetCharacteristic(gapService, CharacteristicUUIDs.deviceName);
            if (nameChar && typeof nameChar.readValue === 'function') {
                try {
                    const val = await gattQueue.enqueue(() => nameChar.readValue());
                    if (val) resolvedName = decodeUtf8(val);
                } catch (_) {}
            }
        }
        if (!resolvedName) resolvedName = 'Bluetooth Sensor';

        let hasFtmsTelemetry = false;
        let hasCpsTelemetry = false;
        treadmill = false;
        /** @type {string[]} */
        const found = [];

        // 1. FTMS (0x1826)
        const ftmsService = await tryGetService(server, ServiceUUIDs.fitnessMachine);
        if (ftmsService) {
            const powerRangeChar = await tryGetCharacteristic(ftmsService, CharacteristicUUIDs.supportedPowerRange);
            if (powerRangeChar && typeof powerRangeChar.readValue === 'function') {
                try {
                    const raw = await gattQueue.enqueue(() => powerRangeChar.readValue());
                    if (raw) supportedPowerRange = decodeSupportedPowerRange(raw);
                } catch (_) {}
            }

            const resRangeChar = await tryGetCharacteristic(ftmsService, CharacteristicUUIDs.supportedResistanceLevelRange);
            if (resRangeChar && typeof resRangeChar.readValue === 'function') {
                try {
                    const raw = await gattQueue.enqueue(() => resRangeChar.readValue());
                    if (raw) supportedResistanceRange = decodeSupportedResistanceRange(raw);
                } catch (_) {}
            }

            const bikeDataChar = await tryGetCharacteristic(ftmsService, CharacteristicUUIDs.indoorBikeData);
            const treadmillChar = bikeDataChar ? null : await tryGetCharacteristic(ftmsService, CharacteristicUUIDs.treadmillData);
            found.push(treadmillChar ? 'FTMS treadmill' : 'FTMS');
            treadmill = Boolean(treadmillChar);
            if (treadmillChar) {
                hasFtmsTelemetry = true;
                for (const [uuid, decode, set] of /** @type {const} */ ([
                    [CharacteristicUUIDs.supportedSpeedRange, decodeSupportedSpeedRange, (/** @type {any} */ r) => { supportedSpeedRange = r; }],
                    [CharacteristicUUIDs.supportedInclinationRange, decodeSupportedInclinationRange, (/** @type {any} */ r) => { supportedInclinationRange = r; }],
                ])) {
                    const ch = await tryGetCharacteristic(ftmsService, uuid);
                    if (!ch || typeof ch.readValue !== 'function') continue;
                    try {
                        const raw = await gattQueue.enqueue(() => ch.readValue());
                        if (raw) set(decode(raw));
                    } catch (_) {}
                }
                await subscribe(treadmillChar, view => {
                    const parsed = decodeTreadmillData(view);
                    if (parsed.speed !== undefined) emitSpeed(parsed.speed);
                    if (parsed.inclination !== undefined) emitMetric('incline', parsed.inclination);
                    if (parsed.power !== undefined) emitPower(parsed.power);
                    if (parsed.heartRate !== undefined && parsed.heartRate > 0) emitHeartRate(parsed.heartRate);
                });
            }
            if (bikeDataChar) {
                hasFtmsTelemetry = true;
                await subscribe(bikeDataChar, view => {
                    const parsed = decodeIndoorBikeData(view);
                    if (parsed.power !== undefined) emitPower(parsed.power);
                    if (parsed.cadence !== undefined) emitCadence(parsed.cadence);
                    if (parsed.speed !== undefined) emitSpeed(parsed.speed);
                    if (parsed.heartRate !== undefined && parsed.heartRate > 0) emitHeartRate(parsed.heartRate);
                });
            }

            if (controllable) {
                const cpChar = await tryGetCharacteristic(ftmsService, CharacteristicUUIDs.fitnessMachineControlPoint);
                if (cpChar && token === connectionToken) {
                    const { channel, unsubs } = openControl(cpChar, true);
                    await subscribe(cpChar, view => {
                        const reply = decodeControlPointResponse(view);
                        if (!reply) return;
                        channel.onReply(reply);
                        const op = OP_NAMES[reply.requestOpCode] ?? `op 0x${reply.requestOpCode.toString(16)}`;
                        if (!reply.ok) {
                            log('error', `Trainer refused ${op}: ${RESULT_NAMES[reply.resultCode] ?? `result 0x${reply.resultCode.toString(16)}`}`);
                        } else if (reply.requestOpCode === FtmsOpCode.requestControl) {
                            log('reply', 'Trainer gave control');
                        }
                    }, unsubs);
                    try {
                        await channel.request(encodeRequestControl());
                        // Start or Resume sets a treadmill's belt going: the runner starts it
                        if (!treadmill) await channel.request(encodeStartOrResume());
                    } catch (e) {
                        log('error', `Request control failed: ${errorText(e)}`);
                    }
                }

                const statusChar = await tryGetCharacteristic(ftmsService, CharacteristicUUIDs.fitnessMachineStatus);
                if (statusChar) {
                    await subscribe(statusChar, view => {
                        const st = decodeFitnessMachineStatus(view);
                        if (!st?.controlLost || !control) return;
                        if (Date.now() - regainedAt < REGAIN_PAUSE_MS) {
                            log('status', 'Trainer took control back again; left until the next target');
                            control.channel.again([]);
                            return;
                        }
                        regainedAt = Date.now();
                        log('status', 'Trainer took control back (another app?); asking again');
                        control.channel.again([encodeRequestControl()], { resend: true });
                    });
                }
            }
        }

        // 2. Tacx FE-C over BLE fallback (`6e40fec1-...`)
        if (!ftmsService) {
            const fecService = await tryGetService(server, ServiceUUIDs.fec);
            if (fecService) {
                found.push('FE-C');
                const fecNotify = await tryGetCharacteristic(fecService, CharacteristicUUIDs.fecNotify);
                if (fecNotify) {
                    await subscribe(fecNotify, view => {
                        const parsed = decodeFecFrame(view);
                        if (!parsed) return;
                        if (parsed.power !== undefined) emitPower(parsed.power);
                        if (parsed.cadence !== undefined) emitCadence(parsed.cadence);
                        if (parsed.speed !== undefined) emitSpeed(parsed.speed);
                        if (parsed.heartRate !== undefined && parsed.heartRate > 0) emitHeartRate(parsed.heartRate);
                    });
                }
                if (controllable) {
                    const fecWrite = await tryGetCharacteristic(fecService, CharacteristicUUIDs.fecWrite);
                    if (fecWrite && token === connectionToken) openControl(fecWrite, false);
                }
            }
        }

        // 3. Cycling Power Service (0x1818)
        if (!hasFtmsTelemetry) {
            const cpsService = await tryGetService(server, ServiceUUIDs.cyclingPower);
            if (cpsService) {
                const cpsChar = await tryGetCharacteristic(cpsService, CharacteristicUUIDs.cyclingPowerMeasurement);
                if (cpsChar) {
                    hasCpsTelemetry = true;
                    found.push('Cycling Power');
                    await subscribe(cpsChar, view => {
                        const parsed = cpsDecoder.decode(view);
                        if (!parsed) return;
                        emitPower(parsed.power);
                        if (parsed.cadence !== undefined) emitCadence(parsed.cadence);
                        if (parsed.speed !== undefined) emitSpeed(parsed.speed);
                    });
                }
            }
        }

        // 4. Cycling Speed & Cadence Service (0x1816)
        if (!hasFtmsTelemetry && !hasCpsTelemetry) {
            const cscService = await tryGetService(server, ServiceUUIDs.cyclingSpeedCadence);
            if (cscService) {
                const cscChar = await tryGetCharacteristic(cscService, CharacteristicUUIDs.cscMeasurement);
                if (cscChar) {
                    found.push('Speed & Cadence');
                    await subscribe(cscChar, view => {
                        const parsed = cscDecoder.decode(view);
                        if (!parsed) return;
                        if (parsed.cadence !== undefined) emitCadence(parsed.cadence);
                        if (parsed.speed !== undefined) emitSpeed(parsed.speed);
                    });
                }
            }
        }

        // 4b. Running Speed and Cadence (0x1814): foot pods; Stryd gives its power over 3. above
        if (!hasFtmsTelemetry) {
            const rscService = await tryGetService(server, ServiceUUIDs.runningSpeedCadence);
            if (rscService) {
                const rscChar = await tryGetCharacteristic(rscService, CharacteristicUUIDs.rscMeasurement);
                if (rscChar) {
                    found.push('Running Speed & Cadence');
                    await subscribe(rscChar, view => {
                        const parsed = decodeRscMeasurement(view);
                        if (!parsed) return;
                        emitSpeed(parsed.speed);
                        emitCadence(parsed.cadence);
                        if (parsed.strideLength !== undefined) emitMetric('strideLength', parsed.strideLength);
                    });
                }
            }
        }

        // 5. Heart Rate Service (0x180D)
        const hrService = await tryGetService(server, ServiceUUIDs.heartRate);
        if (hrService) {
            const hrChar = await tryGetCharacteristic(hrService, CharacteristicUUIDs.heartRateMeasurement);
            if (hrChar) {
                found.push('Heart Rate');
                await subscribe(hrChar, view => {
                    const parsed = decodeHeartRateMeasurement(view);
                    if (!parsed) return;
                    emitHeartRate(parsed.heartRate, parsed.rrIntervals);
                });
            }
        }

        // 6. Moxy SmO2 Service (`6404d801-...`)
        const moxyService = await tryGetService(server, ServiceUUIDs.smo2);
        if (moxyService) {
            const moxyChar = await tryGetCharacteristic(moxyService, CharacteristicUUIDs.smo2Measurement);
            if (moxyChar) {
                found.push('Moxy');
                await subscribe(moxyChar, view => {
                    const parsed = decodeMoxyMeasurement(view);
                    if (!parsed) return;
                    if (parsed.smo2 !== undefined) emitMetric('smo2', parsed.smo2);
                    if (parsed.thb !== undefined) emitMetric('thb', parsed.thb);
                });
            }
        }

        // 7. CORE Body Temperature Service (`00002100-...`)
        const coreService = await tryGetService(server, ServiceUUIDs.coreTemp);
        if (coreService) {
            const coreChar = await tryGetCharacteristic(coreService, CharacteristicUUIDs.coreTempMeasurement);
            if (coreChar) {
                found.push('CORE');
                await subscribe(coreChar, view => {
                    const parsed = decodeCoreTemperature(view);
                    if (!parsed) return;
                    if (parsed.coreBodyTemperature !== undefined) {
                        emitMetric('coreBodyTemperature', parsed.coreBodyTemperature);
                    }
                    if (parsed.skinTemperature !== undefined) {
                        emitMetric('skinTemperature', parsed.skinTemperature);
                    }
                    if (parsed.heartRate !== undefined && !hrService) {
                        emitHeartRate(parsed.heartRate);
                    }
                });
            }
        }

        // 8. OpenBikeControl Service (`d273f680-...`)
        const obcService = await tryGetService(server, ServiceUUIDs.openBikeControl);
        if (obcService) {
            const obcChar = await tryGetCharacteristic(obcService, CharacteristicUUIDs.openBikeControlButtonState);
            if (obcChar) {
                found.push('OpenBikeControl');
                await subscribe(obcChar, view => {
                    const messages = decodeOpenBikeControlButtonState(view);
                    if (messages.length > 0) {
                        bus.dispatch('ble:openBikeControl:buttonState', messages);
                    }
                });
            }
        }

        // 9. Battery Service (0x180F / 0x2A19)
        const batteryService = await tryGetService(server, ServiceUUIDs.battery);
        if (batteryService) {
            const batteryChar = await tryGetCharacteristic(batteryService, CharacteristicUUIDs.batteryLevel);
            if (batteryChar) {
                found.push('Battery');
                if (typeof batteryChar.readValue === 'function') {
                    try {
                        const raw = await gattQueue.enqueue(() => batteryChar.readValue());
                        const level = raw ? decodeBatteryLevel(raw) : null;
                        if (level !== null) bus.dispatch(`${identifier}:batteryLevel`, level);
                    } catch (_) {}
                }
                await subscribe(batteryChar, view => {
                    const level = decodeBatteryLevel(view);
                    if (level !== null) bus.dispatch(`${identifier}:batteryLevel`, level);
                }).catch(() => {});
            }
        }

        // the services asked for after a drop look like services it doesn't have
        if (bleDevice?.gatt?.connected === false) throw new Error('Connection lost while setting up');

        logger.setName(identifier, resolvedName);
        log('services', found.length > 0 ? `Services: ${found.join(', ')}` : 'No known services found');
        return resolvedName;
    }

    /**
     * Handle unintended GATT drops by attempting silent background recovery.
     *
     * @param {any} droppedDevice
     * @param {number} tokenAtConnect
     */
    async function handleGattDisconnected(droppedDevice, tokenAtConnect) {
        // disconnected in the app, or a newer connection: both have set the state themselves
        const stale = () => tokenAtConnect !== connectionToken;
        if (stale()) return;
        clearCharacteristicListeners();
        if (recovering || settingUp) return;         // whoever is connecting finds out and goes on
        log('drop', 'Connection lost');
        recovering = true;
        const lostTimer = setTimeout(() => {
            if (recovering && !stale()) bus.dispatch(`${identifier}:lost`);
        }, lostAfterMs);
        // not when a newer connection is to the same device
        const hangUp = () => {
            if (device === droppedDevice) return;
            try { droppedDevice.gatt.disconnect?.(); } catch (_) {}
        };
        status = Status.connecting;
        bus.dispatch(`${identifier}:connecting`);

        for (let attempt = 0; attempt < reconnectDelaysMs.length; attempt++) {
            const waitMs = reconnectDelaysMs[attempt];
            if (waitMs > 0) {
                await new Promise(resolve => setTimeout(resolve, waitMs));
            }
            if (stale()) { clearTimeout(lostTimer); return; }
            log('reconnect', `Reconnecting, attempt ${attempt + 1} of ${reconnectDelaysMs.length}`);
            try {
                const server = await droppedDevice.gatt.connect();
                if (stale()) { clearTimeout(lostTimer); hangUp(); return; }
                const resolvedName = await setupGattServices(droppedDevice, server, tokenAtConnect);
                if (stale()) { clearTimeout(lostTimer); hangUp(); return; }
                clearTimeout(lostTimer);
                recovering = false;
                status = Status.connected;
                log('connect', `Reconnected to ${resolvedName}`);
                bus.dispatch(`${identifier}:name`, resolvedName);
                bus.dispatch(`${identifier}:connected`);
                if (controllable) applyCurrentControlTarget();
                return;
            } catch (e) {
                if (stale()) { clearTimeout(lostTimer); hangUp(); return; }
                log('error', `Attempt ${attempt + 1} failed: ${errorText(e)}`);
            }
        }

        clearTimeout(lostTimer);
        clearCharacteristicListeners();
        log('drop', `Gave up after ${reconnectDelaysMs.length} attempts`);
        recovering = false;
        status = Status.disconnected;
        bus.dispatch(`${identifier}:disconnected`);
    }

    /**
     * Connect to a chosen or saved `BluetoothDevice`.
     *
     * @param {any} targetDevice
     * @param {number} token
     */
    async function connectDevice(targetDevice, token) {
        await goodbye;              // its disconnect would end this connection
        if (token !== connectionToken) throw new Error('Connection cancelled');
        clearDeviceListener();
        clearCharacteristicListeners();

        device = targetDevice;
        userDisconnected = false;

        const onDisconnected = () => {
            handleGattDisconnected(targetDevice, token);
        };
        targetDevice.addEventListener?.('gattserverdisconnected', onDisconnected);
        disconnectUnsub = () => {
            targetDevice.removeEventListener?.('gattserverdisconnected', onDisconnected);
        };

        if (!targetDevice?.gatt || typeof targetDevice.gatt.connect !== 'function') {
            throw new Error('BluetoothDevice has no GATT server');
        }

        let resolvedName = '';
        settingUp = true;
        try {
            const server = await targetDevice.gatt.connect();
            if (token !== connectionToken) throw new Error('Connection cancelled');
            resolvedName = await setupGattServices(targetDevice, server, token);
            if (token !== connectionToken) throw new Error('Connection cancelled');
        } catch (e) {
            if (token === connectionToken) {
                clearDeviceListener();
                clearCharacteristicListeners();
            }
            if (token === connectionToken || device !== targetDevice) {
                try { targetDevice.gatt.disconnect?.(); } catch (_) {}
            }
            throw e;
        } finally {
            if (token === connectionToken) settingUp = false;
        }

        status = Status.connected;
        log('connect', `Connected to ${resolvedName}`);
        bus.dispatch(`${identifier}:name`, resolvedName);
        bus.dispatch(`${identifier}:connected`);
        bus.dispatch('sensor:connected', {
            identifier,
            id: targetDevice.id ?? resolvedName,
            name: resolvedName,
        });

        if (controllable) applyCurrentControlTarget();

        return true;
    }

    /**
     * Disconnect intentionally (cancel connecting or disconnect active GATT link).
     * The trainer first lets go of its resistance, for at most GOODBYE_MS.
     */
    function disconnect() {
        if (status !== Status.disconnected) log('disconnect', 'Disconnected in the app');
        const letGo = control && canControlTrainer() ? control : null;
        const letting = letGo ? releaseTrainer() : null;
        if (letGo) control = null;          // stays open until it is done
        userDisconnected = true;
        recovering = false;
        settingUp = false;
        connectionToken += 1;
        clearDeviceListener();
        clearCharacteristicListeners();

        const current = device;
        device = null;
        const hangUp = () => {
            if (current?.gatt?.connected && typeof current.gatt.disconnect === 'function') {
                try { current.gatt.disconnect(); } catch (_) {}
            }
        };
        if (letGo && letting) {
            goodbye = withTimeout(letting, GOODBYE_MS).catch(() => {}).then(() => {
                closeControl(letGo);
                hangUp();
            });
        } else {
            hangUp();
        }

        status = Status.disconnected;
        bus.dispatch(`${identifier}:disconnected`);
    }

    /**
     * Interactive chooser flow (`ui:<identifier>:switch`).
     */
    async function toggleSwitch() {
        if (status === Status.connected || status === Status.connecting) {
            disconnect();
            return false;
        }

        const bt = getBluetooth();
        if (!bt || typeof bt.requestDevice !== 'function') {
            status = Status.disconnected;
            bus.dispatch(`${identifier}:disconnected`);
            return false;
        }

        const token = ++connectionToken;
        userDisconnected = false;
        status = Status.connecting;
        bus.dispatch(`${identifier}:connecting`);

        try {
            const chosen = await bt.requestDevice(filter);
            if (userDisconnected || token !== connectionToken || !chosen) {
                status = Status.disconnected;
                bus.dispatch(`${identifier}:disconnected`);
                return false;
            }
            await connectDevice(chosen, token);
            return true;
        } catch (e) {
            log('error', /** @type {any} */ (e)?.name === 'NotFoundError' ? 'Chooser closed without a device' : `Connect failed: ${errorText(e)}`);
            if (token === connectionToken) {
                status = Status.disconnected;
                bus.dispatch(`${identifier}:disconnected`);
            }
            return false;
        }
    }

    /**
     * Silent saved-device reconnect flow (`ui:<identifier>:reconnect`).
     *
     * @param {string} savedDeviceId
     */
    async function reconnectById(savedDeviceId) {
        if (!savedDeviceId) {
            bus.dispatch('sensor:reconnect-result', { identifier, ok: false });
            return false;
        }

        if (status === Status.connected && device?.id === savedDeviceId) {
            bus.dispatch('sensor:reconnect-result', { identifier, ok: true });
            return true;
        }

        const bt = getBluetooth();
        if (!bt || typeof bt.getDevices !== 'function') {
            bus.dispatch('sensor:reconnect-result', { identifier, ok: false });
            return false;
        }

        let permittedDevices = [];
        try {
            permittedDevices = await bt.getDevices();
        } catch (_) {
            bus.dispatch('sensor:reconnect-result', { identifier, ok: false });
            return false;
        }

        const matched = Array.isArray(permittedDevices)
            ? permittedDevices.find(d => d && d.id === savedDeviceId)
            : null;

        if (!matched) {
            log('error', 'Saved device not found by the browser');
            bus.dispatch('sensor:reconnect-result', { identifier, ok: false });
            return false;
        }

        const token = ++connectionToken;
        userDisconnected = false;
        status = Status.connecting;
        bus.dispatch(`${identifier}:connecting`);

        try {
            await connectDevice(matched, token);
            bus.dispatch('sensor:reconnect-result', { identifier, ok: true });
            return true;
        } catch (e) {
            log('error', `Reconnect failed: ${errorText(e)}`);
            if (token === connectionToken) {
                status = Status.disconnected;
                bus.dispatch(`${identifier}:disconnected`);
            }
            bus.dispatch('sensor:reconnect-result', { identifier, ok: false });
            return false;
        }
    }

    // Subscriptions
    bus.sub(`ui:${identifier}:switch`, () => {
        toggleSwitch();
    }, signal);

    bus.sub(`ui:${identifier}:reconnect`, savedId => {
        reconnectById(savedId);
    }, signal);

    if (controllable) {
        bus.sub('db:mode', nextMode => {
            if (typeof nextMode === 'string') {
                mode = nextMode;
                if (mode !== ControlMode.erg) {
                    powerMatchOffset = 0;
                    powerMatchActive = false;
                }
                onTarget(true);
            }
        }, signal);

        bus.sub('db:powerTarget', nextTarget => {
            powerTarget = Number.isFinite(nextTarget) ? nextTarget : 0;
            if (mode === ControlMode.erg) onTarget(powerTarget > 0);
        }, signal);

        bus.sub('power-match:offset', payload => {
            if (!payload || typeof payload !== 'object') return;
            powerMatchOffset = Number.isFinite(payload.offset) ? payload.offset : 0;
            powerMatchActive = Boolean(payload.active);
            if (mode === ControlMode.erg) onTarget(false);
        }, signal);

        bus.sub('db:resistanceTarget', nextResistance => {
            resistanceTarget = Number.isFinite(nextResistance) ? nextResistance : 0;
            if (mode === ControlMode.resistance) onTarget(resistanceTarget !== 0);
        }, signal);

        bus.sub('db:slopeTarget', nextSlope => {
            slopeTarget = Number.isFinite(nextSlope) ? nextSlope : 0;
            if (mode === ControlMode.sim) onTarget(slopeTarget !== 0);
        }, signal);

        bus.sub('db:speedTarget', next => {
            speedTarget = Number.isFinite(next) && next > 0 ? next : 0;
            if (treadmill) onTarget(speedTarget > 0);
        }, signal);

        bus.sub('db:inclineTarget', next => {
            inclineTarget = Number.isFinite(next) ? next : 0;
            if (treadmill && speedTarget > 0) onTarget(true);
        }, signal);

        bus.sub('watch:stopped', onRideStopped, signal);
        bus.sub('watch:discarded', onRideStopped, signal);
        bus.sub('watch:started', () => {
            if (!released) return;
            stopping = false;
            onTarget(true);
        }, signal);

        bus.sub('ui:trainer:reset', () => {
            resetTrainer();
        }, signal);
    }

    function stop() {
        if (status !== Status.disconnected) {
            disconnect();
        }
        abortController.abort();
    }

    return Object.freeze({
        identifier,
        getStatus: () => status,
        getDevice: () => device,
        toggleSwitch,
        reconnectById,
        disconnect,
        applyCurrentControlTarget,
        resetTrainer,
        stop,
    });
}

export {
    writeCharacteristic,
    createBleSession,
};
