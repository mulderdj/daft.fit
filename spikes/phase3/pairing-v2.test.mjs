// SPIKE tests: node --test spikes/phase3/pairing-v2.test.mjs
import test from 'node:test';
import assert from 'node:assert/strict';
import { schnorr } from '@noble/curves/secp256k1.js';
import { randomBytes } from '@noble/ciphers/utils.js';
import { createPhonePairing, createDesktopPairing, parseLink, encodeLink, authorize, b64u } from './pairing-v2.mjs';

const now = () => Math.floor(Date.now() / 1000);
const riderSk = schnorr.utils.randomSecretKey();
const riderSkHex = Buffer.from(riderSk).toString('hex');
const riderPub = Buffer.from(schnorr.getPublicKey(riderSk)).toString('hex');
const phone = () => createPhonePairing({certFingerprint: randomBytes(32), hosts: ['192.168.1.20', '10.0.0.5'], port: 48731, riderPubkey: riderPub});

test('enrolls a separate device key, read-only, and the codes match', () => {
    const p = phone();
    const deviceSk = schnorr.utils.randomSecretKey();
    const d = createDesktopPairing({link: p.link, deviceSk, name: 'DJ-PC'});
    const shown = p.hello(d.hello);
    assert.equal(shown.code, d.code);
    assert.match(d.code, /^\d{6}$/);
    assert.equal(shown.name, 'DJ-PC');

    const grants = new Map();
    const {channel: phoneCh, frame} = p.approve(grants);
    const deskCh = d.channel();
    const msg = deskCh.open(frame);
    assert.equal(msg.grant.scope, 'read');
    assert.equal(msg.grant.device, b64u.enc(schnorr.getPublicKey(deviceSk)));
    assert.equal(p.state, 'enrolled');

    // the phone sends the rider's data inside the session; never the root key
    const data = phoneCh.seal({type: 'sync', rides: [{id: 'r1', tss: 50}]});
    assert.deepEqual(deskCh.open(data).rides, [{id: 'r1', tss: 50}]);
    for(const f of [JSON.stringify(d.hello), JSON.stringify(frame), JSON.stringify(data), JSON.stringify(msg)]) {
        assert.ok(!f.includes(riderSkHex), 'root secret must never appear');
    }

    // the relay rule: the device reads, it never publishes as the rider
    assert.deepEqual(authorize(grants, msg.grant.device, 'REQ'), {ok: true});
    assert.equal(authorize(grants, msg.grant.device, 'EVENT').ok, false);
    assert.equal(authorize(grants, b64u.enc(randomBytes(32)), 'REQ').ok, false);
});

test('the code is single-use: a second hello, even a valid one, is refused', () => {
    const p = phone();
    p.hello(createDesktopPairing({link: p.link, deviceSk: schnorr.utils.randomSecretKey(), name: 'A'}).hello);
    assert.throws(() => p.hello(createDesktopPairing({link: p.link, deviceSk: schnorr.utils.randomSecretKey(), name: 'B'}).hello), /already used/);
});

test('without the QR token (or with a forged device signature) the proof fails; 5 failures close it', () => {
    const p = phone();
    const q = parseLink(p.link);
    const other = encodeLink({...q, token: randomBytes(16)});           // everything but the token
    const wrong = createDesktopPairing({link: other, deviceSk: schnorr.utils.randomSecretKey(), name: 'X'});
    assert.throws(() => p.hello(wrong.hello), /rejected/);

    const good = createDesktopPairing({link: p.link, deviceSk: schnorr.utils.randomSecretKey(), name: 'Y'});
    const forged = {...good.hello, device: b64u.enc(schnorr.getPublicKey(schnorr.utils.randomSecretKey()))};
    assert.throws(() => p.hello(forged), /rejected/);
    for(let i = 0; i < 3; i++) assert.throws(() => p.hello(wrong.hello));
    assert.equal(p.state, 'closed');
    assert.throws(() => p.hello(good.hello), /already used/);
});

test('an expired code is refused by both sides', () => {
    const p = phone();
    assert.throws(() => createDesktopPairing({link: p.link, deviceSk: schnorr.utils.randomSecretKey(), name: 'L', nowSec: now() + 181}), /expired/);
    const d = createDesktopPairing({link: p.link, deviceSk: schnorr.utils.randomSecretKey(), name: 'L'});
    assert.throws(() => p.hello(d.hello, now() + 181), /expired/);
});

test('frames: tampered, replayed or reordered ones are rejected', () => {
    const p = phone();
    const d = createDesktopPairing({link: p.link, deviceSk: schnorr.utils.randomSecretKey(), name: 'Z'});
    p.hello(d.hello);
    const {channel: ph, frame} = p.approve(new Map());
    const dc = d.channel();
    dc.open(frame);
    const f1 = ph.seal({n: 1}), f2 = ph.seal({n: 2});
    assert.throws(() => dc.open(f2), /Out-of-order/);
    const bad = {...f1, ct: f1.ct.slice(0, -2) + (f1.ct.endsWith('A') ? 'BA' : 'AA')};
    assert.throws(() => dc.open(bad));
    assert.equal(dc.open(f1).n, 1);
    assert.throws(() => dc.open(f1), /Out-of-order/);
    // a frame from one direction can't be fed back the other way
    const back = dc.seal({n: 9});
    assert.throws(() => dc.open({...back, seq: 2}));
});

test('strict link parsing', () => {
    const p = phone();
    const ok = parseLink(p.link);
    assert.deepEqual(ok.hosts, ['192.168.1.20', '10.0.0.5']);
    const bad = [
        p.link + '&x=1',                                   // unknown parameter
        p.link + '&p=1234',                                // duplicate
        p.link.replace('m=view', 'm=full'),                // root-key mode is gone
        p.link.replace('192.168.1.20', '8.8.8.8'),         // public address
        p.link.replace('192.168.1.20', '192.168.01.20'),   // leading zero
        p.link.replace('p=48731', 'p=80'),                 // privileged port
        p.link.replace(/fp=[^&]+/, 'fp=abc'),              // wrong length
        p.link.replace(/t=[^&]+/, 't=' + 'A'.repeat(21) + '='), // not base64url
        p.link.replace('v=2', 'v=1'),
        'https://example.org/?v=2',
    ];
    for(const link of bad) assert.throws(() => parseLink(link), undefined, link);
    assert.ok(p.link.length < 260, `link is ${p.link.length} chars (QR v10-L holds ~271)`);
});
