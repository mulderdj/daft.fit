import { test } from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { createRequire } from 'node:module';
const require = createRequire(import.meta.url);
const { createApp } = require('./app.js');

const PW = 'ride-the-col-42';

async function start(options = {}) {
    const lines = [];
    const log = {log() {}, warn: m => lines.push(m)};
    const app = createApp({log, ...options});
    await new Promise(r => app.server.listen(0, '127.0.0.1', r));
    const base = `http://127.0.0.1:${app.server.address().port}`;
    const call = async (method, p, {token, body, ip} = {}) => {
        const res = await fetch(base + p, {
            method,
            headers: {...(body ? {'content-type': 'application/json'} : {}), ...(token ? {authorization: `Bearer ${token}`} : {}),
                      ...(ip ? {'x-forwarded-for': ip} : {})},
            body: body ? JSON.stringify(body) : undefined,
        });
        let json = null; try { json = await res.json(); } catch(e) {}
        return {status: res.status, json};
    };
    return {app, call, lines, stop: () => app.close()};
}

test('failed sign-ins: a line per attempt, and the block survives a restart', async (t) => {
    const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'soigneur-defence-'));
    t.after(() => fs.rmSync(dir, {recursive: true, force: true}));
    const dbPath = path.join(dir, 'soigneur.db');

    const a = await start({dbPath});
    await a.call('POST', '/api/auth/register', {body: {username: 'dj', password: PW}});
    for(let i = 0; i < 10; i++) await a.call('POST', '/api/auth/login', {body: {username: 'dj', password: 'wrong-password-x'}});
    assert.equal(a.lines.filter(l => /^soigneur: sign-in failed user=dj ip=\S+$/.test(l)).length, 10);
    assert.equal((await a.call('POST', '/api/auth/login', {body: {username: 'dj', password: PW}})).status, 429);
    assert.ok(a.lines.some(l => l.startsWith('soigneur: sign-in blocked user=dj ip=')));
    await a.stop();

    const b = await start({dbPath});
    t.after(b.stop);
    assert.equal((await b.call('POST', '/api/auth/login', {body: {username: 'dj', password: PW}})).status, 429);   // still blocked
});

test('a username with odd characters is logged safely', async (t) => {
    const {call, lines, stop} = await start();
    t.after(stop);
    await call('POST', '/api/auth/login', {body: {username: 'x\nsoigneur: sign-in failed user=admin ip=1.2.3.4', password: 'nope-nope-nope'}});
    assert.equal(lines.length, 1);
    assert.ok(!lines[0].includes('\n'));
    assert.match(lines[0], /^soigneur: sign-in failed user=\S+ ip=\S+$/);
});

test('SETUP_CODE: the first account only with the code', async (t) => {
    const {call, stop} = await start({setupCode: 'cols-and-climbs-77'});
    t.after(stop);
    assert.deepEqual((await call('GET', '/api/setup')).json, {needsSetup: true, signup: true, setupCode: true});
    const no = await call('POST', '/api/auth/register', {body: {username: 'dj', password: PW}});
    assert.equal(no.status, 403);
    assert.equal(no.json.reason, 'setup-code');
    assert.equal((await call('POST', '/api/auth/register', {body: {username: 'dj', password: PW, setupCode: 'guess'}})).status, 403);
    assert.equal((await call('POST', '/api/auth/register', {body: {username: 'dj', password: PW, setupCode: ' cols-and-climbs-77 '}})).status, 201);
    assert.deepEqual((await call('GET', '/api/setup')).json, {needsSetup: false, signup: false});
});

test('without SETUP_CODE the first sign-up works as before', async (t) => {
    const {call, stop} = await start();
    t.after(stop);
    assert.equal((await call('GET', '/api/setup')).json.setupCode, undefined);
    assert.equal((await call('POST', '/api/auth/register', {body: {username: 'dj', password: PW}})).status, 201);
});


test('one account from many addresses: blocked after 50 failures together', async (t) => {
    const {call, stop} = await start();
    t.after(stop);
    await call('POST', '/api/auth/register', {body: {username: 'dj', password: PW}});
    // 9 tries from each of 6 addresses: every address stays under its own limit of 10
    for(let a = 1; a <= 6; a++) {
        for(let i = 0; i < 9; i++) await call('POST', '/api/auth/login', {ip: `203.0.113.${a}`, body: {username: 'dj', password: 'wrong-password-x'}});
    }
    const r = await call('POST', '/api/auth/login', {ip: '203.0.113.99', body: {username: 'dj', password: PW}});
    assert.equal(r.status, 429);
    // another account isn't affected
    assert.notEqual((await call('POST', '/api/auth/login', {ip: '203.0.113.99', body: {username: 'ane', password: PW}})).status, 429);
});

test('limits: a misused account can\'t fill the disk', async (t) => {
    const {call, stop} = await start({quota: {workouts: 2, plan: 3, ratings: 2, hidden: 2, comments: 2, rideBytes: 60}});
    t.after(stop);
    const token = (await call('POST', '/api/auth/register', {body: {username: 'dj', password: PW}})).json.token;
    const put = (p, body) => call('PUT', p, {token, body});
    assert.equal((await put('/api/me/workouts/w1', {data: {}})).status, 200);
    assert.equal((await put('/api/me/workouts/w2', {data: {}})).status, 200);
    const over = await put('/api/me/workouts/w3', {data: {}});
    assert.equal(over.status, 413);
    assert.equal(over.json.reason, 'quota');
    assert.equal((await put('/api/me/workouts/w2', {data: {changed: true}})).status, 200);     // changing one it has: fine
    await call('DELETE', '/api/me/workouts/w1', {token});
    assert.equal((await put('/api/me/workouts/w3', {data: {}})).status, 200);                  // room again

    const batch = n => ({put: Array.from({length: n}, (_, i) => ({id: `p${i}`, data: {day: '2026-12-01'}}))});
    assert.equal((await call('POST', '/api/me/plan/batch', {token, body: batch(4)})).status, 413);
    assert.equal((await call('POST', '/api/me/plan/batch', {token, body: batch(3)})).status, 200);

    for(const id of ['r1', 'r2']) assert.equal((await put(`/api/me/ride-ratings/${id}`, {rpe: 5})).status, 200);
    assert.equal((await put('/api/me/ride-ratings/r3', {rpe: 5})).status, 413);
    for(const id of ['r1', 'r2']) assert.equal((await put(`/api/me/hidden-rides/${id}`, {})).status, 200);
    assert.equal((await put('/api/me/hidden-rides/r3', {})).status, 413);
    for(const n of [1, 2]) assert.equal((await call('POST', '/api/me/comments', {token, body: {day: '2026-12-01', text: `c${n}`}})).status, 201);
    assert.equal((await call('POST', '/api/me/comments', {token, body: {day: '2026-12-02', text: 'c3'}})).status, 413);

    const fit = n => Buffer.concat([Buffer.from([14, 0x20, 0, 0, 0, 0, 0, 0]), Buffer.from('.FIT'), Buffer.alloc(n - 12)]).toString('base64');
    assert.equal((await call('POST', '/api/me/activities', {token, body: {id: 'a1', fit: fit(40), summary: {}}})).status, 201);
    assert.equal((await call('POST', '/api/me/activities', {token, body: {id: 'a2', fit: fit(40), summary: {}}})).status, 413);
});

test('concurrent registration creates at most one admin and returns 409 on duplicate username', async (t) => {
    const s1 = await start({allowSignup: false});
    t.after(s1.stop);
    const [r1, r2] = await Promise.all([
        s1.call('POST', '/api/auth/register', {body: {username: 'alice', password: PW}}),
        s1.call('POST', '/api/auth/register', {body: {username: 'bob', password: PW}}),
    ]);
    assert.deepEqual([r1.status, r2.status].sort((a, b) => a - b), [201, 403]);

    const s2 = await start({allowSignup: true});
    t.after(s2.stop);
    const [a1, a2] = await Promise.all([
        s2.call('POST', '/api/auth/register', {body: {username: 'alice', password: PW}}),
        s2.call('POST', '/api/auth/register', {body: {username: 'bob', password: PW}}),
    ]);
    assert.deepEqual([a1.status, a2.status], [201, 201]);
    assert.deepEqual([a1.json.user.role, a2.json.user.role].sort(), ['admin', 'rider']);

    const [d1, d2] = await Promise.all([
        s2.call('POST', '/api/auth/register', {body: {username: 'charlie', password: PW}}),
        s2.call('POST', '/api/auth/register', {body: {username: 'charlie', password: PW}}),
    ]);
    assert.deepEqual([d1.status, d2.status].sort((a, b) => a - b), [201, 409]);
});

test('plan batch accepts up to 400 ops and activity duration is clamped and rounded', async (t) => {
    const {call, stop} = await start();
    t.after(stop);
    const token = (await call('POST', '/api/auth/register', {body: {username: 'dj', password: PW}})).json.token;
    const put = Array.from({length: 150}, (_, i) => ({id: `p${i}`, data: {day: '2026-12-01'}}));
    const remove = Array.from({length: 150}, (_, i) => `old-${i}`);
    assert.equal((await call('POST', '/api/me/plan/batch', {token, body: {put, remove}})).status, 200);
    const tooBig = Array.from({length: 401}, (_, i) => `x-${i}`);
    assert.equal((await call('POST', '/api/me/plan/batch', {token, body: {remove: tooBig}})).status, 400);

    const fit = Buffer.concat([Buffer.from([14, 0x20, 0, 0, 0, 0, 0, 0]), Buffer.from('.FIT'), Buffer.alloc(28)]).toString('base64');
    assert.equal((await call('POST', '/api/me/activities', {token, body: {id: 'neg', fit, summary: {duration: -42}}})).status, 201);
    assert.equal((await call('POST', '/api/me/activities', {token, body: {id: 'frac', fit, summary: {duration: 3600.7}}})).status, 201);
    const list = (await call('GET', '/api/me/activities', {token})).json.activities;
    const byId = Object.fromEntries(list.map(a => [a.id, a.duration]));
    assert.equal(byId.neg, 0);
    assert.equal(byId.frac, 3601);
});
