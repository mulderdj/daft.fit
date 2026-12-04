import { test } from 'node:test';
import assert from 'node:assert/strict';
import { createRequire } from 'node:module';
const require = createRequire(import.meta.url);
const { DatabaseSync } = require('node:sqlite');
const { sealJson, openJson, sealAll, sealed } = require('./secrets.js');

const quiet = {log() {}, warn() {}};
const withSecret = (secret, fn) => {
    const old = process.env.SOIGNEUR_SECRET;
    if(secret === null) delete process.env.SOIGNEUR_SECRET; else process.env.SOIGNEUR_SECRET = secret;
    try { return fn(); } finally { if(old === undefined) delete process.env.SOIGNEUR_SECRET; else process.env.SOIGNEUR_SECRET = old; }
};

test('sealed with a secret: unreadable in the database, read back with it', () => withSecret('correct horse battery staple', () => {
    const text = sealJson({apiKey: 'icu-123'});
    assert.ok(sealed(text));
    assert.ok(!text.includes('icu-123'));
    assert.notEqual(sealJson({apiKey: 'icu-123'}), text);          // a new IV each time
    assert.deepEqual(openJson(text), {apiKey: 'icu-123'});
}));

test('without a secret: plain JSON, and plain JSON is always readable', () => {
    const plain = withSecret(null, () => sealJson({apiKey: 'k'}));
    assert.equal(plain, '{"apiKey":"k"}');
    withSecret('s', () => assert.deepEqual(openJson(plain), {apiKey: 'k'}));
});

test('the wrong secret, or none, cannot open it', () => {
    const text = withSecret('one', () => sealJson({apiKey: 'k'}));
    withSecret('two', () => assert.throws(() => openJson(text)));
    withSecret(null, () => assert.throws(() => openJson(text), /SOIGNEUR_SECRET/));
});

test('on start, keys stored plain are sealed once', () => {
    const db = new DatabaseSync(':memory:');
    db.exec('CREATE TABLE connections (user_id TEXT, service TEXT, data TEXT, PRIMARY KEY (user_id, service))');
    db.prepare('INSERT INTO connections VALUES (?, ?, ?)').run('u1', 'intervals', '{"apiKey":"icu-1"}');
    db.prepare('INSERT INTO connections VALUES (?, ?, ?)').run('u1', 'garmin', '{"apiKey":"g-1"}');
    assert.equal(withSecret(null, () => sealAll(db, quiet)), 0);    // no secret: left as is
    withSecret('s3cret', () => {
        assert.equal(sealAll(db, quiet), 2);
        assert.equal(sealAll(db, quiet), 0);                         // once
        const rows = db.prepare('SELECT data FROM connections ORDER BY service').all();
        assert.ok(rows.every(r => sealed(r.data) && !r.data.includes('apiKey')));
        assert.deepEqual(rows.map(r => openJson(r.data).apiKey), ['g-1', 'icu-1']);
    });
});

test('sealAll also seals plaintext 2FA secrets in users when table exists', () => {
    const db = new DatabaseSync(':memory:');
    db.exec('CREATE TABLE connections (user_id TEXT, service TEXT, data TEXT, PRIMARY KEY (user_id, service))');
    db.exec('CREATE TABLE users (id TEXT PRIMARY KEY, totp_secret TEXT, totp_pending TEXT)');
    db.prepare('INSERT INTO users VALUES (?, ?, ?)').run('u1', '{"secret":"S1"}', '{"secret":"P1"}');
    assert.equal(withSecret(null, () => sealAll(db, quiet)), 0);
    withSecret('s3cret', () => {
        assert.equal(sealAll(db, quiet), 2);
        assert.equal(sealAll(db, quiet), 0);
        const row = db.prepare('SELECT totp_secret, totp_pending FROM users WHERE id = ?').get('u1');
        assert.ok(sealed(row.totp_secret) && sealed(row.totp_pending));
        assert.deepEqual(openJson(row.totp_secret), {secret: 'S1'});
        assert.deepEqual(openJson(row.totp_pending), {secret: 'P1'});
    });
});
