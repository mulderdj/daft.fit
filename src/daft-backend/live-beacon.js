// @ts-check
//
// Circle Live Beacon (Phase 9c): sending the rider's own beacon, and following
// the beacons of the circles they are in. Protocol in
// daft-protocol/live-beacon.ts; spec in docs/superpowers/spec-live-beacon.md.
//
// Sending: on start, a beacon id and a throwaway session key; the rider's key
// signs the binding once (again when the circle's epoch changes). Samples come
// in as often as they like; one waits at a time, a newer one replaces it, and
// at each tick the waiting one goes if it is under 60 s old. Updates go to the
// rider's relays once, never through the outbox. Stop sends a last "ended"
// update and wipes the session secret.
//
// Following: every 15 s, ask the rider's relays for updates tagged with the
// circles' live tags, open them, and keep per beacon the newest point and the
// trail since this page opened, in memory only.
//

import { finalizeEvent } from 'nostr-tools/pure';
import {
  newBeaconId, newSessionKey, liveCircleTag, liveBindingTemplate, redactLivePoint, endedLivePoint,
  buildLiveEvent, signLiveEvent, openLiveEvent, isLiveSendable, isLiveShown, liveIntervalS, LIVE_KIND,
} from '../daft-protocol/live-beacon.js';

const FOLLOW_EVERY_MS = 15_000;
const COACH_FOLLOW_MS = 5_000;
const TRAIL_MAX = 2000;
// what a coach's sparkline shows
const HISTORY_MS = 10 * 60_000;
// a rider who moved less than this in a tick is standing still
const STILL_M = 10;

/**
 * @typedef {{t: number, lat?: number | null, lon?: number | null, speed?: number | null, power?: number | null,
 *   hr?: number | null, cadence?: number | null, dist?: number | null, elapsed?: number | null,
 *   sport?: 'cycling' | 'running' | null, climb?: number | null, hrZone?: number | null, powerZone?: number | null,
 *   step?: {i: number, n: number, left: number | null, target: Record<string, number | null>} | null}} LiveSample
 * @typedef {{circle: string, epoch: string, key: string, members: string[], coach?: boolean}} LiveKey
 */

/**
 * @param {{
 *   sharing: {publishNow: (e: any) => Promise<{sent: number, failed: number}>, query: (f: any[], o?: any) => Promise<any[]>},
 *   circles: {liveKeyOf: (id: string) => LiveKey | null, liveKeys: () => LiveKey[], categoriesOf: (id: string) => Record<string, boolean>},
 *   getSecretKey: () => Uint8Array | null,
 *   getSettings: () => {zones: Array<{lat: number, lon: number, radiusM: number}>, trimM: number},
 *   getPubkey?: () => string,
 *   now?: () => number,
 *   setTimer?: (fn: () => void, ms: number) => any,
 *   clearTimer?: (t: any) => void,
 *   onChange?: (what: 'sending' | 'following') => void,
 *   getConditions?: () => {background?: boolean, battery?: number | null},
 * }} options
 */
export function createLiveBeacon({
  sharing, circles, getSecretKey, getSettings, getPubkey = () => '', now = Date.now,
  setTimer = (fn, ms) => setTimeout(fn, ms), clearTimer = (t) => clearTimeout(t),
  onChange = () => {}, getConditions = () => ({}),
}) {
  /** @type {null | {beacon: string, circle: string, session: {secret: Uint8Array, pubkey: string}, binding: any, epoch: string, seq: number, pending: LiveSample | null, timer: any, refused: boolean, hidden: boolean, coach: boolean, stillSince: number, lastPos: {lat: number, lon: number} | null}} */
  let live = null;

  const nowS = () => Math.floor(now() / 1000);

  /** Signs the binding with the rider's key, for the circle's current epoch. */
  function bind(/** @type {NonNullable<typeof live>} */ b, /** @type {LiveKey} */ k) {
    const sk = getSecretKey();
    if (!sk) throw new Error('Start sharing live from your phone');
    b.binding = finalizeEvent(liveBindingTemplate({ beacon: b.beacon, session: b.session.pubkey, circle: k.circle, epoch: k.epoch, nowS: nowS() }), sk);
    b.epoch = k.epoch;
  }

  /**
   * Starts a beacon for one circle. Throws when the circle has no current key
   * or this device has no rider key.
   * @param {string} circle
   */
  function start(circle) {
    if (live) stop();
    const k = circles.liveKeyOf(circle);
    if (!k) throw new Error('Not a circle you can share with');
    const b = { beacon: newBeaconId(), circle, session: newSessionKey(), binding: null, epoch: '', seq: 0, pending: null, timer: null, refused: false, hidden: false, coach: Boolean(k.coach), stillSince: now(), lastPos: null };
    bind(b, k);
    live = b;
    schedule(0);
    onChange('sending');
    return { beacon: b.beacon };
  }

  /** A new live sample: it waits for the next tick, replacing any older one. @param {LiveSample} sample */
  function push(sample) {
    if (!live) return;
    live.pending = sample;
  }

  function schedule(/** @type {number} */ ms) {
    if (!live) return;
    clearTimer(live.timer);
    live.timer = setTimer(() => { tick().catch(() => {}); }, ms);
  }

  /** Moved less than STILL_M since the last point: how long standing. */
  function stillS(/** @type {NonNullable<typeof live>} */ b, /** @type {LiveSample} */ s) {
    if (Number.isFinite(s.lat) && Number.isFinite(s.lon)) {
      const p = { lat: /** @type {number} */ (s.lat), lon: /** @type {number} */ (s.lon) };
      const moved = !b.lastPos || Math.hypot((p.lat - b.lastPos.lat) * 111_320, (p.lon - b.lastPos.lon) * 111_320 * Math.cos(p.lat * Math.PI / 180)) > STILL_M;
      if (moved) { b.stillSince = now(); b.lastPos = p; }
    } else if ((s.speed ?? 0) > 0.5) {
      b.stillSince = now();
    }
    return (now() - b.stillSince) / 1000;
  }

  /** Sends the waiting point if it is fresh; then waits the interval the conditions ask for. */
  async function tick() {
    const b = live;
    if (!b) return;
    const s = b.pending;
    b.pending = null;
    let still = 0;
    if (s && isLiveSendable(s, now())) {
      still = stillS(b, s);
      const k = circles.liveKeyOf(b.circle);
      if (!k) { stop({ send: false }); return; }
      // a new epoch: the next update goes under its key, vouched for again
      if (k.epoch !== b.epoch) bind(b, k);
      const cats = circles.categoriesOf(b.circle) ?? {};
      const settings = getSettings();
      const point = { ...redactLivePoint(s, {
        zones: settings.zones ?? [], trimM: settings.trimM ?? 300,
        gps: Boolean(cats.gps), powerHr: Boolean(cats.power && cats.hr),
        cadence: Boolean(cats.cadence ?? (cats.power && cats.hr)), elevation: Boolean(cats.elevation),
        thresholds: Boolean(cats.thresholds), plan: Boolean(cats.plan),
      }), seq: ++b.seq };
      b.coach = Boolean(k.coach);
      const event = signLiveEvent(buildLiveEvent({ beacon: b.beacon, epochKey: k.key, binding: b.binding, point, nowS: nowS() }), b.session.secret);
      const hidden = point.status === 'hidden';
      if (hidden !== b.hidden) { b.hidden = hidden; onChange('sending'); }
      try {
        const r = await sharing.publishNow(event);
        b.refused = r.sent === 0;
      } catch {
        b.refused = true;
      }
    }
    if (live !== b) return;
    const c = getConditions();
    schedule(liveIntervalS({ background: c.background, battery: c.battery ?? null, refused: b.refused, stillS: still, coach: b.coach }) * 1000);
  }

  /**
   * Ends the beacon: a last update without place or numbers replaces the live
   * one on the relays, and the session secret is wiped.
   * @param {{send?: boolean}} [opts]
   */
  function stop({ send = true } = {}) {
    const b = live;
    if (!b) return Promise.resolve();
    live = null;
    clearTimer(b.timer);
    onChange('sending');
    let sent = Promise.resolve();
    const k = send ? circles.liveKeyOf(b.circle) : null;
    if (k) {
      try {
        if (k.epoch !== b.epoch) bind(b, k);
        const event = signLiveEvent(buildLiveEvent({ beacon: b.beacon, epochKey: k.key, binding: b.binding, point: endedLivePoint(b.seq + 1, now()), nowS: nowS() }), b.session.secret);
        sent = sharing.publishNow(event).then(() => {}, () => {});
      } catch { /* the ride stopped either way */ }
    }
    b.session.secret.fill(0);
    return sent;
  }

  /** What the rider is sharing now, for the pill. */
  const sending = () => (live ? { circle: live.circle, hidden: live.hidden } : null);

  // ---------- following the circles' beacons ----------

  /** @type {Map<string, {beacon: string, circle: string, rider: string, point: import('../daft-protocol/live-beacon.js').LivePoint, trail: Array<{lat: number, lon: number}>, history: Array<{t: number, power: number | null, hr: number | null}>}>} */
  const beacons = new Map();
  /** @type {any} */
  let followTimer = null;
  let following = false;
  /** @type {(o: {beacon: string, circle: string, rider: string}) => void} */
  let wentLive = () => {};

  /** Asks the relays for the circles' updates once, and keeps what opens. */
  async function poll() {
    const keys = circles.liveKeys();
    if (!keys.length) return false;
    /** @type {Map<string, LiveKey>} */
    const byTag = new Map(keys.map((k) => [liveCircleTag(k.key), k]));
    const events = await sharing.query([{ kinds: [LIVE_KIND], '#h': [...byTag.keys()], since: nowS() - 600 }]);
    let changed = false;
    const me = getPubkey();
    for (const ev of events.sort((a, b) => a.created_at - b.created_at)) {
      const opened = openLiveEvent(ev, {
        circleFor: (tag) => byTag.get(tag) ?? null,
        lastSeq: (beacon) => beacons.get(beacon)?.point.seq ?? -1,
        nowS: nowS(),
      });
      if (!opened || opened.rider === me) continue;
      const known = beacons.get(opened.beacon);
      const trail = known?.trail ?? [];
      if (opened.point.pos) { trail.push(opened.point.pos); if (trail.length > TRAIL_MAX) trail.shift(); }
      const history = (known?.history ?? []).filter((h) => opened.point.t - h.t <= HISTORY_MS);
      if (opened.point.status !== 'ended') history.push({ t: opened.point.t, power: opened.point.power, hr: opened.point.hr });
      beacons.set(opened.beacon, { ...opened, trail, history });
      changed = true;
      if (!known && opened.point.status !== 'ended') wentLive(opened);
    }
    // a beacon with nothing new for 10 min goes
    for (const [id, b] of beacons) if (!isLiveShown(b.point, now())) { beacons.delete(id); changed = true; }
    if (changed) onChange('following');
    return changed;
  }


  /**
   * Follows the circles' beacons every 15 s until unfollow().
   * @param {{onWentLive?: (o: {beacon: string, circle: string, rider: string}) => void}} [opts]
   */
  function follow({ onWentLive } = {}) {
    if (onWentLive) wentLive = onWentLive;
    if (following) return;
    following = true;
    const loop = () => {
      if (!following) return;
      // a coached circle: every 5 s, as its riders send
      const every = circles.liveKeys().some((k) => k.coach) ? COACH_FOLLOW_MS : FOLLOW_EVERY_MS;
      poll().catch(() => {}).finally(() => { if (following) followTimer = setTimer(loop, every); });
    };
    loop();
  }

  function unfollow() {
    following = false;
    clearTimer(followTimer);
  }

  /** The beacons of one circle (or all), newest first. @param {string} [circle] */
  const liveIn = (circle) => [...beacons.values()].filter((b) => !circle || b.circle === circle).sort((a, b) => b.point.t - a.point.t);

  return { start, push, stop, tick, sending, follow, unfollow, poll, liveIn };
}
