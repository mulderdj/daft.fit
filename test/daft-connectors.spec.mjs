import 'fake-indexeddb/auto';
import test from 'node:test';
import assert from 'node:assert/strict';
import { createIdbManager, DEFAULT_STORES } from '../src/storage/idb.js';
import { webCryptoSealer } from '../src/storage/key-vault.js';
import { createConnectorVault, assertNoPlaintextSecrets } from '../src/connectors/vault.js';
import { upsertWellnessDay, getWellnessDays } from '../src/connectors/wellness-store.js';
import { createConnectorSync } from '../src/connectors/index.js';
import { encodeBase64Utf8, parseZwoLite, writeZwoLite } from '../src/connectors/intervals.js';
import { mergeRides } from '../src/training/merge.js';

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

const SAMPLE_ZWO = `<workout_file><author>Test</author><name>Sweet Spot 2x15</name><workout><SteadyState Duration="900" Power="0.9"/><SteadyState Duration="300" Power="0.55"/><SteadyState Duration="900" Power="0.9"/></workout></workout_file>`;

let dbSeq = 0;
async function openIsolatedDb() {
    const mgr = createIdbManager();
    await mgr.start(`connector-spec-${++dbSeq}`, 8, DEFAULT_STORES);
    return mgr;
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

    // 1. intervals.icu arrives first
    await upsertWellnessDay({
        rider: 'rider-a',
        day,
        source: 'intervals',
        metrics: { hrv: 52, restingHR: 51, sleepSeconds: 26000, spo2: 96.4, weight: 72.8 },
        idb,
    });

    // 2. Manual entry sets weight and restingHR
    await upsertWellnessDay({
        rider: 'rider-a',
        day,
        source: 'manual',
        metrics: { weight: 71.5, restingHR: 47 },
        idb,
    });

    // 3. Garmin pulls HRV, restingHr, sleep, Body Battery, stress (without spo2)
    await upsertWellnessDay({
        rider: 'rider-a',
        day,
        source: 'garmin',
        metrics: { hrv: 61, restingHr: 49, sleepSeconds: 28800, sleepScore: 86, bodyBattery: 88, stress: 22, weight: 73.1 },
        idb,
    });

    // 4. Subsequent intervals.icu pull tries to overwrite Garmin HRV and manual weight
    await upsertWellnessDay({
        rider: 'rider-a',
        day,
        source: 'intervals',
        metrics: { hrv: 44, restingHR: 55, sleepSeconds: 20000, weight: 74.0, spo2: 97.1 },
        idb,
    });

    // Separate rider on the same date stays isolated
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
    assert.equal(rec.restingHr, 47, 'manual restingHr must beat Garmin and intervals.icu');
    assert.equal(rec.restingHR, 47);
    assert.equal(rec.hrv, 61, 'Garmin HRV must beat intervals.icu');
    assert.equal(rec.sleepSeconds, 28800, 'Garmin sleep must beat intervals.icu');
    assert.equal(rec.sleepScore, 86);
    assert.equal(rec.bodyBattery, 88);
    assert.equal(rec.stress, 22);
    assert.equal(rec.spo2, 97.1, 'intervals.icu SpO2 updates when Garmin omitted SpO2');

    const riderBDays = await getWellnessDays({ rider: 'rider-b', idb });
    assert.equal(riderBDays.length, 1);
    assert.equal(riderBDays[0].id, `rider-b:${day}`);
    assert.equal(riderBDays[0].hrv, 79);
    assert.equal(riderBDays[0].weight, 63.2);
});

test('two-way intervals.icu plan & workout sync round-trips planned workouts, edits, and completions without duplicating rides', async () => {
    const idb = await openIsolatedDb();
    const storage = createMemoryStorage();
    const sealer = webCryptoSealer();
    let clock = Date.parse('2026-12-06T12:00:00Z');

    /** @type {Map<string, any>} */
    const remoteEvents = new Map();
    let nextEventId = 500;

    // Seed one remote intervals.icu planned workout + one completed remote activity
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

    // Local planned workout created on-device before syncing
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
            // Upsert by uid/external_id so retries never duplicate
            const existing = [...remoteEvents.values()].find((e) => e.uid === body.uid || e.external_id === body.external_id);
            const id = existing ? existing.id : ++nextEventId;
            const saved = {
                ...body,
                id,
                updated: new Date(clock).toISOString(),
            };
            remoteEvents.set(String(id), saved);
            return new Response(JSON.stringify(saved), { status: 200 });
        }
        if (u.pathname.includes('/events/') && method === 'PUT') {
            const evId = decodeURIComponent(u.pathname.split('/events/')[1]);
            const body = JSON.parse(String(init.body));
            const saved = {
                ...(remoteEvents.get(evId) ?? {}),
                ...body,
                id: Number(evId),
                updated: new Date(clock).toISOString(),
            };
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

    const historyStub = {
        ignoredExternalIds: async () => new Set(),
        summaries: async () => {
            const own = (await idb.getAll('rideSummaries')) ?? [];
            const ext = (await idb.getAll('externalRides')) ?? [];
            return mergeRides(own, ext);
        },
    };

    const sync = createConnectorSync({
        storage,
        sealers: [sealer],
        idb,
        history: /** @type {any} */ (historyStub),
        riders: /** @type {any} */ ({ current: () => ({ id: 'default' }), key: (k) => k }),
        xf: /** @type {any} */ ({ dispatch: () => {} }),
        fetch: mockFetch,
        now: () => clock,
        minSyncIntervalMs: 0,
    });

    await sync.connectIntervals({ apiKey: 'mock-icu-key-fixture-1234', athleteId: 'i4242' });

    let plans = (await idb.getAll('plan')).filter((p) => !p.deleted);
    assert.equal(plans.length, 2, 'should hold 1 pulled + 1 pushed plan entry without duplicates');

    const pushedLocal = plans.find((p) => p.id === 'local-plan-1');
    assert.equal(pushedLocal?.externalId, 'daftfit:local-plan-1');
    assert.equal(pushedLocal?.intervalsEventId, '501');
    assert.equal(remoteEvents.get('501')?.external_id, 'daftfit:local-plan-1');

    const pulledRemote = plans.find((p) => p.id === 'icu-ev-500');
    assert.equal(pulledRemote?.origin, 'intervals');
    assert.ok(pulledRemote?.workout?.intervals?.length > 0, 'ZWO steps parsed into runnable workout');

    // Move local plan entry to 2026-12-06 and link completion to the ride, then re-sync
    clock += 120_000;
    await idb.put('plan', {
        ...pushedLocal,
        day: '2026-12-06',
        rideId: 'icu-i9001',
        dirty: true,
        updatedAt: clock,
    });
    await sync.syncIntervals({ manual: true });

    assert.equal(remoteEvents.get('501')?.start_date_local, '2026-12-06T00:00:00');
    assert.equal(remoteEvents.get('501')?.paired_activity_id, 'i9001');

    // Verify ride count stayed 1 (no duplicate ride created on round-trip)
    const canonical = await historyStub.summaries();
    assert.equal(canonical.length, 1);
    assert.equal(canonical[0].id, 'icu-i9001');
    assert.equal(canonical[0].best?.[300], 320);
});
