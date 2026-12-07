import test from 'node:test';
import assert from 'node:assert/strict';
import { createRequire } from 'node:module';
import { generateSecretKey, getPublicKey } from 'nostr-tools/pure';
import { randomBytes } from '@noble/hashes/utils.js';
import { createPhonePairing, toBase64Url } from '../src/daft-protocol/pairing-v2.js';
import { createDeviceKeyStore, createPairedPhoneStore, createReplicaStore, memoryKeyValue } from '../src/daft-backend/device-sync.js';
import { connectToPhone, onPairingLinks, readPairingLink } from '../src/daft-backend/phone-link.js';

const require = createRequire(import.meta.url);
import { isPrivateIPv4 as isPrivateInLink } from '../src/daft-protocol/pairing-v2.js';
const { checkPin, isPrivateIPv4, pairingLinkFromArgv } = require('../electron/pairing-transport.cjs');

const NOW = Math.floor(Date.now() / 1000);
const riderPubkey = getPublicKey(generateSecretKey());
const tick = () => new Promise((r) => setImmediate(r));
async function until(cond, label = 'condition') {
  for (let i = 0; i < 300; i++) { if (cond()) return; await tick(); }
  assert.fail(`timed out waiting for ${label}`);
}

const newPhone = () => createPhonePairing({ certificateFingerprint: randomBytes(32), hosts: ['192.168.1.20'], port: 48731, riderPubkey, now: NOW });

function stores() {
  const m = new Map();
  const storage = { getItem: (k) => m.get(k) ?? null, setItem: (k, v) => m.set(k, v), removeItem: (k) => m.delete(k) };
  return { deviceKeys: createDeviceKeyStore(storage), phones: createPairedPhoneStore(storage), replica: createReplicaStore({ kv: memoryKeyValue() }) };
}

/**
 * The desktop bridge (electron/preload.cjs) in memory, wired to a phone that
 * runs the real phone side of pairing v2. `connectResult` stands in for what
 * the pinned transport decides about the certificate.
 */
function fakeBridge(pairing, { connectResult = null, onHello = null } = {}) {
  const listeners = new Set();
  const calls = { connect: [], sent: [], closed: [] };
  let channel = null;
  const id = 'p1';
  const toComputer = (msg) => setImmediate(() => listeners.forEach((fn) => fn({ id, type: 'message', data: JSON.stringify(msg) })));
  const bridge = {
    calls,
    pendingLink: null,
    async connect(pin) {
      calls.connect.push(pin);
      return connectResult ?? { ok: true, id };
    },
    async send(cid, text) {
      calls.sent.push(text);
      const msg = JSON.parse(text);
      if (msg.type === 'hello') {
        if (onHello) return onHello(bridge, msg);
        pairing.receiveHello(msg, NOW + 1);
        const r = pairing.approve(NOW + 2);
        channel = r.channel;
        toComputer(r.frame);
      } else {
        const req = channel.open(msg);
        if (req.type === 'req') toComputer(channel.seal({ type: 'snapshot', rider: riderPubkey, cursor: 1, collections: { rides: { records: [{ id: 'r1', updatedAt: 1, data: { name: 'Hills' } }] } } }));
      }
      return true;
    },
    async close(cid) { calls.closed.push(cid); return true; },
    onEvent(fn) { listeners.add(fn); return () => listeners.delete(fn); },
    emit(ev) { listeners.forEach((fn) => fn({ id, ...ev })); },
    raw: toComputer,
    async takeLink() { const l = bridge.pendingLink; bridge.pendingLink = null; return l; },
    onLink(fn) { bridge.linkFn = fn; return () => { bridge.linkFn = null; }; },
  };
  return bridge;
}

test('Paste link: a preview to confirm, nothing more', () => {
  const p = newPhone();
  const r = readPairingLink(`  \n${p.uri}\t `, { now: NOW });
  assert.equal(r.ok, true);
  assert.equal(r.uri, p.uri);
  assert.deepEqual(r.preview.hosts, ['192.168.1.20']);
  assert.equal(r.preview.port, 48731);
  assert.equal(r.preview.access, 'read');
  assert.equal(r.preview.secondsLeft, 180);
  assert.match(r.preview.phoneId, /^[0-9A-F]{4}( [0-9A-F]{4}){3}$/);
  assert.equal(r.preview.phoneId.replace(/ /g, ''), Buffer.from(p.link.fingerprint.slice(0, 8)).toString('hex').toUpperCase());
});

test('Paste link: every bad paste has a code, older (v1) links are refused', () => {
  const p = newPhone();
  const cases = [
    ['', 'not-a-pairing-link'],
    ['hello', 'not-a-pairing-link'],
    [`see ${p.uri}`, 'not-a-pairing-link'],
    [p.uri + '&x=1', 'bad-link'],
    [p.uri + 'A'.repeat(1100), 'bad-link'],
    [p.uri.replace('v=2', 'v=9'), 'unsupported-version'],
  ];
  for (const [text, code] of cases) assert.equal(readPairingLink(text, { now: NOW }).code, code, text.slice(0, 40));
  assert.equal(readPairingLink(p.uri, { now: NOW + 181 }).code, 'expired');
  const v1 = readPairingLink('daftfit://pair?v=1&pk=' + 'a'.repeat(64) + '&nonce=' + 'b'.repeat(32) + '&relay=wss%3A%2F%2Fr.example&mode=readonly&exp=' + (NOW + 60), { now: NOW });
  assert.deepEqual(v1, { ok: false, code: 'unsupported-version', message: 'An older pairing link: no longer supported' });
});

test('connect: pinned connection, pairing, read-only sync', async () => {
  const p = newPhone();
  const bridge = fakeBridge(p);
  const s = stores();
  const statuses = [];
  const { grant, sync } = await connectToPhone({ uri: p.uri, deviceName: 'Desk', stores: s, bridge, onStatus: (x) => statuses.push(x), now: NOW });
  await until(() => statuses.some((x) => x.state === 'synced'), 'synced');
  assert.deepEqual(statuses.map((x) => x.state), ['connecting', 'confirm-code', 'paired', 'syncing', 'synced']);
  assert.deepEqual(bridge.calls.connect, [{ hosts: ['192.168.1.20'], port: 48731, fingerprint: toBase64Url(p.link.fingerprint) }]);
  assert.equal(grant.scope, 'read');
  assert.equal((await s.replica.view.get(riderPubkey, 'rides', 'r1')).data.name, 'Hills');
  sync.stop();
  assert.deepEqual(bridge.calls.closed, ['p1']);
});

async function failure(opts) {
  const statuses = [];
  await assert.rejects(connectToPhone({ stores: stores(), onStatus: (x) => statuses.push(x), now: NOW, ...opts }));
  await until(() => statuses.some((x) => x.state === 'failed'));
  return statuses.at(-1).code;
}

test('connect: transport and pin failures reach the screens as codes', async () => {
  const p = newPhone();
  assert.equal(await failure({ uri: p.uri, bridge: null }), 'unavailable');                                  // the web app
  assert.equal(await failure({ uri: p.uri, bridge: fakeBridge(p, { connectResult: { ok: false, code: 'pin-mismatch' } }) }), 'pin-mismatch');
  assert.equal(await failure({ uri: p.uri, bridge: fakeBridge(p, { connectResult: { ok: false, code: 'unreachable' } }) }), 'unreachable');
  assert.equal(await failure({ uri: p.uri, bridge: fakeBridge(p, { connectResult: { ok: false, code: 'something-else' } }) }), 'unreachable');
  const broken = fakeBridge(p);
  broken.connect = async () => { throw new Error('ipc gone'); };
  assert.equal(await failure({ uri: p.uri, bridge: broken }), 'unreachable');
  assert.equal(await failure({ uri: p.uri, bridge: fakeBridge(p), now: NOW + 500 }), 'expired');
  assert.equal(await failure({ uri: 'daftfit://pair?v=2', bridge: fakeBridge(p) }), 'bad-link');
});

test('connect: the phone going away, or sending junk, mid-pairing', async () => {
  let p = newPhone();
  let b = fakeBridge(p, { onHello: (br) => setImmediate(() => br.emit({ type: 'closed', code: 'closed' })) });
  assert.equal(await failure({ uri: p.uri, bridge: b }), 'closed');

  p = newPhone();
  b = fakeBridge(p, { onHello: (br) => setImmediate(() => br.emit({ type: 'message', data: '{not json' })) });
  assert.equal(await failure({ uri: p.uri, bridge: b }), 'bad-message');
  assert.deepEqual(b.calls.closed, ['p1']);

  // events for another connection are ignored
  p = newPhone();
  b = fakeBridge(p);
  const s = stores();
  const statuses = [];
  const pending = connectToPhone({ uri: p.uri, stores: s, bridge: b, onStatus: (x) => statuses.push(x), now: NOW });
  setImmediate(() => b.emit({ id: 'other', type: 'closed', code: 'closed' }));
  await pending;
  await until(() => statuses.some((x) => x.state === 'synced'));
});

test('links the OS hands the app become previews; nothing connects by itself', async () => {
  const p = newPhone();
  const bridge = fakeBridge(p);
  bridge.pendingLink = p.uri;
  const seen = [];
  const stop = onPairingLinks((r) => seen.push(r), bridge);
  await until(() => seen.length === 1, 'pending link');
  bridge.linkFn('daftfit://pair?v=2&junk=1');
  assert.equal(seen[0].ok, true);
  assert.equal(seen[1].code, 'bad-link');
  assert.deepEqual(bridge.calls.connect, []);
  stop();
  assert.equal(bridge.linkFn, null);
  assert.equal(typeof onPairingLinks(() => {}, null), 'function');
});

test('desktop: pins and links are checked in main before anything is dialled', () => {
  const fp = toBase64Url(randomBytes(32));
  assert.deepEqual(checkPin({ hosts: ['192.168.1.20'], port: 48731, fingerprint: fp }).hosts, ['192.168.1.20']);
  const bad = [
    { hosts: ['8.8.8.8'], port: 48731, fingerprint: fp },
    { hosts: ['127.0.0.1'], port: 48731, fingerprint: fp },
    { hosts: ['phone.local'], port: 48731, fingerprint: fp },
    { hosts: [], port: 48731, fingerprint: fp },
    { hosts: ['10.0.0.1', '10.0.0.2', '10.0.0.3'], port: 48731, fingerprint: fp },
    { hosts: ['192.168.1.20'], port: 80, fingerprint: fp },
    { hosts: ['192.168.1.20'], port: '48731', fingerprint: fp },
    { hosts: ['192.168.1.20'], port: 48731, fingerprint: fp.slice(1) },
    { hosts: ['192.168.1.20'], port: 48731, fingerprint: fp.slice(0, -1) + '+' },
    null,
  ];
  for (const pin of bad) assert.throws(() => checkPin(pin), (e) => e.code === 'bad-link', JSON.stringify(pin));
  assert.equal(isPrivateIPv4('172.31.255.255'), true);
  assert.equal(isPrivateIPv4('172.32.0.1'), false);
  for (const check of [isPrivateIPv4, isPrivateInLink]) {   // Tailscale
    assert.deepEqual(['100.63.255.255', '100.64.0.1', '100.127.255.255', '100.128.0.1', '100.064.0.1', '100.64.0'].map(check), [false, true, true, false, false, false]);
  }

  const link = newPhone().uri;
  assert.equal(pairingLinkFromArgv(['/opt/daft', '--no-sandbox', link]), link);
  assert.equal(pairingLinkFromArgv(['/opt/daft', 'daftfit://pair?v=2 &x']), null);
  assert.equal(pairingLinkFromArgv(['/opt/daft', 'daftfit://other']), null);
  assert.equal(pairingLinkFromArgv(['/opt/daft', link + 'x'.repeat(1100)]), null);
  assert.equal(pairingLinkFromArgv(undefined), null);
});

// the app's own QR encoder, drawn to pixels and read back with jsQR
async function qrRoundTrip(text) {
  const { renderQrSvg } = await import('../src/daft-backend/qr-code.js');
  const jsQR = (await import('jsqr')).default;
  const scale = 4, margin = 4;
  const svg = renderQrSvg(text, { moduleSize: 1, margin: 0 });
  const n = Number(svg.match(/viewBox="0 0 (\d+) /)[1]);
  const size = (n + 2 * margin) * scale;
  const px = new Uint8ClampedArray(size * size * 4).fill(255);
  for (const [, x, y] of svg.matchAll(/M(\d+),(\d+)h1v1h-1z/g)) {
    for (let dy = 0; dy < scale; dy++) for (let dx = 0; dx < scale; dx++) {
      const i = (((Number(y) + margin) * scale + dy) * size + (Number(x) + margin) * scale + dx) * 4;
      px[i] = px[i + 1] = px[i + 2] = 0;
    }
  }
  return { version: (n - 17) / 4, read: jsQR(px, size, size)?.data };
}

test('jsQR reads a full pairing link from the app\'s own QR encoder', async () => {
  const uri = newPhone().uri;
  const r = await qrRoundTrip(uri);
  assert.equal(r.read, uri);
  assert.equal(readPairingLink(r.read, { now: NOW }).ok, true);
});

test('the app\'s QR encoder is readable at every size it makes (versions 1-10)', async () => {
  const seen = new Set();
  for (const len of [16, 30, 50, 75, 100, 130, 150, 170, 210, 260]) {
    const text = 'daftfit://pair?' + 'x'.repeat(len - 15);
    const r = await qrRoundTrip(text);
    seen.add(r.version);
    assert.equal(r.read, text, `version ${r.version}`);
  }
  assert.deepEqual([...seen].sort((a, b) => a - b), [1, 2, 3, 4, 5, 6, 7, 8, 9, 10]);
});
