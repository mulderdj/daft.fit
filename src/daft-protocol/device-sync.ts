// Read-only device sync: what a paired computer receives from the rider's
// phone over a pairing v2 channel, and how it merges into a local replica.
//
//   computer -> phone   {type: "req", since, collections}   |   {type: "close"}
//   phone -> computer   {type: "snapshot" | "changes", rider, cursor, collections}
//                       {type: "error", code}
//
// The computer only ever asks; it never publishes, edits or deletes as the
// rider. Merging is per collection and deletions are final: a tombstone
// removes the record for good, whatever timestamps arrive later.

import { PairingError, type PairingErrorCode } from "./pairing-v2";

export const SYNC_PROTOCOL = 1 as const;
export const SYNC_MAX_RECORDS_PER_MESSAGE = 5000;
export const SYNC_MAX_ID_LENGTH = 128;
export const SYNC_MAX_DEPTH = 12;

export interface CollectionRule {
  /** the phone may delete records (tombstones are final) */
  deletable: boolean;
  /** one record only, id "self" */
  singleton: boolean;
}

export const SYNC_COLLECTIONS: Readonly<Record<string, CollectionRule>> = Object.freeze({
  rides: { deletable: true, singleton: false },      // ride summaries
  workouts: { deletable: true, singleton: false },
  plan: { deletable: true, singleton: false },       // planned sessions
  ratings: { deletable: true, singleton: false },    // how a ride felt
  profile: { deletable: false, singleton: true },    // FTP, weight, zones
});

export type CollectionName = keyof typeof SYNC_COLLECTIONS & string;

export interface SyncRecord {
  id: string;
  updatedAt: number;            // ms since epoch, set by the phone
  data: Record<string, unknown>;
}

export interface SyncTombstone {
  id: string;
  deletedAt: number;
}

export interface CollectionBatch {
  records: SyncRecord[];
  tombstones: SyncTombstone[];
}

export interface PhoneDataMessage {
  type: "snapshot" | "changes";
  rider: string;
  cursor: number;
  collections: Partial<Record<CollectionName, CollectionBatch>>;
}

export interface PhoneErrorMessage {
  type: "error";
  code: PairingErrorCode;
}

export type PhoneMessage = PhoneDataMessage | PhoneErrorMessage;

export type ComputerMessage =
  | { type: "req"; since: number; collections: CollectionName[] }
  | { type: "close" };

const bad = (message: string): never => {
  throw new PairingError("bad-message", message);
};

const isPlainObject = (v: unknown): v is Record<string, unknown> =>
  typeof v === "object" && v !== null && !Array.isArray(v) && Object.getPrototypeOf(v) === Object.prototype;

const validId = (id: unknown): id is string =>
  typeof id === "string" && id.length > 0 && id.length <= SYNC_MAX_ID_LENGTH && !/[\u0000-\u001f]/.test(id);

const validTime = (t: unknown): t is number => Number.isSafeInteger(t) && (t as number) >= 0;

// ---------- secrets never cross into the computer ----------

const SECRET_KEY_NAME = /secret|private|privkey|nsec|ncryptsec|seed|mnemonic|password|passphrase/i;
const SECRET_VALUE = /^(nsec1|ncryptsec1)[02-9ac-hj-np-z]+$/;

/**
 * Throws not-allowed if a value carries anything that looks like a key or a
 * backup: a field named like one, or a bech32 nsec / ncryptsec string.
 * The phone never sends these; the computer refuses them if it ever did.
 */
export function assertNoSecrets(value: unknown, depth = 0): void {
  if (depth > SYNC_MAX_DEPTH) bad("Data nested too deeply");
  if (typeof value === "string") {
    if (SECRET_VALUE.test(value.trim().toLowerCase())) {
      throw new PairingError("not-allowed", "Refused data that contains a private key");
    }
    return;
  }
  if (Array.isArray(value)) {
    for (const v of value) assertNoSecrets(v, depth + 1);
    return;
  }
  if (value && typeof value === "object") {
    for (const [k, v] of Object.entries(value)) {
      if (SECRET_KEY_NAME.test(k)) throw new PairingError("not-allowed", "Refused data that contains a private key");
      assertNoSecrets(v, depth + 1);
    }
  }
}

// ---------- messages ----------

const ERROR_CODES: ReadonlySet<string> = new Set<PairingErrorCode>([
  "not-a-pairing-link", "unsupported-version", "bad-link", "expired", "used", "proof-rejected",
  "bad-message", "out-of-order", "tampered", "closed", "not-allowed",
]);

/** Checks a message from the phone; throws bad-message or not-allowed. */
export function validatePhoneMessage(msg: unknown, { rider }: { rider: string }): PhoneMessage {
  if (!isPlainObject(msg)) return bad("Not a message");
  if (msg.type === "error") {
    if (typeof msg.code !== "string" || !ERROR_CODES.has(msg.code)) return bad("Unknown error code");
    return { type: "error", code: msg.code as PairingErrorCode };
  }
  if (msg.type !== "snapshot" && msg.type !== "changes") return bad("Unknown message type");
  if (msg.rider !== rider) return bad("Data for a different rider");
  if (!validTime(msg.cursor)) return bad("Bad cursor");
  if (!isPlainObject(msg.collections)) return bad("Bad collections");
  assertNoSecrets(msg.collections);

  let count = 0;
  const collections: Partial<Record<CollectionName, CollectionBatch>> = {};
  for (const [name, batch] of Object.entries(msg.collections)) {
    const rule = SYNC_COLLECTIONS[name];
    if (!rule) return bad(`Unknown collection: ${name}`);
    if (!isPlainObject(batch)) return bad("Bad collection batch");
    const records = batch.records ?? [];
    const tombstones = batch.tombstones ?? [];
    if (!Array.isArray(records) || !Array.isArray(tombstones)) return bad("Bad collection batch");
    count += records.length + tombstones.length;
    if (count > SYNC_MAX_RECORDS_PER_MESSAGE) return bad("Too many records in one message");
    if (tombstones.length && !rule.deletable) return bad(`${name} can't be deleted`);
    const ids = new Set<string>();
    for (const r of records) {
      if (!isPlainObject(r) || !validId(r.id) || !validTime(r.updatedAt) || !isPlainObject(r.data)) return bad("Bad record");
      if (rule.singleton && r.id !== "self") return bad(`${name} has one record, "self"`);
      if (ids.has(r.id)) return bad("Duplicate record in one message");
      ids.add(r.id);
    }
    for (const t of tombstones) {
      if (!isPlainObject(t) || !validId(t.id) || !validTime(t.deletedAt)) return bad("Bad tombstone");
    }
    collections[name as CollectionName] = {
      records: records.map((r) => ({ id: r.id, updatedAt: r.updatedAt, data: r.data })) as SyncRecord[],
      tombstones: tombstones.map((t) => ({ id: t.id, deletedAt: t.deletedAt })) as SyncTombstone[],
    };
  }
  return { type: msg.type, rider: msg.rider as string, cursor: msg.cursor as number, collections };
}

/** The only messages a read-only computer may send. Anything else: not-allowed. */
export function computerRequest(msg: unknown): ComputerMessage {
  if (!isPlainObject(msg)) throw new PairingError("not-allowed", "Not a request");
  if (msg.type === "close") return { type: "close" };
  if (msg.type !== "req") throw new PairingError("not-allowed", "This computer can only read the rider's data");
  if (!validTime(msg.since)) return bad("Bad cursor");
  const collections = msg.collections ?? Object.keys(SYNC_COLLECTIONS);
  if (!Array.isArray(collections) || !collections.every((c) => typeof c === "string" && c in SYNC_COLLECTIONS)) {
    return bad("Unknown collection");
  }
  return { type: "req", since: msg.since as number, collections: [...new Set(collections)] as CollectionName[] };
}

// ---------- merging ----------

export interface CollectionState {
  records: Map<string, SyncRecord>;
  tombstones: Map<string, number>;   // id -> deletedAt
}

export const emptyCollection = (): CollectionState => ({ records: new Map(), tombstones: new Map() });

// a total order on equal timestamps, so every replica settles on the same record
const stable = (r: SyncRecord) => JSON.stringify(r.data);

/**
 * Merges a batch into a collection, in place. Deletions are final: a
 * tombstoned id never comes back, whatever its timestamp. Otherwise the
 * newer record wins, ties broken the same way everywhere.
 * Returns what changed.
 */
export function mergeCollection(
  state: CollectionState,
  batch: CollectionBatch,
  rule: CollectionRule,
): { upserted: string[]; deleted: string[] } {
  const upserted: string[] = [];
  const deleted: string[] = [];
  if (batch.tombstones.length && !rule.deletable) bad("This collection can't be deleted");
  for (const t of batch.tombstones) {
    const before = state.tombstones.get(t.id);
    state.tombstones.set(t.id, Math.max(before ?? 0, t.deletedAt));
    if (state.records.delete(t.id) || before === undefined) deleted.push(t.id);
  }
  for (const r of batch.records) {
    if (state.tombstones.has(r.id)) continue;                 // deleted stays deleted
    const cur = state.records.get(r.id);
    if (cur && (cur.updatedAt > r.updatedAt || (cur.updatedAt === r.updatedAt && stable(cur) >= stable(r)))) continue;
    state.records.set(r.id, { id: r.id, updatedAt: r.updatedAt, data: r.data });
    upserted.push(r.id);
  }
  return { upserted, deleted };
}

// ---------- failures, for the screens ----------

export type SyncFailureCode = PairingErrorCode | "connection-lost" | "unknown";

/** Any thrown value as one of the codes the screens explain. */
export function syncFailure(err: unknown): { code: SyncFailureCode; message: string } {
  if (err instanceof PairingError) return { code: err.code, message: err.message };
  const message = err instanceof Error ? err.message : String(err);
  return { code: "unknown", message };
}
