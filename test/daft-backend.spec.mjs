import test from 'node:test';
import assert from 'node:assert/strict';
import { generateSecretKey, getPublicKey, verifyEvent } from 'nostr-tools/pure';
import { bytesToHex } from 'nostr-tools/utils';
import { createDaftBackendController } from '../src/daft-backend/backend.js';
import { renderQrSvg } from '../src/daft-backend/qr-code.js';

test('NIP-49 ncryptsec backup/restore round-trip', async () => {
  const backend = createDaftBackendController();
  const original = backend.identity.ensureIdentity();
  const backup = backend.identity.exportBackup('correct-horse-battery-staple', 16);
  assert.ok(backup.startsWith('ncryptsec1'));

  const fresh = createDaftBackendController();
  const restored = await fresh.identity.importBackup(backup, 'correct-horse-battery-staple');
  assert.equal(restored.pubkey, original.pubkey);
  assert.equal(bytesToHex(restored.secretKey), original.secretKeyHex);
});

test('the retired v1 QR login is gone: no module left that could copy the rider key', async () => {
  for (const mod of ['../src/daft-backend/pairing.js', '../src/daft-protocol/pairing.js', '../src/daft-protocol/pairing.ts']) {
    await assert.rejects(import(mod), /Cannot find|ERR_MODULE_NOT_FOUND/, mod);
  }
  // the QR encoder stays (the phone shows v2 links with it)
  assert.ok(renderQrSvg('daftfit://pair?v=2').startsWith('<svg'));
});

test('NIP-49 rejects extreme or unsupported logN in header before running scrypt', async () => {
  const { bech32 } = await import('@scure/base');
  const { decryptSecretKey, encryptSecretKey, MOBILE_MAX_NIP49_LOG_N, Nip49Error } = await import('../src/daft-protocol/nip49.js');

  const sk = generateSecretKey();
  const real16 = encryptSecretKey(sk, 'correct-horse-battery-staple', 16);
  const words = bech32.decode(real16, 5000).words;
  const raw = new Uint8Array(bech32.fromWords(words));

  for (const badLogN of [15, 21, 22, 31]) {
    const forged = new Uint8Array(raw);
    forged[1] = badLogN;
    const crafted = bech32.encode('ncryptsec', bech32.toWords(forged), 5000);
    const t0 = performance.now();
    assert.throws(
      () => decryptSecretKey(crafted, 'correct-horse-battery-staple'),
      (err) => err instanceof Nip49Error && err.code === 'UNSUPPORTED_LOG_N',
      `logN=${badLogN} must reject with UNSUPPORTED_LOG_N`,
    );
    const dt = performance.now() - t0;
    assert.ok(dt < 50, `logN=${badLogN} rejection took ${dt.toFixed(1)} ms (must not run scrypt)`);
  }

  // Crafted logN=19 passes header cap 20, but fails mobile cap 18 without running scrypt
  const forged19 = new Uint8Array(raw);
  forged19[1] = 19;
  const ncrypt19 = bech32.encode('ncryptsec', bech32.toWords(forged19), 5000);
  const tMobile = performance.now();
  assert.throws(
    () => decryptSecretKey(ncrypt19, 'pw', { maxLogN: MOBILE_MAX_NIP49_LOG_N }),
    (err) => err instanceof Nip49Error && err.code === 'UNSUPPORTED_LOG_N',
  );
  assert.ok(performance.now() - tMobile < 50);

  const mobileBackend = createDaftBackendController({ maxLogN: MOBILE_MAX_NIP49_LOG_N });
  await assert.rejects(
    mobileBackend.identity.importBackup(ncrypt19, 'pw'),
    (err) => err instanceof Nip49Error && err.code === 'UNSUPPORTED_LOG_N',
  );
});
