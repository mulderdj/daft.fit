// Circle Live Beacon (Phase 9c): a ride's live position and numbers for one
// circle, through the rider's own relays, with no server of ours.
//
// Each update is NIP-78 app data (kind 30078, addressable: the newest replaces
// the last), signed by a throwaway session key and encrypted with NIP-44 v2
// under a key derived from the circle's current epoch key. Relays see neither
// the circle nor the rider: the `h` tag is an HMAC of the epoch key, and the
// rider's key appears only inside the encrypted payload, as the binding the
// phone signed once: "this session key speaks for me in this circle, for this
// beacon, until …". Members drop an update whose binding doesn't check out.
//
// See docs/superpowers/spec-live-beacon.md, sections 3 to 5.

import * as nip44 from "nostr-tools/nip44";
import { finalizeEvent, generateSecretKey, getPublicKey, type Event as NostrEvent } from "nostr-tools/pure";
import { hkdf } from "@noble/hashes/hkdf.js";
import { hmac } from "@noble/hashes/hmac.js";
import { sha256 } from "@noble/hashes/sha2.js";
import { bytesToHex, hexToBytes, utf8ToBytes } from "@noble/hashes/utils.js";
import { base64ToBytes } from "./crypto";
import { verifySignedEvent } from "./nostr";
import { assertNoSecrets } from "./device-sync";
import { haversineM, type PrivacyZone } from "./share-privacy";

export const LIVE_KIND = 30078 as const;
export const LIVE_D_PREFIX = "daft.fit:live:" as const;
export const LIVE_BINDING_D_PREFIX = "daft.fit:live-binding:" as const;
export const LIVE_VERSION = 1 as const;

/** A point older than this is never sent, and shows as stale to members. */
export const LIVE_STALE_MS = 60_000;
/** Members hide a beacon with nothing new for this long. */
export const LIVE_HIDE_AFTER_MS = 10 * 60_000;
/** Relays that honour NIP-40 drop a live point after this; an ended one after the second. */
export const LIVE_EXPIRE_S = 180;
export const LIVE_ENDED_EXPIRE_S = 600;
/** How long the phone's binding vouches for a session key. */
export const LIVE_BINDING_TTL_S = 12 * 3600;

const HEX32 = /^[0-9a-f]{32}$/;
const HEX64 = /^[0-9a-f]{64}$/;
const HEX16 = /^[0-9a-f]{16}$/;

export type LiveStatus = "live" | "hidden" | "ended";

export interface LivePoint {
  status: LiveStatus;
  seq: number;
  /** sample time, ms since 1970 */
  t: number;
  pos: { lat: number; lon: number } | null;
  speed: number | null;
  power: number | null;
  hr: number | null;
  cadence: number | null;
  dist: number | null;
  elapsed: number | null;
  sport: "cycling" | "running" | null;
  /** metres climbed so far (the circle's elevation switch) */
  climb?: number | null;
  /** heart rate zone 1–5 and power zone 1–7, from the rider's own thresholds (thresholds switch) */
  zones?: { hr: number | null; power: number | null } | null;
  /** the workout step now, and what it asks for (plan switch) */
  step?: LiveStep | null;
}

/** A workout step: which one of how many, seconds left, and its targets (speed in m/s). */
export interface LiveStep {
  i: number;
  n: number;
  left: number | null;
  target: { power: number | null; speed: number | null; cadence: number | null; hr: number | null };
}

export interface LiveBinding { beacon: string; session: string; circle: string; epoch: string; until: number }

interface Template { kind: number; created_at: number; tags: string[][]; content: string }

// ---------- keys ----------

/** A new beacon id: 16 random bytes, hex. */
export const newBeaconId = (): string => bytesToHex(globalThis.crypto.getRandomValues(new Uint8Array(16)));

/** A throwaway session key: its secret stays in memory and is wiped on stop. */
export function newSessionKey(): { secret: Uint8Array; pubkey: string } {
  const secret = generateSecretKey();
  return { secret, pubkey: getPublicKey(secret) };
}

/** The circle's live tag for this epoch: first 16 bytes of HMAC-SHA256(epochKey, "daft.fit live tag v1"), hex. */
export function liveCircleTag(epochKey: string): string {
  return bytesToHex(hmac(sha256, base64ToBytes(epochKey), utf8ToBytes("daft.fit live tag v1")).slice(0, 16));
}

/** The NIP-44 conversation key for one beacon: HKDF-SHA256(epochKey, salt "daft.fit live", info beaconId). */
export function liveConversationKey(epochKey: string, beaconId: string): Uint8Array {
  if (!HEX32.test(beaconId)) throw new Error("bad beacon id");
  return hkdf(sha256, base64ToBytes(epochKey), utf8ToBytes("daft.fit live"), hexToBytes(beaconId), 32);
}

// ---------- the binding ----------

/** What the phone signs once per beacon (and again on a new epoch), with the rider's key. Never published. */
export function liveBindingTemplate(
  { beacon, session, circle, epoch, nowS }: { beacon: string; session: string; circle: string; epoch: string; nowS: number },
): Template {
  const binding: LiveBinding = { beacon, session, circle, epoch, until: nowS + LIVE_BINDING_TTL_S };
  return {
    kind: LIVE_KIND,
    created_at: nowS,
    tags: [["d", `${LIVE_BINDING_D_PREFIX}${beacon}`]],
    content: JSON.stringify(binding),
  };
}

/** The binding a signed event carries, when it checks out: signed by a member, for this beacon, not yet over. */
export function readLiveBinding(
  event: unknown,
  { beacon, circle, epoch, members, nowS }: { beacon: string; circle: string; epoch: string; members: readonly string[]; nowS: number },
): (LiveBinding & { rider: string }) | null {
  const verified = verifySignedEvent(event);
  if (!verified || verified.kind !== LIVE_KIND) return null;
  if (verified.tags.find((t) => t[0] === "d")?.[1] !== `${LIVE_BINDING_D_PREFIX}${beacon}`) return null;
  if (!members.includes(verified.pubkey)) return null;
  let b: Record<string, unknown>;
  try { b = JSON.parse(verified.content); } catch { return null; }
  if (!b || typeof b !== "object") return null;
  if (b.beacon !== beacon || b.circle !== circle || b.epoch !== epoch) return null;
  if (typeof b.session !== "string" || !HEX64.test(b.session)) return null;
  if (typeof b.until !== "number" || !(b.until > nowS) || b.until > nowS + LIVE_BINDING_TTL_S + 60) return null;
  return { beacon, circle, epoch, session: b.session, until: b.until, rider: verified.pubkey };
}

// ---------- what is sent ----------

const num = (v: unknown, min: number, max: number, digits = 0): number | null => {
  if (typeof v !== "number" || !Number.isFinite(v) || v < min || v > max) return null;
  const f = 10 ** digits;
  return Math.round(v * f) / f;
};

/** A live sample as the beacon sends it, after the rider's privacy rules. */
export function redactLivePoint(
  sample: {
    t: number; lat?: number | null; lon?: number | null; speed?: number | null; power?: number | null;
    hr?: number | null; cadence?: number | null; dist?: number | null; elapsed?: number | null;
    sport?: "cycling" | "running" | null;
    climb?: number | null; hrZone?: number | null; powerZone?: number | null; step?: unknown;
  },
  rules: {
    zones: readonly PrivacyZone[]; trimM: number; gps: boolean; powerHr: boolean;
    cadence?: boolean; elevation?: boolean; thresholds?: boolean; plan?: boolean;
  },
): Omit<LivePoint, "seq"> {
  const cadenceOn = rules.cadence ?? rules.powerHr;
  const lat = num(sample.lat, -90, 90, 5), lon = num(sample.lon, -180, 180, 5);
  const hasFix = lat !== null && lon !== null && !(lat === 0 && lon === 0);
  const dist = num(sample.dist, 0, 2_000_000, 0);
  const inZone = hasFix && rules.zones.some((z) => haversineM(z.lat, z.lon, lat as number, lon as number) <= z.radiusM);
  // no position until the rider is trimM along the route; the finish is a zone's job
  const beforeTrim = hasFix && (dist ?? 0) < rules.trimM;
  const hidden = hasFix && rules.gps && (inZone || beforeTrim);
  return {
    status: hidden ? "hidden" : "live",
    t: Math.round(sample.t),
    pos: hasFix && rules.gps && !hidden ? { lat: lat as number, lon: lon as number } : null,
    speed: num(sample.speed, 0, 40, 2),
    power: rules.powerHr ? num(sample.power, 0, 3000) : null,
    hr: rules.powerHr ? num(sample.hr, 20, 250) : null,
    cadence: cadenceOn ? num(sample.cadence, 0, 300) : null,
    dist,
    elapsed: num(sample.elapsed, 0, 7 * 86400),
    sport: sample.sport === "running" || sample.sport === "cycling" ? sample.sport : null,
    climb: rules.elevation ? num(sample.climb, 0, 20_000) : null,
    zones: rules.thresholds && rules.powerHr
      ? readZones({ hr: sample.hrZone, power: sample.powerZone })
      : null,
    step: rules.plan ? readStep(sample.step) : null,
  };
}

function readZones(z: unknown): LivePoint["zones"] {
  if (!z || typeof z !== "object") return null;
  const v = z as Record<string, unknown>;
  const hr = num(v.hr, 1, 5), power = num(v.power, 1, 7);
  return hr === null && power === null ? null : { hr, power };
}

function readStep(st: unknown): LiveStep | null {
  if (!st || typeof st !== "object") return null;
  const v = st as Record<string, unknown>;
  const n = num(v.n, 1, 500), i = num(v.i, 1, 500);
  if (n === null || i === null || i > n) return null;
  const t = (v.target && typeof v.target === "object" ? v.target : {}) as Record<string, unknown>;
  return {
    i, n, left: num(v.left, 0, 86_400),
    target: { power: num(t.power, 1, 3000), speed: num(t.speed, 0.1, 40, 2), cadence: num(t.cadence, 1, 300), hr: num(t.hr, 20, 250) },
  };
}

/** The last update of a beacon: no place, no numbers. */
export const endedLivePoint = (seq: number, t: number): LivePoint => ({
  status: "ended", seq, t, pos: null, speed: null, power: null, hr: null, cadence: null, dist: null, elapsed: null, sport: null,
});

/** A beacon update, encrypted for the circle and ready to sign with the session key. */
export function buildLiveEvent(
  { beacon, epochKey, binding, point, nowS }: { beacon: string; epochKey: string; binding: NostrEvent; point: LivePoint; nowS: number },
): Template {
  const payload = { v: LIVE_VERSION, ...point, binding };
  // the binding is the rider's signed event, which carries no secret: checked with the rest
  assertNoSecrets(payload);
  const content = nip44.v2.encrypt(JSON.stringify(payload), liveConversationKey(epochKey, beacon));
  const expires = nowS + (point.status === "ended" ? LIVE_ENDED_EXPIRE_S : LIVE_EXPIRE_S);
  return {
    kind: LIVE_KIND,
    created_at: nowS,
    tags: [
      ["d", `${LIVE_D_PREFIX}${beacon}`],
      ["h", liveCircleTag(epochKey)],
      ["expiration", String(expires)],
      ["alt", "Encrypted DAFT.fit live update"],
    ],
    content,
  };
}

/** Signs an update with the session key. */
export const signLiveEvent = (template: Template, sessionSecret: Uint8Array): NostrEvent => finalizeEvent(template, sessionSecret);

// ---------- what a member reads ----------

export interface OpenedLive {
  beacon: string;
  circle: string;
  /** the rider, from the binding */
  rider: string;
  point: LivePoint;
}

function readPoint(p: Record<string, unknown>): LivePoint | null {
  if (p.v !== LIVE_VERSION) return null;
  if (p.status !== "live" && p.status !== "hidden" && p.status !== "ended") return null;
  if (typeof p.seq !== "number" || !Number.isInteger(p.seq) || p.seq < 0) return null;
  if (typeof p.t !== "number" || !Number.isFinite(p.t)) return null;
  let pos: LivePoint["pos"] = null;
  if (p.pos && typeof p.pos === "object") {
    const q = p.pos as Record<string, unknown>;
    const lat = num(q.lat, -90, 90, 5), lon = num(q.lon, -180, 180, 5);
    if (lat === null || lon === null) return null;
    pos = { lat, lon };
  }
  // a hidden or ended point never carries a place
  if (p.status !== "live" && pos) return null;
  return {
    status: p.status, seq: p.seq, t: p.t, pos,
    speed: num(p.speed, 0, 40, 2), power: num(p.power, 0, 3000), hr: num(p.hr, 20, 250), cadence: num(p.cadence, 0, 300),
    dist: num(p.dist, 0, 2_000_000), elapsed: num(p.elapsed, 0, 7 * 86400),
    sport: p.sport === "running" || p.sport === "cycling" ? p.sport : null,
    climb: num(p.climb, 0, 20_000),
    zones: readZones(p.zones),
    step: readStep(p.step),
  };
}

/**
 * Opens a beacon update. `circleFor` gives, for an `h` tag, the circle, epoch,
 * epoch key and members we hold (null when it isn't one of ours); `lastSeq`
 * the highest `seq` already seen for this beacon. Null for anything that
 * doesn't check out: a bad signature, a tag we can't read, a binding not signed
 * by a member, for another beacon, session or epoch, or over; an old `seq`.
 */
export function openLiveEvent(
  event: unknown,
  { circleFor, lastSeq = () => -1, nowS }: {
    circleFor: (tag: string) => { circle: string; epoch: string; key: string; members: readonly string[] } | null;
    lastSeq?: (beacon: string) => number;
    nowS: number;
  },
): OpenedLive | null {
  const verified = verifySignedEvent(event);
  if (!verified || verified.kind !== LIVE_KIND) return null;
  const d = verified.tags.find((t) => t[0] === "d")?.[1] ?? "";
  const tag = verified.tags.find((t) => t[0] === "h")?.[1] ?? "";
  if (!d.startsWith(LIVE_D_PREFIX) || !HEX32.test(tag)) return null;
  const beacon = d.slice(LIVE_D_PREFIX.length);
  if (!HEX32.test(beacon)) return null;
  const c = circleFor(tag);
  if (!c || !HEX16.test(c.epoch)) return null;
  let payload: Record<string, unknown>;
  try {
    payload = JSON.parse(nip44.v2.decrypt(verified.content, liveConversationKey(c.key, beacon)));
  } catch {
    return null;
  }
  if (!payload || typeof payload !== "object") return null;
  const binding = readLiveBinding(payload.binding, { beacon, circle: c.circle, epoch: c.epoch, members: c.members, nowS });
  if (!binding || binding.session !== verified.pubkey) return null;
  const point = readPoint(payload);
  if (!point || point.seq <= lastSeq(beacon)) return null;
  return { beacon, circle: c.circle, rider: binding.rider, point };
}

// ---------- timing ----------

/** Whether a member shows this point as stale (greyed, "Last update 2 min ago"). */
export const isLiveStale = (point: Pick<LivePoint, "t">, nowMs: number): boolean => nowMs - point.t > LIVE_STALE_MS;

/** Whether a member still shows the beacon: ended ones for 10 min, live ones until 10 min without news. */
export const isLiveShown = (point: Pick<LivePoint, "t">, nowMs: number): boolean => nowMs - point.t <= LIVE_HIDE_AFTER_MS;

/** Whether a waiting point may still go: one older than 60 s is dropped, never sent. */
export const isLiveSendable = (point: Pick<LivePoint, "t">, nowMs: number): boolean => nowMs - point.t <= LIVE_STALE_MS;

/**
 * Seconds between updates: 15 while moving in the foreground (5 for a coached circle); 30 in the
 * background, below 30 % battery, or after a relay refused; 60 below 15 % or
 * after standing still more than 2 min.
 */
export function liveIntervalS(
  { background = false, battery = null, refused = false, stillS = 0, coach = false }:
  { background?: boolean; battery?: number | null; refused?: boolean; stillS?: number; coach?: boolean },
): 5 | 15 | 30 | 60 {
  if ((battery !== null && battery < 0.15) || stillS > 120) return 60;
  if (background || (battery !== null && battery < 0.3) || refused) return 30;
  // a circle whose owner asked for coach updates: every 5 s while the app is open
  return coach ? 5 : 15;
}
