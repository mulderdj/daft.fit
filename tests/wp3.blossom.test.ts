import { verifyEvent } from "nostr-tools";
import { describe, expect, it } from "vitest";
import {
  BLOSSOM_AUTH_KIND,
  BlossomBlobStore,
} from "../src/adapters/blossom";
import { BlossomHttpError, HashMismatchError } from "../src/adapters/errors";
import { webCryptoAdapter } from "../src/adapters/types";
import { generateIdentity } from "../src/protocol/nostr";
import type { NostrEvent } from "../src/protocol/types";

function decodeBase64Utf8(b64: string): string {
  const binary = atob(b64);
  const bytes = new Uint8Array(binary.length);
  for (let i = 0; i < binary.length; i++) {
    bytes[i] = binary.charCodeAt(i);
  }
  return new TextDecoder().decode(bytes);
}

interface MockServerOptions {
  tamperDownloadByte?: boolean;
  tamperUploadDescriptorHash?: string;
  forceStatus?: number;
}

function createMockBlossomFetch(options: MockServerOptions = {}) {
  const blobs = new Map<string, Uint8Array>();
  let lastAuthHeader: string | null = null;
  let lastXSha256: string | null = null;

  const fetchImpl: typeof fetch = async (input, init) => {
    const url = typeof input === "string" ? input : input.toString();
    const method = init?.method ?? "GET";

    if (options.forceStatus !== undefined) {
      return new Response("Simulated server error", { status: options.forceStatus });
    }

    if (method === "PUT" && url.endsWith("/upload")) {
      const headers = new Headers(init?.headers);
      lastAuthHeader = headers.get("Authorization");
      lastXSha256 = headers.get("X-SHA-256");

      const body = init?.body;
      const bytes =
        body instanceof Uint8Array
          ? new Uint8Array(body)
          : new Uint8Array(await new Response(body).arrayBuffer());
      const sha256 = await webCryptoAdapter.sha256(bytes);
      blobs.set(sha256, bytes);

      return new Response(
        JSON.stringify({
          url: `http://localhost:3000/${sha256}`,
          sha256: options.tamperUploadDescriptorHash ?? sha256,
          size: bytes.byteLength,
          type: "application/octet-stream",
          uploaded: Math.floor(Date.now() / 1000),
        }),
        {
          status: 200,
          headers: { "Content-Type": "application/json" },
        },
      );
    }

    if (method === "GET") {
      const sha256 = url.split("/").pop() ?? "";
      const stored = blobs.get(sha256);
      if (!stored) {
        return new Response("Not Found", { status: 404 });
      }
      const responseBytes = new Uint8Array(stored);
      if (options.tamperDownloadByte && responseBytes.length > 0) {
        responseBytes[0] = responseBytes[0]! ^ 0xff;
      }
      return new Response(responseBytes, {
        status: 200,
        headers: { "Content-Type": "application/octet-stream" },
      });
    }

    return new Response("Method Not Allowed", { status: 405 });
  };

  return {
    fetchImpl,
    getLastAuthHeader: () => lastAuthHeader,
    getLastXSha256: () => lastXSha256,
  };
}

describe("WP3 — Minimal Blossom Client (BUD-11 Auth, Upload, Download & Hash Check)", () => {
  it("uploads with a valid BIP-340 signed kind 24242 header and downloads exact verified bytes on Client B", async () => {
    const alice = generateIdentity();
    const mock = createMockBlossomFetch();
    const payload = new TextEncoder().encode("deterministic-gzipped-telemetry-bytes");

    const clientA = new BlossomBlobStore({
      baseUrl: "http://localhost:3000/",
      crypto: webCryptoAdapter,
      fetchImpl: mock.fetchImpl,
    });
    const clientB = new BlossomBlobStore({
      baseUrl: "http://localhost:3000",
      crypto: webCryptoAdapter,
      fetchImpl: mock.fetchImpl,
    });

    const uploadResult = await clientA.upload(payload, alice.secretKey);
    expect(uploadResult.sizeBytes).toBe(payload.byteLength);
    expect(uploadResult.sha256).toMatch(/^[0-9a-f]{64}$/);
    expect(clientA.lastHttpStatus).toBe(200);

    // Inspect BUD-11 Authorization and X-SHA-256 headers sent by Client A
    expect(mock.getLastXSha256()).toBe(uploadResult.sha256);
    const authHeader = mock.getLastAuthHeader();
    expect(authHeader).toMatch(/^Nostr [A-Za-z0-9+/=]+$/);

    const authEvent = JSON.parse(
      decodeBase64Utf8(authHeader!.slice("Nostr ".length)),
    ) as NostrEvent;
    expect(authEvent.kind).toBe(BLOSSOM_AUTH_KIND);
    expect(authEvent.pubkey).toBe(alice.pubkey);
    expect(verifyEvent(authEvent)).toBe(true);
    expect(authEvent.tags).toContainEqual(["t", "upload"]);
    expect(authEvent.tags).toContainEqual(["x", uploadResult.sha256]);
    expect(authEvent.tags).toContainEqual(["server", "localhost"]);
    const expTag = authEvent.tags.find((t) => t[0] === "expiration");
    expect(expTag).toBeDefined();
    expect(Number(expTag![1])).toBeGreaterThan(authEvent.created_at);

    // Client B downloads by hash and verifies exact bytes
    const downloaded = await clientB.download(uploadResult.sha256);
    expect(downloaded).toEqual(payload);
    expect(clientB.lastHttpStatus).toBe(200);
  });

  it("throws HashMismatchError if a single downloaded byte is tampered with", async () => {
    const alice = generateIdentity();
    const mock = createMockBlossomFetch({ tamperDownloadByte: true });
    const store = new BlossomBlobStore({
      baseUrl: "http://localhost:3000",
      crypto: webCryptoAdapter,
      fetchImpl: mock.fetchImpl,
    });

    const { sha256 } = await store.upload(
      new Uint8Array([1, 2, 3, 4, 5, 6]),
      alice.secretKey,
    );

    await expect(store.download(sha256)).rejects.toThrow(HashMismatchError);
  });

  it("throws HashMismatchError if server returns a mismatched sha256 in upload descriptor", async () => {
    const alice = generateIdentity();
    const mock = createMockBlossomFetch({
      tamperUploadDescriptorHash: "f".repeat(64),
    });
    const store = new BlossomBlobStore({
      baseUrl: "http://localhost:3000",
      crypto: webCryptoAdapter,
      fetchImpl: mock.fetchImpl,
    });

    await expect(
      store.upload(new Uint8Array([10, 20, 30]), alice.secretKey),
    ).rejects.toThrow(HashMismatchError);
  });

  it("throws BlossomHttpError on 401, 404, 413, and 500 HTTP responses", async () => {
    const alice = generateIdentity();
    for (const status of [401, 413, 500]) {
      const mock = createMockBlossomFetch({ forceStatus: status });
      const store = new BlossomBlobStore({
        baseUrl: "http://localhost:3000",
        crypto: webCryptoAdapter,
        fetchImpl: mock.fetchImpl,
      });

      await expect(
        store.upload(new Uint8Array([1, 2, 3]), alice.secretKey),
      ).rejects.toMatchObject({
        name: "BlossomHttpError",
        status,
      });
    }

    const mock404 = createMockBlossomFetch();
    const store404 = new BlossomBlobStore({
      baseUrl: "http://localhost:3000",
      crypto: webCryptoAdapter,
      fetchImpl: mock404.fetchImpl,
    });
    await expect(store404.download("b".repeat(64))).rejects.toBeInstanceOf(
      BlossomHttpError,
    );
  });
});
