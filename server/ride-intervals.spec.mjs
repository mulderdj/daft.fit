import { test } from 'node:test';
import assert from 'node:assert/strict';
import { createRequire } from 'node:module';
const require = createRequire(import.meta.url);
const { createApp } = require('./app.js');

const PW = 'ride-the-col-42';

async function start() {
    const app = createApp({log: {log() {}, warn() {}}});
    await new Promise(r => app.server.listen(0, '127.0.0.1', r));
    const base = `http://127.0.0.1:${app.server.address().port}`;
    const call = async (method, p, {token, body} = {}) => {
        const res = await fetch(base + p, {method, headers: {...(body ? {'content-type': 'application/json'} : {}), ...(token ? {authorization: `Bearer ${token}`} : {})},
            body: body ? JSON.stringify(body) : undefined});
        let json = null; try { json = await res.json(); } catch(e) {}
        return {status: res.status, json};
    };
    return {call, stop: () => app.close()};
}

test('the intervals chosen for a ride: kept per account, checked, removed', async (t) => {
    const {call, stop} = await start();
    t.after(stop);
    const dj = (await call('POST', '/api/auth/register', {body: {username: 'dj', password: PW}})).json.token;
    await call('POST', '/api/users', {token: dj, body: {username: 'ane', password: PW}});
    const ane = (await call('POST', '/api/auth/login', {body: {username: 'ane', password: PW}})).json.token;

    assert.equal((await call('PUT', '/api/me/ride-intervals/garmin-1', {token: dj, body: {mode: 'km'}})).status, 200);
    assert.equal((await call('PUT', '/api/me/ride-intervals/garmin-2', {token: dj, body: {mode: 'mine', intervals: [{start: 600, end: 780}, {start: 100, end: 160}]}})).status, 200);
    const mine = (await call('GET', '/api/me/ride-intervals', {token: dj})).json.choices;
    assert.deepEqual(mine['garmin-1'], {mode: 'km'});
    assert.deepEqual(mine['garmin-2'].intervals, [{start: 100, end: 160}, {start: 600, end: 780}]);   // sorted
    assert.deepEqual((await call('GET', '/api/me/ride-intervals', {token: ane})).json.choices, {});      // another account's: not mine

    for(const body of [{mode: 'magic'}, {mode: 'mine'}, {mode: 'mine', intervals: [{start: 5, end: 5}]}, {mode: 'mine', intervals: [{start: 1.5, end: 9}]},
                       {mode: 'mine', intervals: Array.from({length: 201}, (_, i) => ({start: i * 10, end: i * 10 + 5}))}]) {
        assert.equal((await call('PUT', '/api/me/ride-intervals/x', {token: dj, body})).status, 400, JSON.stringify(body).slice(0, 60));
    }
    assert.equal((await call('DELETE', '/api/me/ride-intervals/garmin-1', {token: dj})).status, 200);
    assert.deepEqual(Object.keys((await call('GET', '/api/me/ride-intervals', {token: dj})).json.choices), ['garmin-2']);
});
