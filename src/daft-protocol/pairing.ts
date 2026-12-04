import { bytesToHex, hexToBytes } from "nostr-tools/utils";

export const DAFT_PAIRING_SCHEME = "daftfit://pair" as const;
export const DAFT_PAIRING_VERSION = 1 as const;
export const DAFT_PAIRING_EVENT_KIND = 24243 as const;
export const DEFAULT_PAIRING_TTL_SECONDS = 180;

export type PairingMode = "full" | "readonly";

export interface QrPairingChallenge {
  version: typeof DAFT_PAIRING_VERSION;
  ephemeralPubkey: string;
  nonce: string;
  relayUrl: string;
  mode: PairingMode;
  expiresAt: number;
}

export interface QrPairingSession extends QrPairingChallenge {
  ephemeralSecretKey: Uint8Array;
  ephemeralSecretKeyHex: string;
  uri: string;
}

export interface QrPairingBundle {
  v: typeof DAFT_PAIRING_VERSION;
  nonce: string;
  mode: PairingMode;
  pubkey: string;
  secretKeyHex?: string;
  endpoints: {
    relays: string[];
    blossomUrl: string;
    useGiftWrapGrants?: boolean;
  };
  epoch?: {
    epochId: string;
    epochKeyBase64: string;
    createdAt?: number;
  } | null;
  follows?: Array<{
    pubkey: string;
    label?: string;
    addedAt?: number;
  }>;
  issuedAt: number;
}

function randomNonceHex(byteLen = 16): string {
  const buf = new Uint8Array(byteLen);
  globalThis.crypto.getRandomValues(buf);
  return bytesToHex(buf);
}

export function createPairingSession({
  relayUrl,
  mode = "full",
  ttlSeconds = DEFAULT_PAIRING_TTL_SECONDS,
  nowMs = Date.now(),
  generateKeyPair,
}: {
  relayUrl: string;
  mode?: PairingMode;
  ttlSeconds?: number;
  nowMs?: number;
  generateKeyPair: () => { secretKey: Uint8Array; pubkey: string };
}): QrPairingSession {
  const normalizedRelay = String(relayUrl || "").trim();
  if (!/^wss?:\/\/.+/i.test(normalizedRelay)) {
    throw new Error("Pairing requires a valid ws:// or wss:// relay URL");
  }
  if (mode !== "full" && mode !== "readonly") {
    throw new Error(`Invalid pairing mode: ${mode}`);
  }
  const { secretKey, pubkey } = generateKeyPair();
  const nonce = randomNonceHex(16);
  const expiresAt = Math.floor(nowMs / 1000) + Math.max(30, Math.floor(ttlSeconds));

  const challenge: QrPairingChallenge = {
    version: DAFT_PAIRING_VERSION,
    ephemeralPubkey: pubkey.toLowerCase(),
    nonce,
    relayUrl: normalizedRelay,
    mode,
    expiresAt,
  };

  return {
    ...challenge,
    ephemeralSecretKey: secretKey,
    ephemeralSecretKeyHex: bytesToHex(secretKey),
    uri: encodePairingUri(challenge),
  };
}

export function encodePairingUri(challenge: QrPairingChallenge): string {
  const params = new URLSearchParams();
  params.set("v", String(challenge.version));
  params.set("pk", challenge.ephemeralPubkey.toLowerCase());
  params.set("nonce", challenge.nonce.toLowerCase());
  params.set("relay", challenge.relayUrl);
  params.set("mode", challenge.mode);
  params.set("exp", String(challenge.expiresAt));
  return `${DAFT_PAIRING_SCHEME}?${params.toString()}`;
}

export function parsePairingUri(
  input: string,
  { nowMs = Date.now() }: { nowMs?: number } = {},
): QrPairingChallenge {
  const raw = String(input || "").trim();
  if (!raw.toLowerCase().startsWith(`${DAFT_PAIRING_SCHEME}?`)) {
    throw new Error("Not a daftfit://pair QR code");
  }
  const query = raw.slice(raw.indexOf("?") + 1);
  const params = new URLSearchParams(query);

  const version = Number(params.get("v") || "1");
  if (version !== DAFT_PAIRING_VERSION) {
    throw new Error(`Unsupported pairing protocol version: ${version}`);
  }

  const pk = String(params.get("pk") || "").trim().toLowerCase();
  if (!/^[0-9a-f]{64}$/.test(pk)) {
    throw new Error("Invalid ephemeral pubkey in pairing URI");
  }

  const nonce = String(params.get("nonce") || "").trim().toLowerCase();
  if (!/^[0-9a-f]{32,64}$/.test(nonce)) {
    throw new Error("Invalid pairing nonce");
  }

  const relayUrl = String(params.get("relay") || "").trim();
  if (!/^wss?:\/\/.+/i.test(relayUrl)) {
    throw new Error("Invalid relay URL in pairing URI");
  }

  const modeRaw = (params.get("mode") || "full").trim().toLowerCase();
  if (modeRaw !== "full" && modeRaw !== "readonly") {
    throw new Error(`Unsupported pairing mode: ${modeRaw}`);
  }

  const exp = Number(params.get("exp") || "0");
  if (!Number.isFinite(exp) || exp <= 0) {
    throw new Error("Missing expiration timestamp in pairing URI");
  }

  const nowSec = Math.floor(nowMs / 1000);
  if (nowSec > exp) {
    throw new Error("Pairing QR code has expired; generate a new QR on Web/Desktop");
  }

  return {
    version: DAFT_PAIRING_VERSION,
    ephemeralPubkey: pk,
    nonce,
    relayUrl,
    mode: modeRaw,
    expiresAt: exp,
  };
}

export function validatePairingBundle(
  bundle: unknown,
  expectedChallenge: QrPairingChallenge,
): QrPairingBundle {
  if (!bundle || typeof bundle !== "object") {
    throw new Error("Malformed pairing response payload");
  }
  const obj = bundle as Record<string, unknown>;
  if (obj.v !== DAFT_PAIRING_VERSION) {
    throw new Error("Unsupported pairing bundle version");
  }
  if (String(obj.nonce || "").toLowerCase() !== expectedChallenge.nonce.toLowerCase()) {
    throw new Error("Pairing nonce mismatch — possible replay or wrong QR session");
  }
  if (obj.mode !== expectedChallenge.mode) {
    throw new Error(`Pairing mode mismatch: expected ${expectedChallenge.mode}`);
  }
  const pubkey = String(obj.pubkey || "").trim().toLowerCase();
  if (!/^[0-9a-f]{64}$/.test(pubkey)) {
    throw new Error("Invalid rider pubkey in pairing bundle");
  }
  if (expectedChallenge.mode === "full") {
    const skHex = String(obj.secretKeyHex || "").trim().toLowerCase();
    if (!/^[0-9a-f]{64}$/.test(skHex)) {
      throw new Error("Full pairing mode requires a valid 64-char secretKeyHex");
    }
    hexToBytes(skHex);
  }
  const ep = obj.endpoints as Record<string, unknown> | undefined;
  if (!ep || !Array.isArray(ep.relays) || typeof ep.blossomUrl !== "string") {
    throw new Error("Missing endpoints in pairing bundle");
  }
  return obj as unknown as QrPairingBundle;
}
