// @ts-check
//
// Names shared by the sensor layer and the app:
//   Status       where a sensor connection is
//   Device       a sensor role, as the app's events and sources name it
//                (`ble:controllable:power`, sources.power = 'ble:powerMeter', …)
//   ControlMode  how the trainer is steered: target watts (erg), a gradient
//                (sim) or a resistance level
//

/** @param {Record<string, string>} pairs */
const names = pairs => Object.freeze({...pairs});

const Status = names({
    disconnected: 'disconnected',
    connecting: 'connecting',
    connected: 'connected',
    disconnecting: 'disconnecting',
});

// Bluetooth roles carry a 'ble:' prefix, ANT+ ones 'ant:'
const Device = names({
    ...Object.fromEntries(['controllable', 'powerMeter', 'speedCadenceSensor', 'heartRateMonitor', 'smo2', 'coreTemp', 'openBikeControl', 'footPod']
        .map(role => [role, `ble:${role}`])),
    antHrm: 'ant:hrm',
    antControllable: 'ant:controllable',
});

const ControlMode = names({erg: 'erg', sim: 'sim', resistance: 'resistance'});

export { Status, Device, ControlMode };
