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
export const TIERS = ["bronze", "silver", "gold", "signature"] as const;
export const SPORTS = ["cycling", "running", "multisport"] as const;
export const EMBLEMS = ["circle", "hexagon", "shield", "diamond", "chevron", "triangle"] as const;
export const TITLE_MAX_BYTES = 64;
export const TITLE_MAX_CHARS = 32;
export const DESCRIPTION_MAX_BYTES = 120;   // with every other field at its limit, the Invite QR link stays under 520 bytes
export const MAX_STEPS = 16;

export type Tier = (typeof TIERS)[number];
export type Sport = (typeof SPORTS)[number];
export type EmblemShape = (typeof EMBLEMS)[number];

/** A stage workout step: seconds at a share of FTP (percent). */
export interface StageStep { durationS: number; pct: number }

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

export interface Challenge { issuer: string; d: string; coordinate: string; rules: ChallengeRules; event: Event }

export interface Proof {
  v: number;
  fit_sha256_prefix: string;       // 12 hex (48 bits) of the graded file, or of the block's files
  completed_at: string;            // ISO 8601, seconds, UTC
  duration_s: number;
  compliance_pct: number | null;
  cardiac_drift_pct: number | null;
  min_w_bal_pct: number | null;
  distance_m?: number | null;      // only when the challenge sets a distance goal
  climb_m?: number | null;         // only when the challenge sets a climb goal
  sessions?: number;               // only for a block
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

class ChallengeError extends Error {}
const bad = (m: string): never => { throw new ChallengeError(m); };
const bytes = (s: string) => utf8ToBytes(s).length;
const intIn = (x: unknown, lo: number, hi: number) => Number.isInteger(x) && (x as number) >= lo && (x as number) <= hi;

// verifyEvent remembers a result on the object it checked, so a copy that was
// changed afterwards would pass: always check a fresh plain copy
function verified(e: Event): Event | null {
  if (!e || typeof e !== "object") return null;
  const plain = { id: e.id, pubkey: e.pubkey, created_at: e.created_at, kind: e.kind, tags: e.tags, content: e.content, sig: e.sig } as Event;
  return verifyEvent(plain) ? plain : null;
}

/** Throws when rules are out of range; the builder, the parser and the QR form share it. */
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

/** The unsigned definition, tags in one fixed order. */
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

/** Reads a signed definition; null when it isn't one of ours or doesn't check out. */
export function parseChallenge(event: Event): Challenge | null {
  try {
    if (event?.kind !== CHALLENGE_KIND || event.content !== "") return null;
    const checked = verified(event);
    if (!checked) return null;
    event = checked;
    const one = (name: string) => { const t = event.tags.filter((x) => x[0] === name); return t.length > 1 ? bad("Repeated tag") : t[0]; };
    const num = (name: string) => { const t = one(name); if (!t) return undefined; return t.length === 2 && UINT.test(t[1]) ? Number(t[1]) : bad(`Bad ${name}`); };
    const d = one("d")?.[1] ?? "";
    if (!d.startsWith(CHALLENGE_D_PREFIX)) return null;
    const drift = one("max_drift_pct");
    if (drift && (drift.length !== 2 || !DRIFT.test(drift[1]))) bad("Bad drift");
    const emblem = one("emblem");
    const rules: ChallengeRules = {
      id: d.slice(CHALLENGE_D_PREFIX.length),
      title: one("name")?.[1] ?? "",
      ...(one("description") ? { description: one("description")![1] } : {}),
      tier: one("tier")?.[1] as Tier,
      sport: one("sport")?.[1] as Sport,
      ...(num("min_duration_s") !== undefined ? { minDurationS: num("min_duration_s") } : {}),
      ...(num("min_distance_m") !== undefined ? { minDistanceM: num("min_distance_m") } : {}),
      ...(num("min_climb_m") !== undefined ? { minClimbM: num("min_climb_m") } : {}),
      ...(num("min_sessions") !== undefined ? { minSessions: num("min_sessions") } : {}),
      ...(num("window_days") !== undefined ? { windowDays: num("window_days") } : {}),
      ...(num("min_compliance_pct") !== undefined ? { minCompliancePct: num("min_compliance_pct") } : {}),
      ...(drift ? { maxDriftTenths: Math.round(Number(drift[1]) * 10) } : {}),
      ...(one("unlocks") ? { unlocks: one("unlocks")![1] } : {}),
      ...(emblem ? { emblem: { shape: emblem[1] as EmblemShape, color: emblem[2] } } : {}),
    };
    const steps = event.tags.filter((t) => t[0] === "step");
    if (steps.length) rules.steps = steps.map((t) => (t.length === 3 && UINT.test(t[1]) && UINT.test(t[2]) ? { durationS: Number(t[1]), pct: Number(t[2]) } : bad("Bad step")));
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

const PROOF_KEYS = ["v", "fit_sha256_prefix", "completed_at", "duration_s", "compliance_pct", "cardiac_drift_pct", "min_w_bal_pct", "distance_m", "climb_m", "sessions"] as const;

/** Checks a proof's fields; throws when one is off. */
export function checkProof(p: Proof): Proof {
  if (p?.v !== PROOF_VERSION) bad("Bad proof version");
  if (!HEX12.test(p.fit_sha256_prefix)) bad("Bad file fingerprint");
  if (!ISO.test(p.completed_at) || Number.isNaN(Date.parse(p.completed_at))) bad("Bad time");
  if (!intIn(p.duration_s, 0, 60 * 86_400)) bad("Bad duration");
  if (p.compliance_pct !== null && !intIn(p.compliance_pct, 0, 100)) bad("Bad compliance");
  if (p.cardiac_drift_pct !== null && !(typeof p.cardiac_drift_pct === "number" && Number.isFinite(p.cardiac_drift_pct)
    && Math.abs(p.cardiac_drift_pct) <= 100 && Math.round(p.cardiac_drift_pct * 10) === p.cardiac_drift_pct * 10)) bad("Bad drift");
  if (p.min_w_bal_pct !== null && !intIn(p.min_w_bal_pct, 0, 100)) bad("Bad W'bal");
  if (p.sessions !== undefined && !intIn(p.sessions, 2, 60)) bad("Bad sessions");
  if (p.distance_m !== undefined && p.distance_m !== null && !intIn(p.distance_m, 0, 60_000_000)) bad("Bad distance");
  if (p.climb_m !== undefined && p.climb_m !== null && !intIn(p.climb_m, 0, 1_000_000)) bad("Bad climb");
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
  const m = /^30009:([0-9a-f]{64}):(daft\.fit:challenge:[0-9a-f]{16})$/.exec(coordinate ?? "");
  return m ? { issuer: m[1], d: m[2] } : null;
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
  if (a.length !== 1 || p.length !== 1 || proofTag.length !== 1 || p[0][1] !== event.pubkey) return null;
  const at = readCoordinate(a[0][1]);
  const proof = parseProof(proofTag[0][1]);
  if (!at || !proof) return null;
  const seen = new Set<string>();
  const witnesses = event.tags.filter((t) => t[0] === "witness" && t.length === 3)
    .map((t) => ({ pubkey: t[1], sig: t[2] }))
    .filter((w) => !seen.has(w.pubkey) && verifyWitness(w, event.pubkey, a[0][1], proofTag[0][1]) && seen.add(w.pubkey));
  return { id: event.id, athlete: event.pubkey, coordinate: a[0][1], ...at, proof, proofJson: proofTag[0][1], witnesses, createdAt: event.created_at, event };
}

/** The Trophy Case: the awards a rider shows on their profile (NIP-58). */
export function buildTrophyCaseTemplate(awards: Award[], createdAt: number): EventTemplate {
  return { kind: PROFILE_BADGES_KIND, created_at: createdAt, tags: [["d", "profile_badges"], ...awards.flatMap((w) => [["a", w.coordinate], ["e", w.id]])], content: "" };
}

// ---------- compact form, for QR codes ----------
//
// version(1) pubkey(32) sig(64) created_at(4) id(8) tier(1) sport(1) flags(2)
// then, by flag: minDuration(4) sessions(1)+window(2) compliance(1) drift(2)
// unlocks(8) emblem(1+3) steps(1+3n) description(1+n); title(rest).

const COMPACT_VERSION = 1;
const F = { duration: 1, sessions: 2, compliance: 4, drift: 8, unlocks: 16, emblem: 32, steps: 64, description: 128, distance: 256, climb: 512 };

export function encodeChallenge(event: Event): Uint8Array {
  const c = parseChallenge(event);
  if (!c) bad("Not a challenge");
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
    if (u(1) !== COMPACT_VERSION) return null;
    const pubkey = bytesToHex(take(32)), sig = bytesToHex(take(64)), createdAt = u(4);
    const rules: ChallengeRules = { id: bytesToHex(take(8)), tier: TIERS[u(1)], sport: SPORTS[u(1)], title: "" };
    const flags = u(2);
    if (flags & F.duration) rules.minDurationS = u(4);
    if (flags & F.distance) rules.minDistanceM = u(4);
    if (flags & F.climb) rules.minClimbM = u(2);
    if (flags & F.sessions) { rules.minSessions = u(1); rules.windowDays = u(2); }
    if (flags & F.compliance) rules.minCompliancePct = u(1);
    if (flags & F.drift) rules.maxDriftTenths = u(2);
    if (flags & F.unlocks) rules.unlocks = bytesToHex(take(8));
    if (flags & F.emblem) rules.emblem = { shape: EMBLEMS[u(1)], color: "#" + bytesToHex(take(3)) };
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
//
// A club card is the organizer's signed name and emblem for one club (NIP-78
// app data, kind 30078). Scanning a club's Invite QR shows the card and Join
// Club; a challenge's Invite QR carries the whole signed challenge. Both work
// offline: the link holds the signed event, checked on a fresh copy.

export const CLUB_CARD_KIND = 30078;
export const CLUB_CARD_D_PREFIX = "daft.fit:club:";
export const CHALLENGE_LINK = "daftfit://challenge?";
export const CLUB_LINK = "daftfit://club?";
export const INVITE_LINK_MAX = 520;
const CLUB_COMPACT_VERSION = 1;

export interface ClubCardFields { id: string; name: string; emblem?: { shape: EmblemShape; color: string } }
export interface ClubCard { issuer: string; d: string; card: ClubCardFields; event: Event }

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
      ...(emblem ? { emblem: { shape: emblem[1] as EmblemShape, color: emblem[2] } } : {}) };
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
    const hasEmblem = take(1)[0];
    if (hasEmblem > 1) return null;
    if (hasEmblem) card.emblem = { shape: EMBLEMS[take(1)[0]], color: "#" + bytesToHex(take(3)) };
    card.name = new TextDecoder("utf-8", { fatal: true }).decode(data.subarray(i));
    const t = buildClubCardTemplate(card, createdAt);
    const id = bytesToHex(sha256(utf8ToBytes(JSON.stringify([0, pubkey, t.created_at, t.kind, t.tags, t.content]))));
    return parseClubCard({ ...t, pubkey, id, sig } as Event);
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

/** The Invite QR link for a signed challenge or club card; throws past the QR limit. */
export function inviteLink(event: Event): string {
  const link = event?.kind === CHALLENGE_KIND ? CHALLENGE_LINK + toBase64Url(encodeChallenge(event))
    : event?.kind === CLUB_CARD_KIND ? CLUB_LINK + toBase64Url(encodeClubCard(event)) : bad("Nothing to invite to");
  if (link.length > INVITE_LINK_MAX) bad("Too long for an Invite QR");
  return link;
}

export type Invite = { type: "challenge"; challenge: Challenge } | { type: "club"; club: ClubCard };

/** Reads a scanned or pasted invite link; null when it isn't one or doesn't check out. */
export function readInviteLink(link: string): Invite | null {
  try {
    const s = String(link ?? "").trim();
    if (s.length > INVITE_LINK_MAX) return null;
    if (s.startsWith(CHALLENGE_LINK)) {
      const challenge = decodeChallenge(fromBase64Url(s.slice(CHALLENGE_LINK.length)));
      return challenge ? { type: "challenge", challenge } : null;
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
