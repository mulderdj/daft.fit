// @ts-check
import { xf } from '../functions.js';
import { riders } from '../riders.js';
import { durable } from '../storage/durable.js';
import {
  createDaftBackendController,
  DEFAULT_DAFT_ENDPOINTS,
} from './backend.js';

// keys, relays and grants belong to the rider, like their own database: one
// identity per rider. The first rider keeps the unscoped keys from before.
const riderStorage = {
  getItem: (k) => durable.getItem(riders.key(k)),
  setItem: (k, v) => durable.setItem(riders.key(k), v),
  removeItem: (k) => durable.removeItem(riders.key(k)),
};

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
  startDaftBackend,
  publishSoigneurRideToDaft,
  DEFAULT_DAFT_ENDPOINTS,
};
