// @ts-check
//
// NIP-44 Relay QR Login Handshake for daft.fit (Android -> Web / Desktop).
// Web/Desktop displays an ephemeral QR challenge; Android scans it, encrypts
// the identity/endpoint bundle via NIP-44 to the ephemeral pubkey, and publishes
// an ephemeral kind 24243 Nostr event over the shared relay.
//

import {
  finalizeEvent,
  generateSecretKey,
  getPublicKey,
  verifyEvent,
} from 'nostr-tools/pure';
import * as nip44 from 'nostr-tools/nip44';
import {
  DAFT_PAIRING_EVENT_KIND,
  DEFAULT_PAIRING_TTL_SECONDS,
  createPairingSession,
  parsePairingUri,
  validatePairingBundle,
} from '../daft-protocol/pairing.js';

export function buildQrPairingResponseEvent({
  uri,
  controller,
  nowMs = Date.now(),
}) {
  const challenge = parsePairingUri(uri, { nowMs });
  const id = controller.identity.ensureIdentity();
  const endpoints = controller.getEndpoints();
  const epoch = controller.getCurrentEpoch();
  const follows = controller.getFollows();

  const bundle = {
    v: 1,
    nonce: challenge.nonce,
    mode: challenge.mode,
    pubkey: id.pubkey,
    ...(challenge.mode === 'full' ? { secretKeyHex: id.secretKeyHex } : {}),
    endpoints: {
      relays: endpoints.relays,
      blossomUrl: endpoints.blossomUrl,
      useGiftWrapGrants: Boolean(endpoints.useGiftWrapGrants),
    },
    ...(challenge.mode === 'full' && epoch
      ? {
          epoch: {
            epochId: epoch.epochId,
            epochKeyBase64: btoa(String.fromCharCode(...epoch.keyBytes)),
            createdAt: epoch.createdAt,
          },
        }
      : {}),
    ...(challenge.mode === 'full' ? { follows } : {}),
    issuedAt: Math.floor(nowMs / 1000),
  };

  const convKey = nip44.v2.utils.getConversationKey(
    id.secretKey,
    challenge.ephemeralPubkey,
  );
  const ciphertext = nip44.v2.encrypt(JSON.stringify(bundle), convKey);

  const event = finalizeEvent(
    {
      kind: DAFT_PAIRING_EVENT_KIND,
      created_at: Math.floor(nowMs / 1000),
      tags: [
        ['p', challenge.ephemeralPubkey],
        ['expiration', String(challenge.expiresAt)],
      ],
      content: ciphertext,
    },
    id.secretKey,
  );

  return { challenge, event };
}

export function consumeQrPairingResponseEvent({
  event,
  session,
  controller,
  nowMs = Date.now(),
}) {
  if (!event || !verifyEvent(event)) {
    throw new Error('Invalid Nostr signature on pairing response');
  }
  if (event.kind !== DAFT_PAIRING_EVENT_KIND) {
    throw new Error(`Unexpected pairing event kind: ${event.kind}`);
  }
  const nowSec = Math.floor(nowMs / 1000);
  if (nowSec > session.expiresAt) {
    throw new Error('Pairing session expired before response arrived');
  }
  const pTag = event.tags.find((t) => Array.isArray(t) && t[0] === 'p')?.[1];
  if (String(pTag || '').toLowerCase() !== session.ephemeralPubkey.toLowerCase()) {
    throw new Error('Pairing response target pubkey mismatch');
  }

  const convKey = nip44.v2.utils.getConversationKey(
    session.ephemeralSecretKey,
    event.pubkey,
  );
  const plaintext = nip44.v2.decrypt(event.content, convKey);
  const parsed = JSON.parse(plaintext);
  const bundle = validatePairingBundle(parsed, session);

  if (bundle.pubkey.toLowerCase() !== event.pubkey.toLowerCase()) {
    throw new Error('Pairing bundle pubkey does not match outer event signer');
  }

  if (bundle.mode === 'full' && bundle.secretKeyHex) {
    controller.identity.setSecretKey(bundle.secretKeyHex);
  }
  controller.setEndpoints(bundle.endpoints);
  if (Array.isArray(bundle.follows)) {
    for (const f of bundle.follows) {
      if (f?.pubkey) {
        try {
          controller.addFollow(f.pubkey, f.label || '');
        } catch {
          // Ignore malformed entry
        }
      }
    }
  }
  if (bundle.epoch?.epochId && bundle.epoch?.epochKeyBase64) {
    try {
      globalThis.localStorage?.setItem(
        'daftfit:nostr:epochs.v1',
        JSON.stringify({ current: bundle.epoch }),
      );
    } catch {
      // Ignore storage restriction
    }
  }

  // Wipe ephemeral key bytes from memory immediately after pairing
  session.ephemeralSecretKey.fill(0);

  return {
    pubkey: bundle.pubkey,
    mode: bundle.mode,
    endpoints: controller.getEndpoints(),
  };
}

export function startQrPairingHost({
  controller,
  relayUrl,
  mode = /** @type {import('../daft-protocol/pairing.js').PairingMode} */ ('full'),
  ttlSeconds = DEFAULT_PAIRING_TTL_SECONDS,
  onPaired,
  onError,
  WebSocketImpl = globalThis.WebSocket,
}) {
  const effectiveRelay = relayUrl || controller.getEndpoints().relays[0];
  const session = createPairingSession({
    relayUrl: effectiveRelay,
    mode,
    ttlSeconds,
    generateKeyPair: () => {
      const secretKey = generateSecretKey();
      return { secretKey, pubkey: getPublicKey(secretKey) };
    },
  });

  if (typeof WebSocketImpl !== 'function') {
    throw new Error('WebSocket implementation unavailable for QR pairing');
  }

  const subId = `daft-pair-${session.nonce.slice(0, 12)}`;
  const ws = new WebSocketImpl(effectiveRelay);
  let settled = false;

  const timer = setTimeout(() => {
    if (settled) return;
    settled = true;
    session.ephemeralSecretKey.fill(0);
    try { ws.close(); } catch {}
    onError?.(new Error('QR pairing timed out; generate a fresh QR code.'));
  }, ttlSeconds * 1000);

  ws.addEventListener('open', () => {
    const req = JSON.stringify([
      'REQ',
      subId,
      {
        kinds: [DAFT_PAIRING_EVENT_KIND],
        '#p': [session.ephemeralPubkey],
        since: Math.floor(Date.now() / 1000) - 30,
      },
    ]);
    ws.send(req);
  });

  ws.addEventListener('message', (msg) => {
    if (settled) return;
    try {
      const frame = JSON.parse(typeof msg.data === 'string' ? msg.data : String(msg.data));
      if (!Array.isArray(frame) || frame[0] !== 'EVENT' || frame[1] !== subId) return;
      const ev = frame[2];
      const result = consumeQrPairingResponseEvent({
        event: ev,
        session,
        controller,
      });
      settled = true;
      clearTimeout(timer);
      try {
        ws.send(JSON.stringify(['CLOSE', subId]));
        ws.close();
      } catch {}
      onPaired?.(result);
    } catch (err) {
      onError?.(err instanceof Error ? err : new Error(String(err)));
    }
  });

  ws.addEventListener('error', () => {
    if (settled) return;
    onError?.(new Error(`Unable to connect to pairing relay ${effectiveRelay}`));
  });

  return {
    session,
    cancel() {
      if (settled) return;
      settled = true;
      clearTimeout(timer);
      session.ephemeralSecretKey.fill(0);
      try {
        ws.send(JSON.stringify(['CLOSE', subId]));
        ws.close();
      } catch {}
    },
  };
}

export function submitQrPairingFromScanner({
  uri,
  controller,
  WebSocketImpl = globalThis.WebSocket,
  timeoutMs = 10000,
}) {
  const { challenge, event } = buildQrPairingResponseEvent({ uri, controller });
  if (typeof WebSocketImpl !== 'function') {
    throw new Error('WebSocket implementation unavailable to publish pairing response');
  }

  return new Promise((resolve, reject) => {
    const ws = new WebSocketImpl(challenge.relayUrl);
    let done = false;
    const timer = setTimeout(() => {
      if (done) return;
      done = true;
      try { ws.close(); } catch {}
      reject(new Error(`Timed out publishing pairing confirmation to ${challenge.relayUrl}`));
    }, timeoutMs);

    ws.addEventListener('open', () => {
      ws.send(JSON.stringify(['EVENT', event]));
    });

    ws.addEventListener('message', (msg) => {
      if (done) return;
      try {
        const frame = JSON.parse(typeof msg.data === 'string' ? msg.data : String(msg.data));
        if (Array.isArray(frame) && frame[0] === 'OK' && frame[1] === event.id) {
          done = true;
          clearTimeout(timer);
          try { ws.close(); } catch {}
          if (frame[2] === true) {
            resolve({ challenge, eventId: event.id });
          } else {
            reject(new Error(`Relay rejected pairing event: ${frame[3] || 'unknown reason'}`));
          }
        }
      } catch {
        // Ignore non-JSON frames
      }
    });

    ws.addEventListener('error', () => {
      if (done) return;
      done = true;
      clearTimeout(timer);
      reject(new Error(`Failed to connect to relay ${challenge.relayUrl}`));
    });
  });
}
