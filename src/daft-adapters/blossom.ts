import { finalizeEvent } from "nostr-tools";
import {
  isRecord,
  isSha256Hex,
  ProtocolValidationError,
} from "../protocol/types";
import { BlossomHttpError, HashMismatchError } from "./errors";
import type {
  BlobStoreAdapter,
  BlobUploadResult,
  CryptoAdapter,
} from "./types";

export const BLOSSOM_AUTH_KIND = 24242 as const;
const AUTH_EXPIRATION_SECONDS = 300;
const utf8Encoder = new TextEncoder();

function encodeBase64Utf8(text: string): string {
  const bytes = utf8Encoder.encode(text);
  let binary = "";
  const chunkSize = 0x8000;
  for (let i = 0; i < bytes.length; i += chunkSize) {
    const slice = bytes.subarray(i, Math.min(i + chunkSize, bytes.length));
    binary += String.fromCharCode(...slice);
  }
  return btoa(binary);
}

function normalizeBaseUrl(baseUrl: string): string {
  return baseUrl.replace(/\/+$/, "");
}

function toArrayBufferBacked(bytes: Uint8Array): Uint8Array<ArrayBuffer> {
  const copy = new Uint8Array(bytes.byteLength);
  copy.set(bytes);
  return copy;
}

/**
 * Builds a BUD-11 kind 24242 signed Authorization header (`Nostr <base64>`)
 * scoped to a single SHA-256 upload and target server hostname.
 */
export function createBlossomUploadAuthHeader(
  sha256: string,
  baseUrl: string,
  secretKey: Uint8Array,
  nowSeconds?: number,
): string {
  if (!isSha256Hex(sha256)) {
    throw new ProtocolValidationError(
      "INVALID_VALUE",
      `Invalid SHA-256 hex for Blossom auth header: ${sha256}`,
    );
  }

  const now =
    nowSeconds !== undefined ? Math.floor(nowSeconds) : Math.floor(Date.now() / 1000);
  const serverHostname = new URL(baseUrl).hostname;

  const authEvent = finalizeEvent(
    {
      kind: BLOSSOM_AUTH_KIND,
      created_at: now,
      content: "Upload activity telemetry",
      tags: [
        ["t", "upload"],
        ["x", sha256],
        ["expiration", String(now + AUTH_EXPIRATION_SECONDS)],
        ["server", serverHostname],
      ],
    },
    secretKey,
  );

  return `Nostr ${encodeBase64Utf8(JSON.stringify(authEvent))}`;
}

export interface BlossomBlobStoreOptions {
  baseUrl: string;
  crypto: CryptoAdapter;
  fetchImpl?: typeof fetch;
}

export class BlossomBlobStore implements BlobStoreAdapter {
  private baseUrl: string;
  private readonly crypto: CryptoAdapter;
  private readonly fetchImpl: typeof fetch;
  private _lastHttpStatus: number | null = null;

  constructor(options: BlossomBlobStoreOptions) {
    this.baseUrl = normalizeBaseUrl(options.baseUrl);
    this.crypto = options.crypto;
    this.fetchImpl = options.fetchImpl ?? globalThis.fetch.bind(globalThis);
  }

  public get lastHttpStatus(): number | null {
    return this._lastHttpStatus;
  }

  public getBaseUrl(): string {
    return this.baseUrl;
  }

  public setBaseUrl(baseUrl: string): void {
    this.baseUrl = normalizeBaseUrl(baseUrl);
  }

  public async upload(
    bytes: Uint8Array,
    secretKey: Uint8Array,
  ): Promise<BlobUploadResult> {
    const localSha256 = await this.crypto.sha256(bytes);
    const url = `${this.baseUrl}/upload`;
    const authHeader = createBlossomUploadAuthHeader(
      localSha256,
      this.baseUrl,
      secretKey,
    );

    const response = await this.fetchImpl(url, {
      method: "PUT",
      headers: {
        "Content-Type": "application/octet-stream",
        "X-SHA-256": localSha256,
        Authorization: authHeader,
      },
      body: toArrayBufferBacked(bytes),
    });

    this._lastHttpStatus = response.status;

    if (!response.ok) {
      const bodyText = await response.text().catch(() => "");
      throw new BlossomHttpError(response.status, url, bodyText.slice(0, 300));
    }

    let descriptor: unknown;
    try {
      descriptor = await response.json();
    } catch {
      throw new HashMismatchError(
        localSha256,
        "<unparseable-json>",
        "Blossom upload response verification",
      );
    }

    const returnedSha =
      isRecord(descriptor) && typeof descriptor.sha256 === "string"
        ? descriptor.sha256
        : "<missing>";

    if (returnedSha !== localSha256) {
      throw new HashMismatchError(
        localSha256,
        returnedSha,
        "Blossom upload descriptor verification",
      );
    }

    return {
      sha256: localSha256,
      sizeBytes: bytes.byteLength,
    };
  }

  public async download(expectedSha256: string): Promise<Uint8Array> {
    if (!isSha256Hex(expectedSha256)) {
      throw new ProtocolValidationError(
        "INVALID_VALUE",
        `Expected 64-char lowercase SHA-256 hex, got "${expectedSha256}"`,
      );
    }

    const url = `${this.baseUrl}/${expectedSha256}`;
    const response = await this.fetchImpl(url, {
      method: "GET",
    });

    this._lastHttpStatus = response.status;

    if (!response.ok) {
      const bodyText = await response.text().catch(() => "");
      throw new BlossomHttpError(response.status, url, bodyText.slice(0, 300));
    }

    const bytes = new Uint8Array(await response.arrayBuffer());
    const actualSha256 = await this.crypto.sha256(bytes);

    if (actualSha256 !== expectedSha256) {
      throw new HashMismatchError(
        expectedSha256,
        actualSha256,
        "Blossom download verification",
      );
    }

    return bytes;
  }
}
