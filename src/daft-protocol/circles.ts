// Training circles (Phase 9 Batch 3): the messages that run a circle, and
// its encrypted posts.
//
// Control messages (invite, accept, key, leave, removed) travel only inside
// NIP-59 gift wraps: relays see a one-time sender key and the recipient, never
// who sent what to whom or that it is about a circle. A circle has one epoch
// key at a time (AES-256-GCM); the owner makes a new one whenever a member
// joins, leaves or is removed, and sends it to each member, so a new member
// can't read what came before and a removed one can't read what comes after.
//
// A circle post is NIP-78 app data (kind 30078) whose content is encrypted
// with the epoch key, bound to its `d` tag. A .fit goes to Blossom encrypted
// once with its own key; that key travels inside the post.

import * as nip44 from "nostr-tools/nip44";
import * as nip59 from "nostr-tools/nip59";
import { getPublicKey } from "nostr-tools/pure";
import { aesGcmDecrypt, aesGcmEncrypt, base64ToBytes, bytesToBase64, generateAes256Key } from "./crypto";
import { CIRCLE_POST_D_PREFIX, CIRCLE_POST_KIND } from "./share-endpoints";
import type { SharedSummary } from "./share-privacy";
import { cleanRelays } from "./relay-lists";
import { parseChallenge } from "./challenges";
import { verifySignedEvent } from "./nostr";
import type { Event as NostrEvent } from "nostr-tools/pure";

export const CIRCLE_RUMOR_KIND = 1304;
export const GIFT_WRAP_KIND = 1059;
export const CIRCLE_MAX_MEMBERS = 50;
/** A comment on a circle post: its own kind, so comments never crowd posts out of a query. */
export const CIRCLE_COMMENT_KIND = 1305;
export const CIRCLE_COMMENT_MAX = 1000;
const CIRCLE_POST_VERSION = 1;

const HEX16 = /^[0-9a-f]{16}$/;
const HEX32 = /^[0-9a-f]{32}$/;
const HEX64 = /^[0-9a-f]{64}$/;

/** Who may post what in a circle: its admins only, or every member. */
export type CircleWho = "admins" | "all";
/** Live Beacon updates in the circle: every 15 s, or every 5 s for a coach watching (Phase 9c). */
export type CircleLive = "normal" | "coach";
export interface CircleRules { announce: CircleWho; rides: CircleWho; challenges: CircleWho; live?: CircleLive }
export const CIRCLE_RULES: readonly ("announce" | "rides" | "challenges")[] = ["announce", "rides", "challenges"];
/** Announcements by admins; group rides and challenges by anyone. */
export const defaultCircleRules = (): CircleRules => ({ announce: "admins", rides: "all", challenges: "all" });

/** Rules over the defaults; anything else is ignored. */
export function readCircleRules(value: unknown): CircleRules {
  const v = (value && typeof value === "object" ? value : {}) as Record<string, unknown>;
  const out = defaultCircleRules();
  for (const k of CIRCLE_RULES) if (v[k] === "admins" || v[k] === "all") out[k] = v[k] as CircleWho;
  if (v.live === "coach") out.live = "coach";
  return out;
}

export type CircleMessage =
  | { t: "invite"; circle: string; name: string; code: string; mutual: boolean }
  | { t: "accept"; circle: string; code: string }
  | { t: "key"; circle: string; name: string; epoch: string; key: string; members: string[]; /** when the owner made it (ms): the newest key counts, whatever order they arrive in */ at?: number;
      /** admins besides the owner, and the rules; older versions send neither */ admins?: string[]; rules?: CircleRules }
  // the owner changed admins or rules; no new key
  | { t: "rules"; circle: string; admins: string[]; rules: CircleRules; at: number }
  | { t: "leave"; circle: string }
  | { t: "removed"; circle: string }
  // Phase 9b: a member witnessed the athlete's award after re-grading the circle's .fit
  | { t: "witness"; circle: string; coordinate: string; proof: string; sig: string }
  // Mutual follows: "I follow you" or "I no longer do", privately (gift-wrapped,
  // so relays never see who follows whom). circle: the sender's hidden mutual
  // circle, whose keys follow once both follow each other. at (ms): the newest counts.
  | { t: "follow" | "unfollow"; circle: string; at: number };

export interface CirclePostFile { url: string; sha256: string; size: number; key: string }
/** Phase 9b: the athlete's claim for this ride, so circle members can witness it */
export interface CirclePostClaim { coordinate: string; proof: string }
/** A photo on a post: an encrypted image on the writer's file servers, and its size in pixels. */
export interface CirclePostPhoto extends CirclePostFile { w: number; h: number }
/** A route for a group ride: the organiser's .gpx, .tcx or .fit, encrypted, and what it measures. */
export interface CircleRoute extends CirclePostFile { format: "gpx" | "tcx" | "fit"; name: string; distanceM: number; climbM: number | null }
/** An invitation to ride together: when (ms), where to meet, and maybe a route. */
export interface CircleGroupRide { title: string; startAt: number; place: string; route: CircleRoute | null }
/**
 * A post that isn't a ride: some text, a photo or both; an announcement stays
 * on top; a group ride asks who comes; a challenge carries its signed
 * definition (kind 30009), for members to join.
 */
export interface CircleNote {
  type: "post" | "announce" | "ride" | "challenge";
  text: string;
  photo: CirclePostPhoto | null;
  /** All its photos, the first being `photo` (versions before several photos read only that one). */
  photos?: CirclePostPhoto[];
  ride?: CircleGroupRide;
  challenge?: NostrEvent;
  /** Optional encrypted segment/workout asset matching the challenge's `blob` tag. */
  asset?: CirclePostFile | null;
  /** Optional signed child definitions when `challenge` is a multi-part quest. */
  children?: NostrEvent[];
  /** When it was first posted (unix s), on a post its writer edited since; versions before edits skip it. */
  postedAt?: number;
  /** Members named with @ in its text (their keys); versions before mentions skip it. */
  mentions?: string[];
}
/** An answer without text: to a group ride, going or not; to a challenge, joined. */
export type CircleRsvp = "going" | "no" | "joined";
/** A reaction to a post, without text; "none" takes the rider's back. Versions before reactions skip it. */
export const CIRCLE_REACTIONS = ["like", "heart", "fire", "clap", "strong"] as const;
export type CircleReact = (typeof CIRCLE_REACTIONS)[number] | "none";
const isReact = (x: unknown): x is CircleReact => x === "none" || (CIRCLE_REACTIONS as readonly unknown[]).includes(x);
/** A ride (summary) or a note. Versions before notes skip a post without a summary. */
export interface CirclePostPayload { v: number; summary?: SharedSummary; file?: CirclePostFile | null; note?: CircleNote; claim?: CirclePostClaim; /** the rider's name, for the circle only */ by?: string;
  /** photos with a shared ride; versions before them skip it */ photos?: CirclePostPhoto[];
  /** the member's own profile, on their CIRCLE_PROFILE_POST; versions before it skip it */ profile?: CircleProfile }
/** A member's profile in a circle: their photo, an encrypted image (null: none any more). */
export interface CircleProfile { avatar: CirclePostFile | null }
/** The post each member's profile lives on: one per member and circle, replaced when it changes. */
export const CIRCLE_PROFILE_POST = "00000000000000000000000000000001";
/** The most a profile photo may weigh, encrypted (the app keeps them far smaller). */
export const CIRCLE_AVATAR_MAX_BYTES = 80_000;

export const CIRCLE_NOTE_MAX = 4000;
/** The most a photo may weigh, encrypted: the app shrinks one to well under this. */
export const CIRCLE_PHOTO_MAX_BYTES = 600_000;
/** The most photos on one post or shared ride. */
export const CIRCLE_PHOTOS_MAX = 6;
/** The most a route file may weigh, encrypted. */
export const CIRCLE_ROUTE_MAX_BYTES = 3_000_000;

export type ReadRoute = { sha256: string; key: string; format: "gpx" | "tcx" | "fit"; name: string; distanceM: number; climbM: number | null };
export type ReadChallengeAsset = { sha256: string; key: string; kind: "segment" | "workout"; plainSha256: string };
export type ReadPhoto = { sha256: string; key: string; w: number; h: number };
export type ReadNote = {
  type: "post" | "announce" | "ride" | "challenge"; text: string; photo: ReadPhoto | null; photos: ReadPhoto[];
  ride?: { title: string; startAt: number; place: string; route: ReadRoute | null };
  challenge?: NostrEvent;
  asset?: ReadChallengeAsset | null;
  children?: NostrEvent[];
  postedAt?: number;
  mentions?: string[];
};

/** The most members one post or comment may name. */
export const CIRCLE_MENTIONS_MAX = 20;
/** Mentions checked: members' keys, each once, at most CIRCLE_MENTIONS_MAX. */
export function readMentions(value: unknown): string[] {
  if (!Array.isArray(value)) return [];
  return [...new Set(value.filter((k): k is string => typeof k === "string" && HEX64.test(k)))].slice(0, CIRCLE_MENTIONS_MAX);
}

const str = (v: unknown, max: number) => (typeof v === "string" ? v.trim().slice(0, max) : "");

/** A group ride checked field by field, or null. */
function readGroupRide(value: unknown): ReadNote["ride"] | null {
  const v = (value && typeof value === "object" ? value : {}) as Record<string, unknown>;
  const title = str(v.title, 120), place = str(v.place, 200);
  if (!title || !Number.isSafeInteger(v.startAt) || (v.startAt as number) <= 0) return null;
  const r = (v.route && typeof v.route === "object" ? v.route : {}) as Record<string, unknown>;
  const file = readCirclePostFile(r);
  const metres = (n: unknown, max: number) => (typeof n === "number" && Number.isFinite(n) && n >= 0 && n <= max ? Math.round(n) : null);
  const distanceM = metres(r.distanceM, 2_000_000);
  const route = file && (r.format === "gpx" || r.format === "tcx" || r.format === "fit") && distanceM
    ? { ...file, format: r.format, name: str(r.name, 120), distanceM, climbM: metres(r.climbM, 100_000) } as ReadRoute : null;
  return { title, startAt: v.startAt as number, place, route };
}

/** A profile checked: its photo's file, or null for none. */
export function readCircleProfile(value: unknown): { avatar: { sha256: string; key: string } | null } | null {
  if (!value || typeof value !== "object") return null;
  const v = value as Record<string, unknown>;
  return { avatar: v.avatar ? readCirclePostFile(v.avatar) : null };
}

/** One photo checked, or null. */
function readPhoto(value: unknown): ReadPhoto | null {
  const p = (value && typeof value === "object" ? value : {}) as Record<string, unknown>;
  const file = readCirclePostFile(p);
  const size = (n: unknown) => Number.isSafeInteger(n) && (n as number) > 0 && (n as number) <= 8000;
  return file && size(p.w) && size(p.h) ? { ...file, w: p.w as number, h: p.h as number } : null;
}

/** A post's or shared ride's photos, checked, each once, at most CIRCLE_PHOTOS_MAX; `first` (an older single photo) leads. */
export function readCirclePhotos(value: unknown, first: ReadPhoto | null = null): ReadPhoto[] {
  const list = [first, ...(Array.isArray(value) ? value.slice(0, CIRCLE_PHOTOS_MAX * 2).map(readPhoto) : [])];
  const out: ReadPhoto[] = [];
  for (const p of list) if (p && !out.some((o) => o.sha256 === p.sha256) && out.length < CIRCLE_PHOTOS_MAX) out.push(p);
  return out;
}

/** A note checked field by field, or null. */
export function readCircleNote(value: unknown): ReadNote | null {
  const v = (value && typeof value === "object" ? value : {}) as Record<string, unknown>;
  if (v.type !== "post" && v.type !== "announce" && v.type !== "ride" && v.type !== "challenge") return null;
  const text = str(v.text, CIRCLE_NOTE_MAX);
  const photos = readCirclePhotos(v.photos, readPhoto(v.photo));
  const photo = photos[0] ?? null;
  const mentions = readMentions(v.mentions);
  const edited = { ...(Number.isSafeInteger(v.postedAt) && (v.postedAt as number) > 0 ? { postedAt: v.postedAt as number } : {}), ...(mentions.length ? { mentions } : {}) };
  if (v.type === "ride") {
    const ride = readGroupRide(v.ride);
    return ride ? { type: "ride", text, photo, photos, ride, ...edited } : null;
  }
  if (v.type === "challenge") {
    const c = parseChallenge(v.challenge as NostrEvent);   // signed by its issuer, checked here (v1 or v2)
    if (!c) return null;
    let asset: ReadChallengeAsset | null = null;
    if (v.asset && typeof v.asset === "object") {
      const af = readCirclePostFile(v.asset);
      if (af && c.blob) asset = { ...af, kind: c.blob.kind, plainSha256: c.blob.sha256 };
    }
    const children = Array.isArray(v.children)
      ? v.children.slice(0, 12).map((ch) => parseChallenge(ch as NostrEvent)?.event ?? null).filter((ch): ch is NostrEvent => ch !== null)
      : undefined;
    return {
      type: "challenge",
      text,
      photo,
      photos,
      challenge: c.event,
      ...(asset ? { asset } : {}),
      ...(children?.length ? { children } : {}),
      ...edited,
    };
  }
  return text || photo ? { type: v.type, text, photo, photos, ...edited } : null;
}

export interface Template { kind: number; created_at: number; tags: string[][]; content: string }
interface SignedEvent extends Template { id: string; pubkey: string; sig: string }

const isKey = (s: unknown) => {
  try { return typeof s === "string" && base64ToBytes(s).byteLength === 32; } catch { return false; }
};

/** A list of admin keys (members only, when the members are known), or null. */
function readAdmins(value: unknown, members: string[] | null): string[] | null {
  if (!Array.isArray(value) || value.length > CIRCLE_MAX_MEMBERS) return null;
  if (!value.every((m) => typeof m === "string" && HEX64.test(m))) return null;
  return [...new Set(value as string[])].filter((m) => !members || members.includes(m));
}

/** Checks a decrypted control message field by field; anything else is null. */
export function readCircleMessage(value: unknown): CircleMessage | null {
  const v = (value && typeof value === "object" ? value : {}) as Record<string, unknown>;
  if (typeof v.circle !== "string" || !HEX32.test(v.circle)) return null;
  const name = typeof v.name === "string" ? v.name.trim().slice(0, 60) : "";
  switch (v.t) {
    case "invite":
      return typeof v.code === "string" && HEX32.test(v.code) && typeof v.mutual === "boolean"
        ? { t: "invite", circle: v.circle, name, code: v.code, mutual: v.mutual } : null;
    case "accept":
      return typeof v.code === "string" && HEX32.test(v.code) ? { t: "accept", circle: v.circle, code: v.code } : null;
    case "key": {
      const members = Array.isArray(v.members) ? v.members : [];
      if (typeof v.epoch !== "string" || !HEX16.test(v.epoch) || !isKey(v.key)) return null;
      if (members.length > CIRCLE_MAX_MEMBERS || !members.every((m) => typeof m === "string" && HEX64.test(m))) return null;
      const admins = readAdmins(v.admins, members as string[]);
      return { t: "key", circle: v.circle, name, epoch: v.epoch, key: v.key as string, members: members as string[],
        ...(Number.isSafeInteger(v.at) && (v.at as number) > 0 ? { at: v.at as number } : {}),
        ...(admins && v.rules && typeof v.rules === "object" ? { admins, rules: readCircleRules(v.rules) } : {}) };
    }
    case "rules": {
      const admins = readAdmins(v.admins, null);
      if (!admins || !v.rules || typeof v.rules !== "object" || !Number.isSafeInteger(v.at) || (v.at as number) <= 0) return null;
      return { t: "rules", circle: v.circle, admins, rules: readCircleRules(v.rules), at: v.at as number };
    }
    case "leave":
    case "removed":
      return { t: v.t, circle: v.circle };
    case "follow":
    case "unfollow":
      return Number.isSafeInteger(v.at) && (v.at as number) > 0 ? { t: v.t, circle: v.circle, at: v.at as number } : null;
    case "witness":
      return typeof v.coordinate === "string" && /^30009:[0-9a-f]{64}:daft\.fit:challenge:[0-9a-f]{16}$/.test(v.coordinate)
        && typeof v.proof === "string" && v.proof.length <= 1000 && typeof v.sig === "string" && /^[0-9a-f]{128}$/.test(v.sig)
        ? { t: "witness", circle: v.circle, coordinate: v.coordinate, proof: v.proof, sig: v.sig } : null;
    default:
      return null;
  }
}

/** Gift-wraps a control message for one recipient (NIP-59). */
export function wrapCircleMessage(msg: CircleMessage, senderSecretKey: Uint8Array, recipient: string, nowS: number): SignedEvent {
  if (!HEX64.test(recipient)) throw new Error("recipient must be a hex pubkey");
  return nip59.wrapEvent(
    { kind: CIRCLE_RUMOR_KIND, created_at: nowS, tags: [["p", recipient]], content: JSON.stringify(msg) },
    senderSecretKey,
    recipient,
  ) as SignedEvent;
}

/** Opens a gift wrap addressed to us; null for anything that isn't a valid circle message. */
export function unwrapCircleMessage(wrap: unknown, secretKey: Uint8Array): { from: string; msg: CircleMessage; /** when it was sent (s); the wrap's own time is random */ sentAt: number } | null {
  try {
    const w = verifySignedEvent(wrap);
    if (!w || w.kind !== GIFT_WRAP_KIND) return null;
    const me = getPublicKey(secretKey);
    if (!w.tags.some((t) => t[0] === "p" && t[1] === me)) return null;
    const rumor = nip59.unwrapEvent(w as never, secretKey);   // checks the seal's signature and author
    if (rumor.kind !== CIRCLE_RUMOR_KIND || !HEX64.test(rumor.pubkey)) return null;
    const msg = readCircleMessage(JSON.parse(rumor.content));
    return msg ? { from: rumor.pubkey, msg, sentAt: rumor.created_at } : null;
  } catch {
    return null;
  }
}

export const newEpochId = () => bytesHex(globalThis.crypto.getRandomValues(new Uint8Array(8)));
export const newCircleId = () => bytesHex(globalThis.crypto.getRandomValues(new Uint8Array(16)));
export const newEpochKey = () => bytesToBase64(generateAes256Key());

function bytesHex(b: Uint8Array): string {
  return Array.from(b, (x) => x.toString(16).padStart(2, "0")).join("");
}

const enc = new TextEncoder();
const dec = new TextDecoder();

export const circlePostDTag = (circle: string, post: string) => `${CIRCLE_POST_D_PREFIX}${circle}:${post}`;

/** The circle and post a `d` tag names, or null when it isn't a circle post. */
export function readCirclePostDTag(d: unknown): { circle: string; post: string } | null {
  if (typeof d !== "string" || !d.startsWith(CIRCLE_POST_D_PREFIX)) return null;
  const [circle = "", post = ""] = d.slice(CIRCLE_POST_D_PREFIX.length).split(":");
  return HEX32.test(circle) && HEX32.test(post) ? { circle, post } : null;
}

/** An encrypted circle post, ready to sign. */
export async function buildCirclePost(
  { circle, post, epoch, key, payload, nowS }: { circle: string; post: string; epoch: string; key: string; payload: CirclePostPayload; nowS: number },
): Promise<Template> {
  const d = circlePostDTag(circle, post);
  const { nonce, ciphertext } = await aesGcmEncrypt(enc.encode(JSON.stringify(payload)), base64ToBytes(key), enc.encode(d));
  return {
    kind: CIRCLE_POST_KIND,
    created_at: nowS,
    tags: [["d", d], ["epoch", epoch], ["alt", "Encrypted DAFT.fit training circle post"]],
    content: `${bytesToBase64(nonce)}.${bytesToBase64(ciphertext)}`,
  };
}

/** Decrypts a circle post with the epoch key it names; null if we don't have that key or it doesn't open. */
export async function openCirclePost(
  event: SignedEvent,
  keyFor: (circle: string, epoch: string) => string | null,
): Promise<{ circle: string; post: string; author: string; createdAt: number; payload: CirclePostPayload } | null> {
  try {
    const verified = verifySignedEvent(event);
    if (!verified || verified.kind !== CIRCLE_POST_KIND) return null;
    const d = verified.tags.find((t) => t[0] === "d")?.[1];
    const ids = readCirclePostDTag(d);
    const epoch = verified.tags.find((t) => t[0] === "epoch")?.[1] ?? "";
    if (!ids || !HEX16.test(epoch)) return null;
    const key = keyFor(ids.circle, epoch);
    if (!key) return null;
    const [n = "", c = ""] = verified.content.split(".");
    if (!n || !c) return null;
    const plain = await aesGcmDecrypt(base64ToBytes(c), base64ToBytes(key), base64ToBytes(n), enc.encode(d as string));
    const payload = JSON.parse(dec.decode(plain)) as CirclePostPayload;
    if (payload?.v !== CIRCLE_POST_VERSION || !(payload.summary || readCircleNote(payload.note) || (ids.post === CIRCLE_PROFILE_POST && readCircleProfile(payload.profile)))) return null;
    return { ...ids, author: verified.pubkey, createdAt: verified.created_at, payload };
  } catch {
    return null;
  }
}

/** The post a comment is on, as its `a` tag names it. */
export const circlePostCoordinate = (r: { circle: string; post: string; author: string }) => `${CIRCLE_POST_KIND}:${r.author}:${circlePostDTag(r.circle, r.post)}`;

/** An encrypted comment on a circle post, ready to sign. Bound to that post. */
export async function buildCircleComment(
  { ride, epoch, key, text, by, nowS, rsvp, react, mentions }: { ride: { circle: string; post: string; author: string }; epoch: string; key: string; text: string; by: string; nowS: number;
    /** members named with @ in the text: versions before mentions skip it */ mentions?: string[];
    /** an answer to a group ride, without text: versions before group rides skip it */ rsvp?: CircleRsvp;
    /** a reaction, without text: versions before reactions skip it */ react?: CircleReact },
): Promise<Template> {
  const a = circlePostCoordinate(ride);
  const named = readMentions(mentions);
  const body = JSON.stringify({ v: CIRCLE_POST_VERSION, text, ...(by ? { by } : {}), ...(rsvp ? { rsvp } : {}), ...(react ? { react } : {}), ...(named.length ? { mentions: named } : {}) });
  const { nonce, ciphertext } = await aesGcmEncrypt(enc.encode(body), base64ToBytes(key), enc.encode(a));
  return {
    kind: CIRCLE_COMMENT_KIND,
    created_at: nowS,
    tags: [["a", a], ["epoch", epoch], ["alt", "Encrypted DAFT.fit training circle comment"]],
    content: `${bytesToBase64(nonce)}.${bytesToBase64(ciphertext)}`,
  };
}

/** Decrypts a comment on one of `rides`; null if it isn't one, or doesn't open. */
export async function openCircleComment<R extends { circle: string; post: string; author: string }>(
  event: SignedEvent,
  rides: ReadonlyMap<string, R>,
  keyFor: (circle: string, epoch: string) => string | null,
): Promise<{ on: string; author: string; createdAt: number; text: string; by: string; rsvp?: CircleRsvp; react?: CircleReact; mentions?: string[] } | null> {
  try {
    const verified = verifySignedEvent(event);
    if (!verified || verified.kind !== CIRCLE_COMMENT_KIND) return null;
    const a = verified.tags.find((t) => t[0] === "a")?.[1] ?? "";
    const epoch = verified.tags.find((t) => t[0] === "epoch")?.[1] ?? "";
    const ride = rides.get(a);
    const key = ride && HEX16.test(epoch) ? keyFor(ride.circle, epoch) : null;
    if (!key) return null;
    const [n = "", c = ""] = verified.content.split(".");
    if (!n || !c) return null;
    const p = JSON.parse(dec.decode(await aesGcmDecrypt(base64ToBytes(c), base64ToBytes(key), base64ToBytes(n), enc.encode(a))));
    const text = typeof p?.text === "string" ? p.text.trim().slice(0, CIRCLE_COMMENT_MAX) : "";
    const rsvp = p?.rsvp === "going" || p?.rsvp === "no" || p?.rsvp === "joined" ? (p.rsvp as CircleRsvp) : null;
    const react = isReact(p?.react) ? p.react : null;
    if (p?.v !== CIRCLE_POST_VERSION || (!text && !rsvp && !react)) return null;
    const mentions = rsvp || react ? [] : readMentions(p?.mentions);
    return { on: a, author: verified.pubkey, createdAt: verified.created_at, text: rsvp || react ? "" : text, by: typeof p.by === "string" ? p.by : "",
      ...(rsvp ? { rsvp } : react ? { react } : {}), ...(mentions.length ? { mentions } : {}) };
  } catch {
    return null;
  }
}

/** What opens a post's .fit, checked; null when there is none. */
export function readCirclePostFile(value: unknown): { sha256: string; key: string } | null {
  const v = (value && typeof value === "object" ? value : {}) as Record<string, unknown>;
  return typeof v.sha256 === "string" && HEX64.test(v.sha256) && isKey(v.key) ? { sha256: v.sha256, key: v.key as string } : null;
}

/** A .fit encrypted once with a key of its own: nonce || ciphertext. */
export async function encryptFile(bytes: Uint8Array): Promise<{ data: Uint8Array; key: string }> {
  const key = generateAes256Key();
  const { nonce, ciphertext } = await aesGcmEncrypt(bytes, key);
  const data = new Uint8Array(nonce.byteLength + ciphertext.byteLength);
  data.set(nonce);
  data.set(ciphertext, nonce.byteLength);
  return { data, key: bytesToBase64(key) };
}

export async function decryptFile(data: Uint8Array, key: string): Promise<Uint8Array> {
  return aesGcmDecrypt(data.subarray(12), base64ToBytes(key), data.subarray(0, 12));
}

/**
 * Keys kept on this device, encrypted to the rider themselves (NIP-44 with
 * their own key pair), so they are as safe at rest as the sealed rider key.
 */
export function sealForSelf(value: unknown, secretKey: Uint8Array): string {
  const ck = nip44.v2.utils.getConversationKey(secretKey, getPublicKey(secretKey));
  return nip44.v2.encrypt(JSON.stringify(value), ck);
}

export function openForSelf<T>(sealed: string, secretKey: Uint8Array): T {
  const ck = nip44.v2.utils.getConversationKey(secretKey, getPublicKey(secretKey));
  return JSON.parse(nip44.v2.decrypt(sealed, ck)) as T;
}

export { CIRCLE_POST_VERSION };

/** An invite as a link (and QR): daftfit://circle?c=&o=&n=&k=&m= . The code in it lets the holder ask to join. */
export function circleInviteUrl(inv: { circle: string; owner: string; name: string; code: string; mutual: boolean; relays?: readonly string[] }): string {
  const q = new URLSearchParams({ c: inv.circle, o: inv.owner, n: inv.name, k: inv.code, m: inv.mutual ? "1" : "0" });
  // the owner's relays, so the one invited reaches them before knowing their relay list
  for (const r of cleanRelays(inv.relays ?? [])) q.append("r", r);
  return `daftfit://circle?${q.toString()}`;
}

/** Reads a circle invite link; null for anything else (never throws). */
export function parseCircleInviteUrl(text: unknown): { circle: string; owner: string; name: string; code: string; mutual: boolean; relays: string[] } | null {
  try {
    const s = String(text ?? "").trim();
    if (!s.startsWith("daftfit://circle?")) return null;
    const q = new URLSearchParams(s.slice("daftfit://circle?".length));
    const circle = q.get("c") ?? "", owner = q.get("o") ?? "", code = q.get("k") ?? "";
    if (!HEX32.test(circle) || !HEX64.test(owner) || !HEX32.test(code)) return null;
    return { circle, owner, name: (q.get("n") ?? "").trim().slice(0, 60), code, mutual: q.get("m") !== "0", relays: cleanRelays(q.getAll("r")) };
  } catch {
    return null;
  }
}
