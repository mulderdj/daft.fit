// Phase 9 Batch 1: the rider's own relays and Blossom servers, the outbox,
// and no key or token ever leaving the app.
import test from 'node:test';
import assert from 'node:assert/strict';
import { finalizeEvent, generateSecretKey, getPublicKey } from 'nostr-tools/pure';
import { bytesToHex } from 'nostr-tools/utils';
import { nsecEncode } from 'nostr-tools/nip19';
import {
  normalizeShareEndpoints,
  canContact,
  hostOf,
  WORKOUT_RECORD_KIND,
} from '../src/daft-protocol/share-endpoints.js';
import { createSharingController, readShareEndpoints } from '../src/daft-backend/sharing.js';
import { createShareOutbox } from '../src/daft-backend/share-outbox.js';
import { createRelayClient } from '../src/daft-backend/relay-client.js';
import { createBlossomClient } from '../src/daft-backend/blossom-client.js';
import { createDaftBackendController } from '../src/daft-backend/backend.js';
import { createFakeRelays, createFakeBlossom, memoryStorage } from './share-fakes.mjs';

const RELAY = 'wss://relay.mine.test';
const RELAY2 = 'wss://relay2.mine.test';
const BLOSSOM = 'https://blossom.mine.test';

function setup({ relays = {}, blossom = {}, endpoints = { relays: [RELAY], blossom: [BLOSSOM] }, now } = {}) {
  const sk = generateSecretKey();
  const storage = memoryStorage();
  const net = createFakeRelays(relays);
  const store = createFakeBlossom(blossom);
  const logs = [];
  const sharing = createSharingController({
    storage,
    getSecretKey: () => sk,
    WebSocketImpl: net.WebSocketImpl,
    fetchImpl: store.fetchImpl,
    now,
    log: (l) => logs.push(l),
  });
  sharing.setEndpoints(endpoints);
  return { sk, storage, net, store, logs, sharing };
}

const note = (content = 'ride shared') => ({ kind: WORKOUT_RECORD_KIND, created_at: Math.floor(Date.now() / 1000), tags: [], content });

/** fails if the rider key, in any form, is anywhere in what the app stored, logged or sent */
function assertNoKey(sk, ...places) {
  const forms = [bytesToHex(sk), nsecEncode(sk)];
  const text = JSON.stringify(places);
  for (const f of forms) assert.ok(!text.includes(f), 'the rider key leaked');
  assert.ok(!/nsec1[02-9ac-hj-np-z]{50,}/.test(text), 'an nsec leaked');
}

test('endpoints: own servers only, safe schemes, no credentials in URLs', () => {
  const { endpoints, problems } = normalizeShareEndpoints({
    relays: [RELAY, `${RELAY}/`, 'ws://relay.public.test', 'ws://192.168.1.20:7777', 'wss://user:pw@relay.test', 'nonsense', ''],
    blossom: [`${BLOSSOM}/`, 'http://blossom.public.test', 'http://100.101.1.2:3000', 'https://b.test/?token=x'],
  });
  assert.deepEqual(endpoints.relays, [RELAY, 'ws://192.168.1.20:7777']);
  assert.deepEqual(endpoints.blossom, [BLOSSOM, 'http://100.101.1.2:3000']);
  assert.equal(endpoints.onlyMyHosts, true);
  assert.deepEqual(problems.map((p) => p.reason).sort(), ['credentials', 'invalid', 'invalid', 'scheme', 'scheme']);
  assert.ok(!JSON.stringify(problems).includes('pw@'), 'a password typed in a URL is not echoed back');

  assert.equal(canContact(`${RELAY}`, endpoints), true);
  assert.equal(canContact(`${BLOSSOM}/abc`, endpoints), true);
  assert.equal(canContact('wss://relay.someone-else.test', endpoints), false);
  assert.equal(canContact('wss://relay.someone-else.test', { ...endpoints, onlyMyHosts: false }), true);
  assert.equal(canContact('ws://relay.someone-else.test', { ...endpoints, onlyMyHosts: false }), false);
  assert.equal(hostOf('https://b.test/x/y?token=abc'), 'https://b.test');

  const many = normalizeShareEndpoints({ relays: Array.from({ length: 10 }, (_, i) => `wss://r${i}.test`) });
  assert.equal(many.endpoints.relays.length, 8);
  assert.equal(many.problems.filter((p) => p.reason === 'too-many').length, 2);
});

test('endpoints: no placeholders carried over from older versions, nothing shipped by default', () => {
  const storage = memoryStorage();
  assert.deepEqual(readShareEndpoints(storage), { relays: [], blossom: [], onlyMyHosts: true, peerRelays: true });
  storage.setItem('daftfit:nostr:endpoints.v1', JSON.stringify({
    relays: ['wss://relay.rides.example.org', RELAY],
    blossomUrl: 'https://blossom.rides.example.org',
  }));
  assert.deepEqual(readShareEndpoints(storage), { relays: [RELAY], blossom: [], onlyMyHosts: true, peerRelays: true });

  const backend = createDaftBackendController({ storage: memoryStorage() });
  assert.deepEqual(backend.getEndpoints(), { relays: [], blossomUrl: '', useGiftWrapGrants: true });
  assert.equal(typeof backend.createInviteUrl, 'undefined', 'the pilot invite is gone');
});

test('relay: signs in when asked (NIP-42), publishes, reads back', async () => {
  const { sk, sharing, net, logs, storage } = setup({ relays: { authRequired: true } });
  const { event, sent, waiting } = await sharing.publish(note());
  assert.equal(sent, 1);
  assert.equal(waiting, 0);
  assert.equal(net.authed.get(RELAY), getPublicKey(sk));
  assert.equal(net.stored.get(RELAY).length, 1);

  const back = await sharing.query([{ kinds: [WORKOUT_RECORD_KIND], authors: [getPublicKey(sk)] }], { timeoutMs: 500 });
  assert.deepEqual(back.map((e) => e.id), [event.id]);
  assert.deepEqual(sharing.outbox.list(), []);
  assertNoKey(sk, logs, [...storage.map], net.wire);
  await sharing.close();
});

test('relay client never opens a host the rider did not list', async () => {
  const net = createFakeRelays();
  const client = createRelayClient({
    signer: async () => { throw new Error('no signing here'); },
    canContact: (url) => url === RELAY,
    WebSocketImpl: net.WebSocketImpl,
  });
  const sk = generateSecretKey();
  const { finalizeEvent } = await import('nostr-tools/pure');
  const ev = finalizeEvent(note(), sk);
  const res = await client.publish([RELAY, 'wss://tracker.test'], ev);
  assert.deepEqual(res.map((r) => r.ok), [true, false]);
  assert.match(res[1].reason, /^blocked/);
  await client.query(['wss://tracker.test'], [{ kinds: [1] }], { timeoutMs: 100 });
  assert.deepEqual(net.connected, [RELAY]);
  await client.close();
});

test('outbox: waits while a relay is down, sends when it is back, does not retry a final refusal', async () => {
  let t = Date.now();
  const down = new Set([RELAY]);
  const { sharing, net, sk, storage, logs } = setup({ relays: { down }, now: () => t });
  const first = await sharing.publish(note('offline'));
  assert.equal(first.sent, 0);
  assert.equal(first.waiting, 1);
  assert.equal(sharing.outbox.list()[0].event.id, first.event.id);

  down.clear();
  t += 60_000;
  const later = await sharing.flush();
  assert.equal(later.sent, 1);
  assert.deepEqual(sharing.outbox.list(), []);
  assert.equal(net.stored.get(RELAY).length, 1);

  // a refusal that won't change: kept once as failed, not sent again
  const refusing = setup({ relays: { refuse: () => 'blocked: not on the allow list' } });
  const r = await refusing.sharing.publish(note('refused'));
  assert.equal(r.failed, 1);
  const before = refusing.net.wire.length;
  await refusing.sharing.flush();
  assert.equal(refusing.net.wire.length, before);
  assertNoKey(sk, logs, [...storage.map], net.wire);
  await sharing.close();
  await refusing.sharing.close();
});

test('outbox: an event both relays took leaves; one relay down keeps it for that relay only', async () => {
  let t = Date.now();
  const down = new Set([RELAY2]);
  const { sharing, net } = setup({ relays: { down }, endpoints: { relays: [RELAY, RELAY2] }, now: () => t });
  await sharing.publish(note());
  assert.equal(sharing.outbox.list().length, 1);
  assert.deepEqual(sharing.outbox.list()[0].done, [RELAY]);
  down.clear();
  t += 60_000;
  await sharing.flush();
  assert.deepEqual(sharing.outbox.list(), []);
  assert.equal(net.stored.get(RELAY).length, 1, 'not sent twice to the relay that had it');
  assert.equal(net.stored.get(RELAY2).length, 1);
  await sharing.close();
});

test('blossom: upload, check, fetch and delete with kind 24242 authorization', async () => {
  const { sharing, store, sk, logs, storage } = setup();
  const bytes = new TextEncoder().encode('a .fit file, in spirit');
  const [desc] = await sharing.uploadBlob(bytes);
  assert.equal(desc.size, bytes.byteLength);
  assert.ok(store.blobs.has(desc.sha256));
  assert.deepEqual(await sharing.getBlob(desc.sha256), bytes);
  assert.equal(await sharing.removeBlob(desc.sha256), true);
  assert.equal(store.blobs.has(desc.sha256), false);
  for (const req of store.wire) {
    assert.equal(req.redirect, 'error', `${req.method} must not follow a redirect`);
    assert.ok(req.url.startsWith(BLOSSOM));
  }
  assertNoKey(sk, logs, [...storage.map], store.wire);
});

test('blossom: a server that sends other bytes is caught; unlisted servers are never asked', async () => {
  const { sharing } = setup({ blossom: { lie: true } });
  const [desc] = await sharing.uploadBlob(new Uint8Array([1, 2, 3]));
  await assert.rejects(sharing.getBlob(desc.sha256), /different blob/);

  const empty = setup({ endpoints: { relays: [RELAY] } });
  await assert.rejects(empty.sharing.uploadBlob(new Uint8Array([1])), /Blossom server first/);
  assert.equal(empty.store.wire.length, 0);
});

test('a device without the rider key cannot sign or share', async () => {
  const net = createFakeRelays();
  const sharing = createSharingController({
    storage: memoryStorage(),
    getSecretKey: () => null,
    WebSocketImpl: net.WebSocketImpl,
    fetchImpl: createFakeBlossom().fetchImpl,
  });
  sharing.setEndpoints({ relays: [RELAY], blossom: [BLOSSOM] });
  await assert.rejects(sharing.publish(note()), /no rider key/);
  await assert.rejects(sharing.uploadBlob(new Uint8Array([1])), /no rider key/);
  assert.equal(net.wire.length, 0);
});

test('an upload goes out as a File: Capacitor on Android sends any other binary body as text', async () => {
  const bytes = new Uint8Array([0, 0xff, 0xfe, 0x80, 10]);
  let body;
  const store = createFakeBlossom();
  const sk = generateSecretKey();
  const client = createBlossomClient({
    signer: async (t) => finalizeEvent(t, sk),
    canContact: () => true,
    fetchImpl: (url, init) => { body = init.body; return store.fetchImpl(url, init); },
  });
  await client.upload('https://blossom.mine.test', bytes);
  assert.ok(body instanceof File);
  assert.equal(body.type, 'application/octet-stream');
  assert.deepEqual(new Uint8Array(await body.arrayBuffer()), bytes);
});

test('canContact rejects http/ws scheme downgrades; blossom ignores foreign desc.url and aborts >16 MiB streams', async () => {
  const { BLOSSOM_MAX_BYTES, sha256Hex } = await import('../src/daft-backend/blossom-client.js');
  const endpoints = { relays: ['wss://relay.mine.test'], blossom: ['https://blossom.mine.test'], onlyMyHosts: true };
  assert.equal(canContact('https://blossom.mine.test/abc', endpoints), true);
  assert.equal(canContact('http://blossom.mine.test/abc', endpoints), false);
  assert.equal(canContact('ws://relay.mine.test', endpoints), false);
  assert.equal(canContact('https://user:pw@blossom.mine.test/abc', endpoints), false);

  const sk = generateSecretKey();
  const payload = new Uint8Array([1, 2, 3, 4]);
  const hash = sha256Hex(payload);
  const client = createBlossomClient({
    signer: async (t) => finalizeEvent(t, sk),
    canContact: (u) => canContact(u, { ...endpoints, blossom: ['https://blossom.mine.test', 'https://stream.mine.test'] }),
    fetchImpl: async (url, init = {}) => {
      if (init.method === 'PUT') {
        return new Response(JSON.stringify({ url: `https://evil.example/${hash}`, sha256: hash, size: payload.byteLength }), { status: 200 });
      }
      if (url.includes('stream.mine.test')) {
        // Streaming response without Content-Length that exceeds BLOSSOM_MAX_BYTES mid-stream
        const bigChunk = new Uint8Array(1024 * 1024);
        let sent = 0;
        const body = new ReadableStream({
          pull(controller) {
            if (sent >= BLOSSOM_MAX_BYTES + bigChunk.byteLength) { controller.close(); return; }
            sent += bigChunk.byteLength;
            controller.enqueue(bigChunk);
          },
        });
        return new Response(body, { status: 200 });
      }
      return new Response(null, { status: 200, headers: { 'Content-Length': String(BLOSSOM_MAX_BYTES + 1) } });
    },
  });

  const up = await client.upload('https://blossom.mine.test', payload);
  assert.equal(up.url, `https://blossom.mine.test/${hash}`);
  await assert.rejects(client.get('https://blossom.mine.test', hash), (e) => e.code === 'too-large');
  await assert.rejects(client.get('https://stream.mine.test', hash), (e) => e.code === 'too-large');
});

test('outbox: concurrent flush() calls serialize and never double-publish or drop relay progress', async () => {
  const storage = memoryStorage();
  const sk = generateSecretKey();
  const ev = finalizeEvent(note('concurrent outbox'), sk);
  let publishCount = 0;

  const outboxA = createShareOutbox(storage, { now: () => 1_000_000, lockName: 'daft:outbox:test-race' });
  const outboxB = createShareOutbox(storage, { now: () => 1_000_000, lockName: 'daft:outbox:test-race' });
  outboxA.add(ev);

  // Overlapping flush calls on the same outbox share one flight and only publish once per relay
  const singleFlightClient = {
    async publish(urls) {
      publishCount += 1;
      await new Promise((r) => setTimeout(r, 25));
      return urls.map((url) => ({ url, ok: url === RELAY, reason: url === RELAY ? '' : 'temporary outage' }));
    },
  };
  const [r1, r2] = await Promise.all([
    outboxA.flush(singleFlightClient, [RELAY, RELAY2]),
    outboxA.flush(singleFlightClient, [RELAY, RELAY2]),
  ]);
  assert.equal(publishCount, 1);
  assert.equal(r1.waiting, 1);
  assert.deepEqual(r1, r2);
  assert.deepEqual(outboxA.list()[0].done, [RELAY]);

  // Across two separate instances sharing storage + lockName, the second waits for the first to commit
  // so RELAY2 sees the persisted done: [RELAY] state cleanly
  const serialClient = {
    publishedTo: [],
    async publish(urls) {
      serialClient.publishedTo.push(urls);
      await new Promise((r) => setTimeout(r, 15));
      return urls.map((url) => ({ url, ok: true, reason: '' }));
    },
  };
  // Advance past backoff of tries=1 (30s) via another two outbox instances
  const outboxC = createShareOutbox(storage, { now: () => 1_060_000, lockName: 'daft:outbox:test-race' });
  const outboxD = createShareOutbox(storage, { now: () => 1_060_000, lockName: 'daft:outbox:test-race' });
  await Promise.all([
    outboxC.flush(serialClient, [RELAY, RELAY2]),
    outboxD.flush(serialClient, [RELAY, RELAY2]),
  ]);
  assert.equal(serialClient.publishedTo.length, 1);
  assert.deepEqual(serialClient.publishedTo[0], [RELAY2]);
  assert.deepEqual(outboxD.list(), []);
});

test('relay client auto-closes idle WebSocket after idleCloseMs and reconnects on next query', async () => {
  const net = createFakeRelays();
  const sockets = [];
  class SpyWebSocket extends net.WebSocketImpl {
    constructor(url) {
      super(url);
      sockets.push(this);
    }
  }
  const sk = generateSecretKey();
  const client = createRelayClient({
    signer: async (t) => finalizeEvent(t, sk),
    canContact: () => true,
    WebSocketImpl: SpyWebSocket,
    idleCloseMs: 50,
  });

  await client.query([RELAY], [{ kinds: [1] }]);
  await client.query([RELAY], [{ kinds: [1] }]);
  assert.equal(sockets.length, 1, 'reuses open socket immediately');
  assert.equal(sockets[0].readyState, 1);

  await new Promise((r) => setTimeout(r, 120));
  assert.equal(sockets[0].readyState, 3, 'idle timer closed socket after idleCloseMs');

  await client.query([RELAY], [{ kinds: [1] }]);
  assert.equal(sockets.length, 2, 'reconnects transparently on next query');
  await client.close();
});

test('outbox: a relay asking to slow down rests, the rest go to the others, at most 10 a flush', async () => {
  const storage = memoryStorage();
  const sk = generateSecretKey();
  let t = 5_000_000;
  const outbox = createShareOutbox(storage, { now: () => t, lockName: 'daft:outbox:test-slow', gapMs: 0 });
  for (let i = 0; i < 25; i++) outbox.add(finalizeEvent(note(`ride ${i}`), sk));
  /** @type {Record<string, number>} */
  const calls = {};
  let limited = 2;   // RELAY takes two, then rate-limits, later bans
  const client = {
    async publish(urls) {
      return urls.map((url) => {
        calls[url] = (calls[url] ?? 0) + 1;
        if (url === RELAY && limited-- <= 0) return { url, ok: false, reason: t < 6_000_000 ? 'rate-limited: you are noting too much' : 'banned: too many rate-limit violations, try again later' };
        return { url, ok: true, reason: '' };
      });
    },
  };
  await outbox.flush(client, [RELAY, RELAY2]);
  assert.equal(calls[RELAY], 3, 'stops asking the relay once it said slow down');
  assert.equal(calls[RELAY2], 10, 'at most 10 events a flush');
  assert.equal(outbox.list().length, 25 - 2);
  assert.ok(outbox.list().every((e) => e.tries <= 1));
  const due = outbox.nextDue([RELAY, RELAY2]);
  assert.ok(due !== null && due <= t + 1, 'RELAY2 still has events due now');

  // while RELAY rests, only RELAY2 is asked
  await outbox.flush(client, [RELAY, RELAY2]);
  assert.equal(calls[RELAY], 3);
  assert.equal(calls[RELAY2], 20);

  // after its minute it is asked once more, bans: it rests 30 minutes now
  t += 61_000 + 1_000_000;
  await outbox.flush(client, [RELAY, RELAY2]);
  assert.equal(calls[RELAY], 4);
  const rest = JSON.parse(storage.getItem('daftfit:share:relay-cooldown.v1'))[RELAY];
  assert.ok(rest.until >= t + 60 * 60_000 && rest.strikes === 2, 'banned: 30 min, doubled on a second strike');
});

test('outbox: a rate limit costs the event no try', async () => {
  const outbox = createShareOutbox(memoryStorage(), { now: () => 1, lockName: 'daft:outbox:test-slow2', gapMs: 0 });
  outbox.add(finalizeEvent(note('one'), generateSecretKey()));
  await outbox.flush({ async publish(urls) { return urls.map((url) => ({ url, ok: false, reason: 'rate-limited: slow down' })); } }, [RELAY]);
  assert.equal(outbox.list()[0].tries, 0);
  assert.equal(outbox.nextDue([RELAY]), 1 + 60_000, 'due again when the relay has rested');
});
