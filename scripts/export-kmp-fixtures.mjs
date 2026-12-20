/**
 * Exports deterministic golden parity fixtures from the existing JS/TS source
 * codebase (`src/`) into `kmp/test-fixtures/` for Kotlin Multiplatform tests.
 *
 * Usage:
 *   npx tsx scripts/export-kmp-fixtures.mjs
 */

import fs from 'node:fs';
import path from 'node:path';
import { gzipSync, gunzipSync } from 'node:zlib';
import { JSDOM } from 'jsdom';
import { sha256 } from '@noble/hashes/sha2.js';
import { bytesToHex, hexToBytes } from '@noble/hashes/utils.js';

// Polyfill DOMParser for src/workouts/zwo.js (browser XML parser)
if (typeof globalThis.DOMParser === 'undefined') {
  const dom = new JSDOM('');
  globalThis.DOMParser = dom.window.DOMParser;
}

const ROOT = path.resolve(import.meta.dirname, '..');
const OUT_DIR = path.join(ROOT, 'kmp', 'test-fixtures');
fs.mkdirSync(OUT_DIR, { recursive: true });

function writeJson(name, data) {
  const target = path.join(OUT_DIR, name);
  fs.writeFileSync(target, `${JSON.stringify(data, null, 2)}\n`, 'utf8');
  return target;
}

function writeBinary(name, bytes) {
  const target = path.join(OUT_DIR, name);
  fs.writeFileSync(target, bytes);
  return target;
}

// ---------------------------------------------------------------------------
// 1. SessionStats (src/analytics.js)
// ---------------------------------------------------------------------------
async function exportAnalytics() {
  const { SessionStats, DEFAULT_PERCENTAGES, DEFAULT_WPRIME, ZONES } = await import('../src/analytics.js');
  const ftp = 250;
  const weight = 75;
  const wprime = DEFAULT_WPRIME;
  const stats = new SessionStats({ ftp, weight, wprime });

  const samples = [];
  // 15-minute (900s) synthetic ride with gaps, steady block, and 2 surges
  for (let t = 0; t < 900; t++) {
    let power = 180;
    let hr = 135 + Math.floor(t / 90);
    let cadence = 88;
    let target = 180;

    if (t >= 180 && t < 240) {
      // Surge 1 (60s @ 360W — drains W')
      power = 360;
      hr = 165;
      cadence = 98;
      target = 350;
    } else if (t >= 240 && t < 420) {
      power = 150;
      hr = 148;
      cadence = 85;
      target = 150;
    } else if (t >= 420 && t < 480) {
      // Surge 2 (60s @ 380W — burns another match)
      power = 380;
      hr = 172;
      cadence = 100;
      target = 375;
    } else if (t >= 480 && t < 660) {
      power = 210;
      hr = 155;
      cadence = 90;
      target = 210;
    } else if (t >= 660 && t < 670) {
      // Sensor dropout gap (null, never zero)
      power = null;
      hr = null;
      cadence = null;
      target = 200;
    } else if (t >= 670) {
      power = 200;
      hr = 150;
      cadence = 88;
      target = 200;
    }

    const s = {
      power,
      heartRate: hr,
      cadence,
      target,
      interval: t < 180 ? 0 : t < 420 ? 1 : t < 660 ? 2 : 3,
    };
    samples.push(s);
    stats.push(s);
  }

  return writeJson('analytics.json', {
    schema: 'daft.fixture.analytics.v1',
    config: { ftp, weight, wprime, zonePercentages: DEFAULT_PERCENTAGES, zoneCount: ZONES.length },
    sampleCount: samples.length,
    samples,
    expected: stats.summary(),
  });
}

// ---------------------------------------------------------------------------
// 2. Virtual Physics Model (src/physics.js)
// ---------------------------------------------------------------------------
async function exportPhysics() {
  const { Model } = await import('../src/physics.js');
  const model = Model({
    mass: 85,
    wheelCircumference: 2105,
    drivetrainLoss: 0.02,
    crr: 0.004,
    rho: 1.225,
    CdA: 0.35,
    use: { spokeDrag: true, bearingLoss: true, wheelInertia: true, dynamicCrr: true },
  });

  const scenarios = [
    { name: 'flat-250w', power: 250, slope: 0, speed: 9.0, windSpeed: 0, mass: 85 },
    { name: 'climb-8pct-300w', power: 300, slope: 0.08, speed: 3.5, windSpeed: 0, mass: 85 },
    { name: 'descent-neg5pct-100w', power: 100, slope: -0.05, speed: 14.0, windSpeed: 0, mass: 85 },
    { name: 'coasting-0w-flat', power: 0, slope: 0, speed: 8.0, windSpeed: 0, mass: 85 },
    { name: 'headwind-3mps-220w', power: 220, slope: 0.01, speed: 7.5, windSpeed: 3.0, mass: 80 },
  ];

  const results = scenarios.map((sc) => ({
    input: sc,
    expected: {
      powerToMaxSpeed: model.powerToMaxSpeed({ power: sc.power, slope: sc.slope, windSpeed: sc.windSpeed, mass: sc.mass }),
      virtualSpeed: model.virtualSpeed({ power: sc.power, slope: sc.slope, speed: sc.speed, windSpeed: sc.windSpeed, mass: sc.mass }),
      virtualSpeedCF: model.virtualSpeedCF({ power: sc.power, slope: sc.slope, speed: sc.speed, windSpeed: sc.windSpeed, mass: sc.mass }),
      trainerSpeed: model.trainerSpeed({ power: sc.power, slope: sc.slope, speed: sc.speed, windSpeed: sc.windSpeed, mass: sc.mass }),
    },
  }));

  return writeJson('physics.json', {
    schema: 'daft.fixture.physics.v1',
    modelOptions: {
      mass: 85,
      wheelCircumference: 2105,
      drivetrainLoss: 0.02,
      crr: 0.004,
      rho: 1.225,
      CdA: 0.35,
      use: { spokeDrag: true, bearingLoss: true, wheelInertia: true, dynamicCrr: true },
    },
    cases: results,
  });
}

// ---------------------------------------------------------------------------
// 3. Power Match (src/power-match.js)
// ---------------------------------------------------------------------------
async function exportPowerMatch() {
  const {
    DEFAULT_TAU_SEC,
    DEFAULT_DEADBAND_WATTS,
    DEFAULT_MAX_OFFSET_WATTS,
    DEFAULT_MIN_POWER_WATTS,
    DEFAULT_TARGET_JUMP_WATTS,
    createPowerMatcher,
  } = await import('../src/power-match.js');

  const matcher = createPowerMatcher();
  const inputs = [
    // Steady offset: meter reads 235W when target is 250W (+15W bias needed)
    ...Array.from({ length: 10 }, () => ({ target: 250, meterPower: 235, trainerPower: 250, cadence: 90, dt: 1, active: true })),
    // Within deadband (±2W)
    { target: 250, meterPower: 249, trainerPower: 265, cadence: 90, dt: 1, active: true },
    { target: 250, meterPower: 251, trainerPower: 265, cadence: 90, dt: 1, active: true },
    // Large negative error (clamps to +40W max offset)
    ...Array.from({ length: 20 }, () => ({ target: 250, meterPower: 180, trainerPower: 290, cadence: 90, dt: 1, active: true })),
    // Target jump >= 50W resets accumulated offset
    { target: 320, meterPower: 318, trainerPower: 320, cadence: 95, dt: 1, active: true },
    // Low power pause (< 30W)
    { target: 320, meterPower: 15, trainerPower: 20, cadence: 0, dt: 1, active: true },
    // Inactive reset
    { target: 0, meterPower: 0, trainerPower: 0, cadence: 0, dt: 1, active: false },
  ];

  const trace = inputs.map((input, idx) => ({
    step: idx,
    input,
    expected: matcher.update(input),
  }));

  return writeJson('power-match.json', {
    schema: 'daft.fixture.power-match.v1',
    defaults: {
      tauSec: DEFAULT_TAU_SEC,
      deadbandWatts: DEFAULT_DEADBAND_WATTS,
      maxOffsetWatts: DEFAULT_MAX_OFFSET_WATTS,
      minPowerWatts: DEFAULT_MIN_POWER_WATTS,
      targetJumpWatts: DEFAULT_TARGET_JUMP_WATTS,
    },
    trace,
  });
}

// ---------------------------------------------------------------------------
// 4. FIT Round-Trip (src/fit/local-activity.js, codec.js, decoder.js)
// ---------------------------------------------------------------------------
async function exportFit() {
  const { localActivity } = await import('../src/fit/local-activity.js');
  const { checkIntegrity, crc16 } = await import('../src/fit/codec.js');
  const { decodeFit } = await import('../src/fit/decoder.js');

  const startMs = Date.UTC(2026, 5, 1, 8, 0, 0);
  const records = [];
  for (let t = 0; t < 30; t++) {
    records.push({
      timestamp: startMs + t * 1000,
      power: t === 12 ? null : 200 + t * 2,
      heartRate: t === 12 ? null : 140 + Math.floor(t / 3),
      cadence: t === 12 ? null : 88 + (t % 5),
      speed: 8.5 + (t * 0.05),
      distance: t * 8.5,
      altitude: 120 + t * 0.2,
      position_lat: 48.8566 + t * 0.00005,
      position_long: 2.3522 + t * 0.00005,
    });
  }
  const laps = [
    { start_time: startMs, timestamp: startMs + 14_000, total_elapsed_time: 15, total_timer_time: 15 },
    { start_time: startMs + 15_000, timestamp: startMs + 29_000, total_elapsed_time: 15, total_timer_time: 15 },
  ];
  const events = [
    { timestamp: startMs, start_time: startMs, event: 'timer', event_type: 'start' },
    { timestamp: startMs + 29_000, event: 'timer', event_type: 'stop_all' },
  ];
  const workout = {
    meta: { name: 'Slice0 Parity Test', category: 'Threshold' },
    intervals: [
      { duration: 10, steps: [{ duration: 10, powerStart: 0.5, powerEnd: 0.8, ramp: true, name: 'Warmup Ramp' }] },
      { duration: 10, steps: [{ duration: 10, power: 1.0, cadence: 90, name: 'Steady FTP' }] },
      { duration: 10, steps: [{ duration: 10, powerStart: 0.8, powerEnd: 0.4, ramp: true, name: 'Cooldown Ramp' }] },
    ],
  };

  const view = localActivity.encode({
    records,
    laps,
    events,
    ftp: 250,
    workout,
    sport: 'cycling',
  });
  const bytes = new Uint8Array(view.buffer, view.byteOffset, view.byteLength);
  writeBinary('fit-roundtrip.fit', bytes);

  const integrity = checkIntegrity(bytes);
  const fullCrc = crc16(bytes);
  const decoded = decodeFit(bytes);
  const byName = (name) => decoded.filter((m) => m.name === name);
  const decodedRecords = byName('record');
  const decodedLaps = byName('lap');
  const decodedWorkouts = byName('workout');
  const decodedWorkoutSteps = byName('workout_step');

  return writeJson('fit-roundtrip.json', {
    schema: 'daft.fixture.fit-roundtrip.v1',
    binaryFile: 'fit-roundtrip.fit',
    byteLength: bytes.byteLength,
    integrity,
    fullCrc16: fullCrc,
    input: { startMs, ftp: 250, sport: 'cycling', recordCount: records.length, lapCount: laps.length, workout },
    decodedSummary: {
      messageCount: decoded.length,
      messageNames: [...new Set(decoded.map((m) => m.name))],
      recordCount: decodedRecords.length,
      lapCount: decodedLaps.length,
      workoutCount: decodedWorkouts.length,
      workoutSteps: decodedWorkoutSteps.map((m) => m.fields),
      firstRecord: decodedRecords[0]?.fields ?? null,
      nullGapRecord: decodedRecords[12]?.fields ?? null,
    },
  });
}

// ---------------------------------------------------------------------------
// 5. Workouts (src/workouts/zwo.js, formats.js, workouts.js)
// ---------------------------------------------------------------------------
async function exportWorkouts() {
  const { zwo } = await import('../src/workouts/zwo.js');
  const { readErgMrc, readIntervalsText, toZwo } = await import('../src/workouts/formats.js');
  const { workouts } = await import('../src/workouts/workouts.js');

  const sampleZwo = `<?xml version="1.0" encoding="UTF-8"?>
<workout_file>
  <name>Parity Sweet Spot</name>
  <category>Sweet Spot</category>
  <description>Deterministic ZWO fixture</description>
  <sportType>bike</sportType>
  <workout>
    <Warmup Duration="300" PowerLow="0.5" PowerHigh="0.75" Cadence="85"/>
    <IntervalsT Repeat="2" OnDuration="120" OffDuration="60" OnPower="0.95" OffPower="0.55" Cadence="92"/>
    <SteadyState Duration="300" Power="0.88">
      <textevent timeoffset="10" message="Hold steady"/>
    </SteadyState>
    <Cooldown Duration="300" PowerLow="0.65" PowerHigh="0.4"/>
  </workout>
</workout_file>`;

  const sampleMrc = `[COURSE HEADER]
VERSION = 2
UNITS = ENGLISH
DESCRIPTION = Parity MRC Test
FILE NAME = parity.mrc
MINUTES PERCENT
[END COURSE HEADER]
[COURSE DATA]
0.00 50
5.00 75
10.00 90
15.00 50
[END COURSE DATA]
[COURSE TEXT]
0 Start warmup 10
300 Push sweet spot 10
[END COURSE TEXT]`;

  const sampleIntervals = `Warmup
- 5m ramp 50-75% 85rpm

Main set 3x
- 4m 95% 92rpm
- 2m 55%

Cooldown
- 5m ramp 65-40%`;

  const builtinCatalog = Array.isArray(workouts) ? workouts : Object.values(workouts);
  const categories = [...new Set(builtinCatalog.map((w) => w?.meta?.category).filter(Boolean))].sort();

  return writeJson('workouts.json', {
    schema: 'daft.fixture.workouts.v1',
    builtinSummary: {
      count: builtinCatalog.length,
      categories,
      ids: builtinCatalog.map((w) => w?.id).filter(Boolean),
    },
    zwo: {
      source: sampleZwo,
      parsed: zwo.readToInterval(sampleZwo),
    },
    mrc: {
      source: sampleMrc,
      parsed: readErgMrc(sampleMrc, 'parity.mrc', 'mrc'),
      asZwo: toZwo(sampleMrc, 'parity.mrc'),
    },
    intervalsText: {
      source: sampleIntervals,
      parsed: readIntervalsText(sampleIntervals, 'parity.txt'),
      asZwo: toZwo(sampleIntervals, 'parity.txt'),
    },
  });
}

// ---------------------------------------------------------------------------
// 6. daft-protocol (NIP-01/44/49/59, AES-GCM, redactForShare, pairing-v2)
// ---------------------------------------------------------------------------
async function exportDaftProtocol() {
  const {
    MANIFEST_TARGET_BYTES,
    MANIFEST_MAX_BYTES,
    ManifestSizeError,
    ACTIVITY_EVENT_KIND,
    KEY_GRANT_EVENT_KIND,
    GIFT_WRAP_EVENT_KIND,
  } = await import('../src/daft-protocol/types.ts');
  const {
    derivePublicKey,
    createActivityEvent,
    verifyActivityEvent,
    verifySignedEvent,
  } = await import('../src/daft-protocol/nostr.ts');
  const {
    bytesToBase64,
    encryptTelemetryBlob,
    decryptTelemetryBlob,
    createEncryptedActivityEvent,
    verifyEncryptedActivityEnvelope,
    decryptActivityEnvelope,
  } = await import('../src/daft-protocol/crypto.ts');
  const {
    encryptSecretKey,
    decryptSecretKey,
    inspectNcryptsecHeader,
  } = await import('../src/daft-protocol/nip49.ts');
  const {
    createEpochKeyGrantEvent,
    verifyAndDecryptKeyGrantEvent,
    createGiftWrappedEpochKeyGrant,
    verifyAndUnwrapKeyGrant,
  } = await import('../src/daft-protocol/epochs.ts');
  const {
    defaultShareSettings,
    redactForShare,
  } = await import('../src/daft-protocol/share-privacy.ts');
  const {
    createPhonePairing,
    createComputerPairing,
    encodePairingLinkV2,
    parsePairingLinkV2,
    pairingTranscriptHash,
    derivePairingKeys,
  } = await import('../src/daft-protocol/pairing-v2.ts');

  const NOW = 1_800_000_000;
  // Deterministic test-only secret keys (never used in production)
  const aliceSecret = hexToBytes('0102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f20');
  const bobSecret = hexToBytes('2122232425262728292a2b2c2d2e2f303132333435363738393a3b3c3d3e3f40');
  const deviceSecret = hexToBytes('4142434445464748494a4b4c4d4e4f505152535455565758595a5b5c5d5e5f60');
  const fixedDek = hexToBytes('a1a2a3a4a5a6a7a8a9aaabacadaeafb0b1b2b3b4b5b6b7b8b9babbbcbdbebfc0');
  const fixedEpochKey = hexToBytes('c1c2c3c4c5c6c7c8c9cacbcccdcecfd0d1d2d3d4d5d6d7d8d9dadbdcdddedfe0');
  const fixedCertFp = hexToBytes('e1e2e3e4e5e6e7e8e9eaebecedeeeff0f1f2f3f4f5f6f7f8f9fafbfcfdfeff00');

  const alicePubkey = derivePublicKey(aliceSecret);
  const bobPubkey = derivePublicKey(bobSecret);
  const devicePubkey = derivePublicKey(deviceSecret);

  // Public manifest & kind 1301 event
  const publicManifest = {
    type: 'activity.v1',
    sport: 'cycling',
    start_time: NOW,
    end_time: NOW + 3600,
    duration_s: 3600,
    distance_m: 32500,
    elevation_gain_m: 410,
    preview: { segments: [[[48.8566, 2.3522], [48.8610, 2.3600]]], bbox: [48.8566, 2.3522, 48.8610, 2.3600] },
    extensions: { cycling: { avg_power_w: 220, avg_hr_bpm: 148, avg_cadence_rpm: 89 } },
    blob: { hash: '0'.repeat(64), size_bytes: 2048, encoding: 'gzip', schema: 'telemetry.v1', encryption: null },
    privacy: { mode: 'public', redacted: true },
  };
  const activityEvent = createActivityEvent(publicManifest, aliceSecret, NOW);
  const verifiedActivity = verifyActivityEvent(activityEvent);

  // Oversized manifest check (> 8192 UTF-8 bytes)
  let oversizedErrorCode = null;
  try {
    const hugeManifest = {
      ...publicManifest,
      preview: {
        segments: [Array.from({ length: 400 }, (_, i) => [48.8 + i * 0.0001, 2.3 + i * 0.0001])],
        bbox: [48.8, 2.3, 48.84, 2.34],
      },
    };
    createActivityEvent(hugeManifest, aliceSecret, NOW);
  } catch (err) {
    oversizedErrorCode = err instanceof ManifestSizeError ? err.code : String(err?.code ?? err?.message);
  }

  // AES-256-GCM telemetry blob + followers-only encrypted manifest envelope
  const telemetryBlob = {
    schema: 'telemetry.v1',
    sport: 'cycling',
    start_time: NOW,
    segments: [[
      { t: 0, lat: 48.8566, lon: 2.3522, alt_m: 35, dist_m: 0, pwr_w: 210, hr_bpm: 138, cad_rpm: 88 },
      { t: 1, lat: 48.8567, lon: 2.3523, alt_m: 35.2, dist_m: 8.5, pwr_w: 220, hr_bpm: 139, cad_rpm: 89 },
    ]],
  };
  const gzippedTelemetry = new Uint8Array(gzipSync(Buffer.from(JSON.stringify(telemetryBlob), 'utf8')));
  const encryptedBlobWire = await encryptTelemetryBlob(gzippedTelemetry, fixedDek);
  const decryptedGzip = await decryptTelemetryBlob(encryptedBlobWire, fixedDek);
  const decryptedBlob = JSON.parse(gunzipSync(Buffer.from(decryptedGzip)).toString('utf8'));
  const encryptedBlobHash = bytesToHex(sha256(encryptedBlobWire));

  const followersManifest = {
    ...publicManifest,
    privacy: { mode: 'followers', redacted: true },
    blob: {
      hash: encryptedBlobHash,
      size_bytes: encryptedBlobWire.byteLength,
      encoding: 'gzip',
      schema: 'telemetry.v1',
      encryption: {
        scheme: 'aes-256-gcm.v1',
        dek_b64: bytesToBase64(fixedDek),
      },
    },
  };
  const encEvent = await createEncryptedActivityEvent(
    followersManifest,
    fixedDek,
    aliceSecret,
    { mode: 'epoch', epochId: 'epoch-2026-06', epochKey: fixedEpochKey },
    NOW,
  );
  const encVerified = verifyEncryptedActivityEnvelope(encEvent);
  if (!encVerified.ok) throw encVerified.error;
  const encDecrypted = await decryptActivityEnvelope(
    encEvent,
    encVerified.envelope,
    encVerified.blobHash,
    {
      recipientSecretKey: bobSecret,
      recipientPubkey: bobPubkey,
      getEpochKey: async (authorPubkey, epochId) =>
        authorPubkey === alicePubkey && epochId === 'epoch-2026-06' ? fixedEpochKey : undefined,
    },
  );

  // NIP-49 ncryptsec1 (logN=16 per spec floor)
  const passphrase = 'correct-horse-battery-staple-slice0';
  const ncryptsec = encryptSecretKey(aliceSecret, passphrase, 16);
  const nip49Header = inspectNcryptsecHeader(ncryptsec);
  const nip49RoundTrip = bytesToHex(decryptSecretKey(ncryptsec, passphrase).secretKey);

  // NIP-44 v2 epoch grant (kind 1303) & NIP-59 gift-wrap (kind 1059)
  const epochDesc = { epochId: 'epoch-2026-06', version: 1, keyBytes: fixedEpochKey, createdAt: NOW };
  const grantEvent = createEpochKeyGrantEvent(epochDesc, bobPubkey, aliceSecret, NOW);
  const grantDecrypted = verifyAndDecryptKeyGrantEvent(grantEvent, bobSecret, bobPubkey);
  const wrappedGrant = createGiftWrappedEpochKeyGrant(epochDesc, bobPubkey, aliceSecret, NOW);
  const wrappedDecrypted = verifyAndUnwrapKeyGrant(wrappedGrant, bobSecret, bobPubkey);

  // redactForShare (private, circle, public with privacy zone)
  const shareSettings = defaultShareSettings();
  shareSettings.homeZones = [{ lat: 48.8566, lon: 2.3522, radiusM: 500 }];
  const rideToShare = {
    sport: 'cycling',
    name: 'Morning Seine Loop',
    startMs: NOW * 1000,
    durationS: 1800,
    distanceM: 15000,
    elevationGainM: 120,
    avgPowerW: 215,
    normalizedPowerW: 230,
    avgHrBpm: 145,
    maxHrBpm: 172,
    tss: 42,
    avgCadenceRpm: 88,
  };
  const rawSamples = [
    { t: 0, lat: 48.8566, lon: 2.3522, alt: 35, pwr: 180, hr: 120, cad: 85 },   // inside home zone
    { t: 600, lat: 48.8650, lon: 2.3650, alt: 42, pwr: 240, hr: 155, cad: 90 }, // outside home zone
    { t: 1200, lat: 48.8700, lon: 2.3700, alt: 50, pwr: 225, hr: 152, cad: 88 },
  ];
  const redacted = {
    private: redactForShare(rideToShare, rawSamples, 'private', shareSettings),
    circle: redactForShare(rideToShare, rawSamples, 'circle', shareSettings),
    public: redactForShare(rideToShare, rawSamples, 'public', shareSettings),
  };

  // pairing-v2 handshake + encrypted channel round-trip
  const phone = createPhonePairing({
    certificateFingerprint: fixedCertFp,
    hosts: ['192.168.1.20', '100.64.0.10'],
    port: 48731,
    riderPubkey: alicePubkey,
    now: NOW,
  });
  const computer = createComputerPairing({
    uri: phone.uri,
    deviceSecretKey: deviceSecret,
    deviceName: 'Linux Workstation',
    now: NOW,
  });
  const shown = phone.receiveHello(computer.hello, NOW + 1);
  const approval = phone.approve(NOW + 2);
  const accepted = computer.acceptApproval(approval.frame);
  const probeFrame = approval.channel.seal({ type: 'ping', seq: 1 });
  const probeDecoded = accepted.channel.open(probeFrame);
  const parsedLink = parsePairingLinkV2(phone.uri, { now: NOW });
  const reEncodedLink = encodePairingLinkV2({
    hosts: parsedLink.hosts,
    port: parsedLink.port,
    fingerprint: parsedLink.fingerprint,
    phoneEphemeralPubkey: parsedLink.phoneEphemeralPubkey,
    token: parsedLink.token,
    expiresAt: parsedLink.expiresAt,
    mode: parsedLink.mode,
  });
  const transcriptHex = bytesToHex(
    pairingTranscriptHash(parsedLink, hexToBytes(computer.hello.epk), hexToBytes(devicePubkey), computer.hello.name),
  );
  const derivedKeys = derivePairingKeys(
    new Uint8Array(32).fill(0x55),
    parsedLink.token,
    hexToBytes(transcriptHex),
  );

  return writeJson('daft-protocol.json', {
    schema: 'daft.fixture.daft-protocol.v1',
    constants: {
      ACTIVITY_EVENT_KIND,
      KEY_GRANT_EVENT_KIND,
      GIFT_WRAP_EVENT_KIND,
      MANIFEST_TARGET_BYTES,
      MANIFEST_MAX_BYTES,
    },
    keys: {
      aliceSecretHex: bytesToHex(aliceSecret),
      alicePubkey,
      bobSecretHex: bytesToHex(bobSecret),
      bobPubkey,
      deviceSecretHex: bytesToHex(deviceSecret),
      devicePubkey,
      fixedDekHex: bytesToHex(fixedDek),
      fixedEpochKeyHex: bytesToHex(fixedEpochKey),
    },
    activityEvent: {
      manifest: publicManifest,
      event: activityEvent,
      verifiedOk: verifiedActivity.ok,
      verifySignedEventOk: verifySignedEvent(activityEvent) !== null,
      oversizedErrorCode,
    },
    telemetryEncryption: {
      plaintext: telemetryBlob,
      wireB64: bytesToBase64(encryptedBlobWire),
      wireSha256: encryptedBlobHash,
      decryptedMatches: JSON.stringify(decryptedBlob) === JSON.stringify(telemetryBlob),
    },
    encryptedActivityEnvelope: {
      manifest: followersManifest,
      event: encEvent,
      envelopeValid: encVerified.ok,
      decryptedMatches: encDecrypted.manifest?.blob?.hash === followersManifest.blob.hash,
    },
    nip49: {
      passphrase,
      logN: 16,
      ncryptsec,
      header: nip49Header,
      roundTripSecretMatches: nip49RoundTrip === bytesToHex(aliceSecret),
    },
    nip44EpochGrant: {
      event: grantEvent,
      decrypted: {
        ...grantDecrypted,
        keyBytesHex: grantDecrypted?.keyBytes ? bytesToHex(grantDecrypted.keyBytes) : undefined,
        epoch: grantDecrypted?.epoch
          ? { ...grantDecrypted.epoch, keyBytesHex: bytesToHex(grantDecrypted.epoch.keyBytes) }
          : undefined,
      },
    },
    nip59GiftWrap: {
      event: wrappedGrant,
      decryptedOk: Boolean(wrappedDecrypted),
    },
    redactForShare: {
      settings: shareSettings,
      ride: rideToShare,
      samples: rawSamples,
      expected: redacted,
    },
    pairingV2: {
      now: NOW,
      uri: phone.uri,
      reEncodedMatches: reEncodedLink === phone.uri,
      certFingerprintHex: bytesToHex(fixedCertFp),
      verificationCode: computer.code,
      phoneShownCode: shown.code,
      hello: computer.hello,
      transcriptHex,
      sampleDerivedKeysFromFill55: {
        computerToPhoneHex: bytesToHex(derivedKeys.computerToPhone),
        phoneToComputerHex: bytesToHex(derivedKeys.phoneToComputer),
        confirmHex: bytesToHex(derivedKeys.confirm),
        code: derivedKeys.code,
      },
      grant: approval.grant,
      approvalFrame: approval.frame,
      probeFrame,
      probeDecoded,
    },
  });
}

// ---------------------------------------------------------------------------
// 7. Segment Matcher & Challenge Grader
// ---------------------------------------------------------------------------
async function exportSegmentAndChallenges() {
  const { matchSegment, haversineM, polylineLengthM, segmentFromTrack } = await import('../src/daft-backend/segment-matcher.js');
  const { gradeRide, earnedMedalOf, despikedClimbOf } = await import('../src/daft-backend/challenge-grader.js');

  // Straight ~500m north-bound track along longitude 2.3522
  const refTrack = Array.from({ length: 26 }, (_, i) => ({
    lat: 48.8560 + i * 0.00018,
    lon: 2.3522,
  }));
  const segment = segmentFromTrack(refTrack, { id: 'seg-slice0', name: 'Test Straight' });
  const rideTrack = refTrack.map((pt, i) => ({
    t: i * 2,
    lat: pt.lat,
    lon: pt.lon + 0.00005, // ~3.7m east offset, well inside 40m corridor
  }));

  const matchResult = matchSegment(segment, rideTrack);
  const segDist = polylineLengthM(refTrack);
  const pairDist = haversineM(48.8560, 2.3522, 48.8605, 2.3522);

  const medals = { bronze: 100, silver: 150, gold: 200 };
  const medalCheck = {
    at90: earnedMedalOf(medals, 90),
    at120: earnedMedalOf(medals, 120),
    at210: earnedMedalOf(medals, 210),
  };
  const fitBytes = new Uint8Array(fs.readFileSync(path.join(OUT_DIR, 'fit-roundtrip.fit')));
  const rideSamples = Array.from({ length: 120 }, (_, i) => ({
    power: 210 + (i % 10),
    heartRate: 145 + Math.floor(i / 40),
    cadence: 90,
    distance: i * 9.0,
    altitude: 100 + i * 0.25,
  }));
  const gradeResult = gradeRide({
    ride: {
      id: 'ride-grade-1',
      start: Date.UTC(2026, 5, 1, 8, 0, 0),
      ftp: 250,
      sport: 'cycling',
      samples: rideSamples,
      pauses: [],
    },
    fitBytes,
    rules: {
      sport: 'cycling',
      minDurationS: 100,
      minDistanceM: 1000,
      minClimbM: 20,
    },
    athlete: { ftp: 250, cp: 250, wprime: 20000 },
  });
  const climbCheck = despikedClimbOf([
    { altitude: 100 }, { altitude: 105 }, { altitude: 112 },
    { altitude: 150 }, // spike
    { altitude: 115 }, { altitude: 120 }, { altitude: 125 },
  ]);

  return writeJson('segment-and-challenges.json', {
    schema: 'daft.fixture.segment-and-challenges.v1',
    haversineExample: { a: [48.8560, 2.3522], b: [48.8605, 2.3522], meters: pairDist },
    segment: { ...segment, polylineLengthM: segDist },
    rideTrack,
    matchResult,
    medals,
    medalCheck,
    gradeResult,
    climbCheck,
  });
}

// ---------------------------------------------------------------------------
// 8. Coach plan-check (src/coach/plan-check.js)
// ---------------------------------------------------------------------------
async function exportCoachPlanCheck() {
  const { checkPlan, loadOf, durationOf, LIMITS, RULES_VERSION } = await import('../src/coach/plan-check.js');

  const today = '2026-06-01';
  const enduranceWorkout = {
    id: 'w-endurance',
    meta: { name: 'Easy Endurance' },
    intervals: [{ duration: 3600, steps: [{ duration: 3600, power: 0.65 }] }],
  };
  const tooHardWorkout = {
    id: 'w-too-hard',
    meta: { name: 'Out of Range' },
    intervals: [{ duration: 600, steps: [{ duration: 600, power: 2.5 }] }],
  };
  const baseCtx = {
    today,
    ftp: 250,
    ready: true,
    summaries: [],
    entries: [
      { id: 'p-icu', day: '2026-06-05', origin: 'intervals', workout: enduranceWorkout },
    ],
  };

  const validCheck = checkPlan(baseCtx, {
    add: [{ day: '2026-06-03', workout: enduranceWorkout }],
  });
  const pastDayCheck = checkPlan(baseCtx, {
    add: [{ day: '2026-05-31', workout: enduranceWorkout }],
  });
  const farFutureCheck = checkPlan(baseCtx, {
    add: [{ day: '2027-07-15', workout: enduranceWorkout }],
  });
  const badStepCheck = checkPlan(baseCtx, {
    add: [{ day: '2026-06-03', workout: tooHardWorkout }],
  });
  const overwriteIcuCheck = checkPlan(baseCtx, {
    add: [{ day: '2026-06-05', workout: enduranceWorkout }],
  });
  const tooLongCheck = checkPlan(baseCtx, {
    add: [{
      day: '2026-06-04',
      workout: {
        id: 'w-7h',
        meta: { name: 'Seven Hours' },
        intervals: [{ duration: 7 * 3600, steps: [{ duration: 7 * 3600, power: 0.6 }] }],
      },
    }],
  });

  return writeJson('coach-plan-check.json', {
    schema: 'daft.fixture.coach-plan-check.v1',
    rulesVersion: RULES_VERSION,
    limits: LIMITS,
    today,
    ftp: 250,
    enduranceMetrics: {
      durationS: durationOf(enduranceWorkout, 250),
      loadTss: loadOf(enduranceWorkout, 250),
    },
    cases: {
      valid: validCheck,
      pastDay: pastDayCheck,
      farFuture: farFutureCheck,
      stepAbove200Pct: badStepCheck,
      overwriteIntervalsIcu: overwriteIcuCheck,
      exceedsSixHours: tooLongCheck,
    },
  });
}

async function main() {
  const fitOut = await exportFit();
  const outputs = await Promise.all([
    exportAnalytics(),
    exportPhysics(),
    exportPowerMatch(),
    Promise.resolve(fitOut),
    exportWorkouts(),
    exportDaftProtocol(),
    exportSegmentAndChallenges(),
    exportCoachPlanCheck(),
  ]);
  for (const out of outputs) {
    const stat = fs.statSync(out);
    console.log(`Exported ${path.relative(ROOT, out)} (${stat.size} bytes)`);
  }
  const fitStat = fs.statSync(path.join(OUT_DIR, 'fit-roundtrip.fit'));
  console.log(`Exported kmp/test-fixtures/fit-roundtrip.fit (${fitStat.size} bytes)`);
}

main().catch((err) => {
  console.error('Fixture export failed:', err);
  process.exit(1);
});
