import 'fake-indexeddb/auto';
import test from 'node:test';
import { createRequire } from 'node:module';
import { crc32, deflateRawSync } from 'node:zlib';
import assert from 'node:assert/strict';
import { idb as sharedIdb, createIdbManager, DEFAULT_STORES } from '../src/storage/idb.js';
import { webCryptoSealer } from '../src/storage/key-vault.js';
import { createConnectorVault, assertNoPlaintextSecrets } from '../src/connectors/vault.js';
import { upsertWellnessDay, getWellnessDays } from '../src/connectors/wellness-store.js';
import { createConnectorSync } from '../src/connectors/index.js';
import { encodeBase64Utf8, parseZwoLite, writeZwoLite } from '../src/connectors/intervals.js';
import { history } from '../src/training/history.js';
import { fit } from '../src/fit/fit.js';
import { rideSummary } from '../src/training/summary.js';
import { createReplicaStore, memoryKeyValue } from '../src/daft-backend/device-sync.js';
import { createPhoneDataSource } from '../src/daft-backend/phone-data.js';
import { extractFitPayload } from '../src/connectors/garmin.js';
import { connectorFetch } from '../src/connectors/transport.js';

const require = createRequire(import.meta.url);

function createMemoryStorage() {
    const map = new Map();
    return {
        map,
        getItem: (k) => (map.has(k) ? map.get(k) : null),
        setItem: (k, v) => { map.set(k, String(v)); },
        removeItem: (k) => { map.delete(k); },
    };
}

function makeFakeJwt(expSeconds) {
    const header = encodeBase64Utf8(JSON.stringify({ alg: 'HS256', typ: 'JWT' })).replace(/=+$/, '');
    const payload = encodeBase64Utf8(JSON.stringify({ sub: 'athlete-test', exp: expSeconds })).replace(/=+$/, '');
    return `${header}.${payload}.sig`;
}

function encodeTestFitBytes({ startMs, durationSec, watts, hr = 148, cadence = 90, ftp = 260 }) {
    const records = Array.from({ length: durationSec }, (_, i) => ({
        timestamp: startMs + i * 1000,
        power: watts,
        heart_rate: hr,
        cadence,
        speed: 9.5,
        distance: (i + 1) * 9.5,
    }));
    const view = fit.localActivity.encode({ records, laps: [], events: [], ftp });
    return new Uint8Array(view.buffer, view.byteOffset, view.byteLength);
}

const SAMPLE_ZWO = `<workout_file><author>Test</author><name>Sweet Spot 2x15</name><workout><SteadyState Duration="900" Power="0.9"/><SteadyState Duration="300" Power="0.55"/><SteadyState Duration="900" Power="0.9"/></workout></workout_file>`;
const UPDATED_ZWO = `<workout_file><author>Test</author><name>VO2max 5x4</name><workout><IntervalsT Repeat="5" OnDuration="240" OffDuration="180" OnPower="1.15" OffPower="0.5"/></workout></workout_file>`;

let dbSeq = 0;
async function openIsolatedDb() {
    const mgr = createIdbManager();
    await mgr.start(`connector-spec-${++dbSeq}`, 8, DEFAULT_STORES);
    return mgr;
}

async function resetSharedHistoryDb() {
    history.clearIgnoredMemory();
    await sharedIdb.start(`shared-history-connector-${++dbSeq}`, 8, DEFAULT_STORES);
    history.connect({
        parseWorkout: parseZwoLite,
        toZwo: writeZwoLite,
        thresholds: () => ({ cycling: 172, running: 178 }),
    });
    return sharedIdb;
}

test('connector vault seals credentials before storage and never persists plaintext keys', async () => {
    const storage = createMemoryStorage();
    const sealer = webCryptoSealer();
    const vault = createConnectorVault({ storage, sealers: [sealer] });

    const mockGarminKey = 'mock-garmin-personal-key-fixture-9999';
    const mockJwt = makeFakeJwt(Math.floor(Date.now() / 1000) + 7200);

    await vault.saveCredentials(
        'garmin',
        { apiKey: mockGarminKey, token: mockJwt, tokenExp: 1999999999 },
        { expiresOn: '2027-03-01' },
    );

    for (const raw of storage.map.values()) {
        assert.equal(raw.includes(mockGarminKey), false, 'API key must never appear in storage');
        assert.equal(raw.includes(mockJwt), false, 'Bearer JWT must never appear in storage');
        assertNoPlaintextSecrets(JSON.parse(raw), { apiKey: mockGarminKey, token: mockJwt });
    }

    vault.clearMemoryCache();
    const opened = await vault.openCredentials('garmin');
    assert.equal(opened?.apiKey, mockGarminKey);
    assert.equal(opened?.token, mockJwt);
    assert.equal(vault.getMeta('garmin')?.expiresOn, '2027-03-01');

    vault.wipeCredentials('garmin');
    assert.equal(vault.getMeta('garmin'), null);
    assert.equal(await vault.openCredentials('garmin'), null);
});

test('daily wellness in IndexedDB is keyed by (rider, date) with strict manual > Garmin > intervals.icu precedence', async () => {
    const idb = await openIsolatedDb();
    const day = '2026-12-05';

    // 1. intervals.icu arrives first across all 7 wellness metrics
    await upsertWellnessDay({
        rider: 'rider-a',
        day,
        source: 'intervals',
        metrics: { hrv: 52, restingHR: 51, sleep: 7.0, bodyBattery: 70, stress: 34, spo2: 96.4, weight: 72.8 },
        idb,
    });

    // 2. Manual entry sets weight, HRV, and restingHR
    await upsertWellnessDay({
        rider: 'rider-a',
        day,
        source: 'manual',
        metrics: { weight: 71.5, HRV: 66, restingHR: 47 },
        idb,
    });

    // 3. Garmin pulls HRV, restingHr, sleep, Body Battery, stress, weight (without spo2)
    await upsertWellnessDay({
        rider: 'rider-a',
        day,
        source: 'garmin',
        metrics: { hrv: 61, restingHr: 49, sleepSeconds: 28800, sleepScore: 86, bodyBattery: 88, stress: 22, weight: 73.1 },
        idb,
    });

    // 4. Subsequent intervals.icu pull tries to overwrite manual + Garmin fields
    await upsertWellnessDay({
        rider: 'rider-a',
        day,
        source: 'intervals',
        metrics: { hrv: 44, restingHR: 55, sleepSeconds: 20000, bodyBattery: 60, stress: 49, weight: 74.0, spo2: 97.1 },
        idb,
    });

    // Separate rider on the same date stays completely isolated
    await upsertWellnessDay({
        rider: 'rider-b',
        day,
        source: 'garmin',
        metrics: { hrv: 79, weight: 63.2 },
        idb,
    });

    const riderADays = await getWellnessDays({ rider: 'rider-a', idb });
    assert.equal(riderADays.length, 1);
    const rec = riderADays[0];
    assert.equal(rec.id, `rider-a:${day}`);
    assert.equal(rec.weight, 71.5, 'manual weight must beat Garmin and intervals.icu');
    assert.equal(rec.hrv, 66, 'manual HRV must beat Garmin and intervals.icu');
    assert.equal(rec.restingHr, 47, 'manual restingHr must beat Garmin and intervals.icu');
    assert.equal(rec.restingHR, 47);
    assert.equal(rec.sleepSeconds, 28800, 'Garmin sleep must beat intervals.icu');
    assert.equal(rec.sleep, 28800);
    assert.equal(rec.sleepScore, 86);
    assert.equal(rec.bodyBattery, 88, 'Garmin Body Battery must beat intervals.icu');
    assert.equal(rec.stress, 22, 'Garmin stress must beat intervals.icu');
    assert.equal(rec.spo2, 97.1, 'intervals.icu SpO2 updates when neither manual nor Garmin set SpO2');

    const riderBDays = await getWellnessDays({ rider: 'rider-b', idb });
    assert.equal(riderBDays.length, 1);
    assert.equal(riderBDays[0].id, `rider-b:${day}`);
    assert.equal(riderBDays[0].hrv, 79);
    assert.equal(riderBDays[0].weight, 63.2);
});

test('two-way intervals.icu workout sync handles create, remote edits, local edits, completions, and deletions deterministically', async () => {
    const idb = await resetSharedHistoryDb();
    const storage = createMemoryStorage();
    const sealer = webCryptoSealer();
    let clock = Date.parse('2026-12-06T12:00:00Z');

    /** @type {Map<string, any>} */
    const remoteEvents = new Map();
    let nextEventId = 500;

    remoteEvents.set('500', {
        id: 500,
        name: 'Sweet Spot 2x15',
        category: 'WORKOUT',
        type: 'Ride',
        start_date_local: '2026-12-08T00:00:00',
        updated: '2026-12-06T10:00:00Z',
        workout_file_base64: encodeBase64Utf8(SAMPLE_ZWO),
        paired_activity_id: null,
    });

    const remoteActivities = [
        {
            id: 'i9001',
            type: 'Ride',
            name: 'Morning Sweet Spot',
            start_date: '2026-12-06T08:00:00Z',
            start_date_local: '2026-12-06T09:00:00',
            moving_time: 3600,
            icu_training_load: 78,
            icu_weighted_avg_watts: 245,
            icu_average_watts: 232,
            average_heartrate: 148,
            icu_ftp: 260,
        },
    ];

    const localWorkout = parseZwoLite(SAMPLE_ZWO);
    localWorkout.id = 'w-local-1';
    localWorkout.meta = { ...localWorkout.meta, name: 'Threshold 3x10' };
    await idb.put('plan', {
        id: 'local-plan-1',
        day: '2026-12-09',
        name: 'Threshold 3x10',
        workout: localWorkout,
        zwo: writeZwoLite(localWorkout),
        origin: 'daftfit',
        rideId: null,
        deleted: false,
        dirty: true,
        updatedAt: clock - 60_000,
    });

    const mockFetch = async (url, init = {}) => {
        const u = new URL(String(url));
        const method = (init.method || 'GET').toUpperCase();
        if (u.pathname.endsWith('/wellness')) {
            return new Response(JSON.stringify([{ id: '2026-12-06', hrv: 58, restingHR: 49, spO2: 98 }]), { status: 200 });
        }
        if (u.pathname.endsWith('/activities')) {
            return new Response(JSON.stringify(remoteActivities), { status: 200 });
        }
        if (u.pathname.includes('/power-curve')) {
            return new Response(JSON.stringify({ secs: [5, 60, 300, 1200], watts: [720, 410, 320, 275] }), { status: 200 });
        }
        if (u.pathname.endsWith('/events') && method === 'GET') {
            return new Response(JSON.stringify([...remoteEvents.values()]), { status: 200 });
        }
        if (u.pathname.endsWith('/events') && method === 'POST') {
            const body = JSON.parse(String(init.body));
            const existing = [...remoteEvents.values()].find((e) => e.uid === body.uid || e.external_id === body.external_id);
            const id = existing ? existing.id : ++nextEventId;
            const saved = { ...body, id, updated: new Date(clock).toISOString() };
            remoteEvents.set(String(id), saved);
            return new Response(JSON.stringify(saved), { status: 200 });
        }
        if (u.pathname.includes('/events/') && method === 'PUT') {
            const evId = decodeURIComponent(u.pathname.split('/events/')[1]);
            const body = JSON.parse(String(init.body));
            const saved = { ...(remoteEvents.get(evId) ?? {}), ...body, id: Number(evId), updated: new Date(clock).toISOString() };
            remoteEvents.set(evId, saved);
            return new Response(JSON.stringify(saved), { status: 200 });
        }
        if (u.pathname.includes('/events/') && method === 'DELETE') {
            const evId = decodeURIComponent(u.pathname.split('/events/')[1]);
            remoteEvents.delete(evId);
            return new Response(null, { status: 204 });
        }
        return new Response('Not found', { status: 404 });
    };

    const sync = createConnectorSync({
        storage,
        sealers: [sealer],
        idb,
        history,
        riders: /** @type {any} */ ({ current: () => ({ id: 'default' }), key: (k) => k }),
        xf: /** @type {any} */ ({ dispatch: () => {} }),
        fetch: mockFetch,
        now: () => clock,
        minSyncIntervalMs: 0,
    });

    await sync.connectIntervals({ apiKey: 'mock-icu-key-fixture-1234', athleteId: 'i4242' });

    let plans = await history.planEntries();
    assert.equal(plans.length, 2);
    const pushedLocal = plans.find((p) => p.id === 'local-plan-1');
    assert.equal(pushedLocal?.externalId, 'daftfit:local-plan-1');
    assert.equal(pushedLocal?.intervalsEventId, '501');

    // Remote coach edits event 500 on intervals.icu (newer timestamp wins)
    clock += 120_000;
    remoteEvents.set('500', {
        ...remoteEvents.get('500'),
        name: 'VO2max 5x4',
        start_date_local: '2026-12-10T00:00:00',
        workout_file_base64: encodeBase64Utf8(UPDATED_ZWO),
        updated: new Date(clock + 5000).toISOString(),
    });
    await sync.syncIntervals({ manual: true });

    plans = await history.planEntries();
    const updatedPulled = plans.find((p) => p.id === 'icu-ev-500');
    assert.equal(updatedPulled?.name, 'VO2max 5x4');
    assert.equal(updatedPulled?.day, '2026-12-10');
    assert.equal(updatedPulled?.workout?.intervals?.[0]?.steps?.length, 10, '5x on/off intervals decoded');

    // Local edit + completion link on local-plan-1 pushes PUT to intervals.icu
    clock += 120_000;
    await idb.put('plan', {
        ...(await idb.get('plan', 'local-plan-1')),
        day: '2026-12-06',
        rideId: 'icu-i9001',
        dirty: true,
        updatedAt: clock,
    });
    await sync.syncIntervals({ manual: true });
    assert.equal(remoteEvents.get('501')?.start_date_local, '2026-12-06T00:00:00');
    assert.equal(remoteEvents.get('501')?.paired_activity_id, 'i9001');

    // Local deletion deletes event 501 on intervals.icu; remote deletion of 500 tombstones local icu-ev-500
    clock += 120_000;
    await history.removePlanEntry('local-plan-1');
    remoteEvents.delete('500');
    await sync.syncIntervals({ manual: true });

    assert.equal(remoteEvents.has('501'), false, 'local deletion propagated to intervals.icu');
    assert.equal((await history.planEntries()).length, 0, 'remote deletion removed local entry');
    assert.equal((await history.summaries()).length, 1, 'completed ride never duplicated');
});

test('deletion isolation: deleting a synced external ride adds to ignoredExternalIds, suppresses re-import, and never pollutes daftfit-replica tombstones', async () => {
    const idb = await resetSharedHistoryDb();
    const storage = createMemoryStorage();
    const sealer = webCryptoSealer();
    const clock = Date.parse('2026-12-06T14:00:00Z');
    const riderPubkey = 'a'.repeat(64);

    // Local trainer ride + paired replica store
    await history.saveSummary({
        version: 4,
        id: 'local-ride-1',
        day: '2026-12-04',
        start: Date.parse('2026-12-04T17:00:00Z'),
        duration: 2700,
        tss: 55,
        zoneSeconds: Array(7).fill(0),
        best: {},
    });

    const replicaKv = memoryKeyValue();
    const replica = createReplicaStore({ kv: replicaKv });
    const phoneSource = createPhoneDataSource({
        rider: () => riderPubkey,
        kv: memoryKeyValue(),
        now: () => clock,
        read: {
            rides: () => history.replicaSyncRides(),
            workouts: async () => [],
            plan: async () => [],
            ratings: async () => [],
            profile: async () => ({ ftp: 260, weight: 72 }),
        },
    });

    const mockGarminJwt = makeFakeJwt(Math.floor(clock / 1000) + 7200);
    const mockFetch = async (url) => {
        const u = new URL(String(url));
        if (u.pathname.endsWith('/token')) {
            return new Response(mockGarminJwt, { status: 200 });
        }
        if (u.pathname.includes('/activities/search/activities')) {
            return new Response(JSON.stringify([
                {
                    activityId: 77001,
                    activityName: 'Garmin Outdoor Loop',
                    activityType: { typeKey: 'road_biking' },
                    startTimeGMT: '2026-12-05 09:00:00',
                    startTimeLocal: '2026-12-05 10:00:00',
                    movingDuration: 3600,
                    avgPower: 230,
                    normPower: 242,
                    trainingStressScore: 74,
                },
            ]), { status: 200 });
        }
        return new Response(JSON.stringify({ data: [] }), { status: 200 });
    };

    const sync = createConnectorSync({
        storage,
        sealers: [sealer],
        idb,
        history,
        riders: /** @type {any} */ ({ current: () => ({ id: 'default' }), key: (k) => k }),
        xf: /** @type {any} */ ({ dispatch: () => {} }),
        fetch: mockFetch,
        now: () => clock,
        minSyncIntervalMs: 0,
    });

    await sync.connectGarmin({ apiKey: 'mock-garmin-delete-isolation-key', expiresOn: '2027-06-01' });
    assert.deepEqual((await history.summaries()).map((s) => s.id), ['local-ride-1', 'garmin-77001']);

    // Phone sync collects rides BEFORE and AFTER deleting garmin-77001
    const snap1 = await phoneSource.collect(['rides']);
    assert.deepEqual(snap1.data.rides.records.map((r) => r.id), ['local-ride-1'], 'external Garmin rides excluded from phone replica source');

    // Delete synced Garmin ride locally
    await history.deleteRide('garmin-77001');
    const ignored = await history.ignoredExternalIds();
    assert.equal(ignored.has('garmin-77001'), true);
    assert.equal(ignored.has('77001'), true);

    // Subsequent Garmin pull must skip the deleted external ride
    const resync = await sync.syncGarmin({ manual: true });
    assert.equal(resync.activitiesImported, 0);
    assert.equal(resync.activitiesIgnored, 1);
    assert.deepEqual((await history.summaries()).map((s) => s.id), ['local-ride-1']);

    // Verify zero tombstones leaked into phone-sync or daftfit-replica
    const snap2 = await phoneSource.collect(['rides']);
    assert.deepEqual(snap2.data.rides.tombstones, []);
    assert.equal(await replica.view.isDeleted(riderPubkey, 'rides', 'garmin-77001'), false);
});

test('>=80% overlap deduplication enforces raw telemetry priority (local trainer .fit > Garmin .fit > intervals.icu) while preserving notes, RPE, and plan links', async () => {
    const idb = await resetSharedHistoryDb();
    const storage = createMemoryStorage();
    const sealer = webCryptoSealer();
    const clock = Date.parse('2026-12-06T16:00:00Z');
    const baseStart = Date.parse('2026-12-06T08:00:00Z');

    // 1. Seed a planned workout for 2026-12-06 initially linked to the intervals.icu copy
    const planned = await history.addPlanEntry('2026-12-06', parseZwoLite(SAMPLE_ZWO));

    //Garmin .fit payload: 1800s at 255W; Local trainer .fit payload: 1800s at 272W
    // intervals.icu activity: 1950s starting 2 min earlier (1800 / 1800 = 100% >= 80% overlap of shorter!) at 238W
    const garminFitBytes = encodeTestFitBytes({ startMs: baseStart, durationSec: 1800, watts: 255, hr: 152, ftp: 260 });
    const localFitBytes = encodeTestFitBytes({ startMs: baseStart + 30_000, durationSec: 1740, watts: 272, hr: 155, ftp: 260 });
    // Overlap between [baseStart+30s, baseStart+1770s] (1740s) and [baseStart-120s, baseStart+1830s] (1950s) is 1740s = 100%;
    // Overlap between [baseStart+30s, baseStart+1770s] (1740s) and [baseStart, baseStart+1800s] (1800s) is 1740s = 100%;
    // Also test an 83% overlap head-unit offset on Garmin activity summary: [baseStart - 240s, baseStart + 1560s] -> overlap with [baseStart+30s, baseStart+1770s] is 1530 / 1740 = 87.9% (>= 80%!)

    const mockGarminJwt = makeFakeJwt(Math.floor(clock / 1000) + 7200);
    const mockFetch = async (url) => {
        const u = new URL(String(url));
        if (u.hostname.includes('garmin.com')) {
            if (u.pathname.endsWith('/token')) return new Response(mockGarminJwt, { status: 200 });
            if (u.pathname.includes('/activities/search/activities')) {
                return new Response(JSON.stringify([
                    {
                        activityId: 8801,
                        activityName: 'Garmin Edge Recording',
                        activityType: { typeKey: 'indoor_cycling' },
                        startTimeGMT: new Date(baseStart).toISOString(),
                        startTimeLocal: '2026-12-06 09:00:00',
                        movingDuration: 1800,
                        avgPower: 250,
                        normPower: 255,
                        trainingStressScore: 48,
                    },
                ]), { status: 200 });
            }
            if (u.pathname.includes('/download-service/files/activity/8801')) {
                return new Response(garminFitBytes, { status: 200 });
            }
            return new Response(JSON.stringify({ data: [] }), { status: 200 });
        }
        // intervals.icu responses
        if (u.pathname.endsWith('/wellness')) return new Response(JSON.stringify([]), { status: 200 });
        if (u.pathname.endsWith('/activities')) {
            return new Response(JSON.stringify([
                {
                    id: 'i5501',
                    type: 'VirtualRide',
                    name: 'Intervals Synced Ride',
                    description: 'Strong second interval block, slight right calf tightness.',
                    icu_rpe: 8,
                    start_date: new Date(baseStart - 120_000).toISOString(),
                    start_date_local: '2026-12-06T08:58:00',
                    moving_time: 1950,
                    icu_training_load: 44,
                    icu_weighted_avg_watts: 238,
                    icu_average_watts: 235,
                    average_heartrate: 150,
                    icu_ftp: 260,
                },
            ]), { status: 200 });
        }
        if (u.pathname.includes('/power-curve')) {
            return new Response(JSON.stringify({ secs: [5, 60, 300], watts: [240, 238, 236] }), { status: 200 });
        }
        if (u.pathname.endsWith('/events')) return new Response(JSON.stringify([]), { status: 200 });
        return new Response('Not found', { status: 404 });
    };

    const sync = createConnectorSync({
        storage,
        sealers: [sealer],
        idb,
        history,
        riders: /** @type {any} */ ({ current: () => ({ id: 'default' }), key: (k) => k }),
        xf: /** @type {any} */ ({ dispatch: () => {} }),
        fetch: mockFetch,
        now: () => clock,
        minSyncIntervalMs: 0,
    });

    await sync.connectIntervals({ apiKey: 'mock-icu-overlap-key', athleteId: '0' });
    await history.linkRide(planned.id, 'icu-i5501');
    await history.rateRide('icu-i5501', 8);
    await history.setRideNotes('icu-i5501', 'Strong second interval block, slight right calf tightness.');

    // Pull Garmin + Garmin .fit -> Garmin .fit (255W) must beat intervals.icu (235W) while keeping notes, RPE 8, and plan link!
    await sync.connectGarmin({ apiKey: 'mock-garmin-overlap-key', syncOnConnect: false });
    await sync.syncGarmin({ manual: true });

    let list = await history.summaries();
    assert.equal(list.length, 1, 'Garmin + intervals.icu deduplicated into 1 ride');
    assert.equal(list[0].id, 'garmin-8801');
    assert.equal(list[0].telemetrySource, 'garmin-fit');
    assert.equal(list[0].avgPower, 255, 'Garmin .fit power beats intervals.icu stream/curve');
    assert.equal(list[0].rating, 8, 'RPE rating preserved from deduplicated intervals.icu copy');
    assert.equal(list[0].notes, 'Strong second interval block, slight right calf tightness.', 'notes preserved');
    assert.equal((await history.planEntries())[0].rideId, 'garmin-8801', 'plan link remapped to Garmin winner');
    assert.equal((await history.rideFile('garmin-8801')).source, 'garmin-fit');

    // Now import local trainer .fit (272W, >=80% overlap) -> local trainer .fit must beat both Garmin .fit and intervals.icu!
    const localSamples = Array.from({ length: 1740 }, () => ({ power: 272, heartRate: 155, cadence: 92 }));
    const localSum = rideSummary(localSamples, {
        id: 'local-tacx-1',
        start: baseStart + 30_000,
        name: 'Tacx ERG Session',
        workoutId: planned.workout?.id ?? null,
        ftp: 260,
        weight: 72,
    });
    await history.saveSummary(localSum);
    await idb.put('activity', {
        id: 'local-tacx-1',
        source: 'local-fit',
        blob: new Blob([new Uint8Array(localFitBytes)]),
        summary: { id: 'local-tacx-1' },
    });

    list = await history.summaries();
    assert.equal(list.length, 1, 'local trainer .fit + Garmin .fit + intervals.icu deduplicated into 1 ride');
    assert.equal(list[0].id, 'local-tacx-1');
    assert.equal(list[0].telemetrySource, 'local-fit');
    assert.equal(list[0].avgPower, 272, 'local trainer .fit raw telemetry beats Garmin .fit and intervals.icu');
    assert.equal(list[0].rating, 8, 'user RPE rating preserved on local trainer winner');
    assert.equal(list[0].notes, 'Strong second interval block, slight right calf tightness.', 'user notes preserved on local trainer winner');
    assert.equal((await history.planEntries())[0].rideId, 'local-tacx-1', 'plan completion link remapped to local trainer winner');
    assert.equal((await history.rideFile('local-tacx-1')).source, 'local-fit');
});

test('throttling, exponential 429 backoff, expiring-soon warning, and 401/403 key revocation/wipe flows', async () => {
    const idb = await resetSharedHistoryDb();
    const storage = createMemoryStorage();
    const sealer = webCryptoSealer();
    let clock = Date.parse('2026-12-06T10:00:00Z');
    const warnings = [];
    const sleepDelays = [];
    let mode = 'ok';

    const mockGarminJwt = makeFakeJwt(Math.floor(clock / 1000) + 7200);
    const mockFetch = async (url) => {
        const u = new URL(String(url));
        if (mode === '429') {
            return new Response('Too Many Requests', { status: 429 });
        }
        if (mode === '401' && u.pathname.endsWith('/token')) {
            return new Response('Unauthorized', { status: 401 });
        }
        if (u.pathname.endsWith('/token')) {
            return new Response(mockGarminJwt, { status: 200 });
        }
        if (u.pathname.includes('/hrv-service/')) {
            return new Response(JSON.stringify({ hrvSummaries: [{ calendarDate: '2026-12-06', lastNightAvg: 64 }] }), { status: 200 });
        }
        return new Response(JSON.stringify({ data: [] }), { status: 200 });
    };

    const sync = createConnectorSync({
        storage,
        sealers: [sealer],
        idb,
        history,
        riders: /** @type {any} */ ({ current: () => ({ id: 'default' }), key: (k) => k }),
        xf: /** @type {any} */ ({
            dispatch: (topic, payload) => {
                if (topic === 'connectors:warning') warnings.push(payload);
            },
        }),
        fetch: mockFetch,
        now: () => clock,
        sleep: async (ms) => { sleepDelays.push(ms); },
        minSyncIntervalMs: 60_000,
        cooldownBaseMs: 5_000,
        baseBackoffMs: 100,
        maxRetries: 3,
    });

    // Connect with key expiring in 4 days -> status is 'expiring-soon' and warning emitted
    const connectedStatus = await sync.connectGarmin({
        apiKey: 'mock-garmin-expiring-key-7777',
        expiresOn: '2026-12-10',
    });
    assert.equal(connectedStatus.state, 'expiring-soon');
    assert.equal(connectedStatus.daysRemaining, 5);
    assert.ok(warnings.some((w) => w.service === 'garmin' && w.state === 'expiring-soon'));
    assert.equal((await history.wellnessDays())[0]?.hrv, 64);

    // Background sync within minSyncIntervalMs is throttled
    clock += 10_000;
    const throttled = await sync.syncGarmin({ manual: false });
    assert.equal(throttled.skipped, 'throttled');

    // Rate limit (429): intra-request exponential backoff (100ms, 200ms) + inter-sync strike cooldown (5000ms -> 10000ms)
    mode = '429';
    sleepDelays.length = 0;
    const strike1 = await sync.syncGarmin({ manual: true });
    assert.equal(strike1.rateLimited, true);
    assert.equal(strike1.strikes, 1);
    assert.equal(strike1.cooldownMs, 5_000);
    assert.deepEqual(sleepDelays, [100, 200], 'exponential retry delays before surfacing rate-limited state');
    assert.equal(sync.getStatus().garmin.state, 'rate-limited');

    // During cooldown window, even manual sync is gated
    clock += 1_000;
    const gated = await sync.syncGarmin({ manual: true });
    assert.equal(gated.skipped, 'rate-limited');

    // After first cooldown expires, second 429 doubles inter-sync cooldown to 10_000ms
    clock += 5_000;
    const strike2 = await sync.syncGarmin({ manual: true });
    assert.equal(strike2.strikes, 2);
    assert.equal(strike2.cooldownMs, 10_000);

    // Force token renewal (advance > 2 hours past JWT exp) and return 401 -> key wiped & status 'revoked'
    clock += 3 * 3600 * 1000;
    mode = '401';
    const revokedRes = await sync.syncGarmin({ manual: true });
    assert.equal(revokedRes.revoked, true);
    assert.equal(sync.getStatus().garmin.state, 'revoked');
    assert.equal(sync.getStatus().garmin.connected, false);
    assert.equal(await sync.vault.openCredentials('garmin'), null, 'secret key wiped on 401 revocation');
    for (const raw of storage.map.values()) {
        assert.equal(raw.includes('mock-garmin-expiring-key-7777'), false);
    }
    // Previously synced wellness data remains intact after revocation and explicit Disconnect / Wipe
    assert.equal((await history.wellnessDays())[0]?.hrv, 64);
    sync.disconnectGarmin();
    assert.equal(sync.getStatus().garmin.state, 'disconnected');
    assert.equal((await history.wellnessDays())[0]?.hrv, 64);
});

// --- Garmin .fit files: download, unzip, store, backfill ---------------------

/** A one-file .zip as Garmin sends it (sizes in the central directory). */
function zipOf(name, bytes, { method = 8 } = {}) {
    const body = method === 8 ? deflateRawSync(bytes) : Buffer.from(bytes);
    const nameBytes = Buffer.from(name);
    const local = Buffer.alloc(30);
    local.writeUInt32LE(0x04034b50, 0);
    local.writeUInt16LE(20, 4);
    local.writeUInt16LE(method, 8);
    local.writeUInt32LE(crc32(bytes), 14);
    local.writeUInt32LE(body.length, 18);
    local.writeUInt32LE(bytes.length, 22);
    local.writeUInt16LE(nameBytes.length, 26);
    const central = Buffer.alloc(46);
    central.writeUInt32LE(0x02014b50, 0);
    central.writeUInt16LE(method, 10);
    central.writeUInt32LE(crc32(bytes), 16);
    central.writeUInt32LE(body.length, 20);
    central.writeUInt32LE(bytes.length, 24);
    central.writeUInt16LE(nameBytes.length, 28);
    const offset = local.length + nameBytes.length + body.length;
    const end = Buffer.alloc(22);
    end.writeUInt32LE(0x06054b50, 0);
    end.writeUInt16LE(1, 8);
    end.writeUInt16LE(1, 10);
    end.writeUInt32LE(central.length + nameBytes.length, 12);
    end.writeUInt32LE(offset, 16);
    return new Uint8Array(Buffer.concat([local, nameBytes, body, central, nameBytes, end]));
}

const T0 = Date.parse('2026-12-06T16:00:00Z');

function garminItem(id, startMs, { type = 'road_biking', duration = 600, ...extra } = {}) {
    return {
        activityId: id,
        activityName: `Garmin ${id}`,
        activityType: { typeKey: type },
        startTimeGMT: new Date(startMs).toISOString(),
        startTimeLocal: new Date(startMs).toISOString().slice(0, 19).replace('T', ' '),
        movingDuration: duration,
        ...extra,
    };
}

/** A connector on the shared history database with a fake Garmin behind it. */
async function garminSetup({ items = [], files = {}, seed = [] } = {}) {
    const idb = await resetSharedHistoryDb();
    for (const row of seed) await idb.put('externalRides', row);
    const state = { items, files, clock: T0, downloads: [], events: [] };
    const jwt = makeFakeJwt(Math.floor(T0 / 1000) + 24 * 3600);
    const sync = createConnectorSync({
        storage: createMemoryStorage(),
        sealers: [webCryptoSealer()],
        idb,
        history,
        riders: /** @type {any} */ ({ current: () => ({ id: 'default' }), key: (k) => k }),
        xf: /** @type {any} */ ({ dispatch: (topic) => state.events.push(topic) }),
        profile: () => ({ ftp: 240, weight: 70 }),
        fetch: async (url, init) => {
            const u = new URL(String(url));
            if (u.pathname.endsWith('/token')) return new Response(jwt, { status: 200 });
            if (u.pathname.includes('/activities/search/activities')) return new Response(JSON.stringify(state.items), { status: 200 });
            const m = /\/download-service\/files\/activity\/(\d+)$/.exec(u.pathname);
            if (m) {
                assert.match(init.headers.Authorization, /^Bearer /);
                state.downloads.push(m[1]);
                const file = state.files[m[1]];
                if (typeof file === 'number') return new Response('', { status: file });
                return file ? new Response(file, { status: 200 }) : new Response('', { status: 404 });
            }
            return new Response(JSON.stringify({ data: [] }), { status: 200 });
        },
        now: () => state.clock,
        sleep: async () => {},
        minSyncIntervalMs: 0,
        maxRetries: 1,
        cooldownBaseMs: 1000,
    });
    await sync.connectGarmin({ apiKey: 'mock-garmin-files-key-0001', syncOnConnect: false });
    return { idb, sync, state };
}

test('extractFitPayload: raw .fit, stored and deflated .zip; refuses anything else', async () => {
    const fitBytes = encodeTestFitBytes({ startMs: T0, durationSec: 120, watts: 200 });
    assert.deepEqual(await extractFitPayload(fitBytes), fitBytes);
    assert.deepEqual(await extractFitPayload(zipOf('1_ACTIVITY.fit', fitBytes)), fitBytes);
    assert.deepEqual(await extractFitPayload(zipOf('1_ACTIVITY.FIT', fitBytes, { method: 0 })), fitBytes);

    assert.equal(await extractFitPayload(new TextEncoder().encode('<html>Sign in to Garmin Connect</html>')), null);
    assert.equal(await extractFitPayload(zipOf('1.gpx', new TextEncoder().encode('<gpx></gpx>'))), null);
    assert.equal(await extractFitPayload(fitBytes.slice(0, fitBytes.length - 200)), null, 'a cut-off .fit is refused');
    // bytes read as UTF-8 text on the way are refused, not stored
    const mangled = new TextEncoder().encode(new TextDecoder().decode(fitBytes));
    assert.equal(await extractFitPayload(mangled), null);
    const corrupt = zipOf('1.fit', fitBytes);
    corrupt.fill(0xff, 40, 80);
    assert.equal(await extractFitPayload(corrupt), null, 'a damaged archive is refused without an unhandled error');
});

test('a sync downloads, unzips and links the .fit of every new Garmin activity', async () => {
    const start = T0 - 5 * 3600_000;
    const raw = encodeTestFitBytes({ startMs: start, durationSec: 600, watts: 255, ftp: 260 });
    const zipped = encodeTestFitBytes({ startMs: start - 86_400_000, durationSec: 900, watts: 210, ftp: 260 });
    const { idb, sync, state } = await garminSetup({
        items: [garminItem(101, start), garminItem(102, start - 86_400_000, { duration: 900 })],
        files: { 101: raw, 102: zipOf('102_ACTIVITY.fit', zipped) },
    });

    const res = await sync.syncGarmin({ manual: true });
    assert.equal(res.error, undefined);
    assert.equal(res.fitFilesStored, 2);
    assert.deepEqual(state.downloads, ['101', '102'], 'newest first');

    // the very bytes, in the store the ride page reads
    const got = await history.rideFile('garmin-102');
    assert.equal(got.source, 'garmin-fit');
    assert.deepEqual(new Uint8Array(got.view.buffer, got.view.byteOffset, got.view.byteLength), zipped);

    const list = await history.summaries();
    assert.deepEqual(list.map((s) => [s.id, s.avgPower, s.best[300], s.telemetrySource]), [
        ['garmin-102', 210, 210, 'garmin-fit'],
        ['garmin-101', 255, 255, 'garmin-fit'],
    ]);

    // the next sync keeps what came from the file and downloads nothing again
    await sync.syncGarmin({ manual: true });
    assert.equal(state.downloads.length, 2);
    assert.equal((await history.summaries())[1].best[300], 255);

    // a Garmin file is not a ride recorded here: no second summary for it
    assert.deepEqual(await history.backfill({ ftp: 240, weight: 70 }), { added: 0, skipped: [] });
    assert.deepEqual(await idb.getAll('rideSummaries'), []);
});

test('Sync Now fills in activities imported without their file, without a second entry', async () => {
    const start = T0 - 20 * 86_400_000;
    const { sync, state } = await garminSetup({
        // imported by an earlier version; older than the sync window, so not in Garmin's answer
        seed: [{
            version: 1, id: 'garmin-201', source: 'garmin', sport: 'cycling', start, day: '2026-11-16', name: 'Old loop',
            notes: 'kept', duration: 600, zoneSeconds: Array(7).fill(0), best: {}, remote: { source: 'garmin', externalId: '201' },
        }],
        files: { 201: zipOf('201.fit', encodeTestFitBytes({ startMs: start, durationSec: 600, watts: 230 })) },
    });
    assert.equal((await history.rideFile('garmin-201')).reason, 'not-on-device');
    const res = await sync.syncGarmin({ manual: true });
    assert.equal(res.fitFilesStored, 1);
    assert.ok((await history.rideFile('garmin-201')).view);
    const list = await history.summaries();
    assert.equal(list.length, 1);
    assert.deepEqual([list[0].name, list[0].notes, list[0].day, list[0].avgPower], ['Old loop', 'kept', '2026-11-16', 230]);
    assert.deepEqual(state.downloads, ['201']);
});

test('opening an activity downloads its missing file once, and says why when it cannot', async () => {
    const start = T0 - 3600_000;
    const row = (n) => ({ version: 1, id: `garmin-${n}`, source: 'garmin', sport: 'cycling', start: start - n * 86_400_000, day: '2026-12-01', name: 'Loop', duration: 600, best: {}, zoneSeconds: Array(7).fill(0) });
    const { sync, state } = await garminSetup({
        seed: [row(1), row(2), row(3), row(4)],
        files: { 1: encodeTestFitBytes({ startMs: start - 86_400_000, durationSec: 600, watts: 222 }), 3: 429, 4: 500 },
    });
    const [a, b] = await Promise.all([sync.ensureRideFile('garmin-1'), sync.ensureRideFile('garmin-1')]);
    assert.deepEqual([a, b], [{ stored: true }, { stored: true }]);
    assert.deepEqual(state.downloads, ['1']);
    assert.ok((await history.rideFile('garmin-1')).view);

    assert.deepEqual(await sync.ensureRideFile('garmin-2'), { reason: 'garmin-no-file' });
    assert.deepEqual(await sync.ensureRideFile('garmin-4'), { reason: 'garmin-failed' });
    assert.deepEqual(await sync.ensureRideFile('icu-9'), { reason: 'not-garmin' });
    assert.deepEqual(await sync.ensureRideFile('garmin-3'), { reason: 'garmin-rate-limited' });
    const before = state.downloads.length;
    assert.deepEqual(await sync.ensureRideFile('garmin-4'), { reason: 'garmin-rate-limited' }, 'no request while Garmin asked to wait');
    assert.equal(state.downloads.length, before);
    sync.disconnectGarmin();
    assert.deepEqual(await sync.ensureRideFile('garmin-4'), { reason: 'garmin-not-connected' });
});

test('a 429 halfway keeps the files already stored; the next sync goes on from there', async () => {
    const start = T0 - 3600_000;
    const file = (n) => encodeTestFitBytes({ startMs: start - n * 86_400_000, durationSec: 600, watts: 200 + n });
    const { sync, state } = await garminSetup({
        items: [1, 2, 3].map((n) => garminItem(n, start - n * 86_400_000)),
        files: { 1: file(1), 2: 429, 3: file(3) },
    });
    const first = await sync.syncGarmin({ manual: true });
    assert.equal(first.rateLimited, true);
    assert.equal((await history.summaries()).length, 3);
    assert.ok((await history.rideFile('garmin-1')).view);
    state.files[2] = file(2);
    state.clock += 60_000;
    const second = await sync.syncGarmin({ manual: true });
    assert.equal(second.fitFilesStored, 2);
    assert.deepEqual(state.downloads, ['1', '2', '2', '3']);
});

test('a ride recorded here keeps its own .fit; Garmin\'s copy of it is not downloaded', async () => {
    const start = T0 - 3600_000;
    const { idb, sync, state } = await garminSetup({ items: [garminItem(301, start)], files: { 301: encodeTestFitBytes({ startMs: start, durationSec: 600, watts: 180 }) } });
    const own = encodeTestFitBytes({ startMs: start, durationSec: 600, watts: 265 });
    await history.saveSummary(rideSummary(Array.from({ length: 600 }, () => ({ power: 265, heartRate: 150, cadence: 90 })), { id: 'own-1', start, name: 'ERG', ftp: 260, weight: 70 }));
    await idb.put('activity', { id: 'own-1', blob: new Blob([own]), summary: { id: 'own-1' } });
    await sync.syncGarmin({ manual: true });
    assert.deepEqual(state.downloads, []);
    const got = await history.rideFile('own-1');
    assert.deepEqual(new Uint8Array(got.view.buffer), own);
    assert.deepEqual((await history.summaries()).map((s) => [s.id, s.avgPower]), [['own-1', 265]]);
});

test('a run gets its pace figures from the file, never a load from running power and the cycling FTP', async () => {
    const start = T0 - 3600_000;
    const { sync } = await garminSetup({
        items: [garminItem(401, start, { type: 'running', averageHR: 151 })],
        files: { 401: encodeTestFitBytes({ startMs: start, durationSec: 600, watts: 310 }) },
    });
    await sync.syncGarmin({ manual: true });
    const [run] = await history.summaries();
    assert.equal(run.sport, 'run');
    assert.equal(run.rawTss, null);
    assert.equal(run.avgPower, null);
    assert.equal(run.best[300], null);
    assert.ok(run.ngp > 0 && run.gapSpeed > 0 && run.bestGap[300] > 0);
    assert.ok(run.bestEfforts[1000] > 0);
});

test('an activity without a .fit at Garmin is asked for once, not at every sync', async () => {
    const { sync, state } = await garminSetup({ items: [garminItem(501, T0 - 3600_000)] });
    const first = await sync.syncGarmin({ manual: true });
    assert.equal(first.error, undefined);
    await sync.syncGarmin({ manual: true });
    assert.deepEqual(state.downloads, ['501']);
    assert.equal((await history.summaries()).length, 1);
});

test('desktop HTTP bridge: exact bytes both ways, only the connectors\' hosts, only from the app', async () => {
    const { createConnectorHttp } = require('../electron/connector-http.cjs');
    const every = Uint8Array.from({ length: 256 }, (_, i) => i);
    const calls = [];
    const http = createConnectorHttp({
        net: { fetch: async (url, init) => { calls.push([url, init]); return new Response(every, { status: 200, headers: { 'retry-after': '7', 'set-cookie': 'a=b' } }); } },
        isTrusted: (e) => e.ok,
    });
    const url = 'https://personal.connectapi.garmin.com/download-service/files/activity/1';
    globalThis.daftDesktop = { connectorFetch: (req) => http.request({ ok: true }, structuredClone(req)).then(structuredClone) };
    try {
        const res = await connectorFetch(url, { headers: { Authorization: 'Bearer mock', Cookie: 'x=y' } });
        assert.deepEqual(new Uint8Array(await res.arrayBuffer()), every);
        assert.equal(res.headers.get('retry-after'), '7');
        assert.deepEqual(calls[0][1].headers, { authorization: 'Bearer mock' });
        assert.equal(calls[0][1].credentials, 'omit');
        for (const bad of ['https://example.com/', 'http://intervals.icu/', 'https://intervals.icu.example.com/', 'https://intervals.icu:8443/', 'file:///etc/passwd']) {
            await assert.rejects(connectorFetch(bad), /Not allowed/);
        }
        await assert.rejects(http.request({ ok: false }, { url }), /Not allowed/);
        assert.equal(calls.length, 1);
    } finally {
        delete globalThis.daftDesktop;
    }
});
