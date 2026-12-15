// Read-only device sync: what a paired computer receives from the rider's
// phone over a pairing v2 channel, and how it merges into a local replica.
//
//   computer -> phone   {type: "req", since, collections}   |   {type: "close"}
//   phone -> computer   {type: "snapshot" | "changes", rider, cursor, collections, more?}
//                       {type: "error", code}
//
// A large answer comes in several messages: all but the last carry more: true
// and the cursor the computer asked from, so an interrupted copy starts again
// from there; the last carries the new cursor.
//
// A phone names its sync epoch with every data message: a random id that
// lasts as long as its record of what it sent (phone-data.js). A computer
// that asks from a position names the epoch that position belongs to; a
// phone with another epoch (its data was reset) answers from the start.
//
// The computer may also ask for one ride's file (.fit) at a time with
// {type: "blob-req", ride, sha256?}; the phone answers in chunks (see
// blob-sync.ts) and the connection stays open for more requests.
//
// A computer whose grant is on the phone can also send signed changes and
// ride files (device-relay.ts), as far as the rider allows it: WriteGate.
// Without a gate it only ever asks. Merging is per collection and deletions are final: a tombstone
// removes the record for good, whatever timestamps arrive later.

import {
  authorizeDevice,
  PairingError,
  PAIRING_V2_MAX_FRAME_BYTES,
  type DeviceGrant,
  type PairingErrorCode,
  type RelayVerb,
  type SealedFrame,
  type SecureChannel,
} from "./pairing-v2";
import { okMessage, readBlobPut, readWriteEvent, type DeviceWrite, type WriteCode } from "./device-relay";
import {
  createBlobAssembler,
  BLOB_MAX_BYTES,
  BlobError,
  blobErrorMessage,
  blobFailure,
  blobMessages,
  blobRequest,
  sha256Hex,
  type BlobErrorCode,
  type BlobRequest,
} from "./blob-sync";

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
  wellness: { deletable: false, singleton: false },  // health data, by day; only with write:wellness
  shoes: { deletable: true, singleton: false },      // running shoes; only asked of a phone that names "shoes" in its features
  bikes: { deletable: true, singleton: false },      // bikes; only asked of a phone that names "bikes" in its features
  // Challenge Studio (Slice 3): read-only, only asked of a phone that names "challenges"
  challenges: { deletable: true, singleton: false }, // signed public definitions and awards, with when the rider joined
  clubs: { deletable: true, singleton: false },      // followed organisers: pubkey and name
  "circle-directory": { deletable: true, singleton: false }, // circle id, name, may post challenges; never a key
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
  more?: true;                  // another message follows
  epoch?: string;               // the phone's sync epoch; a phone from before has none
}

export interface PhoneErrorMessage {
  type: "error";
  code: PairingErrorCode;
}

export type PhoneMessage = PhoneDataMessage | PhoneErrorMessage;

export type ComputerMessage =
  | { type: "req"; since: number; collections: CollectionName[]; epoch?: string }
  | { type: "close" };

/** a sync epoch: 16 random bytes, hex */
export const validEpoch = (e: unknown): e is string => typeof e === "string" && /^[0-9a-f]{32}$/.test(e);

const bad = (message: string): never => {
  throw new PairingError("bad-message", message);
};

const isPlainObject = (v: unknown): v is Record<string, unknown> =>
  typeof v === "object" && v !== null && !Array.isArray(v) && Object.getPrototypeOf(v) === Object.prototype;

const validId = (id: unknown): id is string =>
  typeof id === "string" && id.length > 0 && id.length <= SYNC_MAX_ID_LENGTH && !/[\u0000-\u001f]/.test(id);

const validTime = (t: unknown): t is number => Number.isSafeInteger(t) && (t as number) >= 0;

// ---------- secrets never cross into the computer ----------

// the same rules guard what AI apps get: electron/ai-contract.cjs
const SECRET_KEY_NAME = /secret|private|privkey|nsec|ncryptsec|seed|mnemonic|password|passphrase|api[-_ ]?key|token|bearer|authorization|credential/i;
// text of a file in base64url must never match by chance, so short patterns need a boundary it has not
const SECRET_VALUE = /(?:nsec1|ncryptsec1)[02-9ac-hj-np-z]{50,}|^\s*(?:nsec1|ncryptsec1)[02-9ac-hj-np-z]+\s*$|(?:^|[^a-z0-9_-])(?:bearer\s+[a-z0-9._~+/=-]{16,}|dft_[a-z0-9_-]{43})/i;

/**
 * Throws not-allowed if a value carries anything that looks like a key or a
 * backup: a field named like one (also a service's API key or token), or text
 * with an nsec, ncryptsec, bearer token or AI access key in it.
 * The phone never sends these; the computer refuses them if it ever did.
 */
export function assertNoSecrets(value: unknown, depth = 0): void {
  if (depth > SYNC_MAX_DEPTH) bad("Data nested too deeply");
  if (typeof value === "string") {
    if (SECRET_VALUE.test(value)) {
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
      if (SECRET_KEY_NAME.test(k) || SECRET_VALUE.test(k)) throw new PairingError("not-allowed", "Refused data that contains a private key");
      assertNoSecrets(v, depth + 1);
    }
  }
}

// ---------- messages ----------

const ERROR_CODES: ReadonlySet<string> = new Set<PairingErrorCode>([
  "not-a-pairing-link", "unsupported-version", "bad-link", "expired", "used", "proof-rejected",
  "bad-message", "out-of-order", "tampered", "closed", "not-allowed", "revoked",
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
  if (msg.more !== undefined && msg.more !== true) return bad("Bad more flag");
  if (msg.epoch !== undefined && !validEpoch(msg.epoch)) return bad("Bad epoch");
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
  const out: PhoneDataMessage = { type: msg.type, rider: msg.rider as string, cursor: msg.cursor as number, collections };
  if (msg.more === true) out.more = true;
  if (msg.epoch !== undefined) out.epoch = msg.epoch as string;
  return out;
}

/** The only messages a read-only computer may send. Anything else: not-allowed. */
export function computerRequest(msg: unknown): ComputerMessage {
  if (!isPlainObject(msg)) throw new PairingError("not-allowed", "Not a request");
  if (msg.type === "close") return { type: "close" };
  if (msg.type !== "req") throw new PairingError("not-allowed", "This computer can only read the rider's data");
  if (!validTime(msg.since)) return bad("Bad cursor");
  if (msg.epoch !== undefined && !validEpoch(msg.epoch)) return bad("Bad epoch");
  const collections = msg.collections ?? Object.keys(SYNC_COLLECTIONS);
  if (!Array.isArray(collections) || !collections.every((c) => typeof c === "string" && c in SYNC_COLLECTIONS)) {
    return bad("Unknown collection");
  }
  return {
    type: "req", since: msg.since as number, collections: [...new Set(collections)] as CollectionName[],
    ...(msg.epoch !== undefined ? { epoch: msg.epoch as string } : {}),
  };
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

// ---------- the phone's answer ----------

/** What the phone holds, per collection, with its own timestamps (see phone-data.js). */
export type PhoneData = Partial<Record<CollectionName, CollectionBatch>>;

// a sealed frame is base64url of the JSON plus a 16-byte tag, inside {seq, ct}
export const SYNC_MAX_MESSAGE_BYTES = Math.floor((PAIRING_V2_MAX_FRAME_BYTES - 256) * 3 / 4) - 16;

const utf8Length = (text: string) => new TextEncoder().encode(text).length;

/** true if the value carries nothing that looks like a key (assertNoSecrets passes) */
export function isSecretFree(value: unknown): boolean {
  try {
    assertNoSecrets(value);
    return true;
  } catch {
    return false;
  }
}

/**
 * The phone's answer to {type: "req", since, collections}: everything newer
 * than `since`, in as many messages as the limits need (records per message,
 * bytes per message). Records that look like they carry a key are left out;
 * a single record too big for one message is left out too (counted in
 * `skipped`). Every message passes assertNoSecrets.
 */
export function buildPhoneMessages({
  rider,
  since,
  collections,
  data,
  cursor,
  epoch,
  maxRecords = SYNC_MAX_RECORDS_PER_MESSAGE,
  maxBytes = SYNC_MAX_MESSAGE_BYTES,
}: {
  rider: string;
  since: number;
  collections: CollectionName[];
  data: PhoneData;
  cursor: number;
  epoch?: string;
  maxRecords?: number;
  maxBytes?: number;
}): { messages: PhoneDataMessage[]; skipped: number } {
  const type = since === 0 ? "snapshot" : "changes";
  type Item = { name: CollectionName; kind: "records" | "tombstones"; value: SyncRecord | SyncTombstone; size: number };
  const items: Item[] = [];
  let skipped = 0;
  for (const name of collections) {
    const rule = SYNC_COLLECTIONS[name];
    const batch = data[name];
    if (!rule || !batch) continue;
    for (const r of batch.records ?? []) {
      if (!(r.updatedAt > since)) continue;
      if (!validId(r.id) || !validTime(r.updatedAt) || !isPlainObject(r.data) || !isSecretFree(r.data)) { skipped++; continue; }
      if (rule.singleton && r.id !== "self") { skipped++; continue; }
      const value = { id: r.id, updatedAt: r.updatedAt, data: r.data };
      items.push({ name, kind: "records", value, size: utf8Length(JSON.stringify(value)) + 1 });
    }
    if (!rule.deletable) continue;
    for (const t of batch.tombstones ?? []) {
      if (!(t.deletedAt > since) || !validId(t.id) || !validTime(t.deletedAt)) continue;
      const value = { id: t.id, deletedAt: t.deletedAt };
      items.push({ name, kind: "tombstones", value, size: utf8Length(JSON.stringify(value)) + 1 });
    }
  }

  // room for the envelope and every collection's {"records":[],"tombstones":[]}
  const overhead = utf8Length(JSON.stringify({ type, rider, cursor: Number.MAX_SAFE_INTEGER, more: true, collections: {}, ...(epoch ? { epoch } : {}) }))
    + Object.keys(SYNC_COLLECTIONS).reduce((n, c) => n + c.length + 40, 0);
  const messages: PhoneDataMessage[] = [];
  let current: PhoneDataMessage | null = null;
  let count = 0;
  let bytes = 0;
  const open = () => {
    current = { type, rider, cursor: since, collections: {}, more: true, ...(epoch ? { epoch } : {}) };
    messages.push(current);
    count = 0;
    bytes = overhead;
  };
  for (const item of items) {
    if (overhead + item.size > maxBytes) { skipped++; continue; }
    if (!current || count + 1 > maxRecords || bytes + item.size > maxBytes) open();
    const batch = (current!.collections[item.name] ??= { records: [], tombstones: [] });
    (batch[item.kind] as Array<SyncRecord | SyncTombstone>).push(item.value);
    count++;
    bytes += item.size;
  }
  if (!messages.length) open();
  const last = messages[messages.length - 1]!;
  delete last.more;
  last.cursor = Math.max(since, cursor);
  for (const m of messages) assertNoSecrets(m);
  return { messages, skipped };
}

export interface PhoneDataSource {
  /** reads (never writes) the rider's data, with the phone's cursor and sync epoch */
  collect(collections: CollectionName[]): Promise<{ data: PhoneData; cursor: number; epoch?: string }>;
  /**
   * A ride's file, read only: its bytes, or null when the phone has none
   * for a current ride (never recorded here, removed, or the ride deleted).
   */
  rideFile?(ride: string): Promise<Uint8Array | null>;
}

/** One decision at the gate, for the phone's log: never contents, ids or keys. */
export interface GateDecision {
  action: "change" | "file" | "access";
  collection: string;
  op: string;
  code: string;            // "ok" or why not
}

/** What the rider lets this computer do, and where its changes go. */
export interface WriteGate {
  /** the grant as it is stored now; null once revoked or gone. Read for every message. */
  grant(): DeviceGrant | null;
  /**
   * Stores a change that passed the gate. `allowed` says whether it still
   * may: call it right before writing, the rider may have revoked meanwhile.
   */
  apply?(write: DeviceWrite, allowed: () => boolean): Promise<{ ok: true } | { ok: false; code: WriteCode; reason?: string }>;
  /** before a file is sent: wanted, already here, or why not */
  wantsFile?(file: { ride: string; sha256: string; size: number }): Promise<"send" | "have" | BlobErrorCode>;
  /** a whole, checked file */
  storeFile?(file: { ride: string; sha256: string; bytes: Uint8Array }, allowed: () => boolean): Promise<void>;
  log?(decision: GateDecision): void;
}

/**
 * The phone side of the sync, after the rider tapped Allow or the computer
 * signed in. It accepts the read requests computerRequest allows and, with a
 * gate, changes the grant covers; anything else ends the connection with
 * not-allowed. Returns the sealed frames to send.
 */
export function createPhoneSyncResponder({
  channel,
  rider,
  source,
  maxRecords,
  maxBytes,
  fileChunkBytes,
  fileMaxBytes = BLOB_MAX_BYTES,
  gate,
}: {
  channel: SecureChannel;
  rider: string;
  source: PhoneDataSource;
  maxRecords?: number;
  maxBytes?: number;
  fileChunkBytes?: number;
  fileMaxBytes?: number;
  gate?: WriteGate;
}) {
  let done = false;
  let sent = 0;
  let filesSent = 0;
  /** the file the computer is sending */
  let upload: { ride: string; sha256: string; asm: ReturnType<typeof createBlobAssembler> } | null = null;
  /** a refused file whose remaining parts may still arrive */
  let draining: string | null = null;

  /** one ride's file, sealed a chunk at a time as the caller sends it */
  function* sealFile(ride: string, bytes: Uint8Array): Generator<SealedFrame, void, void> {
    const messages = blobMessages({ ride, bytes, chunkBytes: fileChunkBytes, maxBytes: fileMaxBytes });
    for (;;) {
      let next: IteratorResult<unknown, void>;
      try {
        next = messages.next();
      } catch (err) {
        if (!channel.closed) yield channel.seal(blobErrorMessage(ride, blobFailure(err).code));
        return;
      }
      if (next.done || channel.closed) return;
      yield channel.seal(next.value);
    }
  }

  /** the answer to one blob-req: the file in chunks, or one blob-error */
  async function fileAnswer(req: BlobRequest): Promise<{ frames: Iterable<SealedFrame>; file: { ride: string; bytes: number; code?: BlobErrorCode } }> {
    const refuse = (code: BlobErrorCode) => ({ frames: [channel.seal(blobErrorMessage(req.ride, code))], file: { ride: req.ride, bytes: 0, code } });
    let bytes: Uint8Array | null = null;
    try {
      bytes = source.rideFile ? await source.rideFile(req.ride) : null;
    } catch {
      bytes = null;   // unreadable here is the same as not here, for the computer
    }
    if (channel.closed) return { frames: [], file: { ride: req.ride, bytes: 0, code: "not-allowed" } };
    if (!(bytes instanceof Uint8Array)) return refuse("not-found");
    if (bytes.length > fileMaxBytes) return refuse("too-large");
    // asked for a particular file, and this ride's file is another one now
    if (req.sha256 !== undefined && sha256Hex(bytes) !== req.sha256) return refuse("not-found");
    filesSent++;
    return { frames: sealFile(req.ride, bytes), file: { ride: req.ride, bytes: bytes.length } };
  }

  /** the computer's error, sealed if the channel still works */
  const refusal = (code: PairingErrorCode): SealedFrame[] => {
    if (channel.closed) return [];
    try {
      const f = channel.seal({ type: "error", code });
      return [f];
    } finally {
      channel.close();
    }
  };

  // --- what the computer sends (only with a gate) ---

  const note = (action: GateDecision["action"], collection: string, op: string, code: string) => {
    try { gate?.log?.({ action, collection, op, code }); } catch { /* the log never decides */ }
  };
  const may = (g: DeviceGrant | null, verb: RelayVerb, target?: { collection?: string; op?: "put" | "delete" }) =>
    authorizeDevice(new Map(g ? [[g.device, g]] : []), g?.device ?? "", verb, target);
  const answer = (msg: unknown) => ({ frames: channel.closed ? [] : [channel.seal(msg)], close: channel.closed });
  const end = (code: PairingErrorCode) => {
    done = true;
    return { frames: refusal(code), close: true };
  };

  async function change(value: unknown, g: DeviceGrant) {
    const id = isPlainObject(value) && typeof value.id === "string" && /^[0-9a-f]{64}$/.test(value.id) ? value.id : null;
    if (!id) return end("bad-message");
    const write = readWriteEvent(value);
    const refuse = (code: WriteCode, reason: string) => {
      note("change", write?.collection ?? "?", write?.op ?? "?", code);
      return answer(okMessage(id, code, reason));
    };
    if (!write || write.device !== g.device) return refuse("invalid", "not a change by this computer");
    if (write.grant !== g.id) return refuse("revoked", "from an earlier pairing");
    const target = { collection: write.collection, op: write.op };
    if (!may(g, "EVENT", target).ok) return refuse("restricted", "not allowed on the phone");
    if (!isSecretFree(write.data) || !isSecretFree(write.id)) return refuse("invalid", "looks like it carries a key");
    if (!gate?.apply) return refuse("error", "this phone can't store changes yet");
    const allowed = () => !channel.closed && may(gate.grant(), "EVENT", target).ok;
    let r: Awaited<ReturnType<NonNullable<WriteGate["apply"]>>>;
    try {
      r = await gate.apply(write, allowed);
    } catch {
      r = { ok: false, code: "error", reason: "couldn't be stored" };
    }
    if (r.ok === false) return refuse(r.code, r.reason ?? "");
    note("change", write.collection, write.op, "ok");
    return answer(okMessage(id));
  }

  async function fileIn(msg: Record<string, unknown>, g: DeviceGrant) {
    const ride = typeof msg.ride === "string" ? msg.ride : "?";
    const refuse = (code: BlobErrorCode) => {
      upload = null;
      draining = ride;
      note("file", "rides", "put", code);
      return answer(blobErrorMessage(ride, code));
    };
    const allowed = () => !channel.closed && may(gate!.grant(), "BLOB_PUT").ok;
    if (msg.type === "blob-put") {
      if (upload) return refuse("bad-message");   // one at a time
      const put = readBlobPut(msg);
      if (!put || put.device !== g.device || put.grant !== g.id) return refuse("not-allowed");
      if (!may(g, "BLOB_PUT").ok) return refuse("restricted");
      if (!isSecretFree(put.ride)) return refuse("not-allowed");
      if (put.size > fileMaxBytes) return refuse("too-large");
      if (!gate?.storeFile) return refuse("error");
      let wanted: "send" | "have" | BlobErrorCode;
      try {
        wanted = gate.wantsFile ? await gate.wantsFile({ ride: put.ride, sha256: put.sha256, size: put.size }) : "send";
      } catch {
        wanted = "error";
      }
      if (wanted === "have") return answer({ type: "blob-stored", ride: put.ride, sha256: put.sha256 });
      if (wanted !== "send") return refuse(wanted);
      draining = null;
      upload = { ride: put.ride, sha256: put.sha256, asm: createBlobAssembler({ ride: put.ride, sha256: put.sha256, maxBytes: Math.min(put.size, fileMaxBytes) }) };
      return answer({ type: "blob-ready", ride: put.ride, sha256: put.sha256 });
    }
    // a part, or the end
    if (!upload) {
      if (draining === null || draining !== ride) return end("bad-message");
      if (msg.type === "blob-end") draining = null;
      return { frames: [], close: false };
    }
    if (!allowed()) return refuse("restricted");
    try {
      const step = upload.asm.accept(msg);
      if (!step.done) return { frames: [], close: false };
      const file = { ride: step.ride, sha256: step.sha256, bytes: step.bytes };
      upload = null;
      await gate!.storeFile!(file, allowed);
      note("file", "rides", "put", "ok");
      return answer({ type: "blob-stored", ride: file.ride, sha256: file.sha256 });
    } catch (err) {
      const ended = msg.type === "blob-end";
      const r = refuse(err instanceof BlobError ? err.code : "error");
      if (ended) draining = null;
      return r;
    }
  }

  return {
    get done() { return done; },
    get recordsSent() { return sent; },
    get filesSent() { return filesSent; },
    /**
     * One frame from the computer. `close: true` means: send `frames`, then
     * hang up. A file's frames are sealed lazily, one per step of the
     * iteration: send each before taking the next.
     */
    async handle(frame: unknown): Promise<{
      frames: Iterable<SealedFrame>;
      close: boolean;
      summary?: Record<string, number>;
      skipped?: number;
      file?: { ride: string; bytes: number; code?: BlobErrorCode };
    }> {
      if (done) return { frames: [], close: true };
      let req: ComputerMessage | BlobRequest;
      let granted: DeviceGrant | null = null;
      try {
        const msg = channel.open(frame as SealedFrame);
        if (gate) {
          granted = gate.grant();
          if (!granted) {
            note("access", "", "", "revoked");
            return end("revoked");
          }
          if (Array.isArray(msg) && msg.length === 2 && msg[0] === "EVENT") return await change(msg[1], granted);
          if (isPlainObject(msg) && ["blob-put", "blob-chunk", "blob-end"].includes(String(msg.type))) return await fileIn(msg, granted);
        }
        req = isPlainObject(msg) && msg.type === "blob-req" ? blobRequest(msg) : computerRequest(msg);
      } catch (err) {
        done = true;
        const code: PairingErrorCode = err instanceof PairingError ? err.code
          : err instanceof BlobError && err.code === "not-allowed" ? "not-allowed" : "bad-message";
        // a broken channel can't carry an answer; a bad request gets one
        return { frames: channel.closed ? [] : refusal(code), close: true };
      }
      if (req.type === "close") {
        done = true;
        channel.close();
        return { frames: [], close: true };
      }
      if (req.type === "blob-req") {
        const file = await fileAnswer(req);
        return { ...file, close: channel.closed };
      }
      const collections = req.collections.filter((collection) => (gate ? may(granted, "REQ", { collection }).ok : collection !== "wellness"));
      const { data, cursor, epoch } = await source.collect(collections);
      // reading takes a moment: the rider may have revoked meanwhile
      if (channel.closed) { done = true; return { frames: [], close: true }; }
      if (gate && !gate.grant()) return end("revoked");
      // a position from another epoch (this phone's data was reset since) means nothing: everything
      const since = req.epoch !== undefined && req.epoch !== epoch ? 0 : req.since;
      const { messages, skipped } = buildPhoneMessages({ rider, since, collections, data, cursor, epoch: validEpoch(epoch) ? epoch : undefined, maxRecords, maxBytes });
      const summary: Record<string, number> = {};
      for (const m of messages) {
        for (const [name, b] of Object.entries(m.collections)) {
          summary[name] = (summary[name] ?? 0) + (b?.records.length ?? 0);
          sent += b?.records.length ?? 0;
        }
      }
      return { frames: messages.map((m) => channel.seal(m)), close: false, summary, skipped };
    },
  };
}

// ---------- failures, for the screens ----------

export type SyncFailureCode = PairingErrorCode | "connection-lost" | "unknown";

/** Any thrown value as one of the codes the screens explain. */
export function syncFailure(err: unknown): { code: SyncFailureCode; message: string } {
  if (err instanceof PairingError) return { code: err.code, message: err.message };
  const message = err instanceof Error ? err.message : String(err);
  return { code: "unknown", message };
}
