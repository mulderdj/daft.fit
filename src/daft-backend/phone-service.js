// @ts-check
//
// The phone's one server for paired computers (Android app only): made when
// the app starts or the rider connects a computer, and shared by both. It
// serves while DAFT.fit is open, as long as a computer has access.
//

import { xf } from '../functions.js';
import { db } from '../db.js';
import { riders } from '../riders.js';
import { idb } from '../storage/idb.js';
import { durable } from '../storage/durable.js';
import { history, summaryFromFit } from '../training/history.js';
import { zwo } from '../workouts/zwo.js';
import { thresholds } from '../training/rider-thresholds.js';
import { nativePhoneLink } from '../platform/android/phone-link.js';
import { createPhoneHost } from './phone-host.js';
import { createPhoneDataSource } from './phone-data.js';
import { createPhoneWrites } from './phone-writes.js';
import { createPhoneGrantStore } from './phone-grants.js';
import { idbKeyValue } from './device-sync.js';
import { daftBackend, challenges, clubs, shareCircles } from './index.js';

const PORT_KEY = 'daftfit:phone-port.v1';

const riderPubkey = () => daftBackend.identity.publicKey();   // the public key only, never the secret
const phoneGrants = createPhoneGrantStore(durable);

/** @type {Set<(s: {state: string, [k: string]: any}) => void>} */
const listeners = new Set();
/** @type {ReturnType<typeof createPhoneHost> | null} */
let host = null;
/** @type {ReturnType<typeof createPhoneWrites> | null} */
let writes = null;

function phoneHost() {
  if (host) return host;
  // idb.read: a store that can't be read is an error, not "all deleted"
  const source = createPhoneDataSource({
    rider: riderPubkey,
    kv: idbKeyValue('daftfit-phone-sync'),
    read: {
      rides: () => history.replicaSyncRides(),
      workouts: () => idb.read('workouts'),
      plan: () => idb.read('plan'),
      ratings: () => idb.read('rideRatings'),
      shoes: () => idb.read('shoes'),
      bikes: () => idb.read('bikes'),
      challenges: () => challenges.replicaRecords(),
      clubs: () => clubs.list(),
      circleDirectory: () => {
        const me = riderPubkey();
        return shareCircles.list().filter((c) => c.status === 'active')
          .map((c) => ({ id: c.id, name: c.name, canPostChallenges: !!me && shareCircles.may(c.id, me, 'challenges') }));
      },
      wellness: () => history.wellnessDays(),
      profile: () => ({ ftp: /** @type {any} */ (db).ftp, weight: /** @type {any} */ (db).weight, lthr: thresholds.effective() }),
      rideFile: (id) => history.rideFile(id),
    },
  });
  host = createPhoneHost({
    link: nativePhoneLink(),
    riderPubkey,
    grants: phoneGrants,
    port: {
      get: () => { const p = Number(durable.getItem(PORT_KEY)); return Number.isInteger(p) && p >= 1024 && p <= 65535 ? p : 0; },
      set: (p) => durable.setItem(PORT_KEY, String(p)),
    },
    source,
    writes: writes = createPhoneWrites({
      idb,
      kv: idbKeyValue('daftfit-phone-writes'),
      summaryFromFit,
      toZwo: (workout) => zwo.write(zwo.fromInterval(workout)),
      isDeleted: source.isDeleted,
      profile: () => riders.current().id,
      challenges,
      onChange: (collection, id) => {
        if (collection === 'rides') xf.dispatch('activity:received');
        if (collection === 'workouts') xf.dispatch('workouts:received', id);
        if (collection === 'challenges') xf.dispatch('challenges:changed', Date.now());
        if (collection === 'share-requests') { xf.dispatch('share:requested', id); return; }
        if (collection === 'sign-requests') { xf.dispatch('sign:requested', id); return; }
        xf.dispatch('training:changed', Date.now());
      },
    }),
    onStatus: (s) => {
      for (const fn of listeners) fn(s);
      xf.dispatch('phone-host:status', s);
    },
  });
  return host;
}

/** @param {(s: {state: string, [k: string]: any}) => void} fn @returns {() => void} */
function onPhoneHost(fn) {
  listeners.add(fn);
  return () => { listeners.delete(fn); };
}

/** once the rider's database is open: serve, and again when the network may have changed */
function startPhoneService() {
  const serve = () => { phoneHost().serve().catch((e) => console.error(':phone-service', e)); };
  serve();
  globalThis.addEventListener?.('online', serve);
  document.addEventListener('visibilitychange', () => { if (document.visibilityState === 'visible') serve(); });
}

/** what paired computers asked this phone to share (Phase 9), waiting for the rider */
const shareRequests = () => { phoneHost(); return /** @type {NonNullable<typeof writes>} */ (writes).shareRequests(); };
/** @param {string} id */
const dropShareRequest = (id) => { phoneHost(); return /** @type {NonNullable<typeof writes>} */ (writes).dropShareRequest(id); };

/** what paired computers asked the phone to sign (Phase 9b) */
const signRequests = () => { phoneHost(); return /** @type {NonNullable<typeof writes>} */ (writes).signRequests(); };
/** @param {string} id */
const dropSignRequest = (id) => { phoneHost(); return /** @type {NonNullable<typeof writes>} */ (writes).dropSignRequest(id); };
export { phoneHost, phoneGrants, onPhoneHost, startPhoneService, riderPubkey, shareRequests, dropShareRequest, signRequests, dropSignRequest };
