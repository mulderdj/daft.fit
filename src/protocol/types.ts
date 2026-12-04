export const ACTIVITY_EVENT_KIND = 1301 as const;
export const KEY_GRANT_EVENT_KIND = 1303 as const;
export const GIFT_WRAP_EVENT_KIND = 1059 as const;
export const DELETION_EVENT_KIND = 5 as const;
export const ACTIVITY_MANIFEST_TYPE = "activity.v1" as const;
export const ENCRYPTED_ACTIVITY_TYPE = "activity.enc.v1" as const;
export const TELEMETRY_SCHEMA_VERSION = "telemetry.v1" as const;
export const BLOB_ENCRYPTION_SCHEME_V1 = "aes-256-gcm.v1" as const;

/** Target serialized UTF-8 byte budget for ActivityManifestV1 (Invariant #7). */
export const MANIFEST_TARGET_BYTES = 4096;
/** Hard serialized UTF-8 byte limit for ActivityManifestV1 (Invariant #7). */
export const MANIFEST_MAX_BYTES = 8192;

const SHA256_HEX_RE = /^[0-9a-f]{64}$/;
const PUBKEY_HEX_RE = /^[0-9a-f]{64}$/;
const SIG_HEX_RE = /^[0-9a-f]{128}$/;

export type ProtocolErrorCode =
  | "INVALID_JSON"
  | "INVALID_TYPE"
  | "UNKNOWN_VERSION"
  | "INVALID_VALUE"
  | "FORBIDDEN_FIELD"
  | "MANIFEST_TOO_LARGE"
  | "INVALID_EVENT_SHAPE"
  | "INVALID_KIND"
  | "INVALID_SIGNATURE"
  | "TAG_MISMATCH";

export class ProtocolValidationError extends Error {
  public readonly code: ProtocolErrorCode;

  constructor(code: ProtocolErrorCode, message: string) {
    super(message);
    this.name = "ProtocolValidationError";
    this.code = code;
  }
}

export class ManifestSizeError extends ProtocolValidationError {
  public readonly byteLength: number;
  public readonly maxBytes: number;

  constructor(byteLength: number, maxBytes: number = MANIFEST_MAX_BYTES) {
    super(
      "MANIFEST_TOO_LARGE",
      `Serialized manifest size (${byteLength} bytes) exceeds hard limit (${maxBytes} bytes)`,
    );
    this.name = "ManifestSizeError";
    this.byteLength = byteLength;
    this.maxBytes = maxBytes;
  }
}

export interface NormalizedPoint {
  timestampMs: number;
  lat: number | null;
  lon: number | null;
  altitudeM: number | null;
  distanceM: number | null;
  powerW: number | null;
  heartRateBpm: number | null;
  cadenceRpm: number | null;
  gpsAccuracyM?: number | null;
}

export interface ActivitySourceMetadata {
  kind: "fit" | "phone" | "api";
  provider?: string;
}

export interface NormalizedActivity {
  sport: string;
  points: NormalizedPoint[];
  source: ActivitySourceMetadata;
}

export interface PrivacyZone {
  lat: number;
  lon: number;
  radius_m: number;
}

export interface TrackPoint {
  t: number;
  lat: number | null;
  lon: number | null;
  alt_m: number | null;
  dist_m: number | null;
  pwr_w: number | null;
  hr_bpm: number | null;
  cad_rpm: number | null;
}

export interface TelemetryBlobV1 {
  schema: typeof TELEMETRY_SCHEMA_VERSION;
  sport: string;
  start_time: number;
  segments: TrackPoint[][];
}

export type CoordinatePair = [number, number];
export type BoundingBox = [number, number, number, number];

export interface ActivityPreview {
  segments: CoordinatePair[][];
  bbox: BoundingBox | null;
}

export interface CyclingExtension {
  avg_power_w: number | null;
  avg_hr_bpm: number | null;
  avg_cadence_rpm: number | null;
}

export type ExtensionMetricMap = Record<string, string | number | boolean | null>;

export interface ActivityExtensions {
  cycling?: CyclingExtension;
  [sport: string]: ExtensionMetricMap | CyclingExtension | undefined;
}

export interface BlobEncryptionV1 {
  scheme: typeof BLOB_ENCRYPTION_SCHEME_V1;
  dek_b64: string;
}

export interface BlobReferenceV1 {
  hash: string;
  size_bytes: number;
  encoding: "gzip";
  schema: typeof TELEMETRY_SCHEMA_VERSION;
  encryption: null | BlobEncryptionV1;
}

export type ActivityPrivacyMode = "public" | "followers";

export interface ActivityPrivacyV1 {
  mode: ActivityPrivacyMode;
  redacted: boolean;
}

export interface ActivityManifestV1 {
  type: typeof ACTIVITY_MANIFEST_TYPE;
  sport: string;
  start_time: number;
  end_time: number;
  duration_s: number;
  distance_m: number;
  elevation_gain_m: number;
  preview: ActivityPreview;
  extensions: ActivityExtensions;
  blob: BlobReferenceV1;
  privacy: ActivityPrivacyV1;
}

export interface NostrEvent {
  id: string;
  pubkey: string;
  created_at: number;
  kind: number;
  tags: string[][];
  content: string;
  sig: string;
}

export interface ActivityEvent extends NostrEvent {
  kind: typeof ACTIVITY_EVENT_KIND;
}

export type TelemetryValidationMode = "strict" | "pre-serialize";

export function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === "object" && value !== null && !Array.isArray(value);
}

export function isSha256Hex(value: unknown): value is string {
  return typeof value === "string" && SHA256_HEX_RE.test(value);
}

export function isPubkeyHex(value: unknown): value is string {
  return typeof value === "string" && PUBKEY_HEX_RE.test(value);
}

export function isSigHex(value: unknown): value is string {
  return typeof value === "string" && SIG_HEX_RE.test(value);
}

function assertFiniteNumber(value: unknown, field: string): asserts value is number {
  if (typeof value !== "number" || !Number.isFinite(value)) {
    throw new ProtocolValidationError(
      "INVALID_VALUE",
      `Expected finite number for ${field}`,
    );
  }
}

function assertInteger(value: unknown, field: string): asserts value is number {
  assertFiniteNumber(value, field);
  if (!Number.isInteger(value)) {
    throw new ProtocolValidationError(
      "INVALID_VALUE",
      `Expected integer for ${field}`,
    );
  }
}

function assertNullableFiniteNumber(
  value: unknown,
  field: string,
): asserts value is number | null {
  if (value === null) {
    return;
  }
  assertFiniteNumber(value, field);
}

function assertNullableInteger(
  value: unknown,
  field: string,
): asserts value is number | null {
  if (value === null) {
    return;
  }
  assertInteger(value, field);
}

function assertNonEmptyString(value: unknown, field: string): asserts value is string {
  if (typeof value !== "string" || value.trim().length === 0) {
    throw new ProtocolValidationError(
      "INVALID_VALUE",
      `Expected non-empty string for ${field}`,
    );
  }
}

function assertLat(value: number, field: string): void {
  if (value < -90 || value > 90) {
    throw new ProtocolValidationError(
      "INVALID_VALUE",
      `${field} must be between -90 and 90`,
    );
  }
}

function assertLon(value: number, field: string): void {
  if (value < -180 || value > 180) {
    throw new ProtocolValidationError(
      "INVALID_VALUE",
      `${field} must be between -180 and 180`,
    );
  }
}

function assertNoUndefinedProperties(
  obj: Record<string, unknown>,
  requiredKeys: readonly string[],
  context: string,
): void {
  for (const key of requiredKeys) {
    if (!Object.prototype.hasOwnProperty.call(obj, key) || obj[key] === undefined) {
      throw new ProtocolValidationError(
        "INVALID_VALUE",
        `Missing or undefined required field "${key}" in ${context} (use explicit null)`,
      );
    }
  }
  for (const [key, val] of Object.entries(obj)) {
    if (val === undefined) {
      throw new ProtocolValidationError(
        "INVALID_VALUE",
        `Field "${key}" in ${context} must not be undefined (use explicit null)`,
      );
    }
  }
}

export function assertValidPrivacyZone(
  value: unknown,
  context = "PrivacyZone",
): asserts value is PrivacyZone {
  if (!isRecord(value)) {
    throw new ProtocolValidationError("INVALID_TYPE", `${context} must be an object`);
  }
  assertNoUndefinedProperties(value, ["lat", "lon", "radius_m"], context);
  assertFiniteNumber(value.lat, `${context}.lat`);
  assertFiniteNumber(value.lon, `${context}.lon`);
  assertFiniteNumber(value.radius_m, `${context}.radius_m`);
  assertLat(value.lat, `${context}.lat`);
  assertLon(value.lon, `${context}.lon`);
  if (value.radius_m <= 0) {
    throw new ProtocolValidationError(
      "INVALID_VALUE",
      `${context}.radius_m must be > 0`,
    );
  }
}

const TRACK_POINT_KEYS = [
  "t",
  "lat",
  "lon",
  "alt_m",
  "dist_m",
  "pwr_w",
  "hr_bpm",
  "cad_rpm",
] as const;

export function assertValidTrackPoint(
  value: unknown,
  context = "TrackPoint",
  mode: TelemetryValidationMode = "strict",
): asserts value is TrackPoint {
  if (!isRecord(value)) {
    throw new ProtocolValidationError("INVALID_TYPE", `${context} must be an object`);
  }
  assertNoUndefinedProperties(value, TRACK_POINT_KEYS, context);

  if (mode === "strict") {
    assertInteger(value.t, `${context}.t`);
  } else {
    assertFiniteNumber(value.t, `${context}.t`);
  }

  assertNullableFiniteNumber(value.lat, `${context}.lat`);
  assertNullableFiniteNumber(value.lon, `${context}.lon`);
  if ((value.lat === null) !== (value.lon === null)) {
    throw new ProtocolValidationError(
      "INVALID_VALUE",
      `${context}.lat and ${context}.lon must either both be numbers or both be null`,
    );
  }
  if (value.lat !== null && value.lon !== null) {
    assertLat(value.lat, `${context}.lat`);
    assertLon(value.lon, `${context}.lon`);
  }
  assertNullableFiniteNumber(value.alt_m, `${context}.alt_m`);
  assertNullableFiniteNumber(value.dist_m, `${context}.dist_m`);

  if (mode === "strict") {
    assertNullableInteger(value.pwr_w, `${context}.pwr_w`);
    assertNullableInteger(value.hr_bpm, `${context}.hr_bpm`);
    assertNullableInteger(value.cad_rpm, `${context}.cad_rpm`);
  } else {
    assertNullableFiniteNumber(value.pwr_w, `${context}.pwr_w`);
    assertNullableFiniteNumber(value.hr_bpm, `${context}.hr_bpm`);
    assertNullableFiniteNumber(value.cad_rpm, `${context}.cad_rpm`);
  }
}

export function assertValidTelemetryBlobV1(
  value: unknown,
  mode: TelemetryValidationMode = "strict",
): asserts value is TelemetryBlobV1 {
  if (!isRecord(value)) {
    throw new ProtocolValidationError(
      "INVALID_TYPE",
      "TelemetryBlobV1 must be an object",
    );
  }
  if (Object.prototype.hasOwnProperty.call(value, "source")) {
    throw new ProtocolValidationError(
      "FORBIDDEN_FIELD",
      'TelemetryBlobV1 must not contain local "source" metadata',
    );
  }
  assertNoUndefinedProperties(
    value,
    ["schema", "sport", "start_time", "segments"],
    "TelemetryBlobV1",
  );
  if (value.schema !== TELEMETRY_SCHEMA_VERSION) {
    throw new ProtocolValidationError(
      "UNKNOWN_VERSION",
      `Unsupported telemetry schema: ${String(value.schema)}`,
    );
  }
  assertNonEmptyString(value.sport, "TelemetryBlobV1.sport");
  if (mode === "strict") {
    assertInteger(value.start_time, "TelemetryBlobV1.start_time");
  } else {
    assertFiniteNumber(value.start_time, "TelemetryBlobV1.start_time");
  }

  if (!Array.isArray(value.segments)) {
    throw new ProtocolValidationError(
      "INVALID_TYPE",
      "TelemetryBlobV1.segments must be an array",
    );
  }
  for (let s = 0; s < value.segments.length; s++) {
    const seg = value.segments[s];
    if (!Array.isArray(seg)) {
      throw new ProtocolValidationError(
        "INVALID_TYPE",
        `TelemetryBlobV1.segments[${s}] must be an array`,
      );
    }
    for (let p = 0; p < seg.length; p++) {
      assertValidTrackPoint(seg[p], `TelemetryBlobV1.segments[${s}][${p}]`, mode);
    }
  }
}

function assertValidPreview(value: unknown): asserts value is ActivityPreview {
  if (!isRecord(value)) {
    throw new ProtocolValidationError(
      "INVALID_TYPE",
      "ActivityManifestV1.preview must be an object",
    );
  }
  assertNoUndefinedProperties(value, ["segments", "bbox"], "preview");

  if (!Array.isArray(value.segments)) {
    throw new ProtocolValidationError(
      "INVALID_TYPE",
      "preview.segments must be an array",
    );
  }
  for (let s = 0; s < value.segments.length; s++) {
    const seg = value.segments[s];
    if (!Array.isArray(seg)) {
      throw new ProtocolValidationError(
        "INVALID_TYPE",
        `preview.segments[${s}] must be an array`,
      );
    }
    for (let p = 0; p < seg.length; p++) {
      const pair = seg[p];
      if (!Array.isArray(pair) || pair.length !== 2) {
        throw new ProtocolValidationError(
          "INVALID_VALUE",
          `preview.segments[${s}][${p}] must be a [lat, lon] pair`,
        );
      }
      assertFiniteNumber(pair[0], `preview.segments[${s}][${p}][0]`);
      assertFiniteNumber(pair[1], `preview.segments[${s}][${p}][1]`);
      assertLat(pair[0], `preview.segments[${s}][${p}][0]`);
      assertLon(pair[1], `preview.segments[${s}][${p}][1]`);
    }
  }

  if (value.bbox !== null) {
    if (!Array.isArray(value.bbox) || value.bbox.length !== 4) {
      throw new ProtocolValidationError(
        "INVALID_VALUE",
        "preview.bbox must be null or [minLat, minLon, maxLat, maxLon]",
      );
    }
    assertFiniteNumber(value.bbox[0], "preview.bbox[0]");
    assertFiniteNumber(value.bbox[1], "preview.bbox[1]");
    assertFiniteNumber(value.bbox[2], "preview.bbox[2]");
    assertFiniteNumber(value.bbox[3], "preview.bbox[3]");
    assertLat(value.bbox[0], "preview.bbox[0]");
    assertLon(value.bbox[1], "preview.bbox[1]");
    assertLat(value.bbox[2], "preview.bbox[2]");
    assertLon(value.bbox[3], "preview.bbox[3]");
    if (value.bbox[0] > value.bbox[2] || value.bbox[1] > value.bbox[3]) {
      throw new ProtocolValidationError(
        "INVALID_VALUE",
        "preview.bbox min coordinates must not exceed max coordinates",
      );
    }
  }
}

function assertValidExtensions(value: unknown): asserts value is ActivityExtensions {
  if (!isRecord(value)) {
    throw new ProtocolValidationError(
      "INVALID_TYPE",
      "ActivityManifestV1.extensions must be an object",
    );
  }
  for (const [sportKey, extVal] of Object.entries(value)) {
    if (extVal === undefined) {
      throw new ProtocolValidationError(
        "INVALID_VALUE",
        `extensions.${sportKey} must not be undefined`,
      );
    }
    if (!isRecord(extVal)) {
      throw new ProtocolValidationError(
        "INVALID_TYPE",
        `extensions.${sportKey} must be an object`,
      );
    }
    if (sportKey === "cycling") {
      assertNoUndefinedProperties(
        extVal,
        ["avg_power_w", "avg_hr_bpm", "avg_cadence_rpm"],
        "extensions.cycling",
      );
      assertNullableInteger(extVal.avg_power_w, "extensions.cycling.avg_power_w");
      assertNullableInteger(extVal.avg_hr_bpm, "extensions.cycling.avg_hr_bpm");
      assertNullableInteger(
        extVal.avg_cadence_rpm,
        "extensions.cycling.avg_cadence_rpm",
      );
    } else {
      for (const [metricKey, metricVal] of Object.entries(extVal)) {
        if (metricVal === undefined) {
          throw new ProtocolValidationError(
            "INVALID_VALUE",
            `extensions.${sportKey}.${metricKey} must not be undefined`,
          );
        }
        if (typeof metricVal === "number" && !Number.isFinite(metricVal)) {
          throw new ProtocolValidationError(
            "INVALID_VALUE",
            `extensions.${sportKey}.${metricKey} must be a finite number`,
          );
        }
      }
    }
  }
}

function assertValidBlobRef(value: unknown): asserts value is BlobReferenceV1 {
  if (!isRecord(value)) {
    throw new ProtocolValidationError(
      "INVALID_TYPE",
      "ActivityManifestV1.blob must be an object",
    );
  }
  assertNoUndefinedProperties(
    value,
    ["hash", "size_bytes", "encoding", "schema", "encryption"],
    "blob",
  );
  if (!isSha256Hex(value.hash)) {
    throw new ProtocolValidationError(
      "INVALID_VALUE",
      "blob.hash must be a 64-char lowercase SHA-256 hex string",
    );
  }
  assertInteger(value.size_bytes, "blob.size_bytes");
  if (value.size_bytes <= 0) {
    throw new ProtocolValidationError(
      "INVALID_VALUE",
      "blob.size_bytes must be a positive integer",
    );
  }
  if (value.encoding !== "gzip") {
    throw new ProtocolValidationError(
      "UNKNOWN_VERSION",
      `Unsupported blob encoding: ${String(value.encoding)}`,
    );
  }
  if (value.schema !== TELEMETRY_SCHEMA_VERSION) {
    throw new ProtocolValidationError(
      "UNKNOWN_VERSION",
      `Unsupported blob schema: ${String(value.schema)}`,
    );
  }
  if (value.encryption !== null) {
    if (!isRecord(value.encryption)) {
      throw new ProtocolValidationError(
        "INVALID_TYPE",
        "blob.encryption must be null or an encryption descriptor object",
      );
    }
    assertNoUndefinedProperties(
      value.encryption,
      ["scheme", "dek_b64"],
      "blob.encryption",
    );
    if (value.encryption.scheme !== BLOB_ENCRYPTION_SCHEME_V1) {
      throw new ProtocolValidationError(
        "UNKNOWN_VERSION",
        `Unsupported blob encryption scheme: ${String(value.encryption.scheme)}`,
      );
    }
    if (
      typeof value.encryption.dek_b64 !== "string" ||
      !/^[A-Za-z0-9+/]{43}=$/.test(value.encryption.dek_b64)
    ) {
      throw new ProtocolValidationError(
        "INVALID_VALUE",
        "blob.encryption.dek_b64 must be a base64-encoded 32-byte AES-256 key",
      );
    }
  }
}

function assertValidPrivacy(value: unknown): asserts value is ActivityPrivacyV1 {
  if (!isRecord(value)) {
    throw new ProtocolValidationError(
      "INVALID_TYPE",
      "ActivityManifestV1.privacy must be an object",
    );
  }
  assertNoUndefinedProperties(value, ["mode", "redacted"], "privacy");
  if (value.mode !== "public" && value.mode !== "followers") {
    throw new ProtocolValidationError(
      "UNKNOWN_VERSION",
      `Unsupported privacy mode: ${String(value.mode)}`,
    );
  }
  if (typeof value.redacted !== "boolean") {
    throw new ProtocolValidationError(
      "INVALID_TYPE",
      "privacy.redacted must be a boolean",
    );
  }
}

export function assertValidActivityManifestV1(
  value: unknown,
): asserts value is ActivityManifestV1 {
  if (!isRecord(value)) {
    throw new ProtocolValidationError(
      "INVALID_TYPE",
      "ActivityManifestV1 must be an object",
    );
  }
  if (Object.prototype.hasOwnProperty.call(value, "source")) {
    throw new ProtocolValidationError(
      "FORBIDDEN_FIELD",
      'ActivityManifestV1 must not contain local "source" metadata',
    );
  }
  assertNoUndefinedProperties(
    value,
    [
      "type",
      "sport",
      "start_time",
      "end_time",
      "duration_s",
      "distance_m",
      "elevation_gain_m",
      "preview",
      "extensions",
      "blob",
      "privacy",
    ],
    "ActivityManifestV1",
  );

  if (value.type !== ACTIVITY_MANIFEST_TYPE) {
    throw new ProtocolValidationError(
      "UNKNOWN_VERSION",
      `Unsupported manifest type: ${String(value.type)}`,
    );
  }
  assertNonEmptyString(value.sport, "ActivityManifestV1.sport");
  assertInteger(value.start_time, "ActivityManifestV1.start_time");
  assertInteger(value.end_time, "ActivityManifestV1.end_time");
  if (value.end_time < value.start_time) {
    throw new ProtocolValidationError(
      "INVALID_VALUE",
      "ActivityManifestV1.end_time must be >= start_time",
    );
  }
  assertInteger(value.duration_s, "ActivityManifestV1.duration_s");
  if (value.duration_s < 0) {
    throw new ProtocolValidationError(
      "INVALID_VALUE",
      "ActivityManifestV1.duration_s must be >= 0",
    );
  }
  assertFiniteNumber(value.distance_m, "ActivityManifestV1.distance_m");
  if (value.distance_m < 0) {
    throw new ProtocolValidationError(
      "INVALID_VALUE",
      "ActivityManifestV1.distance_m must be >= 0",
    );
  }
  assertFiniteNumber(value.elevation_gain_m, "ActivityManifestV1.elevation_gain_m");
  if (value.elevation_gain_m < 0) {
    throw new ProtocolValidationError(
      "INVALID_VALUE",
      "ActivityManifestV1.elevation_gain_m must be >= 0",
    );
  }

  assertValidPreview(value.preview);
  assertValidExtensions(value.extensions);
  assertValidBlobRef(value.blob);
  assertValidPrivacy(value.privacy);

  if (value.privacy.mode === "public" && value.blob.encryption !== null) {
    throw new ProtocolValidationError(
      "INVALID_VALUE",
      "Public activity manifests must have blob.encryption === null",
    );
  }
  if (value.privacy.mode === "followers" && value.blob.encryption === null) {
    throw new ProtocolValidationError(
      "INVALID_VALUE",
      "Followers-only activity manifests must include blob.encryption",
    );
  }
}

export function assertValidNormalizedActivity(
  value: unknown,
): asserts value is NormalizedActivity {
  if (!isRecord(value)) {
    throw new ProtocolValidationError(
      "INVALID_TYPE",
      "NormalizedActivity must be an object",
    );
  }
  assertNoUndefinedProperties(
    value,
    ["sport", "points", "source"],
    "NormalizedActivity",
  );
  assertNonEmptyString(value.sport, "NormalizedActivity.sport");

  if (!isRecord(value.source)) {
    throw new ProtocolValidationError(
      "INVALID_TYPE",
      "NormalizedActivity.source must be an object",
    );
  }
  if (
    value.source.kind !== "fit" &&
    value.source.kind !== "phone" &&
    value.source.kind !== "api"
  ) {
    throw new ProtocolValidationError(
      "INVALID_VALUE",
      `Invalid NormalizedActivity.source.kind: ${String(value.source.kind)}`,
    );
  }
  if (
    value.source.provider !== undefined &&
    typeof value.source.provider !== "string"
  ) {
    throw new ProtocolValidationError(
      "INVALID_TYPE",
      "NormalizedActivity.source.provider must be a string when present",
    );
  }

  if (!Array.isArray(value.points)) {
    throw new ProtocolValidationError(
      "INVALID_TYPE",
      "NormalizedActivity.points must be an array",
    );
  }
  for (let i = 0; i < value.points.length; i++) {
    const pt = value.points[i];
    if (!isRecord(pt)) {
      throw new ProtocolValidationError(
        "INVALID_TYPE",
        `NormalizedActivity.points[${i}] must be an object`,
      );
    }
    assertNoUndefinedProperties(
      pt,
      [
        "timestampMs",
        "lat",
        "lon",
        "altitudeM",
        "distanceM",
        "powerW",
        "heartRateBpm",
        "cadenceRpm",
      ],
      `NormalizedActivity.points[${i}]`,
    );
    assertFiniteNumber(pt.timestampMs, `points[${i}].timestampMs`);
    assertNullableFiniteNumber(pt.lat, `points[${i}].lat`);
    assertNullableFiniteNumber(pt.lon, `points[${i}].lon`);
    assertNullableFiniteNumber(pt.altitudeM, `points[${i}].altitudeM`);
    assertNullableFiniteNumber(pt.distanceM, `points[${i}].distanceM`);
    assertNullableFiniteNumber(pt.powerW, `points[${i}].powerW`);
    assertNullableFiniteNumber(pt.heartRateBpm, `points[${i}].heartRateBpm`);
    assertNullableFiniteNumber(pt.cadenceRpm, `points[${i}].cadenceRpm`);
    if (Object.prototype.hasOwnProperty.call(pt, "gpsAccuracyM")) {
      assertNullableFiniteNumber(pt.gpsAccuracyM, `points[${i}].gpsAccuracyM`);
    }
  }
}

export function assertValidNostrEventShape(
  value: unknown,
): asserts value is NostrEvent {
  if (!isRecord(value)) {
    throw new ProtocolValidationError(
      "INVALID_EVENT_SHAPE",
      "Nostr event must be an object",
    );
  }
  if (!isSha256Hex(value.id)) {
    throw new ProtocolValidationError(
      "INVALID_EVENT_SHAPE",
      "Nostr event id must be a 64-char lowercase hex string",
    );
  }
  if (!isPubkeyHex(value.pubkey)) {
    throw new ProtocolValidationError(
      "INVALID_EVENT_SHAPE",
      "Nostr event pubkey must be a 64-char lowercase hex string",
    );
  }
  assertInteger(value.created_at, "event.created_at");
  assertInteger(value.kind, "event.kind");
  if (!Array.isArray(value.tags)) {
    throw new ProtocolValidationError(
      "INVALID_EVENT_SHAPE",
      "Nostr event tags must be an array of string arrays",
    );
  }
  for (let i = 0; i < value.tags.length; i++) {
    const tag = value.tags[i];
    if (!Array.isArray(tag) || !tag.every((item) => typeof item === "string")) {
      throw new ProtocolValidationError(
        "INVALID_EVENT_SHAPE",
        `Nostr event tags[${i}] must be a string array`,
      );
    }
  }
  if (typeof value.content !== "string") {
    throw new ProtocolValidationError(
      "INVALID_EVENT_SHAPE",
      "Nostr event content must be a string",
    );
  }
  if (!isSigHex(value.sig)) {
    throw new ProtocolValidationError(
      "INVALID_EVENT_SHAPE",
      "Nostr event sig must be a 128-char lowercase hex string",
    );
  }
}
