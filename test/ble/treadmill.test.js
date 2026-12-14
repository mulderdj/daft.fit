/**
 * @jest-environment jsdom
 */
//
// Indoor running over Bluetooth: FTMS Treadmill Data and its speed and incline
// commands, Running Speed and Cadence foot pods, and a session on a fake
// treadmill that never starts, stops or resets the belt by itself.
//
import { xf } from '../../src/functions.js';
import { createBleSession } from '../../src/ble/session.js';
import { createBleLog } from '../../src/ble/ble-log.js';
import { ServiceUUIDs, CharacteristicUUIDs } from '../../src/ble/uuids.js';
import {
    decodeTreadmillData, encodeTargetSpeed, encodeTargetInclination,
    decodeSupportedSpeedRange, decodeSupportedInclinationRange, FtmsOpCode,
} from '../../src/ble/protocols/ftms.js';
import { decodeRscMeasurement } from '../../src/ble/protocols/rsc.js';

const le16 = v => [v & 0xff, (v >> 8) & 0xff];

describe('FTMS Treadmill Data (0x2ACD)', () => {
    test('speed, distance, incline, heart rate and elapsed time', () => {
        // flags: total distance (2), inclination (3), heart rate (8), elapsed time (10)
        const flags = (1 << 2) | (1 << 3) | (1 << 8) | (1 << 10);
        const bytes = [...le16(flags), ...le16(1050), 0x10, 0x27, 0x00, ...le16(25), ...le16(14), 152, ...le16(600)];
        const d = decodeTreadmillData(Uint8Array.from(bytes));
        expect(d.speedKmh).toBeCloseTo(10.5);
        expect(d.speed).toBeCloseTo(10.5 / 3.6);
        expect(d.distance).toBe(10000);
        expect(d.inclination).toBeCloseTo(2.5);
        expect(d.rampAngle).toBeCloseTo(1.4);
        expect(d.heartRate).toBe(152);
        expect(d.elapsedTime).toBe(600);
    });

    test('More Data set: no speed; skipped pace and energy fields keep the offsets right', () => {
        // more data (0), inst. pace (5), avg pace (6), energy (7), heart rate (8)
        const flags = 1 | (1 << 5) | (1 << 6) | (1 << 7) | (1 << 8);
        const bytes = [...le16(flags), 60, 58, ...le16(120), ...le16(700), 12, 140];
        const d = decodeTreadmillData(Uint8Array.from(bytes));
        expect(d.speed).toBeUndefined();
        expect(d.energy).toBe(120);
        expect(d.heartRate).toBe(140);
    });

    test('a field that does not fit ends the packet; "not available" incline is left out', () => {
        const flags = (1 << 3) | (1 << 8);
        const d = decodeTreadmillData(Uint8Array.from([...le16(flags), ...le16(800), 0xff, 0x7f, 0, 0]));
        expect(d.speedKmh).toBeCloseTo(8);
        expect(d.inclination).toBeUndefined();
        expect(d.heartRate).toBeUndefined();
    });

    test('target speed in 0.01 km/h from m/s, held to the treadmill range', () => {
        expect([...encodeTargetSpeed(10 / 3.6)]).toEqual([FtmsOpCode.setTargetSpeed, ...le16(1000)]);
        expect([...encodeTargetSpeed(30 / 3.6, {min: 1, max: 18})]).toEqual([FtmsOpCode.setTargetSpeed, ...le16(1800)]);
        expect([...encodeTargetSpeed(NaN, {min: 0.8, max: 18})]).toEqual([FtmsOpCode.setTargetSpeed, ...le16(80)]);
    });

    test('target incline in 0.1 %, held to the treadmill range', () => {
        expect([...encodeTargetInclination(2.5)]).toEqual([FtmsOpCode.setTargetInclination, 25, 0]);
        expect([...encodeTargetInclination(-5, {min: 0, max: 12})]).toEqual([FtmsOpCode.setTargetInclination, 0, 0]);
        expect([...encodeTargetInclination(-1)]).toEqual([FtmsOpCode.setTargetInclination, ...le16(0xfff6)]);
    });

    test('supported speed and inclination ranges', () => {
        expect(decodeSupportedSpeedRange(Uint8Array.from([...le16(80), ...le16(1800), ...le16(10)]))).toEqual({min: 0.8, max: 18, increment: 0.1});
        const inc = decodeSupportedInclinationRange(Uint8Array.from([...le16(0xffe2), ...le16(150), ...le16(5)]));
        expect(inc.min).toBeCloseTo(-3); expect(inc.max).toBeCloseTo(15); expect(inc.increment).toBeCloseTo(0.5);
        expect(decodeSupportedSpeedRange(Uint8Array.from([1, 2]))).toBeNull();
    });
});

describe('Running Speed and Cadence (0x2A53)', () => {
    test('speed in 1/256 m/s, cadence, stride and distance', () => {
        const d = decodeRscMeasurement(Uint8Array.from([0b111, ...le16(3 * 256), 172, ...le16(105), 0x10, 0x27, 0, 0]));
        expect(d).toEqual({speed: 3, cadence: 172, running: true, strideLength: 1.05, distance: 1000});
    });

    test('walking, no optional fields; too short is null', () => {
        expect(decodeRscMeasurement(Uint8Array.from([0, ...le16(384), 110]))).toEqual({speed: 1.5, cadence: 110, running: false});
        expect(decodeRscMeasurement(Uint8Array.from([0, 1]))).toBeNull();
    });
});

function fakeCharacteristic(uuid, {onWrite, readValue} = {}) {
    const listeners = new Set();
    const ch = {
        uuid,
        writes: [],
        addEventListener: (type, fn) => listeners.add(fn),
        removeEventListener: (type, fn) => listeners.delete(fn),
        startNotifications: async () => ch,
        async writeValueWithResponse(bytes) { ch.writes.push([...bytes]); onWrite?.(bytes, ch); },
        notify(data) {
            const value = new DataView(Uint8Array.from(data).buffer);
            for (const fn of [...listeners]) fn({target: {value}});
        },
    };
    if (readValue) ch.readValue = async () => new DataView(Uint8Array.from(readValue).buffer);
    return ch;
}

function fakeDevice(name, services) {
    const device = {
        id: name, name,
        addEventListener: () => {}, removeEventListener: () => {},
        gatt: {
            connected: false,
            async connect() {
                device.gatt.connected = true;
                return {
                    getPrimaryService: async uuid => {
                        if (!services[uuid]) throw new Error('no service');
                        return {getCharacteristic: async c => { if (!services[uuid][c]) throw new Error('no characteristic'); return services[uuid][c]; }};
                    },
                };
            },
            disconnect() { device.gatt.connected = false; },
        },
    };
    return {device, bluetooth: {requestDevice: async () => device, getDevices: async () => [device]}};
}

function fakeTreadmill() {
    const data = fakeCharacteristic(CharacteristicUUIDs.treadmillData);
    const controlPoint = fakeCharacteristic(CharacteristicUUIDs.fitnessMachineControlPoint, {
        onWrite: (bytes, ch) => queueMicrotask(() => ch.notify([0x80, bytes[0], 0x01])),
    });
    const speedRange = fakeCharacteristic(CharacteristicUUIDs.supportedSpeedRange, {readValue: [...le16(80), ...le16(1600), ...le16(10)]});
    const inclineRange = fakeCharacteristic(CharacteristicUUIDs.supportedInclinationRange, {readValue: [0, 0, ...le16(120), ...le16(5)]});
    const {device, bluetooth} = fakeDevice('Treadmill', {
        [ServiceUUIDs.fitnessMachine]: {
            [data.uuid]: data, [controlPoint.uuid]: controlPoint,
            [speedRange.uuid]: speedRange, [inclineRange.uuid]: inclineRange,
        },
    });
    return {device, bluetooth, data, controlPoint};
}

const pause = ms => new Promise(resolve => setTimeout(resolve, ms));

describe('Bluetooth session on a treadmill', () => {
    let session;
    afterEach(() => session?.stop());

    async function connected() {
        const treadmill = fakeTreadmill();
        const log = createBleLog({xf});
        session = createBleSession({
            controlTimeoutMs: 30, identifier: 'ble:controllable', filter: {}, controllable: true,
            bluetooth: treadmill.bluetooth, isSource: () => true, reconnectDelaysMs: [0], log, xf,
        });
        await session.toggleSwitch();
        await pause(5);
        return {treadmill, log, writes: treadmill.controlPoint.writes};
    }

    test('connecting asks for control but never starts the belt', async () => {
        const {writes, log} = await connected();
        expect(writes.map(w => w[0])).toEqual([FtmsOpCode.requestControl]);
        expect(log.list('ble:controllable').map(e => e.text)).toContain('Services: FTMS treadmill');
    });

    test('a step sends its speed and then its incline, held to the ranges read', async () => {
        const {writes} = await connected();
        xf.dispatch('db:inclineTarget', {inclineTarget: 20});
        xf.dispatch('db:speedTarget', {speedTarget: 20 / 3.6});
        await pause(20);
        const sent = writes.slice(1);
        expect(sent).toContainEqual([FtmsOpCode.setTargetSpeed, ...le16(1600)]);
        expect(sent).toContainEqual([FtmsOpCode.setTargetInclination, 120, 0]);
        expect(sent.findIndex(w => w[0] === FtmsOpCode.setTargetSpeed))
            .toBeLessThan(sent.findIndex(w => w[0] === FtmsOpCode.setTargetInclination));
    });

    test('stopping, a reset, or no speed target leave the belt alone; power and resistance targets are not sent', async () => {
        const {writes} = await connected();
        xf.dispatch('db:powerTarget', {powerTarget: 250});
        xf.dispatch('db:resistanceTarget', {resistanceTarget: 30});
        xf.dispatch('ui:trainer:reset');
        xf.dispatch('watch:stopped');
        await pause(20);
        expect(writes.map(w => w[0])).toEqual([FtmsOpCode.requestControl]);
    });

    test('treadmill data gives speed and incline', async () => {
        const {treadmill} = await connected();
        const got = {};
        xf.sub('ble:controllable:speed', v => { got.speed = v; });
        xf.sub('ble:controllable:incline', v => { got.incline = v; });
        treadmill.data.notify([...le16(1 << 3), ...le16(1200), ...le16(30), 0, 0]);
        expect(got.speed).toBeCloseTo(12 / 3.6);
        expect(got.incline).toBeCloseTo(3);
    });
});

describe('Bluetooth session on a foot pod', () => {
    let session;
    afterEach(() => session?.stop());

    test('Stryd: speed and cadence from RSC, power from Cycling Power', async () => {
        const rsc = fakeCharacteristic(CharacteristicUUIDs.rscMeasurement);
        const cps = fakeCharacteristic(CharacteristicUUIDs.cyclingPowerMeasurement);
        const {bluetooth} = fakeDevice('Stryd', {
            [ServiceUUIDs.runningSpeedCadence]: {[rsc.uuid]: rsc},
            [ServiceUUIDs.cyclingPower]: {[cps.uuid]: cps},
        });
        const log = createBleLog({xf});
        session = createBleSession({identifier: 'ble:footPod', filter: {}, bluetooth, isSource: () => true, reconnectDelaysMs: [0], log, xf});
        await session.toggleSwitch();
        await pause(5);
        const got = {};
        for (const m of ['speed', 'cadence', 'power', 'strideLength']) xf.sub(`ble:footPod:${m}`, v => { got[m] = v; });
        rsc.notify([0b001, ...le16(3.5 * 256), 176, ...le16(119)]);
        cps.notify([0, 0, ...le16(265)]);
        expect(got).toEqual({speed: 3.5, cadence: 176, strideLength: 1.19, power: 265});
        expect(log.list('ble:footPod').map(e => e.text)).toContain('Services: Cycling Power, Running Speed & Cadence');
    });
});
