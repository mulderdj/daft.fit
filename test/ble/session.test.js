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
            if (dropInSetup > 0) { dropInSetup -= 1; device.drop(); }
            if (!device.gatt.connected) throw new Error('GATT Server is disconnected');
            if (!services[uuid]) throw new Error('no service');
            return {getCharacteristic: async c => { if (!services[uuid][c]) throw new Error('no characteristic'); return services[uuid][c]; }};
        },
    };
    const deviceListeners = new Set();
    let connects = 0, failNext = 0, dropInSetup = 0;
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
            disconnect() { device.gatt.connected = false; device.writesAtHangUp = controlPoint.writes.length; },
        },
        dropInSetup(times) { dropInSetup = times; },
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

const pause = ms => new Promise(resolve => setTimeout(resolve, ms));

function makeSession(trainer, log, options = {}) {
    return createBleSession({
        controlTimeoutMs: 30,
        identifier: 'ble:controllable',
        filter: {},
        controllable: true,
        bluetooth: trainer.bluetooth,
        isSource: () => true,
        reconnectDelaysMs: [0, 0, 0],
        log,
        xf,
        ...options,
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

describe('Bluetooth session: the trainer lets go, and the link comes back', () => {
    const RELEASE = [0x04, 0];
    let session;
    afterEach(() => session?.stop());

    async function riding(options, trainerOptions) {
        const trainer = fakeTrainer(trainerOptions);
        const log = createBleLog({xf});
        session = makeSession(trainer, log, options);
        await session.toggleSwitch();
        xf.dispatch('db:powerTarget', {powerTarget: 200});
        await pause(10);
        return {trainer, log, writes: trainer.controlPoint.writes};
    }

    test('the same target twice is one command', async () => {
        const {writes} = await riding();
        const n = writes.length;
        xf.dispatch('db:powerTarget', {powerTarget: 200});
        xf.dispatch('db:mode', {mode: 'erg'});
        await pause(10);
        expect(writes.length).toBe(n);
    });

    test('stopping the ride releases the resistance, whatever the stop itself sets; a new target or ride takes it up', async () => {
        const {writes, trainer} = await riding();
        const stop = () => {
            xf.dispatch('watch:stopped');
            xf.dispatch('db:powerTarget', {powerTarget: 150});       // the workout back at its first step
        };
        stop();
        await pause(10);
        expect(writes.at(-1)).toEqual(RELEASE);
        expect(writes).not.toContainEqual([0x05, 150, 0]);
        xf.dispatch('db:powerTarget', {powerTarget: 0});             // the ride is saved
        trainer.device.drop();                                       // and a reconnect keeps it released
        await pause(20);
        expect(session.getStatus()).toBe('connected');
        expect(writes.at(-1)).toEqual(RELEASE);

        xf.dispatch('db:powerTarget', {powerTarget: 180});
        await pause(10);
        expect(writes.at(-1)).toEqual([0x05, 180, 0]);
        stop();
        await pause(10);
        expect(writes.at(-1)).toEqual(RELEASE);
        xf.dispatch('watch:started');
        await pause(10);
        expect(writes.at(-1)).toEqual([0x05, 150, 0]);
    });

    test('Disconnect releases first and then hangs up; connecting again at once waits for that', async () => {
        const {writes, trainer} = await riding();
        session.disconnect();
        expect(session.getStatus()).toBe('disconnected');
        expect(trainer.device.gatt.connected).toBe(true);
        await session.toggleSwitch();
        expect(writes[trainer.device.writesAtHangUp - 1]).toEqual(RELEASE);
        await pause(10);
        expect(session.getStatus()).toBe('connected');
        expect(trainer.device.gatt.connected).toBe(true);
        expect(writes.at(-1)).toEqual([0x05, 200, 0]);
    });

    test('a drop while setting up is not a connection', async () => {
        const {trainer, log, writes} = await riding();
        trainer.device.dropInSetup(1);
        trainer.device.drop();
        await pause(40);
        expect(log.list().map(e => e.text)).toContain('Attempt 1 failed: Connection lost while setting up');
        expect(session.getStatus()).toBe('connected');
        expect(writes.at(-1)).toEqual([0x05, 200, 0]);

        session.disconnect();
        trainer.device.dropInSetup(1);
        expect(await session.toggleSwitch()).toBe(false);
        await pause(20);
        expect(session.getStatus()).toBe('disconnected');
    });

    test('an old recovery leaves a newer connection alone', async () => {
        const {trainer} = await riding({reconnectDelaysMs: [30]});
        trainer.device.drop();
        session.disconnect();
        await session.toggleSwitch();
        const seen = [];
        const ac = new AbortController();
        xf.sub('ble:controllable:disconnected', () => seen.push('disconnected'), {signal: ac.signal});
        await pause(60);
        ac.abort();
        expect(seen).toEqual([]);
        expect(session.getStatus()).toBe('connected');
        expect(trainer.device.connects).toBe(2);
    });

    test('a drop that lasts is told while it still reconnects; a short one is not', async () => {
        const {trainer} = await riding({reconnectDelaysMs: [5, 60], lostAfterMs: 30});
        const seen = [];
        const ac = new AbortController();
        xf.sub('ble:controllable:lost', () => seen.push(session.getStatus()), {signal: ac.signal});
        trainer.device.drop();
        await pause(50);
        expect(seen).toEqual([]);
        trainer.device.drop({failures: 1});
        await pause(120);
        ac.abort();
        expect(seen).toEqual(['connecting']);
        expect(session.getStatus()).toBe('connected');
    });

    test('commands are in the packet log, marked as sent', async () => {
        const {log} = await riding();
        expect(log.recent('ble:controllable').filter(p => p.dir === 'out').at(-1))
            .toMatchObject({char: CharacteristicUUIDs.fitnessMachineControlPoint, hex: '05c800'});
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
