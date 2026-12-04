// node --test server/
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { createRequire } from 'node:module';
const require = createRequire(import.meta.url);
const { createApp } = require('./app.js');

async function start(t) {
    const app = createApp({allowSignup: true});
    await new Promise(r => app.server.listen(0, r));
    const base = `http://127.0.0.1:${app.server.address().port}`;
    const call = async (method, path, {token, body, athlete} = {}) => {
        const res = await fetch(base + path, {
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
    const user = async (username, displayName) => {
        const {json} = await call('POST', '/api/auth/register', {body: {username, password: 'ride-the-col-42', displayName}});
        return {token: json.token, id: json.user.id};
    };
    t.after(() => app.close());
    const athlete = await user('dj', 'Dirk');
    const coach = await user('anna', 'Anna');
    const other = await user('bob', 'Bob');
    return {app, call, athlete, coach, other};
}

test('invite, accept, list from both sides, change and revoke', async t => {
    const {call, athlete, coach} = await start(t);
    const inv = await call('POST', '/api/me/shares', {token: athlete.token, body: {username: 'Anna', health: true}});
    assert.equal(inv.status, 201);
    assert.deepEqual(inv.json.share.coach, {id: coach.id, username: 'anna', displayName: 'Anna'});
    assert.equal(inv.json.share.status, 'pending');
    assert.deepEqual([inv.json.share.health, inv.json.share.plan, inv.json.share.comment], [true, false, false]);

    assert.equal((await call('POST', '/api/me/shares', {token: athlete.token, body: {username: 'anna'}})).status, 409);
    assert.equal((await call('POST', '/api/me/shares', {token: athlete.token, body: {username: 'dj'}})).status, 400);
    assert.equal((await call('POST', '/api/me/shares', {token: athlete.token, body: {username: 'nobody'}})).status, 404);
    assert.equal((await call('POST', '/api/me/shares', {token: athlete.token, body: {username: 'bob', plan: 'yes'}})).status, 400);

    const id = inv.json.share.id;
    // pending: no access yet
    assert.equal((await call('GET', '/api/me/plan', {token: coach.token, athlete: athlete.id})).status, 403);
    // only the invited account can accept
    assert.equal((await call('POST', `/api/me/shares/${id}/accept`, {token: athlete.token, body: {}})).status, 404);
    const acc = await call('POST', `/api/me/shares/${id}/accept`, {token: coach.token, body: {}});
    assert.equal(acc.json.share.status, 'active');
    assert.deepEqual(acc.json.share.athlete, {id: athlete.id, username: 'dj', displayName: 'Dirk'});

    const mine = await call('GET', '/api/me/shares', {token: coach.token});
    assert.equal(mine.json.received.length, 1);
    assert.equal(mine.json.given.length, 0);

    // only the athlete changes permissions
    assert.equal((await call('PATCH', `/api/me/shares/${id}`, {token: coach.token, body: {plan: true}})).status, 404);
    const ch = await call('PATCH', `/api/me/shares/${id}`, {token: athlete.token, body: {plan: true}});
    assert.deepEqual([ch.json.share.health, ch.json.share.plan], [true, true]);

    // either side ends it
    assert.equal((await call('DELETE', `/api/me/shares/${id}`, {token: coach.token})).status, 200);
    assert.equal((await call('GET', '/api/me/profile', {token: coach.token, athlete: athlete.id})).status, 403);
    assert.equal((await call('GET', '/api/me/shares', {token: athlete.token})).json.given.length, 0);
});

test('a shared account reads, plans only with permission, and health only with permission', async t => {
    const {call, athlete, coach, other} = await start(t);
    await call('PUT', '/api/me/plan/p1', {token: athlete.token, body: {data: {day: '2026-12-01', workout: {name: 'Mine'}}}});
    const {json} = await call('POST', '/api/me/shares', {token: athlete.token, body: {username: 'anna'}});
    await call('POST', `/api/me/shares/${json.share.id}/accept`, {token: coach.token, body: {}});
    const as = {token: coach.token, athlete: athlete.id};

    const me = await call('GET', '/api/me', as);
    assert.equal(me.json.user.username, 'dj');
    const plan = await call('GET', '/api/me/plan', as);
    assert.equal(plan.json.entries.length, 1);

    assert.equal((await call('GET', '/api/me/wellness', as)).status, 403);
    assert.equal((await call('PUT', '/api/me/plan/p2', {...as, body: {data: {day: '2026-12-02'}}})).status, 403);
    // never the athlete's account, sharing or connections
    assert.equal((await call('GET', '/api/me/shares', as)).status, 403);
    assert.equal((await call('GET', '/api/me/tokens', as)).status, 403);
    assert.equal((await call('PUT', '/api/me/profile', {...as, body: {data: {}}})).status, 403);
    assert.equal((await call('GET', '/api/me/connections', as)).status, 403);
    // someone without a share gets nothing
    assert.equal((await call('GET', '/api/me/plan', {token: other.token, athlete: athlete.id})).status, 403);

    await call('PATCH', `/api/me/shares/${json.share.id}`, {token: athlete.token, body: {health: true, plan: true}});
    assert.equal((await call('GET', '/api/me/wellness', as)).status, 200);
    const put = await call('PUT', '/api/me/plan/p2', {...as, body: {data: {day: '2026-12-02', workout: {name: 'Threshold'}, plannedBy: {id: 'x', name: 'Forged'}}}});
    assert.equal(put.status, 200);

    // the athlete sees it, with who planned it
    const after = await call('GET', '/api/me/plan', {token: athlete.token});
    const p2 = after.json.entries.find(e => e.id === 'p2');
    assert.deepEqual(p2.data.plannedBy, {id: coach.id, name: 'Anna'});
    // the athlete moving it keeps the label; a forged label is dropped
    await call('PUT', '/api/me/plan/p2', {token: athlete.token, body: {data: {...p2.data, day: '2026-12-03'}}});
    await call('PUT', '/api/me/plan/p3', {token: athlete.token, body: {data: {day: '2026-12-04', plannedBy: {id: 'x', name: 'Forged'}}}});
    const final = (await call('GET', '/api/me/plan', {token: athlete.token})).json.entries;
    assert.deepEqual(final.find(e => e.id === 'p2').data.plannedBy, {id: coach.id, name: 'Anna'});
    assert.equal(final.find(e => e.id === 'p3').data.plannedBy, undefined);
});

test('AI access tokens cannot act for an athlete or manage sharing', async t => {
    const {call, athlete, coach} = await start(t);
    const {json} = await call('POST', '/api/me/shares', {token: athlete.token, body: {username: 'anna'}});
    await call('POST', `/api/me/shares/${json.share.id}/accept`, {token: coach.token, body: {}});
    const tok = await call('POST', '/api/me/tokens', {token: coach.token, body: {name: 'AI', scope: 'plan'}});
    assert.equal((await call('GET', '/api/me/plan', {token: tok.json.token, athlete: athlete.id})).status, 403);
    assert.equal((await call('GET', '/api/me/shares', {token: tok.json.token})).status, 403);
    assert.equal((await call('POST', '/api/me/shares', {token: tok.json.token, body: {username: 'dj'}})).status, 403);
});

test('deleting an account removes its shares', async t => {
    const {app, call, athlete, coach} = await start(t);
    await call('POST', '/api/me/shares', {token: athlete.token, body: {username: 'anna'}});
    app.db.prepare('DELETE FROM users WHERE id = ?').run(coach.id);
    assert.equal((await call('GET', '/api/me/shares', {token: athlete.token})).json.given.length, 0);
});

test('comments: one thread per day, with the comment permission; unread notices both ways', async t => {
    const {call, athlete, coach, other} = await start(t);
    const {json} = await call('POST', '/api/me/shares', {token: athlete.token, body: {username: 'anna'}});
    await call('POST', `/api/me/shares/${json.share.id}/accept`, {token: coach.token, body: {}});
    const as = {token: coach.token, athlete: athlete.id};

    // no comment permission yet
    assert.equal((await call('GET', '/api/me/comments', as)).status, 403);
    assert.equal((await call('POST', '/api/me/comments', {...as, body: {day: '2026-12-01', text: 'Nice'}})).status, 403);
    await call('PATCH', `/api/me/shares/${json.share.id}`, {token: athlete.token, body: {comment: true}});

    const c1 = await call('POST', '/api/me/comments', {...as, body: {day: '2026-12-01', text: '  Good pacing on the second rep.  '}});
    assert.equal(c1.status, 201);
    assert.equal(c1.json.comment.text, 'Good pacing on the second rep.');
    assert.deepEqual(c1.json.comment.author, {id: coach.id, name: 'Anna'});
    assert.equal((await call('POST', '/api/me/comments', {...as, body: {day: '2026-13-01', text: 'x'}})).status, 400);
    assert.equal((await call('POST', '/api/me/comments', {...as, body: {day: '2026-12-01', text: ''}})).status, 400);

    // the athlete sees it as new, replies, and reads
    let un = (await call('GET', '/api/me/comments/unread', {token: athlete.token})).json.unread;
    assert.deepEqual(un, [{athleteId: athlete.id, count: 1, authors: ['Anna']}]);
    const reply = await call('POST', '/api/me/comments', {token: athlete.token, body: {day: '2026-12-01', text: 'Thanks!'}});
    assert.equal(reply.json.comment.mine, true);
    assert.deepEqual((await call('GET', '/api/me/comments/unread', {token: athlete.token})).json.unread, []);

    // the coach sees the reply as new until marked read
    un = (await call('GET', '/api/me/comments/unread', {token: coach.token})).json.unread;
    assert.deepEqual(un, [{athleteId: athlete.id, count: 1, authors: ['Dirk']}]);
    await call('POST', '/api/me/comments/read', {token: coach.token, body: {athleteId: athlete.id}});
    assert.deepEqual((await call('GET', '/api/me/comments/unread', {token: coach.token})).json.unread, []);
    assert.equal((await call('POST', '/api/me/comments/read', {token: other.token, body: {athleteId: athlete.id}})).status, 404);

    // a day range; both sides see the thread
    const list = (await call('GET', '/api/me/comments?from=2026-12-01&to=2026-12-01', as)).json.comments;
    assert.deepEqual(list.map(c => [c.author.name, c.mine]), [['Anna', true], ['Dirk', false]]);

    // only the author deletes
    assert.equal((await call('DELETE', `/api/me/comments/${c1.json.comment.id}`, {token: athlete.token})).status, 404);
    assert.equal((await call('DELETE', `/api/me/comments/${c1.json.comment.id}`, as)).status, 200);
    assert.equal((await call('GET', '/api/me/comments', {token: athlete.token})).json.comments.length, 1);
});

test('comments on a ride: athlete, coach and AI write its analysis; the AI\'s notes are news to the rider', async t => {
    const {call, athlete, coach} = await start(t);
    const {json} = await call('POST', '/api/me/shares', {token: athlete.token, body: {username: 'anna'}});
    await call('POST', `/api/me/shares/${json.share.id}/accept`, {token: coach.token, body: {}});
    await call('PATCH', `/api/me/shares/${json.share.id}`, {token: athlete.token, body: {comment: true}});
    const as = {token: coach.token, athlete: athlete.id};
    const ai = (await call('POST', '/api/me/tokens', {token: athlete.token, body: {name: 'Claude', scope: 'read'}})).json.token;

    await call('POST', '/api/me/comments', {token: athlete.token, body: {day: '2026-12-01', rideId: 'r1', text: 'Legs heavy in rep 3.'}});
    await call('POST', '/api/me/comments', {...as, body: {day: '2026-12-01', rideId: 'r1', text: 'Fine: the fourth was your best.'}});
    const note = await call('POST', '/api/me/comments', {token: ai, body: {day: '2026-12-01', rideId: 'r1', text: 'A'.repeat(3000)}});
    assert.equal(note.status, 201);
    assert.equal(note.json.comment.role, 'ai');
    // an AI writes on a ride only; a day remark stays short
    assert.equal((await call('POST', '/api/me/comments', {token: ai, body: {day: '2026-12-01', text: 'Hi'}})).status, 403);
    assert.equal((await call('POST', '/api/me/comments', {token: athlete.token, body: {day: '2026-12-01', text: 'A'.repeat(3000)}})).status, 400);

    const thread = (await call('GET', '/api/me/comments?ride=r1', as)).json.comments;
    assert.deepEqual(thread.map(c => [c.role, c.rideId]), [['athlete', 'r1'], ['coach', 'r1'], ['ai', 'r1']]);
    // the rider reads the AI's note as news, besides the coach's
    const un = (await call('GET', '/api/me/comments/unread', {token: athlete.token})).json.unread;
    assert.equal(un[0].count, 2);
    await call('POST', '/api/me/comments', {token: athlete.token, body: {day: '2026-12-01', rideId: 'r2', text: 'Other ride.'}});
    // the AI reads the thread; the rider may remove the AI's note
    assert.equal((await call('GET', '/api/me/comments?ride=r1', {token: ai})).json.comments.length, 3);
    // the day's thread holds every ride's comments of that day
    assert.equal((await call('GET', '/api/me/comments?from=2026-12-01&to=2026-12-01', {token: athlete.token})).json.comments.length, 4);
    assert.equal((await call('DELETE', `/api/me/comments/${note.json.comment.id}`, {token: athlete.token})).status, 200);
});

test('accepting an invite from a disabled athlete returns 404', async t => {
    const {call, athlete, coach, other} = await start(t);
    const inv = (await call('POST', '/api/me/shares', {token: other.token, body: {username: 'anna'}})).json.share;
    assert.equal((await call('PATCH', `/api/users/${other.id}`, {token: athlete.token, body: {disabled: true}})).status, 200);
    const accept = await call('POST', `/api/me/shares/${inv.id}/accept`, {token: coach.token, body: {}});
    assert.equal(accept.status, 404);
});
