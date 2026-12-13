// The desktop app's pinned connection to the phone, end to end in Electron:
//   npm run test:electron
// Real electron/pairing-transport.cjs and electron/preload.cjs; the "phones"
// are wss servers on this machine's private IPv4 address, with throwaway
// certificates made here by openssl (needs a display and a private address).

const { app, BrowserWindow, protocol, ipcMain, session } = require('electron');
const { execFileSync } = require('node:child_process');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const https = require('node:https');
const { WebSocketServer } = require('ws');
const { createPairingTransport, certificateSha256 } = require('../../electron/pairing-transport.cjs');
const { withSecurityHeaders } = require('../../electron/app-csp.cjs');

protocol.registerSchemesAsPrivileged([{ scheme: 'app', privileges: { standard: true, secure: true, supportFetchAPI: true } }]);
app.on('window-all-closed', () => {});

const tmp = fs.mkdtempSync(path.join(os.tmpdir(), 'daftfit-pin-test-'));
const lanIp = Object.values(os.networkInterfaces()).flat()
    .find(a => a && a.family === 'IPv4' && /^(10\.|192\.168\.|172\.(1[6-9]|2\d|3[01])\.)/.test(a.address))?.address;

function makeCert(name) {
    const key = path.join(tmp, `${name}.key`), crt = path.join(tmp, `${name}.crt`);
    execFileSync('openssl', ['req', '-x509', '-newkey', 'ec', '-pkeyopt', 'ec_paramgen_curve:P-256', '-nodes', '-days', '1',
        '-subj', `/CN=daftfit-phone-${name}`, '-keyout', key, '-out', crt], { stdio: 'ignore' });
    const pem = fs.readFileSync(crt, 'utf8');
    return { key: fs.readFileSync(key), cert: pem, fp: certificateSha256(pem).toString('base64url') };
}

function phone(cert, port, host = lanIp) {
    const srv = https.createServer({ cert: cert.cert, key: cert.key });
    const wss = new WebSocketServer({ server: srv });
    const p = { srv, wss, opened: 0, closed: 0, clients: new Set() };
    wss.on('connection', ws => {
        p.opened++; p.clients.add(ws);
        ws.on('message', m => ws.send('echo:' + m));
        ws.on('close', () => { p.closed++; p.clients.delete(ws); });
    });
    p.close = () => new Promise(r => { for (const c of p.clients) c.terminate(); wss.close(); srv.close(() => r()); });
    return new Promise(r => srv.listen(port, host, () => r(p)));
}

async function rawSocket(ses, url) {
    const w = new BrowserWindow({ show: false, webPreferences: { session: ses, sandbox: true } });
    await w.loadURL('data:text/html,x').catch(() => {});
    const ok = await w.webContents.executeJavaScript(`new Promise(res => {
        const ws = new WebSocket(${JSON.stringify(url)});
        ws.onopen = () => { ws.close(); res(true); };
        ws.onerror = () => res(false);
        setTimeout(() => res(false), 4000);
    })`);
    w.destroy();
    return ok;
}

const results = [];
const check = (name, cond, detail = '') => {
    results.push(!!cond);
    console.log(`${cond ? 'PASS' : 'FAIL'}  ${name}${detail ? `  (${detail})` : ''}`);
};
const sleep = ms => new Promise(r => setTimeout(r, ms));
async function until(fn, ms = 5000) {
    const end = Date.now() + ms;
    while (Date.now() < end) { if (await fn()) return true; await sleep(50); }
    return false;
}

app.whenReady().then(async () => {
    if (!lanIp) { console.log('SKIP  no private IPv4 address on this machine'); app.exit(0); return; }
    protocol.handle('app', () => withSecurityHeaders(new Response('<!doctype html><title>test</title><script>window.__inlineRan = true;</script>', { headers: { 'content-type': 'text/html' } })));
    const transport = createPairingTransport({
        electron: require('electron'),
        isTrusted: e => String(e.senderFrame?.url ?? '').startsWith('app://daft/'),
        connectTimeoutMs: 1500,
    });
    transport.register(ipcMain);

    const preload = path.join(__dirname, '..', '..', 'electron', 'preload.cjs');
    const appWindow = async () => {
        const w = new BrowserWindow({ show: false, webPreferences: { contextIsolation: true, sandbox: true, preload } });
        await w.loadURL('app://daft/');
        await w.webContents.executeJavaScript(`window.__ev = []; window.daftDesktop.pairing.onEvent(e => window.__ev.push(e)); true`);
        return w;
    };
    const page = await appWindow();
    const js = (w, code) => w.webContents.executeJavaScript(code);
    const connect = (w, pin) => js(w, `window.daftDesktop.pairing.connect(${JSON.stringify(pin)})`);

    const cspMeta = await js(page, `fetch('app://daft/').then(r => ({ ran: !!window.__inlineRan, csp: r.headers.get('content-security-policy'), nosniff: r.headers.get('x-content-type-options') }))`);
    check('app://daft/ CSP blocks inline script and sets security headers',
        !cspMeta.ran && cspMeta.csp?.includes("script-src 'self'") && cspMeta.nosniff === 'nosniff',
        JSON.stringify(cspMeta));

    const good = makeCert('good'), evil = makeCert('evil'), rekeyed = makeCert('rekeyed');
    const PORT_A = 48791, PORT_EVIL = 48792, PORT_NONE = 48793, PORT_LOCAL = 48794;
    let phoneA = await phone(good, PORT_A);
    const phoneEvil = await phone(evil, PORT_EVIL);
    const phoneLocal = await phone(good, PORT_LOCAL, '127.0.0.1');
    const pin = { hosts: [lanIp], port: PORT_A, fingerprint: good.fp };
    console.log(`phone at wss://${lanIp}:${PORT_A}`);

    // 1. the right certificate at the right address
    const c1 = await connect(page, pin);
    check('right pin: connected', c1.ok && c1.id, JSON.stringify(c1));
    check('frames go both ways', await js(page, `window.daftDesktop.pairing.send(${JSON.stringify(c1.id)}, '{"type":"hello"}')`)
        && await until(() => js(page, `window.__ev.some(e => e.type === 'message' && e.data === 'echo:{"type":"hello"}')`)));
    check('one connection, one live session', transport.openConnections() === 1 && transport.liveSessions() === 1,
        `${transport.openConnections()} / ${transport.liveSessions()}`);

    // 2. a wrong certificate where the phone should be
    const c2 = await connect(page, { ...pin, port: PORT_EVIL });
    check('wrong certificate: refused as pin-mismatch', !c2.ok && c2.code === 'pin-mismatch', JSON.stringify(c2));
    check('its session was disposed at once', transport.liveSessions() === 1, String(transport.liveSessions()));

    // 3. the right certificate at an address that wasn't in the link
    const c3 = await connect(page, { ...pin, hosts: ['127.0.0.1'] });
    check('a non-private address is never dialled', !c3.ok && c3.code === 'bad-link', JSON.stringify(c3));
    const s3 = transport._internals.pinnedSession(lanIp, PORT_A, Buffer.from(good.fp, 'base64url'));
    check('a pinned session reaches its own address', await rawSocket(s3, `wss://${lanIp}:${PORT_A}/`));
    check('...and nothing else, even with the right certificate', !(await rawSocket(s3, `wss://127.0.0.1:${PORT_LOCAL}/`)));
    transport._internals.disposeSession(s3);

    // 4. ordinary browsing never trusts the phone
    check('the app\'s own session refuses the phone', !(await rawSocket(session.defaultSession, `wss://${lanIp}:${PORT_A}/`)));
    check('...from the page too', !(await js(page, `new Promise(res => { const ws = new WebSocket('wss://${lanIp}:${PORT_A}/');
        ws.onopen = () => res(true); ws.onerror = () => res(false); setTimeout(() => res(false), 4000); })`)));

    // 5. nothing listening
    const c5 = await connect(page, { ...pin, port: PORT_NONE });
    check('nothing at the address: unreachable', !c5.ok && c5.code === 'unreachable', JSON.stringify(c5));

    // 6. two addresses: the first one that answers with the phone's certificate
    const c6 = await connect(page, { ...pin, hosts: ['10.255.255.1', lanIp] });
    check('second address used when the first is silent', c6.ok, JSON.stringify(c6));
    await js(page, `window.daftDesktop.pairing.close(${JSON.stringify(c6.id)})`);

    // 7. the page closes; the phone closes
    await js(page, `window.daftDesktop.pairing.close(${JSON.stringify(c1.id)})`);
    check('page close reaches the phone', await until(() => phoneA.clients.size === 0));
    check('...and disposes every session', await until(() => transport.liveSessions() === 0 && transport.openConnections() === 0),
        `${transport.openConnections()} / ${transport.liveSessions()}`);
    const c7 = await connect(page, pin);
    for (const ws of phoneA.clients) ws.close();
    check('phone close reaches the page as closed', await until(() => js(page, `window.__ev.some(e => e.id === ${JSON.stringify(c7.id)} && e.type === 'closed' && e.code === 'closed')`)));
    check('...and its session is disposed', await until(() => transport.liveSessions() === 0));

    // 8. the phone re-keys: an old pin is refused, a new pin works, the old session stays dead
    const old = transport._internals.pinnedSession(lanIp, PORT_A, Buffer.from(good.fp, 'base64url'));
    check('before re-keying, a session pinned to the old certificate connects', await rawSocket(old, `wss://${lanIp}:${PORT_A}/`));
    transport._internals.disposeSession(old);
    await phoneA.close();
    phoneA = await phone(rekeyed, PORT_A);
    const c8a = await connect(page, pin);
    check('changed certificate under the old pin: pin-mismatch', !c8a.ok && c8a.code === 'pin-mismatch', JSON.stringify(c8a));
    const c8b = await connect(page, { ...pin, fingerprint: rekeyed.fp });
    check('the new pin connects, in a fresh session', c8b.ok, JSON.stringify(c8b));
    const stale = transport._internals.pinnedSession(lanIp, PORT_A, Buffer.from(rekeyed.fp, 'base64url'));
    transport._internals.disposeSession(stale);
    check('a disposed session refuses even the matching certificate', !(await rawSocket(stale, `wss://${lanIp}:${PORT_A}/`)));
    await js(page, `window.daftDesktop.pairing.close(${JSON.stringify(c8b.id)})`);

    // 9. who may use it
    const c9 = await connect(page, { ...pin, fingerprint: rekeyed.fp });
    const other = await appWindow();
    check('another window can\'t send on this connection', (await js(other, `window.daftDesktop.pairing.send(${JSON.stringify(c9.id)}, 'x')`)) === false);
    check('...or close it', (await js(other, `window.daftDesktop.pairing.close(${JSON.stringify(c9.id)})`)) === false && transport.openConnections() === 1);
    const stranger = new BrowserWindow({ show: false, webPreferences: { contextIsolation: true, sandbox: true, preload } });
    await stranger.loadURL('data:text/html,<title>not the app</title>');
    const c9b = await js(stranger, `window.daftDesktop.pairing.connect(${JSON.stringify(pin)})`);
    check('a page that isn\'t the app can\'t connect', !c9b.ok && c9b.code === 'not-allowed', JSON.stringify(c9b));
    page.destroy();
    check('closing the window closes its connections', await until(() => transport.openConnections() === 0 && transport.liveSessions() === 0));

    other.destroy(); stranger.destroy();
    await Promise.all([phoneA.close(), phoneEvil.close(), phoneLocal.close()]);
    fs.rmSync(tmp, { recursive: true, force: true });
    const ok = results.every(Boolean);
    console.log(ok ? `\nALL PASS (${results.length})` : `\nFAILED ${results.filter(r => !r).length} of ${results.length}`);
    app.exit(ok ? 0 : 1);
}).catch(e => { console.error(e); app.exit(1); });
