import { test } from 'node:test';
import assert from 'node:assert/strict';
import { createRequire } from 'node:module';
const require = createRequire(import.meta.url);
const { createApp } = require('./app.js');
const totp = require('./totp.js');

const PW = 'ride-the-col-42';
const quiet = {log() {}, warn() {}};

async function start(options = {}) {
    const app = createApp({log: quiet, ...options});
    await new Promise(r => app.server.listen(0, '127.0.0.1', r));
    const base = `http://127.0.0.1:${app.server.address().port}`;
    const call = async (method, path, {token, body} = {}) => {
        const res = await fetch(base + path, {
            method,
            headers: {...(body ? {'content-type': 'application/json'} : {}), ...(token ? {authorization: `Bearer ${token}`} : {})},
            body: body ? JSON.stringify(body) : undefined,
        });
        let json = null; try { json = await res.json(); } catch(e) {}
        return {status: res.status, json};
    };
    const stop = () => app.close?.() ?? app.server.close();
    return {app, call, stop};
}

// the admin, set up and signed in
async function admin(call) {
    return (await call('POST', '/api/auth/register', {body: {username: 'dj', password: PW}})).json.token;
}

// switch two-step sign-in on; returns the secret and the backup codes
async function enable(call, token) {
    const setup = (await call('POST', '/api/me/2fa/setup', {token, body: {}})).json;
    const secret = setup.secret.replace(/\s/g, '');
    const on = await call('POST', '/api/me/2fa/enable', {token, body: {code: totp.codeAt(secret, totp.stepOf())}});
    assert.equal(on.status, 200);
    return {secret, setup, backupCodes: on.json.backupCodes};
}

test('passwords: 12 characters, not common, not the username', async (t) => {
    const {call, stop} = await start();
    t.after(stop);
    for(const password of ['short-pw', 'password1234', 'Password2024!', 'qwertyuiop12', 'dj-is-my-name-ok'.replace('dj-is', 'djx-dj')]) {
        const r = await call('POST', '/api/auth/register', {body: {username: 'djx', password}});
        assert.equal(r.status, 400, password);
        assert.equal(r.json.reason, 'weak-password');
    }
    assert.equal((await call('POST', '/api/auth/register', {body: {username: 'djx', password: PW}})).status, 201);
});

test('two-step sign-in: set up, then the password alone is not enough', async (t) => {
    const {call, stop} = await start();
    t.after(stop);
    const token = await admin(call);
    const {secret, setup, backupCodes} = await enable(call, token);
    assert.match(setup.uri, /^otpauth:\/\/totp\/Soigneur%20Studio%3Adj\?secret=[A-Z2-7]+&issuer=Soigneur%20Studio/);
    assert.equal(backupCodes.length, 10);
    assert.deepEqual((await call('GET', '/api/me/2fa', {token})).json, {enabled: true, required: false, backupCodesLeft: 10});
    assert.equal((await call('GET', '/api/me', {token})).json.user.twoFactor, true);

    const noCode = await call('POST', '/api/auth/login', {body: {username: 'dj', password: PW}});
    assert.equal(noCode.status, 401);
    assert.equal(noCode.json.reason, 'two-factor');
    assert.equal((await call('POST', '/api/auth/login', {body: {username: 'dj', password: PW, code: '000000'}})).status, 401);
    // a code from the next step (the one used to switch on can't be used again)
    const next = totp.codeAt(secret, totp.stepOf() + 1);
    assert.equal((await call('POST', '/api/auth/login', {body: {username: 'dj', password: PW, code: next}})).status, 200);
    assert.equal((await call('POST', '/api/auth/login', {body: {username: 'dj', password: PW, code: next}})).status, 401);   // once
});

test('backup codes work once each; the admin can reset a lost phone', async (t) => {
    const {call, stop} = await start();
    t.after(stop);
    const token = await admin(call);
    await call('POST', '/api/users', {token, body: {username: 'ane', password: PW}});
    const ane = (await call('POST', '/api/auth/login', {body: {username: 'ane', password: PW}})).json.token;
    const {backupCodes} = await enable(call, ane);
    const code = backupCodes[3].toUpperCase();                      // typed in capitals: fine
    assert.equal((await call('POST', '/api/auth/login', {body: {username: 'ane', password: PW, code}})).status, 200);
    assert.equal((await call('POST', '/api/auth/login', {body: {username: 'ane', password: PW, code}})).status, 401);

    const id = (await call('GET', '/api/users', {token})).json.users.find(u => u.username === 'ane').id;
    assert.equal((await call('PATCH', `/api/users/${id}`, {token, body: {resetTwoFactor: true}})).json.user.twoFactor, false);
    assert.equal((await call('POST', '/api/auth/login', {body: {username: 'ane', password: PW}})).status, 200);
});

test('switching off needs the password', async (t) => {
    const {call, stop} = await start();
    t.after(stop);
    const token = await admin(call);
    await enable(call, token);
    assert.equal((await call('POST', '/api/me/2fa/disable', {token, body: {password: 'wrong-password-x'}})).status, 403);
    assert.equal((await call('POST', '/api/me/2fa/disable', {token, body: {password: PW}})).json.enabled, false);
    assert.equal((await call('POST', '/api/auth/login', {body: {username: 'dj', password: PW}})).status, 200);
});

test('TWO_FACTOR=admin: the admin can only set it up until it is on, and cannot switch it off', async (t) => {
    const {call, stop} = await start({twoFactor: 'admin'});
    t.after(stop);
    const token = await admin(call);
    const me = (await call('GET', '/api/me', {token})).json.user;
    assert.equal(me.twoFactorRequired, true);
    const blocked = await call('GET', '/api/users', {token});
    assert.equal(blocked.status, 403);
    assert.equal(blocked.json.reason, 'two-factor-setup');
    await call('POST', '/api/users', {token, body: {username: 'ane', password: PW}});   // blocked too
    await enable(call, token);
    assert.equal((await call('GET', '/api/users', {token})).status, 200);
    assert.equal((await call('POST', '/api/me/2fa/disable', {token, body: {password: PW}})).status, 409);
    // riders aren't held to it
    await call('POST', '/api/users', {token, body: {username: 'ane', password: PW}});
    const ane = (await call('POST', '/api/auth/login', {body: {username: 'ane', password: PW}})).json;
    assert.equal(ane.user.twoFactorRequired, false);
    assert.equal((await call('GET', '/api/me/profile', {token: ane.token})).status !== 403, true);
});

test('the secret is stored sealed when SOIGNEUR_SECRET is set', async (t) => {
    process.env.SOIGNEUR_SECRET = 'two-factor-test-secret';
    t.after(() => { delete process.env.SOIGNEUR_SECRET; });
    const {app, call, stop} = await start();
    t.after(stop);
    const token = await admin(call);
    const {secret} = await enable(call, token);
    const row = app.db.prepare("SELECT totp_secret FROM users WHERE username = 'dj'").get();
    assert.ok(row.totp_secret.startsWith('enc1:'));
    assert.ok(!row.totp_secret.includes(secret));
});

test('concurrent logins cannot replay the same TOTP or backup code', async (t) => {
    const {call, stop} = await start();
    t.after(stop);
    const token = await admin(call);
    const {secret, backupCodes} = await enable(call, token);
    const code = totp.codeAt(secret, totp.stepOf() + 1);
    const [r1, r2] = await Promise.all([
        call('POST', '/api/auth/login', {body: {username: 'dj', password: PW, code}}),
        call('POST', '/api/auth/login', {body: {username: 'dj', password: PW, code}}),
    ]);
    assert.deepEqual([r1.status, r2.status].sort((a, b) => a - b), [200, 401]);

    const backup = backupCodes[0];
    const [b1, b2] = await Promise.all([
        call('POST', '/api/auth/login', {body: {username: 'dj', password: PW, code: backup}}),
        call('POST', '/api/auth/login', {body: {username: 'dj', password: PW, code: backup}}),
    ]);
    assert.deepEqual([b1.status, b2.status].sort((a, b) => a - b), [200, 401]);
});
