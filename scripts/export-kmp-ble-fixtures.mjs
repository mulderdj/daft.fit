#!/usr/bin/env node
// Standalone golden-fixture exporter for Slice 6a (:core:hardware).
// Does NOT modify export-kmp-fixtures.mjs or daft-protocol.json.
// Writes deterministic byte-level JSON fixtures to kmp/test-fixtures/ble-gatt.json.

import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

import {
    bleUuid,
    normalizeUuid,
    ServiceUUIDs,
    CharacteristicUUIDs,
    uuidToName,
} from '../src/ble/uuids.js';
import {
    decodeIndoorBikeData,
    decodeTreadmillData,
    decodeSupportedPowerRange,
    decodeSupportedResistanceRange,
    decodeSupportedSpeedRange,
    decodeSupportedInclinationRange,
    decodeControlPointResponse,
    decodeFitnessMachineStatus,
    encodeRequestControl,
    encodeReset,
    encodeStartOrResume,
    encodeStopOrPause,
    encodeTargetPower,
    encodeTargetResistance,
    encodeResistancePercent,
    encodeIndoorBikeSimulation,
    encodeTargetSpeed,
    encodeTargetInclination,
} from '../src/ble/protocols/ftms.js';
import {
    decodeFecFrame,
    encodeFecBasicResistance,
    encodeFecTargetPower,
    encodeFecTrackResistance,
    wrapFecFrame,
    computeFecChecksum,
} from '../src/ble/protocols/fec.js';
import {
    decodeCyclingPowerMeasurement,
    createCyclingPowerDecoder,
} from '../src/ble/protocols/cps.js';
import {
    decodeCscMeasurement,
    createCscDecoder,
} from '../src/ble/protocols/csc.js';
import { decodeRscMeasurement } from '../src/ble/protocols/rsc.js';
import { decodeHeartRateMeasurement } from '../src/ble/protocols/heart-rate.js';
import { decodeBatteryLevel } from '../src/ble/protocols/battery.js';
import { decodeMoxyMeasurement } from '../src/ble/protocols/moxy.js';
import {
    decodeCoreTemperature,
    decodeHealthThermometer,
    decodeIeee11073Float,
} from '../src/ble/protocols/core-temp.js';
import { decodeOpenBikeControlButtonState } from '../src/ble/obc/controls.js';
import { pcm16ToWav } from '../src/voice-coach/gemini-speech.js';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const repoRoot = path.resolve(__dirname, '..');
const outPath = path.join(repoRoot, 'kmp', 'test-fixtures', 'ble-gatt.json');

const toHex = (bytes) => Buffer.from(bytes).toString('hex');
const dv = (hex) => {
    const buf = Buffer.from(hex, 'hex');
    return new DataView(buf.buffer, buf.byteOffset, buf.byteLength);
};
const buildBytes = (size, fn) => {
    const buf = new ArrayBuffer(size);
    const v = new DataView(buf);
    fn(v);
    return toHex(new Uint8Array(buf));
};
const clean = (obj) => JSON.parse(JSON.stringify(obj));

// ---------------- 1. UUIDs ----------------
const uuids = {
    bleUuidNum: bleUuid(0x1826),
    bleUuidStrHex: bleUuid('0x2AD2'),
    bleUuidFull: bleUuid('6E40FEC1-B5A3-F393-E0A9-E50E24DCCA9E'),
    normalizeShort: normalizeUuid('2a37'),
    services: clean(ServiceUUIDs),
    characteristics: clean(CharacteristicUUIDs),
    names: {
        ftms: uuidToName(0x1826),
        indoorBikeData: uuidToName(CharacteristicUUIDs.indoorBikeData),
        fec: uuidToName(ServiceUUIDs.fec),
        unknown: uuidToName('12345678-0000-1000-8000-00805f9b34fb'),
    },
};

// ---------------- 2. FTMS ----------------
// Full Indoor Bike Data: bits 1,2,3,4,5,6,7,8,9,10,11,12 set, bit 0 = 0 (speed present)
const ftmsBikeFullHex = buildBytes(31, (v) => {
    v.setUint16(0, 0x1ffe, true);
    let o = 2;
    v.setUint16(o, 3245, true); o += 2;         // 32.45 km/h
    v.setUint16(o, 3000, true); o += 2;         // 30.00 km/h avg
    v.setUint16(o, 181, true); o += 2;          // 90.5 rpm
    v.setUint16(o, 176, true); o += 2;          // 88.0 rpm avg
    v.setUint8(o, 0x34); v.setUint8(o + 1, 0x12); v.setUint8(o + 2, 0x01); o += 3; // 0x011234 = 70196 m
    v.setInt16(o, 45, true); o += 2;            // resistance 45
    v.setInt16(o, 255, true); o += 2;           // power 255 W
    v.setInt16(o, 240, true); o += 2;           // avg power 240 W
    v.setUint16(o, 420, true); v.setUint16(o + 2, 750, true); v.setUint8(o + 4, 12); o += 5;
    v.setUint8(o, 152); o += 1;                 // HR 152
    v.setUint8(o, 85); o += 1;                  // 8.5 MET
    v.setUint16(o, 1800, true); o += 2;         // elapsed 1800 s
    v.setUint16(o, 600, true); o += 2;          // remaining 600 s
});

// MoreData=1 (no speed), cadence + power + energy sentinels (0xFFFF, 0xFFFF, 0xFF)
const ftmsBikeMoreDataHex = buildBytes(11, (v) => {
    v.setUint16(0, 0x0145, true); // bits 0, 2, 6, 8
    v.setUint16(2, 160, true);    // 80.0 rpm
    v.setInt16(4, 195, true);     // 195 W
    v.setUint16(6, 0xffff, true);
    v.setUint16(8, 0xffff, true);
    v.setUint8(10, 0xff);
});

// Truncated packet (bit 2 & bit 6 set, only 1 byte after speed)
const ftmsBikeTruncHex = buildBytes(5, (v) => {
    v.setUint16(0, 0x0044, true); // bit 0 = 0 (speed), bit 2 (cad), bit 6 (power)
    v.setUint16(2, 2500, true);   // 25.00 km/h
    v.setUint8(4, 0xaa);          // incomplete cadence
});

// Treadmill Data full (bits 1,2,3,4,5,6,7,8,9,10,11,12 set, bit 0 = 0)
const ftmsTreadmillFullHex = buildBytes(34, (v) => {
    v.setUint16(0, 0x1ffe, true);
    let o = 2;
    v.setUint16(o, 1250, true); o += 2; // 12.50 km/h
    v.setUint16(o, 1200, true); o += 2; // 12.00 km/h avg
    v.setUint16(o, 5000, true); v.setUint8(o + 2, 0); o += 3; // 5000 m
    v.setInt16(o, 35, true); v.setInt16(o + 2, 20, true); o += 4; // 3.5%, 2.0 deg
    v.setUint16(o, 1250, true); v.setUint16(o + 2, 200, true); o += 4; // +125.0m, -20.0m
    v.setUint8(o, 2); o += 1;           // inst pace
    v.setUint8(o, 2); o += 1;           // avg pace
    v.setUint16(o, 310, true); v.setUint16(o + 2, 600, true); v.setUint8(o + 4, 10); o += 5;
    v.setUint8(o, 162); o += 1;         // HR 162
    v.setUint8(o, 110); o += 1;         // MET
    v.setUint16(o, 1440, true); o += 2; // elapsed
    v.setUint16(o, 360, true); o += 2;  // remaining
    v.setInt16(o, 42, true); v.setInt16(o + 2, 310, true); o += 4; // force 42 N, power 310 W
});

// Treadmill with MoreData=1 and 0x7FFF sentinels for inclination/ramp/power
const ftmsTreadmillSentinelHex = buildBytes(10, (v) => {
    v.setUint16(0, 0x1009, true); // bits 0, 3, 12
    v.setInt16(2, 0x7fff, true);
    v.setInt16(4, 0x7fff, true);
    v.setInt16(6, 15, true);
    v.setInt16(8, 0x7fff, true);
});

const powerRangeHex = buildBytes(6, (v) => { v.setInt16(0, 0, true); v.setInt16(2, 1800, true); v.setUint16(4, 1, true); });
const resRangeHex = buildBytes(6, (v) => { v.setInt16(0, -100, true); v.setInt16(2, 300, true); v.setUint16(4, 5, true); });
const speedRangeHex = buildBytes(6, (v) => { v.setUint16(0, 100, true); v.setUint16(2, 2200, true); v.setUint16(4, 10, true); });
const incRangeHex = buildBytes(6, (v) => { v.setInt16(0, -30, true); v.setInt16(2, 150, true); v.setUint16(4, 5, true); });

const ftms = {
    indoorBikeDecodes: [
        { name: 'full', hex: ftmsBikeFullHex, expected: clean(decodeIndoorBikeData(dv(ftmsBikeFullHex))) },
        { name: 'moreDataWithEnergySentinels', hex: ftmsBikeMoreDataHex, expected: clean(decodeIndoorBikeData(dv(ftmsBikeMoreDataHex))) },
        { name: 'truncated', hex: ftmsBikeTruncHex, expected: clean(decodeIndoorBikeData(dv(ftmsBikeTruncHex))) },
        { name: 'tooShort', hex: '00', expected: clean(decodeIndoorBikeData(dv('00'))) },
    ],
    treadmillDecodes: [
        { name: 'full', hex: ftmsTreadmillFullHex, expected: clean(decodeTreadmillData(dv(ftmsTreadmillFullHex))) },
        { name: 'sentinels', hex: ftmsTreadmillSentinelHex, expected: clean(decodeTreadmillData(dv(ftmsTreadmillSentinelHex))) },
    ],
    ranges: {
        power: { hex: powerRangeHex, expected: clean(decodeSupportedPowerRange(dv(powerRangeHex))) },
        resistance: { hex: resRangeHex, expected: clean(decodeSupportedResistanceRange(dv(resRangeHex))) },
        speed: { hex: speedRangeHex, expected: clean(decodeSupportedSpeedRange(dv(speedRangeHex))) },
        inclination: { hex: incRangeHex, expected: clean(decodeSupportedInclinationRange(dv(incRangeHex))) },
    },
    controlResponses: [
        { name: 'success', hex: '800001', expected: clean(decodeControlPointResponse(dv('800001'))) },
        { name: 'opCodeNotSupported', hex: '800402', expected: clean(decodeControlPointResponse(dv('800402'))) },
        { name: 'controlNotPermitted', hex: '800505', expected: clean(decodeControlPointResponse(dv('800505'))) },
        { name: 'invalid', hex: '050001', expected: clean(decodeControlPointResponse(dv('050001'))) },
    ],
    statuses: [
        { name: 'targetPowerChanged', hex: '08fa00', expected: clean(decodeFitnessMachineStatus(dv('08fa00'))) },
        { name: 'targetResistanceU8', hex: '0732', expected: clean(decodeFitnessMachineStatus(dv('0732'))) },
        { name: 'targetResistanceS16', hex: '079cff', expected: clean(decodeFitnessMachineStatus(dv('079cff'))) },
        { name: 'spinDownStatus', hex: '1401', expected: clean(decodeFitnessMachineStatus(dv('1401'))) },
        { name: 'controlPermissionLost', hex: 'ff', expected: clean(decodeFitnessMachineStatus(dv('ff'))) },
    ],
    encodes: {
        requestControl: toHex(encodeRequestControl()),
        reset: toHex(encodeReset()),
        startOrResume: toHex(encodeStartOrResume()),
        stop: toHex(encodeStopOrPause('stop')),
        pause: toHex(encodeStopOrPause('pause')),
        targetPower250: toHex(encodeTargetPower(250)),
        targetPowerClampedHigh: toHex(encodeTargetPower(2500, { min: 50, max: 1200 })),
        targetPowerNegativeClamped: toHex(encodeTargetPower(-10)),
        targetResistanceU8: toHex(encodeTargetResistance(12.5)),
        targetResistanceSigned16: toHex(encodeTargetResistance(-5.5, { signed16: true })),
        resistancePercent50Default: toHex(encodeResistancePercent(50)),
        resistancePercent75Ranged: toHex(encodeResistancePercent(75, { min: -10, max: 30 })),
        indoorBikeSimDefault: toHex(encodeIndoorBikeSimulation({ grade: 5.25 })),
        indoorBikeSimFull: toHex(encodeIndoorBikeSimulation({ windSpeed: -2.5, grade: -4.1, crr: 0.0033, cw: 0.48 })),
        targetSpeed350: toHex(encodeTargetSpeed(3.5, { min: 1, max: 20 })),
        targetInclinationNeg2: toHex(encodeTargetInclination(-2.0, { min: -3, max: 15 })),
    },
};

// ---------------- 3. Tacx FE-C ----------------
const fecPage16Frame = wrapFecFrame([0x10, 0x19, 120, 45, 0xe8, 0x03, 148, 0x00], { msgId: 0x4e, channel: 0x05 }); // 1.000 m/s? wait 0x03e8=1000=1.0 m/s -> use 8500
const fecPage16Fast = wrapFecFrame([0x10, 0x19, 120, 45, 0x34, 0x21, 148, 0x00], { msgId: 0x4e, channel: 0x05 }); // 8.5 m/s
const fecPage16Sentinels = wrapFecFrame([0x10, 0x19, 4, 0, 0xff, 0xff, 0xff, 0x00], { msgId: 0x4e, channel: 0x05 });
const fecPage25Frame = wrapFecFrame([0x19, 42, 92, 0x20, 0x4e, 0x2a, 0x31, 0x00], { msgId: 0x4e, channel: 0x05 }); // power = 0x12a = 298 W
const fecPage25Sentinels = wrapFecFrame([0x19, 43, 0xff, 0x00, 0x00, 0xff, 0x0f, 0x00], { msgId: 0x4e, channel: 0x05 });
const fecPage25Raw8 = new Uint8Array([0x19, 7, 85, 0x10, 0x00, 0xfa, 0x00, 0x00]); // 250 W
const fecBadChecksum = fecPage25Frame.slice();
fecBadChecksum[12] ^= 0xff;

const fec = {
    decodes: [
        { name: 'page16Framed', hex: toHex(fecPage16Fast), expected: clean(decodeFecFrame(fecPage16Fast)) },
        { name: 'page16Sentinels', hex: toHex(fecPage16Sentinels), expected: clean(decodeFecFrame(fecPage16Sentinels)) },
        { name: 'page25Framed', hex: toHex(fecPage25Frame), expected: clean(decodeFecFrame(fecPage25Frame)) },
        { name: 'page25Sentinels', hex: toHex(fecPage25Sentinels), expected: clean(decodeFecFrame(fecPage25Sentinels)) },
        { name: 'page25Raw8', hex: toHex(fecPage25Raw8), expected: clean(decodeFecFrame(fecPage25Raw8)) },
        { name: 'badChecksum', hex: toHex(fecBadChecksum), expected: clean(decodeFecFrame(fecBadChecksum)) },
        { name: 'badLength', hex: 'a40501', expected: clean(decodeFecFrame(dv('a40501'))) },
    ],
    encodes: {
        basicResistance50: toHex(encodeFecBasicResistance(50)),
        basicResistanceClamped: toHex(encodeFecBasicResistance(120)),
        targetPower250: toHex(encodeFecTargetPower(250)),
        targetPower250Quarter: toHex(encodeFecTargetPower(250.25)),
        trackResistanceGrade6: toHex(encodeFecTrackResistance({ grade: 6.5, crr: 0.004 })),
        trackResistanceNeg4: toHex(encodeFecTrackResistance({ grade: -4.25 })),
    },
    checksumSample: {
        hex: toHex(fecPage16Frame.subarray(0, 12)),
        checksum: computeFecChecksum(fecPage16Frame, 12),
    },
};

// ---------------- 4. CPS (0x1818) ----------------
const cpsFullHex = buildBytes(17, (v) => {
    v.setUint16(0, 0x0035, true); // bits 0 (balance), 2 (torque), 4 (wheel), 5 (crank)
    v.setInt16(2, 265, true);
    v.setUint8(4, 102);           // 51.0% balance
    v.setUint16(5, 896, true);    // 28.0 Nm
    v.setUint32(7, 1000, true);
    v.setUint16(11, 2048, true);
    v.setUint16(13, 500, true);
    v.setUint16(15, 1024, true);
});
const cpsTruncHex = buildBytes(6, (v) => {
    v.setUint16(0, 0x0031, true); // balance + wheel + crank, truncated after balance
    v.setInt16(2, 200, true);
    v.setUint8(4, 100);
    v.setUint8(5, 0x01);
});

const cpsPacket = (power, wheelRevs, wheelTime, crankRevs, crankTime) => buildBytes(14, (v) => {
    v.setUint16(0, 0x0030, true);
    v.setInt16(2, power, true);
    v.setUint32(4, wheelRevs >>> 0, true);
    v.setUint16(8, wheelTime & 0xffff, true);
    v.setUint16(10, crankRevs & 0xffff, true);
    v.setUint16(12, crankTime & 0xffff, true);
});
const cpsDec = createCyclingPowerDecoder({ staleMs: 3000 });
const cpsSeqInputs = [
    { nowMs: 1000, hex: cpsPacket(200, 0xfffffffc, 65000, 0xfffe, 65000) },
    { nowMs: 2000, hex: cpsPacket(210, 0xfffffffe, 66024 - 65536, 0x0000, 66365 - 65536) },
    { nowMs: 3000, hex: cpsPacket(220, 0x00000001, 67560 - 65536, 0x0002, 67730 - 65536) },
    { nowMs: 4500, hex: cpsPacket(0, 0x00000001, 67560 - 65536, 0x0002, 67730 - 65536) }, // repeat < 3000ms
    { nowMs: 6500, hex: cpsPacket(0, 0x00000001, 67560 - 65536, 0x0002, 67730 - 65536) }, // stale >= 3000ms
];
const cpsSequence = cpsSeqInputs.map((step) => ({
    ...step,
    expected: clean(cpsDec.decode(dv(step.hex), step.nowMs)),
}));

const cps = {
    rawDecodes: [
        { name: 'full', hex: cpsFullHex, expected: clean(decodeCyclingPowerMeasurement(dv(cpsFullHex))) },
        { name: 'truncated', hex: cpsTruncHex, expected: clean(decodeCyclingPowerMeasurement(dv(cpsTruncHex))) },
        { name: 'tooShort', hex: '0102', expected: clean(decodeCyclingPowerMeasurement(dv('0102'))) },
    ],
    sequence: cpsSequence,
};

// ---------------- 5. CSC (0x1816) ----------------
const cscPacket = (wheelRevs, wheelTime, crankRevs, crankTime) => buildBytes(11, (v) => {
    v.setUint8(0, 0x03);
    v.setUint32(1, wheelRevs >>> 0, true);
    v.setUint16(5, wheelTime & 0xffff, true);
    v.setUint16(7, crankRevs & 0xffff, true);
    v.setUint16(9, crankTime & 0xffff, true);
});
const cscDec = createCscDecoder({ staleMs: 3000 });
const cscSeqInputs = [
    { nowMs: 1000, hex: cscPacket(0xfffffffe, 65000, 0xffff, 65000) },
    { nowMs: 2000, hex: cscPacket(0x00000002, 488, 0x0001, 488) },
    { nowMs: 3500, hex: cscPacket(0x00000002, 488, 0x0001, 488) },
    { nowMs: 5500, hex: cscPacket(0x00000002, 488, 0x0001, 488) },
];
const cscSequence = cscSeqInputs.map((step) => ({
    ...step,
    expected: clean(cscDec.decode(dv(step.hex), step.nowMs)),
}));
const csc = {
    rawDecodes: [
        { name: 'wheelAndCrank', hex: cscSeqInputs[0].hex, expected: clean(decodeCscMeasurement(dv(cscSeqInputs[0].hex))) },
        { name: 'truncatedWheel', hex: '03010203', expected: clean(decodeCscMeasurement(dv('03010203'))) },
    ],
    sequence: cscSequence,
};

// ---------------- 6. RSC (0x1814) ----------------
const rscFullHex = buildBytes(10, (v) => {
    v.setUint8(0, 0x07);            // stride + distance + running
    v.setUint16(1, 896, true);      // 3.5 m/s
    v.setUint8(3, 178);             // 178 spm
    v.setUint16(4, 118, true);      // 1.18 m stride
    v.setUint32(6, 52345, true);    // 5234.5 m
});
const rscWalkHex = buildBytes(4, (v) => {
    v.setUint8(0, 0x00);
    v.setUint16(1, 384, true);      // 1.5 m/s
    v.setUint8(3, 110);
});
const rscTruncHex = buildBytes(6, (v) => {
    v.setUint8(0, 0x07);
    v.setUint16(1, 768, true);
    v.setUint8(3, 170);
    v.setUint16(4, 110, true);
});
const rsc = {
    decodes: [
        { name: 'runningFull', hex: rscFullHex, expected: clean(decodeRscMeasurement(dv(rscFullHex))) },
        { name: 'walkingBasic', hex: rscWalkHex, expected: clean(decodeRscMeasurement(dv(rscWalkHex))) },
        { name: 'truncatedDistance', hex: rscTruncHex, expected: clean(decodeRscMeasurement(dv(rscTruncHex))) },
        { name: 'tooShort', hex: '000102', expected: clean(decodeRscMeasurement(dv('000102'))) },
    ],
};

// ---------------- 7. Heart Rate (0x180D) ----------------
const hr8Hex = buildBytes(8, (v) => {
    v.setUint8(0, 0x1e);            // contact supported+detected (0x06) + energy (0x08) + RR (0x10)
    v.setUint8(1, 156);
    v.setUint16(2, 450, true);      // 450 kJ
    v.setUint16(4, 780, true);      // 0.762 s
    v.setUint16(6, 805, true);      // 0.786 s
});
const hr16Hex = buildBytes(7, (v) => {
    v.setUint8(0, 0x11);            // 16-bit HR + RR
    v.setUint16(1, 260, true);      // > 255 bpm
    v.setUint16(3, 0xffff, true);   // filtered out
    v.setUint16(5, 512, true);      // 0.5 s
});
const heartRate = {
    decodes: [
        { name: 'hr8BitWithContactEnergyRr', hex: hr8Hex, expected: clean(decodeHeartRateMeasurement(dv(hr8Hex))) },
        { name: 'hr16BitWithRrFilter', hex: hr16Hex, expected: clean(decodeHeartRateMeasurement(dv(hr16Hex))) },
        { name: 'tooShort', hex: '00', expected: clean(decodeHeartRateMeasurement(dv('00'))) },
    ],
};

// ---------------- 8. Battery (0x180F) ----------------
const battery = {
    decodes: [
        { name: 'zero', hex: '00', expected: decodeBatteryLevel(dv('00')) },
        { name: 'normal', hex: '49', expected: decodeBatteryLevel(dv('49')) },
        { name: 'full', hex: '64', expected: decodeBatteryLevel(dv('64')) },
        { name: 'clamped', hex: 'ff', expected: decodeBatteryLevel(dv('ff')) },
        { name: 'empty', hex: '', expected: decodeBatteryLevel(new DataView(new ArrayBuffer(0))) },
    ],
};

// ---------------- 9. Moxy SmO2 ----------------
const moxy7Hex = buildBytes(7, (v) => {
    v.setUint8(0, 0x01);
    v.setUint16(1, 6725, true);     // 67.25 %
    v.setUint16(3, 6680, true);     // 66.80 %
    v.setUint16(5, 1245, true);     // 12.45 g/dL
});
const moxy4Hex = buildBytes(4, (v) => {
    v.setUint16(0, 5850, true);     // 58.50 %
    v.setUint16(2, 1190, true);     // 11.90 g/dL
});
const moxyInvalidHex = buildBytes(7, (v) => {
    v.setUint8(0, 0x01);
    v.setUint16(1, 0x03ff, true);   // invalid sentinel
    v.setUint16(3, 0xffff, true);   // invalid sentinel
    v.setUint16(5, 0x0fff, true);   // invalid sentinel
});
const moxy = {
    decodes: [
        { name: 'standard7Byte', hex: moxy7Hex, expected: clean(decodeMoxyMeasurement(dv(moxy7Hex))) },
        { name: 'compact4Byte', hex: moxy4Hex, expected: clean(decodeMoxyMeasurement(dv(moxy4Hex))) },
        { name: 'sentinels', hex: moxyInvalidHex, expected: clean(decodeMoxyMeasurement(dv(moxyInvalidHex))) },
        { name: 'tooShort', hex: '010203', expected: clean(decodeMoxyMeasurement(dv('010203'))) },
    ],
};

// ---------------- 10. CORE Body Temp ----------------
const coreCelsiusHex = buildBytes(9, (v) => {
    v.setUint8(0, 0x17);            // skin (0x01) + reserved (0x02) + quality (0x04) + HR (0x10)
    v.setInt16(1, 3812, true);      // 38.12 C
    v.setInt16(3, 3540, true);      // 35.40 C
    v.setInt16(5, 0, true);         // reserved
    v.setUint8(7, 0x05);            // quality 5
    v.setUint8(8, 165);             // HR 165
});
const coreFahrenheitHex = buildBytes(5, (v) => {
    v.setUint8(0, 0x09);            // skin (0x01) + Fahrenheit (0x08)
    v.setInt16(1, 10040, true);     // 100.40 F -> 38.00 C
    v.setInt16(3, 9500, true);      // 95.00 F -> 35.00 C
});
const coreSentinelHex = buildBytes(3, (v) => {
    v.setUint8(0, 0x00);
    v.setInt16(1, 0x7fff, true);
});
// IEEE-11073 FLOAT: 3750 * 10^-2 = 37.50
const ieeeValidHex = buildBytes(5, (v) => {
    v.setUint8(0, 0x00); // Celsius
    v.setUint8(1, 0xa6); v.setUint8(2, 0x0e); v.setUint8(3, 0x00); // 3750
    v.setInt8(4, -2);
});
const ieeeFahrHex = buildBytes(5, (v) => {
    v.setUint8(0, 0x01); // Fahrenheit
    v.setUint8(1, 0x60); v.setUint8(2, 0x26); v.setUint8(3, 0x00); // 9824 -> 98.24 F
    v.setInt8(4, -2);
});
const ieeeNanHex = buildBytes(5, (v) => {
    v.setUint8(0, 0x00);
    v.setUint8(1, 0xff); v.setUint8(2, 0xff); v.setUint8(3, 0x7f); // NaN sentinel
    v.setInt8(4, 0);
});
const coreTemp = {
    decodes: [
        { name: 'celsiusFull', hex: coreCelsiusHex, expected: clean(decodeCoreTemperature(dv(coreCelsiusHex))) },
        { name: 'fahrenheit', hex: coreFahrenheitHex, expected: clean(decodeCoreTemperature(dv(coreFahrenheitHex))) },
        { name: 'sentinel', hex: coreSentinelHex, expected: clean(decodeCoreTemperature(dv(coreSentinelHex))) },
        { name: 'tooShort', hex: '0001', expected: clean(decodeCoreTemperature(dv('0001'))) },
    ],
    healthThermometer: [
        { name: 'celsius', hex: ieeeValidHex, expected: clean(decodeHealthThermometer(dv(ieeeValidHex))) },
        { name: 'fahrenheit', hex: ieeeFahrHex, expected: clean(decodeHealthThermometer(dv(ieeeFahrHex))) },
        { name: 'nan', hex: ieeeNanHex, expected: clean(decodeHealthThermometer(dv(ieeeNanHex))) },
    ],
    ieeeSample: decodeIeee11073Float(dv(ieeeValidHex), 1),
};

// ---------------- 11. OpenBikeControl ----------------
const openBikeControl = {
    decodes: [
        {
            name: 'multiButtons',
            hex: '013001310035013802',
            expected: clean(decodeOpenBikeControlButtonState(dv('013001310035013802'))),
        },
        {
            name: 'analogGearSet',
            hex: '010300030103080403',
            expected: clean(decodeOpenBikeControlButtonState(dv('010300030103080403'))),
        },
        {
            name: 'wrongMsgType',
            hex: '023001',
            expected: clean(decodeOpenBikeControlButtonState(dv('023001'))),
        },
        {
            name: 'tooShort',
            hex: '0130',
            expected: clean(decodeOpenBikeControlButtonState(dv('0130'))),
        },
    ],
};

// ---------------- 12. Gemini PCM16 -> WAV ----------------
const pcm = new Uint8Array([0x00, 0x00, 0xff, 0x7f, 0x00, 0x80, 0x34, 0x12, 0xcc, 0xed, 0x01, 0x00]);
const geminiWav = {
    sampleRate: 24000,
    pcmHex: toHex(pcm),
    wavHex: toHex(pcm16ToWav(pcm, 24000)),
};

const fixture = {
    uuids,
    ftms,
    fec,
    cps,
    csc,
    rsc,
    heartRate,
    battery,
    moxy,
    coreTemp,
    openBikeControl,
    geminiWav,
};

fs.mkdirSync(path.dirname(outPath), { recursive: true });
fs.writeFileSync(outPath, JSON.stringify(fixture, null, 2) + '\n');
console.log(`Wrote ${outPath} (${fs.statSync(outPath).size} bytes)`);
