//
// The desktop app's door for AI apps: the MCP server (server/mcp) connects to
// a local socket, shows its key and asks for one tool; this checks the key and
// its scopes, has the app's page answer, and lets only allowed fields out.
//
// One request per connection, one JSON line each way:
//   {v: 1, token, tool, args}  ->  {ok: true, result} | {ok: false, code, message}
//
// The page (src/coach/bridge.js) reads, works out and writes; it never sees
// the key. The socket is open only while there is a key. Nothing of a request
// or an answer is logged.
//

const fs = require('node:fs');
const net = require('node:net');
const path = require('node:path');
const { TOOLS, ERRORS, OUTPUT, allow, assertNoSecrets } = require('./ai-contract.cjs');
const { createGrants } = require('./ai-grants.cjs');
const { newAddress, writeEndpoint, clearEndpoint } = require('./ai-endpoint.cjs');

const MAX_REQUEST = 1024 * 1024;
const MAX_ANSWER = 4 * 1024 * 1024;
const MAX_OPEN = 16;
const ASK_MS = 10 * 1000;            // to send the request
const ANSWER_MS = 60 * 1000;         // for the page to answer

const own = (o, k) => Object.prototype.hasOwnProperty.call(o, k);
const refusal = (code, message) => ({ok: false, code, message: message ?? ERRORS[code] ?? ERRORS.failed});

/**
 * Checks one request and answers it.
 * ask: ({tool, args, scopes, rider}) => the page's {result} or {code, message}
 */
function createGate({grants, ask, output = OUTPUT}) {
    return async function answer(req) {
        if(typeof req !== 'object' || req === null || req.v !== 1) return refusal('bad-request');
        const grant = grants.check(req.token);
        if(!grant) return refusal('bad-key');
        const args = req.args ?? {};
        if(typeof req.tool !== 'string' || !own(TOOLS, req.tool) || typeof args !== 'object' || Array.isArray(args)) return refusal('bad-request');
        const scope = TOOLS[req.tool];
        if(!grant.scopes.includes(scope)) return refusal(`no-${scope}`);
        grants.used(grant.id);

        let got;
        try {
            got = await ask({tool: req.tool, args, scopes: grant.scopes, rider: grant.rider});
        } catch(e) {
            return refusal(own(ERRORS, e?.code ?? '') ? e.code : 'failed');
        }
        // removed while the page was working: nothing goes out any more
        if(!grants.has(grant.id)) return refusal('bad-key');
        try {
            if(got?.code) {
                // a message for the AI app ("No ride with id …"), checked like any answer
                const message = typeof got.message === 'string' ? got.message.slice(0, 2000) : undefined;
                assertNoSecrets(message);
                return refusal(String(got.code), message);
            }
            const result = allow(own(output, req.tool) ? output[req.tool] : {}, got?.result, grant.scopes) ?? {};
            assertNoSecrets(result);
            return {ok: true, result};
        } catch(e) {
            return refusal('refused');
        }
    };
}

function createSocketServer({answer, dataDir, limits = {}}) {
    const {askMs = ASK_MS, maxRequest = MAX_REQUEST, maxOpen = MAX_OPEN} = limits;
    let server = null, address = null;
    const open = new Set();

    function onConnection(socket) {
        const end = reply => {
            if(socket.destroyed) return;
            let line = JSON.stringify(reply);
            if(Buffer.byteLength(line) > MAX_ANSWER) line = JSON.stringify(refusal('too-large'));
            socket.end(line + '\n');
        };
        socket.on('error', () => {});
        socket.on('close', () => open.delete(socket));
        if(open.size >= maxOpen) { end(refusal('busy')); return; }
        open.add(socket);

        const parts = [];
        let size = 0, asked = false;
        const timer = setTimeout(() => socket.destroy(), askMs);
        socket.on('close', () => clearTimeout(timer));
        socket.on('data', chunk => {
            if(asked) return;        // one request per connection
            size += chunk.length;
            if(size > maxRequest) { asked = true; clearTimeout(timer); end(refusal('bad-request')); return; }
            const at = chunk.indexOf(10);
            parts.push(at < 0 ? chunk : chunk.subarray(0, at));
            if(at < 0) return;
            asked = true;
            clearTimeout(timer);
            let req = null;
            try { req = JSON.parse(Buffer.concat(parts).toString('utf8')); } catch(_) {}
            answer(req).then(end, () => end(refusal('failed')));
        });
    }

    return {
        get address() { return address; },
        listening: () => !!server,
        async start() {
            if(server) return;
            const at = newAddress(dataDir);
            // a socket left by a crash; the app runs once per data folder, so nobody listens on it
            if(process.platform !== 'win32') fs.rmSync(at, {force: true});
            const s = net.createServer({allowHalfOpen: true}, onConnection);
            server = s; address = at;
            try {
                await new Promise((resolve, reject) => { s.once('error', reject); s.listen(at, () => { s.off('error', reject); resolve(); }); });
                s.on('error', () => {});
                if(server !== s) return;     // stopped meanwhile
                if(process.platform !== 'win32') fs.chmodSync(at, 0o600);
                writeEndpoint(dataDir, at);
            } catch(e) {
                if(server === s) { server = null; address = null; }
                s.close(() => {});
                throw e;
            }
        },
        stop() {
            if(!server) return;
            const s = server;
            server = null; address = null;
            s.close(() => {});
            for(const c of open) c.destroy();
            try { clearEndpoint(dataDir); } catch(_) {}
        },
    };
}

/** asks the app's page over IPC; one page, which says when it is ready */
function createPageLink({answerMs = ANSWER_MS} = {}) {
    let page = null, last = 0;
    const waiting = new Map();
    const watched = new WeakSet();
    const fail = code => Object.assign(new Error(code), {code});
    const drop = () => {
        page = null;
        for(const w of waiting.values()) w.reject(fail('not-ready'));
        waiting.clear();
    };
    return {
        ready(contents) {
            if(!watched.has(contents)) {
                watched.add(contents);
                contents.once('destroyed', () => { if(page === contents) drop(); });
                contents.on('did-start-navigation', e => { if(page === contents && e.isMainFrame && !e.isSameDocument) drop(); });
            }
            page = contents;
        },
        reply(contents, id, got) {
            const w = contents === page ? waiting.get(id) : null;
            if(!w) return false;
            waiting.delete(id);
            w.resolve(got);
            return true;
        },
        ask(call) {
            if(!page || page.isDestroyed()) return Promise.reject(fail('not-ready'));
            const id = ++last;
            return new Promise((resolve, reject) => {
                const timer = setTimeout(() => { waiting.delete(id); reject(fail('timeout')); }, answerMs);
                waiting.set(id, {
                    resolve: v => { clearTimeout(timer); resolve(v); },
                    reject: e => { clearTimeout(timer); reject(e); },
                });
                page.send('ai:call', {id, ...call});
            });
        },
    };
}

// The MCP server as one file at a path that stays the same: an AppImage runs
// from another folder every time. AI apps start it with Node.
function installMcp(from, dataDir) {
    if(!from || !fs.existsSync(from)) return false;
    const to = path.join(dataDir, 'ai', 'daft-mcp.mjs');
    const code = fs.readFileSync(from);
    if(fs.existsSync(to) && fs.readFileSync(to).equals(code)) return false;
    fs.mkdirSync(path.dirname(to), {recursive: true, mode: 0o700});
    fs.writeFileSync(`${to}.new`, code, {mode: 0o600});
    fs.renameSync(`${to}.new`, to);
    return true;
}

/** everything together, for main.cjs */
function createAiAccess({dataDir, grantsFile, mcpFile = '', isTrusted, warn = m => console.warn(m), output, answerMs}) {
    const link = createPageLink({answerMs});
    const grants = createGrants({file: grantsFile, onChange: () => follow()});
    const sockets = createSocketServer({answer: createGate({grants, ask: link.ask, output}), dataDir});
    // open while there is a key
    function follow() {
        if(!grants.count()) { sockets.stop(); return Promise.resolve(); }
        try { installMcp(mcpFile, dataDir); } catch(e) { warn(`:ai-access :mcp ${e?.code ?? 'failed'}`); }
        return sockets.start().catch(e => warn(`:ai-access :listen ${e?.code ?? 'failed'}`));
    }
    return {
        start: follow,
        stop: () => sockets.stop(),
        register(ipcMain) {
            const handle = (name, fn) => ipcMain.handle(name, (e, ...args) => {
                if(!isTrusted(e)) throw new Error('Not allowed.');
                return fn(e, ...args);
            });
            handle('ai:list', (_e, rider) => grants.list(String(rider)));
            handle('ai:create', (_e, o) => grants.create({name: o?.name, scopes: o?.scopes, rider: o?.rider}));
            handle('ai:revoke', (_e, id, rider) => grants.revoke(String(id), String(rider)));
            handle('ai:riders', (_e, ids) => { if(Array.isArray(ids) && ids.length) grants.keepRiders(ids.map(String)); });
            handle('ai:ready', e => { link.ready(e.sender); });
            handle('ai:reply', (e, id, got) => link.reply(e.sender, id, got));
        },
    };
}

module.exports = { createAiAccess, createGate, createSocketServer, createPageLink, installMcp };
