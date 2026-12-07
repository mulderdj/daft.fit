// AI access in Electron: the real preload and main-process bridge, a page that
// answers, and the MCP server's client. npm run test:electron

const { app, BrowserWindow, protocol, ipcMain } = require('electron');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { createAiAccess } = require('../../electron/ai-bridge.cjs');
const { V } = require('../../electron/ai-contract.cjs');
const { readEndpoint } = require('../../electron/ai-endpoint.cjs');

protocol.registerSchemesAsPrivileged([{ scheme: 'app', privileges: { standard: true, secure: true } }]);
app.on('window-all-closed', () => {});

const results = [];
const check = (name, cond, detail = '') => {
    results.push(!!cond);
    console.log(`${cond ? 'PASS' : 'FAIL'}  ${name}${detail ? `  (${detail})` : ''}`);
};
const codeOf = p => p.then(() => 'ok', e => e.code ?? e.message);

app.whenReady().then(async () => {
    const dataDir = fs.mkdtempSync(path.join(os.tmpdir(), 'daft-ai-electron-'));
    try {
        const { createClient } = await import('../../server/mcp/client.mjs');
        protocol.handle('app', () => new Response('<!doctype html><title>test</title>', { headers: { 'content-type': 'text/html' } }));
        const ai = createAiAccess({
            dataDir, grantsFile: path.join(dataDir, 'ai-access.json'), answerMs: 500, output: { get_athlete: { ftp_w: V }, get_form: { x: V } },
            isTrusted: e => String(e.senderFrame?.url ?? '').startsWith('app://daft/'),
        });
        ai.register(ipcMain);
        await ai.start();
        check('no key: no socket', readEndpoint(dataDir) === null);

        const open = async url => {
            const w = new BrowserWindow({ show: false, webPreferences: { contextIsolation: true, sandbox: true, preload: path.join(__dirname, '..', '..', 'electron', 'preload.cjs') } });
            await w.loadURL(url);
            return w;
        };
        const other = await open('app://elsewhere/');
        const denied = await other.webContents.executeJavaScript(`daftDesktop.aiAccess.create({name: 'x', rider: 'default'}).then(() => 'made', () => 'denied')`);
        check('another page can\'t make a key', denied === 'denied');

        const win = await open('app://daft/');
        const js = code => win.webContents.executeJavaScript(code);
        const { token, grant } = await js(`daftDesktop.aiAccess.create({name: 'Test', scopes: [], rider: 'default'})`);
        for(let i = 0; i < 100 && !readEndpoint(dataDir); i++) await new Promise(r => setTimeout(r, 20));
        check('a key opens the socket', !!readEndpoint(dataDir));
        const call = createClient({ token, dataDir });
        check('before the page is ready', await codeOf(call('get_athlete')) === 'not-ready');

        const answer = `daftDesktop.aiAccess.answer(async c => { window.seen = c; if(c.tool === 'get_form') return new Promise(() => {}); return {result: {ftp_w: 250, apiKey: 'k'}}; })`;
        await js(answer);
        const got = await call('get_athlete');
        check('the page answers, only allowed fields come out', JSON.stringify(got) === '{"ftp_w":250}', JSON.stringify(got));
        check('the page gets the rider and scopes, not the key', await js(`JSON.stringify(window.seen)`) === '{"tool":"get_athlete","args":{},"scopes":["read"],"rider":"default"}');
        check('health is refused', await codeOf(call('get_health')) === 'no-health');
        check('planning is refused', await codeOf(call('plan_workout')) === 'no-plan');
        check('a page that hangs', await codeOf(call('get_form')) === 'timeout');

        await win.loadURL('app://daft/?again');
        check('after a reload, until ready', await codeOf(call('get_athlete')) === 'not-ready');
        await js(answer);
        check('ready again', await codeOf(call('get_athlete')) === 'ok');

        await js(`daftDesktop.aiAccess.revoke(${JSON.stringify(grant.id)}, 'default')`);
        check('removed: refused and the socket closed', await codeOf(call('get_athlete')) === 'closed' && readEndpoint(dataDir) === null);
        ai.stop();
    } catch(e) {
        check('no error', false, e.stack);
    }
    fs.rmSync(dataDir, { recursive: true, force: true });
    console.log(results.every(Boolean) ? `ALL PASS (${results.length})` : 'FAILED');
    app.exit(results.every(Boolean) ? 0 : 1);
});
