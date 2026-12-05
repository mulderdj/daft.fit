// SPIKE (Phase 3, Batch 0) — throwaway prototype, not app code.
//
// daftfit://pair v2: a computer enrolls as a *device* of the rider's phone,
// with read-only access. The rider's root key never leaves the phone.
//
//   QR (phone shows)  v=2 h=<private IPv4,…> p=<port> fp=<sha256(cert DER)>
//                     pk=<phone ephemeral X25519> t=<128-bit token> exp=<unix> m=view
//   hello (computer)  ephemeral X25519 + device pubkey (secp256k1/Nostr) +
//                     MAC (proves it saw the QR) + Schnorr signature (binds the device key)
//   code              6 digits from the shared secret and transcript, shown on both screens
//   approve (phone)   rider taps Allow; the phone records a read-only grant for the device key
//   channel           AES-256-GCM, a key per direction, strict sequence numbers, transcript as AAD
//
// Crypto: X25519 (ECDH), HKDF-SHA256, HMAC-SHA256, AES-256-GCM, Schnorr —
// all from the audited @noble libraries already in the tree via nostr-tools.

import { x25519 } from '@noble/curves/ed25519.js';
import { schnorr } from '@noble/curves/secp256k1.js';
import { hkdf } from '@noble/hashes/hkdf.js';
import { hmac } from '@noble/hashes/hmac.js';
import { sha256 } from '@noble/hashes/sha2.js';
import { gcm } from '@noble/ciphers/aes.js';
import { randomBytes, concatBytes, utf8ToBytes, equalBytes } from '@noble/ciphers/utils.js';

export const SCHEME = 'daftfit://pair';
export const VERSION = 2;
export const MAX_TTL_SECONDS = 600;
export const MAX_BAD_ATTEMPTS = 5;
const PARAMS = ['v', 'h', 'p', 'fp', 'pk', 't', 'exp', 'm'];

// ---------- base64url ----------
export const b64u = {
    enc: bytes => Buffer.from(bytes).toString('base64url'),
    dec(text, len) {
        if(typeof text !== 'string' || !/^[A-Za-z0-9_-]+$/.test(text)) throw new Error('Malformed base64url');
        const out = new Uint8Array(Buffer.from(text, 'base64url'));
        if(out.length !== len || b64u.enc(out) !== text) throw new Error(`Expected ${len} bytes`);
        return out;
    },
};

// ---------- the QR link ----------
function privateIPv4(ip) {
    const m = /^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$/.exec(ip);
    if(!m) return false;
    const o = m.slice(1).map(Number);
    if(o.some((n, i) => n > 255 || String(n) !== m[i + 1])) return false;   // no leading zeros
    return o[0] === 10 || (o[0] === 172 && o[1] >= 16 && o[1] <= 31) || (o[0] === 192 && o[1] === 168);
}

export function encodeLink(q) {
    const p = new URLSearchParams();
    p.set('v', String(VERSION));
    p.set('h', q.hosts.join(','));
    p.set('p', String(q.port));
    p.set('fp', b64u.enc(q.fingerprint));
    p.set('pk', b64u.enc(q.phoneEphPub));
    p.set('t', b64u.enc(q.token));
    p.set('exp', String(q.exp));
    p.set('m', q.mode);
    return `${SCHEME}?${p}`;
}

export function parseLink(input, {nowSec = Math.floor(Date.now() / 1000)} = {}) {
    const raw = String(input ?? '').trim();
    if(!raw.startsWith(`${SCHEME}?`)) throw new Error('Not a daftfit pairing link');
    const params = new URLSearchParams(raw.slice(SCHEME.length + 1));
    const seen = new Set();
    for(const k of params.keys()) {
        if(!PARAMS.includes(k)) throw new Error(`Unexpected parameter: ${k}`);
        if(seen.has(k)) throw new Error(`Duplicate parameter: ${k}`);
        seen.add(k);
    }
    for(const k of PARAMS) if(!seen.has(k)) throw new Error(`Missing parameter: ${k}`);
    if(params.get('v') !== String(VERSION)) throw new Error('Unsupported version');
    const hosts = params.get('h').split(',');
    if(hosts.length < 1 || hosts.length > 2 || !hosts.every(privateIPv4)) throw new Error('Address must be a private IPv4 address');
    const port = Number(params.get('p'));
    if(!/^\d{4,5}$/.test(params.get('p')) || port < 1024 || port > 65535) throw new Error('Bad port');
    const exp = Number(params.get('exp'));
    if(!/^\d{10}$/.test(params.get('exp'))) throw new Error('Bad expiry');
    if(exp <= nowSec) throw new Error('This pairing code has expired');
    if(exp > nowSec + MAX_TTL_SECONDS) throw new Error('Expiry too far ahead');
    if(params.get('m') !== 'view') throw new Error('Unsupported mode');
    return {
        hosts, port, exp, mode: 'view',
        fingerprint: b64u.dec(params.get('fp'), 32),
        phoneEphPub: b64u.dec(params.get('pk'), 32),
        token: b64u.dec(params.get('t'), 16),
    };
}

// ---------- transcript and keys ----------
const len16 = b => { const o = new Uint8Array(2); new DataView(o.buffer).setUint16(0, b.length); return o; };
const field = b => concatBytes(len16(b), b);

export function transcriptHash(q, desktopEphPub, devicePub) {
    return sha256(concatBytes(
        field(utf8ToBytes('daftfit-pair-v2')),
        field(utf8ToBytes(String(VERSION))),
        field(q.fingerprint),
        field(q.phoneEphPub),
        field(desktopEphPub),
        field(devicePub),
        field(utf8ToBytes(q.mode)),
        field(utf8ToBytes(String(q.exp))),
        field(utf8ToBytes(q.hosts.join(','))),
        field(utf8ToBytes(String(q.port))),
    ));
}

// token as HKDF salt: only someone who saw the QR derives the same keys
export function deriveKeys(shared, token, th) {
    const okm = hkdf(sha256, shared, token, concatBytes(utf8ToBytes('daftfit pair v2 keys'), th), 96 + 4);
    const sasNum = new DataView(okm.buffer, okm.byteOffset + 96, 4).getUint32(0) % 1_000_000;
    return {
        d2p: okm.slice(0, 32), p2d: okm.slice(32, 64), confirm: okm.slice(64, 96),
        code: String(sasNum).padStart(6, '0'),
    };
}

const helloMac = (k, th) => hmac(sha256, k.confirm, concatBytes(utf8ToBytes('hello'), th));

// ---------- AEAD channel ----------
export function channel(sendKey, recvKey, th) {
    let sendSeq = 0n, recvSeq = 0n;
    const nonce = seq => { const n = new Uint8Array(12); new DataView(n.buffer).setBigUint64(4, seq); return n; };
    const aad = seq => concatBytes(th, nonce(seq));
    return {
        seal(obj) {
            const seq = sendSeq++;
            const ct = gcm(sendKey, nonce(seq), aad(seq)).encrypt(utf8ToBytes(JSON.stringify(obj)));
            return {seq: Number(seq), ct: b64u.enc(ct)};
        },
        open(frame) {
            if(BigInt(frame.seq) !== recvSeq) throw new Error('Out-of-order or replayed frame');
            const pt = gcm(recvKey, nonce(recvSeq), aad(recvSeq)).decrypt(new Uint8Array(Buffer.from(frame.ct, 'base64url')));
            recvSeq++;
            return JSON.parse(new TextDecoder().decode(pt));
        },
        wipe() { sendKey.fill(0); recvKey.fill(0); },
    };
}

// ---------- phone side ----------
export function createPhonePairing({certFingerprint, hosts, port, riderPubkey, nowSec = Math.floor(Date.now() / 1000), ttl = 180}) {
    const ephSk = x25519.utils.randomSecretKey();
    const q = {hosts, port, exp: nowSec + ttl, mode: 'view', fingerprint: certFingerprint,
               phoneEphPub: x25519.getPublicKey(ephSk), token: randomBytes(16)};
    let state = 'open';      // open → awaiting-approval → enrolled | closed
    let bad = 0, pending = null;
    return {
        link: encodeLink(q),
        get state() { return state; },
        // the computer's hello; returns the code to show next to "Allow …?"
        hello(msg, now = Math.floor(Date.now() / 1000)) {
            if(state !== 'open') throw new Error('Pairing code already used');
            if(now >= q.exp) { state = 'closed'; throw new Error('This pairing code has expired'); }
            const desktopEphPub = b64u.dec(msg.epk, 32);
            const devicePub = b64u.dec(msg.device, 32);
            const th = transcriptHash(q, desktopEphPub, devicePub);
            const shared = x25519.getSharedSecret(ephSk, desktopEphPub);
            const k = deriveKeys(shared, q.token, th);
            shared.fill(0);
            const ok = equalBytes(helloMac(k, th), b64u.dec(msg.mac, 32)) &&
                       schnorr.verify(b64u.dec(msg.sig, 64), th, devicePub);
            if(!ok) {
                if(++bad >= MAX_BAD_ATTEMPTS) { state = 'closed'; ephSk.fill(0); q.token.fill(0); }
                throw new Error('Pairing proof rejected');
            }
            state = 'awaiting-approval';
            pending = {k, th, devicePub, name: String(msg.name ?? 'Computer').slice(0, 60)};
            return {code: k.code, name: pending.name};
        },
        // the rider tapped Allow: a read-only grant for this device key, sent over the channel
        approve(grants) {
            if(state !== 'awaiting-approval') throw new Error('Nothing to approve');
            const {k, th, devicePub, name} = pending;
            const grant = {device: b64u.enc(devicePub), name, scope: 'read', rider: riderPubkey, issuedAt: Math.floor(Date.now() / 1000)};
            grants.set(grant.device, grant);
            const ch = channel(k.p2d, k.d2p, th);
            state = 'enrolled';
            ephSk.fill(0); q.token.fill(0); k.confirm.fill(0);
            return {channel: ch, frame: ch.seal({type: 'approved', grant})};
        },
        deny() { state = 'closed'; ephSk.fill(0); q.token.fill(0); pending?.k.d2p.fill(0); pending?.k.p2d.fill(0); },
    };
}

// ---------- computer side ----------
export function createDesktopPairing({link, deviceSk, name, nowSec}) {
    const q = parseLink(link, {nowSec});
    const ephSk = x25519.utils.randomSecretKey();
    const epk = x25519.getPublicKey(ephSk);
    const devicePub = schnorr.getPublicKey(deviceSk);
    const th = transcriptHash(q, epk, devicePub);
    const shared = x25519.getSharedSecret(ephSk, q.phoneEphPub);
    const k = deriveKeys(shared, q.token, th);
    shared.fill(0); ephSk.fill(0);
    const hello = {type: 'hello', epk: b64u.enc(epk), device: b64u.enc(devicePub), name,
                   mac: b64u.enc(helloMac(k, th)), sig: b64u.enc(schnorr.sign(th, deviceSk))};
    return {
        pin: {hosts: q.hosts, port: q.port, fingerprint: q.fingerprint},   // what Electron pins
        code: k.code,
        hello,
        channel: () => channel(k.d2p, k.p2d, th),
    };
}

// ---------- the phone relay's rule for enrolled devices ----------
// NIP-42-style: the device signs in with its own key; read-only grants may
// REQ but never publish as the rider.
export function authorize(grants, devicePubB64, verb) {
    const g = grants.get(devicePubB64);
    if(!g) return {ok: false, reason: 'auth-required: unknown device'};
    if(verb === 'REQ' || verb === 'CLOSE') return {ok: true};
    return {ok: false, reason: 'restricted: read-only device'};
}
