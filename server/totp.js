//
// Two-step sign-in: time-based one-time codes (TOTP, RFC 6238: HMAC-SHA1,
// 30 s steps, 6 digits), which every authenticator app reads from an
// otpauth:// link, and one-time backup codes for a lost phone.
//

'use strict';

const crypto = require('node:crypto');

const STEP_S = 30;
const DIGITS = 6;
const WINDOW = 1;              // a code from the step before or after counts too (clock drift)
const B32 = 'ABCDEFGHIJKLMNOPQRSTUVWXYZ234567';

function base32(buf) {
    let bits = 0, value = 0, out = '';
    for(const byte of buf) {
        value = (value << 8) | byte; bits += 8;
        while(bits >= 5) { out += B32[(value >>> (bits - 5)) & 31]; bits -= 5; }
    }
    if(bits > 0) out += B32[(value << (5 - bits)) & 31];
    return out;
}

function unbase32(text) {
    const clean = String(text).toUpperCase().replace(/[^A-Z2-7]/g, '');
    let bits = 0, value = 0;
    const out = [];
    for(const ch of clean) {
        value = (value << 5) | B32.indexOf(ch); bits += 5;
        if(bits >= 8) { out.push((value >>> (bits - 8)) & 255); bits -= 8; }
    }
    return Buffer.from(out);
}

function newSecret() {
    return base32(crypto.randomBytes(20));        // 160 bits, as RFC 4226 recommends
}

function codeAt(secret, step) {
    const msg = Buffer.alloc(8);
    msg.writeBigUInt64BE(BigInt(step));
    const h = crypto.createHmac('sha1', unbase32(secret)).update(msg).digest();
    const o = h[h.length - 1] & 15;
    const n = ((h[o] & 127) << 24) | (h[o + 1] << 16) | (h[o + 2] << 8) | h[o + 3];
    return String(n % 10 ** DIGITS).padStart(DIGITS, '0');
}

const stepOf = (ms = Date.now()) => Math.floor(ms / 1000 / STEP_S);

/**
 * The step a code belongs to, or null. A step at or before `lastStep` (a
 * code already used) doesn't count again.
 */
function verify(secret, code, {now = Date.now(), lastStep = -1} = {}) {
    const c = String(code ?? '').replace(/\s+/g, '');
    if(!/^\d{6}$/.test(c)) return null;
    const s = stepOf(now);
    for(let d = -WINDOW; d <= WINDOW; d++) {
        const step = s + d;
        if(step <= lastStep) continue;
        const want = codeAt(secret, step);
        if(crypto.timingSafeEqual(Buffer.from(want), Buffer.from(c))) return step;
    }
    return null;
}

function otpauthUri(secret, account, issuer = 'Soigneur Studio') {
    const label = encodeURIComponent(`${issuer}:${account}`);
    return `otpauth://totp/${label}?secret=${secret}&issuer=${encodeURIComponent(issuer)}&algorithm=SHA1&digits=${DIGITS}&period=${STEP_S}`;
}

// ten backup codes like 7k3m-p9xq: shown once, stored as hashes
function newBackupCodes(n = 10) {
    const alphabet = 'abcdefghjkmnpqrstuvwxyz23456789';
    const one = () => Array.from(crypto.randomBytes(8), b => alphabet[b % alphabet.length]).join('').replace(/^(.{4})/, '$1-');
    return Array.from({length: n}, one);
}

const hashBackup = code => crypto.createHash('sha256').update(String(code).toLowerCase().replace(/[^a-z0-9]/g, '')).digest('hex');

module.exports = { newSecret, verify, codeAt, stepOf, otpauthUri, newBackupCodes, hashBackup, base32, unbase32 };
