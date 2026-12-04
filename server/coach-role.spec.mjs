// node --test server/coach-role.spec.mjs
// The coach role: an account that follows its athletes and records no rides.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { createRequire } from 'node:module';
const require = createRequire(import.meta.url);
const { createApp, hashPassword } = require('./app.js');
const { DatabaseSync } = require('node:sqlite');

async function start(t, options = {}) {
    const app = createApp({allowSignup: true, ...options});
    await new Promise(r => app.server.listen(0, r));
    const base = `http://127.0.0.1:${app.server.address().port}`;
    const call = async (method, p, {token, body, athlete} = {}) => {
        const res = await fetch(base + p, {
            method,
            headers: {
                ...(body !== undefined ? {'Content-Type': 'application/json'} : {}),
                ...(token ? {Authorization: `Bearer ${token}`} : {}),
                ...(athlete ? {'X-Soigneur-Athlete': athlete} : {}),
            },
            body: body !== undefined ? JSON.stringify(body) : undefined,
        });
        const text = await res.text();
        return {status: res.status, json: text ? JSON.parse(text) : null};
    };
    t.after(() => app.close());
    return {app, call};
}

const login = async (call, username) =>
    (await call('POST', '/api/auth/login', {body: {username, password: 'ride-the-col-42'}})).json.token;

test('an admin makes and changes coach accounts; other roles fall back to rider', async t => {
    const {call} = await start(t);
    const admin = (await call('POST', '/api/auth/register', {body: {username: 'djm', password: 'ride-the-col-42'}})).json;
    assert.equal(admin.user.role, 'admin');
    const made = await call('POST', '/api/users', {token: admin.token, body: {username: 'coach', password: 'ride-the-col-42', role: 'coach'}});
    assert.equal(made.status, 201);
    assert.equal(made.json.user.role, 'coach');
    const odd = await call('POST', '/api/users', {token: admin.token, body: {username: 'odd', password: 'ride-the-col-42', role: 'superuser'}});
    assert.equal(odd.json.user.role, 'rider');
    const changed = await call('PATCH', `/api/users/${odd.json.user.id}`, {token: admin.token, body: {role: 'coach'}});
    assert.equal(changed.json.user.role, 'coach');
    // the last admin can't become a coach
    assert.equal((await call('PATCH', `/api/users/${admin.user.id}`, {token: admin.token, body: {role: 'coach'}})).status, 409);
    // a coach signs in and sees its role
    const token = await login(call, 'coach');
    assert.equal((await call('GET', '/api/me', {token})).json.user.role, 'coach');
});

test('a coach records no rides and connects no services, but follows and plans for its athletes', async t => {
    const {call} = await start(t);
    const admin = (await call('POST', '/api/auth/register', {body: {username: 'djm', password: 'ride-the-col-42'}})).json;
    await call('POST', '/api/users', {token: admin.token, body: {username: 'coach', password: 'ride-the-col-42', role: 'coach'}});
    const coach = await login(call, 'coach');
    const refused = [
        ['POST', '/api/me/activities', {id: 'r1', fit: Buffer.from('xxxxxxxx.FITxxxx').toString('base64'), summary: {}}],
        ['PUT', '/api/me/connections/intervals', {apiKey: 'k'}],
        ['PUT', '/api/me/connections/garmin', {apiKey: 'k'}],
        ['POST', '/api/me/connections/strava/start', {}],
        ['POST', '/api/me/tokens', {name: 'x', scope: 'read'}],
        ['POST', '/api/me/shares', {username: 'djm'}],
    ];
    for(const [method, p, body] of refused) {
        const res = await call(method, p, {token: coach, body});
        assert.equal(res.status, 403, `${method} ${p}`);
        assert.match(res.json.error, /coach account/);
    }
    // the athlete shares with the coach, who accepts and then plans and comments
    const share = await call('POST', '/api/me/shares', {token: admin.token, body: {username: 'coach', plan: true, comment: true}});
    assert.equal(share.status, 201);
    assert.equal((await call('POST', `/api/me/shares/${share.json.share.id}/accept`, {token: coach, body: {}})).status, 200);
    assert.equal((await call('GET', '/api/me/activities', {token: coach, athlete: admin.user.id})).status, 200);
    const planned = await call('PUT', '/api/me/plan/p1', {token: coach, athlete: admin.user.id,
        body: {day: '2099-01-02', workout: {name: 'Easy'}, updatedAt: Date.now()}});
    assert.notEqual(planned.status, 403);
    const note = await call('POST', '/api/me/comments', {token: coach, athlete: admin.user.id, body: {day: '2026-12-01', text: 'Nice'}});
    assert.equal(note.status, 201);
});

test('a database from before the coach role is migrated with every row and link intact', async t => {
    const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'soigneur-role-'));
    t.after(() => fs.rmSync(dir, {recursive: true, force: true}));
    const dbPath = path.join(dir, 'soigneur.db');
    {
        // the old schema: users that allow only admin and rider, and a ride linked to one
        const db = new DatabaseSync(dbPath);
        db.exec(`
            CREATE TABLE users (
                id TEXT PRIMARY KEY, username TEXT NOT NULL UNIQUE, display_name TEXT NOT NULL,
                password_hash TEXT NOT NULL, role TEXT NOT NULL CHECK (role IN ('admin', 'rider')),
                disabled INTEGER NOT NULL DEFAULT 0, created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL);
            CREATE TABLE activities (
                user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE, id TEXT NOT NULL,
                summary TEXT NOT NULL, fit BLOB NOT NULL, created_at INTEGER NOT NULL, PRIMARY KEY (user_id, id));`);
        db.prepare('INSERT INTO users VALUES (?, ?, ?, ?, ?, 0, 1, 1)').run('u1', 'djm', 'DJ', hashPassword('ride-the-col-42'), 'admin');
        db.prepare('INSERT INTO activities VALUES (?, ?, ?, ?, 1)').run('u1', 'ride1', JSON.stringify({name: 'Ride'}), Buffer.alloc(16));
        db.close();
    }
    // opening it again: users rebuilt, a backup next to it, the ride still linked
    const {call} = await start(t, {dbPath});
    assert.ok(fs.existsSync(`${dbPath}.before-coach-role`));
    const token = await login(call, 'djm');
    assert.ok(token);
    assert.equal((await call('GET', '/api/me/activities', {token})).json.activities.length, 1);
    const admin = token;
    const made = await call('POST', '/api/users', {token: admin, body: {username: 'coach', password: 'ride-the-col-42', role: 'coach'}});
    assert.equal(made.json.user.role, 'coach');
    const db = new DatabaseSync(dbPath, {readOnly: true});
    assert.match(db.prepare("SELECT sql FROM sqlite_master WHERE name = 'users'").get().sql, /'coach'/);
    assert.deepEqual(db.prepare('PRAGMA foreign_key_check').all(), []);
    db.close();
});
