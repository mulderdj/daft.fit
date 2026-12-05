import test from 'node:test';
import assert from 'node:assert/strict';
import { generateSecretKey, getPublicKey } from 'nostr-tools/pure';
import { bytesToHex } from 'nostr-tools/utils';
import { randomBytes } from '@noble/hashes/utils.js';
import {
  PairingError,
  authorizeDevice,
  createComputerPairing,
  createPhonePairing,
  createSecureChannel,
  encodePairingLinkV2,
  fromBase64Url,
  pairingLinkVersion,
  parsePairingLinkV2,
  toBase64Url,
} from '../src/daft-protocol/pairing-v2.js';
import { createPairingSession, parsePairingUri } from '../src/daft-protocol/pairing.js';

const NOW = 1_800_000_000;
const riderSecret = generateSecretKey();
const riderSecretHex = bytesToHex(riderSecret);
const riderPubkey = getPublicKey(riderSecret);

const phone = (opts = {}) => createPhonePairing({
  certificateFingerprint: randomBytes(32),
  hosts: ['192.168.1.20', '10.0.0.5'],
  port: 48731,
  riderPubkey,
  now: NOW,
  ...opts,
});
const computer = (uri, opts = {}) => createComputerPairing({
  uri, deviceSecretKey: generateSecretKey(), deviceName: 'Laptop', now: NOW, ...opts,
});
const code = (c) => (e) => e instanceof PairingError && e.code === c;

function paired() {
  const p = phone();
  const deviceSecretKey = generateSecretKey();
  const c = computer(p.uri, { deviceSecretKey });
  const shown = p.receiveHello(c.hello, NOW + 1);
  const { grant, channel: phoneChannel, frame } = p.approve(NOW + 2);
  const { channel: computerChannel } = c.acceptApproval(frame);
  return { p, c, deviceSecretKey, shown, grant, frame, phoneChannel, computerChannel };
}

test('a computer enrolls with its own key, read-only, and both screens show the same code', () => {
  const { p, c, deviceSecretKey, shown, grant, frame, phoneChannel, computerChannel } = paired();
  assert.match(c.code, /^\d{6}$/);
  assert.equal(shown.code, c.code);
  assert.equal(shown.deviceName, 'Laptop');
  assert.equal(p.state, 'enrolled');
  assert.deepEqual(grant, {
    device: getPublicKey(deviceSecretKey), name: 'Laptop', scope: 'read', rider: riderPubkey, issuedAt: NOW + 2,
  });
  assert.notEqual(grant.device, riderPubkey);
  assert.deepEqual(c.pin.hosts, ['192.168.1.20', '10.0.0.5']);
  assert.deepEqual(c.pin.fingerprint, p.link.fingerprint);

  const data = phoneChannel.seal({ type: 'rides', rides: [{ id: 'r1', tss: 50 }] });
  assert.deepEqual(computerChannel.open(data).rides, [{ id: 'r1', tss: 50 }]);
  const reply = computerChannel.seal({ type: 'req', since: 0 });
  assert.equal(phoneChannel.open(reply).type, 'req');

  // nothing that crosses the wire carries the rider's secret, in any encoding
  const wire = JSON.stringify([p.uri, c.hello, frame, data, reply]);
  for (const form of [riderSecretHex, toBase64Url(riderSecret), Buffer.from(riderSecret).toString('base64')]) {
    assert.ok(!wire.includes(form), 'root secret on the wire');
  }
});

test('reused: a code works once, on both sides', () => {
  const p = phone();
  const c = computer(p.uri);
  p.receiveHello(c.hello, NOW + 1);
  assert.throws(() => p.receiveHello(computer(p.uri).hello, NOW + 1), code('used'));   // even a valid second hello
  const { frame } = p.approve(NOW + 2);
  assert.throws(() => p.approve(NOW + 2), code('used'));
  assert.throws(() => p.receiveHello(c.hello, NOW + 3), code('used'));                 // replayed hello
  c.acceptApproval(frame);
  assert.throws(() => c.acceptApproval(frame), code('used'));
});

test('expired: refused by the computer and by the phone', () => {
  const p = phone({ ttlSeconds: 180 });
  assert.throws(() => computer(p.uri, { now: NOW + 180 }), code('expired'));
  const c = computer(p.uri);
  assert.throws(() => p.receiveHello(c.hello, NOW + 180), code('expired'));
  assert.equal(p.state, 'closed');
  assert.throws(() => p.receiveHello(c.hello, NOW + 1), code('used'));
});

test('tampered hello: every field is bound to the transcript', () => {
  const p = phone();
  const good = computer(p.uri);
  const other = computer(p.uri);
  const flip = (hex) => (hex[0] === '0' ? '1' : '0') + hex.slice(1);
  const bad = [
    { ...good.hello, mac: flip(good.hello.mac) },
    { ...good.hello, sig: flip(good.hello.sig) },
    { ...good.hello, name: 'Not a laptop' },                               // renamed in transit
    { ...good.hello, device: getPublicKey(generateSecretKey()) },          // someone else's device key
    { ...good.hello, epk: other.hello.epk },                               // spliced from another hello
  ];
  for (const h of bad.slice(0, 4)) assert.throws(() => p.receiveHello(h, NOW + 1), code('proof-rejected'));
  assert.throws(() => p.receiveHello(bad[4], NOW + 1), code('proof-rejected'));
  assert.equal(p.state, 'closed', 'five bad attempts close the code');
  assert.throws(() => p.receiveHello(good.hello, NOW + 1), code('used'));
});

test('tampered link: a computer that saw a different token, certificate or address is refused', () => {
  const p = phone();
  for (const change of [{ token: randomBytes(16) }, { fingerprint: randomBytes(32) }, { hosts: ['192.168.1.99'] }, { port: 48000 }]) {
    const forged = encodePairingLinkV2({ ...parsePairingLinkV2(p.uri, { now: NOW }), ...change });
    assert.throws(() => p.receiveHello(computer(forged).hello, NOW + 1), code('proof-rejected'), JSON.stringify(Object.keys(change)));
  }
  // and the genuine computer still gets in (4 failures < 5)
  assert.match(p.receiveHello(computer(p.uri).hello, NOW + 1).code, /^\d{6}$/);
});

test('malformed hellos are refused without crashing', () => {
  const p = phone();
  const h = computer(p.uri).hello;
  for (const bad of [null, 'hello', { ...h, type: 'hi' }, { ...h, epk: 'zz' }, { ...h, device: h.device.toUpperCase() },
                     { ...h, sig: h.sig.slice(2) }, { ...h, name: 42 }]) {
    assert.throws(() => p.receiveHello(bad, NOW + 1), (e) => e instanceof PairingError);
  }
  assert.equal(p.state, 'closed');
});

test('denied: the phone closes and the code is gone', () => {
  const p = phone();
  p.receiveHello(computer(p.uri).hello, NOW + 1);
  p.deny();
  assert.equal(p.state, 'closed');
  assert.throws(() => p.approve(NOW + 2), code('used'));
});

test('frames: replayed, reordered, tampered or reflected ones close the channel', () => {
  const s1 = paired();
  const f1 = s1.phoneChannel.seal({ n: 1 });
  s1.phoneChannel.seal({ n: 2 });
  const f3 = s1.phoneChannel.seal({ n: 3 });
  assert.throws(() => s1.computerChannel.open(f3), code('out-of-order'));               // reordered / dropped
  assert.ok(s1.computerChannel.closed);
  assert.throws(() => s1.computerChannel.open(f1), code('closed'));

  const s2 = paired();
  const g1 = s2.phoneChannel.seal({ n: 1 });
  assert.equal(s2.computerChannel.open(g1).n, 1);
  assert.throws(() => s2.computerChannel.open(g1), code('out-of-order'));               // replayed

  const s3 = paired();
  const h1 = s3.phoneChannel.seal({ n: 1 });
  const ct = fromBase64Url(h1.ct);
  ct[0] ^= 1;
  assert.throws(() => s3.computerChannel.open({ ...h1, ct: toBase64Url(ct) }), code('tampered'));
  assert.throws(() => s3.computerChannel.seal({}), code('closed'));

  const s4 = paired();
  const mine = s4.computerChannel.seal({ n: 1 });                                     // seq 0 outbound
  assert.throws(() => s4.computerChannel.open({ ...mine, seq: 1 }), code('tampered'));   // reflected back at the expected seq

  const s5 = paired();
  assert.throws(() => s5.computerChannel.open({ seq: 0 }), code('bad-message'));

  // a frame from a different session never opens
  const a = paired();
  const b = paired();
  assert.throws(() => b.computerChannel.open(a.phoneChannel.seal({ x: 1 })), code('tampered'));
});

test('the approval frame must be for this device', () => {
  const p = phone();
  const c = computer(p.uri);
  p.receiveHello(c.hello, NOW + 1);
  p.approve(NOW + 2);
  // another session's approval (same seq 0, other keys) never opens
  const p2 = phone();
  p2.receiveHello(computer(p2.uri).hello, NOW + 1);
  assert.throws(() => c.acceptApproval(p2.approve(NOW + 2).frame), code('tampered'));
});

test('strict link parsing', () => {
  const p = phone();
  const ok = parsePairingLinkV2(p.uri, { now: NOW });
  assert.deepEqual(ok.hosts, ['192.168.1.20', '10.0.0.5']);
  assert.ok(p.uri.length < 260, `link is ${p.uri.length} chars; the QR encoder holds ~271`);
  const fp = p.uri.match(/fp=([^&]+)/)[1];
  const cases = [
    ['https://example.org/?v=2', 'not-a-pairing-link'],
    ['', 'not-a-pairing-link'],
    [p.uri.replace('v=2', 'v=3'), 'unsupported-version'],
    [p.uri + '&x=1', 'bad-link'],                                          // unknown parameter
    [p.uri + '&p=1234', 'bad-link'],                                       // duplicate
    [p.uri.replace(/&t=[^&]+/, ''), 'bad-link'],                           // missing
    [p.uri + '#frag', 'bad-link'],
    [p.uri.replace('m=view', 'm=full'), 'bad-link'],                       // account-copy mode is gone
    [p.uri.replace('192.168.1.20', '8.8.8.8'), 'bad-link'],                // public address
    [p.uri.replace('192.168.1.20', '127.0.0.1'), 'bad-link'],
    [p.uri.replace('192.168.1.20', '192.168.01.20'), 'bad-link'],          // leading zero
    [p.uri.replace('192.168.1.20', '192.168.1.256'), 'bad-link'],
    [p.uri.replace('192.168.1.20%2C10.0.0.5', '10.0.0.5%2C10.0.0.5'), 'bad-link'],
    [p.uri.replace('192.168.1.20%2C10.0.0.5', '10.0.0.1%2C10.0.0.2%2C10.0.0.3'), 'bad-link'],
    [p.uri.replace('p=48731', 'p=80'), 'bad-link'],
    [p.uri.replace('p=48731', 'p=048731'), 'bad-link'],
    [p.uri.replace('p=48731', 'p=70000'), 'bad-link'],
    [p.uri.replace(/fp=[^&]+/, 'fp=abc'), 'bad-link'],                     // wrong length
    [p.uri.replace(/fp=[^&]+/, `fp=${fp.slice(0, -1)}+`), 'bad-link'],     // not base64url
    [p.uri.replace(/fp=[^&]+/, `fp=${fp}=`), 'bad-link'],                  // padding
    [p.uri.replace(/exp=\d+/, 'exp=17e8'), 'bad-link'],
    [p.uri.replace(/exp=\d+/, `exp=${NOW + 3600}`), 'bad-link'],           // too far ahead
    [p.uri.replace(/exp=\d+/, `exp=${NOW - 1}`), 'expired'],
  ];
  for (const [link, want] of cases) assert.throws(() => parsePairingLinkV2(link, { now: NOW }), code(want), link);
});

test('base64url is canonical only', () => {
  assert.deepEqual(fromBase64Url(toBase64Url(new Uint8Array([0xff, 0xfe, 0x01]))), new Uint8Array([0xff, 0xfe, 0x01]));
  assert.throws(() => fromBase64Url('AB'), code('bad-link'));              // stray bits in the last char
  assert.throws(() => fromBase64Url('A'), code('bad-link'));
  assert.throws(() => fromBase64Url('AA=='), code('bad-link'));
});

test('version 1 links are still recognised and parsed by the v1 parser', () => {
  const v1 = createPairingSession({
    relayUrl: 'wss://relay.example.org',
    mode: 'readonly',
    generateKeyPair: () => { const secretKey = generateSecretKey(); return { secretKey, pubkey: getPublicKey(secretKey) }; },
  });
  assert.equal(pairingLinkVersion(v1.uri), 1);
  assert.equal(parsePairingUri(v1.uri).mode, 'readonly');
  assert.throws(() => parsePairingLinkV2(v1.uri), code('unsupported-version'));
  assert.equal(pairingLinkVersion(phone().uri), 2);
  assert.equal(pairingLinkVersion('daftfit://pair?v=2&v=2'), null);
  assert.equal(pairingLinkVersion('https://x/?v=2'), null);
  assert.equal(pairingLinkVersion(undefined), null);
});

test('an enrolled device reads, and never publishes, uploads or deletes as the rider', () => {
  const { grant } = paired();
  const grants = new Map([[grant.device, grant]]);
  for (const verb of ['REQ', 'CLOSE', 'COUNT', 'BLOB_GET', 'AUTH']) assert.deepEqual(authorizeDevice(grants, grant.device, verb), { ok: true }, verb);
  for (const verb of ['EVENT', 'BLOB_PUT', 'BLOB_DELETE', 'SOMETHING']) {
    assert.equal(authorizeDevice(grants, grant.device, verb).code, 'not-allowed', verb);
  }
  assert.equal(authorizeDevice(grants, riderPubkey, 'REQ').ok, false);
  assert.equal(authorizeDevice(grants, getPublicKey(generateSecretKey()), 'REQ').ok, false);
});

test('the phone side never needs the rider secret', () => {
  assert.throws(() => phone({ riderPubkey: riderSecretHex.toUpperCase() }), code('bad-message'));
  assert.throws(() => phone({ certificateFingerprint: randomBytes(31) }), code('bad-link'));
  assert.throws(() => phone({ ttlSeconds: 3600 }), code('bad-link'));
  assert.throws(() => phone({ hosts: ['8.8.8.8'] }), code('bad-link'));
  assert.equal(createPhonePairing.length, 1);
});

test('channel keys are copied: wiping the caller\'s buffers does not break or leak the channel', () => {
  const k1 = randomBytes(32), k2 = randomBytes(32), th = randomBytes(32);
  const a = createSecureChannel(k1, k2, th);
  const b = createSecureChannel(k2.slice(), k1.slice(), th);
  k1.fill(0); k2.fill(0);
  assert.equal(b.open(a.seal({ ok: 1 })).ok, 1);
});
