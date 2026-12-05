// SPIKE (Phase 4 Batch 0): .fit bytes -> SHA-256 -> chunks over a real
// pairing v2 channel -> reassembled and verified on the other side.
//
//   npx tsx spikes/phase4/fit-blob.spike.mjs [path/to/ride.fit]
//
// Without a path it uses synthetic rides of typical and worst-case sizes.
// It measures what each sealed chunk costs against the three ceilings a
// frame meets on its way: the channel (ct <= 4 MiB), Android's PhoneLink
// (frame text <= 4 MiB + 1 KiB) and Electron's transport (<= 5 MiB).

import { readFileSync } from 'node:fs';
import { randomFillSync } from 'node:crypto';
import { sha256 } from '@noble/hashes/sha2.js';
import { bytesToHex, randomBytes } from '@noble/hashes/utils.js';
import { createSecureChannel, toBase64Url, fromBase64Url, PAIRING_V2_MAX_FRAME_BYTES } from '../../src/daft-protocol/pairing-v2.ts';
import { SYNC_MAX_MESSAGE_BYTES } from '../../src/daft-protocol/device-sync.ts';

const MiB = 1024 * 1024;
const bigRandom = (n) => randomFillSync(new Uint8Array(n));   // noble's randomBytes stops at 64 KiB
const ANDROID_MAX_FRAME = 4 * MiB + 1024;   // PhoneLinkPlugin.MAX_FRAME_BYTES
const ELECTRON_MAX_FRAME = 5 * MiB;         // pairing-transport.cjs MAX_FRAME

function pair() {
    const a = randomBytes(32), b = randomBytes(32), th = randomBytes(32);
    return { phone: createSecureChannel(a, b, th), computer: createSecureChannel(b, a, th) };
}

function transfer(bytes, chunkBytes) {
    const before = bytesToHex(sha256(bytes));
    const copy = bytes.slice();                       // to prove the source isn't touched
    const { phone, computer } = pair();
    const t0 = performance.now();
    const sha = bytesToHex(sha256(bytes));
    const tHash = performance.now() - t0;

    let maxCt = 0, maxFrame = 0, frames = 0;
    const parts = [];
    const t1 = performance.now();
    for (let off = 0, i = 0; off < bytes.length || i === 0; off += chunkBytes, i++) {
        const chunk = bytes.subarray(off, Math.min(off + chunkBytes, bytes.length));
        const frame = phone.seal({ type: 'blob-chunk', sha256: sha, index: i, data: toBase64Url(chunk) });
        const text = JSON.stringify(frame);
        maxCt = Math.max(maxCt, frame.ct.length);
        maxFrame = Math.max(maxFrame, text.length);
        frames++;
        const msg = computer.open(JSON.parse(text));
        parts.push(fromBase64Url(msg.data));
        if (chunk.length === 0) break;
    }
    const total = parts.reduce((n, p) => n + p.length, 0);
    const out = new Uint8Array(total);
    let o = 0;
    for (const p of parts) { out.set(p, o); o += p.length; }
    const ok = bytesToHex(sha256(out)) === sha;
    const tMove = performance.now() - t1;
    const untouched = bytesToHex(sha256(bytes)) === before && bytes.every((v, i) => v === copy[i]);
    return { sha, ok, untouched, frames, maxCt, maxFrame, tHash, tMove };
}

const fmt = (n) => (n >= MiB ? `${(n / MiB).toFixed(2)} MiB` : `${(n / 1024).toFixed(0)} KiB`);

// the largest raw chunk whose sealed frame still fits every ceiling
function largestChunk() {
    let lo = 1, hi = 4 * MiB;
    const { phone } = pair();
    while (lo < hi) {
        const mid = Math.ceil((lo + hi) / 2);
        const f = phone.seal({ type: 'blob-chunk', sha256: 'f'.repeat(64), index: 1e6, data: toBase64Url(new Uint8Array(mid)) });
        const fits = f.ct.length <= PAIRING_V2_MAX_FRAME_BYTES && JSON.stringify(f).length <= ANDROID_MAX_FRAME;
        if (fits) lo = mid; else hi = mid - 1;
    }
    return lo;
}

const samples = process.argv[2]
    ? [[process.argv[2], new Uint8Array(readFileSync(process.argv[2]))]]
    : [
        ['empty', new Uint8Array(0)],
        ['1 h ride (~150 KiB)', bigRandom(150 * 1024)],
        ['5 h ride + extras (~1.2 MiB)', bigRandom(Math.round(1.2 * MiB))],
        ['exactly 512 KiB', bigRandom(512 * 1024)],
        ['512 KiB + 1', bigRandom(512 * 1024 + 1)],
        ['32 MiB (cap)', bigRandom(32 * MiB)],
    ];

console.log(`channel ct ceiling ${fmt(PAIRING_V2_MAX_FRAME_BYTES)}, sync message ceiling ${fmt(SYNC_MAX_MESSAGE_BYTES)}, Android frame ${fmt(ANDROID_MAX_FRAME)}, Electron frame ${fmt(ELECTRON_MAX_FRAME)}`);
console.log(`largest raw chunk that fits every ceiling: ${fmt(largestChunk())}`);
for (const chunk of [256 * 1024, 512 * 1024, 2 * MiB]) {
    console.log(`\n-- chunk ${fmt(chunk)}`);
    for (const [name, bytes] of samples) {
        const r = transfer(bytes, chunk);
        const within = r.maxCt <= PAIRING_V2_MAX_FRAME_BYTES && r.maxFrame <= ANDROID_MAX_FRAME && r.maxFrame <= ELECTRON_MAX_FRAME;
        console.log(`${name.padEnd(30)} frames ${String(r.frames).padStart(3)}  largest frame ${fmt(r.maxFrame).padStart(9)}  within limits ${within}  sha ok ${r.ok}  source untouched ${r.untouched}  hash ${r.tHash.toFixed(1)} ms  seal+open ${r.tMove.toFixed(0)} ms`);
    }
}

// a flipped bit in a chunk: the channel refuses it (tampered) before any hash check
{
    const { phone, computer } = pair();
    const f = phone.seal({ type: 'blob-chunk', index: 0, data: toBase64Url(randomBytes(1024)) });
    const ct = f.ct.slice(0, 10) + (f.ct[10] === 'A' ? 'B' : 'A') + f.ct.slice(11);
    try { computer.open({ seq: f.seq, ct }); console.log('\ntampered frame: ACCEPTED (unexpected)'); } catch (e) { console.log(`\ntampered frame: refused (${e.code}), channel closed ${computer.closed}`); }
}
