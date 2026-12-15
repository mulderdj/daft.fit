// @ts-check
//
// Keeps this computer and the rider's phone in step, without a code: signs in,
// gets what is new, sends what waits, gets the result back, then the ride
// files that aren't here yet. Then it hangs up.
//
// It tries at the start, after a change, every few minutes, and when the
// network comes back. The phone not being there is normal: the queue waits.
// Only the phone saying "revoked" removes the copy and the queue.
//

import { PairingError } from '../daft-protocol/pairing-v2.js';
import { BlobError } from '../daft-protocol/blob-sync.js';
import { createBlobPut } from '../daft-protocol/device-relay.js';
import { signInToPhone } from './device-sync.js';

/** @type {Record<string, string>} */
const SCOPE = { plan: 'write:plan', workouts: 'write:plan', rides: 'write:rides', ratings: 'write:rides', wellness: 'write:wellness', shoes: 'write:rides', bikes: 'write:rides', 'share-requests': 'share', 'sign-requests': 'share' };

/**
 * none: no phone for this profile. offline: not reachable now. busy: it is
 * talking to another computer. pair-again: the phone doesn't know this
 * computer any more.
 * @typedef {'none' | 'syncing' | 'synced' | 'offline' | 'busy' | 'other-rider' | 'pair-again' | 'cert-mismatch' | 'revoked' | 'failed'} PhoneState
 * @typedef {{state: PhoneState, rider: string | null, waiting: number, restricted: number, lastSyncAt: number | null, scopes: string[]}} PhoneStatus
 */

/**
 * @param {{
 *   phones: ReturnType<typeof import('./device-sync.js').createPairedPhoneStore>,
 *   replica: ReturnType<typeof import('./device-sync.js').createReplicaStore>,
 *   queue: ReturnType<typeof import('./phone-queue.js').createPhoneQueue>,
 *   deviceKeys: ReturnType<typeof import('./device-sync.js').createDeviceKeyStore>,
 *   profile: () => string,
 *   connect: (pin: {hosts: string[], port: number, fingerprint: string}) => Promise<import('./device-sync.js').Transport>,
 *   rideBytes: (id: string) => Promise<Uint8Array | null>,
 *   beforeSending?: () => Promise<void>,
 *   onStatus?: (s: PhoneStatus) => void,
 *   onData?: () => void,
 *   everyMs?: number,
 *   afterChangeMs?: number,
 *   filesPerRun?: number,
 * }} o beforeSending: the copy is up to date; onData: the copy or the queue changed
 */
function createPhoneConnection({ phones, replica, queue, deviceKeys, profile, connect, rideBytes, beforeSending = async () => {}, onStatus = () => {}, onData = () => {}, everyMs = 300_000, afterChangeMs = 3000, filesPerRun = 50 }) {
  /** @type {PhoneState} */
  let state = 'none';
  /** @type {Promise<void> | null} */
  let running = null;
  let again = false;
  /** @type {{stop(): void, stopped: boolean} | null} */
  let open = null;
  /** @type {ReturnType<typeof setTimeout> | undefined} */
  let soon;
  /** @type {ReturnType<typeof setInterval> | undefined} */
  let timer;
  /** @type {Set<string>} rides the phone has no file for */
  const noFile = new Set();

  /** the phone of the profile in use */
  const linked = () => phones.list().find((p) => p.profile === profile()) ?? null;
  const usable = () => { const p = linked(); return p && !p.revokedAt ? p : null; };

  /** @returns {Promise<PhoneStatus>} */
  async function status() {
    const p = linked();
    const items = p ? (await queue.items(p.rider)).filter((i) => i.state !== 'accepted') : [];
    return {
      state: !p ? 'none' : p.revokedAt ? 'revoked' : state,
      rider: p?.rider ?? null,
      waiting: items.length,
      restricted: items.filter((i) => i.state === 'restricted').length,
      lastSyncAt: p?.lastSyncAt ?? null,
      scopes: p?.scopes ?? [],
    };
  }
  /** @param {PhoneState} s */
  async function report(s) {
    state = s;
    onStatus(await status());
  }

  /** @param {any} sync @param {any} item @param {{rider: string, grantId: string}} p @returns {Promise<boolean>} whether the phone took it */
  async function sendOne(sync, item, p) {
    const { secretKey } = await (deviceKeys.ensureAsync ? deviceKeys.ensureAsync() : deviceKeys.ensure());
    try {
      if (item.collection === 'rides') {
        const bytes = await rideBytes(item.id);
        if (!bytes) { await queue.drop(p.rider, 'rides', item.id); return false; }   // deleted here
        const put = createBlobPut({ ride: item.id, sha256: item.sha256, size: bytes.length, grantId: p.grantId, deviceSecretKey: secretKey });
        try {
          await sync.sendFile(put, bytes);
        } catch (err) {
          if (!(err instanceof BlobError) || sync.stopped) throw err;
          const code = err.code === 'restricted' ? 'restricted' : err.code === 'not-found' ? 'deleted'
            : err.code === 'too-large' || err.code === 'hash-mismatch' ? 'invalid' : 'error';
          await queue.answered(p.rider, item, null, code);
          return false;
        }
      }
      const event = await queue.sign(p.rider, item, { grantId: p.grantId, deviceSecretKey: secretKey });
      if (!event) return false;
      const { code } = await sync.sendChange(event);
      await queue.answered(p.rider, item, event.id, code);
      return code === null;
    } finally {
      secretKey.fill(0);
    }
  }

  /** @param {any} sync @param {{rider: string, grantId: string}} p @returns {Promise<boolean>} whether the phone took anything */
  async function push(sync, p) {
    const items = (await queue.items(p.rider)).filter((i) => i.state !== 'accepted');
    const rides = items.filter((i) => i.collection === 'rides').sort((a, b) => a.start - b.start);
    let took = false;
    for (const item of [...items.filter((i) => i.collection !== 'rides'), ...rides]) {
      if (!(phones.get(p.rider)?.scopes ?? []).includes(SCOPE[item.collection])) {
        if (item.state !== 'restricted') await queue.answered(p.rider, item, item.event?.id ?? null, 'restricted');
        continue;
      }
      took = (await sendOne(sync, item, p)) || took;
    }
    return took;
  }

  async function run() {
    const p = usable();
    if (!p) { await report('none'); return; }
    if (!p.grantId) { await report('pair-again'); return; }
    await report('syncing');
    /** @type {any} */
    let sync = null;
    let changed = false;
    try {
      const transport = await connect(p.pin);
      ({ sync } = await signInToPhone({
        rider: p.rider, deviceKeys, transport, phones, replica,
        onStatus: (s) => {
          if (s.state === 'synced') changed ||= Object.values(s.changed).some((/** @type {any} */ c) => c.upserted.length || c.deleted.length);
        },
      }));
      open = sync;
      await sync.pull();
      await queue.reconcile(p.rider);
      await beforeSending();
      if (await push(sync, p)) {
        changed = true;
        await sync.pull();
        await queue.reconcile(p.rider);
      }
      if (changed) onData();
      changed = false;
      const files = await sync.fetchMissingFiles({ limit: filesPerRun, skip: async (/** @type {string} */ id) => noFile.has(id) || !!(await rideBytes(id)) });
      for (const f of files.failed) if (f.code === 'not-found' || f.code === 'too-large') noFile.add(f.ride);
      if (files.fetched.length) onData();
      await report('synced');
    } catch (err) {
      const code = err instanceof PairingError ? err.code : 'unknown';
      if (code === 'revoked') {
        phones.update(p.rider, { revokedAt: Date.now(), cursor: 0, epoch: null });   // first: nothing more is asked or sent; the copy goes, so does its position
        await queue.clear(p.rider);
        await replica.forget(p.rider);
        changed = true;
      }
      if (changed) onData();
      if (code === 'unknown') console.warn(':phone-connection', err);
      if (code === 'pin-mismatch') clearTimeout(soon);
      await report(code === 'revoked' || code === 'busy' || code === 'other-rider' ? code
        : code === 'not-allowed' ? 'pair-again'
          : code === 'pin-mismatch' ? 'cert-mismatch'
            : code === 'unreachable' || code === 'closed' ? 'offline' : 'failed');
    } finally {
      open = null;
      sync?.stop();
    }
  }

  /** now; when it is already busy, once more after that @returns {Promise<void>} */
  function sync() {
    clearTimeout(soon);
    if (running) { again = true; return running; }
    running = (async () => {
      do { again = false; await run(); } while (again);
    })().finally(() => { running = null; });
    return running;
  }

  const api = Object.freeze({
    linked,
    status,
    sync,
    /** the rider changed something here: soon, with what follows it */
    changed() {
      clearTimeout(soon);
      if (state === 'cert-mismatch') {
        status().then(onStatus).catch(() => {});
        return;
      }
      soon = setTimeout(() => { sync().catch((e) => console.error(':phone-connection', e)); }, afterChangeMs);
      /** @type {any} */ (soon)?.unref?.();
      status().then(onStatus).catch(() => {});
    },
    start() {
      const go = () => { sync().catch((e) => console.error(':phone-connection', e)); };
      const auto = () => { if (usable() && state !== 'cert-mismatch') go(); };
      clearInterval(timer);
      timer = setInterval(auto, everyMs);
      /** @type {any} */ (timer)?.unref?.();
      globalThis.addEventListener?.('online', () => { if (state !== 'cert-mismatch') go(); });
      go();
    },
    /** the phone, its copy and what waits for it, gone from this computer @param {string} rider */
    async forget(rider) {
      const mine = linked()?.rider === rider;   // another profile's phone: this one's connection stays
      phones.forget(rider);
      if (mine) { open?.stop(); await running?.catch(() => {}); }
      await queue.clear(rider);
      await replica.forget(rider);
      noFile.clear();
      onData();
      if (mine) await report('none');
      else onStatus(await status());
    },
  });
  return api;
}

export { createPhoneConnection };
