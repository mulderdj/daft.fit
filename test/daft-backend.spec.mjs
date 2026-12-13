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
