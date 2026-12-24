#!/usr/bin/env node
// Standalone golden-fixture exporter for Slice 5 (:core:storage).
// Does NOT touch export-kmp-fixtures.mjs or daft-protocol.json.
// Writes:
//   kmp/test-fixtures/backup-sample.daftbackup
//   kmp/test-fixtures/backup-sample.meta.json

import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { getPublicKey } from 'nostr-tools/pure';
const bytesToHex = (b) => Buffer.from(b).toString('hex');
const hexToBytes = (h) => new Uint8Array(Buffer.from(h, 'hex'));
import {
    writeBackupFile,
    readBackupHeader,
    openBackupFile,
    makeNcryptsec,
    backupFileName,
} from '../src/backup/backup-file.js';
import { DEFAULT_STORES } from '../src/storage/idb.js';
import { PAYLOAD_VERSION } from '../src/backup/rider-data.js';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const repoRoot = path.resolve(__dirname, '..');
const fixturesDir = path.join(repoRoot, 'kmp', 'test-fixtures');

const SECRET_HEX = '0102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f20';
const PASSPHRASE = 'daft-kmp-slice5-passphrase';
const LOG_N = 16;
const RIDER_NAME = 'Clara Vandenberg';
const CREATED_AT = new Date('2026-04-15T10:30:00.000Z');
const SAMPLE_DATE = new Date('2026-04-15T08:00:00.000Z');

const fitBytes = new Uint8Array(fs.readFileSync(path.join(fixturesDir, 'fit-roundtrip.fit')));
const u8Sample = new Uint8Array([0x00, 0x01, 0x7f, 0x80, 0xfe, 0xff]);
const abSample = new Uint8Array([0xde, 0xad, 0xbe, 0xef, 0x42]).buffer;
const fitBlob = new Blob([fitBytes], { type: 'application/octet-stream' });

const secretKey = hexToBytes(SECRET_HEX);
const pubkey = getPublicKey(secretKey);
const ncryptsec = makeNcryptsec(secretKey, PASSPHRASE, LOG_N);

const idbPayload = {
    session: [
        { id: 's-1', ts: 1776240000000, power: 245, heartRate: 152, cadence: 90, recordedAt: SAMPLE_DATE },
    ],
    workouts: [
        {
            id: 'wk-custom-1',
            meta: { name: 'Threshold 2x20', description: 'Two steady threshold blocks.' },
            intervals: [
                { duration: 600, power: 0.65 },
                { duration: 1200, power: 0.98 },
                { duration: 300, power: 0.55 },
                { duration: 1200, power: 0.98 },
            ],
            updatedAt: 1776240100000,
        },
    ],
    activity: [
        {
            id: 'ride-1',
            name: 'Morning Tempo.fit',
            file: fitBlob,
            rawBytes: u8Sample,
            headerBuffer: abSample,
            createdAt: SAMPLE_DATE,
            size: fitBytes.length,
        },
    ],
    rideSummaries: [
        {
            id: 'ride-1',
            day: '2026-04-15',
            start: 1776240000000,
            sport: 'cycling',
            duration: 3600,
            distance: 35200,
            avgPower: 225,
            np: 238,
            tss: 72,
            hasFit: true,
            source: 'own',
            summaryVersion: 5,
        },
    ],
    plan: [
        {
            id: 'plan-1',
            day: '2026-04-16',
            workout: { id: 'wk-custom-1', meta: { name: 'Threshold 2x20' }, intervals: [] },
            rideId: null,
            updatedAt: 1776240200000,
            deleted: false,
        },
    ],
    externalRides: [
        {
            id: 'garmin:9001',
            day: '2026-04-14',
            start: 1776153600000,
            sport: 'running',
            duration: 2400,
            distance: 8000,
            source: 'garmin',
        },
    ],
    hiddenRides: [
        { id: 'hidden-1', hiddenAt: 1776240300000 },
    ],
    wellness: [
        {
            id: '2026-04-15',
            day: '2026-04-15',
            rhr: 49,
            hrv: 68,
            sleepSeconds: 27900,
            sources: { rhr: 'manual', hrv: 'garmin', sleepSeconds: 'intervals' },
            updatedAt: 1776240400000,
        },
    ],
    rideRatings: [
        { id: 'ride-1', rpe: 7, feel: 4, note: 'Legs felt strong' },
    ],
    rideIntervals: [
        {
            id: 'ride-1',
            intervals: [{ start: 600, end: 1800, avgPower: 245, kind: 'work' }],
        },
    ],
    ignoredExternalIds: [
        { id: 'intervals:old-dup-1', ignoredAt: 1776240500000 },
    ],
    shoes: [
        { id: 'shoe-1', name: 'Daily Trainer', brand: 'Nike', limitM: 700000, default: true },
    ],
    bikes: [
        { id: 'bike-1', name: 'Aero Road', kind: 'road', default: true, createdAt: '2026-01-01' },
    ],
};

// Verify every DEFAULT_STORE is represented.
for (const store of DEFAULT_STORES) {
    if (!Array.isArray(idbPayload[store])) {
        throw new Error(`Missing fixture store: ${store}`);
    }
}

const payload = {
    v: PAYLOAD_VERSION,
    local: {
        'auuki': JSON.stringify({ ftp: 265, weight: 68.5, unit: 'metric' }),
        'daftfit:thresholds:history.v1': JSON.stringify([{ day: '2026-04-01', ftp: 265 }]),
        'daftfit:theme': 'dark',
    },
    idb: idbPayload,
    connectors: {
        intervals: {
            meta: { athleteId: 'i12345', label: 'Intervals.icu', connectedAt: '2026-04-01T00:00:00.000Z' },
            secrets: { apiKey: 'icu_test_secret_key_0123456789' },
        },
    },
    rider: {
        name: RIDER_NAME,
        avatar: null,
    },
};

const { bytes, header } = await writeBackupFile({
    secretKey,
    pubkey,
    ncryptsec,
    payload,
    riderName: RIDER_NAME,
    app: '0.2.3-fixture',
    now: CREATED_AT,
    compress: true,
});

// Round-trip verify with JS reader before writing fixture files.
const readHdr = readBackupHeader(bytes);
if (readHdr.pubkey !== pubkey || readHdr.riderName !== RIDER_NAME) {
    throw new Error('Header verification failed');
}
const opened = await openBackupFile(bytes, PASSPHRASE);
if (opened.pubkey !== pubkey || bytesToHex(opened.secretKey) !== SECRET_HEX) {
    throw new Error('Key round-trip failed');
}
if (!(opened.payload.idb.activity[0].file instanceof Blob)) {
    throw new Error('Expected Blob after decode');
}
if (!(opened.payload.idb.activity[0].rawBytes instanceof Uint8Array)) {
    throw new Error('Expected Uint8Array after decode');
}
if (!(opened.payload.idb.activity[0].headerBuffer instanceof ArrayBuffer)) {
    throw new Error('Expected ArrayBuffer after decode');
}
if (!(opened.payload.idb.activity[0].createdAt instanceof Date)) {
    throw new Error('Expected Date after decode');
}
const roundTrippedFit = new Uint8Array(await opened.payload.idb.activity[0].file.arrayBuffer());
if (roundTrippedFit.length !== fitBytes.length) {
    throw new Error('FIT blob size mismatch after decode');
}

const outBackup = path.join(fixturesDir, 'backup-sample.daftbackup');
const outMeta = path.join(fixturesDir, 'backup-sample.meta.json');
fs.writeFileSync(outBackup, bytes);

const meta = {
    fileName: backupFileName(RIDER_NAME, pubkey, CREATED_AT),
    passphrase: PASSPHRASE,
    logN: LOG_N,
    secretHex: SECRET_HEX,
    pubkey,
    riderName: RIDER_NAME,
    createdAt: CREATED_AT.toISOString(),
    app: '0.2.3-fixture',
    compressed: header.compressed,
    ncryptsec,
    byteLength: bytes.length,
    stores: DEFAULT_STORES,
    counts: Object.fromEntries(DEFAULT_STORES.map(s => [s, idbPayload[s].length])),
    localKeys: Object.keys(payload.local),
    sampleDateMs: SAMPLE_DATE.getTime(),
    u8SampleHex: bytesToHex(u8Sample),
    abSampleHex: bytesToHex(new Uint8Array(abSample)),
    fitByteLength: fitBytes.length,
    connectorService: 'intervals',
    connectorApiKey: payload.connectors.intervals.secrets.apiKey,
    connectorAthleteId: payload.connectors.intervals.meta.athleteId,
};
fs.writeFileSync(outMeta, JSON.stringify(meta, null, 2) + '\n');

console.log(`Wrote ${outBackup} (${bytes.length} bytes)`);
console.log(`Wrote ${outMeta}`);
