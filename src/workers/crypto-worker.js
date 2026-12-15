// @ts-check
import { decryptSecretKey, encryptSecretKey } from '../daft-protocol/nip49.js';
import { fitToSamples, readRide } from '../training/fit-records.js';
import { ridePreview } from '../training/ride-preview.js';

self.addEventListener('message', (event) => {
  const msg = event.data;
  if (!msg || typeof msg !== 'object') return;
  const { id, op } = msg;
  try {
    let result;
    if (op === 'nip49:encrypt') {
      const secretKey = msg.secretKey instanceof Uint8Array ? msg.secretKey : new Uint8Array(msg.secretKey);
      result = encryptSecretKey(secretKey, msg.password, msg.logN);
    } else if (op === 'nip49:decrypt') {
      result = decryptSecretKey(msg.ncryptsec, msg.password, msg.maxLogN !== undefined ? { maxLogN: msg.maxLogN } : undefined);
    } else if (op === 'fit:toSamples') {
      const bytes = msg.bytes instanceof Uint8Array ? msg.bytes : new Uint8Array(msg.bytes);
      const view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);
      result = fitToSamples(view);
    } else if (op === 'fit:preview') {
      const bytes = msg.bytes instanceof Uint8Array ? msg.bytes : new Uint8Array(msg.bytes);
      result = ridePreview(readRide(new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength)).samples);
    } else {
      throw new Error(`Unknown crypto-worker op: ${String(op)}`);
    }
    self.postMessage({ id, ok: true, result });
  } catch (err) {
    const e = /** @type {any} */ (err);
    self.postMessage({
      id,
      ok: false,
      error: {
        name: e?.name || 'Error',
        code: e?.code ?? null,
        message: e instanceof Error ? e.message : String(e),
      },
    });
  }
});
