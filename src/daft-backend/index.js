// @ts-check
import { xf } from '../functions.js';
import { riders } from '../riders.js';
import { durable } from '../storage/durable.js';
import { createKeyVault, platformSealers } from '../storage/key-vault.js';
import { platform } from '../platform/index.js';
import {
  createDaftBackendController,
  DEFAULT_DAFT_ENDPOINTS,
} from './backend.js';
import {
  DEVICE_KEY,
  createDeviceKeyStore,
  createPairedPhoneStore,
  createReplicaStore,
  idbKeyValue,
} from './device-sync.js';

const IDENTITY_KEY = 'daftfit:nostr:identity.v1';

// the rider's identity key and this computer's device key are sealed at rest
// (src/storage/key-vault.js)
const keyVault = createKeyVault(durable, {
  isSecret: (k) => k === IDENTITY_KEY || k.endsWith(`:${IDENTITY_KEY}`) || k === DEVICE_KEY,
});

// phone pairing, computer side (device-sync.js): one device key and one list
// of paired phones per install; the riders' data copied read-only
const deviceKeys = createDeviceKeyStore(keyVault);
const pairedPhones = createPairedPhoneStore(keyVault);
const replica = createReplicaStore({ kv: idbKeyValue('daftfit-replica') });

// keys, relays and grants belong to the rider, like their own database: one
// identity per rider. The first rider keeps the unscoped keys from before.
const riderStorage = {
  getItem: (k) => keyVault.getItem(riders.key(k)),
  setItem: (k, v) => keyVault.setItem(riders.key(k), v),
  removeItem: (k) => keyVault.removeItem(riders.key(k)),
};

// before the app starts: this platform's sealers, and the current rider's
// key opened (or, stored in plain text by an older version, sealed)
async function unlockDaftIdentity() {
  keyVault.useSealers(await platformSealers(platform));
  await keyVault.open(DEVICE_KEY);
  return keyVault.open(riders.key(IDENTITY_KEY));
}

const daftBackend = createDaftBackendController({ storage: riderStorage });
let started = false;

function dispatchDaftStatus(state, message = '') {
  xf.dispatch('daft:sync', { state, message, endpoints: daftBackend.getEndpoints() });
}

async function publishSoigneurRideToDaft(payload = {}) {
  const ride = payload?.ride ?? payload;
  if (!ride || !ride.id) return null;
  const samples = Array.isArray(payload?.samples) ? payload.samples : [];
  const privacy = payload?.privacy === 'followers' ? 'followers' : 'public';
  const ep = daftBackend.getEndpoints();
  if (!ep.blossomUrl) return null;

  dispatchDaftStatus('syncing', `Publishing ${ride.name || ride.id} to Blossom & Nostr...`);
  try {
    const res = await daftBackend.publishRide(ride, samples, { privacy });
    dispatchDaftStatus('ok', `Published ${ride.name || ride.id} (${res.blobHash.slice(0, 8)})`);
    xf.dispatch('daft:ride:published', { rideId: ride.id, ...res });
    return res;
  } catch (err) {
    const msg = err instanceof Error ? err.message : String(err);
    dispatchDaftStatus('error', msg);
    return null;
  }
}

function startDaftBackend() {
  if (started) return daftBackend;
  started = true;
  daftBackend.identity.ensureIdentity();
  if (typeof window !== 'undefined' && window.location?.hash?.includes('invite=')) {
    const parsed = daftBackend.acceptInviteUrl(window.location.hash);
    if (parsed) {
      xf.dispatch('daft:invite:accepted', parsed);
    }
  }

  xf.sub('daft:publish-ride', data => {
    publishSoigneurRideToDaft(data);
  });

  xf.sub('daft:endpoints:set', next => {
    daftBackend.setEndpoints(next || {});
    dispatchDaftStatus('idle', 'Updated daft.fit endpoints');
  });

  xf.sub('daft:epoch:rotate', () => {
    const ep = daftBackend.rotateEpoch();
    xf.dispatch('daft:epoch:rotated', { epochId: ep.epochId });
  });

  return daftBackend;
}

export {
  daftBackend,
  keyVault,
  deviceKeys,
  pairedPhones,
  replica,
  unlockDaftIdentity,
  startDaftBackend,
  publishSoigneurRideToDaft,
  DEFAULT_DAFT_ENDPOINTS,
};
