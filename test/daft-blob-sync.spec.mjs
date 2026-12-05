import test from 'node:test';
import assert from 'node:assert/strict';
import { randomFillSync } from 'node:crypto';
import { randomBytes } from '@noble/hashes/utils.js';
import { createSecureChannel, PAIRING_V2_MAX_FRAME_BYTES } from '../src/daft-protocol/pairing-v2.js';
import {
  BLOB_CHUNK_BYTES,
  BLOB_MAX_BYTES,
  BLOB_MAX_CHUNK_BYTES,
  BlobError,
  blobErrorMessage,
  blobFailure,
  blobMessages,
  blobRequest,
  createBlobAssembler,
  sha256Hex,
  validateBlobMessage,
} from '../src/daft-protocol/blob-sync.js';

const bytesOf = (n) => randomFillSync(new Uint8Array(n));
const RIDE = 'ride-2026-12-05';

function code(fn) {
  try { fn(); } catch (err) { return err instanceof BlobError ? err.code : `not a BlobError: ${err}`; }
  return 'no error';
}

/** every message for a file, through JSON as on the wire */
const wire = (opts) => [...blobMessages(opts)].map((m) => JSON.parse(JSON.stringify(m)));

function receive(messages, opts = {}) {
  const a = createBlobAssembler({ ride: RIDE, ...opts });
  let last;
  for (const m of messages) last = a.accept(m);
  return last;
}

test('sha256Hex matches the known digest and leaves the bytes alone', () => {
  assert.equal(sha256Hex(new TextEncoder().encode('abc')), 'ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad');
  const bytes = bytesOf(4096);
  const copy = bytes.slice();
  sha256Hex(bytes);
  [...blobMessages({ ride: RIDE, bytes })];
  assert.deepEqual(bytes, copy);
});

test('a file splits into chunks of the chosen size and comes back whole', () => {
  for (const size of [1, 1000, BLOB_CHUNK_BYTES - 1, BLOB_CHUNK_BYTES, BLOB_CHUNK_BYTES + 1, 3 * BLOB_CHUNK_BYTES + 7]) {
    const bytes = bytesOf(size);
    const msgs = wire({ ride: RIDE, bytes });
    const chunks = msgs.filter((m) => m.type === 'blob-chunk');
    assert.equal(chunks.length, Math.ceil(size / BLOB_CHUNK_BYTES), `chunks for ${size}`);
    assert.deepEqual(chunks.map((c) => c.index), chunks.map((_, i) => i));
    const end = msgs.at(-1);
    assert.deepEqual(end, { type: 'blob-end', ride: RIDE, sha256: sha256Hex(bytes), size, chunks: chunks.length });
    const out = receive(msgs, { sha256: sha256Hex(bytes) });
    assert.equal(out.done, true);
    assert.deepEqual(out.bytes, bytes);
    assert.equal(out.sha256, sha256Hex(bytes));
  }
});

test('an empty file is a blob-end with no chunks', () => {
  const msgs = wire({ ride: RIDE, bytes: new Uint8Array(0) });
  assert.deepEqual(msgs.map((m) => m.type), ['blob-end']);
  assert.equal(receive(msgs).bytes.length, 0);
});

test('every sealed chunk fits the pairing v2 frame, even at the largest chunk size', () => {
  const a = randomBytes(32), b = randomBytes(32), th = randomBytes(32);
  const phone = createSecureChannel(a, b, th);
  const computer = createSecureChannel(b, a, th);
  const bytes = bytesOf(BLOB_MAX_CHUNK_BYTES * 2 + 5);
  const asm = createBlobAssembler({ ride: RIDE });
  let out;
  for (const m of blobMessages({ ride: RIDE, bytes, chunkBytes: BLOB_MAX_CHUNK_BYTES })) {
    const frame = phone.seal(m);
    assert.ok(frame.ct.length <= PAIRING_V2_MAX_FRAME_BYTES, `frame ${frame.ct.length} bytes`);
    out = asm.accept(computer.open(JSON.parse(JSON.stringify(frame))));
  }
  assert.deepEqual(out.bytes, bytes);
});

test('size caps: the phone refuses to send, the computer refuses to receive', () => {
  assert.equal(code(() => [...blobMessages({ ride: RIDE, bytes: new Uint8Array(BLOB_MAX_BYTES + 1) })]), 'too-large');
  assert.equal(code(() => [...blobMessages({ ride: RIDE, bytes: bytesOf(11), maxBytes: 10 })]), 'too-large');
  assert.equal(code(() => [...blobMessages({ ride: RIDE, bytes: bytesOf(10), chunkBytes: BLOB_MAX_CHUNK_BYTES + 1 })]), 'bad-message');

  // declared over the computer's cap
  const msgs = wire({ ride: RIDE, bytes: bytesOf(100), chunkBytes: 40 });
  assert.equal(code(() => receive(msgs, { maxBytes: 99 })), 'too-large');

  // a chunk carrying more than the file's declared size
  const lying = wire({ ride: RIDE, bytes: bytesOf(100), chunkBytes: 60 });
  lying[0].size = 50;
  for (const m of lying) m.size = 50;
  assert.equal(code(() => receive(lying)), 'too-large');

  // a single chunk bigger than any sender may send, refused before decoding
  const huge = { ...wire({ ride: RIDE, bytes: bytesOf(10) })[0], data: 'A'.repeat(Math.ceil(BLOB_MAX_CHUNK_BYTES * 4 / 3) + 4) };
  assert.equal(code(() => validateBlobMessage(huge)), 'too-large');
});

test('hash mismatches are refused', () => {
  const bytes = bytesOf(2000);
  const msgs = wire({ ride: RIDE, bytes, chunkBytes: 500 });

  // asked for one file, the phone has another
  assert.equal(code(() => receive(msgs, { sha256: sha256Hex(bytesOf(10)) })), 'hash-mismatch');

  // a chunk whose bytes were swapped (same length, valid base64url)
  const swapped = msgs.map((m) => ({ ...m }));
  swapped[1].data = wire({ ride: RIDE, bytes: bytesOf(2000), chunkBytes: 500 })[1].data;
  assert.equal(code(() => receive(swapped)), 'hash-mismatch');

  // the declared hash changes half-way
  const changed = msgs.map((m) => ({ ...m }));
  changed[2].sha256 = sha256Hex(bytesOf(4));
  assert.equal(code(() => receive(changed)), 'hash-mismatch');
});

test('missing, repeated and reordered chunks are refused', () => {
  const msgs = wire({ ride: RIDE, bytes: bytesOf(2000), chunkBytes: 500 });
  const [c0, c1, c2, c3, end] = msgs;
  assert.equal(code(() => receive([c0, c2])), 'out-of-order');
  assert.equal(code(() => receive([c0, c0])), 'out-of-order');
  assert.equal(code(() => receive([c1])), 'out-of-order');
  assert.equal(code(() => receive([c0, c1, c2, end])), 'out-of-order');
  assert.equal(receive([c0, c1, c2, c3, end]).done, true);
});

test('after a refusal the assembler takes nothing more', () => {
  const msgs = wire({ ride: RIDE, bytes: bytesOf(1000), chunkBytes: 500 });
  const a = createBlobAssembler({ ride: RIDE });
  assert.throws(() => a.accept(msgs[1]), BlobError);
  assert.equal(a.state, 'failed');
  assert.throws(() => a.accept(msgs[0]), BlobError);
});

test('typed errors from the phone end the transfer with their code', () => {
  for (const c of ['not-found', 'too-large', 'not-allowed', 'hash-mismatch']) {
    const err = JSON.parse(JSON.stringify(blobErrorMessage(RIDE, c)));
    assert.deepEqual(err, { type: 'blob-error', ride: RIDE, code: c });
    assert.equal(code(() => receive([err])), c);
  }
  // the phone couldn't tell which ride: still this request's answer
  assert.equal(code(() => receive([blobErrorMessage('', 'bad-message')])), 'bad-message');
  assert.equal(code(() => validateBlobMessage({ type: 'blob-error', ride: RIDE, code: 'gone-fishing' })), 'bad-message');
  assert.equal(code(() => blobErrorMessage(RIDE, 'gone-fishing')), 'bad-message');
  // an error about another ride is not this transfer's
  assert.equal(code(() => receive([blobErrorMessage('other-ride', 'not-found')])), 'bad-message');
});

test('messages for another ride, of an unknown type or malformed are refused', () => {
  const other = wire({ ride: 'other-ride', bytes: bytesOf(10) });
  assert.equal(code(() => receive(other)), 'bad-message');
  assert.equal(code(() => validateBlobMessage({ type: 'blob-put', ride: RIDE, sha256: 'a'.repeat(64), size: 1 })), 'bad-message');
  assert.equal(code(() => validateBlobMessage({ type: 'blob-chunk', ride: RIDE, sha256: 'A'.repeat(64), size: 1, index: 0, data: 'AA' })), 'bad-message');
  assert.equal(code(() => validateBlobMessage({ type: 'blob-chunk', ride: RIDE, sha256: 'a'.repeat(64), size: -1, index: 0, data: 'AA' })), 'bad-message');
  assert.equal(code(() => validateBlobMessage({ type: 'blob-chunk', ride: RIDE, sha256: 'a'.repeat(64), size: 1, index: 0.5, data: 'AA' })), 'bad-message');
  assert.equal(code(() => receive([{ type: 'blob-chunk', ride: RIDE, sha256: 'a'.repeat(64), size: 1, index: 0, data: '!!' }])), 'bad-message');
  assert.equal(code(() => validateBlobMessage([])), 'bad-message');
});

test('the computer may ask for a file by ride, optionally pinned to a hash', () => {
  assert.deepEqual(blobRequest({ type: 'blob-req', ride: RIDE }), { type: 'blob-req', ride: RIDE });
  const sha = sha256Hex(bytesOf(8));
  assert.deepEqual(blobRequest({ type: 'blob-req', ride: RIDE, sha256: sha, extra: 1 }), { type: 'blob-req', ride: RIDE, sha256: sha });
  assert.equal(code(() => blobRequest({ type: 'blob-req', ride: '' })), 'bad-message');
  assert.equal(code(() => blobRequest({ type: 'blob-req', ride: 'x'.repeat(129) })), 'bad-message');
  assert.equal(code(() => blobRequest({ type: 'blob-req', ride: RIDE, sha256: 'nope' })), 'bad-message');
  assert.equal(code(() => blobRequest({ type: 'blob-put', ride: RIDE })), 'bad-message');
});

test('assertNoSecrets guards every message both ways', () => {
  const nsec = 'nsec1' + 'q'.repeat(58);
  // a ride id that is a key is refused by the phone, the computer and the request check
  assert.equal(code(() => blobRequest({ type: 'blob-req', ride: nsec })), 'not-allowed');
  assert.equal(code(() => [...blobMessages({ ride: nsec, bytes: bytesOf(10) })]), 'not-allowed');
  const msg = wire({ ride: RIDE, bytes: bytesOf(10) })[0];
  assert.equal(code(() => validateBlobMessage({ ...msg, ride: nsec })), 'not-allowed');
  // chunk data that reads as a key
  assert.equal(code(() => validateBlobMessage({ ...msg, data: nsec })), 'not-allowed');
  // a field named like a key is refused, even one the protocol doesn't use
  assert.equal(code(() => validateBlobMessage({ ...msg, secretKey: 'x' })), 'not-allowed');
  assert.equal(code(() => blobRequest({ type: 'blob-req', ride: RIDE, nsec: 'x' })), 'not-allowed');
  // what does pass carries only the protocol's fields
  assert.deepEqual(Object.keys(validateBlobMessage({ ...msg, note: 'hi' })).sort(), ['data', 'index', 'ride', 'sha256', 'size', 'type']);
});

test('channel failures map onto blob codes', () => {
  const a = randomBytes(32), b = randomBytes(32), th = randomBytes(32);
  const phone = createSecureChannel(a, b, th);
  const computer = createSecureChannel(b, a, th);
  const frame = phone.seal([...blobMessages({ ride: RIDE, bytes: bytesOf(100) })][0]);
  const ct = frame.ct.slice(0, 20) + (frame.ct[20] === 'A' ? 'B' : 'A') + frame.ct.slice(21);
  let err;
  try { computer.open({ seq: frame.seq, ct }); } catch (e) { err = e; }
  assert.equal(blobFailure(err).code, 'tampered');
  assert.equal(computer.closed, true);
  assert.equal(blobFailure(new BlobError('not-found', 'x')).code, 'not-found');
  assert.equal(blobFailure(new Error('boom')).code, 'bad-message');
});
