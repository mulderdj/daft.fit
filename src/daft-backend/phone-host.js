// @ts-check
//
// The phone's side of "Connect a computer" (pairing v2), and of the computers
// that come back on their own (Phase 7).
//
//   native link (PhoneLinkPlugin.java)    serves WSS on this phone's Wi-Fi or
//                                         hotspot address, with a Keystore
//                                         certificate; passes frames through
//   createPhonePairing (pairing-v2.ts)    the link with the certificate's
//                                         fingerprint; checks the computer's hello
//   the rider                             compares the numbers, taps Allow
//   createPhoneSignIn (device-relay.ts)   a computer the rider allowed before
//                                         signs in with its key, without a code
//   createPhoneSyncResponder              answers requests with the rider's
//   (device-sync.ts)                      rides, workouts, plan, ... and files;
//                                         takes changes the grant covers
//
// Only the rider's public key is ever used here: never the secret key.
// One computer at a time. Without `grants` it is one copy per code and the
// server stops after it; with them it keeps serving, on the same port, as
// long as a computer has access, or has yet to hear that it lost it.
//

import {
  PairingError,
  createPhonePairing,
  fromBase64Url,
} from '../daft-protocol/pairing-v2.js';
import { createPhoneSyncResponder } from '../daft-protocol/device-sync.js';
import { PHONE_FEATURES, closedMessage, createPhoneSignIn, welcomeMessage } from '../daft-protocol/device-relay.js';

/**
 * The native side, as phone-link.js (platform/android) wraps PhoneLinkPlugin.
 * @typedef {{
 *   start(o?: {port?: number, awake?: boolean, ask?: boolean}): Promise<{hosts: string[], port: number, fingerprint: string}>,
 *   send(id: string, data: string): Promise<boolean>,
 *   disconnect(id: string): Promise<void>,
 *   stop(): Promise<void>,
 *   awake?(on: boolean): Promise<void>,
 *   on(event: 'open' | 'message' | 'close', fn: (e: {id: string, data?: string, remote?: string, code?: number}) => void): () => void,
 * }} NativeLink ask: Android's question about the local network may show
 */

/** @typedef {{state: string, [k: string]: any}} HostStatus */
/** @typedef {Omit<import('../daft-protocol/device-sync').WriteGate, 'grant' | 'log'>} Writes where a computer's changes go */

/** native start() failures, as plain codes for the screens @param {any} err */
function startFailure(err) {
  const code = String(err?.code ?? '');
  if (['no-network', 'local-network-denied', 'local-network-undeclared', 'unavailable'].includes(code)) return code;
  return 'unknown';
}

/**
 * @param {{
 *   link: NativeLink,
 *   riderPubkey: () => string | null,
 *   source: import('../daft-protocol/device-sync').PhoneDataSource,
 *   grants?: ReturnType<typeof import('./phone-grants.js').createPhoneGrantStore> | null,
 *   writes?: Writes,
 *   port?: {get(): number, set(port: number): void},
 *   onStatus?: (s: HostStatus) => void,
 *   now?: () => number,
 *   ttlSeconds?: number,
 *   maxRecords?: number,
 *   maxBytes?: number,
 *   fileChunkBytes?: number,
 *   fileMaxBytes?: number,
 *   signInMs?: number,
 *   idleMs?: number,
 *   features?: readonly string[],
 * }} options features: what this app syncs beyond Phase 7 (tests: [] plays an older phone)
 */
function createPhoneHost({
  link, riderPubkey, source, grants = null, writes = {}, port, onStatus = () => {}, now = () => Math.floor(Date.now() / 1000),
  ttlSeconds, maxRecords, maxBytes, fileChunkBytes, fileMaxBytes, signInMs = 10_000, idleMs = 120_000, features = PHONE_FEATURES,
}) {
  /** @type {ReturnType<typeof createPhonePairing> | null} */
  let pairing = null;
  /** @type {string | null} the computer waiting for Allow */
  let peer = null;
  /** @type {{code: string, deviceName: string} | null} */
  let asking = null;
  /**
   * The computer with access that is connected now.
   * @type {{id: string, grantId: string, name: string, byCode: boolean,
   *   channel: import('../daft-protocol/pairing-v2').SecureChannel,
   *   responder: ReturnType<typeof createPhoneSyncResponder>} | null}
   */
  let session = null;
  /** @type {{id: string, signIn: ReturnType<typeof createPhoneSignIn>} | null} */
  let signingIn = null;
  /** @type {{hosts: string[], port: number, fingerprint: string} | null} */
  let served = null;
  let running = false;
  /** @type {string | null} why the last try to serve failed */
  let offline = null;
  /** @type {Array<() => void>} */
  let offs = [];
  /** @type {ReturnType<typeof setTimeout> | undefined} */
  let expiry;
  /**
   * A connection that does nothing makes way: a timer for each, so one ending
   * (its close handled later, in turn) never stops the timer of one just opened.
   * @type {Map<string, ReturnType<typeof setTimeout>>}
   */
  const quiet = new Map();
  const stopQuiet = (/** @type {string | undefined} */ id) => {
    if (id === undefined) return;
    clearTimeout(quiet.get(id));
    quiet.delete(id);
  };
  let queue = Promise.resolve();
  /** starting and stopping the server, one after the other */
  let turn = Promise.resolve();

  const status = (/** @type {HostStatus} */ s) => { try { onStatus(s); } catch (e) { console.error(':phone-host', e); } };
  const later = (/** @type {() => void} */ fn, /** @type {number} */ ms) => {
    const t = setTimeout(fn, ms);
    /** @type {any} */ (t)?.unref?.();   // node (tests): don't hold the process open
    return t;
  };
  const hangUp = async (/** @type {string} */ id) => { try { await link.disconnect(id); } catch { /* gone */ } };
  const hangUpAfter = (/** @type {string} */ id, /** @type {number} */ ms) => {
    stopQuiet(id);
    quiet.set(id, later(() => { quiet.delete(id); hangUp(id); }, ms));
  };
  const keepServing = () => !!grants && (grants.hasActive(riderPubkey()) || grants.hasUntold(riderPubkey()));

  function endSession() {
    const s = session;
    stopQuiet(s?.id);
    session = null;
    s?.channel.close();
  }

  function endPairing() {
    clearTimeout(expiry);
    if (pairing?.state === 'open' || pairing?.state === 'awaiting-approval') pairing.deny();
    pairing = null;
    peer = null;
    asking = null;
  }

  async function stop(/** @type {HostStatus | null} */ final = null) {
    if (!running) return;
    running = false;
    for (const off of offs) off();
    offs = [];
    endPairing();
    endSession();
    signingIn = null;
    served = null;
    try { await link.stop(); } catch { /* already stopped */ }
    if (final) status(final);
  }

  const sleep = async () => { if (!pairing && !session) try { await link.awake?.(false); } catch { /* only the screen */ } };

  /** a code, or the copy it led to, is over: keep serving if a computer may come back */
  async function over(/** @type {HostStatus} */ final) {
    if (!running) return;
    if (!keepServing()) { await stop(final); return; }
    const waiting = peer;
    endPairing();
    if (session?.byCode) endSession();
    if (waiting) await hangUp(waiting);
    await sleep();
    status(final);
  }

  /** a computer's connection ended; a code on the screen stays if it wasn't for this one */
  async function left(/** @type {NonNullable<typeof session>} */ s, /** @type {HostStatus} */ final) {
    if (s.byCode) { await over(final); return; }
    endSession();
    await sleep();
    status({ state: 'disconnected', grant: s.grantId, ...(final.code ? { code: final.code } : {}) });
  }

  /** before Allow, failures go back in plain text @param {string} id @param {string} code */
  const refuse = async (id, code) => {
    try { await link.send(id, JSON.stringify({ type: 'error', code })); } catch { /* gone */ }
    await hangUp(id);
  };

  /** @param {string} id @param {import('../daft-protocol/pairing-v2').DeviceGrant} grant @param {import('../daft-protocol/pairing-v2').SecureChannel} channel @param {boolean} byCode */
  function openSession(id, grant, channel, byCode) {
    const gate = grants ? {
      ...writes,
      grant: () => grants.active(grant.id),
      log: (/** @type {any} */ d) => grants.log({ grant: grant.id, name: grant.name, ...d }),
    } : undefined;
    session = {
      id, grantId: grant.id, name: grant.name, byCode, channel,
      responder: createPhoneSyncResponder({ channel, rider: grant.rider, source, maxRecords, maxBytes, fileChunkBytes, fileMaxBytes, gate }),
    };
    if (grants) hangUpAfter(id, idleMs);
  }

  /** a computer the rider allowed before @param {string} id @param {any[]} msg */
  async function onSignIn(id, msg) {
    if (!grants || !served) { await hangUp(id); return; }
    if (msg.length === 1 && msg[0] === 'AUTH') {
      const signIn = createPhoneSignIn({ fingerprint: fromBase64Url(served.fingerprint, 32) });
      signingIn = { id, signIn };
      await link.send(id, JSON.stringify(signIn.message));
      return;
    }
    const pending = signingIn?.id === id ? signingIn.signIn : null;
    signingIn = null;
    let asked = '';
    try {
      if (!pending) throw new PairingError('proof-rejected', 'No sign-in was started');
      const { grant, channel } = pending.accept(msg, { grant: (g) => { asked = g; return grants.get(g); }, rider: riderPubkey() });
      openSession(id, grant, channel, false);
      grants.touch(grant.id, { lastSeenAt: Date.now() });
      grants.log({ grant: grant.id, name: grant.name, action: 'access', code: 'ok' });
      try { await link.awake?.(true); } catch { /* only the screen */ }
      if (channel.closed) return;   // revoked in that moment
      await link.send(id, JSON.stringify(channel.seal(welcomeMessage(grant, served, features))));
      status({ state: 'connected', grant: grant.id, deviceName: grant.name });
    } catch (err) {
      const code = err instanceof PairingError ? err.code : 'bad-message';
      grants.log({ grant: '', name: '', action: 'access', code });
      let sent = false;
      try { sent = await link.send(id, JSON.stringify(closedMessage(err))); } catch { /* gone */ }
      await hangUp(id);
      if (code === 'revoked' && sent) {
        try { grants.told(asked); } catch { /* told again next time */ }
        if (!pairing && !session && !keepServing()) await stop();   // that was the last one
      }
    }
  }

  /** a message over the secure channel @param {NonNullable<typeof session>} s @param {any} msg */
  async function onRequest(s, msg) {
    if (grants) hangUpAfter(s.id, idleMs);
    let r;
    try {
      r = await s.responder.handle(msg);
    } catch (err) {
      if (session !== s) return;   // revoked or stopped while it was answering
      // the rider's data couldn't be read: end it, the computer sees the phone leave
      console.error(':phone-host', err);
      await hangUp(s.id);
      await left(s, { state: 'failed', code: 'unknown' });
      return;
    }
    // one frame at a time: a file's chunks are sealed as they go out; stop if
    // the computer is gone, or lost its access meanwhile
    for (const f of r.frames) {
      if (session !== s || !(await link.send(s.id, JSON.stringify(f)))) break;
      if (grants && session === s) hangUpAfter(s.id, idleMs);
    }
    if (session !== s) return;
    if (r.summary) {
      grants?.touch(s.grantId, { lastSyncAt: Date.now() });
      status(s.byCode ? { state: 'sent', summary: r.summary, skipped: r.skipped ?? 0, deviceName: s.name } : { state: 'synced', grant: s.grantId });
    }
    if (r.close) {
      if (grants) await hangUp(s.id);
      await left(s, { state: 'done', recordsSent: s.responder.recordsSent });
    }
  }

  /** @param {{id: string, data?: string}} e */
  async function onMessage(e) {
    if (!running) return;
    const busy = session ? session.id !== e.id : peer !== null && peer !== e.id;
    /** @type {any} */
    let msg;
    try {
      msg = JSON.parse(String(e.data ?? ''));
    } catch {
      await refuse(e.id, busy ? 'used' : 'bad-message');
      return;
    }
    if (busy) {
      if (!Array.isArray(msg)) { await refuse(e.id, 'used'); return; }
      try { await link.send(e.id, JSON.stringify(closedMessage(new PairingError('busy', 'Busy')))); } catch { /* gone */ }
      await hangUp(e.id);
      return;
    }
    if (session) { await onRequest(session, msg); return; }
    if (Array.isArray(msg) && peer === null) { await onSignIn(e.id, msg); return; }

    // the computer's hello
    if (pairing?.state !== 'open') { await refuse(e.id, 'used'); return; }
    try {
      const shown = pairing.receiveHello(msg, now());
      stopQuiet(e.id);   // the rider takes the time they need
      peer = e.id;
      asking = { code: shown.code, deviceName: shown.deviceName };
      status({ state: 'confirm', code: shown.code, deviceName: shown.deviceName });
    } catch (err) {
      const code = err instanceof PairingError ? err.code : 'bad-message';
      await refuse(e.id, code);
      // too many bad tries, or the code ran out: this code is finished
      // (receiveHello may have closed it: read the state again)
      if (pairing && /** @type {string} */ (pairing.state) === 'closed') await over({ state: 'failed', code });
    }
  }

  /** @param {{id: string}} e */
  async function onClose(e) {
    if (signingIn?.id === e.id) signingIn = null;
    if (!running) return;
    // the computer left: before Allow, this code is over; after, the copy is
    if (session?.id === e.id) await left(session, { state: 'done', recordsSent: session.responder.recordsSent });
    else if (peer === e.id && pairing?.state === 'awaiting-approval') await over({ state: 'failed', code: 'closed' });
  }

  /** (re)starts the server; throws what the native side threw @param {boolean} awake @param {boolean} ask */
  async function listen(awake, ask) {
    await stop();
    offline = null;
    const wanted = port?.get() ?? 0;
    try {
      try {
        served = await link.start({ port: wanted, awake, ask });
      } catch (err) {
        if (!wanted || startFailure(err) !== 'unknown') throw err;
        served = await link.start({ port: 0, awake, ask });   // something else has the port now
      }
    } catch (err) {
      offline = startFailure(err);
      throw err;
    }
    if (grants) port?.set(served.port);
    running = true;
    const serialized = (/** @type {(e: any) => Promise<void>} */ fn) => (/** @type {any} */ e) => {
      queue = queue.then(() => fn(e)).catch((err) => console.error(':phone-host', err));
    };
    offs = [
      // every new connection must sign in (or say hello) in time: its own timer, whatever an
      // earlier connection is still doing (its close may be handled later, in turn)
      link.on('open', (e) => { if (grants) hangUpAfter(e.id, signInMs); }),
      link.on('message', serialized(onMessage)),
      link.on('close', serialized(onClose)),
    ];
  }

  /** @template T @param {() => Promise<T>} fn @returns {Promise<T>} */
  const inTurn = (fn) => {
    const run = turn.then(fn);
    turn = run.then(() => {}, () => {});
    return run;
  };

  return Object.freeze({
    get running() { return running; },
    get asking() { return asking; },
    /** the grant of the computer that is connected now */
    get connected() { return session?.grantId ?? null; },
    /** why computers can't reach this phone now: a start failure's code */
    get offline() { return offline; },

    /**
     * Serve the computers the rider allowed before, without a code. Call it
     * again when the network may have changed: it listens on the new address,
     * unless a computer is connected or a code is showing.
     * @param {{ask?: boolean}} [o] ask: the rider tapped Allow, so Android may ask them
     * @returns {Promise<boolean>} whether it serves
     */
    serve: ({ ask = false } = {}) => inTurn(async () => {
      if (pairing || session) return running;
      if (!keepServing()) { offline = null; await stop(); return false; }
      try {
        await listen(false, ask);
      } catch (err) {
        status({ state: 'offline', code: startFailure(err) });
        return false;
      }
      status({ state: 'serving' });
      return true;
    }),

    /** serve, and make the link to show (as a QR code and to copy) */
    start: () => inTurn(async () => {
      const rider = riderPubkey();
      if (!rider) { await stop(); status({ state: 'failed', code: 'unavailable' }); return null; }
      status({ state: 'starting' });
      try {
        await listen(true, true);
      } catch (err) {
        status({ state: 'failed', code: startFailure(err) });
        return null;
      }
      const s = /** @type {NonNullable<typeof served>} */ (served);
      try {
        pairing = createPhonePairing({
          certificateFingerprint: fromBase64Url(s.fingerprint, 32),
          hosts: s.hosts,
          port: s.port,
          riderPubkey: rider,
          now: now(),
          ttlSeconds,
        });
      } catch (err) {
        await over({ state: 'failed', code: err instanceof PairingError ? err.code : 'unknown' });
        return null;
      }
      const left = Math.max(0, pairing.link.expiresAt - now());
      const shown = pairing;
      expiry = later(() => { if (pairing === shown && shown.state !== 'enrolled') over({ state: 'failed', code: 'expired' }); }, left * 1000);
      status({ state: 'showing', uri: pairing.uri, expiresAt: pairing.link.expiresAt, hosts: s.hosts });
      return pairing.uri;
    }),

    /** the rider tapped Allow */
    async allow() {
      if (!running || !pairing || !peer || pairing.state !== 'awaiting-approval') return false;
      const id = peer;
      const { channel, frame, grant } = pairing.approve(now(), features);
      clearTimeout(expiry);
      try {
        grants?.add(grant);   // first: a computer the phone can't remember gets nothing
      } catch (err) {
        console.error(':phone-host', err);
        channel.close();
        await hangUp(id);
        await over({ state: 'failed', code: 'unknown' });
        return false;
      }
      openSession(id, grant, channel, true);
      status({ state: 'allowed', deviceName: asking?.deviceName });
      await link.send(id, JSON.stringify(frame));
      return true;
    },

    /** the rider tapped Don't allow */
    async deny() {
      if (!running || !pairing) return;
      const id = peer;
      pairing.deny();
      peer = null;
      if (id) await refuse(id, 'not-allowed');
      await over({ state: 'denied' });
    },

    /** what a computer may do, from now on; it hears so if it is connected @param {string} id @param {unknown} scopes */
    async setScopes(id, scopes) {
      const grant = grants?.setScopes(id, scopes) ?? null;
      const s = session;
      if (grant && served && s && s.grantId === id && !s.byCode && !s.channel.closed) {
        await link.send(s.id, JSON.stringify(s.channel.seal(welcomeMessage(grant, served, features))));
      }
      return grant;
    },

    /**
     * Takes a computer's access away, now: stored first, then its connection
     * is cut. Nothing waits for what the phone was still sending.
     * @param {string} id
     */
    async revoke(id) {
      if (!grants) return;
      const name = grants.get(id)?.name ?? '';
      /** @type {unknown} */
      let failure = null;
      try { grants.revoke(id); } catch (err) { failure = err; }   // refused from here on either way
      const s = session;
      if (s && s.grantId === id) {
        const bye = s.channel.closed ? null : s.channel.seal({ type: 'error', code: 'revoked' });
        endSession();
        if (s.byCode) endPairing();
        if (bye) { try { await link.send(s.id, JSON.stringify(bye)); } catch { /* gone */ } }
        await hangUp(s.id);
        await sleep();
      }
      grants.log({ grant: id, name, action: 'access', op: 'revoke', code: 'ok' });
      status({ state: 'revoked', grant: id, deviceName: name });
      if (!pairing && !session && !keepServing()) await stop();
      if (failure) throw failure;
    },

    /** the rider left the screen, or tapped Cancel: a computer that signed in stays */
    async cancel() {
      if (session?.byCode) await hangUp(session.id);
      if (pairing || !grants) await over({ state: 'cancelled' });
    },

    /** stop serving altogether */
    stop: () => inTurn(() => stop()),
  });
}

export { createPhoneHost };
