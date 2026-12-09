// @ts-check
//
// The desktop app and the rider's phone, wired up: the phone's data in the
// training history, and the connection that keeps both in step. Elsewhere
// (browser, Android) there is no pinned connection, so nothing happens.
//
// Dispatches phone-sync:status (PhoneStatus) and phone-sync:notice (a change
// made here that the phone's version replaced).
//

import { xf } from '../functions.js';
import { riders } from '../riders.js';
import { t } from '../i18n/index.js';
import { noticeText } from '../views/phone-sync-copy.js';
import { idb } from '../storage/idb.js';
import { fromBase64Url } from '../daft-protocol/pairing-v2.js';
import { getWellnessDays, onWellnessSaved } from '../connectors/wellness-store.js';
import { history, toDataView } from '../training/history.js';
import { isRecordedHere } from '../training/ride-files.js';
import { deviceKeys, pairedPhones, replica } from './index.js';
import { idbKeyValue } from './device-sync.js';
import { createPhoneQueue } from './phone-queue.js';
import { createPhoneLayer } from './phone-layer.js';
import { createPhoneConnection } from './phone-connection.js';
import { desktopBridge, openPinnedTransport } from './phone-link.js';

/** the file of a ride recorded on this computer @param {string} id @returns {Promise<Uint8Array | null>} */
async function rideBytes(id) {
  const record = await idb.get('activity', id);
  if (!record?.blob || !isRecordedHere(record)) return null;
  const view = await toDataView(record.blob);
  return new Uint8Array(view.buffer, view.byteOffset, view.byteLength);
}

/** @type {import('./phone-queue.js').Notice[]} */
let untold = [];
/** one message for all that came together; the list is in Account, Your phone @param {import('./phone-queue.js').Notice} n */
function tell(n) {
  untold.push(n);
  if (untold.length > 1) return;
  setTimeout(() => {
    const text = untold.length === 1 ? noticeText(untold[0]) : t('phoneSync.notice.many', { n: untold.length });
    untold = [];
    xf.dispatch('ui:toast', { text, tone: 'warn', duration: 8000 });
  }, 1000);
}

const phoneQueue = createPhoneQueue({
  kv: idbKeyValue('daftfit-phone-queue'),
  view: replica.view,
  onChange: () => phoneConnection.changed(),
  onNotice: (n) => { xf.dispatch('phone-sync:notice', n); tell(n); },
});

const phoneConnection = createPhoneConnection({
  phones: pairedPhones,
  replica,
  queue: phoneQueue,
  deviceKeys,
  profile: () => riders.current().id,
  connect: (pin) => openPinnedTransport(/** @type {any} */ (desktopBridge()), { ...pin, fingerprint: fromBase64Url(pin.fingerprint, 32) }),
  rideBytes,
  beforeSending: async () => layer.fillHealth(await getWellnessDays({ rider: riders.current().id })),
  onStatus: (s) => xf.dispatch('phone-sync:status', s),
  onData: () => xf.dispatch('training:changed', Date.now()),
});

const layer = createPhoneLayer({
  rider: () => { const p = phoneConnection.linked(); return p && !p.revokedAt ? p.rider : null; },
  view: replica.view,
  queue: phoneQueue,
  rideBytes,
  sharesHealth: () => (phoneConnection.linked()?.scopes ?? []).includes('write:wellness'),
  sharesShoes: () => (phoneConnection.linked()?.features ?? []).includes('shoes'),
  sharesBikes: () => (phoneConnection.linked()?.features ?? []).includes('bikes'),
  sharesNotes: () => (phoneConnection.linked()?.features ?? []).includes('notes'),
  sharesRequests: () => (phoneConnection.linked()?.features ?? []).includes('share') && (phoneConnection.linked()?.scopes ?? []).includes('share'),
  signsRequests: () => (phoneConnection.linked()?.features ?? []).includes('sign') && (phoneConnection.linked()?.scopes ?? []).includes('share'),
  studioSigns: () => (phoneConnection.linked()?.features ?? []).includes('studio-sign'),
  syncsChallenges: () => (phoneConnection.linked()?.features ?? []).includes('challenges'),
  joinsChallenges: () => (phoneConnection.linked()?.features ?? []).includes('challenge-join') && (phoneConnection.linked()?.scopes ?? []).includes('share'),
});

let started = false;

/** once the rider's database is open */
function startPhoneSync() {
  if (started || !desktopBridge()) return;
  started = true;
  history.connect({ phone: layer });
  // the rider's own library workouts go along; a fresh copy: the app changes its own
  const library = (/** @type {string} */ id, /** @type {any} */ record) => {
    if (layer.active()) layer.change([{ collection: 'workouts', id, record }]).catch((e) => console.error(':phone-sync', e));
  };
  xf.sub('workout:saved', (/** @type {any} */ w) => library(w.id, w));
  xf.sub('workout:added', (/** @type {any} */ w) => library(w.id, w));
  xf.sub('ui:workout:remove', (/** @type {string} */ id) => library(id, null));
  onWellnessSaved((before, after) => { layer.healthSaved(before, after).catch((e) => console.error(':phone-sync', e)); });
  // the screen that pairs and forgets (views/phone-connect.js)
  xf.sub('phone-sync:forget', (/** @type {string} */ rider) => { phoneConnection.forget(rider).catch((e) => console.error(':phone-sync', e)); });
  xf.sub('phone-sync:paired', () => {
    xf.dispatch('training:changed', Date.now());
    phoneConnection.sync().catch((e) => console.error(':phone-sync', e));
  });
  if (layer.active()) xf.dispatch('training:changed', Date.now());
  phoneConnection.start();
}

export { startPhoneSync, phoneConnection, phoneQueue, layer as phoneLayer };
