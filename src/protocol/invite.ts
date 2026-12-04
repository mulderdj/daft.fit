import {
  isPubkeyHex,
  isRecord,
  ProtocolValidationError,
} from "./types";

export const PILOT_INVITE_VERSION = 1 as const;
export const PILOT_INVITE_HASH_KEY = "invite" as const;

const FORBIDDEN_INVITE_KEYS = new Set([
  "secretKey",
  "secret_key",
  "nsec",
  "ncryptsec",
  "password",
  "privateKey",
  "private_key",
]);

const utf8Encoder = new TextEncoder();
const utf8Decoder = new TextDecoder();

export interface PilotInviteFollow {
  pubkey: string;
  alias?: string;
}

export interface PilotInviteV1 {
  v: typeof PILOT_INVITE_VERSION;
  name?: string;
  relays: string[];
  blossomUrl: string;
  follows?: PilotInviteFollow[];
}

function encodeBase64Url(text: string): string {
  const bytes = utf8Encoder.encode(text);
  let binary = "";
  const chunkSize = 0x8000;
  for (let i = 0; i < bytes.length; i += chunkSize) {
    const slice = bytes.subarray(i, Math.min(i + chunkSize, bytes.length));
    binary += String.fromCharCode(...slice);
  }
  return btoa(binary)
    .replaceAll("+", "-")
    .replaceAll("/", "_")
    .replace(/=+$/, "");
}

function decodeBase64Url(b64url: string): string {
  if (!/^[A-Za-z0-9_-]+$/.test(b64url)) {
    throw new ProtocolValidationError(
      "INVALID_VALUE",
      "Invite payload contains invalid base64url characters",
    );
  }
  const padded =
    b64url.replaceAll("-", "+").replaceAll("_", "/") +
    "=".repeat((4 - (b64url.length % 4)) % 4);
  let binary: string;
  try {
    binary = atob(padded);
  } catch (err) {
    const detail = err instanceof Error ? err.message : String(err);
    throw new ProtocolValidationError(
      "INVALID_VALUE",
      `Failed to decode invite base64url payload: ${detail}`,
    );
  }
  const bytes = new Uint8Array(binary.length);
  for (let i = 0; i < binary.length; i++) {
    bytes[i] = binary.charCodeAt(i);
  }
  return utf8Decoder.decode(bytes);
}

function assertRelayUrl(raw: unknown, index: number): string {
  if (typeof raw !== "string" || raw.trim().length === 0) {
    throw new ProtocolValidationError(
      "INVALID_VALUE",
      `Invite relays[${index}] must be a non-empty ws:// or wss:// URL`,
    );
  }
  const trimmed = raw.trim();
  let parsed: URL;
  try {
    parsed = new URL(trimmed);
  } catch {
    throw new ProtocolValidationError(
      "INVALID_VALUE",
      `Invite relays[${index}] is not a valid URL: "${trimmed}"`,
    );
  }
  if (parsed.protocol !== "ws:" && parsed.protocol !== "wss:") {
    throw new ProtocolValidationError(
      "INVALID_VALUE",
      `Invite relays[${index}] must use ws:// or wss://`,
    );
  }
  return trimmed;
}

function assertBlossomUrl(raw: unknown): string {
  if (typeof raw !== "string" || raw.trim().length === 0) {
    throw new ProtocolValidationError(
      "INVALID_VALUE",
      "Invite blossomUrl must be a non-empty HTTP(S) URL",
    );
  }
  const trimmed = raw.trim().replace(/\/+$/, "");
  let parsed: URL;
  try {
    parsed = new URL(trimmed);
  } catch {
    throw new ProtocolValidationError(
      "INVALID_VALUE",
      `Invite blossomUrl is not a valid URL: "${trimmed}"`,
    );
  }
  if (parsed.protocol !== "http:" && parsed.protocol !== "https:") {
    throw new ProtocolValidationError(
      "INVALID_VALUE",
      "Invite blossomUrl must use http:// or https://",
    );
  }
  return trimmed;
}

export function validatePilotInvite(value: unknown): PilotInviteV1 {
  if (!isRecord(value)) {
    throw new ProtocolValidationError(
      "INVALID_TYPE",
      "Pilot invite payload must be an object",
    );
  }

  for (const key of Object.keys(value)) {
    if (FORBIDDEN_INVITE_KEYS.has(key)) {
      throw new ProtocolValidationError(
        "FORBIDDEN_FIELD",
        `Pilot invite must never contain credential field "${key}"`,
      );
    }
  }

  if (value.v !== PILOT_INVITE_VERSION) {
    throw new ProtocolValidationError(
      "UNKNOWN_VERSION",
      `Unsupported pilot invite version: ${String(value.v)}`,
    );
  }

  let name: string | undefined;
  if (value.name !== undefined) {
    if (typeof value.name !== "string") {
      throw new ProtocolValidationError(
        "INVALID_TYPE",
        "Invite name must be a string when present",
      );
    }
    const trimmed = value.name.trim();
    if (trimmed.length > 0) {
      name = trimmed.slice(0, 80);
    }
  }

  if (!Array.isArray(value.relays) || value.relays.length === 0) {
    throw new ProtocolValidationError(
      "INVALID_VALUE",
      "Invite relays must be a non-empty array of ws:// or wss:// URLs",
    );
  }
  const relays = Array.from(
    new Set(value.relays.map((r, i) => assertRelayUrl(r, i))),
  );

  const blossomUrl = assertBlossomUrl(value.blossomUrl);

  let follows: PilotInviteFollow[] | undefined;
  if (value.follows !== undefined) {
    if (!Array.isArray(value.follows)) {
      throw new ProtocolValidationError(
        "INVALID_TYPE",
        "Invite follows must be an array when present",
      );
    }
    const dedup = new Map<string, PilotInviteFollow>();
    for (let i = 0; i < value.follows.length; i++) {
      const item = value.follows[i];
      if (!isRecord(item)) {
        throw new ProtocolValidationError(
          "INVALID_TYPE",
          `Invite follows[${i}] must be an object`,
        );
      }
      for (const k of Object.keys(item)) {
        if (FORBIDDEN_INVITE_KEYS.has(k)) {
          throw new ProtocolValidationError(
            "FORBIDDEN_FIELD",
            `Invite follows[${i}] contains forbidden field "${k}"`,
          );
        }
      }
      const rawPk = typeof item.pubkey === "string" ? item.pubkey.trim().toLowerCase() : "";
      if (!isPubkeyHex(rawPk)) {
        throw new ProtocolValidationError(
          "INVALID_VALUE",
          `Invite follows[${i}].pubkey must be a 64-char hex pubkey`,
        );
      }
      let alias: string | undefined;
      if (item.alias !== undefined) {
        if (typeof item.alias !== "string") {
          throw new ProtocolValidationError(
            "INVALID_TYPE",
            `Invite follows[${i}].alias must be a string`,
          );
        }
        const trimmedAlias = item.alias.trim().slice(0, 60);
        if (trimmedAlias.length > 0) {
          alias = trimmedAlias;
        }
      }
      dedup.set(rawPk, alias !== undefined ? { pubkey: rawPk, alias } : { pubkey: rawPk });
    }
    if (dedup.size > 0) {
      follows = Array.from(dedup.values());
    }
  }

  const normalized: PilotInviteV1 = {
    v: PILOT_INVITE_VERSION,
    relays,
    blossomUrl,
  };
  if (name !== undefined) {
    normalized.name = name;
  }
  if (follows !== undefined) {
    normalized.follows = follows;
  }
  return normalized;
}

/**
 * Encodes a validated PilotInviteV1 into a URL fragment (`#invite=<base64url>`).
 * Using the URL hash fragment ensures invite payloads are never sent in HTTP
 * request logs or Referer headers.
 */
export function encodePilotInviteHash(invite: PilotInviteV1): string {
  const normalized = validatePilotInvite(invite);
  const encoded = encodeBase64Url(JSON.stringify(normalized));
  return `#${PILOT_INVITE_HASH_KEY}=${encoded}`;
}

/**
 * Combines an application base URL with an encoded `#invite=` hash fragment.
 */
export function buildPilotInviteUrl(
  baseUrl: string,
  invite: PilotInviteV1,
): string {
  const cleanBase = baseUrl.split("#")[0]!;
  return `${cleanBase}${encodePilotInviteHash(invite)}`;
}

/**
 * Parses a `#invite=...` fragment from a raw hash string or full URL.
 * Returns `null` when no `invite` fragment parameter is present; throws
 * `ProtocolValidationError` if present but malformed or invalid.
 */
export function parsePilotInviteHash(hashOrUrl: string): PilotInviteV1 | null {
  const hashIndex = hashOrUrl.indexOf("#");
  const fragment =
    hashIndex >= 0 ? hashOrUrl.slice(hashIndex + 1) : hashOrUrl.replace(/^#/, "");

  if (fragment.trim().length === 0) {
    return null;
  }

  const params = new URLSearchParams(fragment);
  const rawToken = params.get(PILOT_INVITE_HASH_KEY);
  if (rawToken === null) {
    return null;
  }
  if (rawToken.trim().length === 0) {
    throw new ProtocolValidationError(
      "INVALID_VALUE",
      "Invite hash parameter is empty",
    );
  }

  const jsonText = decodeBase64Url(rawToken.trim());
  let parsed: unknown;
  try {
    parsed = JSON.parse(jsonText);
  } catch (err) {
    const detail = err instanceof Error ? err.message : String(err);
    throw new ProtocolValidationError(
      "INVALID_JSON",
      `Failed to parse pilot invite JSON: ${detail}`,
    );
  }

  return validatePilotInvite(parsed);
}
