/**
 * @jest-environment jsdom
 */
const mockSpawn = jest.fn(() => null);
jest.mock('../../src/workers/spawn-crypto-worker.js', () => ({
    spawnCryptoWorker: (...a) => mockSpawn(...a),
}));

const { encryptSecretKeyAsync, decryptSecretKeyAsync, fitToSamplesAsync } = require('../../src/workers/crypto-client.js');
const { Nip49Error } = require('../../src/daft-protocol/nip49.ts');
const { fit } = require('../../src/fit/fit.js');

function fakeWorker(handler) {
    const listeners = new Map();
    const w = {
        terminated: 0,
        posted: [],
        addEventListener(type, fn) {
            if(!listeners.has(type)) listeners.set(type, new Set());
            listeners.get(type).add(fn);
        },
        removeEventListener(type, fn) {
            listeners.get(type)?.delete(fn);
        },
        emit(type, ev) {
            for(const fn of [...(listeners.get(type) ?? [])]) fn(ev);
        },
        postMessage(msg, transfer) {
            this.posted.push({ msg, transfer });
            queueMicrotask(() => handler(w, msg));
        },
        terminate() {
            this.terminated++;
        },
    };
    return w;
}

describe('crypto-client worker offload', () => {
    beforeEach(() => { mockSpawn.mockReset(); mockSpawn.mockReturnValue(null); });

    test('offloads encrypt to worker and terminates it on completion', async () => {
        const w = fakeWorker((worker, msg) => {
            expect(msg.op).toBe('nip49:encrypt');
            worker.emit('message', { data: { id: msg.id, ok: true, result: 'ncryptsec1mock' } });
        });
        mockSpawn.mockReturnValue(w);
        const out = await encryptSecretKeyAsync(new Uint8Array(32).fill(7), 'passphrase123', 16);
        expect(out).toBe('ncryptsec1mock');
        expect(w.terminated).toBe(1);
    });

    test('reconstructs Nip49Error across worker boundary and terminates on error', async () => {
        const w = fakeWorker((worker, msg) => {
            worker.emit('message', {
                data: {
                    id: msg.id,
                    ok: false,
                    error: { name: 'Nip49Error', code: 'UNSUPPORTED_LOG_N', message: 'too big' },
                },
            });
        });
        mockSpawn.mockReturnValue(w);
        await expect(decryptSecretKeyAsync('ncryptsec1abc', 'pw', { maxLogN: 18 }))
            .rejects.toMatchObject({ name: 'Nip49Error', code: 'UNSUPPORTED_LOG_N', message: 'too big' });
        expect(w.terminated).toBe(1);
    });

    test('cleans up worker on runtime ErrorEvent and supports inline fitToSamplesAsync fallback', async () => {
        const w = fakeWorker((worker) => {
            worker.emit('error', { message: 'worker crashed' });
        });
        mockSpawn.mockReturnValue(w);
        await expect(decryptSecretKeyAsync('ncryptsec1abc', 'pw')).rejects.toThrow('worker crashed');
        expect(w.terminated).toBe(1);

        mockSpawn.mockReturnValue(null);
        const start = Date.UTC(2026, 11, 8, 9, 0, 0);
        const view = fit.localActivity.encode({
            records: [{ timestamp: start, power: 220 }, { timestamp: start + 1000, power: 230 }],
            laps: [], events: [], ftp: 250,
        });
        const decoded = await fitToSamplesAsync(view);
        expect(decoded.samples).toHaveLength(2);
        expect(decoded.samples[0].power).toBe(220);
        expect(new Nip49Error('UNSUPPORTED_LOG_N', 'x').code).toBe('UNSUPPORTED_LOG_N');
    });
});
