//
// The riders' keys for other services (intervals.icu API keys, Garmin and
// Strava tokens; table connections, column data), sealed with AES-256-GCM.
//
// The key comes from SOIGNEUR_SECRET (.env, passed to the container), never
// from the data volume: a copied volume or backup is of no use without it.
// Any long random text works; `openssl rand -base64 32` makes one.
//
//   sealJson(obj)    -> 'enc1:<base64 iv|tag|ciphertext>' (plain JSON without a secret)
//   openJson(text)   -> the object; plain JSON (written before) is read as is
//   sealAll(db)      on start: seals what is still plain, once a secret is set
//
// Losing SOIGNEUR_SECRET means reconnecting the services (the keys can't be
// read back); everything else in the database is unaffected.
//

'use strict';

const crypto = require('node:crypto');

const PREFIX = 'enc1:';
let cached = {secret: null, key: null};

function key() {
    const secret = process.env.SOIGNEUR_SECRET ?? '';
    if(!secret) return null;
    if(cached.secret !== secret) {
        // a key from any text: HKDF with a fixed purpose, so the same secret can't be reused across meanings
        cached = {secret, key: Buffer.from(crypto.hkdfSync('sha256', secret, 'soigneur-studio', 'connections v1', 32))};
    }
    return cached.key;
}

function sealed(text) {
    return typeof text === 'string' && text.startsWith(PREFIX);
}

function sealJson(obj) {
    const json = JSON.stringify(obj);
    const k = key();
    if(!k) return json;
    const iv = crypto.randomBytes(12);
    const cipher = crypto.createCipheriv('aes-256-gcm', k, iv);
    const body = Buffer.concat([cipher.update(json, 'utf8'), cipher.final()]);
    return PREFIX + Buffer.concat([iv, cipher.getAuthTag(), body]).toString('base64');
}

function openJson(text) {
    if(!sealed(text)) return JSON.parse(text);
    const k = key();
    if(!k) throw new Error('This key is sealed, and SOIGNEUR_SECRET is not set: set it again, or reconnect the service.');
    const raw = Buffer.from(text.slice(PREFIX.length), 'base64');
    const decipher = crypto.createDecipheriv('aes-256-gcm', k, raw.subarray(0, 12));
    decipher.setAuthTag(raw.subarray(12, 28));
    return JSON.parse(Buffer.concat([decipher.update(raw.subarray(28)), decipher.final()]).toString('utf8'));
}

// seals every connection still stored in plain JSON; returns how many.
// Without a secret it only warns when there is something to protect.
function sealAll(db, log = console) {
    const rows = db.prepare('SELECT user_id, service, data FROM connections').all();
    const plain = rows.filter(r => !sealed(r.data));
    const hasUsers = !!db.prepare("SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'users'").get();
    const totpRows = hasUsers
        ? db.prepare('SELECT id, totp_secret, totp_pending FROM users WHERE totp_secret IS NOT NULL OR totp_pending IS NOT NULL').all()
        : [];
    const plainTotp = totpRows.reduce((n, r) => n + (r.totp_secret && !sealed(r.totp_secret) ? 1 : 0) + (r.totp_pending && !sealed(r.totp_pending) ? 1 : 0), 0);
    if(!key()) {
        if(rows.length || plainTotp) log.warn(`SOIGNEUR_SECRET is not set: ${rows.length} service key(s) and ${plainTotp} 2FA secret(s) are stored unencrypted.`);
        return 0;
    }
    const update = db.prepare('UPDATE connections SET data = ? WHERE user_id = ? AND service = ?');
    for(const r of plain) update.run(sealJson(JSON.parse(r.data)), r.user_id, r.service);
    // Garmin's 24-hour tokens (garmin-sync.js), when that table is there
    let tokens = 0;
    if(db.prepare("SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'garmin_sync'").get()) {
        const seal = db.prepare('UPDATE garmin_sync SET token = ? WHERE user_id = ?');
        for(const r of db.prepare('SELECT user_id, token FROM garmin_sync WHERE token IS NOT NULL').all()) {
            if(!sealed(r.token)) { seal.run(sealJson({token: r.token}), r.user_id); tokens++; }
        }
    }
    let totpSealed = 0;
    if(hasUsers && plainTotp) {
        const sealSecret = db.prepare('UPDATE users SET totp_secret = ? WHERE id = ?');
        const sealPending = db.prepare('UPDATE users SET totp_pending = ? WHERE id = ?');
        for(const r of totpRows) {
            if(r.totp_secret && !sealed(r.totp_secret)) { sealSecret.run(sealJson(JSON.parse(r.totp_secret)), r.id); totpSealed++; }
            if(r.totp_pending && !sealed(r.totp_pending)) { sealPending.run(sealJson(JSON.parse(r.totp_pending)), r.id); totpSealed++; }
        }
    }
    if(plain.length + tokens + totpSealed) log.log(`Sealed ${plain.length} service key(s), ${tokens} token(s) and ${totpSealed} 2FA secret(s) with SOIGNEUR_SECRET.`);
    return plain.length + tokens + totpSealed;
}

module.exports = { sealJson, openJson, sealAll, sealed };
