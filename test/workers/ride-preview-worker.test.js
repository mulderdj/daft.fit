/**
 * @jest-environment jsdom
 */
// A feed's ride thumbnails are read in the worker (ridePreviewAsync): the
// same preview as reading the ride on the page, there or inline.
const mockSpawn = jest.fn(() => null);
jest.mock('../../src/workers/spawn-crypto-worker.js', () => ({
    spawnCryptoWorker: (...a) => mockSpawn(...a),
}));

const { ridePreviewAsync } = require('../../src/workers/crypto-client.js');
const { ridePreview } = require('../../src/training/ride-preview.js');
const { readRide } = require('../../src/training/fit-records.js');
const { fit } = require('../../src/fit/fit.js');

const start = Date.UTC(2026, 11, 8, 9, 0, 0);
const rideView = (gps = true) => fit.localActivity.encode({
    records: Array.from({length: 400}, (_, i) => ({
        timestamp: start + i * 1000, power: 150 + (i % 60), heart_rate: 130 + (i % 20), cadence: 88, speed: 8, distance: i * 8, altitude: 20 + (i % 50),
        ...(gps ? {position_lat: 52.09 + i * 1e-4, position_long: 5.12 + i * 1e-4} : {}),
    })),
    laps: [], events: [], ftp: 250,
});

// the worker module, run here: its message handler and what it posts back
function workerHarness() {
    let onMessage = null;
    const posted = [];
    global.self = {addEventListener: (type, fn) => { if(type === 'message') onMessage = fn; }, postMessage: (msg) => posted.push(msg)};
    jest.isolateModules(() => { require('../../src/workers/crypto-worker.js'); });
    return {send: (msg) => onMessage({data: msg}), posted};
}

afterEach(() => { delete global.self; mockSpawn.mockReset(); });

test('inline (no worker): the same preview as from the ride read on the page', async () => {
    for(const gps of [true, false]) {
        const view = rideView(gps);
        const expected = ridePreview(readRide(view).samples);
        expect(expected).not.toBeNull();
        expect(await ridePreviewAsync(view)).toEqual(expected);
    }
});

test('in the worker: the same preview, posted back for its id', () => {
    const view = rideView();
    const bytes = new Uint8Array(view.buffer, view.byteOffset, view.byteLength).slice();
    const w = workerHarness();
    w.send({id: 7, op: 'fit:preview', bytes});
    expect(w.posted).toEqual([{id: 7, ok: true, result: ridePreview(readRide(view).samples)}]);
});

test('a file without samples: no preview, as before', async () => {
    const empty = fit.localActivity.encode({records: [], laps: [], events: [], ftp: 250});
    expect(await ridePreviewAsync(empty)).toBeNull();
});
