//
// Bluetooth hardening (Phase 6): the parsers against hex packets, the command
// channel to the trainer, and the connection log with its packet recorder.
//
// The packets are built by hand from the Bluetooth SIG and ANT+ FE-C layouts;
// they were not captured from a device. Recordings of real devices go in
// test/ble/fixtures/*.json and are replayed by test/ble/session.test.js.
//
import test from 'node:test';
import assert from 'node:assert/strict';
import { fromHex, createBleLog } from '../src/ble/ble-log.js';
import { decodeIndoorBikeData, decodeControlPointResponse, decodeFitnessMachineStatus, encodeTargetPower } from '../src/ble/protocols/ftms.js';
import { decodeCyclingPowerMeasurement, createCyclingPowerDecoder } from '../src/ble/protocols/cps.js';
import { decodeCscMeasurement } from '../src/ble/protocols/csc.js';
import { decodeHeartRateMeasurement } from '../src/ble/protocols/heart-rate.js';
import { decodeFecFrame } from '../src/ble/protocols/fec.js';
import { createTrainerControl, withTimeout } from '../src/ble/trainer-control.js';

/** the fields of `want` in `got`; numbers to 3 decimals, undefined means absent */
function has(got, want, name) {
    for (const [k, v] of Object.entries(want)) {
        const g = typeof got?.[k] === 'number' ? Math.round(got[k] * 1000) / 1000 : got?.[k];
        assert.deepEqual(g, v, `${name}: ${k}`);
    }
}

const PACKETS = [
    ['FTMS speed, cadence, power', decodeIndoorBikeData, '4400 100e b400 0401', { speedKmh: 36, cadence: 90, power: 260 }],
    ['FTMS speed, cadence, resistance, power, heart rate', decodeIndoorBikeData, '6402 b80b aa00 0c00 fa00 96', { speedKmh: 30, cadence: 85, resistanceLevel: 12, power: 250, heartRate: 150 }],
    ['FTMS without speed (More Data)', decodeIndoorBikeData, '4500 a000 e600', { speed: undefined, cadence: 80, power: 230 }],
    ['FTMS negative power', decodeIndoorBikeData, '4000 0000 f4ff', { power: -12 }],
    ['Cycling Power with crank data', decodeCyclingPowerMeasurement, '2000 c800 0a00 8813', { power: 200, crankRevolutions: 10, lastCrankEventTime: 5000 }],
    ['CSC wheel and crank', decodeCscMeasurement, '03 0a000000 6400 1400 c800', { wheelRevolutions: 10, lastWheelEventTime: 100, crankRevolutions: 20, lastCrankEventTime: 200 }],
    ['heart rate 8 bit with RR', decodeHeartRateMeasurement, '10 8c 0004', { heartRate: 140, rrIntervals: [1] }],
    ['heart rate 16 bit', decodeHeartRateMeasurement, '01 ac00', { heartRate: 172 }],
    ['FE-C page 16: speed and heart rate', decodeFecFrame, 'a4 09 4e 05 10 19 28 78 10 27 8e 30 36', { page: 16, speed: 10, heartRate: 142 }],
    ['FE-C page 25: cadence and power', decodeFecFrame, 'a4 09 4e 05 19 07 5f 34 12 bc 32 00 0f', { page: 25, cadence: 95, power: 700 }],
    ['ERG target accepted', decodeControlPointResponse, '80 05 01', { requestOpCode: 5, ok: true }],
    ['resistance refused: not supported', decodeControlPointResponse, '80 04 02', { requestOpCode: 4, resultCode: 2, ok: false }],
    ['ERG target refused: no control', decodeControlPointResponse, '80 05 05', { resultCode: 5, ok: false }],
    ['status: target power changed', decodeFitnessMachineStatus, '08 1301', { targetPower: 275 }],
    ['status: control lost', decodeFitnessMachineStatus, 'ff', { controlLost: true }],
];

test('hex packets decode to their values', () => {
    for (const [name, decode, hex, want] of PACKETS) has(decode(fromHex(hex)), want, name);
});

test('any packet cut short: no throw, and no field gets a value it did not have', () => {
    for (const [name, decode, hex] of PACKETS) {
        const whole = fromHex(hex);
        const full = decode(whole);
        for (let n = 0; n < whole.byteLength; n++) {
            const cut = decode(new DataView(whole.buffer, 0, n));
            if (!cut) continue;
            for (const key of ['power', 'cadence', 'speed', 'heartRate', 'wheelRevolutions', 'crankRevolutions', 'lastCrankEventTime', 'resistanceLevel']) {
                if (cut[key] !== undefined) assert.equal(cut[key], full[key], `${name}, ${n} bytes: ${key}`);
            }
        }
    }
});

test('a field that does not fit ends the packet: later ones are not read from its bytes', () => {
    has(decodeIndoorBikeData(fromHex('4002 b80b fa')), { speedKmh: 30, power: undefined, heartRate: undefined }, 'FTMS');
    has(decodeCscMeasurement(fromHex('03 0a000000 64')), { wheelRevolutions: undefined, crankRevolutions: undefined }, 'CSC');
    has(decodeCyclingPowerMeasurement(fromHex('3000 c800 0a000000 64')), { power: 200, wheelRevolutions: undefined, crankRevolutions: undefined }, 'CPS');
});

test('FE-C: a wrong checksum, a missing checksum or a wrong length is refused', () => {
    const good = 'a4 09 4e 05 19 07 5f 34 12 bc 32 00 0f';
    assert.equal(decodeFecFrame(fromHex(good)).power, 700);
    assert.equal(decodeFecFrame(fromHex(good.replace(/0f$/, '0e'))), null);
    assert.equal(decodeFecFrame(fromHex(good.replace(/ 0f$/, ''))), null);
    assert.equal(decodeFecFrame(fromHex(good.replace('a4 09', 'a4 ff'))), null);
});

test('random bytes never throw', () => {
    let seed = 7;
    const next = () => (seed = (seed * 1103515245 + 12345) & 0x7fffffff) >> 8 & 0xff;
    const cps = createCyclingPowerDecoder();
    for (let i = 0; i < 2000; i++) {
        const view = new DataView(Uint8Array.from({ length: next() % 24 }, next).buffer);
        for (const decode of new Set(PACKETS.map(p => p[1]))) decode(view);
        cps.decode(view, i * 250);
    }
});

// --- the command channel -----------------------------------------------------

const erg = (watts, extra = {}) => ({ bytes: encodeTargetPower(watts), what: `ERG ${watts} W`, ...extra });
const watts = bytes => bytes[0] === 5 ? bytes[1] | bytes[2] << 8 : `op ${bytes[0]}`;

/** a channel to a trainer that answers as `answer(bytes, nth)` says: result code, or null for nothing */
function channel({ answer = () => 1, write, replies = true } = {}) {
    const writes = [];
    const logged = [];
    const control = createTrainerControl({
        replies,
        timeoutMs: 15,
        retryMs: 1,
        log: (kind, text) => logged.push(`${kind}: ${text}`),
        async write(bytes) {
            writes.push(watts(bytes));
            await write?.(bytes, writes.length);
            const code = answer(bytes, writes.length);
            if (replies && code !== null) setTimeout(() => control.onReply({ requestOpCode: bytes[0], resultCode: code, ok: code === 1 }), 1);
        },
    });
    return { control, writes, logged };
}

test('a burst of targets sends the one under way and the last, never the same twice', async () => {
    const { control, writes } = channel();
    control.target(erg(100));
    await new Promise(r => setTimeout(r, 0));
    for (let w = 101; w <= 150; w++) control.target(erg(w));
    assert.equal(await control.target(erg(150)), true);
    assert.deepEqual(writes, [100, 150]);
    assert.equal(await control.target(erg(150)), true);
    assert.deepEqual(writes, [100, 150]);
});

test('no answer or a failed write: sent again, at most three times', async () => {
    const lost = channel({ answer: (b, n) => n === 2 ? null : 1 });
    await lost.control.request([0x00]);
    assert.equal(await lost.control.target(erg(200)), true);
    assert.deepEqual(lost.writes, ['op 0', 200, 200]);

    const dead = channel({ write: async (b, n) => { if (n > 1) throw new Error('GATT operation failed'); } });
    await dead.control.request([0x00]);
    assert.equal(await dead.control.target(erg(200)), false);
    assert.deepEqual(dead.writes, ['op 0', 200, 200, 200]);
    assert.match(dead.logged.at(-1), /^error: ERG 200 W not sent: GATT operation failed/);
});

test('a newer target replaces one that is being retried', async () => {
    const { control, writes } = channel({ answer: b => watts(b) === 200 ? null : 1 });
    await control.request([0x00]);
    control.target(erg(200));
    await new Promise(r => setTimeout(r, 5));
    assert.equal(await control.target(erg(120)), true);
    assert.deepEqual(writes, ['op 0', 200, 120]);
});

test('a trainer that never answers is not waited for again', async () => {
    const { control, writes } = channel({ answer: () => null });
    await control.request([0x00]);
    assert.equal(await control.target(erg(180)), true);
    assert.deepEqual(writes, ['op 0', 180]);
});

test('no control: asked for once, then the target again; not supported: the fallback', async () => {
    let granted = false;
    const a = channel({ answer: b => { if (b[0] === 0) granted = true; return granted ? 1 : 5; } });
    assert.equal(await a.control.target(erg(210)), true);
    assert.deepEqual(a.writes, [210, 'op 0', 210]);

    const never = channel({ answer: b => b[0] === 0 ? 1 : 5 });
    assert.equal(await never.control.target(erg(210)), false);
    assert.deepEqual(never.writes, [210, 'op 0', 210]);

    const b = channel({ answer: x => x[0] === 4 ? 2 : 1 });
    const release = { bytes: Uint8Array.of(4, 0), what: 'Release', fallback: { bytes: Uint8Array.of(0x11, 0, 0, 0, 0, 40, 51), what: 'Level road' } };
    assert.equal(await b.control.target(release), true);
    assert.deepEqual(b.writes, ['op 4', 'op 17']);
});

test('control taken away: asked for again, and the target sent again', async () => {
    const { control, writes } = channel();
    await control.target(erg(200));
    await control.again([[0x00]], { resend: true });
    assert.deepEqual(writes, [200, 'op 0', 200]);
    await control.again([]);                             // taken away again, left alone
    assert.equal(writes.length, 3);
    await control.target(erg(200));                      // but the same target counts as new
    assert.deepEqual(writes, [200, 'op 0', 200, 200]);
});

test('a closed channel writes nothing more', async () => {
    const { control, writes } = channel({ answer: () => null });
    const sent = control.target(erg(200));
    await new Promise(r => setTimeout(r, 2));
    control.close();
    assert.equal(await sent, false);
    assert.equal(await control.target(erg(100)), false);
    assert.deepEqual(writes, [200]);
});

test('FE-C has no answers: one write per target', async () => {
    const { control, writes } = channel({ replies: false });
    await control.target(erg(200));
    await control.target(erg(200));
    await control.target(erg(210));
    assert.deepEqual(writes, [200, 210]);
});

test('withTimeout gives up on a write that never ends', async () => {
    await assert.rejects(withTimeout(new Promise(() => {}), 5), /timed out/);
    assert.equal(await withTimeout(Promise.resolve(3), 5), 3);
});

// --- the log and the recorder ------------------------------------------------

const quiet = /** @type {any} */ ({ dispatch: () => {} });

test('a full recording keeps the newest packets, in order, and says how many are gone', () => {
    let t = 0;
    const log = createBleLog({ xf: quiet, now: () => t, packetLimit: 3 });
    log.startRecording();
    for (t = 1; t <= 5; t++) log.packet('ble:controllable', '2ad2', Uint8Array.of(t));
    const rec = log.stopRecording();
    assert.deepEqual(rec.packets.map(p => p.hex), ['03', '04', '05']);
    assert.equal(rec.dropped, 2);
    assert.equal(log.packetCount(), 3);
});

test('the last packets are kept without recording, sent ones marked, per sensor', () => {
    const log = createBleLog({ xf: quiet, now: () => 9, recentLimit: 2 });
    log.packet('ble:heartRateMonitor', '2a37', Uint8Array.of(0, 60));
    log.packet('ble:controllable', '2ad2', Uint8Array.of(1));
    log.packet('ble:controllable', '2ad9', Uint8Array.of(5, 200, 0), 'out');
    assert.deepEqual(log.recent('ble:controllable'), [
        { t: 9, id: 'ble:controllable', char: '2ad2', hex: '01' },
        { t: 9, id: 'ble:controllable', char: '2ad9', hex: '05c800', dir: 'out' },
    ]);
    assert.equal(log.recent('ble:heartRateMonitor').length, 1);
    assert.equal(log.recordingData().packets.length, 0);
});
