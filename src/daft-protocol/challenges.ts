// Challenges, awards and proofs (Phase 9b Batch 1).
//
// Nobody is an authority by default: any rider or club can define a challenge
// (kind 30009) and every award (kind 8) is signed by the athlete who rode it,
// citing the definition and carrying a `proof` of what the ride showed. Who
// counts is decided on the viewer's device (clubs.js): a definition from a
// club the viewer follows is "curated", an award co-signed by 2 peers the
// viewer knows is "peer_witnessed", anything else is "personal".
//
// A witness signs a digest of the athlete, the definition and the proof, not
// the award's event id, so witness tags can be added to the award later.
//
// A definition is built only from its rules, in one fixed tag order, so the
// compact binary form (for QR codes) rebuilds the exact signed event.

import { schnorr } from "@noble/curves/secp256k1.js";
import { sha256 } from "@noble/hashes/sha2.js";
import { bytesToHex, hexToBytes, utf8ToBytes } from "@noble/hashes/utils.js";
import { verifyEvent, type Event, type EventTemplate } from "nostr-tools/pure";

export const CHALLENGE_KIND = 30009;
export const AWARD_KIND = 8;
export const PROFILE_BADGES_KIND = 10008;
export const FOLLOW_SET_KIND = 30000;
export const CHALLENGE_D_PREFIX = "daft.fit:challenge:";
export const CLUBS_LIST_D = "daft.fit:clubs";
export const PROOF_VERSION = 1;
export const PROOF_V2 = 2;
export const CHALLENGE_V2 = 2;
export const GRADER_V2 = 2;
export const CONTENT_MAX_BYTES = 8192;      // INVARIANTS.md #7 hard limit (< 8 KB)
export const INLINE_ASSET_MAX_BYTES = 4096; // INVARIANTS.md #7 target (< 4 KB); larger assets spill to `blob` tag
export const TIERS = ["bronze", "silver", "gold", "signature"] as const;
export const SPORTS = ["cycling", "running", "multisport"] as const;
export const ENVS = ["any", "indoor", "outdoor"] as const;
export const EMBLEMS = ["circle", "hexagon", "shield", "diamond", "chevron", "triangle"] as const;
export const BLOCK_KINDS = ["totals", "segment", "best_effort", "workout", "quest"] as const;
export const TOTAL_METRICS = ["distance_m", "duration_s", "climb_m", "work_kj", "tss", "sessions", "streak_days"] as const;
export const BEST_METRICS = ["power_w", "power_wkg", "power_pct_ftp", "run_distance_s", "run_gap_pct_cs"] as const;
export const SCALES = ["absolute", "personal"] as const;
export const QUEST_MODES = ["all", "any", "ordered"] as const;
export const MEDAL_RULES = ["lowest", "fixed"] as const;
export const TITLE_MAX_BYTES = 64;
export const TITLE_MAX_CHARS = 32;
export const DESCRIPTION_MAX_BYTES = 120;   // v1: with every other field at its limit, the Invite QR link stays under 520 bytes
export const DESCRIPTION_V2_MAX_BYTES = 240;
export const MAX_STEPS = 16;
export const MAX_V2_STEPS = 200;

export type Tier = (typeof TIERS)[number];
export type Sport = (typeof SPORTS)[number];
export type EnvFilter = (typeof ENVS)[number];
export type EmblemShape = (typeof EMBLEMS)[number];
export type BlockKind = (typeof BLOCK_KINDS)[number];
export type TotalMetric = (typeof TOTAL_METRICS)[number];
export type BestMetric = (typeof BEST_METRICS)[number];
export type Scale = (typeof SCALES)[number];
export type QuestMode = (typeof QUEST_MODES)[number];
export type MedalRule = (typeof MEDAL_RULES)[number];

/** A stage workout step (v1): seconds at a share of FTP (percent). */
export interface StageStep { durationS: number; pct: number }

export interface MedalThresholds {
  bronze?: number;
  silver?: number;
  gold?: number;
  signature?: number;
}

export type DateWindow =
  | { kind: "dates"; from: string; to: string; countEarlierInWindow?: boolean }
  | { kind: "rolling"; days: number; countEarlierInWindow?: boolean };

export interface RideLimits {
  minDurationS?: number;
  maxAvgHrBpm?: number;
  maxAvgHrPctLthr?: number;
  maxDriftTenths?: number;
  minWbalPct?: number;
}

export interface WorkoutStepV2 {
  d: number;
  from: number;
  to?: number;
  unit?: "pct" | "w" | "spk";
}

export interface QuestBranch {
  after: string;
  when: Tier[];
  unlocks: string;
}

export type BlockSpec =
  | {
      kind: "totals";
      metric: TotalMetric;
      medals: MedalThresholds;
      minSessionS?: number;
    }
  | {
      kind: "segment";
      polyline?: string;
      lengthM: number;
      startBearingDeg: number;
      finishBearingDeg: number;
      gateM: number;
      corridorM: number;
      minCoveragePct: number;
      elevation?: number[];          // optional: whole metres, evenly along the segment (2..120), for its profile
      medals: MedalThresholds;
    }
  | {
      kind: "best_effort";
      scale: Scale;
      metric: BestMetric;
      targetWindow: number;
      medals: MedalThresholds;
    }
  | {
      kind: "workout";
      scale: Scale;
      targetType: "power" | "pace";
      steps?: WorkoutStepV2[];
      workoutSha256: string;
      medals: MedalThresholds;
      minCompletedPct?: number;
    }
  | {
      kind: "quest";
      mode: QuestMode;
      sameRide?: boolean;
      minParts?: number;
      parts: string[];
      medalRule: MedalRule;
      fixedTier?: Tier;
      branches?: QuestBranch[];
    };

export interface ChallengeSpecV2 {
  v: 2;
  gv: 2;
  env?: EnvFilter;
  window?: DateWindow;
  limits?: RideLimits;
  block: BlockSpec;
}

export interface ChallengeBlobRef {
  sha256: string;
  kind: "segment" | "workout";
}

export interface ChallengeV2Input {
  id: string;
  title: string;
  description?: string;
  sport: Sport;
  emblem?: { shape: EmblemShape; color: string };
  blob?: ChallengeBlobRef;
  spec: ChallengeSpecV2;
}

export interface ChallengeRules {
  id: string;                      // 16 hex, the definition's own id (`d` = prefix + id)
  title: string;
  description?: string;
  tier: Tier;
  sport: Sport;
  minDurationS?: number;           // per session, active seconds
  minDistanceM?: number;           // per session, metres
  minClimbM?: number;              // per session, metres climbed
  minSessions?: number;            // with windowDays: a block of sessions
  windowDays?: number;
  minCompliancePct?: number;       // 1..100
  maxDriftTenths?: number;         // cardiac drift limit in tenths of a percent (45 = 4.5 %)
  unlocks?: string;                // 16 hex: the next stage's id
  emblem?: { shape: EmblemShape; color: string };
  steps?: StageStep[];             // the stage's workout, %FTP
}

export interface Challenge {
  issuer: string;
  d: string;
  coordinate: string;
  rules: ChallengeRules;
  event: Event;
  version?: 2;
  graderVersion?: 2;
  spec?: ChallengeSpecV2;
  blob?: ChallengeBlobRef;
}

export interface Proof {
  v: number;
  gv?: number;
  medal?: Tier;
  fit_sha256_prefix: string;       // 12 hex (48 bits) of the graded file, or of the block's files
  completed_at: string;            // ISO 8601, seconds, UTC
  duration_s: number;
  compliance_pct: number | null;
  cardiac_drift_pct: number | null;
  min_w_bal_pct: number | null;
  distance_m?: number | null;      // only when the challenge sets a distance goal
  climb_m?: number | null;         // only when the challenge sets a climb goal
  sessions?: number;               // only for a block
  segment_time_s?: number;         // v2 segment: elapsed seconds (tenths)
  start_offset_s?: number;         // v2 segment: start crossing offset (tenths)
  finish_offset_s?: number;        // v2 segment: finish crossing offset (tenths)
  coverage_pct?: number;           // v2 segment: 0..100 integer
  best_value?: number;             // v2 best_effort: measured value (up to hundredths)
  total_value?: number;            // v2 totals: cumulative value (tenths or integer)
  completed_pct?: number;          // v2 workout: 0..100 integer
  avg_hr_bpm?: number;             // v2 limits: integer bpm when HR limit set
  session_hashes?: string[];       // v2 totals/blocks: up to 60 12-hex file prefixes
}

export interface Witness { pubkey: string; sig: string }
export interface Award { id: string; athlete: string; coordinate: string; issuer: string; d: string; proof: Proof; proofJson: string; witnesses: Witness[]; createdAt: number; event: Event }

const HEX16 = /^[0-9a-f]{16}$/;
const HEX64 = /^[0-9a-f]{64}$/;
const HEX128 = /^[0-9a-f]{128}$/;
const HEX12 = /^[0-9a-f]{12}$/;
const COLOR = /^#[0-9a-f]{6}$/;
const UINT = /^(0|[1-9][0-9]*)$/;
const DRIFT = /^(0|[1-9][0-9]*)(\.[1-9])?$/;
const ISO = /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}Z$/;
const DAY_RE = /^\d{4}-\d{2}-\d{2}$/;
const COORD_RE = /^30009:([0-9a-f]{64}):(daft\.fit:challenge:[0-9a-f]{16})$/;

class ChallengeError extends Error {}
const bad = (m: string): never => { throw new ChallengeError(m); };
const bytes = (s: string) => utf8ToBytes(s).length;
const intIn = (x: unknown, lo: number, hi: number) => Number.isInteger(x) && (x as number) >= lo && (x as number) <= hi;
const numIn = (x: unknown, lo: number, hi: number, scale = 10) =>
  typeof x === "number" && Number.isFinite(x) && x >= lo && x <= hi && Math.round(x * scale) / scale === x;   // 4.35 * 100 is 434.99999999999994
const onlyKeys = (o: Record<string, unknown>, allowed: readonly string[], label: string) => {
  for (const k of Object.keys(o)) if (!allowed.includes(k)) bad(`Unknown ${label} field: ${k}`);
};

// verifyEvent remembers a result on the object it checked, so a copy that was
// changed afterwards would pass: always check a fresh plain copy
function verified(e: Event): Event | null {
  if (!e || typeof e !== "object") return null;
  const plain = { id: e.id, pubkey: e.pubkey, created_at: e.created_at, kind: e.kind, tags: e.tags, content: e.content, sig: e.sig } as Event;
  // the answer remembered by everything that was checked, not by the object:
  // a feed shows the same challenges again on every redraw
  let key: string;
  try { key = JSON.stringify([plain.id, plain.pubkey, plain.created_at, plain.kind, plain.tags, plain.content, plain.sig]); } catch { return null; }
  let ok = checkedEvents.get(key);
  if (ok === undefined) {
    ok = verifyEvent(plain);
    if (checkedEvents.size >= CHECKED_MAX) checkedEvents.delete(checkedEvents.keys().next().value as string);
    checkedEvents.set(key, ok);
  }
  return ok ? plain : null;
}
const CHECKED_MAX = 2000;
const checkedEvents = new Map<string, boolean>();

/** Throws when v1 rules are out of range; the builder, the parser and the QR form share it. */
export function checkRules(r: ChallengeRules): ChallengeRules {
  if (!HEX16.test(r.id)) bad("Bad challenge id");
  if (typeof r.title !== "string" || !r.title.trim() || r.title !== r.title.trim() || bytes(r.title) > TITLE_MAX_BYTES || [...r.title].length > TITLE_MAX_CHARS) bad("Bad title");
  if (r.description !== undefined && (typeof r.description !== "string" || !r.description || bytes(r.description) > DESCRIPTION_MAX_BYTES)) bad("Bad description");
  if (!TIERS.includes(r.tier)) bad("Bad tier");
  if (!SPORTS.includes(r.sport)) bad("Bad sport");
  if (r.minDurationS !== undefined && !intIn(r.minDurationS, 60, 86_400)) bad("Bad minimum duration");
  if (r.minDistanceM !== undefined && !intIn(r.minDistanceM, 1000, 1_000_000)) bad("Bad minimum distance");
  if (r.minClimbM !== undefined && !intIn(r.minClimbM, 50, 20_000)) bad("Bad minimum climb");
  if ((r.minSessions === undefined) !== (r.windowDays === undefined)) bad("Sessions need a window");
  if (r.minSessions !== undefined && !intIn(r.minSessions, 2, 60)) bad("Bad session count");
  if (r.windowDays !== undefined && !intIn(r.windowDays, 1, 365)) bad("Bad window");
  if (r.minCompliancePct !== undefined && !intIn(r.minCompliancePct, 1, 100)) bad("Bad compliance");
  if (r.maxDriftTenths !== undefined && !intIn(r.maxDriftTenths, 0, 500)) bad("Bad drift");
  if (r.unlocks !== undefined && (!HEX16.test(r.unlocks) || r.unlocks === r.id)) bad("Bad next stage");
  if (r.emblem !== undefined && (!EMBLEMS.includes(r.emblem.shape) || !COLOR.test(r.emblem.color))) bad("Bad emblem");
  if (r.steps !== undefined && (!Array.isArray(r.steps) || r.steps.length === 0 || r.steps.length > MAX_STEPS
    || r.steps.some((s) => !intIn(s.durationS, 10, 7200) || !intIn(s.pct, 30, 200)))) bad("Bad stage workout");
  if (r.minDurationS === undefined && r.minDistanceM === undefined && r.minClimbM === undefined && r.minSessions === undefined
    && r.minCompliancePct === undefined && r.maxDriftTenths === undefined) bad("A challenge needs at least one goal");
  return r;
}

const driftText = (tenths: number) => (tenths % 10 === 0 ? String(tenths / 10) : (tenths / 10).toFixed(1));

/** The unsigned v1 definition, tags in one fixed order. */
export function buildChallengeTemplate(rules: ChallengeRules, createdAt: number): EventTemplate {
  const r = checkRules(rules);
  if (!intIn(createdAt, 0, 0xffffffff)) bad("Bad time");
  const tags: string[][] = [["d", CHALLENGE_D_PREFIX + r.id], ["name", r.title]];
  if (r.description !== undefined) tags.push(["description", r.description]);
  tags.push(["tier", r.tier], ["sport", r.sport]);
  if (r.minDurationS !== undefined) tags.push(["min_duration_s", String(r.minDurationS)]);
  if (r.minDistanceM !== undefined) tags.push(["min_distance_m", String(r.minDistanceM)]);
  if (r.minClimbM !== undefined) tags.push(["min_climb_m", String(r.minClimbM)]);
  if (r.minSessions !== undefined) tags.push(["min_sessions", String(r.minSessions)], ["window_days", String(r.windowDays)]);
  if (r.minCompliancePct !== undefined) tags.push(["min_compliance_pct", String(r.minCompliancePct)]);
  if (r.maxDriftTenths !== undefined) tags.push(["max_drift_pct", driftText(r.maxDriftTenths)]);
  if (r.unlocks !== undefined) tags.push(["unlocks", r.unlocks]);
  if (r.emblem !== undefined) tags.push(["emblem", r.emblem.shape, r.emblem.color]);
  for (const s of r.steps ?? []) tags.push(["step", String(s.durationS), String(s.pct)]);
  return { kind: CHALLENGE_KIND, created_at: createdAt, tags, content: "" };
}

// ---------- v2 rich definitions & polylines ----------

/** Encodes [{lat, lon}] with the standard 1e-5 degree delta polyline format. */
export function encodePolyline(points: ReadonlyArray<{ lat: number; lon: number }>): string {
  if (!Array.isArray(points) || points.length < 2) bad("Segment needs at least 2 points");
  let prevLat = 0, prevLon = 0, out = "";
  const put = (delta: number) => {
    let v = delta < 0 ? ~(delta << 1) : (delta << 1);
    while (v >= 0x20) {
      out += String.fromCharCode((0x20 | (v & 0x1f)) + 63);
      v >>>= 5;
    }
    out += String.fromCharCode(v + 63);
  };
  for (const p of points) {
    if (!Number.isFinite(p?.lat) || !Number.isFinite(p?.lon) || Math.abs(p.lat) > 90 || Math.abs(p.lon) > 180 || (p.lat === 0 && p.lon === 0)) bad("Bad coordinate");
    const lat = Math.round(p.lat * 1e5), lon = Math.round(p.lon * 1e5);
    put(lat - prevLat);
    put(lon - prevLon);
    prevLat = lat;
    prevLon = lon;
  }
  return out;
}

/** Decodes a 1e-5 degree polyline string back into [{lat, lon}]. */
export function decodePolyline(encoded: string): Array<{ lat: number; lon: number }> {
  if (typeof encoded !== "string" || encoded.length < 2) bad("Bad polyline");
  const out: Array<{ lat: number; lon: number }> = [];
  let i = 0, lat = 0, lon = 0;
  const next = () => {
    let result = 0, shift = 0, b = 0;
    do {
      if (i >= encoded.length) bad("Truncated polyline");
      b = encoded.charCodeAt(i++) - 63;
      if (b < 0 || b > 63) bad("Bad polyline character");
      result |= (b & 0x1f) << shift;
      shift += 5;
      if (shift > 35) bad("Polyline overflow");
    } while (b >= 0x20);
    return (result & 1) ? ~(result >>> 1) : (result >>> 1);
  };
  while (i < encoded.length) {
    lat += next();
    lon += next();
    const pLat = lat / 1e5, pLon = lon / 1e5;
    if (Math.abs(pLat) > 90 || Math.abs(pLon) > 180 || (pLat === 0 && pLon === 0)) bad("Out-of-range polyline point");
    out.push({ lat: pLat, lon: pLon });
  }
  if (out.length < 2) bad("Segment needs at least 2 points");
  return out;
}

/** Initial compass bearing (0..359 deg clockwise from North) from a -> b. */
export function bearingDeg(a: { lat: number; lon: number }, b: { lat: number; lon: number }): number {
  const rad = Math.PI / 180;
  const dLon = (b.lon - a.lon) * rad;
  const y = Math.sin(dLon) * Math.cos(b.lat * rad);
  const x = Math.cos(a.lat * rad) * Math.sin(b.lat * rad) - Math.sin(a.lat * rad) * Math.cos(b.lat * rad) * Math.cos(dLon);
  return Math.round(((Math.atan2(y, x) * 180) / Math.PI + 360) % 360) % 360;
}

/** Canonical SHA-256 over a workout's steps so grading binds to the exact workout. */
export function workoutStepsSha256(steps: ReadonlyArray<WorkoutStepV2>): string {
  const clean = steps.map((s) => {
    const o: Record<string, unknown> = { d: s.d, from: s.from };
    if (s.to !== undefined && s.to !== s.from) o.to = s.to;
    if (s.unit !== undefined && s.unit !== "pct") o.unit = s.unit;
    return o;
  });
  return bytesToHex(sha256(utf8ToBytes(JSON.stringify(clean))));
}

function canonicalMedals(m: MedalThresholds, { lowerIsBetter = false, scale = 1 }: { lowerIsBetter?: boolean; scale?: number } = {}): MedalThresholds {
  if (!m || typeof m !== "object" || Array.isArray(m)) bad("Bad medals");
  const keys = ["bronze", "silver", "gold", "signature"] as const;
  onlyKeys(m as Record<string, unknown>, keys, "medals");
  const out: MedalThresholds = {};
  for (const k of keys) {
    if (m[k] !== undefined) {
      if (!numIn(m[k], scale === 1 ? 1 : 1 / scale, 100_000_000, scale)) bad(`Bad ${k} threshold`);
      out[k] = m[k];
    }
  }
  const present = Object.keys(out) as Tier[];
  if (present.length === 0) bad("At least one medal threshold is required");
  if (out.signature !== undefined && present.length > 1) bad("Signature medal stands alone");
  const ordered = (["bronze", "silver", "gold"] as const).map((k) => out[k]).filter((v): v is number => v !== undefined);
  for (let i = 1; i < ordered.length; i++) {
    const curr = ordered[i];
    const prev = ordered[i - 1];
    if (curr === undefined || prev === undefined || (lowerIsBetter ? !(curr < prev) : !(curr > prev))) bad("Medal thresholds out of order");
  }
  return out;
}

function canonicalWindow(w: DateWindow): DateWindow {
  if (!w || typeof w !== "object" || Array.isArray(w)) bad("Bad window");
  if (w.kind === "dates") {
    onlyKeys(w as Record<string, unknown>, ["kind", "from", "to", "countEarlierInWindow"], "window");
    if (!DAY_RE.test(w.from) || !DAY_RE.test(w.to) || Number.isNaN(Date.parse(w.from)) || Number.isNaN(Date.parse(w.to)) || w.to < w.from) bad("Bad date range");
    return { kind: "dates", from: w.from, to: w.to, ...(w.countEarlierInWindow === true ? { countEarlierInWindow: true } : {}) };
  }
  if (w.kind === "rolling") {
    onlyKeys(w as Record<string, unknown>, ["kind", "days", "countEarlierInWindow"], "window");
    if (!intIn(w.days, 1, 365)) bad("Bad rolling window");
    return { kind: "rolling", days: w.days, ...(w.countEarlierInWindow === true ? { countEarlierInWindow: true } : {}) };
  }
  return bad("Bad window kind");
}

function canonicalLimits(l: RideLimits): RideLimits {
  if (!l || typeof l !== "object" || Array.isArray(l)) bad("Bad limits");
  onlyKeys(l as Record<string, unknown>, ["minDurationS", "maxAvgHrBpm", "maxAvgHrPctLthr", "maxDriftTenths", "minWbalPct"], "limits");
  const out: RideLimits = {};
  if (l.minDurationS !== undefined) { if (!intIn(l.minDurationS, 60, 86_400)) bad("Bad minDurationS"); out.minDurationS = l.minDurationS; }
  if (l.maxAvgHrBpm !== undefined) { if (!intIn(l.maxAvgHrBpm, 60, 230)) bad("Bad maxAvgHrBpm"); out.maxAvgHrBpm = l.maxAvgHrBpm; }
  if (l.maxAvgHrPctLthr !== undefined) { if (!intIn(l.maxAvgHrPctLthr, 50, 120)) bad("Bad maxAvgHrPctLthr"); out.maxAvgHrPctLthr = l.maxAvgHrPctLthr; }
  if (l.maxDriftTenths !== undefined) { if (!intIn(l.maxDriftTenths, 0, 500)) bad("Bad maxDriftTenths"); out.maxDriftTenths = l.maxDriftTenths; }
  if (l.minWbalPct !== undefined) { if (!intIn(l.minWbalPct, 0, 100)) bad("Bad minWbalPct"); out.minWbalPct = l.minWbalPct; }
  if (Object.keys(out).length === 0) bad("Empty limits");
  return out;
}

function canonicalBlock(b: BlockSpec, blob?: ChallengeBlobRef): BlockSpec {
  if (!b || typeof b !== "object" || Array.isArray(b)) bad("Bad block");
  switch (b.kind) {
    case "totals": {
      onlyKeys(b as unknown as Record<string, unknown>, ["kind", "metric", "medals", "minSessionS"], "totals");
      if (!TOTAL_METRICS.includes(b.metric)) bad("Bad totals metric");
      const out: Extract<BlockSpec, { kind: "totals" }> = {
        kind: "totals",
        metric: b.metric,
        medals: canonicalMedals(b.medals, { lowerIsBetter: false, scale: 1 }),
      };
      if (b.minSessionS !== undefined) {
        if (!intIn(b.minSessionS, 60, 86_400)) bad("Bad minSessionS");
        out.minSessionS = b.minSessionS;
      }
      return out;
    }
    case "segment": {
      onlyKeys(b as unknown as Record<string, unknown>, ["kind", "polyline", "lengthM", "startBearingDeg", "finishBearingDeg", "gateM", "corridorM", "minCoveragePct", "elevation", "medals"], "segment");
      if (b.polyline !== undefined) {
        if (bytes(b.polyline) > INLINE_ASSET_MAX_BYTES) bad("Inline polyline exceeds 4 KB budget: use blob reference");
        decodePolyline(b.polyline);
      } else if (blob?.kind !== "segment") {
        bad("Segment needs inline polyline or segment blob");
      }
      if (!intIn(b.lengthM, 50, 200_000)) bad("Bad segment length");
      if (!intIn(b.startBearingDeg, 0, 359) || !intIn(b.finishBearingDeg, 0, 359)) bad("Bad segment bearing");
      if (!intIn(b.gateM, 10, 50) || !intIn(b.corridorM, 10, 80) || !intIn(b.minCoveragePct, 80, 100)) bad("Bad segment tolerances");
      if (b.elevation !== undefined && (!Array.isArray(b.elevation) || b.elevation.length < 2 || b.elevation.length > 120
        || !b.elevation.every((m) => intIn(m, -500, 9000)))) bad("Bad segment elevation");
      return {
        kind: "segment",
        ...(b.polyline !== undefined ? { polyline: b.polyline } : {}),
        lengthM: b.lengthM,
        startBearingDeg: b.startBearingDeg,
        finishBearingDeg: b.finishBearingDeg,
        gateM: b.gateM,
        corridorM: b.corridorM,
        minCoveragePct: b.minCoveragePct,
        ...(b.elevation !== undefined ? { elevation: [...b.elevation] } : {}),
        medals: canonicalMedals(b.medals, { lowerIsBetter: true, scale: 10 }),
      };
    }
    case "best_effort": {
      onlyKeys(b as unknown as Record<string, unknown>, ["kind", "scale", "metric", "targetWindow", "medals"], "best_effort");
      if (!SCALES.includes(b.scale) || !BEST_METRICS.includes(b.metric)) bad("Bad best_effort scale or metric");
      const personalMetric = b.metric === "power_pct_ftp" || b.metric === "run_gap_pct_cs";
      if ((b.scale === "personal") !== personalMetric) bad("Scale does not match best_effort metric");
      if (!intIn(b.targetWindow, b.metric === "run_distance_s" ? 100 : 5, b.metric === "run_distance_s" ? 100_000 : 86_400)) bad("Bad targetWindow");
      const lowerIsBetter = b.metric === "run_distance_s";
      const decScale = b.metric === "power_wkg" ? 100 : 10;
      return {
        kind: "best_effort",
        scale: b.scale,
        metric: b.metric,
        targetWindow: b.targetWindow,
        medals: canonicalMedals(b.medals, { lowerIsBetter, scale: decScale }),
      };
    }
    case "workout": {
      onlyKeys(b as unknown as Record<string, unknown>, ["kind", "scale", "targetType", "steps", "workoutSha256", "medals", "minCompletedPct"], "workout");
      if (!SCALES.includes(b.scale) || (b.targetType !== "power" && b.targetType !== "pace")) bad("Bad workout scale or targetType");
      if (!HEX64.test(b.workoutSha256)) bad("Bad workoutSha256");
      let steps: WorkoutStepV2[] | undefined;
      if (b.steps !== undefined) {
        if (!Array.isArray(b.steps) || b.steps.length === 0 || b.steps.length > MAX_V2_STEPS) bad("Bad workout steps");
        steps = b.steps.map((s) => {
          if (!s || typeof s !== "object") bad("Bad workout step");
          onlyKeys(s as unknown as Record<string, unknown>, ["d", "from", "to", "unit"], "step");
          const unit = s.unit ?? "pct";
          if (unit !== "pct" && unit !== "w" && unit !== "spk") bad("Bad step unit");
          if ((b.scale === "personal") !== (unit === "pct")) bad("Step unit does not match workout scale");
          if (unit === "w" && b.targetType !== "power") bad("Watt step requires power workout");
          if (unit === "spk" && b.targetType !== "pace") bad("Pace step requires pace workout");
          const hi = unit === "pct" ? 250 : unit === "w" ? 2500 : 1200;
          const lo = unit === "pct" ? 20 : unit === "w" ? 20 : 90;
          if (!intIn(s.d, 5, 14_400) || !numIn(s.from, lo, hi, 10)) bad("Step out of range");
          if (s.to !== undefined && !numIn(s.to, lo, hi, 10)) bad("Ramp target out of range");
          return {
            d: s.d,
            from: s.from,
            ...(s.to !== undefined && s.to !== s.from ? { to: s.to } : {}),
            ...(unit !== "pct" ? { unit } : {}),
          };
        });
        if (bytes(JSON.stringify(steps)) > INLINE_ASSET_MAX_BYTES) bad("Inline workout steps exceed 4 KB budget: use blob reference");
        if (workoutStepsSha256(steps) !== b.workoutSha256) bad("workoutSha256 does not match steps");
      } else if (blob?.kind !== "workout") {
        bad("Workout needs inline steps or workout blob");
      }
      if (b.minCompletedPct !== undefined && !intIn(b.minCompletedPct, 50, 100)) bad("Bad minCompletedPct");
      const medals = canonicalMedals(b.medals, { lowerIsBetter: false, scale: 1 });
      for (const v of Object.values(medals)) if (v !== undefined && !intIn(v, 1, 100)) bad("Workout compliance medal must be 1..100");
      return {
        kind: "workout",
        scale: b.scale,
        targetType: b.targetType,
        ...(steps ? { steps } : {}),
        workoutSha256: b.workoutSha256,
        medals,
        ...(b.minCompletedPct !== undefined ? { minCompletedPct: b.minCompletedPct } : {}),
      };
    }
    case "quest": {
      onlyKeys(b as unknown as Record<string, unknown>, ["kind", "mode", "sameRide", "minParts", "parts", "medalRule", "fixedTier", "branches"], "quest");
      if (!QUEST_MODES.includes(b.mode) || !MEDAL_RULES.includes(b.medalRule)) bad("Bad quest mode or medalRule");
      if (!Array.isArray(b.parts) || b.parts.length < 2 || b.parts.length > 12 || new Set(b.parts).size !== b.parts.length || b.parts.some((c) => !COORD_RE.test(c))) {
        bad("Bad quest parts");
      }
      if (b.sameRide !== undefined && (b.sameRide !== true || b.mode !== "all")) bad("sameRide is only valid on mode=all quests");
      if (b.mode === "any") {
        if (!intIn(b.minParts, 1, b.parts.length)) bad("Quest mode=any needs minParts");
      } else if (b.minParts !== undefined) {
        bad("minParts only allowed on mode=any");
      }
      if (b.medalRule === "fixed") {
        if (!b.fixedTier || !TIERS.includes(b.fixedTier)) bad("fixed medalRule requires fixedTier");
      } else if (b.fixedTier !== undefined) {
        bad("fixedTier only allowed when medalRule=fixed");
      }
      let branches: QuestBranch[] | undefined;
      if (b.branches !== undefined) {
        if (!Array.isArray(b.branches) || b.branches.length === 0 || b.branches.length > 24) bad("Bad quest branches");
        branches = b.branches.map((br) => {
          if (!br || typeof br !== "object") bad("Bad branch");
          onlyKeys(br as unknown as Record<string, unknown>, ["after", "when", "unlocks"], "branch");
          if (!b.parts.includes(br.after) || !COORD_RE.test(br.unlocks)) bad("Bad branch target");
          if (!Array.isArray(br.when) || br.when.length === 0 || br.when.some((w) => !TIERS.includes(w))) bad("Bad branch condition");
          return { after: br.after, when: [...new Set(br.when)], unlocks: br.unlocks };
        });
      }
      return {
        kind: "quest",
        mode: b.mode,
        ...(b.sameRide ? { sameRide: true } : {}),
        ...(b.minParts !== undefined ? { minParts: b.minParts } : {}),
        parts: [...b.parts],
        medalRule: b.medalRule,
        ...(b.fixedTier !== undefined ? { fixedTier: b.fixedTier } : {}),
        ...(branches ? { branches } : {}),
      };
    }
    default:
      return bad("Bad block kind");
  }
}

/** Validates and normalizes a v2 challenge spec into canonical field order. */
export function checkSpecV2(spec: ChallengeSpecV2, blob?: ChallengeBlobRef): ChallengeSpecV2 {
  if (!spec || typeof spec !== "object" || Array.isArray(spec)) bad("Bad v2 spec");
  onlyKeys(spec as unknown as Record<string, unknown>, ["v", "gv", "env", "window", "limits", "block"], "spec");
  if (spec.v !== CHALLENGE_V2 || spec.gv !== GRADER_V2) bad("Bad spec version");
  if (spec.env !== undefined && !ENVS.includes(spec.env)) bad("Bad env");
  if (spec.limits !== undefined && spec.block?.kind === "quest") bad("Quests cannot carry per-ride limits");
  const out: ChallengeSpecV2 = {
    v: 2,
    gv: 2,
    ...(spec.env !== undefined && spec.env !== "any" ? { env: spec.env } : {}),
    ...(spec.window !== undefined ? { window: canonicalWindow(spec.window) } : {}),
    ...(spec.limits !== undefined ? { limits: canonicalLimits(spec.limits) } : {}),
    block: canonicalBlock(spec.block, blob),
  };
  return out;
}

export function canonicalSpecV2(spec: ChallengeSpecV2, blob?: ChallengeBlobRef): string {
  const s = JSON.stringify(checkSpecV2(spec, blob));
  if (bytes(s) >= CONTENT_MAX_BYTES) bad("Challenge definition exceeds 8 KB content limit");
  return s;
}

/** Representative rim tier for a v2 spec (highest achievable medal, or fixed quest tier). */
export function primaryTierOf(spec: ChallengeSpecV2): Tier {
  if (spec.block.kind === "quest") return spec.block.medalRule === "fixed" && spec.block.fixedTier ? spec.block.fixedTier : "gold";
  const m = spec.block.medals;
  if (m.signature !== undefined) return "signature";
  if (m.gold !== undefined) return "gold";
  if (m.silver !== undefined) return "silver";
  return "bronze";
}

/** Builds an unsigned v2 challenge event (kind 30009) with canonical JSON content and deterministic summary tags. */
export function buildChallengeV2Template(input: ChallengeV2Input, createdAt: number): EventTemplate {
  if (!HEX16.test(input.id)) bad("Bad challenge id");
  if (typeof input.title !== "string" || !input.title.trim() || input.title !== input.title.trim()
    || bytes(input.title) > TITLE_MAX_BYTES || [...input.title].length > TITLE_MAX_CHARS) bad("Bad title");
  if (input.description !== undefined && (typeof input.description !== "string" || !input.description || bytes(input.description) > DESCRIPTION_V2_MAX_BYTES)) {
    bad("Bad description");
  }
  if (!SPORTS.includes(input.sport)) bad("Bad sport");
  if (input.emblem !== undefined && (!EMBLEMS.includes(input.emblem.shape) || !COLOR.test(input.emblem.color))) bad("Bad emblem");
  if (input.blob !== undefined && (!HEX64.test(input.blob.sha256) || (input.blob.kind !== "segment" && input.blob.kind !== "workout"))) bad("Bad blob reference");
  if (!intIn(createdAt, 0, 0xffffffff)) bad("Bad time");
  const normalized = checkSpecV2(input.spec, input.blob);
  const content = canonicalSpecV2(normalized, input.blob);
  const tags: string[][] = [
    ["d", CHALLENGE_D_PREFIX + input.id],
    ["v", "2"],
    ["grader_v", "2"],
    ["name", input.title],
  ];
  if (input.description !== undefined) tags.push(["description", input.description]);
  tags.push(["block", normalized.block.kind], ["sport", input.sport]);
  if (normalized.env) tags.push(["env", normalized.env]);
  if (input.emblem) tags.push(["emblem", input.emblem.shape, input.emblem.color]);
  if (input.blob) tags.push(["blob", input.blob.sha256, input.blob.kind]);
  return { kind: CHALLENGE_KIND, created_at: createdAt, tags, content };
}

function parseChallengeV2(checked: Event): Challenge | null {
  if (!checked.content || bytes(checked.content) >= CONTENT_MAX_BYTES) return null;
  const one = (name: string) => { const t = checked.tags.filter((x) => x[0] === name); return t.length > 1 ? bad("Repeated tag") : t[0]; };
  const d = one("d")?.[1] ?? "";
  if (!d.startsWith(CHALLENGE_D_PREFIX)) return null;
  if (one("v")?.[1] !== "2" || one("grader_v")?.[1] !== "2") return null;
  const blobTag = one("blob");
  const blobSha = blobTag?.[1];
  const blobKind = blobTag?.[2];
  const blob = blobTag
    ? (blobTag.length === 3 && blobSha !== undefined && HEX64.test(blobSha) && (blobKind === "segment" || blobKind === "workout")
      ? { sha256: blobSha, kind: blobKind as "segment" | "workout" } : bad("Bad blob tag"))
    : undefined;
  let parsedSpec: ChallengeSpecV2;
  try { parsedSpec = JSON.parse(checked.content); } catch { return null; }
  const normalized = checkSpecV2(parsedSpec, blob);
  if (canonicalSpecV2(normalized, blob) !== checked.content) return null;
  const id = d.slice(CHALLENGE_D_PREFIX.length);
  if (normalized.block.kind === "quest" && normalized.block.parts.includes(`${CHALLENGE_KIND}:${checked.pubkey}:${d}`)) return null;
  const title = one("name")?.[1] ?? "";
  const description = one("description")?.[1];
  const sport = one("sport")?.[1] as Sport;
  const emblemTag = one("emblem");
  const emblem = emblemTag ? { shape: emblemTag[1] as EmblemShape, color: emblemTag[2] ?? "" } : undefined;
  const input: ChallengeV2Input = {
    id,
    title,
    ...(description !== undefined ? { description } : {}),
    sport,
    ...(emblem ? { emblem } : {}),
    ...(blob ? { blob } : {}),
    spec: normalized,
  };
  const again = buildChallengeV2Template(input, checked.created_at);
  if (JSON.stringify(again.tags) !== JSON.stringify(checked.tags) || again.content !== checked.content) return null;
  const rules: ChallengeRules = {
    id,
    title,
    ...(description !== undefined ? { description } : {}),
    tier: primaryTierOf(normalized),
    sport,
    ...(emblem ? { emblem } : {}),
  };
  return {
    issuer: checked.pubkey,
    d,
    coordinate: `${CHALLENGE_KIND}:${checked.pubkey}:${d}`,
    rules,
    version: 2,
    graderVersion: 2,
    spec: normalized,
    ...(blob ? { blob } : {}),
    event: checked,
  };
}

/** Reads a signed v1 or v2 definition; null when it isn't one of ours or doesn't check out. */
export function parseChallenge(event: Event): Challenge | null {
  try {
    if (event?.kind !== CHALLENGE_KIND) return null;
    const checked = verified(event);
    if (!checked) return null;
    if (checked.tags.some((t) => t[0] === "v" && t[1] === "2")) return parseChallengeV2(checked);
    if (checked.content !== "") return null;
    event = checked;
    const one = (name: string) => { const t = event.tags.filter((x) => x[0] === name); return t.length > 1 ? bad("Repeated tag") : t[0]; };
    const num = (name: string) => { const t = one(name); if (!t) return undefined; const v = t[1]; return t.length === 2 && v !== undefined && UINT.test(v) ? Number(v) : bad(`Bad ${name}`); };
    const d = one("d")?.[1] ?? "";
    if (!d.startsWith(CHALLENGE_D_PREFIX)) return null;
    const drift = one("max_drift_pct");
    const driftVal = drift?.[1];
    if (drift && (drift.length !== 2 || driftVal === undefined || !DRIFT.test(driftVal))) bad("Bad drift");
    const emblem = one("emblem");
    const descTag = one("description");
    const unlocksTag = one("unlocks");
    const rules: ChallengeRules = {
      id: d.slice(CHALLENGE_D_PREFIX.length),
      title: one("name")?.[1] ?? "",
      ...(descTag ? { description: descTag[1] ?? "" } : {}),
      tier: one("tier")?.[1] as Tier,
      sport: one("sport")?.[1] as Sport,
      ...(num("min_duration_s") !== undefined ? { minDurationS: num("min_duration_s") } : {}),
      ...(num("min_distance_m") !== undefined ? { minDistanceM: num("min_distance_m") } : {}),
      ...(num("min_climb_m") !== undefined ? { minClimbM: num("min_climb_m") } : {}),
      ...(num("min_sessions") !== undefined ? { minSessions: num("min_sessions") } : {}),
      ...(num("window_days") !== undefined ? { windowDays: num("window_days") } : {}),
      ...(num("min_compliance_pct") !== undefined ? { minCompliancePct: num("min_compliance_pct") } : {}),
      ...(drift ? { maxDriftTenths: Math.round(Number(driftVal) * 10) } : {}),
      ...(unlocksTag ? { unlocks: unlocksTag[1] ?? "" } : {}),
      ...(emblem ? { emblem: { shape: emblem[1] as EmblemShape, color: emblem[2] ?? "" } } : {}),
    };
    const steps = event.tags.filter((t) => t[0] === "step");
    if (steps.length) {
      rules.steps = steps.map((t) => {
        const dur = t[1];
        const pct = t[2];
        return t.length === 3 && dur !== undefined && pct !== undefined && UINT.test(dur) && UINT.test(pct) ? { durationS: Number(dur), pct: Number(pct) } : bad("Bad step");
      });
    }
    // only the tags this app writes, in its order: the QR form depends on it
    const again = buildChallengeTemplate(rules, event.created_at);
    if (JSON.stringify(again.tags) !== JSON.stringify(event.tags)) return null;
    return { issuer: event.pubkey, d, coordinate: `${CHALLENGE_KIND}:${event.pubkey}:${d}`, rules, event };
  } catch (err) {
    if (err instanceof ChallengeError) return null;
    throw err;
  }
}

// ---------- proofs ----------

const PROOF_V1_KEYS = ["v", "fit_sha256_prefix", "completed_at", "duration_s", "compliance_pct", "cardiac_drift_pct", "min_w_bal_pct", "distance_m", "climb_m", "sessions"] as const;
const PROOF_KEYS = [
  "v", "gv", "medal", "fit_sha256_prefix", "completed_at", "duration_s",
  "compliance_pct", "cardiac_drift_pct", "min_w_bal_pct", "distance_m", "climb_m", "sessions",
  "segment_time_s", "start_offset_s", "finish_offset_s", "coverage_pct",
  "best_value", "total_value", "completed_pct", "avg_hr_bpm", "session_hashes",
] as const;

/** Checks a proof's fields; throws when one is off. */
export function checkProof(p: Proof): Proof {
  if (p?.v !== PROOF_VERSION && p?.v !== PROOF_V2) bad("Bad proof version");
  if (!HEX12.test(p.fit_sha256_prefix)) bad("Bad file fingerprint");
  if (!ISO.test(p.completed_at) || Number.isNaN(Date.parse(p.completed_at))) bad("Bad time");
  if (!intIn(p.duration_s, 0, 60 * 86_400)) bad("Bad duration");
  if (p.compliance_pct !== null && !intIn(p.compliance_pct, 0, 100)) bad("Bad compliance");
  if (p.cardiac_drift_pct !== null && !(typeof p.cardiac_drift_pct === "number" && Number.isFinite(p.cardiac_drift_pct)
    && Math.abs(p.cardiac_drift_pct) <= 100 && Math.round(p.cardiac_drift_pct * 10) === p.cardiac_drift_pct * 10)) bad("Bad drift");
  if (p.min_w_bal_pct !== null && !intIn(p.min_w_bal_pct, 0, 100)) bad("Bad W'bal");
  if (p.sessions !== undefined && !intIn(p.sessions, p.v === PROOF_V2 ? 1 : 2, 365)) bad("Bad sessions");
  if (p.distance_m !== undefined && p.distance_m !== null && !intIn(p.distance_m, 0, 60_000_000)) bad("Bad distance");
  if (p.climb_m !== undefined && p.climb_m !== null && !intIn(p.climb_m, 0, 1_000_000)) bad("Bad climb");
  if (p.v === PROOF_VERSION) {
    if (p.sessions !== undefined && !intIn(p.sessions, 2, 60)) bad("Bad sessions");
    const extraV1 = Object.keys(p).filter((k) => !(PROOF_V1_KEYS as readonly string[]).includes(k));
    if (extraV1.length) bad("Unknown proof field");
    return p;
  }
  if (p.gv !== GRADER_V2) bad("Bad grader version");
  if (!p.medal || !TIERS.includes(p.medal)) bad("Bad proof medal");
  if (p.segment_time_s !== undefined && !numIn(p.segment_time_s, 1, 86_400, 10)) bad("Bad segment_time_s");
  if (p.start_offset_s !== undefined && !numIn(p.start_offset_s, 0, 60 * 86_400, 10)) bad("Bad start_offset_s");
  if (p.finish_offset_s !== undefined && (!numIn(p.finish_offset_s, 0, 60 * 86_400, 10) || (p.start_offset_s !== undefined && p.finish_offset_s <= p.start_offset_s))) {
    bad("Bad finish_offset_s");
  }
  if (p.coverage_pct !== undefined && !intIn(p.coverage_pct, 0, 100)) bad("Bad coverage_pct");
  if (p.best_value !== undefined && !numIn(p.best_value, 0, 100_000_000, 100)) bad("Bad best_value");
  if (p.total_value !== undefined && !numIn(p.total_value, 0, 100_000_000, 10)) bad("Bad total_value");
  if (p.completed_pct !== undefined && !intIn(p.completed_pct, 0, 100)) bad("Bad completed_pct");
  if (p.avg_hr_bpm !== undefined && !intIn(p.avg_hr_bpm, 30, 250)) bad("Bad avg_hr_bpm");
  if (p.session_hashes !== undefined && (!Array.isArray(p.session_hashes) || p.session_hashes.length === 0 || p.session_hashes.length > 60
    || p.session_hashes.some((h) => !HEX12.test(h)))) bad("Bad session_hashes");
  const extra = Object.keys(p).filter((k) => !(PROOF_KEYS as readonly string[]).includes(k));
  if (extra.length) bad("Unknown proof field");
  return p;
}

/** The proof as one exact string: fixed key order, no spaces. */
export function canonicalProof(p: Proof): string {
  checkProof(p);
  const o: Record<string, unknown> = {};
  for (const k of PROOF_KEYS) if (p[k] !== undefined) o[k] = p[k];
  return JSON.stringify(o);
}

export function parseProof(json: string): Proof | null {
  try {
    const p = JSON.parse(json);
    return canonicalProof(p) === json ? p : null;
  } catch {
    return null;
  }
}

// ---------- witnesses ----------

/** What a witness signs: the athlete, the definition and the proof. */
export function witnessDigest(athlete: string, coordinate: string, proofJson: string): Uint8Array {
  return sha256(utf8ToBytes(`daft.fit:witness:v1\n${athlete}\n${coordinate}\n${proofJson}`));
}

export function signWitness(secretKey: Uint8Array, athlete: string, coordinate: string, proofJson: string): string {
  return bytesToHex(schnorr.sign(witnessDigest(athlete, coordinate, proofJson), secretKey));
}

export function verifyWitness(w: Witness, athlete: string, coordinate: string, proofJson: string): boolean {
  if (!HEX64.test(w.pubkey) || !HEX128.test(w.sig) || w.pubkey === athlete) return false;
  try {
    return schnorr.verify(hexToBytes(w.sig), witnessDigest(athlete, coordinate, proofJson), hexToBytes(w.pubkey));
  } catch {
    return false;
  }
}

// ---------- awards ----------

/** The athlete's award: cites the definition, carries the proof and any witnesses. */
export function buildAwardTemplate({ athlete, coordinate, proof, witnesses = [], createdAt }:
  { athlete: string; coordinate: string; proof: Proof; witnesses?: Witness[]; createdAt: number }): EventTemplate {
  if (!HEX64.test(athlete) || !readCoordinate(coordinate)) bad("Bad award");
  const proofJson = canonicalProof(proof);
  const seen = new Set<string>();
  const tags: string[][] = [["a", coordinate], ["p", athlete], ["proof", proofJson]];
  for (const w of witnesses) {
    if (seen.has(w.pubkey) || !verifyWitness(w, athlete, coordinate, proofJson)) bad("Bad witness");
    seen.add(w.pubkey);
    tags.push(["witness", w.pubkey, w.sig]);
  }
  return { kind: AWARD_KIND, created_at: createdAt, tags, content: "" };
}

export function readCoordinate(coordinate: string): { issuer: string; d: string } | null {
  const m = COORD_RE.exec(coordinate ?? "");
  return m && m[1] !== undefined && m[2] !== undefined ? { issuer: m[1], d: m[2] } : null;
}

/**
 * Reads an award: signed by its athlete, citing one of our definitions, with
 * a valid proof. Witness tags that don't check out are dropped, not fatal.
 */
export function parseAward(event: Event): Award | null {
  if (event?.kind !== AWARD_KIND) return null;
  const checked = verified(event);
  if (!checked) return null;
  event = checked;
  const a = event.tags.filter((t) => t[0] === "a");
  const p = event.tags.filter((t) => t[0] === "p");
  const proofTag = event.tags.filter((t) => t[0] === "proof");
  const coordVal = a[0]?.[1];
  const pVal = p[0]?.[1];
  const proofVal = proofTag[0]?.[1];
  if (a.length !== 1 || p.length !== 1 || proofTag.length !== 1 || pVal !== event.pubkey || coordVal === undefined || proofVal === undefined) return null;
  const at = readCoordinate(coordVal);
  const proof = parseProof(proofVal);
  if (!at || !proof) return null;
  const seen = new Set<string>();
  const witnesses: Witness[] = event.tags
    .filter((t): t is [string, string, string] => t[0] === "witness" && t.length === 3 && typeof t[1] === "string" && typeof t[2] === "string")
    .map((t) => ({ pubkey: t[1], sig: t[2] }))
    .filter((w) => !seen.has(w.pubkey) && verifyWitness(w, event.pubkey, coordVal, proofVal) && seen.add(w.pubkey));
  return { id: event.id, athlete: event.pubkey, coordinate: coordVal, ...at, proof, proofJson: proofVal, witnesses, createdAt: event.created_at, event };
}

/** The Trophy Case: the awards a rider shows on their profile (NIP-58). */
export function buildTrophyCaseTemplate(awards: Award[], createdAt: number): EventTemplate {
  return { kind: PROFILE_BADGES_KIND, created_at: createdAt, tags: [["d", "profile_badges"], ...awards.flatMap((w) => [["a", w.coordinate], ["e", w.id]])], content: "" };
}

// ---------- compact form, for QR codes ----------
//
// v1 (0x01): version(1) pubkey(32) sig(64) created_at(4) id(8) tier(1) sport(1) flags(2)
//   then, by flag: minDuration(4) sessions(1)+window(2) compliance(1) drift(2)
//   unlocks(8) emblem(1+3) steps(1+3n) description(1+n); title(rest).
// v2 (0x02): version(1) pubkey(32) sig(64) created_at(4) id(8) sport(1) flags(1: emblem=1, desc=2)
//   [emblem(1+3)] [desc(1+n)] title(1+n) canonicalSpecUtf8(rest).

const COMPACT_VERSION = 1;
const COMPACT_V2_VERSION = 2;
const POINTER_VERSION = 1;
const F = { duration: 1, sessions: 2, compliance: 4, drift: 8, unlocks: 16, emblem: 32, steps: 64, description: 128, distance: 256, climb: 512 };
const F2 = { emblem: 1, description: 2, rawJson: 4, env: 8, windowDates: 16, windowRolling: 32, countEarlier: 64, limits: 128 };
const FLIM = { duration: 1, hrBpm: 2, hrLthr: 4, drift: 8, wbal: 16 };

function writeDay(u: (v: number, n: number) => void, day: string) {
  const [y = 0, m = 0, d = 0] = day.split("-").map(Number);
  u(y, 2); u(m, 1); u(d, 1);
}
function readDay(u: (n: number) => number): string {
  const y = String(u(2)).padStart(4, "0");
  const m = String(u(1)).padStart(2, "0");
  const d = String(u(1)).padStart(2, "0");
  return `${y}-${m}-${d}`;
}

export function encodeChallenge(event: Event): Uint8Array {
  const c = parseChallenge(event);
  if (!c) throw bad("Not a challenge");
  if (c.version === 2 && c.spec) {
    if (c.blob) bad("Blob-backed challenge uses a pointer link");
    const r = c.rules;
    const sp = c.spec;
    const out: number[] = [COMPACT_V2_VERSION, ...hexToBytes(event.pubkey), ...hexToBytes(event.sig)];
    const u = (v: number, n: number) => { for (let i = n - 1; i >= 0; i--) out.push((v >>> (8 * i)) & 0xff); };
    u(event.created_at, 4);
    out.push(...hexToBytes(r.id), SPORTS.indexOf(r.sport));
    const binaryBlock = sp.block.kind === "totals" || sp.block.kind === "best_effort";
    let flags = 0;
    if (r.emblem !== undefined) flags |= F2.emblem;
    if (r.description !== undefined) flags |= F2.description;
    if (!binaryBlock) {
      flags |= F2.rawJson;
      u(flags, 1);
      if (r.emblem !== undefined) out.push(EMBLEMS.indexOf(r.emblem.shape), ...hexToBytes(r.emblem.color.slice(1)));
      if (r.description !== undefined) { const b = utf8ToBytes(r.description); u(b.length, 1); out.push(...b); }
      const titleBytes = utf8ToBytes(r.title);
      u(titleBytes.length, 1);
      out.push(...titleBytes, ...utf8ToBytes(event.content));
      return Uint8Array.from(out);
    }
    if (sp.env !== undefined) flags |= F2.env;
    if (sp.window?.kind === "dates") flags |= F2.windowDates;
    if (sp.window?.kind === "rolling") flags |= F2.windowRolling;
    if (sp.window?.countEarlierInWindow === true) flags |= F2.countEarlier;
    if (sp.limits !== undefined) flags |= F2.limits;
    u(flags, 1);
    if (r.emblem !== undefined) out.push(EMBLEMS.indexOf(r.emblem.shape), ...hexToBytes(r.emblem.color.slice(1)));
    if (r.description !== undefined) { const b = utf8ToBytes(r.description); u(b.length, 1); out.push(...b); }
    if (sp.env !== undefined) u(ENVS.indexOf(sp.env), 1);
    if (sp.window?.kind === "dates") { writeDay(u, sp.window.from); writeDay(u, sp.window.to); }
    else if (sp.window?.kind === "rolling") u(sp.window.days, 2);
    if (sp.limits !== undefined) {
      const l = sp.limits;
      let lf = 0;
      if (l.minDurationS !== undefined) lf |= FLIM.duration;
      if (l.maxAvgHrBpm !== undefined) lf |= FLIM.hrBpm;
      if (l.maxAvgHrPctLthr !== undefined) lf |= FLIM.hrLthr;
      if (l.maxDriftTenths !== undefined) lf |= FLIM.drift;
      if (l.minWbalPct !== undefined) lf |= FLIM.wbal;
      u(lf, 1);
      if (l.minDurationS !== undefined) u(l.minDurationS, 4);
      if (l.maxAvgHrBpm !== undefined) u(l.maxAvgHrBpm, 1);
      if (l.maxAvgHrPctLthr !== undefined) u(l.maxAvgHrPctLthr, 1);
      if (l.maxDriftTenths !== undefined) u(l.maxDriftTenths, 2);
      if (l.minWbalPct !== undefined) u(l.minWbalPct, 1);
    }
    if (sp.block.kind === "totals") {
      u(0, 1);
      u(TOTAL_METRICS.indexOf(sp.block.metric), 1);
      let mm = sp.block.minSessionS !== undefined ? 16 : 0;
      TIERS.forEach((tier, idx) => { if (sp.block.kind === "totals" && sp.block.medals[tier] !== undefined) mm |= (1 << idx); });
      u(mm, 1);
      for (const tier of TIERS) if (sp.block.medals[tier] !== undefined) u(sp.block.medals[tier]!, 4);
      if (sp.block.minSessionS !== undefined) u(sp.block.minSessionS, 4);
    } else if (sp.block.kind === "best_effort") {
      u(1, 1);
      u((SCALES.indexOf(sp.block.scale) << 4) | BEST_METRICS.indexOf(sp.block.metric), 1);
      u(sp.block.targetWindow, 4);
      let mm = 0;
      TIERS.forEach((tier, idx) => { if (sp.block.kind === "best_effort" && sp.block.medals[tier] !== undefined) mm |= (1 << idx); });
      u(mm, 1);
      for (const tier of TIERS) if (sp.block.medals[tier] !== undefined) u(Math.round(sp.block.medals[tier]! * 100), 4);
    }
    out.push(...utf8ToBytes(r.title));
    return Uint8Array.from(out);
  }
  const r = c!.rules;
  const out: number[] = [COMPACT_VERSION, ...hexToBytes(event.pubkey), ...hexToBytes(event.sig)];
  const u = (v: number, n: number) => { for (let i = n - 1; i >= 0; i--) out.push((v >>> (8 * i)) & 0xff); };
  u(event.created_at, 4);
  out.push(...hexToBytes(r.id), TIERS.indexOf(r.tier), SPORTS.indexOf(r.sport));
  let flags = 0;
  if (r.minDurationS !== undefined) flags |= F.duration;
  if (r.minSessions !== undefined) flags |= F.sessions;
  if (r.minCompliancePct !== undefined) flags |= F.compliance;
  if (r.maxDriftTenths !== undefined) flags |= F.drift;
  if (r.unlocks !== undefined) flags |= F.unlocks;
  if (r.emblem !== undefined) flags |= F.emblem;
  if (r.steps !== undefined) flags |= F.steps;
  if (r.description !== undefined) flags |= F.description;
  if (r.minDistanceM !== undefined) flags |= F.distance;
  if (r.minClimbM !== undefined) flags |= F.climb;
  u(flags, 2);
  if (r.minDurationS !== undefined) u(r.minDurationS, 4);
  if (r.minDistanceM !== undefined) u(r.minDistanceM, 4);
  if (r.minClimbM !== undefined) u(r.minClimbM, 2);
  if (r.minSessions !== undefined) { u(r.minSessions, 1); u(r.windowDays!, 2); }
  if (r.minCompliancePct !== undefined) u(r.minCompliancePct, 1);
  if (r.maxDriftTenths !== undefined) u(r.maxDriftTenths, 2);
  if (r.unlocks !== undefined) out.push(...hexToBytes(r.unlocks));
  if (r.emblem !== undefined) out.push(EMBLEMS.indexOf(r.emblem.shape), ...hexToBytes(r.emblem.color.slice(1)));
  if (r.steps !== undefined) { u(r.steps.length, 1); for (const s of r.steps) { u(s.durationS, 2); u(s.pct, 1); } }
  if (r.description !== undefined) { const b = utf8ToBytes(r.description); u(b.length, 1); out.push(...b); }
  out.push(...utf8ToBytes(r.title));
  return Uint8Array.from(out);
}

/** Rebuilds the signed definition; null when it doesn't check out. */
export function decodeChallenge(data: Uint8Array): Challenge | null {
  try {
    let i = 0;
    const take = (n: number) => { if (i + n > data.length) bad("Short"); const b = data.subarray(i, i + n); i += n; return b; };
    const u = (n: number) => take(n).reduce((v, b) => v * 256 + b, 0);
    const ver = u(1);
    if (ver === COMPACT_V2_VERSION) {
      const pubkey = bytesToHex(take(32)), sig = bytesToHex(take(64)), createdAt = u(4);
      const id = bytesToHex(take(8)), sport = SPORTS[u(1)], flags = u(1);
      if (!sport) return null;
      const dec = new TextDecoder("utf-8", { fatal: true });
      let emblem: { shape: EmblemShape; color: string } | undefined;
      if (flags & F2.emblem) {
        const shape = EMBLEMS[u(1)];
        if (!shape) return null;
        emblem = { shape, color: "#" + bytesToHex(take(3)) };
      }
      const description = (flags & F2.description) ? dec.decode(take(u(1))) : undefined;
      if (flags & F2.rawJson) {
        const title = dec.decode(take(u(1)));
        const content = dec.decode(data.subarray(i));
        const spec = JSON.parse(content) as ChallengeSpecV2;
        const t = buildChallengeV2Template({ id, title, ...(description !== undefined ? { description } : {}), sport, ...(emblem ? { emblem } : {}), spec }, createdAt);
        if (t.content !== content) return null;
        const eventId = bytesToHex(sha256(utf8ToBytes(JSON.stringify([0, pubkey, t.created_at, t.kind, t.tags, t.content]))));
        return parseChallenge({ ...t, pubkey, id: eventId, sig } as Event);
      }
      const env = (flags & F2.env) ? ENVS[u(1)] : undefined;
      let window: DateWindow | undefined;
      if (flags & F2.windowDates) {
        const from = readDay(u), to = readDay(u);
        window = { kind: "dates", from, to, ...((flags & F2.countEarlier) ? { countEarlierInWindow: true } : {}) };
      } else if (flags & F2.windowRolling) {
        window = { kind: "rolling", days: u(2), ...((flags & F2.countEarlier) ? { countEarlierInWindow: true } : {}) };
      }
      let limits: RideLimits | undefined;
      if (flags & F2.limits) {
        const lf = u(1);
        limits = {};
        if (lf & FLIM.duration) limits.minDurationS = u(4);
        if (lf & FLIM.hrBpm) limits.maxAvgHrBpm = u(1);
        if (lf & FLIM.hrLthr) limits.maxAvgHrPctLthr = u(1);
        if (lf & FLIM.drift) limits.maxDriftTenths = u(2);
        if (lf & FLIM.wbal) limits.minWbalPct = u(1);
      }
      const bKind = u(1);
      let block: BlockSpec;
      if (bKind === 0) {
        const metric = TOTAL_METRICS[u(1)];
        const mm = u(1);
        if (!metric) return null;
        const medals: MedalThresholds = {};
        TIERS.forEach((tier, idx) => { if (mm & (1 << idx)) medals[tier] = u(4); });
        const minSessionS = (mm & 16) ? u(4) : undefined;
        block = { kind: "totals", metric, medals, ...(minSessionS !== undefined ? { minSessionS } : {}) };
      } else if (bKind === 1) {
        const sm = u(1);
        const scale = SCALES[sm >>> 4];
        const metric = BEST_METRICS[sm & 0x0f];
        const targetWindow = u(4);
        const mm = u(1);
        if (!scale || !metric) return null;
        const medals: MedalThresholds = {};
        TIERS.forEach((tier, idx) => { if (mm & (1 << idx)) medals[tier] = u(4) / 100; });
        block = { kind: "best_effort", scale, metric, targetWindow, medals };
      } else {
        return null;
      }
      const title = dec.decode(data.subarray(i));
      const spec: ChallengeSpecV2 = {
        v: 2,
        gv: 2,
        ...(env !== undefined ? { env } : {}),
        ...(window !== undefined ? { window } : {}),
        ...(limits !== undefined ? { limits } : {}),
        block,
      };
      const t = buildChallengeV2Template({ id, title, ...(description !== undefined ? { description } : {}), sport, ...(emblem ? { emblem } : {}), spec }, createdAt);
      const eventId = bytesToHex(sha256(utf8ToBytes(JSON.stringify([0, pubkey, t.created_at, t.kind, t.tags, t.content]))));
      return parseChallenge({ ...t, pubkey, id: eventId, sig } as Event);
    }
    if (ver !== COMPACT_VERSION) return null;
    const pubkey = bytesToHex(take(32)), sig = bytesToHex(take(64)), createdAt = u(4);
    const idBytes = bytesToHex(take(8)), tier = TIERS[u(1)], sport = SPORTS[u(1)];
    if (!tier || !sport) return null;
    const rules: ChallengeRules = { id: idBytes, tier, sport, title: "" };
    const flags = u(2);
    if (flags & F.duration) rules.minDurationS = u(4);
    if (flags & F.distance) rules.minDistanceM = u(4);
    if (flags & F.climb) rules.minClimbM = u(2);
    if (flags & F.sessions) { rules.minSessions = u(1); rules.windowDays = u(2); }
    if (flags & F.compliance) rules.minCompliancePct = u(1);
    if (flags & F.drift) rules.maxDriftTenths = u(2);
    if (flags & F.unlocks) rules.unlocks = bytesToHex(take(8));
    if (flags & F.emblem) {
      const shape = EMBLEMS[u(1)];
      if (!shape) return null;
      rules.emblem = { shape, color: "#" + bytesToHex(take(3)) };
    }
    if (flags & F.steps) { const n = u(1); rules.steps = Array.from({ length: n }, () => ({ durationS: u(2), pct: u(1) })); }
    if (flags & F.description) rules.description = new TextDecoder("utf-8", { fatal: true }).decode(take(u(1)));
    rules.title = new TextDecoder("utf-8", { fatal: true }).decode(data.subarray(i));
    const t = buildChallengeTemplate(rules, createdAt);
    const id = bytesToHex(sha256(utf8ToBytes(JSON.stringify([0, pubkey, t.created_at, t.kind, t.tags, t.content]))));
    return parseChallenge({ ...t, pubkey, id, sig } as Event);
  } catch {
    return null;
  }
}

// ---------- club cards and invite links ----------

export const CLUB_CARD_KIND = 30078;
export const CLUB_CARD_D_PREFIX = "daft.fit:club:";
export const CHALLENGE_LINK = "daftfit://challenge?";
export const CHALLENGE_POINTER_LINK = "daftfit://cp?";
export const CLUB_LINK = "daftfit://club?";
export const INVITE_LINK_MAX = 520;
const CLUB_COMPACT_VERSION = 1;

export interface ClubCardFields { id: string; name: string; emblem?: { shape: EmblemShape; color: string } }
export interface ClubCard { issuer: string; d: string; card: ClubCardFields; event: Event }
export interface ChallengePointer {
  issuer: string;
  id: string;
  d: string;
  coordinate: string;
  eventId: string;       // 64 hex Nostr event id (SHA-256 commitment over exact signed definition)
  title: string;
  sport: Sport;
  blockKind: BlockKind;
  relayHint?: string;
}

function checkClubCard(c: ClubCardFields): ClubCardFields {
  if (!HEX16.test(c.id)) bad("Bad club id");
  if (typeof c.name !== "string" || !c.name.trim() || c.name !== c.name.trim() || bytes(c.name) > TITLE_MAX_BYTES) bad("Bad club name");
  if (c.emblem !== undefined && (!EMBLEMS.includes(c.emblem.shape) || !COLOR.test(c.emblem.color))) bad("Bad emblem");
  return c;
}

export function buildClubCardTemplate(card: ClubCardFields, createdAt: number): EventTemplate {
  const c = checkClubCard(card);
  if (!intIn(createdAt, 0, 0xffffffff)) bad("Bad time");
  const tags: string[][] = [["d", CLUB_CARD_D_PREFIX + c.id], ["name", c.name]];
  if (c.emblem) tags.push(["emblem", c.emblem.shape, c.emblem.color]);
  return { kind: CLUB_CARD_KIND, created_at: createdAt, tags, content: "" };
}

export function parseClubCard(event: Event): ClubCard | null {
  try {
    if (event?.kind !== CLUB_CARD_KIND || event.content !== "") return null;
    const checked = verified(event);
    if (!checked) return null;
    const d = checked.tags.find((t) => t[0] === "d")?.[1] ?? "";
    if (!d.startsWith(CLUB_CARD_D_PREFIX)) return null;
    const emblem = checked.tags.find((t) => t[0] === "emblem");
    const card: ClubCardFields = { id: d.slice(CLUB_CARD_D_PREFIX.length), name: checked.tags.find((t) => t[0] === "name")?.[1] ?? "",
      ...(emblem ? { emblem: { shape: emblem[1] as EmblemShape, color: emblem[2] ?? "" } } : {}) };
    if (JSON.stringify(buildClubCardTemplate(card, checked.created_at).tags) !== JSON.stringify(checked.tags)) return null;
    return { issuer: checked.pubkey, d, card, event: checked };
  } catch (err) {
    if (err instanceof ChallengeError) return null;
    throw err;
  }
}

/** version(1) pubkey(32) sig(64) created_at(4) id(8) hasEmblem(1) [shape(1) color(3)] name(rest) */
export function encodeClubCard(event: Event): Uint8Array {
  const c = parseClubCard(event);
  if (!c) bad("Not a club card");
  const out: number[] = [CLUB_COMPACT_VERSION, ...hexToBytes(event.pubkey), ...hexToBytes(event.sig)];
  for (let i = 3; i >= 0; i--) out.push((event.created_at >>> (8 * i)) & 0xff);
  out.push(...hexToBytes(c!.card.id), c!.card.emblem ? 1 : 0);
  if (c!.card.emblem) out.push(EMBLEMS.indexOf(c!.card.emblem.shape), ...hexToBytes(c!.card.emblem.color.slice(1)));
  out.push(...utf8ToBytes(c!.card.name));
  return Uint8Array.from(out);
}

export function decodeClubCard(data: Uint8Array): ClubCard | null {
  try {
    let i = 0;
    const take = (n: number) => { if (i + n > data.length) bad("Short"); const b = data.subarray(i, i + n); i += n; return b; };
    if (take(1)[0] !== CLUB_COMPACT_VERSION) return null;
    const pubkey = bytesToHex(take(32)), sig = bytesToHex(take(64));
    const createdAt = take(4).reduce((v, b) => v * 256 + b, 0);
    const card: ClubCardFields = { id: bytesToHex(take(8)), name: "" };
    const hasEmblem = take(1)[0] ?? 2;
    if (hasEmblem > 1) return null;
    if (hasEmblem) {
      const shape = EMBLEMS[take(1)[0] ?? -1];
      if (!shape) return null;
      card.emblem = { shape, color: "#" + bytesToHex(take(3)) };
    }
    card.name = new TextDecoder("utf-8", { fatal: true }).decode(data.subarray(i));
    const t = buildClubCardTemplate(card, createdAt);
    const id = bytesToHex(sha256(utf8ToBytes(JSON.stringify([0, pubkey, t.created_at, t.kind, t.tags, t.content]))));
    return parseClubCard({ ...t, pubkey, id, sig } as Event);
  } catch {
    return null;
  }
}

function isAllowedRelayHint(raw: string): boolean {
  if (!/^wss?:\/\/[^\s/?#@]+$/i.test(raw)) return false;
  try {
    const u = new URL(raw);
    if (u.username || u.password || u.search || u.hash) return false;
    if (u.protocol === "wss:") return Boolean(u.hostname);
    if (u.protocol === "ws:") {
      const h = u.hostname.toLowerCase().replace(/^\[|\]$/g, "");
      return h === "localhost" || h === "127.0.0.1" || h === "::1";
    }
    return false;
  } catch {
    return false;
  }
}

/**
 * Content-pinned pointer binary form for rich v2 definitions:
 * version(1=0x01) | pubkey(32) | id(8) | event_id_sha256(32) | flags(1)
 * | [relay_hint_len(1) + utf8] | title(rest)
 */
export function encodeChallengePointer(event: Event, { relayHint }: { relayHint?: string } = {}): Uint8Array {
  const c = parseChallenge(event);
  if (!c) throw bad("Not a challenge");
  const blockKind: BlockKind = c.spec ? c.spec.block.kind : "totals";
  let cleanRelay = "";
  if (relayHint) {
    const trimmed = relayHint.trim();
    if (!isAllowedRelayHint(trimmed) || bytes(trimmed) > 120) bad("Bad relay hint");
    cleanRelay = trimmed;
  }
  const sportIdx = SPORTS.indexOf(c.rules.sport);
  const blockIdx = BLOCK_KINDS.indexOf(blockKind);
  const flags = (cleanRelay ? 1 : 0) | ((sportIdx & 0x03) << 1) | ((blockIdx & 0x07) << 3);
  const out: number[] = [POINTER_VERSION, ...hexToBytes(event.pubkey), ...hexToBytes(c.rules.id), ...hexToBytes(event.id), flags];
  if (cleanRelay) {
    const rb = utf8ToBytes(cleanRelay);
    out.push(rb.length, ...rb);
  }
  out.push(...utf8ToBytes(c.rules.title));
  return Uint8Array.from(out);
}

export function decodeChallengePointer(data: Uint8Array): ChallengePointer | null {
  try {
    let i = 0;
    const take = (n: number) => { if (i + n > data.length) bad("Short"); const b = data.subarray(i, i + n); i += n; return b; };
    if (take(1)[0] !== POINTER_VERSION) return null;
    const issuer = bytesToHex(take(32));
    const id = bytesToHex(take(8));
    const eventId = bytesToHex(take(32));
    const flags = take(1)[0];
    if (flags === undefined || (flags & 0xc0)) return null;
    const hasRelay = (flags & 1) === 1;
    const sport = SPORTS[(flags >>> 1) & 0x03];
    const blockKind = BLOCK_KINDS[(flags >>> 3) & 0x07];
    if (!sport || !blockKind) return null;
    const dec = new TextDecoder("utf-8", { fatal: true });
    let relayHint: string | undefined;
    if (hasRelay) {
      const rLen = take(1)[0] ?? 0;
      if (rLen === 0 || rLen > 120) return null;
      relayHint = dec.decode(take(rLen));
      if (!isAllowedRelayHint(relayHint)) return null;
    }
    const title = dec.decode(data.subarray(i));
    if (!title.trim() || title !== title.trim() || bytes(title) > TITLE_MAX_BYTES || [...title].length > TITLE_MAX_CHARS) return null;
    const d = CHALLENGE_D_PREFIX + id;
    return {
      issuer,
      id,
      d,
      coordinate: `${CHALLENGE_KIND}:${issuer}:${d}`,
      eventId,
      title,
      sport,
      blockKind,
      ...(relayHint ? { relayHint } : {}),
    };
  } catch {
    return null;
  }
}

const toBase64Url = (b: Uint8Array) => {
  let s = "";
  for (const x of b) s += String.fromCharCode(x);
  return btoa(s).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
};
const fromBase64Url = (s: string) => {
  if (!/^[A-Za-z0-9_-]+$/.test(s)) bad("Bad link");
  const bin = atob(s.replace(/-/g, "+").replace(/_/g, "/") + "===".slice((s.length + 3) % 4));
  return Uint8Array.from(bin, (c) => c.charCodeAt(0));
};

/** Builds a content-pinned pointer QR link (`daftfit://cp?...`) for rich v2 definitions. */
export function pointerInviteLink(event: Event, opts?: { relayHint?: string }): string {
  const link = CHALLENGE_POINTER_LINK + toBase64Url(encodeChallengePointer(event, opts));
  if (link.length > INVITE_LINK_MAX) bad("Too long for an Invite QR");
  return link;
}

/**
 * The Invite QR link for a signed challenge or club card.
 * Uses inline offline encoding when it fits the 520-byte QR budget; rich v2
 * definitions automatically fall back to `daftfit://cp?...` content-pinned pointers.
 */
export function inviteLink(event: Event, opts?: { relayHint?: string }): string {
  if (event?.kind === CHALLENGE_KIND) {
    const c = parseChallenge(event);
    if (!c) throw bad("Not a challenge");
    if (!c.blob) {
      const inline = CHALLENGE_LINK + toBase64Url(encodeChallenge(event));
      if (inline.length <= INVITE_LINK_MAX) return inline;
    }
    if (c.version === 2) return pointerInviteLink(event, opts);
    bad("Too long for an Invite QR");
  }
  if (event?.kind === CLUB_CARD_KIND) {
    const link = CLUB_LINK + toBase64Url(encodeClubCard(event));
    if (link.length > INVITE_LINK_MAX) bad("Too long for an Invite QR");
    return link;
  }
  return bad("Nothing to invite to");
}

export type Invite =
  | { type: "challenge"; challenge: Challenge }
  | { type: "challenge-pointer"; pointer: ChallengePointer }
  | { type: "club"; club: ClubCard };

/** Reads a scanned or pasted invite link; null when it isn't one or doesn't check out. */
export function readInviteLink(link: string): Invite | null {
  try {
    const s = String(link ?? "").trim();
    if (s.length > INVITE_LINK_MAX) return null;
    if (s.startsWith(CHALLENGE_LINK)) {
      const challenge = decodeChallenge(fromBase64Url(s.slice(CHALLENGE_LINK.length)));
      return challenge ? { type: "challenge", challenge } : null;
    }
    if (s.startsWith(CHALLENGE_POINTER_LINK)) {
      const pointer = decodeChallengePointer(fromBase64Url(s.slice(CHALLENGE_POINTER_LINK.length)));
      return pointer ? { type: "challenge-pointer", pointer } : null;
    }
    if (s.startsWith(CLUB_LINK)) {
      const club = decodeClubCard(fromBase64Url(s.slice(CLUB_LINK.length)));
      return club ? { type: "club", club } : null;
    }
    return null;
  } catch {
    return null;
  }
}
