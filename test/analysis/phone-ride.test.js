// Phase 4 Batch 4: the ride page on a computer, for rides copied from the
// rider's phone: their summary and their checked file from the read-only copy.
import { generateSecretKey, getPublicKey } from 'nostr-tools/pure';
import { createPairedPhoneStore, createReplicaStore, memoryKeyValue } from '../../src/daft-backend/device-sync.js';
import { sha256Hex } from '../../src/daft-protocol/blob-sync.ts';
import { phoneRideFile, phoneRideSummary, PHONE_REASONS } from '../../src/views/analysis/phone-ride.js';
import { readRide } from '../../src/training/fit-records.js';
import { fit } from '../../src/fit/fit.js';

const T = Date.UTC(2026, 11, 3, 7, 0, 0);
const rider = getPublicKey(generateSecretKey());
const device = getPublicKey(generateSecretKey());

/** a .fit the app writes: 1 s records with power, heart rate and cadence */
function rideFile(seconds = 600) {
    const records = Array.from({length: seconds}, (_, i) => ({timestamp: T + i * 1000, power: 180 + (i % 60), cadence: 88, speed: 9, heart_rate: 128 + (i % 20), distance: i * 9}));
    const view = fit.localActivity.encode({records, laps: [{start_time: T, timestamp: T + (seconds - 1) * 1000}], events: [], ftp: 260});
    return new Uint8Array(view.buffer, view.byteOffset, view.byteLength).slice();
}

async function computer({rides = ['p1', 'p2'], tombstones = []} = {}) {
    const m = new Map();
    const phones = createPairedPhoneStore({getItem: k => m.get(k) ?? null, setItem: (k, v) => m.set(k, v), removeItem: k => m.delete(k)});
    phones.save({rider, device, name: 'Laptop', scope: 'read', cursor: 1});
    const kv = memoryKeyValue();
    const replica = createReplicaStore({kv});
    await replica.apply(rider, {type: 'changes', rider, cursor: 5, collections: {rides: {
        records: rides.map(id => ({id, updatedAt: 5, data: {name: `Ride ${id}`, start: T, duration: 600, sport: 'cycling'}})),
        tombstones: tombstones.map(id => ({id, deletedAt: 5})),
    }}});
    return {stores: {phones, replica}, replica, kv};
}

describe('rides copied from the phone, on the ride page', () => {
    test('a fetched file goes into the ride analysis: second-by-second power, heart rate and cadence', async () => {
        const c = await computer();
        const bytes = rideFile(600);
        await c.replica.putRideFile(rider, 'p1', {sha256: sha256Hex(bytes), bytes});

        expect(await phoneRideSummary('p1', c.stores)).toMatchObject({id: 'p1', name: 'Ride p1', duration: 600});
        const out = await phoneRideFile('p1', c.stores);
        expect(out.view).toBeInstanceOf(DataView);
        const ride = readRide(out.view);
        expect(ride.samples).toHaveLength(600);
        expect(ride.samples[30]).toMatchObject({t: 30, power: 210, heartRate: 138, cadence: 88});
        expect(ride.start).toBe(T);
    });

    test('a phone ride whose file isn\'t here yet: phone-missing, in plain words', async () => {
        const c = await computer();
        expect(await phoneRideFile('p2', c.stores)).toEqual({reason: 'phone-missing', message: PHONE_REASONS['phone-missing']});
    });

    test('a ride deleted on the phone: phone-deleted, and its file is gone', async () => {
        const c = await computer();
        const bytes = rideFile(60);
        await c.replica.putRideFile(rider, 'p1', {sha256: sha256Hex(bytes), bytes});
        await c.replica.apply(rider, {type: 'changes', rider, cursor: 9, collections: {rides: {records: [], tombstones: [{id: 'p1', deletedAt: 9}]}}});
        expect(await phoneRideFile('p1', c.stores)).toEqual({reason: 'phone-deleted', message: PHONE_REASONS['phone-deleted']});
        expect(await phoneRideSummary('p1', c.stores)).toBeNull();
    });

    test('a damaged stored file is never read; it counts as not here', async () => {
        const c = await computer();
        const bytes = rideFile(60);
        await c.replica.putRideFile(rider, 'p1', {sha256: sha256Hex(bytes), bytes});
        const rec = await c.kv.get(`${rider}:file:p1`);
        rec.bytes[40] ^= 0xff;
        await c.kv.set(`${rider}:file:p1`, rec);
        expect(await phoneRideFile('p1', c.stores)).toMatchObject({reason: 'phone-missing'});
    });

    test('a ride no connected phone knows: null, so the page keeps its own reason', async () => {
        const c = await computer();
        expect(await phoneRideFile('elsewhere', c.stores)).toBeNull();
        expect(await phoneRideSummary('elsewhere', c.stores)).toBeNull();
        const none = {phones: {list: () => []}, replica: c.replica};
        expect(await phoneRideFile('p1', none)).toBeNull();
    });

    test('plain language', () => {
        for(const text of Object.values(PHONE_REASONS)) {
            expect(text).not.toMatch(/sha|hash|blob|replica|\.fit|tombstone|nostr|key/i);
            expect(text).toMatch(/\.$/);
        }
    });
});
