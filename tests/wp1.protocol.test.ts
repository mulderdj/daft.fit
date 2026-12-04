import { finalizeEvent } from "nostr-tools";
import { describe, expect, it } from "vitest";
import {
  nodeOrWebCompressionAdapter,
  webCryptoAdapter,
} from "../src/adapters/types";
import {
  createActivityEvent,
  generateIdentity,
  utf8ByteLength,
  verifyActivityEvent,
} from "../src/protocol/nostr";
import {
  parseTelemetryV1,
  serializeTelemetryV1,
} from "../src/protocol/telemetry";
import {
  ACTIVITY_EVENT_KIND,
  MANIFEST_MAX_BYTES,
  ManifestSizeError,
  ProtocolValidationError,
  type ActivityManifestV1,
  type TelemetryBlobV1,
  type TrackPoint,
} from "../src/protocol/types";

const SAMPLE_HASH =
  "7d3f1a2b3c4d5e6f708192a3b4c5d6e7f8091a2b3c4d5e6f708192a3b4c588e1";

function makeSampleManifest(
  overrides: Partial<ActivityManifestV1> = {},
): ActivityManifestV1 {
  return {
    type: "activity.v1",
    sport: "cycling",
    start_time: 1764410400,
    end_time: 1764418040,
    duration_s: 7640,
    distance_m: 64200,
    elevation_gain_m: 1180,
    preview: {
      segments: [
        [
          [45.3712, 5.6214],
          [45.3728, 5.6231],
        ],
      ],
      bbox: [45.351, 5.61, 45.412, 5.689],
    },
    extensions: {
      cycling: {
        avg_power_w: 205,
        avg_hr_bpm: 148,
        avg_cadence_rpm: 86,
      },
    },
    blob: {
      hash: SAMPLE_HASH,
      size_bytes: 184320,
      encoding: "gzip",
      schema: "telemetry.v1",
      encryption: null,
    },
    privacy: {
      mode: "public",
      redacted: true,
    },
    ...overrides,
  };
}

describe("WP1 — Core Protocol, Deterministic Telemetry & NIP-01 Signing", () => {
  it("produces identical event IDs and valid signatures across two independent client instances", () => {
    const alice = generateIdentity();
    const manifest = makeSampleManifest();
    const fixedTimestamp = 1764420000;

    const eventA = createActivityEvent(manifest, alice.secretKey, fixedTimestamp);
    const eventB = createActivityEvent(
      structuredClone(manifest),
      new Uint8Array(alice.secretKey),
      fixedTimestamp,
    );

    expect(eventA.kind).toBe(ACTIVITY_EVENT_KIND);
    expect(eventA.pubkey).toBe(alice.pubkey);
    expect(eventA.id).toBe(eventB.id);

    const verifiedA = verifyActivityEvent(JSON.parse(JSON.stringify(eventA)));
    const verifiedB = verifyActivityEvent(JSON.parse(JSON.stringify(eventB)));

    expect(verifiedA.ok).toBe(true);
    expect(verifiedB.ok).toBe(true);
    if (verifiedA.ok && verifiedB.ok) {
      expect(verifiedA.event.id).toBe(verifiedB.event.id);
      expect(verifiedA.manifest).toEqual(manifest);
    }
  });

  it("rejects tampering with content, tags, pubkey, id, or sig", () => {
    const alice = generateIdentity();
    const bob = generateIdentity();
    const event = createActivityEvent(makeSampleManifest(), alice.secretKey, 1764420000);

    const resContent = verifyActivityEvent({
      ...event,
      content: event.content.replace("64200", "99999"),
    });
    expect(resContent.ok).toBe(false);
    if (!resContent.ok) {
      expect(resContent.error.code).toBe("INVALID_SIGNATURE");
    }

    expect(
      verifyActivityEvent({
        ...event,
        tags: [...event.tags, ["extra", "tamper"]],
      }).ok,
    ).toBe(false);

    expect(
      verifyActivityEvent({
        ...event,
        pubkey: bob.pubkey,
      }).ok,
    ).toBe(false);

    const flippedSig =
      (event.sig[0] === "0" ? "1" : "0") + event.sig.slice(1);
    const resSig = verifyActivityEvent({ ...event, sig: flippedSig });
    expect(resSig.ok).toBe(false);
    if (!resSig.ok) {
      expect(resSig.error.code).toBe("INVALID_SIGNATURE");
    }

    const flippedId = (event.id[0] === "0" ? "1" : "0") + event.id.slice(1);
    expect(verifyActivityEvent({ ...event, id: flippedId }).ok).toBe(false);
  });

  it("rejects events whose x tag does not match manifest.blob.hash", () => {
    const alice = generateIdentity();
    const manifest = makeSampleManifest();
    const wrongHash = "a".repeat(64);

    const mismatchedEvent = finalizeEvent(
      {
        kind: ACTIVITY_EVENT_KIND,
        created_at: 1764420000,
        tags: [
          ["t", "activity.v1"],
          ["sport", manifest.sport],
          ["x", wrongHash],
        ],
        content: JSON.stringify(manifest),
      },
      alice.secretKey,
    );

    const res = verifyActivityEvent(mismatchedEvent);
    expect(res.ok).toBe(false);
    if (!res.ok) {
      expect(res.error.code).toBe("TAG_MISMATCH");
    }
  });

  it("enforces the 8,192-byte UTF-8 manifest hard limit on creation and verification", () => {
    const alice = generateIdentity();

    const hugeSegment: [number, number][] = Array.from({ length: 500 }, (_, i) => [
      45.1 + i * 0.0001,
      5.1 + i * 0.0001,
    ]);
    const oversizedManifest = makeSampleManifest({
      preview: {
        segments: [hugeSegment],
        bbox: [45.1, 5.1, 45.15, 5.15],
      },
    });
    const oversizedJson = JSON.stringify(oversizedManifest);
    expect(utf8ByteLength(oversizedJson)).toBeGreaterThan(MANIFEST_MAX_BYTES);

    expect(() =>
      createActivityEvent(oversizedManifest, alice.secretKey, 1764420000),
    ).toThrow(ManifestSizeError);

    const rogueSigned = finalizeEvent(
      {
        kind: ACTIVITY_EVENT_KIND,
        created_at: 1764420000,
        tags: [
          ["t", "activity.v1"],
          ["sport", oversizedManifest.sport],
          ["x", oversizedManifest.blob.hash],
        ],
        content: oversizedJson,
      },
      alice.secretKey,
    );

    const verified = verifyActivityEvent(rogueSigned);
    expect(verified.ok).toBe(false);
    if (!verified.ok) {
      expect(verified.error).toBeInstanceOf(ManifestSizeError);
      expect(verified.error.code).toBe("MANIFEST_TOO_LARGE");
    }
  });

  it("rejects undefined, NaN, unknown versions, and forbidden source fields", () => {
    const alice = generateIdentity();

    const badVersion = {
      ...makeSampleManifest(),
      type: "activity.v99",
    } as unknown as ActivityManifestV1;
    expect(() => createActivityEvent(badVersion, alice.secretKey)).toThrow(
      ProtocolValidationError,
    );

    const withSource = {
      ...makeSampleManifest(),
      source: { kind: "fit", provider: "garmin" },
    } as unknown as ActivityManifestV1;
    expect(() => createActivityEvent(withSource, alice.secretKey)).toThrow(
      ProtocolValidationError,
    );

    const badTelemetry = {
      schema: "telemetry.v1",
      sport: "cycling",
      start_time: 1764410400,
      segments: [
        [
          {
            t: 1764410400,
            lat: Number.NaN,
            lon: 5.62,
            alt_m: null,
            dist_m: 0,
            pwr_w: undefined,
            hr_bpm: null,
            cad_rpm: null,
          },
        ],
      ],
    } as unknown as TelemetryBlobV1;
    expect(() => serializeTelemetryV1(badTelemetry)).toThrow(
      ProtocolValidationError,
    );

    // parseTelemetryV1 strictly enforces integer metrics on wire payloads
    expect(() =>
      parseTelemetryV1(
        '{"schema":"telemetry.v1","sport":"cycling","start_time":1764410400,"segments":[[{"t":1764410400.5,"lat":45.1,"lon":5.1,"alt_m":100,"dist_m":0,"pwr_w":200,"hr_bpm":140,"cad_rpm":85}]]}',
      ),
    ).toThrow(ProtocolValidationError);
  });

  it("serializes telemetry deterministically regardless of key insertion order, rounding, or point order", () => {
    const pointLate: TrackPoint = {
      cad_rpm: 86.4,
      hr_bpm: 145.6,
      pwr_w: 210.2,
      dist_m: 12.34,
      alt_m: 312.56,
      lon: 5.6214049,
      lat: 45.3712049,
      t: 1764410402.2,
    };
    const pointEarly: TrackPoint = {
      t: 1764410400,
      lat: -0.0,
      lon: 5.6214,
      alt_m: -0.04,
      dist_m: 0.0,
      pwr_w: null,
      hr_bpm: 132,
      cad_rpm: 84,
    };

    const blobScrambled = {
      segments: [[pointLate, pointEarly]],
      start_time: 1764410400,
      sport: "cycling",
      schema: "telemetry.v1",
    } as TelemetryBlobV1;

    const blobOrdered: TelemetryBlobV1 = {
      schema: "telemetry.v1",
      sport: "cycling",
      start_time: 1764410400,
      segments: [
        [
          {
            t: 1764410400,
            lat: 0,
            lon: 5.6214,
            alt_m: 0,
            dist_m: 0,
            pwr_w: null,
            hr_bpm: 132,
            cad_rpm: 84,
          },
          {
            t: 1764410402,
            lat: 45.3712,
            lon: 5.6214,
            alt_m: 312.6,
            dist_m: 12.3,
            pwr_w: 210,
            hr_bpm: 146,
            cad_rpm: 86,
          },
        ],
      ],
    };

    const jsonA = serializeTelemetryV1(blobScrambled);
    const jsonB = serializeTelemetryV1(blobOrdered);

    expect(jsonA).toBe(jsonB);
    expect(jsonA).toBe(
      '{"schema":"telemetry.v1","sport":"cycling","start_time":1764410400,"segments":[[{"t":1764410400,"lat":0,"lon":5.6214,"alt_m":0,"dist_m":0,"pwr_w":null,"hr_bpm":132,"cad_rpm":84},{"t":1764410402,"lat":45.3712,"lon":5.6214,"alt_m":312.6,"dist_m":12.3,"pwr_w":210,"hr_bpm":146,"cad_rpm":86}]]}',
    );
  });

  it("passes full gzip -> sha256 -> verify -> gunzip -> parseTelemetryV1 round-trip", async () => {
    const segment: TrackPoint[] = Array.from({ length: 2000 }, (_, i) => ({
      t: 1764410400 + i,
      lat: 45.3712 + i * 0.00005,
      lon: 5.6214 + i * 0.00003,
      alt_m: 312.5 + i * 0.1,
      dist_m: i * 8.2,
      pwr_w: 200 + (i % 40),
      hr_bpm: 140 + (i % 20),
      cad_rpm: 85 + (i % 10),
    }));

    const blob: TelemetryBlobV1 = {
      schema: "telemetry.v1",
      sport: "cycling",
      start_time: 1764410400,
      segments: [segment],
    };

    const canonicalJson = serializeTelemetryV1(blob);
    const rawBytes = new TextEncoder().encode(canonicalJson);

    const compressed = await nodeOrWebCompressionAdapter.gzip(rawBytes);
    expect(compressed.byteLength).toBeLessThan(rawBytes.byteLength);

    const publishedHash = await webCryptoAdapter.sha256(compressed);
    expect(publishedHash).toMatch(/^[0-9a-f]{64}$/);

    const receivedHash = await webCryptoAdapter.sha256(compressed);
    expect(receivedHash).toBe(publishedHash);

    const decompressed = await nodeOrWebCompressionAdapter.gunzip(compressed);
    const decodedJson = new TextDecoder().decode(decompressed);
    expect(decodedJson).toBe(canonicalJson);

    const parsed = parseTelemetryV1(decodedJson);
    expect(parsed.schema).toBe("telemetry.v1");
    expect(parsed.segments).toHaveLength(1);
    expect(parsed.segments[0]).toHaveLength(2000);
    expect(parsed.segments[0]![0]!.t).toBe(1764410400);
    expect(parsed.segments[0]![1999]!.t).toBe(1764412399);
  });
});
