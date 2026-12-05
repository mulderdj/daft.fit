// @ts-check
//
// daft.fit decentralized backend bridge for Soigneur Studio.
// Uses nostr-tools (kind 1301 public/followers manifests, kind 1303 / kind 1059
// key grants, kind 5 deletion tombstones) and Blossom content-addressed blobs
// with zero central account server required.
//

import {
  finalizeEvent,
  getPublicKey,
  verifyEvent,
  generateSecretKey,
} from 'nostr-tools/pure';
import { bytesToHex, hexToBytes } from 'nostr-tools/utils';
import { encryptSecretKey, decryptSecretKey } from '../daft-protocol/nip49.js';
import {
  buildPilotInviteUrl,
  parsePilotInviteHash,
} from '../daft-protocol/invite.js';
import {
  createFollowerEpoch,
  createEpochKeyGrantEvent,
  createRideDekGrantEvent,
  createGiftWrappedEpochKeyGrant,
  createGiftWrappedRideDekGrant,
  verifyAndDecryptKeyGrantEvent,
  verifyAndUnwrapKeyGrant,
} from '../daft-protocol/epochs.js';
import {
  encryptTelemetryBlob,
  decryptTelemetryBlob,
  createEncryptedActivityEvent,
  decryptActivityEnvelope,
  generateAes256Key,
  bytesToBase64,
  base64ToBytes,
} from '../daft-protocol/crypto.js';
import {
  ACTIVITY_EVENT_KIND,
  ACTIVITY_MANIFEST_TYPE,
  ENCRYPTED_ACTIVITY_TYPE,
  TELEMETRY_SCHEMA_VERSION,
  BLOB_ENCRYPTION_SCHEME_V1,
  DELETION_EVENT_KIND,
  KEY_GRANT_EVENT_KIND,
  GIFT_WRAP_EVENT_KIND,
} from '../daft-protocol/types.js';

const STORAGE_KEY_IDENTITY = 'daftfit:nostr:identity.v1';
const STORAGE_KEY_ENDPOINTS = 'daftfit:nostr:endpoints.v1';
const STORAGE_KEY_EPOCHS = 'daftfit:nostr:epochs.v1';
const STORAGE_KEY_GRANTS = 'daftfit:nostr:grants.v1';
const STORAGE_KEY_PUBLISHED = 'daftfit:nostr:published.v1';
const STORAGE_KEY_FOLLOWS = 'daftfit:nostr:follows.v1';

const BLOSSOM_AUTH_KIND = 24242;

export const DEFAULT_DAFT_ENDPOINTS = Object.freeze({
  relays: ['wss://relay.rides.example.org'],
  blossomUrl: 'https://blossom.rides.example.org',
  useGiftWrapGrants: true,
});

function readJsonFrom(storage, key, fallback) {
  try {
    const raw = storage?.getItem(key);
    if (!raw) return fallback;
    return JSON.parse(raw);
  } catch {
    return fallback;
  }
}

function writeJsonTo(storage, key, value) {
  try {
    storage?.setItem(key, JSON.stringify(value));
  } catch {
    // Ignore storage quota or restricted storage contexts
  }
}

export async function sha256Hex(bytes) {
  const view = bytes instanceof Uint8Array ? bytes : new Uint8Array(bytes);
  const digest = await crypto.subtle.digest('SHA-256', view);
  return Array.from(new Uint8Array(digest))
    .map((b) => b.toString(16).padStart(2, '0'))
    .join('');
}

function createMemoryStorage() {
  const map = new Map();
  return {
    getItem: (k) => (map.has(k) ? map.get(k) : null),
    setItem: (k, v) => {
      map.set(k, String(v));
    },
    removeItem: (k) => {
      map.delete(k);
    },
  };
}

export function createDaftIdentityManager(storage = globalThis.localStorage ?? createMemoryStorage()) {
  function loadStored() {
    try {
      const raw = storage.getItem(STORAGE_KEY_IDENTITY);
      if (!raw) return null;
      const parsed = JSON.parse(raw);
      if (typeof parsed?.secretKeyHex === 'string' && /^[0-9a-f]{64}$/i.test(parsed.secretKeyHex)) {
        const sk = hexToBytes(parsed.secretKeyHex.toLowerCase());
        const pk = getPublicKey(sk);
        return {
          secretKey: sk,
          secretKeyHex: parsed.secretKeyHex.toLowerCase(),
          pubkey: pk,
          createdAt: Number(parsed.createdAt) || Date.now(),
        };
      }
    } catch {
      // Fall through
    }
    return null;
  }

  function saveSecretKey(secretKeyInput) {
    const sk = typeof secretKeyInput === 'string'
      ? hexToBytes(secretKeyInput.trim().toLowerCase())
      : new Uint8Array(secretKeyInput);
    const hex = bytesToHex(sk);
    const pk = getPublicKey(sk);
    const rec = { secretKeyHex: hex, pubkey: pk, createdAt: Date.now() };
    storage.setItem(STORAGE_KEY_IDENTITY, JSON.stringify(rec));
    return { secretKey: sk, secretKeyHex: hex, pubkey: pk, createdAt: rec.createdAt };
  }

  function ensureIdentity() {
    return loadStored() ?? saveSecretKey(generateSecretKey());
  }

  function exportBackup(password, logN = 16) {
    const id = ensureIdentity();
    return encryptSecretKey(id.secretKey, password, logN);
  }

  function importBackup(ncryptsec, password) {
    const decrypted = decryptSecretKey(ncryptsec, password);
    return saveSecretKey(decrypted.secretKey);
  }

  // the rider's public key as stored beside the secret, never derived from it:
  // for code that must not touch the secret (phone pairing, phone-host.js)
  function publicKey() {
    try {
      const pk = JSON.parse(storage.getItem(STORAGE_KEY_IDENTITY) ?? 'null')?.pubkey;
      return typeof pk === 'string' && /^[0-9a-f]{64}$/.test(pk) ? pk : null;
    } catch {
      return null;
    }
  }

  return {
    getIdentity: loadStored,
    publicKey,
    ensureIdentity,
    setSecretKey: saveSecretKey,
    exportBackup,
    importBackup,
  };
}

export function createBlossomAuthHeader({ secretKey, action = 'upload', sha256, expirationSeconds = 300 }) {
  const now = Math.floor(Date.now() / 1000);
  const tags = [
    ['t', action],
    ['expiration', String(now + expirationSeconds)],
  ];
  if (sha256) tags.push(['x', sha256.toLowerCase()]);
  const signed = finalizeEvent(
    {
      kind: BLOSSOM_AUTH_KIND,
      created_at: now,
      tags,
      content: `daft.fit Blossom ${action}`,
    },
    secretKey,
  );
  const encoded = bytesToBase64(new TextEncoder().encode(JSON.stringify(signed)));
  return `Nostr ${encoded}`;
}

export async function uploadBlobToBlossom({
  blossomUrl,
  bytes,
  secretKey,
  contentType = 'application/octet-stream',
  fetchImpl = globalThis.fetch.bind(globalThis),
}) {
  const payload = bytes instanceof Uint8Array ? bytes : new Uint8Array(bytes);
  const hash = await sha256Hex(payload);
  const base = String(blossomUrl || '').replace(/\/+$/, '');
  const authHeader = createBlossomAuthHeader({
    secretKey,
    action: 'upload',
    sha256: hash,
  });

  const res = await fetchImpl(`${base}/upload`, {
    method: 'PUT',
    headers: {
      'Content-Type': contentType,
      'X-SHA-256': hash,
      Authorization: authHeader,
    },
    body: payload,
  });

  if (!res.ok) {
    const bodyText = await res.text().catch(() => '');
    throw new Error(`Blossom upload failed (${res.status}): ${bodyText || res.statusText}`);
  }

  let descriptor = null;
  try {
    descriptor = await res.json();
  } catch {
    descriptor = null;
  }

  return {
    sha256: descriptor?.sha256 && /^[0-9a-f]{64}$/i.test(descriptor.sha256)
      ? descriptor.sha256.toLowerCase()
      : hash,
    size: payload.byteLength,
    url: descriptor?.url || `${base}/${hash}`,
  };
}

export async function downloadBlobFromBlossom({
  blossomUrl,
  sha256,
  expectedSize,
  fetchImpl = globalThis.fetch.bind(globalThis),
}) {
  const normalizedHash = String(sha256 || '').toLowerCase();
  const base = String(blossomUrl || '').replace(/\/+$/, '');
  const res = await fetchImpl(`${base}/${normalizedHash}`, { method: 'GET' });
  if (!res.ok) {
    throw new Error(`Blossom download failed (${res.status}) for ${normalizedHash}`);
  }
  const buf = new Uint8Array(await res.arrayBuffer());
  if (typeof expectedSize === 'number' && buf.byteLength !== expectedSize) {
    throw new Error(`Blob size mismatch: expected ${expectedSize}, got ${buf.byteLength}`);
  }
  const actualHash = await sha256Hex(buf);
  if (actualHash !== normalizedHash) {
    throw new Error(`Blob SHA-256 mismatch: expected ${normalizedHash}, got ${actualHash}`);
  }
  return buf;
}

function buildTelemetryFromRide(ride, samples = []) {
  const startMs = Number(ride?.start) || Date.now();
  const points = (Array.isArray(samples) ? samples : [])
    .map((s, idx) => {
      const elapsedSec = Number.isFinite(Number(s?.t))
        ? Math.max(0, Math.round(Number(s.t)))
        : Number.isFinite(Number(s?.elapsed_s))
          ? Math.max(0, Math.round(Number(s.elapsed_s)))
          : idx;
      const pt = { elapsed_s: elapsedSec };
      if (Number.isFinite(Number(s?.lat)) && Number.isFinite(Number(s?.lng ?? s?.lon))) {
        pt.lat = Number(s.lat);
        pt.lon = Number(s.lng ?? s.lon);
      }
      if (Number.isFinite(Number(s?.power))) pt.power_w = Math.round(Number(s.power));
      if (Number.isFinite(Number(s?.heartRate ?? s?.hr))) pt.hr_bpm = Math.round(Number(s.heartRate ?? s.hr));
      if (Number.isFinite(Number(s?.cadence))) pt.cadence_rpm = Math.round(Number(s.cadence));
      if (Number.isFinite(Number(s?.speed))) pt.speed_mps = Number(Number(s.speed).toFixed(2));
      if (Number.isFinite(Number(s?.altitude ?? s?.alt))) pt.elevation_m = Number(Number(s.altitude ?? s.alt).toFixed(1));
      return pt;
    })
    .filter((pt) =>
      pt.lat !== undefined ||
      pt.power_w !== undefined ||
      pt.hr_bpm !== undefined ||
      pt.cadence_rpm !== undefined ||
      pt.speed_mps !== undefined ||
      pt.elevation_m !== undefined,
    );

  return {
    version: TELEMETRY_SCHEMA_VERSION,
    activity_id: String(ride?.id || `ride-${startMs}`),
    started_at: new Date(startMs).toISOString(),
    points,
  };
}

/** @returns {import('../daft-protocol/types.js').ActivityPreview} */
function buildPreviewFromPoints(points) {
  /** @type {import('../daft-protocol/types.js').CoordinatePair[]} */
  const coords = points
    .filter((p) => typeof p.lat === 'number' && typeof p.lon === 'number')
    .map((p) => [p.lat, p.lon]);
  if (coords.length === 0) {
    return { segments: [], bbox: null };
  }
  const step = Math.max(1, Math.ceil(coords.length / 120));
  /** @type {import('../daft-protocol/types.js').CoordinatePair[]} */
  const sampled = [];
  for (let i = 0; i < coords.length; i += step) sampled.push(coords[i]);
  if (sampled[sampled.length - 1] !== coords[coords.length - 1]) {
    sampled.push(coords[coords.length - 1]);
  }
  let minLat = Infinity, minLon = Infinity, maxLat = -Infinity, maxLon = -Infinity;
  for (const [lat, lon] of sampled) {
    if (lat < minLat) minLat = lat;
    if (lon < minLon) minLon = lon;
    if (lat > maxLat) maxLat = lat;
    if (lon > maxLon) maxLon = lon;
  }
  return {
    segments: [sampled],
    bbox: [minLat, minLon, maxLat, maxLon],
  };
}

function summarizeRide(ride, samples = []) {
  const durationSec = Math.max(
    1,
    Math.round(Number(ride?.duration_s ?? ride?.movingTime ?? ride?.elapsedTime ?? (samples.length || 60))),
  );
  const distanceM = Math.max(0, Math.round(Number(ride?.distance_m ?? (Number(ride?.distance) || 0) * 1000)));
  const elevationGainM = Math.max(0, Math.round(Number(ride?.elevation_gain_m ?? ride?.ascent ?? ride?.elevationGain ?? 0)));
  const avgPowerW = Number.isFinite(Number(ride?.avgPower ?? ride?.avg_power_w))
    ? Math.round(Number(ride.avgPower ?? ride.avg_power_w))
    : null;
  const avgHrBpm = Number.isFinite(Number(ride?.avgHr ?? ride?.avg_hr_bpm))
    ? Math.round(Number(ride.avgHr ?? ride.avg_hr_bpm))
    : null;
  const avgCadenceRpm = Number.isFinite(Number(ride?.avgCadence ?? ride?.avg_cadence_rpm))
    ? Math.round(Number(ride.avgCadence ?? ride.avg_cadence_rpm))
    : null;

  return {
    duration_s: durationSec,
    distance_m: distanceM,
    elevation_gain_m: elevationGainM,
    extensions: {
      cycling: {
        avg_power_w: avgPowerW,
        avg_hr_bpm: avgHrBpm,
        avg_cadence_rpm: avgCadenceRpm,
      },
    },
  };
}

export async function buildSignedRideEvents({
  ride,
  samples = [],
  secretKey,
  blossomUrl,
  privacy = 'public',
  epoch = null,
  extraRecipientPubkeys = [],
  uploadFn = uploadBlobToBlossom,
  fetchImpl = globalThis.fetch.bind(globalThis),
}) {
  const pubkey = getPublicKey(secretKey);
  const startedAtSec = Math.floor((Number(ride?.start) || Date.now()) / 1000);
  const dTag = String(ride?.id || `ride-${startedAtSec}`);
  const title = String(ride?.name || 'Soigneur Ride').slice(0, 120);
  const sport = String(ride?.sport || 'cycling').toLowerCase();
  const telemetry = buildTelemetryFromRide(ride, samples);
  const plainBytes = new TextEncoder().encode(JSON.stringify(telemetry));
  const preview = buildPreviewFromPoints(telemetry.points);
  const summary = summarizeRide(ride, samples);
  const endTimeSec = startedAtSec + summary.duration_s;

  if (privacy === 'followers' && (epoch || extraRecipientPubkeys.length > 0)) {
    const dek = generateAes256Key();
    const wireCiphertext = await encryptTelemetryBlob(plainBytes, dek);
    const uploadResult = await uploadFn({
      blossomUrl,
      bytes: wireCiphertext,
      secretKey,
      contentType: 'application/octet-stream',
      fetchImpl,
    });

    /** @type {import('../daft-protocol/types.js').ActivityManifestV1} */
    const manifest = {
      type: ACTIVITY_MANIFEST_TYPE,
      sport,
      start_time: startedAtSec,
      end_time: endTimeSec,
      duration_s: summary.duration_s,
      distance_m: summary.distance_m,
      elevation_gain_m: summary.elevation_gain_m,
      preview,
      extensions: summary.extensions,
      blob: {
        hash: uploadResult.sha256,
        size_bytes: uploadResult.size,
        encoding: 'gzip',
        schema: TELEMETRY_SCHEMA_VERSION,
        encryption: {
          scheme: BLOB_ENCRYPTION_SCHEME_V1,
          dek_b64: bytesToBase64(dek),
        },
      },
      privacy: {
        mode: 'followers',
        redacted: false,
      },
    };

    /** @type {import('../daft-protocol/crypto.js').DekWrapTarget} */
    const wrapTarget = epoch
      ? {
          mode: 'epoch',
          epochId: epoch.epochId,
          epochKey: epoch.keyBytes,
        }
      : {
          mode: 'direct-nip44',
          recipientPubkeys: Array.from(new Set(extraRecipientPubkeys.filter(Boolean))),
        };

    const encryptedEvent = await createEncryptedActivityEvent(
      manifest,
      dek,
      secretKey,
      wrapTarget,
      startedAtSec,
    );

    return {
      activityEvent: encryptedEvent,
      blobHash: uploadResult.sha256,
      blobUrl: uploadResult.url,
      encrypted: true,
      pubkey,
      dek,
    };
  }

  const uploadResult = await uploadFn({
    blossomUrl,
    bytes: plainBytes,
    secretKey,
    contentType: 'application/octet-stream',
    fetchImpl,
  });

  /** @type {import('../daft-protocol/types.js').ActivityManifestV1} */
  const manifest = {
    type: ACTIVITY_MANIFEST_TYPE,
    sport,
    start_time: startedAtSec,
    end_time: endTimeSec,
    duration_s: summary.duration_s,
    distance_m: summary.distance_m,
    elevation_gain_m: summary.elevation_gain_m,
    preview,
    extensions: summary.extensions,
    blob: {
      hash: uploadResult.sha256,
      size_bytes: uploadResult.size,
      encoding: 'gzip',
      schema: TELEMETRY_SCHEMA_VERSION,
      encryption: null,
    },
    privacy: {
      mode: 'public',
      redacted: false,
    },
  };

  const activityEvent = finalizeEvent(
    {
      kind: ACTIVITY_EVENT_KIND,
      created_at: startedAtSec,
      tags: [
        ['d', dTag],
        ['t', ACTIVITY_MANIFEST_TYPE],
        ['sport', sport],
        ['title', title],
        ['r', uploadResult.url],
        ['x', uploadResult.sha256],
      ],
      content: JSON.stringify(manifest),
    },
    secretKey,
  );

  return {
    activityEvent,
    blobHash: uploadResult.sha256,
    blobUrl: uploadResult.url,
    encrypted: false,
    pubkey,
  };
}

export function createDeletionTombstone({ secretKey, targetEventId, dTag, reason = 'Deleted in daft.fit' }) {
  const tags = [['e', targetEventId]];
  if (dTag) tags.push(['d', dTag]);
  return finalizeEvent(
    {
      kind: DELETION_EVENT_KIND,
      created_at: Math.floor(Date.now() / 1000),
      tags,
      content: reason,
    },
    secretKey,
  );
}

/**
 * @param {{
 *   event: any;
 *   viewerSecretKey?: Uint8Array;
 *   blossomUrl?: string;
 *   epochKeyById?: Map<string, Uint8Array>;
 *   rideDekByEventId?: Map<string, Uint8Array>;
 *   downloadFn?: typeof downloadBlobFromBlossom;
 *   fetchImpl?: typeof fetch;
 * }} opts
 */
export async function decodeActivityEvent({
  event,
  viewerSecretKey,
  blossomUrl,
  epochKeyById = new Map(),
  rideDekByEventId = new Map(),
  downloadFn = downloadBlobFromBlossom,
  fetchImpl = globalThis.fetch.bind(globalThis),
}) {
  if (!event || !verifyEvent(event)) {
    throw new Error('Invalid Nostr event signature');
  }
  if (event.kind !== ACTIVITY_EVENT_KIND) {
    throw new Error(`Unsupported event kind: ${event.kind}`);
  }

  let parsed;
  try {
    parsed = JSON.parse(event.content);
  } catch {
    throw new Error('Malformed activity manifest JSON');
  }

  const rTagUrl = Array.isArray(event.tags)
    ? event.tags.find((t) => Array.isArray(t) && t[0] === 'r')?.[1]
    : undefined;
  const baseUrl = blossomUrl
    || (rTagUrl ? new URL(rTagUrl).origin : DEFAULT_DAFT_ENDPOINTS.blossomUrl);

  if (parsed?.type === ENCRYPTED_ACTIVITY_TYPE) {
    if (!viewerSecretKey) {
      throw new Error('Viewer secret key required to decrypt followers-only activity');
    }
    const viewerPubkey = getPublicKey(viewerSecretKey);
    const outerBlobHash = event.tags.find((t) => Array.isArray(t) && t[0] === 'x')?.[1] || '';
    /** @type {import('../daft-protocol/types.js').ActivityEvent} */
    const typedEvent = /** @type {any} */ (event);

    const decrypted = await decryptActivityEnvelope(
      typedEvent,
      parsed,
      outerBlobHash,
      {
        recipientSecretKey: viewerSecretKey,
        recipientPubkey: viewerPubkey,
        getRideDek: async (eventId) => rideDekByEventId.get(eventId),
        getEpochKey: async (_authorPubkey, epochId) => epochKeyById.get(epochId),
      },
    );

    const blobRef = decrypted.manifest.blob;
    const wireBytes = await downloadFn({
      blossomUrl: baseUrl,
      sha256: blobRef.hash,
      expectedSize: blobRef.size_bytes,
      fetchImpl,
    });

    const plainBytes = await decryptTelemetryBlob(wireBytes, decrypted.dek);
    const telemetry = JSON.parse(new TextDecoder().decode(plainBytes));
    return {
      encrypted: true,
      pubkey: event.pubkey,
      eventId: event.id,
      manifest: decrypted.manifest,
      telemetry,
    };
  }

  if (parsed?.type === ACTIVITY_MANIFEST_TYPE && parsed?.blob?.hash) {
    const rawBytes = await downloadFn({
      blossomUrl: baseUrl,
      sha256: parsed.blob.hash,
      expectedSize: parsed.blob.size_bytes,
      fetchImpl,
    });
    const telemetry = JSON.parse(new TextDecoder().decode(rawBytes));
    return {
      encrypted: false,
      pubkey: event.pubkey,
      eventId: event.id,
      manifest: parsed,
      telemetry,
    };
  }

  throw new Error('Unrecognized activity payload');
}

export function createKeyGrantEvents({
  secretKey,
  followerPubkey,
  epoch,
  targetEventId,
  blobHash,
  rideDek,
  useGiftWrap = true,
}) {
  if (targetEventId && blobHash && rideDek) {
    const ev = useGiftWrap
      ? createGiftWrappedRideDekGrant(
          targetEventId,
          blobHash,
          rideDek,
          followerPubkey,
          secretKey,
        )
      : createRideDekGrantEvent(
          targetEventId,
          blobHash,
          rideDek,
          followerPubkey,
          secretKey,
        );
    return [ev];
  }

  const ev = useGiftWrap
    ? createGiftWrappedEpochKeyGrant(epoch, followerPubkey, secretKey)
    : createEpochKeyGrantEvent(epoch, followerPubkey, secretKey);
  return [ev];
}

export function receiveKeyGrantEvent({ event, recipientSecretKey }) {
  const recipientPubkey = getPublicKey(recipientSecretKey);
  if (event.kind === GIFT_WRAP_EVENT_KIND) {
    return verifyAndUnwrapKeyGrant(event, recipientSecretKey, recipientPubkey);
  }
  if (event.kind === KEY_GRANT_EVENT_KIND) {
    return verifyAndDecryptKeyGrantEvent(event, recipientSecretKey, recipientPubkey);
  }
  throw new Error(`Unsupported key grant event kind: ${event.kind}`);
}

export function createDaftBackendController({
  storage = globalThis.localStorage ?? createMemoryStorage(),
  fetchImpl = globalThis.fetch.bind(globalThis),
  uploadFn = uploadBlobToBlossom,
  downloadFn = downloadBlobFromBlossom,
} = {}) {
  const identityManager = createDaftIdentityManager(storage);
  const readStorageJson = (key, fallback) => readJsonFrom(storage, key, fallback);
  const writeStorageJson = (key, value) => writeJsonTo(storage, key, value);

  function getEndpoints() {
    const stored = readStorageJson(STORAGE_KEY_ENDPOINTS, null);
    return {
      ...DEFAULT_DAFT_ENDPOINTS,
      ...(stored && typeof stored === 'object' ? stored : {}),
      relays: Array.isArray(stored?.relays) && stored.relays.length > 0
        ? stored.relays
        : [...DEFAULT_DAFT_ENDPOINTS.relays],
    };
  }

  function setEndpoints(next) {
    const merged = {
      ...getEndpoints(),
      ...next,
      relays: Array.isArray(next?.relays)
        ? next.relays.map((r) => String(r).trim()).filter(Boolean)
        : getEndpoints().relays,
    };
    writeStorageJson(STORAGE_KEY_ENDPOINTS, merged);
    return merged;
  }

  function getCurrentEpoch() {
    const stored = readStorageJson(STORAGE_KEY_EPOCHS, null);
    if (stored?.current?.epochKeyBase64) {
      return {
        epochId: stored.current.epochId,
        version: Number(stored.current.version) || 1,
        keyBytes: base64ToBytes(stored.current.epochKeyBase64),
        createdAt: Number(stored.current.createdAt) || Math.floor(Date.now() / 1000),
      };
    }
    return null;
  }

  function rotateEpoch() {
    const id = identityManager.ensureIdentity();
    const prev = getCurrentEpoch();
    const nextVersion = (prev?.version ?? 0) + 1;
    const members = getFollows().map((f) => f.pubkey);
    const nextEpoch = createFollowerEpoch(
      id.pubkey,
      nextVersion,
      members,
    );
    const record = {
      current: {
        epochId: nextEpoch.epochId,
        version: nextEpoch.version,
        epochKeyBase64: bytesToBase64(nextEpoch.keyBytes),
        createdAt: nextEpoch.createdAt,
      },
    };
    writeStorageJson(STORAGE_KEY_EPOCHS, record);
    return nextEpoch;
  }

  function ensureEpoch() {
    return getCurrentEpoch() ?? rotateEpoch();
  }

  function getFollows() {
    const list = readStorageJson(STORAGE_KEY_FOLLOWS, []);
    return Array.isArray(list) ? list : [];
  }

  function addFollow(pubkeyHex, label = '') {
    const clean = String(pubkeyHex || '').trim().toLowerCase();
    if (!/^[0-9a-f]{64}$/.test(clean)) {
      throw new Error('Invalid 64-character hex pubkey');
    }
    const current = getFollows();
    const existing = current.find((f) => f.pubkey === clean);
    const updated = existing
      ? current.map((f) => (f.pubkey === clean ? { ...f, label: label || f.label } : f))
      : [...current, { pubkey: clean, label: label || clean.slice(0, 12), addedAt: Date.now() }];
    writeStorageJson(STORAGE_KEY_FOLLOWS, updated);
    return updated;
  }

  function removeFollow(pubkeyHex) {
    const clean = String(pubkeyHex || '').trim().toLowerCase();
    const updated = getFollows().filter((f) => f.pubkey !== clean);
    writeStorageJson(STORAGE_KEY_FOLLOWS, updated);
    return updated;
  }

  function createInviteUrl({ baseUrl, clubName }) {
    const id = identityManager.ensureIdentity();
    const ep = getEndpoints();
    return buildPilotInviteUrl(baseUrl || 'https://rides.example.org/', {
      v: 1,
      name: clubName || 'daft.fit Riders',
      relays: ep.relays,
      blossomUrl: ep.blossomUrl,
      follows: [{ pubkey: id.pubkey, alias: clubName || 'Pilot Host' }],
    });
  }

  function acceptInviteUrl(hashOrUrl) {
    const parsed = parsePilotInviteHash(hashOrUrl);
    if (!parsed) return null;
    setEndpoints({
      relays: parsed.relays,
      blossomUrl: parsed.blossomUrl,
    });
    for (const f of parsed.follows ?? []) {
      if (f?.pubkey) {
        try {
          addFollow(f.pubkey, f.alias || parsed.name || 'Pilot Rider');
        } catch {
          // Ignore malformed entry
        }
      }
    }
    return parsed;
  }

  async function publishRide(ride, samples = [], { privacy = 'public' } = {}) {
    const id = identityManager.ensureIdentity();
    const ep = getEndpoints();
    const epoch = privacy === 'followers' ? ensureEpoch() : null;
    const result = await buildSignedRideEvents({
      ride,
      samples,
      secretKey: id.secretKey,
      blossomUrl: ep.blossomUrl,
      privacy,
      epoch,
      uploadFn,
      fetchImpl,
    });
    const published = readStorageJson(STORAGE_KEY_PUBLISHED, {});
    const dTag = result.activityEvent.tags.find((t) => t[0] === 'd')?.[1] || String(ride?.id || result.activityEvent.id);
    published[String(ride?.id || dTag)] = {
      eventId: result.activityEvent.id,
      dTag,
      blobHash: result.blobHash,
      blobUrl: result.blobUrl,
      encrypted: result.encrypted,
      publishedAt: Date.now(),
    };
    writeStorageJson(STORAGE_KEY_PUBLISHED, published);
    return result;
  }

  function getPublishedRecords() {
    const rec = readStorageJson(STORAGE_KEY_PUBLISHED, {});
    return rec && typeof rec === 'object' ? rec : {};
  }

  function storeReceivedGrant(grantEvent) {
    const id = identityManager.ensureIdentity();
    const decoded = receiveKeyGrantEvent({
      event: grantEvent,
      recipientSecretKey: id.secretKey,
    });
    if (!decoded) {
      throw new Error('Invalid or unauthorized key grant event');
    }
    const grants = readStorageJson(STORAGE_KEY_GRANTS, { epochs: {}, rides: {} });
    if (decoded.kind === 'epoch') {
      grants.epochs[decoded.epochId] = {
        epochId: decoded.epochId,
        epochKeyBase64: bytesToBase64(decoded.keyBytes),
        ownerPubkey: decoded.ownerPubkey,
      };
    } else if (decoded.kind === 'ride-dek') {
      grants.rides[decoded.targetEventId] = {
        targetEventId: decoded.targetEventId,
        rideDekBase64: bytesToBase64(decoded.dekBytes),
        ownerPubkey: decoded.ownerPubkey,
      };
    }
    writeStorageJson(STORAGE_KEY_GRANTS, grants);
    return decoded;
  }

  async function pullActivity(event) {
    const id = identityManager.ensureIdentity();
    const ep = getEndpoints();
    const grants = readStorageJson(STORAGE_KEY_GRANTS, { epochs: {}, rides: {} });
    const epochMap = new Map();
    const current = getCurrentEpoch();
    if (current) epochMap.set(current.epochId, current.keyBytes);
    for (const [epId, info] of Object.entries(grants.epochs ?? {})) {
      if (info?.epochKeyBase64) epochMap.set(epId, base64ToBytes(info.epochKeyBase64));
    }
    const rideMap = new Map();
    for (const [evId, info] of Object.entries(grants.rides ?? {})) {
      if (info?.rideDekBase64) rideMap.set(evId, base64ToBytes(info.rideDekBase64));
    }
    return decodeActivityEvent({
      event,
      viewerSecretKey: id.secretKey,
      blossomUrl: ep.blossomUrl,
      epochKeyById: epochMap,
      rideDekByEventId: rideMap,
      downloadFn,
      fetchImpl,
    });
  }

  /**
   * @param {string} followerPubkeyHex
   * @param {{ targetEventId?: string; blobHash?: string; rideDek?: Uint8Array }} [opts]
   */
  function grantAccessToFollower(followerPubkeyHex, opts = {}) {
    const { targetEventId, blobHash, rideDek } = opts;
    const id = identityManager.ensureIdentity();
    const ep = getEndpoints();
    const epoch = targetEventId && blobHash && rideDek ? null : ensureEpoch();
    const cleanPubkey = String(followerPubkeyHex || '').trim().toLowerCase();
    return createKeyGrantEvents({
      secretKey: id.secretKey,
      followerPubkey: cleanPubkey,
      epoch,
      targetEventId,
      blobHash,
      rideDek,
      useGiftWrap: Boolean(ep.useGiftWrapGrants),
    });
  }

  return {
    identity: identityManager,
    getEndpoints,
    setEndpoints,
    getCurrentEpoch,
    rotateEpoch,
    ensureEpoch,
    getFollows,
    addFollow,
    removeFollow,
    createInviteUrl,
    acceptInviteUrl,
    publishRide,
    getPublishedRecords,
    grantAccessToFollower,
    storeReceivedGrant,
    pullActivity,
    createDeletionTombstone: (targetEventId, dTag, reason) =>
      createDeletionTombstone({
        secretKey: identityManager.ensureIdentity().secretKey,
        targetEventId,
        dTag,
        reason,
      }),
  };
}

export {
  ACTIVITY_EVENT_KIND,
  KEY_GRANT_EVENT_KIND,
  GIFT_WRAP_EVENT_KIND,
  DELETION_EVENT_KIND,
  generateAes256Key,
  bytesToBase64,
  base64ToBytes,
};
