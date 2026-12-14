// @ts-check
import { xf } from '../functions.js';
import { riders } from '../riders.js';
import { durable } from '../storage/durable.js';
import { createKeyVault, platformSealers } from '../storage/key-vault.js';
import { platform } from '../platform/index.js';
import { MAX_NIP49_LOG_N, MOBILE_MAX_NIP49_LOG_N } from '../daft-protocol/nip49.js';
import { createDaftBackendController } from './backend.js';
import { createSharingController } from './sharing.js';
import { createSharePosts, rideToShare } from './share-posts.js';
import { createShareCircles } from './share-circles.js';
import { createClubs } from './clubs.js';
import { createChallenges } from './challenges.js';
import { createWitnessing } from './witness.js';
import { createLiveBeacon } from './live-beacon.js';
import { createPeerRelays } from './peer-relays.js';
import { createFollows } from './follows.js';
import { readRide } from '../training/fit-records.js';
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
let unlocked = false;   // unlockDaftIdentity() has run
/** @type {'unlocking' | 'ready' | 'locked' | 'no-sealer'} */
let vaultState = 'unlocking';

function getVaultStatus() {
  if (!unlocked) return 'unlocking';
  if (keyVault.isLocked(riders.key(IDENTITY_KEY))) return 'locked';
  return vaultState;
}

let creating = false;

const riderStorage = {
  isLocked: (k) => (!unlocked && !creating) || keyVault.isLocked(riders.key(k)),
  getItem: (k) => keyVault.getItem(riders.key(k)),
  setItem: (k, v) => keyVault.setItem(riders.key(k), v),
  setSecret: async (k, v) => {
    await keyVault.setSecret(riders.key(k), v);
    if (k === IDENTITY_KEY && vaultState !== 'ready') {
      vaultState = 'ready';
      xf.dispatch('daft:vault-state', vaultState);
      xf.dispatch('daft:identity');
    }
  },
  removeItem: (k) => keyVault.removeItem(riders.key(k)),
};

const daftBackend = createDaftBackendController({
  storage: riderStorage,
  maxLogN: () => (platform.desktop ? MAX_NIP49_LOG_N : MOBILE_MAX_NIP49_LOG_N),
});

// before the app starts: this platform's sealers, and the current rider's
// key opened (or, stored in plain text by an older version, sealed). Views
// are on screen before this is done: 'daft:identity' tells them to draw again.
async function unlockDaftIdentity() {
  try {
    keyVault.useSealers(await platformSealers(platform));
    await keyVault.open(DEVICE_KEY);
    const status = await keyVault.open(riders.key(IDENTITY_KEY));
    if (status === 'opened' || status === 'sealed') {
      vaultState = 'ready';
    } else if (status === 'locked') {
      vaultState = 'locked';
    } else if (status === 'unsealed') {
      vaultState = 'no-sealer';
    } else if (status === 'none') {
      if (keyVault.kind === 'none') {
        vaultState = 'no-sealer';
      } else {
        try {
          creating = true;
          await daftBackend.identity.ensureIdentityAsync();
          vaultState = 'ready';
        } catch (err) {
          console.warn(':key-vault :create', err);
          vaultState = 'no-sealer';
        } finally {
          creating = false;
        }
      }
    }
    return status;
  } finally {
    unlocked = true;
    xf.dispatch('daft:vault-state', vaultState);
    xf.dispatch('daft:identity');
  }
}

function retryUnlockDaftIdentity() {
  return unlockDaftIdentity();
}

// Phase 9: the rider's own relays, Blossom servers and outbox. The key is
// read from the opened identity at the moment of signing, never kept.
const sharing = createSharingController({
  storage: riderStorage,
  getSecretKey: () => daftBackend.identity.ensureIdentity().secretKey,
  log: (line) => console.info(`[sharing] ${line}`),
});
const sharePosts = createSharePosts({
  sharing,
  storage: riderStorage,
  getFollows: () => daftBackend.getFollows().map((f) => f.pubkey),
});
const shareCircles = createShareCircles({
  sharing,
  storage: riderStorage,
  getSecretKey: () => daftBackend.identity.ensureIdentity().secretKey,
  getPubkey: () => daftBackend.identity.ensureIdentity().pubkey,
  getSettings: () => sharePosts.getSettings(),
  getName: () => riders.current().name,
  getFollows: () => daftBackend.getFollows().map((f) => f.pubkey),
  // Phase 9b: a circle partner witnessed one of the rider's awards
  onWitness: (mark) => challenges.takeWitness(mark).then(() => xf.dispatch('challenges:changed', Date.now())),
});
// Phase 9b: clubs, challenges and witnessing. No built-in clubs or curators.
const clubs = createClubs({
  storage: riderStorage,
  sharing,
  getSecretKey: () => daftBackend.identity.ensureIdentity().secretKey,
  getPubkey: () => daftBackend.identity.ensureIdentity().pubkey,
  // a circle's owner and admins count as organisers its members follow
  getCircleLeaders: () => {
    const leaders = new Map();
    for (const c of shareCircles.list()) if (c.status === 'active') for (const pk of shareCircles.adminsOf(c.id)) if (!leaders.has(pk)) leaders.set(pk, c.name);
    return leaders;
  },
});
const challenges = createChallenges({
  storage: riderStorage,
  sharing,
  clubs,
  getPubkey: () => daftBackend.identity.ensureIdentity().pubkey,
  getKnownPeers: () => new Set([...shareCircles.peers(), ...daftBackend.getFollows().map((f) => f.pubkey)]),
  assetStore: idbKeyValue('daftfit-challenge-assets'),
});
const witnessing = createWitnessing({
  circles: shareCircles,
  challenges,
  getSecretKey: () => daftBackend.identity.ensureIdentity().secretKey,
  getPubkey: () => daftBackend.identity.ensureIdentity().pubkey,
  readRide,
});
// Peers' relays (outbox model): the riders followed and every circle's members,
// joining ones too, so a circle owner reaches a new member
const peerRelays = createPeerRelays({
  sharing,
  storage: riderStorage,
  getPeers: () => [
    ...daftBackend.getFollows().map((f) => f.pubkey),
    ...shareCircles.list().flatMap((c) => [c.owner, ...c.members.map((m) => m.pubkey)]),
  ],
});
sharing.setPeerRelays(peerRelays);

// Following riders: private notices make follows mutual, a private list keeps devices in step
const follows = createFollows({
  backend: daftBackend,
  circles: shareCircles,
  sharing,
  storage: riderStorage,
  getSecretKey: () => daftBackend.identity.ensureIdentity().secretKey,
  getPubkey: () => daftBackend.identity.ensureIdentity().pubkey,
  peerRelays,
});

// Phase 9c: the rider's live beacon to one circle, and their circles' beacons.
// Nothing about it is stored: it lives as long as the page.
const liveBeacon = createLiveBeacon({
  sharing,
  circles: shareCircles,
  getSecretKey: () => daftBackend.identity.ensureIdentity().secretKey,
  getPubkey: () => daftBackend.identity.ensureIdentity().pubkey,
  getSettings: () => sharePosts.getSettings(),
  onChange: (what) => xf.dispatch('live:changed', what),
  getConditions: () => ({ background: typeof document !== 'undefined' && document.visibilityState === 'hidden' }),
});
let started = false;

// the peers' relay lists, and the rider's own: at start, then at most hourly
const PEERS_EVERY_MS = 3_600_000;
let peersAt = 0;
async function refreshPeers() {
  if (Date.now() - peersAt < PEERS_EVERY_MS) return;
  peersAt = Date.now();
  await peerRelays.refresh().catch(() => {});
  await peerRelays.publishOwn().catch(() => {});
  // the private follow list: another device's changes, or ours out
  if ((await follows.pull().catch(() => 'same')) === 'pulled') xf.dispatch('follows:changed', Date.now());
}

// new messages and rides from the rider's circles and mutual follows: at start
// and when Feed opens. Asks the relays only once the rider has a relay.
const CIRCLES_EVERY_MS = 20_000;
let circlesAt = 0;
async function refreshCircles() {
  refreshPeers().catch(() => {});
  // follow notices reach a rider in no circle too
  if (!sharing.getEndpoints().relays.length) return;
  if (Date.now() - circlesAt < CIRCLES_EVERY_MS) return;
  circlesAt = Date.now();
  try {
    if (await shareCircles.refresh()) xf.dispatch('circles:changed', Date.now());
    // posts others changed: told once (group-rides.js moves the calendar, the feed marks them)
    const updated = shareCircles.takeUpdates();
    if (updated.length) xf.dispatch('circles:updated', updated);
    // the rider named with @: told once (mentions.js)
    const named = shareCircles.takeMentions();
    if (named.length) xf.dispatch('circles:mentioned', named);
  } catch (err) {
    circlesAt = 0;
    console.warn(':circles :refresh', err instanceof Error ? err.message : '');
  }
}

function dispatchDaftStatus(state, message = '') {
  xf.dispatch('daft:sync', { state, message, endpoints: daftBackend.getEndpoints() });
}

// Public posts only until circles land (Phase 9 Batch 3). Everything goes
// through share-posts.js, which redacts first; Private shares nothing.
async function publishRideToDaft(payload = {}) {
  const ride = payload?.ride ?? payload;
  if (!ride || !ride.id) return null;
  if (payload?.privacy !== 'public') return null;
  const samples = Array.isArray(payload?.samples) ? payload.samples : [];

  dispatchDaftStatus('syncing', `Sharing ${ride.name || 'ride'}...`);
  try {
    const res = await sharePosts.sharePublic({ rideId: String(ride.id), ride: rideToShare(ride), samples, withFile: Boolean(payload?.withFile) });
    dispatchDaftStatus(res.waiting ? 'idle' : 'ok', res.waiting ? 'Shared; waiting for your relays' : 'Shared');
    xf.dispatch('daft:ride:published', { rideId: ride.id, eventId: res.event.id });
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
  // a key that can't be opened is kept; the app works without it
  try { daftBackend.identity.ensureIdentity(); } catch (err) { console.warn(':daft :identity', err); }

  xf.sub('daft:publish-ride', data => {
    publishRideToDaft(data);
  });

  xf.sub('daft:endpoints:set', next => {
    sharing.setEndpoints(next || {});
    peerRelays.publishOwn().catch(() => {});
    dispatchDaftStatus('idle', 'Updated daft.fit endpoints');
  });

  // send what waits in the outbox now, and whenever the device is back online
  sharing.flush().catch(() => {});
  refreshPeers().finally(() => refreshCircles());
  globalThis.addEventListener?.('online', () => { sharing.flush().catch(() => {}); });

  const closeRelays = () => { sharing.close().catch(() => {}); };
  globalThis.addEventListener?.('pagehide', closeRelays);
  globalThis.document?.addEventListener?.('visibilitychange', () => {
    if (globalThis.document?.hidden) closeRelays();
  });
  xf.sub('desktop:power-state', (state) => {
    if (state === 'suspend') closeRelays();
  });

  return daftBackend;
}

export {
  daftBackend,
  sharing,
  sharePosts,
  shareCircles,
  refreshCircles,
  clubs,
  challenges,
  witnessing,
  liveBeacon,
  peerRelays,
  refreshPeers,
  follows,
  keyVault,
  deviceKeys,
  pairedPhones,
  replica,
  unlockDaftIdentity,
  retryUnlockDaftIdentity,
  getVaultStatus,
  startDaftBackend,
  publishRideToDaft,
};
