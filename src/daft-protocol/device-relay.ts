// A paired computer signs in to the phone again, and sends signed changes
// (Phase 7). Nostr events say who wrote something; they travel only inside
// the pinned connection, never to a public relay.
//
//   signing in   computer -> ["AUTH"]
//                phone    -> ["AUTH", challenge, phone's one-time X25519 key]
//                computer -> ["AUTH", event of kind 22242 by the device key]
//                phone    -> a sealed {type: "welcome", grant, hosts, port}
//                            or ["CLOSED", "<code>: <reason>"]
//   a change     computer -> sealed ["EVENT", event of kind 30078]
//                phone    -> sealed ["OK", event id, true | false, "<code>: <reason>"]
//   a ride file  computer -> sealed {type: "blob-put", ride, sha256, size, auth: kind 24242}
//                phone    -> {type: "blob-ready"} (send it) or {type: "blob-stored"} (has it)
//                computer -> blob-chunk ..., blob-end (blob-sync.ts)
//                phone    -> {type: "blob-stored"} or {type: "blob-error", code}
//
// The computer speaks first when it signs in: one from before Phase 7 sends
// its pairing hello and would trip over a challenge it didn't ask for.
//
// The certificate pin proves the phone, the signature proves the computer.
// Signed times are never used: a stolen computer can write any time it likes.

import { x25519 } from "@noble/curves/ed25519.js";
import { sha256 } from "@noble/hashes/sha2.js";
import { bytesToHex, concatBytes, hexToBytes, randomBytes, utf8ToBytes } from "@noble/hashes/utils.js";
import { finalizeEvent, verifyEvent, type Event } from "nostr-tools/pure";
import {
  createSecureChannel,
  derivePairingKeys,
  normalizeScopes,
  PairingError,
  PHONE_FEATURES,
  featuresOf,
  toBase64Url,
  type DeviceGrant,
  type GrantScope,
  type PairingErrorCode,
  type SealedFrame,
  type SecureChannel,
} from "./pairing-v2";
import { assertNoSecrets, SYNC_MAX_ID_LENGTH } from "./device-sync";

export const SIGN_IN_KIND = 22242 as const;   // NIP-42
export const WRITE_KIND = 30078 as const;     // NIP-78, app data
export const UPLOAD_KIND = 24242 as const;    // Blossom authorization
export const WRITE_MAX_CONTENT = 512 * 1024;

export const WRITE_COLLECTIONS = Object.freeze(["plan", "workouts", "rides", "ratings", "wellness", "shoes", "bikes", "challenges", "share-requests", "sign-requests"] as const);
export { PHONE_FEATURES, featuresOf };
export type WriteCollection = (typeof WRITE_COLLECTIONS)[number];

const HEX32 = /^[0-9a-f]{32}$/;
const HEX64 = /^[0-9a-f]{64}$/;

const fail = (code: PairingErrorCode, message: string): never => {
  throw new PairingError(code, message);
};

const isObject = (v: unknown): v is Record<string, any> => typeof v === "object" && v !== null && !Array.isArray(v);

/** The event if its shape, id and signature are right, else null. */
function checkedEvent(value: unknown, kind: number): Event | null {
  if (!isObject(value) || value.kind !== kind || !HEX64.test(String(value.id)) || !HEX64.test(String(value.pubkey))) return null;
  if (typeof value.content !== "string" || typeof value.sig !== "string" || !Number.isSafeInteger(value.created_at)) return null;
  if (!Array.isArray(value.tags) || value.tags.length > 12
      || !value.tags.every((t) => Array.isArray(t) && t.length >= 1 && t.length <= 2 && t.every((s) => typeof s === "string"))) return null;
  // a fresh copy: nothing the sender added (or a cached "verified") counts
  const event = { id: value.id, pubkey: value.pubkey, kind: value.kind, created_at: value.created_at, tags: value.tags, content: value.content, sig: value.sig } as Event;
  try {
    return verifyEvent(event) ? event : null;
  } catch {
    return null;
  }
}

/** Tags as a map; null when one is repeated, missing or not expected. */
function tagsOf(event: Event, required: string[], optional: string[] = []): Map<string, string> | null {
  const out = new Map<string, string>();
  for (const [name, value = ""] of event.tags as string[][]) {
    if (out.has(name!) || !(required.includes(name!) || optional.includes(name!))) return null;
    out.set(name!, value);
  }
  return required.every((n) => out.has(n)) ? out : null;
}

// ---------- signing in ----------

export interface Welcome {
  type: "welcome";
  grant: { id: string; device: string; name: string; rider: string; scopes: GrantScope[] };
  hosts: string[];
  port: number;
  /** PHONE_FEATURES of the phone's app; [] from an older phone */
  features: string[];
}

const field = (b: Uint8Array) => {
  const len = new Uint8Array(2);
  new DataView(len.buffer).setUint16(0, b.length);
  return concatBytes(len, b);
};

function signInTranscript(o: { fingerprint: Uint8Array; challenge: Uint8Array; phoneKey: Uint8Array; computerKey: Uint8Array; device: string; grant: string }) {
  return sha256(concatBytes(
    field(utf8ToBytes("daftfit-sign-in-v1")),
    field(o.fingerprint), field(o.challenge), field(o.phoneKey), field(o.computerKey),
    field(hexToBytes(o.device)), field(hexToBytes(o.grant)),
  ));
}

const relayName = (fingerprint: Uint8Array) => `daftfit:${toBase64Url(fingerprint)}`;

/** The phone's side of one sign-in. The challenge works once, right or wrong. */
export function createPhoneSignIn({ fingerprint }: { fingerprint: Uint8Array }) {
  const challenge = randomBytes(32);
  const secret = x25519.utils.randomSecretKey();
  const phoneKey = x25519.getPublicKey(secret);
  let used = false;
  return {
    message: ["AUTH", bytesToHex(challenge), bytesToHex(phoneKey)] as const,
    /**
     * Throws a PairingError: proof-rejected, not-allowed (unknown grant or
     * another computer's), revoked or other-rider. The last two only for a
     * computer that proved the grant is its own.
     */
    accept(msg: unknown, { grant: find, rider }: { grant: (id: string) => DeviceGrant | null; rider: string | null }): { grant: DeviceGrant; channel: SecureChannel } {
      if (used) return fail("used", "This sign-in was already tried");
      used = true;
      try {
        const event = Array.isArray(msg) && msg.length === 2 && msg[0] === "AUTH" ? checkedEvent(msg[1], SIGN_IN_KIND) : null;
        const tags = event && event.content === "" ? tagsOf(event, ["challenge", "relay", "grant", "phone", "key"]) : null;
        if (!event || !tags
            || tags.get("challenge") !== bytesToHex(challenge) || tags.get("phone") !== bytesToHex(phoneKey)
            || tags.get("relay") !== relayName(fingerprint)
            || !HEX32.test(tags.get("grant")!) || !HEX64.test(tags.get("key")!)) return fail("proof-rejected", "Sign-in rejected");
        const grant = find(tags.get("grant")!);
        if (!grant || grant.device !== event.pubkey) return fail("not-allowed", "Unknown computer");
        if (grant.revokedAt) return fail("revoked", "This computer's access was taken away");
        if (grant.rider !== rider) return fail("other-rider", "Another rider is using this phone");
        const computerKey = hexToBytes(tags.get("key")!);
        let shared: Uint8Array;
        try { shared = x25519.getSharedSecret(secret, computerKey); } catch { return fail("proof-rejected", "Sign-in rejected"); }
        const transcript = signInTranscript({ fingerprint, challenge, phoneKey, computerKey, device: event.pubkey, grant: grant.id });
        const keys = derivePairingKeys(shared, challenge, transcript);
        shared.fill(0);
        const channel = createSecureChannel(keys.phoneToComputer, keys.computerToPhone, transcript);
        keys.phoneToComputer.fill(0);
        keys.computerToPhone.fill(0);
        keys.confirm.fill(0);
        return { grant, channel };
      } finally {
        secret.fill(0);
      }
    },
  };
}

/** what the computer gets to see of its grant */
export function welcomeMessage(grant: DeviceGrant, { hosts, port }: { hosts: string[]; port: number }, features: readonly string[] = PHONE_FEATURES): Welcome {
  const out: Welcome = {
    type: "welcome",
    grant: { id: grant.id, device: grant.device, name: grant.name, rider: grant.rider, scopes: normalizeScopes(grant.scopes) },
    hosts: [...hosts],
    port,
    features: [...features],
  };
  assertNoSecrets(out);
  return out;
}

/** The computer's side: answers the phone's challenge, then reads its welcome. */
export function createComputerSignIn({ message, fingerprint, grantId, rider, deviceSecretKey }: {
  message: unknown;
  fingerprint: Uint8Array;
  grantId: string;
  rider: string;
  deviceSecretKey: Uint8Array;
}) {
  if (!Array.isArray(message) || message.length !== 3 || message[0] !== "AUTH" || !HEX64.test(String(message[1])) || !HEX64.test(String(message[2]))) {
    return fail("bad-message", "Not a sign-in challenge");
  }
  const challenge = hexToBytes(message[1]);
  const phoneKey = hexToBytes(message[2]);
  const secret = x25519.utils.randomSecretKey();
  const computerKey = x25519.getPublicKey(secret);
  const event = finalizeEvent({
    kind: SIGN_IN_KIND,
    created_at: Math.floor(Date.now() / 1000),
    tags: [["challenge", message[1]], ["relay", relayName(fingerprint)], ["grant", grantId], ["phone", message[2]], ["key", bytesToHex(computerKey)]],
    content: "",
  }, deviceSecretKey);
  const transcript = signInTranscript({ fingerprint, challenge, phoneKey, computerKey, device: event.pubkey, grant: grantId });
  const shared = x25519.getSharedSecret(secret, phoneKey);
  const keys = derivePairingKeys(shared, challenge, transcript);
  shared.fill(0);
  secret.fill(0);
  const channel = createSecureChannel(keys.computerToPhone, keys.phoneToComputer, transcript);
  return {
    reply: ["AUTH", event] as const,
    open(frame: SealedFrame): { welcome: Welcome; channel: SecureChannel } {
      const msg = channel.open(frame);
      const g = msg?.grant;
      if (msg?.type !== "welcome" || !isObject(g) || g.id !== grantId || g.device !== event.pubkey || g.rider !== rider
          || !Array.isArray(msg.hosts) || !Number.isInteger(msg.port)) {
        channel.close();
        return fail("bad-message", "Unexpected answer to the sign-in");
      }
      assertNoSecrets(msg);
      return {
        welcome: {
          type: "welcome",
          grant: { id: g.id, device: g.device, name: String(g.name ?? ""), rider: g.rider, scopes: normalizeScopes(g.scopes) },
          hosts: msg.hosts.map(String),
          port: msg.port,
          features: featuresOf(msg.features),
        },
        channel,
      };
    },
    cancel: () => channel.close(),
  };
}

const CLOSED_CODES: ReadonlyMap<string, PairingErrorCode> = new Map<string, PairingErrorCode>([
  ["revoked", "revoked"], ["other-rider", "other-rider"], ["busy", "busy"], ["restricted", "not-allowed"],
]);

/** A refused sign-in, in the phone's words. */
export function closedMessage(err: unknown): ["CLOSED", string] {
  const code = err instanceof PairingError ? err.code : "";
  return ["CLOSED", code === "revoked" ? "revoked: this computer's access was taken away"
    : code === "other-rider" ? "other-rider: another rider is using this phone"
    : code === "busy" ? "busy: the phone is talking to another computer"
    : "restricted: unknown computer"];
}

export function closedError(msg: unknown): PairingError | null {
  if (!Array.isArray(msg) || msg[0] !== "CLOSED") return null;
  return new PairingError(CLOSED_CODES.get(String(msg[1]).split(":")[0]!) ?? "not-allowed", "The phone refused this computer");
}

// ---------- changes ----------

export type WriteCode = "restricted" | "conflict" | "deleted" | "invalid" | "revoked" | "error";
export const WRITE_CODES: ReadonlySet<string> = new Set<WriteCode>(["restricted", "conflict", "deleted", "invalid", "revoked", "error"]);

export interface DeviceWrite {
  eventId: string;
  device: string;
  grant: string;
  collection: WriteCollection;
  id: string;
  op: "put" | "delete";
  base: string;            // hash of the version it changes, or "none"
  sha256: string | null;   // a ride's file
  data: Record<string, unknown> | null;
}

const validId = (id: string) => id.length > 0 && id.length <= SYNC_MAX_ID_LENGTH && !/[\u0000-\u001f]/.test(id);

export function createWriteEvent({ collection, id, op = "put", base = "none", sha256: file = null, data = null, grantId, deviceSecretKey }: {
  collection: WriteCollection;
  id: string;
  op?: "put" | "delete";
  base?: string;
  sha256?: string | null;
  data?: Record<string, unknown> | null;
  grantId: string;
  deviceSecretKey: Uint8Array;
}): Event {
  if (data) assertNoSecrets(data);
  return finalizeEvent({
    kind: WRITE_KIND,
    created_at: Math.floor(Date.now() / 1000),
    tags: [["d", `daftfit:${collection}:${id}`], ["grant", grantId], ["op", op], ["base", base], ...(file ? [["x", file]] : []), ["-"]],
    content: op === "put" ? JSON.stringify(data ?? {}) : "",
  }, deviceSecretKey);
}

/** A change as the computer signed it, or null when anything about it is off. */
export function readWriteEvent(value: unknown): DeviceWrite | null {
  if (!isObject(value) || typeof value.content !== "string" || value.content.length > WRITE_MAX_CONTENT) return null;
  const event = checkedEvent(value, WRITE_KIND);
  const tags = event && tagsOf(event, ["d", "grant", "op", "base", "-"], ["x"]);
  if (!event || !tags) return null;
  const [, collection, id] = /^daftfit:([a-z-]+):([^]+)$/.exec(tags.get("d")!) ?? [];
  const op = tags.get("op")!;
  const base = tags.get("base")!;
  const file = tags.get("x") ?? null;
  if (!(WRITE_COLLECTIONS as readonly string[]).includes(collection ?? "") || !validId(id ?? "")) return null;
  if ((op !== "put" && op !== "delete") || !HEX32.test(tags.get("grant")!) || !(base === "none" || HEX64.test(base))) return null;
  if (file !== null && (collection !== "rides" || !HEX64.test(file))) return null;
  let data: Record<string, unknown> | null = null;
  if (op === "put") {
    try { data = JSON.parse(event.content); } catch { return null; }
    if (!isObject(data)) return null;
  } else if (event.content !== "") return null;
  return { eventId: event.id, device: event.pubkey, grant: tags.get("grant")!, collection: collection as WriteCollection, id: id!, op, base, sha256: file, data };
}

export const okMessage = (eventId: string, code: WriteCode | null = null, reason = ""): ["OK", string, boolean, string] =>
  ["OK", eventId, code === null, code === null ? "" : `${code}: ${reason}`];

/** The phone's answer to a change; null when it isn't one. */
export function readOk(msg: unknown): { eventId: string; ok: boolean; code: WriteCode | null } | null {
  if (!Array.isArray(msg) || msg[0] !== "OK" || !HEX64.test(String(msg[1])) || typeof msg[2] !== "boolean") return null;
  if (msg[2]) return { eventId: msg[1], ok: true, code: null };
  const code = String(msg[3] ?? "").split(":")[0]!;
  return { eventId: msg[1], ok: false, code: WRITE_CODES.has(code) ? (code as WriteCode) : "error" };
}

// ---------- ride files ----------

export interface BlobPut { type: "blob-put"; ride: string; sha256: string; size: number; auth: Event }

export function createBlobPut({ ride, sha256: hash, size, grantId, deviceSecretKey }: {
  ride: string; sha256: string; size: number; grantId: string; deviceSecretKey: Uint8Array;
}): BlobPut {
  const auth = finalizeEvent({
    kind: UPLOAD_KIND,
    created_at: Math.floor(Date.now() / 1000),
    tags: [["t", "upload"], ["x", hash], ["grant", grantId]],
    content: "",
  }, deviceSecretKey);
  return { type: "blob-put", ride, sha256: hash, size, auth };
}

/** An upload the computer signed for exactly this file and grant, or null. */
export function readBlobPut(value: unknown): { ride: string; sha256: string; size: number; device: string; grant: string } | null {
  if (!isObject(value) || value.type !== "blob-put" || typeof value.ride !== "string" || !validId(value.ride)) return null;
  if (!HEX64.test(String(value.sha256)) || !Number.isSafeInteger(value.size) || value.size <= 0) return null;
  const event = checkedEvent(value.auth, UPLOAD_KIND);
  const tags = event && event.content === "" ? tagsOf(event, ["t", "x", "grant"]) : null;
  if (!event || !tags || tags.get("t") !== "upload" || tags.get("x") !== value.sha256) return null;
  return { ride: value.ride, sha256: value.sha256, size: value.size, device: event.pubkey, grant: tags.get("grant")! };
}
