// Ride files (.fit) for a paired computer: content-addressed, read-only, in
// chunks that fit a pairing v2 frame.
//
//   computer -> phone   {type: "blob-req", ride, sha256?}
//   phone -> computer   {type: "blob-chunk", ride, sha256, size, index, data}   (0..n-1)
//                       {type: "blob-end", ride, sha256, size, chunks}
//                       {type: "blob-error", ride, code}
//
// `data` is base64url of at most BLOB_CHUNK_BYTES raw bytes; sealed, a chunk
// stays far below the channel's 4 MiB frame (spikes/phase4: 512 KiB raw is
// a ~910 KiB frame). The computer accepts the file only after every chunk
// arrived in order and the SHA-256 of the whole matches the one declared
// (and the one it asked for, if it asked by hash). Nothing here touches the
// rider's keys; every message passes assertNoSecrets both ways.

import { sha256 } from "@noble/hashes/sha2.js";
import { bytesToHex } from "@noble/hashes/utils.js";
import { fromBase64Url, PairingError, toBase64Url } from "./pairing-v2";
import { assertNoSecrets, SYNC_MAX_ID_LENGTH } from "./device-sync";

export const BLOB_CHUNK_BYTES = 512 * 1024;
/** the most a single chunk may carry, whatever the sender chose (fits a frame with room to spare) */
export const BLOB_MAX_CHUNK_BYTES = 2 * 1024 * 1024;
/** the largest ride file sent; a 10-hour ride with every sensor is ~3 MiB */
export const BLOB_MAX_BYTES = 16 * 1024 * 1024;

export type BlobErrorCode =
  | "not-found"       // no file for this ride on the phone (never recorded here, deleted, or a different file)
  | "hash-mismatch"   // the bytes don't hash to what was declared or asked for
  | "too-large"       // over the size cap
  | "not-allowed"     // looks like it carries a key, or the device may not ask for this
  | "tampered"        // the channel refused a frame
  | "out-of-order"    // a chunk missing, repeated or out of place
  | "bad-message"     // malformed
  | "restricted"      // the rider doesn't let this computer send rides
  | "error";          // the phone couldn't store it: try again

const BLOB_ERROR_CODES: ReadonlySet<string> = new Set<BlobErrorCode>([
  "not-found", "hash-mismatch", "too-large", "not-allowed", "tampered", "out-of-order", "bad-message",
  "restricted", "error",
]);

export class BlobError extends Error {
  readonly code: BlobErrorCode;
  constructor(code: BlobErrorCode, message: string) {
    super(message);
    this.name = "BlobError";
    this.code = code;
  }
}

export interface BlobRequest { type: "blob-req"; ride: string; sha256?: string }
export interface BlobChunk { type: "blob-chunk"; ride: string; sha256: string; size: number; index: number; data: string }
export interface BlobEnd { type: "blob-end"; ride: string; sha256: string; size: number; chunks: number }
export interface BlobErrorMessage { type: "blob-error"; ride: string; code: BlobErrorCode }
export type BlobPhoneMessage = BlobChunk | BlobEnd | BlobErrorMessage;

const fail = (code: BlobErrorCode, message: string): never => {
  throw new BlobError(code, message);
};

const isPlainObject = (v: unknown): v is Record<string, unknown> =>
  typeof v === "object" && v !== null && !Array.isArray(v) && Object.getPrototypeOf(v) === Object.prototype;

const validRide = (id: unknown): id is string =>
  typeof id === "string" && id.length > 0 && id.length <= SYNC_MAX_ID_LENGTH && !/[\u0000-\u001f]/.test(id);

const validSha = (h: unknown): h is string => typeof h === "string" && /^[0-9a-f]{64}$/.test(h);

const validCount = (n: unknown, max: number): n is number => Number.isSafeInteger(n) && (n as number) >= 0 && (n as number) <= max;

const chunkCount = (size: number, chunkBytes: number) => Math.ceil(size / chunkBytes);

/** assertNoSecrets, reported in this protocol's codes */
function noSecrets(value: unknown): void {
  try {
    assertNoSecrets(value);
  } catch (err) {
    if (err instanceof PairingError && err.code === "not-allowed") fail("not-allowed", err.message);
    fail("bad-message", err instanceof Error ? err.message : "Bad message");
  }
}

/** lowercase hex SHA-256 of the bytes; reads them, never changes them */
export function sha256Hex(bytes: Uint8Array): string {
  return bytesToHex(sha256(bytes));
}

// ---------- the computer asks ----------

export function blobRequest(msg: unknown): BlobRequest {
  if (!isPlainObject(msg) || msg.type !== "blob-req") return fail("bad-message", "Not a file request");
  noSecrets(msg);
  if (!validRide(msg.ride)) return fail("bad-message", "Bad ride id");
  if (msg.sha256 !== undefined && !validSha(msg.sha256)) return fail("bad-message", "Bad file hash");
  const out: BlobRequest = { type: "blob-req", ride: msg.ride };
  if (msg.sha256 !== undefined) out.sha256 = msg.sha256 as string;
  noSecrets(out);
  return out;
}

// ---------- the phone answers ----------

/**
 * The phone's answer for one ride file, chunk by chunk, then blob-end.
 * Lazy, so a large file is never held as base64 all at once. Throws
 * too-large before yielding anything if the file is over the cap.
 */
export function* blobMessages({
  ride,
  bytes,
  chunkBytes = BLOB_CHUNK_BYTES,
  maxBytes = BLOB_MAX_BYTES,
}: {
  ride: string;
  bytes: Uint8Array;
  chunkBytes?: number;
  maxBytes?: number;
}): Generator<BlobChunk | BlobEnd, void, void> {
  if (!validRide(ride)) fail("bad-message", "Bad ride id");
  if (!(bytes instanceof Uint8Array)) fail("bad-message", "Not a file");
  if (!(Number.isSafeInteger(chunkBytes) && chunkBytes > 0 && chunkBytes <= BLOB_MAX_CHUNK_BYTES)) fail("bad-message", "Bad chunk size");
  if (bytes.length > Math.min(maxBytes, BLOB_MAX_BYTES)) fail("too-large", "This ride's file is too large to send");
  const sha = sha256Hex(bytes);
  const size = bytes.length;
  const chunks = chunkCount(size, chunkBytes);
  for (let index = 0; index < chunks; index++) {
    const part = bytes.subarray(index * chunkBytes, Math.min((index + 1) * chunkBytes, size));
    const msg: BlobChunk = { type: "blob-chunk", ride, sha256: sha, size, index, data: toBase64Url(part) };
    noSecrets(msg);
    yield msg;
  }
  const end: BlobEnd = { type: "blob-end", ride, sha256: sha, size, chunks };
  noSecrets(end);
  yield end;
}

export function blobErrorMessage(ride: string, code: BlobErrorCode): BlobErrorMessage {
  if (!BLOB_ERROR_CODES.has(code)) fail("bad-message", "Unknown error code");
  return { type: "blob-error", ride: validRide(ride) ? ride : "?", code };
}

// ---------- the computer receives ----------

/** Checks the shape of one message from the phone; throws bad-message or not-allowed. */
export function validateBlobMessage(msg: unknown): BlobPhoneMessage {
  if (!isPlainObject(msg)) return fail("bad-message", "Not a message");
  noSecrets(msg);
  if (!validRide(msg.ride) && !(msg.type === "blob-error" && msg.ride === "?")) return fail("bad-message", "Bad ride id");
  const ride = msg.ride as string;
  if (msg.type === "blob-error") {
    if (typeof msg.code !== "string" || !BLOB_ERROR_CODES.has(msg.code)) return fail("bad-message", "Unknown error code");
    return { type: "blob-error", ride, code: msg.code as BlobErrorCode };
  }
  if (!validSha(msg.sha256)) return fail("bad-message", "Bad file hash");
  if (!validCount(msg.size, Number.MAX_SAFE_INTEGER)) return fail("bad-message", "Bad file size");
  const base = { ride, sha256: msg.sha256 as string, size: msg.size as number };
  if (msg.type === "blob-chunk") {
    if (!validCount(msg.index, Number.MAX_SAFE_INTEGER)) return fail("bad-message", "Bad chunk index");
    if (typeof msg.data !== "string") return fail("bad-message", "Bad chunk data");
    if (msg.data.length > Math.ceil(BLOB_MAX_CHUNK_BYTES * 4 / 3)) return fail("too-large", "Chunk too large");
    const out: BlobChunk = { type: "blob-chunk", ...base, index: msg.index as number, data: msg.data };
    noSecrets(out);
    return out;
  }
  if (msg.type === "blob-end") {
    if (!validCount(msg.chunks, Number.MAX_SAFE_INTEGER)) return fail("bad-message", "Bad chunk count");
    const out: BlobEnd = { type: "blob-end", ...base, chunks: msg.chunks as number };
    noSecrets(out);
    return out;
  }
  return fail("bad-message", "Unknown message type");
}

export type AssemblerStep =
  | { done: false }
  | { done: true; ride: string; sha256: string; bytes: Uint8Array };

/**
 * Puts one ride file back together on the computer. Feed it every message
 * for this ride in arrival order; it returns the bytes only once blob-end
 * arrived, every chunk was there exactly once and in order, the size adds
 * up and the SHA-256 matches. The first problem throws a BlobError and the
 * assembler refuses everything after it (start a new request).
 */
export function createBlobAssembler({
  ride,
  sha256: wanted,
  maxBytes = BLOB_MAX_BYTES,
}: {
  ride: string;
  sha256?: string;
  maxBytes?: number;
}) {
  if (!validRide(ride)) fail("bad-message", "Bad ride id");
  if (wanted !== undefined && !validSha(wanted)) fail("bad-message", "Bad file hash");
  const cap = Math.min(maxBytes, BLOB_MAX_BYTES);
  let declared: { sha256: string; size: number } | null = null;
  let parts: Uint8Array[] = [];
  let received = 0;
  let state: "receiving" | "done" | "failed" = "receiving";

  const stop = (code: BlobErrorCode, message: string): never => {
    state = "failed";
    parts = [];
    return fail(code, message);
  };

  return {
    get state() { return state; },
    get receivedBytes() { return received; },
    accept(raw: unknown): AssemblerStep {
      if (state !== "receiving") return fail("bad-message", "This file transfer is over");
      let msg: BlobPhoneMessage;
      try {
        msg = validateBlobMessage(raw);
      } catch (err) {
        const code = err instanceof BlobError ? err.code : "bad-message";
        return stop(code, err instanceof Error ? err.message : "Bad message");
      }
      // "?": the phone couldn't read which ride was asked for
      if (msg.type === "blob-error" && (msg.ride === ride || msg.ride === "?")) {
        return stop(msg.code, `The phone could not send this ride's file (${msg.code})`);
      }
      if (msg.ride !== ride) return stop("bad-message", "A file for a different ride");
      if (msg.type === "blob-error") return stop("bad-message", "Unexpected error message");

      if (!declared) {
        if (msg.size > cap) return stop("too-large", "This ride's file is too large");
        if (wanted !== undefined && msg.sha256 !== wanted) return stop("hash-mismatch", "The phone holds a different file for this ride");
        declared = { sha256: msg.sha256, size: msg.size };
      } else if (msg.sha256 !== declared.sha256 || msg.size !== declared.size) {
        return stop("hash-mismatch", "The file changed during the transfer");
      }

      if (msg.type === "blob-chunk") {
        if (msg.index !== parts.length) return stop("out-of-order", "A part of the file is missing or out of place");
        let bytes: Uint8Array;
        try {
          bytes = fromBase64Url(msg.data);
        } catch {
          return stop("bad-message", "Unreadable file part");
        }
        if (bytes.length === 0 || bytes.length > BLOB_MAX_CHUNK_BYTES) return stop("bad-message", "Bad file part size");
        if (received + bytes.length > declared.size) return stop("too-large", "More data than the file's size");
        parts.push(bytes);
        received += bytes.length;
        return { done: false };
      }

      // blob-end
      if (msg.chunks !== parts.length) return stop("out-of-order", "Parts of the file are missing");
      if (received !== declared.size) return stop("bad-message", "The file is shorter than its size");
      const out = new Uint8Array(received);
      let offset = 0;
      for (const p of parts) {
        out.set(p, offset);
        offset += p.length;
      }
      parts = [];
      if (sha256Hex(out) !== declared.sha256) return stop("hash-mismatch", "The file doesn't match its hash");
      state = "done";
      return { done: true, ride, sha256: declared.sha256, bytes: out };
    },
  };
}

/** Any thrown value during a transfer as one of this protocol's codes. */
export function blobFailure(err: unknown): { code: BlobErrorCode; message: string } {
  const message = err instanceof Error ? err.message : String(err);
  if (err instanceof BlobError) return { code: err.code, message };
  if (err instanceof PairingError) {
    const code: BlobErrorCode = err.code === "tampered" || err.code === "out-of-order" || err.code === "not-allowed" ? err.code : "bad-message";
    return { code, message };
  }
  return { code: "bad-message", message };
}
