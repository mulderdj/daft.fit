// @ts-check
//
// A Challenge Studio bundle (Slice 3): what a paired computer asks the phone
// to publish in one go, after one yes on the phone. Up to 13 challenges in
// order (a quest's stages before the quest), the circles to post the last one
// to with a note, and the files they point at (a segment's line, a long
// workout's steps), sent inline.
//
// The computer builds it (studioBundle), the phone checks it before it waits
// for the rider (checkStudioBundle) and again before signing. Nothing in it is
// secret: challenge definitions are public once signed.

import { sha256 } from '@noble/hashes/sha2.js';
import { bytesToHex } from '@noble/hashes/utils.js';
import { buildChallengeV2Template } from '../daft-protocol/challenges.js';
import { assertNoSecrets } from '../daft-protocol/device-sync.js';

const HEX32 = /^[0-9a-f]{32}$/;
const HEX64 = /^[0-9a-f]{64}$/;
const MAX_DEFINITIONS = 13;
const MAX_CIRCLES = 8;
const NOTE_MAX = 1000;
/** files travel inline in the request; more than this is refused, not cut */
const ASSETS_MAX_BYTES = 256 * 1024;
const INPUT_KEYS = new Set(['id', 'title', 'description', 'sport', 'emblem', 'spec', 'blob']);

/** @param {Uint8Array} bytes */
function toBase64(bytes) {
  let bin = '';
  for (let i = 0; i < bytes.length; i += 0x8000) bin += String.fromCharCode(...bytes.subarray(i, i + 0x8000));
  return btoa(bin);
}
/** @param {string} b64 */
function fromBase64(b64) {
  const bin = atob(b64);
  const out = new Uint8Array(bin.length);
  for (let i = 0; i < bin.length; i++) out[i] = bin.charCodeAt(i);
  return out;
}

/**
 * What the computer sends: one challenge (and its file), to some circles.
 * @param {{input: Record<string, any>, assetBytes?: Uint8Array | null, circles?: string[], noteText?: string}} o
 */
function studioBundle({ input, assetBytes = null, circles = [], noteText = '' }) {
  /** @type {Array<{sha256: string, kind: string, base64: string}>} */
  const assets = [];
  let def = { ...input };
  delete def.blob;
  if (assetBytes) {
    const hash = bytesToHex(sha256(assetBytes));
    const kind = input.spec?.block?.kind === 'segment' ? 'segment' : 'workout';
    def = { ...def, blob: { sha256: hash, kind } };
    assets.push({ sha256: hash, kind, base64: toBase64(assetBytes) });
  }
  const bundleId = Array.from(globalThis.crypto.getRandomValues(new Uint8Array(16)), (b) => b.toString(16).padStart(2, '0')).join('');
  const bundle = { bundleId, definitions: [def], circles: [...circles], noteText, assets };
  checkStudioBundle(bundle);
  return bundle;
}

/**
 * Checks a bundle and unpacks its files; throws when anything is off.
 * @param {any} b
 * @returns {{bundleId: string, definitions: Record<string, any>[], circles: string[], noteText: string, assets: Map<string, Uint8Array>}}
 */
function checkStudioBundle(b) {
  const bad = (/** @type {string} */ why) => { throw new Error(`Not a Studio bundle: ${why}`); };
  if (!b || typeof b !== 'object' || Array.isArray(b)) bad('shape');
  const keys = Object.keys(b).sort().join(',');
  if (keys !== 'assets,bundleId,circles,definitions,noteText') bad('fields');
  if (!HEX32.test(b.bundleId)) bad('id');
  if (!Array.isArray(b.definitions) || b.definitions.length < 1 || b.definitions.length > MAX_DEFINITIONS) bad('definitions');
  if (!Array.isArray(b.circles) || b.circles.length > MAX_CIRCLES || b.circles.some((/** @type {any} */ c) => !HEX32.test(c))) bad('circles');
  if (typeof b.noteText !== 'string' || b.noteText.length > NOTE_MAX) bad('note');
  if (!Array.isArray(b.assets) || b.assets.length > MAX_DEFINITIONS) bad('files');
  /** @type {Map<string, Uint8Array>} */
  const assets = new Map();
  let total = 0;
  for (const a of b.assets) {
    if (!a || typeof a !== 'object' || Object.keys(a).sort().join(',') !== 'base64,kind,sha256') bad('file');
    if (!HEX64.test(a.sha256) || (a.kind !== 'segment' && a.kind !== 'workout') || typeof a.base64 !== 'string') bad('file');
    let bytes;
    try { bytes = fromBase64(a.base64); } catch { return bad('file'); }
    total += bytes.length;
    if (total > ASSETS_MAX_BYTES) bad('files too large');
    if (bytesToHex(sha256(bytes)) !== a.sha256) bad('file does not match');
    assets.set(a.sha256, bytes);
  }
  const ids = new Set();
  for (const d of b.definitions) {
    if (!d || typeof d !== 'object' || Array.isArray(d) || Object.keys(d).some((k) => !INPUT_KEYS.has(k))) bad('definition');
    if (ids.has(d.id)) bad('same challenge twice');
    ids.add(d.id);
    try { buildChallengeV2Template(/** @type {any} */ (d), 1); } catch (err) { bad(err instanceof Error ? err.message : 'definition'); }
    if (d.blob && !assets.has(d.blob.sha256)) bad('missing file');
  }
  assertNoSecrets(b.definitions);
  return { bundleId: b.bundleId, definitions: b.definitions, circles: b.circles, noteText: b.noteText, assets };
}

/** One line for the phone's card: the main challenge, how many stages, where. @param {any} b */
function bundleSummary(b) {
  const defs = Array.isArray(b?.definitions) ? b.definitions : [];
  const main = defs[defs.length - 1] ?? {};
  const block = main.spec?.block;
  return {
    title: String(main.title ?? ''),
    stages: block?.kind === 'quest' ? block.parts.length : 0,
    extra: Math.max(0, defs.length - 1),
    circles: Array.isArray(b?.circles) ? b.circles : [],
  };
}

export { studioBundle, checkStudioBundle, bundleSummary, ASSETS_MAX_BYTES };
