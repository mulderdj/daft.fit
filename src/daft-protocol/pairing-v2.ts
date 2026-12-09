// daftfit://pair v2 — a computer enrolls as a device of the rider's phone.
//
// The phone shows a QR code; the computer scans it (or the rider pastes the
// link), connects to the phone over a WSS pinned to the certificate named in
// the link, and runs this handshake. The computer keeps its own device key
// and gets read-only access. The rider's account key never leaves the phone.
//
//   link     v=2 h=<private IPv4[,IPv4]> p=<port> fp=<sha256 of the phone's cert>
//            pk=<phone ephemeral X25519> t=<single-use 128-bit token> exp=<unix s> m=view
//   hello    computer -> phone: ephemeral X25519, device pubkey (Nostr x-only),
//            device name, HMAC (proves it read the link), Schnorr signature by
//            the device key over the transcript
//   code     6 digits from the shared secret and the transcript, on both screens
//   approve  the rider compares the codes and taps Allow on the phone
//   channel  AES-256-GCM, a key per direction, strict sequence numbers,
//            transcript hash as associated data; any failure closes it
//
// Keys: HKDF-SHA256(ikm = X25519 shared secret, salt = token,
//                   info = label || transcript hash).

import { x25519 } from "@noble/curves/ed25519.js";
import { schnorr } from "@noble/curves/secp256k1.js";
import { hkdf } from "@noble/hashes/hkdf.js";
import { hmac } from "@noble/hashes/hmac.js";
import { sha256 } from "@noble/hashes/sha2.js";
import { bytesToHex, concatBytes, hexToBytes, randomBytes, utf8ToBytes } from "@noble/hashes/utils.js";
import { gcm } from "@noble/ciphers/aes.js";

export const PAIRING_SCHEME = "daftfit://pair" as const;
export const PAIRING_V2 = 2 as const;
export const PAIRING_V2_TTL_SECONDS = 180;
export const PAIRING_V2_MAX_TTL_SECONDS = 600;
export const PAIRING_V2_MAX_BAD_ATTEMPTS = 5;
export const PAIRING_V2_MAX_FRAME_BYTES = 4 * 1024 * 1024;
const DEVICE_NAME_MAX = 60;
const LINK_PARAMS = ["v", "h", "p", "fp", "pk", "t", "exp", "m"] as const;

export type PairingErrorCode =
  | "not-a-pairing-link"   // not daftfit://pair at all
  | "unsupported-version"  // a version this app doesn't speak
  | "bad-link"             // damaged, edited or incomplete link
  | "expired"              // the code on the phone ran out
  | "used"                 // the code was already used or closed
  | "proof-rejected"       // the computer's proof didn't check out
  | "bad-message"          // a malformed handshake message
  | "out-of-order"         // a frame replayed, dropped or reordered
  | "tampered"             // a frame failed authentication
  | "closed"               // the channel was closed after a failure
  | "not-allowed"          // the device's access doesn't cover this
  | "unreachable"          // nothing answered at the phone's address
  | "pin-mismatch"         // something answered, but not with the phone's certificate
  | "unavailable"          // this app can't connect to a phone (e.g. the web app)
  | "revoked"              // the rider took this computer's access away
  | "other-rider"          // the phone is on another rider's profile now
  | "busy";                // the phone is talking to another computer

export class PairingError extends Error {
  readonly code: PairingErrorCode;
  constructor(code: PairingErrorCode, message: string) {
    super(message);
    this.name = "PairingError";
    this.code = code;
  }
}

const fail = (code: PairingErrorCode, message: string): never => {
  throw new PairingError(code, message);
};

export type DeviceScope = "read";
export type PairingModeV2 = "view";

export interface PairingLinkV2 {
  version: typeof PAIRING_V2;
  hosts: string[];
  port: number;
  fingerprint: Uint8Array;       // SHA-256 of the phone's certificate (DER)
  phoneEphemeralPubkey: Uint8Array;
  token: Uint8Array;
  expiresAt: number;
  mode: PairingModeV2;
}

export interface PairingHello {
  type: "hello";
  epk: string;      // hex, computer's ephemeral X25519
  device: string;   // hex, device pubkey (x-only secp256k1, as in Nostr)
  name: string;
  mac: string;      // hex
  sig: string;      // hex, Schnorr over the transcript hash
}

/** What a paired computer may do; only the phone changes it. `read` is always there. */
/** what this phone's app can sync beyond Phase 7's collections, named when pairing and signing in; an older phone names none */
export const PHONE_FEATURES = Object.freeze(["shoes", "share", "sign", "bikes", "notes", "challenges", "studio-sign", "challenge-join"] as const);
/** the features a phone named, as far as this app knows them */
export const featuresOf = (v: unknown): string[] =>
  Array.isArray(v) ? [...new Set(v.filter((f): f is string => (PHONE_FEATURES as readonly string[]).includes(f)))] : [];

export const GRANT_SCOPES = Object.freeze(["read", "write:rides", "write:plan", "write:wellness", "share"] as const);
export type GrantScope = (typeof GRANT_SCOPES)[number];

export interface DeviceGrant {
  id: string;       // hex, 16 random bytes, new at every pairing
  device: string;   // hex device pubkey
  name: string;
  scope: DeviceScope;       // "read" for computers from before scopes; see scopes
  scopes: GrantScope[];
  rider: string;    // hex rider pubkey (public, never the secret)
  issuedAt: number;
  revokedAt?: number | null;
}

/** Known scopes in a fixed order, always with read; anything else is dropped. */
export function normalizeScopes(value: unknown): GrantScope[] {
  const asked = new Set<unknown>(Array.isArray(value) ? value : []);
  return GRANT_SCOPES.filter((s) => s === "read" || asked.has(s));
}

export interface SealedFrame {
  seq: number;
  ct: string;       // base64url
}

export interface CertificatePin {
  hosts: string[];
  port: number;
  fingerprint: Uint8Array;
}

// ---------- base64url (no Buffer: this runs in the browser too) ----------

export function toBase64Url(bytes: Uint8Array): string {
  let s = "";
  for (const b of bytes) s += String.fromCharCode(b);
  return btoa(s).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
}

export function fromBase64Url(text: string, length?: number): Uint8Array {
  if (typeof text !== "string" || !/^[A-Za-z0-9_-]*$/.test(text) || text.length % 4 === 1) {
    fail("bad-link", "Malformed base64url");
  }
  const bin = atob(text.replace(/-/g, "+").replace(/_/g, "/") + "===".slice((text.length + 3) % 4));
  const out = Uint8Array.from(bin, (c) => c.charCodeAt(0));
  // canonical only: no stray bits in the last character
  if (toBase64Url(out) !== text) fail("bad-link", "Non-canonical base64url");
  if (length !== undefined && out.length !== length) fail("bad-link", `Expected ${length} bytes`);
  return out;
}

const hexField = (value: unknown, bytes: number): Uint8Array => {
  if (typeof value !== "string" || value.length !== bytes * 2 || !/^[0-9a-f]+$/.test(value)) {
    fail("bad-message", `Expected ${bytes} bytes of lowercase hex`);
  }
  return hexToBytes(value as string);
};

const nowSeconds = () => Math.floor(Date.now() / 1000);

// ---------- the link ----------

/** the rider's own network: Wi-Fi or hotspot (10/8, 172.16/12, 192.168/16), or Tailscale (100.64/10) */
export function isPrivateIPv4(ip: string): boolean {
  const m = /^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$/.exec(ip);
  if (!m) return false;
  const o = m.slice(1).map(Number);
  if (o.some((n, i) => n > 255 || String(n) !== m[i + 1])) return false; // no leading zeros
  return o[0] === 10 || (o[0] === 172 && o[1] >= 16 && o[1] <= 31) || (o[0] === 192 && o[1] === 168) || isTailnet(ip);
}

/** Tailscale's range. The phone only serves on it when Android says the interface is a VPN. */
export function isTailnet(ip: string): boolean {
  const [a, b] = ip.split(".").map(Number);
  return a === 100 && b >= 64 && b <= 127;
}

/** 1 or 2 for a daftfit://pair link, null for anything else (never throws). */
export function pairingLinkVersion(input: unknown): 1 | 2 | null {
  const raw = String(input ?? "").trim();
  if (!raw.startsWith(`${PAIRING_SCHEME}?`)) return null;
  const v = new URLSearchParams(raw.slice(PAIRING_SCHEME.length + 1)).getAll("v");
  return v.length === 1 && (v[0] === "1" || v[0] === "2") ? (Number(v[0]) as 1 | 2) : null;
}

export function encodePairingLinkV2(link: Omit<PairingLinkV2, "version">): string {
  const p = new URLSearchParams();
  p.set("v", String(PAIRING_V2));
  p.set("h", link.hosts.join(","));
  p.set("p", String(link.port));
  p.set("fp", toBase64Url(link.fingerprint));
  p.set("pk", toBase64Url(link.phoneEphemeralPubkey));
  p.set("t", toBase64Url(link.token));
  p.set("exp", String(link.expiresAt));
  p.set("m", link.mode);
  return `${PAIRING_SCHEME}?${p}`;
}

/** Strict: unknown, duplicate, missing or malformed parameters are refused. */
export function parsePairingLinkV2(input: unknown, { now = nowSeconds() }: { now?: number } = {}): PairingLinkV2 {
  const raw = String(input ?? "").trim();
  if (!raw.startsWith(`${PAIRING_SCHEME}?`)) fail("not-a-pairing-link", "Not a daft.fit pairing link");
  const query = raw.slice(PAIRING_SCHEME.length + 1);
  if (query.includes("#")) fail("bad-link", "Unexpected fragment");
  const params = new URLSearchParams(query);
  const versions = params.getAll("v");
  if (versions.length === 1 && versions[0] !== String(PAIRING_V2)) {
    fail("unsupported-version", "Unsupported pairing version");
  }
  const seen = new Set<string>();
  for (const k of params.keys()) {
    if (!(LINK_PARAMS as readonly string[]).includes(k)) fail("bad-link", `Unexpected parameter: ${k}`);
    if (seen.has(k)) fail("bad-link", `Duplicate parameter: ${k}`);
    seen.add(k);
  }
  if (params.get("v") !== String(PAIRING_V2)) {
    fail(seen.has("v") ? "unsupported-version" : "bad-link", "Unsupported pairing version");
  }
  for (const k of LINK_PARAMS) if (!seen.has(k)) fail("bad-link", `Missing parameter: ${k}`);

  const hosts = params.get("h")!.split(",");
  if (hosts.length < 1 || hosts.length > 2 || new Set(hosts).size !== hosts.length || !hosts.every(isPrivateIPv4)) {
    fail("bad-link", "The phone's address must be one or two private IPv4 addresses");
  }
  const portText = params.get("p")!;
  const port = Number(portText);
  if (!/^[1-9]\d{3,4}$/.test(portText) || port < 1024 || port > 65535) fail("bad-link", "Bad port");
  const expText = params.get("exp")!;
  if (!/^\d{10}$/.test(expText)) fail("bad-link", "Bad expiry");
  const expiresAt = Number(expText);
  if (expiresAt <= now) fail("expired", "This pairing code has expired");
  if (expiresAt > now + PAIRING_V2_MAX_TTL_SECONDS) fail("bad-link", "Expiry too far ahead");
  if (params.get("m") !== "view") fail("bad-link", "Unsupported access mode");

  return {
    version: PAIRING_V2,
    hosts,
    port,
    expiresAt,
    mode: "view",
    fingerprint: fromBase64Url(params.get("fp")!, 32),
    phoneEphemeralPubkey: fromBase64Url(params.get("pk")!, 32),
    token: fromBase64Url(params.get("t")!, 16),
  };
}

// ---------- transcript, keys, code ----------

const field = (b: Uint8Array) => {
  const len = new Uint8Array(2);
  new DataView(len.buffer).setUint16(0, b.length);
  return concatBytes(len, b);
};
const text = (s: string) => field(utf8ToBytes(s));

/** Binds everything both sides agreed on; length-prefixed so fields can't slide. */
export function pairingTranscriptHash(
  link: PairingLinkV2,
  computerEphemeralPubkey: Uint8Array,
  devicePubkey: Uint8Array,
  deviceName: string,
): Uint8Array {
  return sha256(concatBytes(
    text("daftfit-pair-v2"),
    text(String(link.version)),
    field(link.fingerprint),
    field(link.phoneEphemeralPubkey),
    field(computerEphemeralPubkey),
    field(sha256(link.token)),
    field(devicePubkey),
    text(deviceName),
    text(link.mode),
    text(String(link.expiresAt)),
    text(link.hosts.join(",")),
    text(String(link.port)),
  ));
}

export interface PairingKeys {
  computerToPhone: Uint8Array;
  phoneToComputer: Uint8Array;
  confirm: Uint8Array;
  code: string;
}

export function derivePairingKeys(sharedSecret: Uint8Array, token: Uint8Array, transcript: Uint8Array): PairingKeys {
  const okm = hkdf(sha256, sharedSecret, token, concatBytes(utf8ToBytes("daftfit pair v2 keys"), transcript), 100);
  const n = new DataView(okm.buffer, okm.byteOffset + 96, 4).getUint32(0) % 1_000_000;
  const keys = {
    computerToPhone: okm.slice(0, 32),
    phoneToComputer: okm.slice(32, 64),
    confirm: okm.slice(64, 96),
    code: String(n).padStart(6, "0"),
  };
  okm.fill(0);
  return keys;
}

const helloMac = (confirm: Uint8Array, transcript: Uint8Array) =>
  hmac(sha256, confirm, concatBytes(utf8ToBytes("daftfit pair v2 hello"), transcript));

function constantTimeEqual(a: Uint8Array, b: Uint8Array): boolean {
  if (a.length !== b.length) return false;
  let d = 0;
  for (let i = 0; i < a.length; i++) d |= a[i] ^ b[i];
  return d === 0;
}

const cleanName = (name: unknown) =>
  String(name ?? "").replace(/[\u0000-\u001f\u007f]/g, "").trim().slice(0, DEVICE_NAME_MAX) || "Computer";

// ---------- the channel ----------

export interface SecureChannel {
  seal(message: unknown): SealedFrame;
  open(frame: SealedFrame): any;
  close(): void;
  readonly closed: boolean;
}

/** AEAD frames; replayed, reordered, dropped or altered frames close the channel. */
export function createSecureChannel(sendKey: Uint8Array, receiveKey: Uint8Array, transcript: Uint8Array): SecureChannel {
  const send = sendKey.slice();
  const recv = receiveKey.slice();
  const th = transcript.slice();
  let sendSeq = 0;
  let recvSeq = 0;
  let closed = false;
  const nonce = (seq: number) => {
    const n = new Uint8Array(12);
    new DataView(n.buffer).setBigUint64(4, BigInt(seq));
    return n;
  };
  const close = () => {
    closed = true;
    send.fill(0);
    recv.fill(0);
  };
  const ensureOpen = () => {
    if (closed) fail("closed", "The connection was closed");
  };
  return {
    get closed() { return closed; },
    close,
    seal(message) {
      ensureOpen();
      const seq = sendSeq++;
      const n = nonce(seq);
      const ct = gcm(send, n, concatBytes(th, n)).encrypt(utf8ToBytes(JSON.stringify(message)));
      return { seq, ct: toBase64Url(ct) };
    },
    open(frame) {
      ensureOpen();
      if (!frame || typeof frame !== "object" || !Number.isSafeInteger(frame.seq) || typeof frame.ct !== "string"
          || frame.ct.length > PAIRING_V2_MAX_FRAME_BYTES) {
        close();
        fail("bad-message", "Malformed frame");
      }
      if (frame.seq !== recvSeq) {
        close();
        fail("out-of-order", "A message was replayed, lost or reordered");
      }
      let plain: Uint8Array;
      try {
        const n = nonce(recvSeq);
        plain = gcm(recv, n, concatBytes(th, n)).decrypt(fromBase64Url(frame.ct));
      } catch {
        close();
        return fail("tampered", "A message failed its integrity check");
      }
      recvSeq++;
      return JSON.parse(new TextDecoder().decode(plain));
    },
  };
}

// ---------- the phone ----------

export type PhonePairingState = "open" | "awaiting-approval" | "enrolled" | "closed";

export interface PhonePairing {
  readonly link: PairingLinkV2;
  readonly uri: string;
  readonly state: PhonePairingState;
  /** The computer's hello. Returns what to show next to "Allow …?". */
  receiveHello(hello: unknown, now?: number): { code: string; deviceName: string; device: string };
  /** The rider tapped Allow: a read-only grant, sent as the channel's first frame. */
  approve(now?: number, features?: readonly string[]): { grant: DeviceGrant; channel: SecureChannel; frame: SealedFrame };
  deny(): void;
}

export function createPhonePairing({
  certificateFingerprint,
  hosts,
  port,
  riderPubkey,
  now = nowSeconds(),
  ttlSeconds = PAIRING_V2_TTL_SECONDS,
}: {
  certificateFingerprint: Uint8Array;
  hosts: string[];
  port: number;
  riderPubkey: string;
  now?: number;
  ttlSeconds?: number;
}): PhonePairing {
  if (!(certificateFingerprint instanceof Uint8Array) || certificateFingerprint.length !== 32) {
    fail("bad-link", "Certificate fingerprint must be 32 bytes");
  }
  if (!/^[0-9a-f]{64}$/.test(riderPubkey)) fail("bad-message", "Rider pubkey must be 64 lowercase hex");
  if (!(ttlSeconds > 0 && ttlSeconds <= PAIRING_V2_MAX_TTL_SECONDS)) fail("bad-link", "Bad lifetime");

  const ephemeralSecret = x25519.utils.randomSecretKey();
  const link: PairingLinkV2 = {
    version: PAIRING_V2,
    hosts: [...hosts],
    port,
    fingerprint: certificateFingerprint.slice(),
    phoneEphemeralPubkey: x25519.getPublicKey(ephemeralSecret),
    token: randomBytes(16),
    expiresAt: now + ttlSeconds,
    mode: "view",
  };
  const uri = encodePairingLinkV2(link);
  parsePairingLinkV2(uri, { now }); // never show a link the other side would refuse

  let state: PhonePairingState = "open";
  let bad = 0;
  let pending: { keys: PairingKeys; transcript: Uint8Array; device: string; deviceName: string } | null = null;

  const wipe = () => {
    ephemeralSecret.fill(0);
    link.token.fill(0);
    if (pending) {
      pending.keys.computerToPhone.fill(0);
      pending.keys.phoneToComputer.fill(0);
      pending.keys.confirm.fill(0);
    }
  };
  const closeAll = () => {
    state = "closed";
    wipe();
  };

  return {
    link,
    uri,
    get state() { return state; },

    receiveHello(hello: any, at = nowSeconds()) {
      if (state !== "open") fail("used", "This pairing code was already used");
      if (at >= link.expiresAt) {
        closeAll();
        fail("expired", "This pairing code has expired");
      }
      const rejected = (code: PairingErrorCode, message: string): never => {
        if (++bad >= PAIRING_V2_MAX_BAD_ATTEMPTS) closeAll();
        return fail(code, message);
      };
      let epk: Uint8Array, devicePub: Uint8Array, mac: Uint8Array, sig: Uint8Array;
      try {
        if (!hello || hello.type !== "hello" || typeof hello.name !== "string") fail("bad-message", "Not a hello");
        epk = hexField(hello.epk, 32);
        devicePub = hexField(hello.device, 32);
        mac = hexField(hello.mac, 32);
        sig = hexField(hello.sig, 64);
      } catch (e) {
        return rejected("bad-message", e instanceof Error ? e.message : "Malformed hello");
      }
      const deviceName = cleanName(hello.name);
      if (deviceName !== hello.name) return rejected("bad-message", "Device name not in canonical form");

      let shared: Uint8Array;
      try {
        shared = x25519.getSharedSecret(ephemeralSecret, epk);
      } catch {
        return rejected("proof-rejected", "Pairing proof rejected");
      }
      const transcript = pairingTranscriptHash(link, epk, devicePub, deviceName);
      const keys = derivePairingKeys(shared, link.token, transcript);
      shared.fill(0);
      let ok = constantTimeEqual(helloMac(keys.confirm, transcript), mac);
      try {
        ok = schnorr.verify(sig, transcript, devicePub) && ok;
      } catch {
        ok = false;
      }
      if (!ok) {
        keys.computerToPhone.fill(0);
        keys.phoneToComputer.fill(0);
        keys.confirm.fill(0);
        return rejected("proof-rejected", "Pairing proof rejected");
      }
      state = "awaiting-approval";
      pending = { keys, transcript, device: bytesToHex(devicePub), deviceName };
      return { code: keys.code, deviceName, device: pending.device };
    },

    approve(at = nowSeconds(), features: readonly string[] = PHONE_FEATURES) {
      if (state !== "awaiting-approval" || !pending) fail("used", "Nothing waiting for approval");
      const { keys, transcript, device, deviceName } = pending!;
      const grant: DeviceGrant = {
        id: bytesToHex(randomBytes(16)), device, name: deviceName, scope: "read", scopes: ["read"], rider: riderPubkey, issuedAt: at,
      };
      const channel = createSecureChannel(keys.phoneToComputer, keys.computerToPhone, transcript);
      const frame = channel.seal({ type: "approved", grant, features: [...features] });
      state = "enrolled";
      wipe();
      pending = null;
      return { grant, channel, frame };
    },

    deny() {
      closeAll();
      pending = null;
    },
  };
}

// ---------- the computer ----------

export interface ComputerPairing {
  readonly link: PairingLinkV2;
  /** What Electron pins for this connection: these addresses, this certificate. */
  readonly pin: CertificatePin;
  readonly code: string;
  readonly hello: PairingHello;
  /** Reads the phone's first frame; returns the grant and the open channel. */
  acceptApproval(frame: SealedFrame, devicePubkeyHex?: string): { grant: DeviceGrant; channel: SecureChannel; features: string[] };
  cancel(): void;
}

export function createComputerPairing({
  uri,
  deviceSecretKey,
  deviceName,
  now = nowSeconds(),
}: {
  uri: string;
  deviceSecretKey: Uint8Array;
  deviceName: string;
  now?: number;
}): ComputerPairing {
  const link = parsePairingLinkV2(uri, { now });
  const name = cleanName(deviceName);
  const ephemeralSecret = x25519.utils.randomSecretKey();
  const epk = x25519.getPublicKey(ephemeralSecret);
  const devicePub = schnorr.getPublicKey(deviceSecretKey);
  const transcript = pairingTranscriptHash(link, epk, devicePub, name);
  const shared = x25519.getSharedSecret(ephemeralSecret, link.phoneEphemeralPubkey);
  const keys = derivePairingKeys(shared, link.token, transcript);
  shared.fill(0);
  ephemeralSecret.fill(0);

  const hello: PairingHello = {
    type: "hello",
    epk: bytesToHex(epk),
    device: bytesToHex(devicePub),
    name,
    mac: bytesToHex(helloMac(keys.confirm, transcript)),
    sig: bytesToHex(schnorr.sign(transcript, deviceSecretKey)),
  };
  keys.confirm.fill(0);
  let used = false;
  const wipe = () => {
    keys.computerToPhone.fill(0);
    keys.phoneToComputer.fill(0);
    link.token.fill(0);
  };

  return {
    link,
    pin: { hosts: [...link.hosts], port: link.port, fingerprint: link.fingerprint.slice() },
    code: keys.code,
    hello,
    acceptApproval(frame) {
      if (used) fail("used", "Already paired with this code");
      used = true;
      const channel = createSecureChannel(keys.computerToPhone, keys.phoneToComputer, transcript);
      wipe();
      const msg = channel.open(frame);
      const g = msg?.grant;
      if (msg?.type !== "approved" || !g || g.device !== hello.device || g.scope !== "read"
          || typeof g.rider !== "string" || !/^[0-9a-f]{64}$/.test(g.rider)) {
        channel.close();
        fail("bad-message", "Unexpected approval");
      }
      return { grant: g as DeviceGrant, channel, features: featuresOf(msg.features) };
    },
    cancel() {
      used = true;
      wipe();
    },
  };
}

// ---------- what an enrolled device may do ----------

export type RelayVerb = "REQ" | "CLOSE" | "COUNT" | "EVENT" | "AUTH" | "BLOB_GET" | "BLOB_PUT" | "BLOB_DELETE";
const READ_VERBS: ReadonlySet<string> = new Set(["REQ", "CLOSE", "COUNT", "BLOB_GET"]);
/** the scope a collection needs: the computer never gets to name one */
const WRITE_SCOPES: ReadonlyMap<string, GrantScope> = new Map<string, GrantScope>([
  ["rides", "write:rides"], ["ratings", "write:rides"],
  ["plan", "write:plan"], ["workouts", "write:plan"],
  ["wellness", "write:wellness"],
  ["shoes", "write:rides"],
  ["bikes", "write:rides"],
  ["challenges", "share"],       // Challenge Studio: sync join/leave membership back to the phone
  ["share-requests", "share"],   // Phase 9: ask the phone to share a ride; the phone shows it and signs
  ["sign-requests", "share"],    // Phase 9b: ask the phone to publish a challenge, claim an award or witness one
]);
/** what a computer may delete on the phone; never a ride */
const DELETABLE: ReadonlySet<string> = new Set(["plan", "workouts"]);

/**
 * Every grant reads; a write needs the scope of what it writes. Health data
 * needs its own scope for reading too. A revoked grant does nothing.
 */
export function authorizeDevice(
  grants: ReadonlyMap<string, DeviceGrant>,
  devicePubkeyHex: string,
  verb: RelayVerb | string,
  { collection, op = "put" }: { collection?: string; op?: "put" | "delete" } = {},
): { ok: true } | { ok: false; code: PairingErrorCode; reason: string } {
  const g = grants.get(String(devicePubkeyHex));
  if (!g) return { ok: false, code: "not-allowed", reason: "auth-required: unknown device" };
  if (g.revokedAt) return { ok: false, code: "revoked", reason: "revoked: this computer's access was taken away" };
  const scopes = normalizeScopes(g.scopes);
  const restricted = (why: string) => ({ ok: false as const, code: "not-allowed" as const, reason: `restricted: ${why}` });
  if (verb === "AUTH") return { ok: true };
  if (READ_VERBS.has(verb)) {
    return collection !== "wellness" || scopes.includes("write:wellness") ? { ok: true } : restricted("no access to health data");
  }
  if (verb === "EVENT" || verb === "BLOB_PUT") {
    const needs = WRITE_SCOPES.get(verb === "BLOB_PUT" ? "rides" : String(collection));
    if (needs && scopes.includes(needs) && (op === "put" || (verb === "EVENT" && DELETABLE.has(String(collection))))) return { ok: true };
    return restricted(needs && scopes.includes(needs) ? "a computer can't delete this" : "not allowed on the phone");
  }
  return restricted("not possible from a computer");
}
