// Public workout posts (Phase 9): NIP-101e kind 1301, so other Nostr fitness
// apps can show them. Built only from a redacted ride (share-privacy.ts).
//
// Tags follow what NIP-101e clients read today: exercise, distance [value,
// unit], duration HH:MM:SS, start/end in Unix seconds, title, client and
// topic tags. Power and heart rate appear only when the redacted summary has
// them. An optional .fit on Blossom is described by an `imeta` tag (NIP-92).

import { assertNoSecrets } from "./device-sync";
import { verifySignedEvent } from "./nostr";
import { WORKOUT_RECORD_KIND } from "./share-endpoints";
import type { RedactedRide, SharedSummary } from "./share-privacy";

export const FIT_MIME = "application/vnd.ant.fit";
const CLIENT = "daft.fit";
const HEX64 = /^[0-9a-f]{64}$/;

export interface WorkoutFile { url: string; sha256: string; size: number }

export interface EventTemplateLike {
  kind: number;
  created_at: number;
  tags: string[][];
  content: string;
}

/** Feed entry read back from anyone's kind 1301, ours or another app's. */
export interface WorkoutPost {
  id: string;
  pubkey: string;
  createdAt: number;
  title: string;
  exercise: string;
  startS: number | null;
  durationS: number | null;
  distanceM: number | null;
  elevationGainM: number | null;
  avgPowerW: number | null;
  avgHrBpm: number | null;
  file: WorkoutFile | null;
  client: string;
}

export function hms(seconds: number): string {
  const s = Math.max(0, Math.round(seconds));
  const p = (n: number) => String(n).padStart(2, "0");
  return `${p(Math.floor(s / 3600))}:${p(Math.floor((s % 3600) / 60))}:${p(s % 60)}`;
}

function parseHms(text: unknown): number | null {
  const m = /^(\d{1,3}):([0-5]\d):([0-5]\d)$/.exec(String(text ?? ""));
  return m ? Number(m[1]) * 3600 + Number(m[2]) * 60 + Number(m[3]) : null;
}

const fixed = (x: number, d: number) => String(Number(x.toFixed(d)));

function summaryLine(s: SharedSummary): string {
  const parts = [s.name || `${(s.sport[0] ?? "").toUpperCase()}${s.sport.slice(1)}`];
  if (s.distanceM) parts.push(`${fixed(s.distanceM / 1000, 2)} km`);
  parts.push(hms(s.durationS));
  if (s.elevationGainM) parts.push(`${s.elevationGainM} m climbing`);
  if (s.avgPowerW) parts.push(`${s.avgPowerW} W avg`);
  if (s.avgHrBpm) parts.push(`${s.avgHrBpm} bpm avg`);
  return parts.join(" · ");
}

/**
 * @param dTag a random id kept with the ride, never the app's own ride id
 * @param nowS created_at, Unix seconds
 */
export function buildWorkoutRecord(ride: RedactedRide, { dTag, file = null, nowS }: { dTag: string; file?: WorkoutFile | null; nowS: number }): EventTemplateLike {
  if (ride.audience !== "public") throw new Error("Only a ride redacted for Public becomes a public post");
  const s = ride.summary;
  const startS = Math.floor(s.startMs / 1000);
  const tags: string[][] = [
    ["d", dTag],
    ["title", s.name || summaryLine(s).split(" · ")[0] || s.sport],
    ["exercise", s.sport],
    ["start", String(startS)],
    ["end", String(startS + s.durationS)],
    ["duration", hms(s.durationS)],
  ];
  if (s.distanceM) tags.push(["distance", fixed(s.distanceM / 1000, 2), "km"]);
  if (s.elevationGainM) tags.push(["elevation_gain", String(s.elevationGainM), "m"]);
  if (s.sport === "running" && s.distanceM && s.durationS) {
    const secPerKm = s.durationS / (s.distanceM / 1000);
    tags.push(["avg_pace", hms(secPerKm).slice(3), "min/km"]);
  }
  if (s.avgPowerW) tags.push(["avg_power", String(s.avgPowerW), "W"]);
  if (s.normalizedPowerW) tags.push(["normalized_power", String(s.normalizedPowerW), "W"]);
  if (s.avgHrBpm) tags.push(["avg_heart_rate", String(s.avgHrBpm), "bpm"]);
  if (s.maxHrBpm) tags.push(["max_heart_rate", String(s.maxHrBpm), "bpm"]);
  if (file) {
    if (!HEX64.test(file.sha256)) throw new Error("file sha256 must be 64 hex characters");
    tags.push(["imeta", `url ${file.url}`, `m ${FIT_MIME}`, `x ${file.sha256}`, `size ${file.size}`]);
  }
  tags.push(["completed", "true"], ["t", s.sport], ["t", "daftfit"], ["client", CLIENT]);
  const template = { kind: WORKOUT_RECORD_KIND, created_at: nowS, tags, content: summaryLine(s) };
  assertNoSecrets(template);
  return template;
}

const numTag = (tags: string[][], name: string): number | null => {
  const v = Number(tags.find((t) => t[0] === name)?.[1]);
  return Number.isFinite(v) ? v : null;
};

function isSafeImetaUrl(raw: string): boolean {
  try {
    const u = new URL(raw);
    if (u.username || u.password) return false;
    if (u.protocol === "https:") return true;
    if (u.protocol === "http:") {
      const h = u.hostname.toLowerCase().replace(/^\[|\]$/g, "");
      return h === "localhost" || h === "127.0.0.1" || h === "::1";
    }
    return false;
  } catch {
    return false;
  }
}

/** Reads a cryptographically signed kind 1301 from any app; unsigned/forged events return null. */
export function parseWorkoutRecord(event: unknown): WorkoutPost | null {
  const verified = verifySignedEvent(event);
  if (!verified || verified.kind !== WORKOUT_RECORD_KIND) return null;
  const tags = verified.tags;
  const get = (n: string) => tags.find((t) => t[0] === n);
  const dist = get("distance");
  let distanceM: number | null = null;
  if (dist && Number.isFinite(Number(dist[1]))) {
    const unit = (dist[2] ?? "km").toLowerCase();
    const factor = unit === "m" ? 1 : unit === "mi" ? 1609.344 : 1000;
    distanceM = Math.round(Number(dist[1]) * factor);
  }
  const start = numTag(tags, "start");
  const end = numTag(tags, "end");
  let file: WorkoutFile | null = null;
  const imeta = tags.find((t) => t[0] === "imeta" && t.includes(`m ${FIT_MIME}`));
  if (imeta) {
    const field = (k: string) => imeta.find((x) => x.startsWith(`${k} `))?.slice(k.length + 1) ?? "";
    const sha = field("x").toLowerCase();
    const url = field("url");
    if (HEX64.test(sha) && isSafeImetaUrl(url)) file = { url, sha256: sha, size: Number(field("size")) || 0 };
  }
  return {
    id: verified.id,
    pubkey: verified.pubkey,
    createdAt: verified.created_at,
    title: String(get("title")?.[1] ?? "").slice(0, 120),
    exercise: String(get("exercise")?.[1] ?? "").slice(0, 40),
    startS: start,
    durationS: parseHms(get("duration")?.[1]) ?? (start !== null && end !== null && end >= start ? end - start : null),
    distanceM,
    elevationGainM: numTag(tags, "elevation_gain"),
    avgPowerW: numTag(tags, "avg_power"),
    avgHrBpm: numTag(tags, "avg_heart_rate"),
    file,
    client: String(get("client")?.[1] ?? "").slice(0, 40),
  };
}
