//
// Replays a packet recording (saved from the sensor panel's "Record packets",
// format 'soigneur-ble-recording') through the decoders, as the session would.
// Returns the decoded values per sensor and characteristic, in order.
//
import { CharacteristicUUIDs } from '../../src/ble/uuids.js';
import { fromHex, RECORDING_FORMAT } from '../../src/ble/ble-log.js';
import { decodeIndoorBikeData } from '../../src/ble/protocols/ftms.js';
import { createCyclingPowerDecoder } from '../../src/ble/protocols/cps.js';
import { createCscDecoder } from '../../src/ble/protocols/csc.js';
import { decodeHeartRateMeasurement } from '../../src/ble/protocols/heart-rate.js';
import { decodeFecFrame } from '../../src/ble/protocols/fec.js';
import { decodeBatteryLevel } from '../../src/ble/protocols/battery.js';

function replayRecording(recording) {
    if (recording?.format !== RECORDING_FORMAT) throw new Error('not a Soigneur Bluetooth recording');
    const decoders = {};
    const out = [];
    for (const p of recording.packets) {
        const key = `${p.id}|${p.char}`;
        if (!decoders[key]) {
            const cps = createCyclingPowerDecoder();
            const csc = createCscDecoder();
            decoders[key] = {
                [CharacteristicUUIDs.indoorBikeData]: v => decodeIndoorBikeData(v),
                [CharacteristicUUIDs.cyclingPowerMeasurement]: (v, t) => cps.decode(v, t),
                [CharacteristicUUIDs.cscMeasurement]: (v, t) => csc.decode(v, t),
                [CharacteristicUUIDs.heartRateMeasurement]: v => decodeHeartRateMeasurement(v),
                [CharacteristicUUIDs.fecNotify]: v => decodeFecFrame(v),
                [CharacteristicUUIDs.batteryLevel]: v => decodeBatteryLevel(v),
            }[p.char] ?? null;
        }
        const decode = decoders[key];
        out.push({ ...p, value: decode ? decode(fromHex(p.hex), p.t) : undefined });
    }
    return out;
}

export { replayRecording };
