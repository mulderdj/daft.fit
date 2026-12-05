import test from 'node:test';
import assert from 'node:assert/strict';
import { generateSecretKey, getPublicKey, verifyEvent } from 'nostr-tools/pure';
import { bytesToHex } from 'nostr-tools/utils';
import {
  createDaftBackendController,
  buildSignedRideEvents,
  decodeActivityEvent,
  sha256Hex,
} from '../src/daft-backend/backend.js';
import { renderQrSvg } from '../src/daft-backend/qr-code.js';

function createMockBlobStore() {
  const blobs = new Map();
  async function uploadFn({ bytes, blossomUrl }) {
    const payload = bytes instanceof Uint8Array ? bytes : new Uint8Array(bytes);
    const hash = await sha256Hex(payload);
    blobs.set(hash, payload);
    return {
      sha256: hash,
      size: payload.byteLength,
      url: `${blossomUrl}/${hash}`,
    };
  }
  async function downloadFn({ sha256 }) {
    const found = blobs.get(sha256.toLowerCase());
    if (!found) throw new Error('Blob not found');
    return found;
  }
  return { uploadFn, downloadFn, blobs };
}

test('publishes and decodes a public kind 1301 ride manifest + Blossom blob', async () => {
  const store = createMockBlobStore();
  const sk = generateSecretKey();
  const ride = {
    id: 'ride-alpe-01',
    name: 'Morning Climb',
    sport: 'cycling',
    start: 1735689600000,
    duration_s: 2400,
    distance_m: 18500,
    elevation_gain_m: 920,
    avgPower: 265,
  };
  const samples = [
    { t: 0, lat: 45.1885, lng: 5.7245, power: 250, hr: 148, cadence: 88, speed: 7.5 },
    { t: 10, lat: 45.1920, lng: 5.7310, power: 280, hr: 156, cadence: 90, speed: 7.8 },
  ];

  const published = await buildSignedRideEvents({
    ride,
    samples,
    secretKey: sk,
    blossomUrl: 'https://blossom.rides.example.org',
    privacy: 'public',
    uploadFn: store.uploadFn,
  });

  assert.equal(published.encrypted, false);
  assert.equal(published.activityEvent.kind, 1301);
  assert.equal(verifyEvent(published.activityEvent), true);

  const decoded = await decodeActivityEvent({
    event: published.activityEvent,
    downloadFn: store.downloadFn,
  });
  assert.equal(decoded.encrypted, false);
  assert.equal(decoded.manifest.sport, 'cycling');
  assert.equal(decoded.manifest.duration_s, 2400);
  assert.equal(decoded.telemetry.points.length, 2);
  assert.equal(decoded.telemetry.points[0].power_w, 250);
});

test('encrypts followers-only ride and grants epoch key via NIP-59 gift wrap', async () => {
  const store = createMockBlobStore();
  const aliceBackend = createDaftBackendController({
    uploadFn: store.uploadFn,
    downloadFn: store.downloadFn,
  });
  const bobBackend = createDaftBackendController({
    uploadFn: store.uploadFn,
    downloadFn: store.downloadFn,
  });

  const alicePk = aliceBackend.identity.ensureIdentity().pubkey;
  const bobPk = bobBackend.identity.ensureIdentity().pubkey;
  assert.notEqual(alicePk, bobPk);

  const ride = {
    id: 'private-loop-99',
    name: 'Followers Tempo Loop',
    sport: 'cycling',
    start: 1735776000000,
    duration_s: 3600,
    distance_m: 32000,
    elevation_gain_m: 450,
    avgPower: 245,
  };
  const samples = [
    { t: 0, lat: 45.2000, lng: 5.8000, power: 240, hr: 145 },
    { t: 30, lat: 45.2100, lng: 5.8100, power: 250, hr: 150 },
  ];

  const published = await aliceBackend.publishRide(ride, samples, { privacy: 'followers' });
  assert.equal(published.encrypted, true);
  assert.equal(published.activityEvent.kind, 1301);

  // Without grant, Bob cannot decrypt
  await assert.rejects(() => bobBackend.pullActivity(published.activityEvent));

  // Alice creates a NIP-59 gift-wrapped epoch key grant for Bob
  const grantEvents = aliceBackend.grantAccessToFollower(bobPk);
  assert.equal(Array.isArray(grantEvents), true);
  assert.equal(grantEvents[0].kind, 1059);

  // Bob unwraps and stores the grant, then decrypts Alice's private ride
  const decodedGrant = bobBackend.storeReceivedGrant(grantEvents[0]);
  assert.equal(decodedGrant.kind, 'epoch');

  const pulled = await bobBackend.pullActivity(published.activityEvent);
  assert.equal(pulled.encrypted, true);
  assert.equal(pulled.manifest.sport, 'cycling');
  assert.equal(pulled.manifest.duration_s, 3600);
  assert.equal(pulled.telemetry.points.length, 2);
});

test('NIP-49 ncryptsec backup/restore and #invite= URL round-trip', () => {
  const backend = createDaftBackendController();
  const original = backend.identity.ensureIdentity();
  const backup = backend.identity.exportBackup('correct-horse-battery-staple', 16);
  assert.ok(backup.startsWith('ncryptsec1'));

  const fresh = createDaftBackendController();
  const restored = fresh.identity.importBackup(backup, 'correct-horse-battery-staple');
  assert.equal(restored.pubkey, original.pubkey);
  assert.equal(bytesToHex(restored.secretKey), original.secretKeyHex);

  const inviteUrl = backend.createInviteUrl({
    baseUrl: 'https://rides.example.org/',
    clubName: 'Alpine Riders',
  });
  const receiver = createDaftBackendController();
  const parsed = receiver.acceptInviteUrl(inviteUrl);
  assert.ok(parsed);
  assert.equal(parsed.name, 'Alpine Riders');
  assert.equal(parsed.follows?.[0]?.pubkey, original.pubkey);
  assert.equal(receiver.getEndpoints().blossomUrl, 'https://blossom.rides.example.org');
});

test('the retired v1 QR login is gone: no module left that could copy the rider key', async () => {
  for (const mod of ['../src/daft-backend/pairing.js', '../src/daft-protocol/pairing.js', '../src/daft-protocol/pairing.ts']) {
    await assert.rejects(import(mod), /Cannot find|ERR_MODULE_NOT_FOUND/, mod);
  }
  // the QR encoder stays (the phone shows v2 links with it)
  assert.ok(renderQrSvg('daftfit://pair?v=2').startsWith('<svg'));
});
