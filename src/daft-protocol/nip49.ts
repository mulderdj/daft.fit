import * as nip49 from "nostr-tools/nip49";
import { bech32 } from "@scure/base";
import { derivePublicKey } from "./nostr";

export const NCRYPTSEC_PREFIX = "ncryptsec1" as const;

/**
 * Default scrypt work factor: LOG_N = 16 (64 MiB RAM, ~100 ms).
 * Safe on mobile Safari and Android WebViews (LOG_N = 20 uses 1 GiB RAM and risks OOM).
 */
export const DEFAULT_NIP49_LOG_N = 16;
export const MIN_NIP49_LOG_N = 16;
export const MOBILE_MAX_NIP49_LOG_N = 18;
export const MAX_NIP49_LOG_N = 20;

const BECH32_MAX_SIZE = 5000;

/** Key security byte 0x02: client does not track whether key was ever handled insecurely. */
export const NIP49_KEY_SECURITY_UNTRACKED = 0x02 as const;

export const MIN_BACKUP_PASSWORD_LENGTH = 8;

export type Nip49ErrorCode =
  | "EMPTY_PASSWORD"
  | "INVALID_SECRET_KEY"
  | "INVALID_NCRYPTSEC"
  | "UNSUPPORTED_LOG_N"
  | "DECRYPT_FAILED";

export class Nip49Error extends Error {
  public readonly code: Nip49ErrorCode;

  constructor(code: Nip49ErrorCode, message: string) {
    super(message);
    this.name = "Nip49Error";
    this.code = code;
  }
}

export interface DecryptedIdentity {
  secretKey: Uint8Array;
  pubkey: string;
}

/**
 * Normalizes a password into Unicode NFKC form as mandated by NIP-49 so the
 * same password typed on different operating systems derives the exact same key.
 */
export function normalizePasswordNfkc(password: string): string {
  return password.normalize("NFKC");
}

/**
 * Inspects a NIP-49 `ncryptsec1...` string's Bech32 header without running scrypt,
 * returning its version and `logN` cost factor.
 */
export function inspectNcryptsecHeader(ncryptsec: string): {
  version: number;
  logN: number;
} {
  const trimmed = typeof ncryptsec === "string" ? ncryptsec.trim() : "";
  if (!trimmed.startsWith(NCRYPTSEC_PREFIX)) {
    throw new Nip49Error(
      "INVALID_NCRYPTSEC",
      `Encrypted key must start with "${NCRYPTSEC_PREFIX}"`,
    );
  }
  let decoded: { prefix: string; words: number[] };
  try {
    decoded = bech32.decode(
      trimmed as `${string}1${string}`,
      BECH32_MAX_SIZE,
    );
  } catch (err) {
    const detail = err instanceof Error ? err.message : String(err);
    throw new Nip49Error(
      "INVALID_NCRYPTSEC",
      `Invalid NIP-49 backup string: ${detail}`,
    );
  }
  if (decoded.prefix !== "ncryptsec") {
    throw new Nip49Error(
      "INVALID_NCRYPTSEC",
      `Invalid NIP-49 prefix "${decoded.prefix}"`,
    );
  }
  let payload: Uint8Array;
  try {
    payload = new Uint8Array(bech32.fromWords(decoded.words));
  } catch (err) {
    const detail = err instanceof Error ? err.message : String(err);
    throw new Nip49Error(
      "INVALID_NCRYPTSEC",
      `Invalid NIP-49 payload: ${detail}`,
    );
  }
  if (payload.byteLength < 2) {
    throw new Nip49Error("INVALID_NCRYPTSEC", "NIP-49 payload is too short");
  }
  const version = payload[0]!;
  const logN = payload[1]!;
  if (version !== 2) {
    throw new Nip49Error(
      "INVALID_NCRYPTSEC",
      `Unsupported NIP-49 version ${version}`,
    );
  }
  return { version, logN };
}

/**
 * Encrypts a 32-byte raw secp256k1 secret key into a NIP-49 `ncryptsec1...` string.
 */
export function encryptSecretKey(
  secretKey: Uint8Array,
  password: string,
  logN: number = DEFAULT_NIP49_LOG_N,
): string {
  if (!(secretKey instanceof Uint8Array) || secretKey.byteLength !== 32) {
    throw new Nip49Error(
      "INVALID_SECRET_KEY",
      "Secret key must be a 32-byte Uint8Array",
    );
  }
  if (typeof password !== "string" || password.length === 0) {
    throw new Nip49Error(
      "EMPTY_PASSWORD",
      "Backup password must not be empty",
    );
  }
  if (
    !Number.isInteger(logN) ||
    logN < MIN_NIP49_LOG_N ||
    logN > MAX_NIP49_LOG_N
  ) {
    throw new Nip49Error(
      "UNSUPPORTED_LOG_N",
      `NIP-49 logN must be an integer between ${MIN_NIP49_LOG_N} and ${MAX_NIP49_LOG_N}`,
    );
  }

  const normalizedPassword = normalizePasswordNfkc(password);
  return nip49.encrypt(
    secretKey,
    normalizedPassword,
    logN,
    NIP49_KEY_SECURITY_UNTRACKED,
  );
}

/**
 * Decrypts a NIP-49 `ncryptsec1...` backup string with the supplied password and
 * derives the matching 64-char hex public key. Inspects `logN` before running scrypt.
 */
export function decryptSecretKey(
  ncryptsec: string,
  password: string,
  options?: { maxLogN?: number },
): DecryptedIdentity {
  const trimmed = typeof ncryptsec === "string" ? ncryptsec.trim() : "";
  if (!trimmed.startsWith(NCRYPTSEC_PREFIX)) {
    throw new Nip49Error(
      "INVALID_NCRYPTSEC",
      `Encrypted key must start with "${NCRYPTSEC_PREFIX}"`,
    );
  }
  if (typeof password !== "string" || password.length === 0) {
    throw new Nip49Error(
      "EMPTY_PASSWORD",
      "Backup password must not be empty",
    );
  }

  const { logN } = inspectNcryptsecHeader(trimmed);
  const maxLogN = Math.min(
    options?.maxLogN ?? MAX_NIP49_LOG_N,
    MAX_NIP49_LOG_N,
  );
  if (!Number.isInteger(logN) || logN < MIN_NIP49_LOG_N || logN > maxLogN) {
    throw new Nip49Error(
      "UNSUPPORTED_LOG_N",
      `NIP-49 logN must be an integer between ${MIN_NIP49_LOG_N} and ${maxLogN} (got ${logN})`,
    );
  }

  const normalizedPassword = normalizePasswordNfkc(password);

  let rawSecret: Uint8Array;
  try {
    rawSecret = nip49.decrypt(trimmed, normalizedPassword);
  } catch (err) {
    const detail = err instanceof Error ? err.message : String(err);
    throw new Nip49Error(
      "DECRYPT_FAILED",
      `Failed to decrypt NIP-49 backup (check password and ncryptsec string): ${detail}`,
    );
  }

  if (!(rawSecret instanceof Uint8Array) || rawSecret.byteLength !== 32) {
    throw new Nip49Error(
      "DECRYPT_FAILED",
      "Decrypted payload is not a valid 32-byte secret key",
    );
  }

  const secretKey = new Uint8Array(rawSecret);
  const pubkey = derivePublicKey(secretKey);
  return { secretKey, pubkey };
}
