// @ts-check
//
// Async offload client for heavy NIP-49 scrypt encryption/decryption and .fit
// binary decoding. Uses a short-lived Web Worker on browsers/WebViews (calling
// worker.terminate() in finally to release scrypt RAM immediately) and falls back
// inline in Node/Jest or environments without module workers.
//

import { decryptSecretKey, encryptSecretKey, Nip49Error } from '../daft-protocol/nip49.js';
import { fitToSamples, readRide } from '../training/fit-records.js';
import { ridePreview } from '../training/ride-preview.js';
import { spawnCryptoWorker } from './spawn-crypto-worker.js';

let nextId = 1;

/**
 * @template T
 * @param {string} op
 * @param {Record<string, any>} payload
 * @param {Transferable[]} transfer
 * @param {() => T} inlineFallback
 * @returns {Promise<T>}
 */
function runWorkerOrInline(op, payload, transfer, inlineFallback) {
  const worker = spawnCryptoWorker();
  if (!worker) {
    return Promise.resolve().then(inlineFallback);
  }
  const id = nextId++;
  return new Promise((resolve, reject) => {
    let settled = false;
    const cleanup = () => {
      worker.removeEventListener('message', onMessage);
      worker.removeEventListener('error', onError);
      try { worker.terminate(); } catch { /* ignore */ }
    };
    /** @param {MessageEvent} ev */
    const onMessage = (ev) => {
      const data = ev.data;
      if (!data || data.id !== id || settled) return;
      settled = true;
      cleanup();
      if (data.ok) {
        resolve(data.result);
        return;
      }
      const err = data.error;
      if (err?.name === 'Nip49Error' && err?.code) {
        reject(new Nip49Error(err.code, String(err.message ?? 'NIP-49 error')));
        return;
      }
      reject(new Error(String(err?.message ?? 'Crypto worker failed')));
    };
    /** @param {ErrorEvent} ev */
    const onError = (ev) => {
      if (settled) return;
      settled = true;
      cleanup();
      reject(new Error(ev?.message || 'Crypto worker failed'));
    };
    worker.addEventListener('message', onMessage);
    worker.addEventListener('error', onError);
    try {
      worker.postMessage({ id, op, ...payload }, transfer);
    } catch (err) {
      if (!settled) {
        settled = true;
        cleanup();
        reject(err);
      }
    }
  });
}

/**
 * @param {Uint8Array} secretKey
 * @param {string} password
 * @param {number} [logN]
 * @returns {Promise<string>}
 */
export function encryptSecretKeyAsync(secretKey, password, logN) {
  const copy = secretKey instanceof Uint8Array ? new Uint8Array(secretKey) : secretKey;
  return runWorkerOrInline(
    'nip49:encrypt',
    { secretKey: copy, password, logN },
    [],
    () => encryptSecretKey(secretKey, password, logN),
  );
}

/**
 * @param {string} ncryptsec
 * @param {string} password
 * @param {{maxLogN?: number}} [options]
 * @returns {Promise<import('../daft-protocol/nip49.js').DecryptedIdentity>}
 */
export function decryptSecretKeyAsync(ncryptsec, password, options) {
  const maxLogN = options?.maxLogN;
  return runWorkerOrInline(
    'nip49:decrypt',
    { ncryptsec, password, maxLogN },
    [],
    () => decryptSecretKey(ncryptsec, password, options),
  ).then((res) => ({
    secretKey: res.secretKey instanceof Uint8Array ? res.secretKey : new Uint8Array(res.secretKey),
    pubkey: res.pubkey,
  }));
}

/**
 * @param {DataView} view
 * @returns {Promise<ReturnType<typeof fitToSamples>>}
 */
export function fitToSamplesAsync(view) {
  const bytes = new Uint8Array(view.buffer, view.byteOffset, view.byteLength).slice();
  return runWorkerOrInline(
    'fit:toSamples',
    { bytes },
    [bytes.buffer],
    () => fitToSamples(view),
  );
}

/**
 * A ride's thumbnail (ride-preview.js) from its .fit file, read off the main thread.
 * @param {DataView} view
 * @returns {Promise<ReturnType<typeof ridePreview>>}
 */
export function ridePreviewAsync(view) {
  const bytes = new Uint8Array(view.buffer, view.byteOffset, view.byteLength).slice();
  return runWorkerOrInline(
    'fit:preview',
    { bytes },
    [bytes.buffer],
    () => ridePreview(readRide(view).samples),
  );
}
