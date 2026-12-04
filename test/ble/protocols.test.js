//
// Parser tests for the Bluetooth services, with byte layouts taken from the
// Bluetooth SIG specifications (FTMS 1.0, CPS 1.1, CSCS 1.0, HRS 1.0) and the
// ANT+ FE-C profile.
//
import {
    decodeIndoorBikeData,
    decodeControlPointResponse,
    decodeFitnessMachineStatus,
    decodeSupportedPowerRange,
    decodeSupportedResistanceRange,
    encodeTargetResistance,
    encodeResistancePercent,
    encodeTargetPower,
    encodeIndoorBikeSimulation,
    encodeStopOrPause,
    FtmsStatusCode,
} from '../../src/ble/protocols/ftms.js';
import { decodeCyclingPowerMeasurement, createCyclingPowerDecoder } from '../../src/ble/protocols/cps.js';
import { decodeCscMeasurement, createCscDecoder } from '../../src/ble/protocols/csc.js';
import { decodeHeartRateMeasurement } from '../../src/ble/protocols/heart-rate.js';
import {
    decodeFecFrame,
    wrapFecFrame,
    computeFecChecksum,
    encodeFecBasicResistance,
    encodeFecTargetPower,
    encodeFecTrackResistance,
} from '../../src/ble/protocols/fec.js';

/** little-endian byte builder */
function bytes(...parts) {
    const out = [];
    for (const [type, value] of parts) {
        if (type === 'u8') out.push(value & 0xff);
        else if (type === 'u16' || type === 's16') out.push(value & 0xff, (value >> 8) & 0xff);
        else if (type === 'u24') out.push(value & 0xff, (value >> 8) & 0xff, (value >> 16) & 0xff);
        else if (type === 'u32') out.push(value & 0xff, (value >>> 8) & 0xff, (value >>> 16) & 0xff, (value >>> 24) & 0xff);
    }
    return new Uint8Array(out);
}
const u8 = v => ['u8', v], u16 = v => ['u16', v], s16 = v => ['s16', v], u24 = v => ['u24', v], u32 = v => ['u32', v];

describe('FTMS Indoor Bike Data (0x2AD2)', () => {
    test('every field in spec order', () => {
        const flags = 0b1_1111_1111_1110; // bits 1..12, bit 0 clear: speed present
        const out = decodeIndoorBikeData(bytes(
            u16(flags),
            u16(3612),     // speed 36.12 km/h
            u16(3000),     // average speed 30.00 km/h
            u16(181),      // cadence 90.5 rpm
            u16(170),      // average cadence 85 rpm
            u24(70000),    // total distance 70 km
            s16(-5),       // resistance level
            s16(-12),      // power (signed: back-pedalling)
            s16(210),      // average power
            u16(500), u16(0xffff), u8(0xff), // energy: total 500 kcal, per hour and per minute not available
            u8(151),       // heart rate
            u8(45),        // METs 4.5
            u16(3725),     // elapsed time
            u16(600),      // remaining time
        ));
        expect(out.speedKmh).toBeCloseTo(36.12, 5);
        expect(out.speed).toBeCloseTo(36.12 / 3.6, 5);
        expect(out.averageSpeedKmh).toBeCloseTo(30, 5);
        expect(out.cadence).toBe(90.5);
        expect(out.averageCadence).toBe(85);
        expect(out.totalDistance).toBe(70000);
        expect(out.resistanceLevel).toBe(-5);
        expect(out.power).toBe(-12);
        expect(out.averagePower).toBe(210);
        expect(out.totalEnergy).toBe(500);
        expect(out.energyPerHour).toBeUndefined();
        expect(out.energyPerMinute).toBeUndefined();
        expect(out.heartRate).toBe(151);
        expect(out.metabolicEquivalent).toBeCloseTo(4.5, 5);
        expect(out.elapsedTime).toBe(3725);
        expect(out.remainingTime).toBe(600);
    });

    test('More Data set: no speed, the next field starts at byte 2', () => {
        const out = decodeIndoorBikeData(bytes(u16(0b0100_0101), u16(160), s16(230)));
        expect(out.speed).toBeUndefined();
        expect(out.cadence).toBe(80);
        expect(out.power).toBe(230);
    });

    test('a packet cut short keeps the fields that fit', () => {
        const out = decodeIndoorBikeData(bytes(u16(0b0100_0100), u16(160), u8(1)));
        expect(out.speed).toBeCloseTo(160 * 0.01 / 3.6, 5);
        expect(out.cadence).toBeUndefined();
        expect(out.power).toBeUndefined();
    });

    test('too short for flags', () => {
        expect(decodeIndoorBikeData(new Uint8Array([1]))).toEqual({flags: 0});
    });
});

describe('FTMS control point and status', () => {
    test('control point reply: success and refusal', () => {
        expect(decodeControlPointResponse(new Uint8Array([0x80, 0x05, 0x01])))
            .toEqual({responseOpCode: 0x80, requestOpCode: 0x05, resultCode: 0x01, ok: true});
        expect(decodeControlPointResponse(new Uint8Array([0x80, 0x00, 0x05])).ok).toBe(false);
        expect(decodeControlPointResponse(new Uint8Array([0x05, 0x00, 0x01]))).toBeNull();
        expect(decodeControlPointResponse(new Uint8Array([0x80, 0x05]))).toBeNull();
    });

    test('machine status: target power, resistance, control lost', () => {
        expect(decodeFitnessMachineStatus(bytes(u8(FtmsStatusCode.targetPowerChanged), s16(275))).targetPower).toBe(275);
        expect(decodeFitnessMachineStatus(bytes(u8(FtmsStatusCode.targetResistanceChanged), u8(55))).targetResistance).toBeCloseTo(5.5, 5);
        expect(decodeFitnessMachineStatus(new Uint8Array([0xff])).controlLost).toBe(true);
        expect(decodeFitnessMachineStatus(new Uint8Array([]))).toBeNull();
    });

    test('supported ranges', () => {
        expect(decodeSupportedPowerRange(bytes(s16(0), s16(2200), u16(1)))).toEqual({min: 0, max: 2200, increment: 1});
        const res = decodeSupportedResistanceRange(bytes(s16(0), s16(200), u16(10)));
        expect(res.min).toBe(0);
        expect(res.max).toBeCloseTo(20, 5);
        expect(res.increment).toBeCloseTo(1, 5);
        expect(decodeSupportedPowerRange(new Uint8Array(5))).toBeNull();
    });

    test('target power is clamped to the trainer range', () => {
        const view = b => new DataView(b.buffer);
        expect(view(encodeTargetPower(250.4)).getInt16(1, true)).toBe(250);
        expect(view(encodeTargetPower(900, {min: 0, max: 800})).getInt16(1, true)).toBe(800);
        expect(view(encodeTargetPower(-30)).getInt16(1, true)).toBe(0);
        expect(view(encodeTargetPower(NaN)).getInt16(1, true)).toBe(0);
    });

    test('resistance: uint8 at 0.1, sint16 when the range needs it', () => {
        expect([...encodeTargetResistance(7.3)]).toEqual([0x04, 73]);
        expect([...encodeTargetResistance(40)]).toEqual([0x04, 255]);
        expect([...encodeResistancePercent(50)]).toEqual([0x04, 100]);           // default 0..20
        const wide = encodeResistancePercent(100, {min: 0, max: 100});
        expect(wide.length).toBe(3);
        expect(new DataView(wide.buffer).getInt16(1, true)).toBe(1000);
    });

    test('simulation: wind, grade, crr, cw', () => {
        const v = new DataView(encodeIndoorBikeSimulation({windSpeed: -1.5, grade: -3.25, crr: 0.005, cw: 0.4}).buffer);
        expect(v.getUint8(0)).toBe(0x11);
        expect(v.getInt16(1, true)).toBe(-1500);
        expect(v.getInt16(3, true)).toBe(-325);
        expect(v.getUint8(5)).toBe(50);
        expect(v.getUint8(6)).toBe(40);
    });

    test('stop and pause', () => {
        expect([...encodeStopOrPause()]).toEqual([0x08, 0x01]);
        expect([...encodeStopOrPause('pause')]).toEqual([0x08, 0x02]);
    });
});

describe('Cycling Power Measurement (0x2A63)', () => {
    test('balance and torque come before wheel and crank data', () => {
        const flags = (1 << 0) | (1 << 2) | (1 << 4) | (1 << 5);
        const out = decodeCyclingPowerMeasurement(bytes(
            u16(flags), s16(312),
            u8(102),          // balance 51 %
            u16(3200),        // torque 100 Nm
            u32(123456), u16(2048),
            u16(789), u16(1024),
        ));
        expect(out.power).toBe(312);
        expect(out.pedalPowerBalance).toBe(51);
        expect(out.accumulatedTorque).toBe(100);
        expect(out.wheelRevolutions).toBe(123456);
        expect(out.lastWheelEventTime).toBe(2048);
        expect(out.crankRevolutions).toBe(789);
        expect(out.lastCrankEventTime).toBe(1024);
    });

    test('flags without data (balance reference, torque source) move nothing', () => {
        const out = decodeCyclingPowerMeasurement(bytes(u16((1 << 1) | (1 << 3) | (1 << 5)), s16(200), u16(10), u16(5000)));
        expect(out.crankRevolutions).toBe(10);
        expect(out.lastCrankEventTime).toBe(5000);
    });

    test('too short', () => {
        expect(decodeCyclingPowerMeasurement(new Uint8Array(3))).toBeNull();
    });

    const crank = (revs, time, power = 200) => bytes(u16(1 << 5), s16(power), u16(revs), u16(time));

    test('cadence from crank events, across the 16-bit rollover', () => {
        const d = createCyclingPowerDecoder();
        expect(d.decode(crank(65535, 64512), 0).cadence).toBeUndefined();  // first packet: no delta yet
        // one revolution in 2/3 s, event time wraps past 65535
        const next = d.decode(crank(0, (64512 + 683) % 65536), 667);
        expect(next.cadence).toBe(90);
    });

    test('a 4 Hz power meter at 60 rpm repeats events without the cadence dropping', () => {
        const d = createCyclingPowerDecoder();
        const seen = [];
        let revs = 100, time = 0;
        for (let i = 0; i <= 40; i++) {            // 10 s, one notification every 250 ms
            const now = i * 250;
            if (i > 0 && i % 4 === 0) { revs += 1; time = (time + 1024) % 65536; }
            const out = d.decode(crank(revs, time), now);
            if (i >= 4) seen.push(out.cadence);
        }
        expect(seen.every(c => c === 60)).toBe(true);
    });

    test('cadence drops to 0 after 3 s without a new crank event', () => {
        const d = createCyclingPowerDecoder();
        d.decode(crank(1, 0), 0);
        expect(d.decode(crank(2, 1024), 1000).cadence).toBe(60);
        expect(d.decode(crank(2, 1024), 2500).cadence).toBe(60);
        expect(d.decode(crank(2, 1024), 4000).cadence).toBe(0);
    });

    test('wheel speed at 1/2048 s with the default 2.105 m wheel', () => {
        const d = createCyclingPowerDecoder();
        const wheel = (revs, time) => bytes(u16(1 << 4), s16(0), u32(revs), u16(time));
        d.decode(wheel(1000, 0), 0);
        const out = d.decode(wheel(1004, 2048), 1000);           // 4 revs in 1 s
        expect(out.speed).toBeCloseTo(4 * 2.105, 5);
        expect(out.speedKmh).toBeCloseTo(4 * 2.105 * 3.6, 5);
    });

    test('reset forgets the previous event', () => {
        const d = createCyclingPowerDecoder();
        d.decode(crank(1, 0), 0);
        d.reset();
        expect(d.decode(crank(2, 1024), 1000).cadence).toBeUndefined();
    });
});

describe('CSC Measurement (0x2A5B)', () => {
    test('wheel and crank, both at 1/1024 s', () => {
        const d = createCscDecoder();
        const pkt = (w, wt, c, ct) => bytes(u8(0x03), u32(w), u16(wt), u16(c), u16(ct));
        const first = decodeCscMeasurement(pkt(10, 100, 20, 200));
        expect(first).toEqual({flags: 3, wheelRevolutions: 10, lastWheelEventTime: 100, crankRevolutions: 20, lastCrankEventTime: 200});
        d.decode(pkt(10, 0, 20, 0), 0);
        const out = d.decode(pkt(13, 1024, 21, 768), 1000);    // 3 wheel revs in 1 s, 1 crank rev in 0.75 s
        expect(out.speed).toBeCloseTo(3 * 2.105, 5);
        expect(out.cadence).toBe(80);
    });

    test('crank only sensor (no wheel data)', () => {
        const out = decodeCscMeasurement(bytes(u8(0x02), u16(5), u16(4096)));
        expect(out.wheelRevolutions).toBeUndefined();
        expect(out.crankRevolutions).toBe(5);
    });

    test('wheel counter rollover at 32 bits', () => {
        const d = createCscDecoder();
        const wheel = (revs, time) => bytes(u8(0x01), u32(revs), u16(time));
        d.decode(wheel(0xffffffff, 0), 0);
        expect(d.decode(wheel(1, 1024), 1000).speed).toBeCloseTo(2 * 2.105, 5);
    });

    test('a slow cadence sensor keeps its value between revolutions', () => {
        const d = createCscDecoder();
        const c = (revs, time) => bytes(u8(0x02), u16(revs), u16(time));
        d.decode(c(1, 0), 0);
        expect(d.decode(c(2, 1365), 1333).cadence).toBe(45);
        expect(d.decode(c(2, 1365), 2000).cadence).toBe(45);
        expect(d.decode(c(2, 1365), 2600).cadence).toBe(45);
        expect(d.decode(c(3, 2730), 2667).cadence).toBe(45);
    });
});

describe('Heart Rate Measurement (0x2A37)', () => {
    test('16-bit heart rate, contact, energy, several RR intervals', () => {
        const out = decodeHeartRateMeasurement(bytes(u8(0x01 | 0x02 | 0x04 | 0x08 | 0x10), u16(172), u16(345), u16(358), u16(0), u16(366)));
        expect(out.heartRate).toBe(172);
        expect(out.contactDetected).toBe(true);
        expect(out.energyExpended).toBe(345);
        expect(out.rrIntervals).toEqual([Math.round(358 / 1024 * 1000) / 1000, Math.round(366 / 1024 * 1000) / 1000]);
    });

    test('contact supported but lost; contact not supported', () => {
        expect(decodeHeartRateMeasurement(bytes(u8(0x04), u8(60))).contactDetected).toBe(false);
        expect(decodeHeartRateMeasurement(bytes(u8(0x00), u8(60))).contactDetected).toBeUndefined();
    });

    test('RR without energy starts right after the heart rate', () => {
        const out = decodeHeartRateMeasurement(bytes(u8(0x10), u8(58), u16(1060), u16(1034)));
        expect(out.rrIntervals).toEqual([1.035, 1.01]);
    });

    test('too short', () => {
        expect(decodeHeartRateMeasurement(new Uint8Array([0x00]))).toBeNull();
        expect(decodeHeartRateMeasurement(new Uint8Array([0x01, 0x40]))).toBeNull();
    });
});

describe('FE-C over Bluetooth', () => {
    test('page 16: elapsed time, distance, speed, heart rate', () => {
        const out = decodeFecFrame(wrapFecFrame([0x10, 25, 40, 120, 0x10, 0x27, 142, 0x30], {msgId: 0x4e}));
        expect(out.page).toBe(0x10);
        expect(out.elapsedTime).toBe(10);
        expect(out.distance).toBe(120);
        expect(out.speed).toBeCloseTo(10, 5);           // 10000 mm/s
        expect(out.heartRate).toBe(142);
    });

    test('page 25: cadence and 12-bit power, status nibble ignored', () => {
        const power = 0x2bc; // 700 W
        const out = decodeFecFrame(wrapFecFrame([0x19, 7, 95, 0x34, 0x12, power & 0xff, 0x30 | (power >> 8), 0x00]));
        expect(out.eventCount).toBe(7);
        expect(out.cadence).toBe(95);
        expect(out.accumulatedPower).toBe(0x1234);
        expect(out.power).toBe(700);
    });

    test('invalid values are left out', () => {
        const out = decodeFecFrame(wrapFecFrame([0x19, 1, 0xff, 0, 0, 0xff, 0x0f, 0]));
        expect(out.cadence).toBeUndefined();
        expect(out.power).toBeUndefined();
        const p16 = decodeFecFrame(wrapFecFrame([0x10, 25, 0, 0, 0xff, 0xff, 0xff, 0]));
        expect(p16.speed).toBeUndefined();
        expect(p16.heartRate).toBeUndefined();
    });

    test('a bad checksum drops the frame; a bare 8-byte page is read', () => {
        const frame = wrapFecFrame([0x19, 1, 90, 0, 0, 200, 0, 0]);
        frame[12] ^= 0xff;
        expect(decodeFecFrame(frame)).toBeNull();
        expect(decodeFecFrame(new Uint8Array([0x19, 1, 90, 0, 0, 200, 0, 0])).power).toBe(200);
        expect(decodeFecFrame(new Uint8Array(5))).toBeNull();
    });

    test('the encoders write valid frames', () => {
        for (const frame of [encodeFecBasicResistance(37.5), encodeFecTargetPower(255.25), encodeFecTrackResistance({grade: -4.5})]) {
            expect(frame.length).toBe(13);
            expect(frame[0]).toBe(0xa4);
            expect(frame[1]).toBe(9);
            expect(frame[12]).toBe(computeFecChecksum(frame, 12));
        }
        expect(encodeFecBasicResistance(37.5)[11]).toBe(75);
        const power = encodeFecTargetPower(255.25);
        expect(power[10] | (power[11] << 8)).toBe(1021);
        const track = encodeFecTrackResistance({grade: -4.5});
        expect(track[9] | (track[10] << 8)).toBe(19550);
        expect(track[11]).toBe(80);
    });
});
