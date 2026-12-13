// AI access: keys, the local socket, the allowlist and the MCP server over
// stdio. The app's page is a stand-in here; the rest is the real thing.
import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import net from 'node:net';
import os from 'node:os';
import path from 'node:path';
import { Client } from '@modelcontextprotocol/client';
import { StdioClientTransport } from '@modelcontextprotocol/client/stdio';
import contract from '../electron/ai-contract.cjs';
import { createGrants } from '../electron/ai-grants.cjs';
import { createGate, createSocketServer, installMcp } from '../electron/ai-bridge.cjs';
import endpoint from '../electron/ai-endpoint.cjs';
import { createClient } from '../server/mcp/client.mjs';
import { createAnswerer } from '../src/coach/bridge.js';
import { CoachError } from '../src/coach/error.js';
import { isSecretFree } from '../src/daft-protocol/device-sync.ts';

const { V, map, health, allow, assertNoSecrets, TOOLS } = contract;
const NSEC = 'nsec1' + 'q'.repeat(58);

const tmp = t => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'daft-ai-test-'));
  t.after(() => fs.rmSync(dir, { recursive: true, force: true }));
  return dir;
};

const OUTPUT = {
  get_athlete: { ftp_w: V, note: V, hrv: health({ last_ms: V }) },
  get_health: { days: [{ day: V, hrv_ms: V }] },
  plan_workout: { planned: V },
};

/** the app without Electron: keys, gate and socket, with a page that answers `reply` */
async function app(t, reply = async ({ tool }) => ({ result: tool === 'get_athlete' ? { ftp_w: 250 } : {} })) {
  const dataDir = tmp(t);
  const grants = createGrants({ file: path.join(dataDir, 'ai-access.json') });
  const calls = [];
  const server = createSocketServer({
    dataDir,
    answer: createGate({ grants, output: OUTPUT, ask: async (c) => { calls.push(c); return reply(c); } }),
    limits: { askMs: 300, maxRequest: 2000 },
  });
  await server.start();
  t.after(() => server.stop());
  const key = (scopes = []) => grants.create({ name: 'Test', scopes, rider: 'default' });
  return { dataDir, grants, server, calls, key, ask: (token) => createClient({ token, dataDir }) };
}

const refused = (code) => (e) => e.code === code;

// --- keys -------------------------------------------------------------------------

test('a key is shown once and kept as a hash, in a file only this user can read', (t) => {
  const file = path.join(tmp(t), 'ai-access.json');
  let at = 1_000_000;
  const grants = createGrants({ file, now: () => at });
  const { token, grant } = grants.create({ name: '  Claude\n Code ', scopes: ['plan'], rider: 'default' });
  assert.match(token, /^dft_[A-Za-z0-9_-]{43}$/);
  assert.deepEqual(grant.scopes, ['read', 'plan']);          // read always, health only when asked
  const disk = fs.readFileSync(file, 'utf8');
  assert.ok(!disk.includes(token) && !disk.includes(token.slice(4)));
  if (process.platform !== 'win32') assert.equal(fs.statSync(file).mode & 0o777, 0o600);
  assert.ok(!JSON.stringify(grants.list('default')).includes('hash'));

  // after a restart the key still works, and only exactly that key
  const again = createGrants({ file, now: () => at });
  assert.equal(again.check(token).id, grant.id);
  for (const bad of [token.slice(0, -1), token + 'A', token.toLowerCase(), '', null, {}, JSON.parse(disk).grants[0].hash]) assert.equal(again.check(bad), null);

  at += 90_000;
  again.used(grant.id);
  assert.equal(again.list('default')[0].lastUsedAt, at);
});

test('removing a key, or its athlete, ends it at once and after a restart', (t) => {
  const file = path.join(tmp(t), 'ai-access.json');
  const grants = createGrants({ file });
  const a = grants.create({ name: 'A', rider: 'default' });
  const b = grants.create({ name: 'B', rider: 'other' });
  assert.equal(grants.revoke(a.grant.id, 'other'), false);    // not another athlete's
  assert.equal(grants.revoke(a.grant.id, 'default'), true);
  assert.equal(grants.check(a.token), null);
  grants.keepRiders(['default']);
  assert.equal(grants.check(b.token), null);
  assert.equal(createGrants({ file }).count(), 0);
});

test('unknown scopes, no name and a damaged file give no access', (t) => {
  const file = path.join(tmp(t), 'ai-access.json');
  const grants = createGrants({ file });
  assert.throws(() => grants.create({ name: 'x', scopes: ['admin'], rider: 'default' }));
  assert.throws(() => grants.create({ name: '  ', rider: 'default' }));
  fs.writeFileSync(file, '{"grants":[{"id":"x"},null,');
  assert.equal(createGrants({ file }).count(), 0);
});

// --- what may leave ------------------------------------------------------------------

test('only named fields pass, health only with the health scope', () => {
  const shape = { a: V, list: [{ x: V }], best: map(V), hrv: health({ ms: V }) };
  const value = {
    a: 1, apiKey: 'k', extra: { b: 2 }, list: [{ x: 1, token: 't' }, 'text'], best: { '300': 320, '__proto__x': 1, '<b>': 1 }, hrv: { ms: 60, sealed: 'x' },
  };
  assert.deepEqual(allow(shape, value, ['read']), { a: 1, list: [{ x: 1 }], best: { 300: 320 } });
  assert.deepEqual(allow(shape, value, ['read', 'health']).hrv, { ms: 60 });
  assert.deepEqual(allow({ a: V }, { a: { nested: 'object' } }), {});   // a value is never an object
  assert.deepEqual(allow({}, value), {});
});

test('both secret guards refuse the same things', () => {
  const bad = [
    { apiKey: 'x' }, { api_key: 'x' }, { garmin: { accessToken: 'x' } }, { token: 1 }, { bearer: 'x' }, { Authorization: 'x' }, { nsec: 'x' },
    { credentials: {} }, NSEC, NSEC.toUpperCase(), ` ${NSEC} `, `my key is ${NSEC}, keep it`, `x_${NSEC}`, { [NSEC]: 1 }, [['ncryptsec1' + 'q'.repeat(80)]],
    'Bearer abcdefghijklmnop1234', `use dft_${'A'.repeat(43)}`,
  ];
  const good = [{ name: 'Nsec1 intervals', keyboard: 1, power_w: 250, note: 'bearer of news' }, 'Threshold 2x20', null, 3, { tss: 80 }];
  const passes = (v) => { try { assertNoSecrets(v); return true; } catch { return false; } };
  for (const v of bad) { assert.equal(passes(v), false, JSON.stringify(v)); assert.equal(isSecretFree(v), false, JSON.stringify(v)); }
  for (const v of good) { assert.equal(passes(v), true, JSON.stringify(v)); assert.equal(isSecretFree(v), true, JSON.stringify(v)); }
  // a ride file's text (base64url) with a key's beginning in it is not a key
  assert.equal(isSecretFree({ data: `AAAA-dft_${'A'.repeat(60)}-nsec1qqqqqqqAAAA` }), true);
});

// --- the socket ------------------------------------------------------------------------

test('a read key reads training, and nothing else', async (t) => {
  const a = await app(t);
  const { token } = a.key();
  const call = a.ask(token);
  assert.deepEqual(await call('get_athlete'), { ftp_w: 250 });
  for (const [tool, scope] of Object.entries(TOOLS)) if (scope !== 'read') await assert.rejects(call(tool), refused(`no-${scope}`));
  assert.equal(a.calls.length, 1);                            // the page never heard of the others
  assert.ok(!JSON.stringify(a.calls).includes(token));        // nor of the key
  for (const tool of ['delete_ride', 'constructor', '__proto__', 'toString', '']) await assert.rejects(call(tool), refused('bad-request'));
});

test('health and plan are separate permissions', async (t) => {
  const a = await app(t);
  const h = a.ask(a.key(['health']).token), p = a.ask(a.key(['plan']).token);
  await h('get_health');
  await assert.rejects(h('plan_workout'), refused('no-plan'));
  await p('plan_workout');
  await assert.rejects(p('get_health'), refused('no-health'));
  await assert.rejects(p('add_ride_note'), refused('no-notes'));
  await a.ask(a.key(['notes']).token)('add_ride_note');
});

test('a wrong or removed key is refused, also while the app is working on the answer', async (t) => {
  let release;
  const a = await app(t, () => new Promise((r) => { release = () => r({ result: { ftp_w: 250 } }); }));
  await assert.rejects(a.ask('dft_' + 'A'.repeat(43))('get_athlete'), refused('bad-key'));
  const { token, grant } = a.key();
  a.key();                                                     // another key keeps the socket open
  const pending = a.ask(token)('get_athlete');
  while (!release) await new Promise((r) => setTimeout(r, 5));
  a.grants.revoke(grant.id, 'default');
  release();
  await assert.rejects(pending, refused('bad-key'));
  await assert.rejects(a.ask(token)('get_athlete'), refused('bad-key'));
});

test('keys never leave, whatever the page answers', async (t) => {
  let result;
  const a = await app(t, async () => result);
  const call = a.ask(a.key(['health', 'plan']).token);
  result = { result: { ftp_w: 250, apiKey: 'garmin-key', identity: { nsec: NSEC }, token: 'x' } };
  assert.deepEqual(await call('get_athlete'), { ftp_w: 250 });
  result = { result: { ftp_w: 250, note: `backup: ${NSEC}` } };
  await assert.rejects(call('get_athlete'), refused('refused'));
  result = { code: 'tool', message: `No ride ${NSEC}` };
  await assert.rejects(call('get_athlete'), (e) => e.code === 'refused' && !e.message.includes('nsec'));
});

test('the socket: private, no nonsense, no waiting for ever', async (t) => {
  const a = await app(t);
  const address = endpoint.readEndpoint(a.dataDir);
  if (process.platform !== 'win32') {
    assert.equal(fs.statSync(address).mode & 0o777, 0o600);
    assert.equal(fs.statSync(path.dirname(address)).mode & 0o777, 0o700);
  }
  const raw = (text) => new Promise((resolve) => {
    const s = net.connect(address, () => s.write(text));
    let got = '';
    s.on('data', (d) => { got += d; });
    s.on('error', () => {});
    s.on('close', () => resolve(got));
    s.on('end', () => s.end());
  });
  assert.equal(JSON.parse(await raw('not json\n')).code, 'bad-request');
  assert.equal(JSON.parse(await raw('null\n')).code, 'bad-request');
  assert.equal(JSON.parse(await raw('x'.repeat(3000))).code, 'bad-request');
  assert.equal(await raw('{"v":1'), '');                      // never finished: hung up
  a.server.stop();
  assert.equal(endpoint.readEndpoint(a.dataDir), null);
  await assert.rejects(a.ask(a.key().token)('get_athlete'), refused('closed'));
});

// --- the page's side ---------------------------------------------------------------------

test('the page answers for the key\'s own athlete only', async () => {
  const warn = console.warn; console.warn = () => {};
  const answer = createAnswerer({
    rider: () => 'default',
    tools: {
      list_rides: async (args, { scopes }) => ({ args, scopes }),
      get_form: async () => { throw new CoachError('from is after to.'); },
      get_plan: async () => { throw new Error('internal detail'); },
      get_athlete: async () => ({ connector: { apiKey: 'x' } }),
    },
  });
  const ask = (tool, rider = 'default') => answer({ tool, args: {}, scopes: ['read'], rider });
  assert.deepEqual(await ask('list_rides'), { result: { args: {}, scopes: ['read'] } });
  assert.deepEqual(await ask('list_rides', 'other'), { code: 'other-rider' });
  assert.deepEqual(await ask('get_form'), { code: 'tool', message: 'from is after to.' });
  assert.deepEqual(await ask('get_plan'), { code: 'failed' });
  assert.deepEqual(await ask('get_athlete'), { code: 'refused' });
  assert.equal((await ask('toString')).code, 'failed');
  console.warn = warn;
});

// --- MCP over stdio, as an AI app starts it -------------------------------------------------

const INDEX = new URL('../server/mcp/index.mjs', import.meta.url).pathname;
async function mcp(t, token, dataDir) {
  const transport = new StdioClientTransport({ command: process.execPath, args: [INDEX], env: { PATH: process.env.PATH, DAFT_MCP_TOKEN: token, DAFT_DATA_DIR: dataDir }, stderr: 'ignore' });
  const client = new Client({ name: 'test', version: '1' });
  const problems = [];
  client.onerror = (e) => problems.push(e);                    // anything but the protocol on stdout ends up here
  await client.connect(transport);
  t.after(() => client.close());
  return { client, problems, call: (name, args = {}) => client.callTool({ name, arguments: args }) };
}

test('MCP: a read-only key gets get_athlete, not get_health or plan_workout', async (t) => {
  const a = await app(t);
  const { token, grant } = a.key();
  a.key();
  const { client, call, problems } = await mcp(t, token, a.dataDir);
  const { tools } = await client.listTools();
  assert.equal(tools.find((x) => x.name === 'get_athlete').annotations.readOnlyHint, true);
  for (const x of tools) assert.ok(Object.hasOwn(TOOLS, x.name), x.name);

  const ok = await call('get_athlete');
  assert.ok(!ok.isError);
  assert.deepEqual(JSON.parse(ok.content[0].text), { ftp_w: 250 });

  const h = await call('get_health');
  assert.equal(h.isError, true);
  assert.match(h.content[0].text, /may not read health data/);
  const p = await call('plan_workout', { day: '2027-01-04', workout_id: 'x' });
  assert.equal(p.isError, true);
  assert.match(p.content[0].text, /may not plan/);

  a.grants.revoke(grant.id, 'default');
  assert.match((await call('get_athlete')).content[0].text, /not valid/);
  a.server.stop();
  assert.match((await call('get_athlete')).content[0].text, /not open/);
  assert.deepEqual(problems, []);
});

test('the MCP server is put in the data folder, and again only when it changed', () => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'daft-mcp-'));
  try {
    const from = path.join(dir, 'bundle.mjs'), to = path.join(dir, 'ai', 'daft-mcp.mjs');
    assert.equal(installMcp(from, dir), false);                  // a checkout without a bundle
    fs.writeFileSync(from, 'one');
    assert.deepEqual([installMcp(from, dir), installMcp(from, dir)], [true, false]);
    fs.writeFileSync(from, 'two');
    assert.equal(installMcp(from, dir), true);
    assert.equal(fs.readFileSync(to, 'utf8'), 'two');
  } finally { fs.rmSync(dir, { recursive: true, force: true }); }
});

test('createPageLink attaches WebContents listeners only once and revoke surfaces save failure', async (t) => {
  const { EventEmitter } = await import('node:events');
  const { createPageLink } = await import('../electron/ai-bridge.cjs');
  const link = createPageLink({ answerMs: 50 });
  const contents = Object.assign(new EventEmitter(), { isDestroyed: () => false, send: () => {} });
  link.ready(contents);
  link.ready(contents);
  contents.emit('did-start-navigation', { isMainFrame: true, isSameDocument: false });
  link.ready(contents);
  assert.equal(contents.listenerCount('destroyed'), 1);
  assert.equal(contents.listenerCount('did-start-navigation'), 1);

  const dir = tmp(t);
  const file = path.join(dir, 'grants.json');
  const grants = createGrants({ file });
  const { grant } = grants.create({ name: 'Test', rider: 'default' });
  fs.rmSync(file);
  fs.mkdirSync(file); // make renameSync(tmp, file) fail with EISDIR/EPERM
  const errors = [];
  const origError = console.error;
  console.error = (...a) => errors.push(a.join(' '));
  try {
    assert.throws(() => grants.revoke(grant.id, 'default'));
  } finally {
    console.error = origError;
  }
  assert.ok(errors.some((line) => line.includes(':ai-grants :save')));
});

test('MCP registerTools and electron/ai-contract.cjs share exact 14-tool parity', async () => {
  const { registerTools } = await import('../server/mcp/tools.mjs');
  const registered = new Map();
  const fakeServer = { registerTool: (name, config) => registered.set(name, config) };
  registerTools(fakeServer, async () => ({}));

  const mcpNames = [...registered.keys()].sort();
  const contractToolNames = Object.keys(contract.TOOLS).sort();
  const contractOutputNames = Object.keys(contract.OUTPUT).sort();
  assert.equal(mcpNames.length, 14);
  assert.deepEqual(mcpNames, contractToolNames);
  assert.deepEqual(contractOutputNames, contractToolNames);
  for (const [name, scope] of Object.entries(contract.TOOLS)) {
    assert.ok(contract.SCOPES.includes(scope), `${name}: unknown scope ${scope}`);
    const cfg = registered.get(name);
    assert.ok(cfg?.inputSchema, `${name}: missing inputSchema`);
    assert.equal(typeof cfg?.annotations?.readOnlyHint, 'boolean', `${name}: missing readOnlyHint`);
    assert.equal(cfg.annotations.readOnlyHint, scope === 'read' || scope === 'health' || name === 'propose_plan');
  }
});
