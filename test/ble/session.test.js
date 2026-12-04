/**
 * @jest-environment jsdom
 */
//
// The Bluetooth session against a fake trainer: the connection log, packet
// recording, a refused command, and a dropped link that comes back. Saved
// recordings in test/ble/fixtures/*.json are replayed and checked as well.
//
import fs from 'fs';
import path from 'path';
import { xf } from '../../src/functions.js';
import { createBleSession } from '../../src/ble/session.js';
import { createBleLog, toHex, fromHex } from '../../src/ble/ble-log.js';
import { ServiceUUIDs, CharacteristicUUIDs } from '../../src/ble/uuids.js';
import { replayRecording } from './replay.js';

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

function fakeTrainer({refuse = []} = {}) {
    const bikeData = fakeCharacteristic(CharacteristicUUIDs.indoorBikeData);
    const controlPoint = fakeCharacteristic(CharacteristicUUIDs.fitnessMachineControlPoint, {
        onWrite: (bytes, ch) => queueMicrotask(() => ch.notify([0x80, bytes[0], refuse.includes(bytes[0]) ? 0x05 : 0x01])),
    });
    const status = fakeCharacteristic(CharacteristicUUIDs.fitnessMachineStatus);
    const powerRange = fakeCharacteristic(CharacteristicUUIDs.supportedPowerRange, {readValue: [0, 0, 0xd0, 0x07, 1, 0]});
    const hr = fakeCharacteristic(CharacteristicUUIDs.heartRateMeasurement);
    const services = {
        [ServiceUUIDs.fitnessMachine]: {[bikeData.uuid]: bikeData, [controlPoint.uuid]: controlPoint, [status.uuid]: status, [powerRange.uuid]: powerRange},
        [ServiceUUIDs.heartRate]: {[hr.uuid]: hr},
    };
    const server = {
        getPrimaryService: async uuid => {
            if (!services[uuid]) throw new Error('no service');
            return {getCharacteristic: async c => { if (!services[uuid][c]) throw new Error('no characteristic'); return services[uuid][c]; }};
        },
    };
    const deviceListeners = new Set();
    let connects = 0, failNext = 0;
    const device = {
        id: 'tacx-1',
        name: 'Tacx Neo 2T',
        addEventListener: (t, fn) => deviceListeners.add(fn),
        removeEventListener: (t, fn) => deviceListeners.delete(fn),
        gatt: {
            connected: false,
            async connect() {
                connects += 1;
                if (failNext > 0) { failNext -= 1; throw new Error('GATT Server is disconnected'); }
                device.gatt.connected = true;
                return server;
            },
            disconnect() { device.gatt.connected = false; },
        },
        drop({failures = 0} = {}) {
            failNext = failures;
            device.gatt.connected = false;
            for (const fn of [...deviceListeners]) fn();
        },
        get connects() { return connects; },
    };
    return {device, bikeData, controlPoint, status, hr, bluetooth: {requestDevice: async () => device, getDevices: async () => [device]}};
}

const settle = () => new Promise(resolve => setTimeout(resolve, 0));

function makeSession(trainer, log) {
    return createBleSession({
        identifier: 'ble:controllable',
        filter: {},
        controllable: true,
        bluetooth: trainer.bluetooth,
        isSource: () => true,
        reconnectDelaysMs: [0, 0, 0],
        log,
        xf,
    });
}

describe('Bluetooth session: connection log and recorder', () => {
    let session;
    afterEach(() => session?.stop());

    test('connecting logs the services found and the trainer handing over control', async () => {
        const trainer = fakeTrainer();
        const log = createBleLog({xf});
        session = makeSession(trainer, log);
        await session.toggleSwitch();
        await settle();
        const texts = log.list('ble:controllable').map(e => e.text);
        expect(texts).toContain('Services: FTMS, Heart Rate');
        expect(texts).toContain('Connected to Tacx Neo 2T');
        expect(texts).toContain('Trainer gave control');
        expect(texts.some(t => t.startsWith('ERG 0 W'))).toBe(true);
    });

    test('a refused command and a lost control are logged', async () => {
        const trainer = fakeTrainer({refuse: [0x05]});
        const log = createBleLog({xf});
        session = makeSession(trainer, log);
        await session.toggleSwitch();
        xf.dispatch('db:powerTarget', {powerTarget: 240});
        await settle(); await settle();
        trainer.status.notify([0xff]);
        await settle();
        const entries = log.list('ble:controllable');
        expect(entries.find(e => e.text === 'ERG 240 W (FTMS)')?.kind).toBe('control');
        expect(entries.find(e => e.text === 'Trainer refused setTargetPower: controlNotPermitted')?.kind).toBe('error');
        expect(entries.some(e => e.kind === 'status' && /took control back/.test(e.text))).toBe(true);
    });

    test('a dropped link is retried, logged, and the target sent again', async () => {
        const trainer = fakeTrainer();
        const log = createBleLog({xf});
        session = makeSession(trainer, log);
        await session.toggleSwitch();
        xf.dispatch('db:powerTarget', {powerTarget: 200});
        await settle();
        const writesBefore = trainer.controlPoint.writes.length;
        trainer.device.drop({failures: 1});
        for (let i = 0; i < 10; i++) await settle();
        const texts = log.list('ble:controllable').map(e => e.text);
        expect(texts).toEqual(expect.arrayContaining([
            'Connection lost',
            'Reconnecting, attempt 1 of 3',
            'Attempt 1 failed: GATT Server is disconnected',
            'Reconnecting, attempt 2 of 3',
            'Reconnected to Tacx Neo 2T',
        ]));
        expect(session.getStatus()).toBe('connected');
        const resent = trainer.controlPoint.writes.slice(writesBefore);
        expect(resent).toContainEqual([0x05, 200, 0]);
    });

    test('giving up after every attempt fails', async () => {
        const trainer = fakeTrainer();
        const log = createBleLog({xf});
        session = makeSession(trainer, log);
        await session.toggleSwitch();
        trainer.device.drop({failures: 3});
        for (let i = 0; i < 10; i++) await settle();
        expect(log.list().map(e => e.text)).toContain('Gave up after 3 attempts');
        expect(session.getStatus()).toBe('disconnected');
    });

    test('the recorder keeps raw packets only while on, and they replay to the same values', async () => {
        const trainer = fakeTrainer();
        let clock = 1000;
        const log = createBleLog({xf, now: () => clock});
        session = makeSession(trainer, log);
        await session.toggleSwitch();

        trainer.bikeData.notify([0x44, 0x00, 0x10, 0x0e, 0xa0, 0x00, 0xfa, 0x00]); // not recorded
        log.startRecording();
        clock = 1250;
        trainer.bikeData.notify([0x44, 0x00, 0x10, 0x0e, 0xb4, 0x00, 0x04, 0x01]); // 36 km/h, 90 rpm, 260 W
        clock = 1500;
        trainer.hr.notify([0x10, 0x8c, 0x00, 0x04]);                              // 140 bpm, RR 1 s
        const recording = log.stopRecording();
        trainer.bikeData.notify([0x44, 0x00, 0x10, 0x0e, 0xa0, 0x00, 0xfa, 0x00]); // not recorded

        expect(recording.devices).toEqual({'ble:controllable': 'Tacx Neo 2T'});
        expect(recording.packets).toEqual([
            {t: 250, id: 'ble:controllable', char: CharacteristicUUIDs.indoorBikeData, hex: '4400100eb4000401'},
            {t: 500, id: 'ble:controllable', char: CharacteristicUUIDs.heartRateMeasurement, hex: '108c0004'},
        ]);
        const replayed = replayRecording(JSON.parse(JSON.stringify(recording)));
        expect(replayed[0].value).toMatchObject({power: 260, cadence: 90});
        expect(replayed[0].value.speedKmh).toBeCloseTo(36, 5);
        expect(replayed[1].value).toMatchObject({heartRate: 140, rrIntervals: [1]});
    });

    test('the log keeps the newest entries only', () => {
        const log = createBleLog({xf, logLimit: 3});
        for (let i = 0; i < 5; i++) log.add('ble:hrm', 'connect', `entry ${i}`);
        expect(log.list().map(e => e.text)).toEqual(['entry 2', 'entry 3', 'entry 4']);
        expect(toHex(fromHex('00ff7a'))).toBe('00ff7a');
    });
});

// Recordings from real devices: drop a saved file in test/ble/fixtures/ and it is checked here.
const fixtureDir = path.join(__dirname, 'fixtures');
const fixtures = fs.existsSync(fixtureDir) ? fs.readdirSync(fixtureDir).filter(f => f.endsWith('.json')) : [];

describe.each(fixtures.length ? fixtures : [null])('recording %s', file => {
    (file ? test : test.skip)('decodes every packet to plausible values', () => {
        const recording = JSON.parse(fs.readFileSync(path.join(fixtureDir, file), 'utf8'));
        const replayed = replayRecording(recording);
        expect(replayed.length).toBeGreaterThan(0);
        for (const {value, char} of replayed) {
            if (value === undefined) continue;                // a characteristic the replay doesn't decode
            expect(value).not.toBeNull();
            if (value.power !== undefined) expect(value.power).toBeGreaterThanOrEqual(-100), expect(value.power).toBeLessThanOrEqual(2500);
            if (value.cadence !== undefined) expect(value.cadence).toBeLessThanOrEqual(255);
            if (value.heartRate !== undefined) expect(value.heartRate).toBeLessThanOrEqual(250);
            if (value.speed !== undefined) expect(value.speed).toBeLessThanOrEqual(30);
            expect(char).toBeTruthy();
        }
    });
});
