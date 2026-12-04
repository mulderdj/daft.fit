//
// Soigneur Studio as a desktop app (Electron). The window shows the same
// build as the web app (dist/), served as app://soigneur/ so it stays one
// origin: requests to /api go on to the account server, whose address was
// set at build (electron/server.json, from .env SOIGNEUR_HOST) and can be
// changed with SOIGNEUR_SERVER=https://host:8443 or <userData>/server.json.
//
// Linux (AppImage) and Windows (portable .exe, zip): npm run desktop:dist /
// desktop:win. Web Bluetooth works as in Chrome; Electron has no device chooser of its
// own, so this one waits a few seconds for devices and asks.
//

let electronApi = {};
try { electronApi = require('electron'); } catch(_) {}
const { app, BrowserWindow, protocol, net, session, dialog, shell, ipcMain, screen, nativeTheme, Menu, safeStorage } = electronApi;
const path = require('node:path');
const fs = require('node:fs');
const crypto = require('node:crypto');
const https = require('node:https');
const { pathToFileURL } = require('node:url');

const SCHEME = 'app';
const HOST = 'soigneur';
const ROOT = path.join(__dirname, '..', 'dist');
const IN_ELECTRON = !!(app && typeof app.commandLine?.appendSwitch === 'function');
const RES = IN_ELECTRON && app.isPackaged ? process.resourcesPath : path.join(__dirname, '..');

if(IN_ELECTRON) {
    // Web Bluetooth is behind this switch on Linux
    app.commandLine.appendSwitch('enable-experimental-web-platform-features');
    app.setName('Soigneur Studio');

    protocol.registerSchemesAsPrivileged([
        {scheme: SCHEME, privileges: {standard: true, secure: true, supportFetchAPI: true, corsEnabled: true, stream: true}},
    ]);
}

function readJson(file) {
    try { return JSON.parse(fs.readFileSync(file, 'utf8')); } catch(_) { return null; }
}

function serverOrigin() {
    const raw = process.env.SOIGNEUR_SERVER
        ?? readJson(path.join(app.getPath('userData'), 'server.json'))?.origin
        ?? readJson(path.join(__dirname, 'server.json'))?.origin
        ?? '';
    try { return raw ? new URL(raw).origin : ''; } catch(_) { return ''; }
}

// the account server's certificate comes from its own (Caddy) root: trusted
// for that server only, when the root is bundled (soigneur-root.crt)
function bundledRoot() {
    for(const file of [path.join(RES, 'soigneur-root.crt'), path.join(__dirname, '..', 'soigneur-root.crt')]) {
        try { return new crypto.X509Certificate(fs.readFileSync(file)); } catch(_) { /* next */ }
    }
    return null;
}

// the chain the server sent (leaf, intermediate…) signed link by link, its
// the chain the server sent (leaf first), each certificate valid today and
// signed by the next, the leaf for `host`; null when it isn't
function validChain(cert, host) {
    const chain = [];
    for(let c = cert; c && chain.length < 5; c = c.issuerCert) {
        try { chain.push(new crypto.X509Certificate(c.data)); } catch(_) { return null; }
    }
    if(!chain.length || !(chain[0].checkHost(host) || chain[0].checkIP(host))) return null;
    const now = Date.now();
    for(const c of chain) if(Date.parse(c.validFrom) > now || Date.parse(c.validTo) < now) return null;
    for(let i = 1; i < chain.length; i++) if(!chain[i].ca) return null;
    for(let i = 0; i < chain.length - 1; i++) if(!chain[i].verify(chain[i + 1].publicKey)) return null;
    return chain;
}

// the chain ends at `root` (or is signed by it)
function endsAt(chain, root) {
    const now = Date.now();
    if(!root?.ca || Date.parse(root.validFrom) > now || Date.parse(root.validTo) < now) return false;
    const last = chain[chain.length - 1];
    return last.fingerprint256 === root.fingerprint256 || last.verify(root.publicKey);
}

// roots the rider confirmed, per server host: <userData>/trusted-roots.json {host: [pem]}
const trustedFile = () => path.join(app.getPath('userData'), 'trusted-roots.json');

function storedRoots(host) {
    const pems = readJson(trustedFile())?.[host];
    return (Array.isArray(pems) ? pems : []).map(pem => {
        try { return new crypto.X509Certificate(pem); } catch(_) { return null; }
    }).filter(Boolean);
}

function storeRoot(host, pem) {
    const all = readJson(trustedFile()) ?? {};
    all[host] = [...new Set([...(Array.isArray(all[host]) ? all[host] : []), pem])];
    fs.writeFileSync(trustedFile(), JSON.stringify(all, null, 2) + '\n', {mode: 0o600});
}

// the server in use; Settings > Server changes it (server:set)
let origin = '';

// a chain from the server that no known root vouches for: kept so the rider
// can be asked about its root (untrustedRoot)
let refused = null;       // {host, chain}
let pendingRoot = null;   // {host, pem, fingerprint, subject}: the root the rider is asked about

// requests to the account server go through a session of their own: after
// the rider trusts a root, a fresh one (in memory) forgets the cached refusal
let apiSession = null;
let apiSessions = 0;

function verifyProc(req, done) {
    if(req.verificationResult === 'net::OK') return done(0);
    const host = origin ? new URL(origin).hostname : null;
    if(req.hostname !== host) return done(-3);   // the browser's own verdict
    const chain = validChain(req.certificate, host);
    const roots = [bundledRoot(), ...storedRoots(host)].filter(Boolean);
    if(chain && roots.some(r => endsAt(chain, r))) return done(0);
    refused = chain ? {host, chain} : null;
    done(-2);
}

function trustServer() {
    session.defaultSession.setCertificateVerifyProc(verifyProc);
    apiSession = session.fromPartition(`soigneur-api-${++apiSessions}`);
    apiSession.setCertificateVerifyProc(verifyProc);
}

// the server's root, from the server itself (Caddy serves it), taken only
// when the chain the server sent ends at it; the rider still confirms it
function fetchRoot(base) {
    if(typeof base !== 'string' || !base.startsWith('https://')) return Promise.resolve(null);
    return new Promise(resolve => {
        const req = https.get(`${base}/soigneur-root.crt`, {rejectUnauthorized: false, timeout: 5000}, res => {
            let body = '';
            res.setEncoding('utf8');
            res.on('data', d => { if(body.length < 20000) body += d; });
            res.on('end', () => resolve(res.statusCode === 200 ? body : null));
        });
        req.on('error', () => resolve(null));
        req.on('timeout', () => { req.destroy(); resolve(null); });
    });
}

async function untrustedRoot() {
    const host = origin ? new URL(origin).hostname : null;
    if(!refused || refused.host !== host) return null;
    const pem = await fetchRoot(origin);
    let root;
    try { root = new crypto.X509Certificate(pem ?? ''); } catch(_) { return null; }
    if(!root.ca || !root.verify(root.publicKey) || !endsAt(refused.chain, root)) return null;
    pendingRoot = {host, pem: root.toString(), fingerprint: root.fingerprint256, subject: root.subject.replace(/\n/g, ', ')};
    return pendingRoot;
}

// "192.168.1.20:8443" -> "https://192.168.1.20:8443"; "" -> ""; else throws
function normalizeOrigin(text) {
    const t = String(text ?? '').trim().replace(/\/+$/, '');
    if(!t) return '';
    const url = new URL(/^[a-z]+:\/\//i.test(t) ? t : `https://${t}`);
    if(!/^https?:$/.test(url.protocol)) throw new Error('Use an http(s) address.');
    return url.origin;
}

// only the app's own page may read or change the server
const fromApp = e => String(e.senderFrame?.url ?? '').startsWith(`${SCHEME}://${HOST}/`);

function serverSetting() {
    // the rider's key: sealed with the OS keychain (DPAPI, Keychain, libsecret);
    // only the app's own page may ask, and a plain-text backend counts as none
    const keychain = () => !!safeStorage?.isEncryptionAvailable?.() &&
        (process.platform !== 'linux' || safeStorage.getSelectedStorageBackend?.() !== 'basic_text');
    ipcMain.handle('keyvault:available', e => fromApp(e) && keychain());
    ipcMain.handle('keyvault:seal', (e, text) => {
        if(!fromApp(e) || !keychain()) throw new Error('Not allowed.');
        return safeStorage.encryptString(String(text)).toString('base64');
    });
    ipcMain.handle('keyvault:open', (e, data) => {
        if(!fromApp(e) || !keychain()) throw new Error('Not allowed.');
        return safeStorage.decryptString(Buffer.from(String(data), 'base64'));
    });

    ipcMain.handle('server:get', e => (fromApp(e) ? origin : null));
    ipcMain.handle('server:set', (e, text) => {
        if(!fromApp(e)) throw new Error('Not allowed.');
        const next = normalizeOrigin(text);
        const file = path.join(app.getPath('userData'), 'server.json');
        // empty: back to the one the app was built with
        if(next) fs.writeFileSync(file, JSON.stringify({origin: next}, null, 2) + '\n');
        else fs.rmSync(file, {force: true});
        origin = serverOrigin();
        refused = pendingRoot = null;
        trustServer();      // a fresh session: its certificate is checked again (and offered, if unknown)
        return origin;
    });
    // the rider confirmed the root shown to them (by its fingerprint)
    ipcMain.handle('server:trust-root', async (e, fingerprint) => {
        if(!fromApp(e)) throw new Error('Not allowed.');
        const host = origin ? new URL(origin).hostname : null;
        if(!pendingRoot || pendingRoot.host !== host || pendingRoot.fingerprint !== fingerprint) return false;
        storeRoot(host, pendingRoot.pem);
        refused = pendingRoot = null;
        trustServer();                                   // a fresh session: no cached refusal
        return true;
    });
}

const HOP = new Set(['origin', 'referer', 'host', 'connection', 'content-length']);

function serve() {
    protocol.handle(SCHEME, async req => {
        const url = new URL(req.url);
        if(url.pathname === '/api' || url.pathname.startsWith('/api/')) {
            if(!origin) return new Response(JSON.stringify({error: 'No account server set.'}), {status: 502, headers: {'content-type': 'application/json'}});
            const headers = new Headers();
            for(const [k, v] of req.headers) if(!HOP.has(k.toLowerCase())) headers.set(k, v);
            const hasBody = !['GET', 'HEAD'].includes(req.method);
            try {
                return await apiSession.fetch(`${origin}${url.pathname}${url.search}`, {
                    method: req.method, headers, body: hasBody ? req.body : undefined, ...(hasBody ? {duplex: 'half'} : {}),
                    bypassCustomProtocolHandlers: true,
                });
            } catch(e) {
                const root = await untrustedRoot();
                const body = root
                    ? {error: "This server's certificate isn't trusted on this device yet.", reason: 'untrusted-certificate', fingerprint: root.fingerprint, subject: root.subject}
                    : {error: 'The account server cannot be reached.', reason: 'unreachable'};
                return new Response(JSON.stringify(body), {status: 502, headers: {'content-type': 'application/json'}});
            }
        }
        // the app's own files; anything else is the app (it routes by hash)
        let pathname = '/index.html';
        try { pathname = decodeURIComponent(url.pathname); } catch(_) {}
        const file = path.normalize(path.join(ROOT, pathname));
        const inside = file.startsWith(ROOT + path.sep);
        const target = inside && fs.existsSync(file) && fs.statSync(file).isFile() ? file : path.join(ROOT, 'index.html');
        return net.fetch(pathToFileURL(target).toString());
    });
}

const THEME_STATE = () => path.join(app.getPath('userData'), 'theme.json');

function applyDesktopTheme(win, payload) {
    if(!payload || typeof payload !== 'object') return;
    const mode = payload.mode === 'light' ? 'light' : payload.mode === 'dark' ? 'dark' : null;
    const bg = typeof payload.bg === 'string' && /^#[0-9a-fA-F]{6}$/.test(payload.bg.trim()) ? payload.bg.trim() : null;
    if(mode && nativeTheme) nativeTheme.themeSource = mode;
    if(bg && win && !win.isDestroyed()) {
        try { win.setBackgroundColor(bg); } catch(_) {}
    }
    try {
        const prev = readJson(THEME_STATE()) ?? {};
        const next = {mode: mode ?? prev.mode ?? 'dark', bg: bg ?? prev.bg ?? '#151B23'};
        fs.writeFileSync(THEME_STATE(), JSON.stringify(next, null, 2) + '\n');
    } catch(_) {}
}

function clampWindowBounds(saved, displays = []) {
    const minW = 360, minH = 560;
    const width = Math.max(minW, Number.isFinite(saved?.width) ? Math.round(saved.width) : 1280);
    const height = Math.max(minH, Number.isFinite(saved?.height) ? Math.round(saved.height) : 860);
    const hasPos = Number.isFinite(saved?.x) && Number.isFinite(saved?.y);
    if(!Array.isArray(displays) || displays.length === 0) {
        return hasPos ? {x: Math.round(saved.x), y: Math.round(saved.y), width, height} : {width, height};
    }
    const x = hasPos ? Math.round(saved.x) : 0;
    const y = hasPos ? Math.round(saved.y) : 0;
    const visibleOn = hasPos ? displays.find(d => {
        const wa = d.workArea ?? d.bounds;
        if(!wa) return false;
        const ix = Math.min(x + width, wa.x + wa.width) - Math.max(x, wa.x);
        const iy = Math.min(y + height, wa.y + wa.height) - Math.max(y, wa.y);
        return ix >= 80 && iy >= 80;
    }) : null;
    if(visibleOn) {
        const wa = visibleOn.workArea ?? visibleOn.bounds;
        const w = Math.min(width, wa.width);
        const h = Math.min(height, wa.height);
        return {
            x: Math.max(wa.x, Math.min(x, wa.x + wa.width - 80)),
            y: Math.max(wa.y, Math.min(y, wa.y + wa.height - 80)),
            width: Math.max(minW, w),
            height: Math.max(minH, h),
        };
    }
    const primary = displays[0].workArea ?? displays[0].bounds ?? {width, height};
    return {
        width: Math.max(minW, Math.min(width, primary.width)),
        height: Math.max(minH, Math.min(height, primary.height)),
    };
}

// --- Bluetooth: stream discovered devices to the page's chooser dialog --------

const SCAN_MS = 10000, SETTLE_MS = 2500;

function bluetoothChooser(win) {
    let pending = null;
    const clear = (pickedId = '') => {
        const p = pending;
        pending = null;
        if(!p) return;
        clearTimeout(p.timeout);
        if(!p.settled) {
            p.settled = true;
            try { p.callback(pickedId); } catch(_) {}
        }
        if(!win.isDestroyed()) {
            try { win.webContents.send('bt:devices', {open: false, devices: []}); } catch(_) {}
        }
    };
    win.on('closed', () => clear(''));
    win.webContents.on('did-start-navigation', () => clear(''));

    ipcMain.removeHandler('bt:pick');
    ipcMain.removeHandler('bt:cancel');
    ipcMain.handle('bt:pick', (e, deviceId) => {
        if(!fromApp(e)) return false;
        clear(typeof deviceId === 'string' ? deviceId : '');
        return true;
    });
    ipcMain.handle('bt:cancel', e => {
        if(!fromApp(e)) return false;
        clear('');
        return true;
    });

    win.webContents.on('select-bluetooth-device', (event, devices, callback) => {
        event.preventDefault();
        if(process.env.SOIGNEUR_SMOKE) {
            if(!pending) {
                pending = {callback, devices: [], first: null, settled: false};
                pending.timeout = setTimeout(() => {
                    const list = (pending?.devices ?? []).slice(0, 8);
                    console.log(`smoke: bluetooth found ${JSON.stringify(list.map(d => d.deviceName || d.deviceId))}`);
                    clear('');
                }, SCAN_MS);
            }
            pending.callback = callback;
            pending.devices = devices;
            if(devices.length && !pending.first) {
                pending.first = Date.now();
                clearTimeout(pending.timeout);
                pending.timeout = setTimeout(() => {
                    const list = (pending?.devices ?? []).slice(0, 8);
                    console.log(`smoke: bluetooth found ${JSON.stringify(list.map(d => d.deviceName || d.deviceId))}`);
                    clear('');
                }, SETTLE_MS);
            }
            return;
        }
        if(!pending) pending = {callback, devices: [], settled: false, timeout: null};
        pending.callback = callback;
        pending.devices = devices;
        if(!win.isDestroyed()) {
            const list = devices.slice(0, 20).map(d => ({
                deviceId: d.deviceId,
                deviceName: d.deviceName || d.deviceId,
            }));
            win.webContents.send('bt:devices', {open: true, devices: list});
        }
    });
}

// --- window -----------------------------------------------------------------------

const STATE = () => path.join(app.getPath('userData'), 'window.json');

function createWindow() {
    const saved = readJson(STATE()) ?? {};
    const savedTheme = readJson(THEME_STATE()) ?? {};
    if(savedTheme.mode === 'light' || savedTheme.mode === 'dark') {
        if(nativeTheme) nativeTheme.themeSource = savedTheme.mode;
    }
    const bg = typeof savedTheme.bg === 'string' && /^#[0-9a-fA-F]{6}$/.test(savedTheme.bg) ? savedTheme.bg : '#151B23';
    const displays = screen?.getAllDisplays?.() ?? [];
    const bounds = clampWindowBounds(saved, displays);
    const win = new BrowserWindow({
        ...bounds,
        minWidth: 360, minHeight: 560,
        title: 'Soigneur Studio',
        icon: path.join(__dirname, 'icon.png'),
        backgroundColor: bg,
        autoHideMenuBar: true,
        webPreferences: {contextIsolation: true, sandbox: true, preload: path.join(__dirname, 'preload.cjs')},
    });
    ipcMain.removeHandler('theme:set');
    ipcMain.handle('theme:set', (e, payload) => {
        if(!fromApp(e)) return false;
        applyDesktopTheme(win, payload);
        return true;
    });
    if(saved.maximized) win.maximize();
    const keep = () => {
        try { fs.writeFileSync(STATE(), JSON.stringify({...win.getNormalBounds(), maximized: win.isMaximized()})); } catch(_) {}
    };
    win.on('close', keep);
    bluetoothChooser(win);
    win.webContents.on('context-menu', (_e, params) => {
        const items = [];
        if(params.isEditable) {
            items.push(
                {role: 'undo', enabled: params.editFlags?.canUndo},
                {role: 'redo', enabled: params.editFlags?.canRedo},
                {type: 'separator'},
                {role: 'cut', enabled: params.editFlags?.canCut},
                {role: 'copy', enabled: params.editFlags?.canCopy},
                {role: 'paste', enabled: params.editFlags?.canPaste},
                {type: 'separator'},
                {role: 'selectAll', enabled: params.editFlags?.canSelectAll},
            );
        } else if(params.selectionText && params.selectionText.trim()) {
            items.push({role: 'copy'}, {role: 'selectAll'});
        }
        if(items.length && Menu) Menu.buildFromTemplate(items).popup({window: win});
    });
    // links out of the app open in the browser or OS authenticator handler
    const externalOk = url => /^(?:https?|otpauth):/i.test(url);
    win.webContents.setWindowOpenHandler(({url}) => {
        if(externalOk(url)) shell.openExternal(url);
        return {action: 'deny'};
    });
    win.webContents.on('will-navigate', (e, url) => {
        if(!url.startsWith(`${SCHEME}://${HOST}/`)) { e.preventDefault(); if(externalOk(url)) shell.openExternal(url); }
    });
    win.loadURL(`${SCHEME}://${HOST}/`);
    return win;
}

if(!IN_ELECTRON) {
    module.exports = { validChain, endsAt, fetchRoot, normalizeOrigin, clampWindowBounds };
} else if(!app.requestSingleInstanceLock()) {
    app.quit();
} else {
    app.on('second-instance', () => {
        const [win] = BrowserWindow.getAllWindows();
        if(win) { if(win.isMinimized()) win.restore(); win.focus(); }
    });
    app.whenReady().then(() => {
        origin = serverOrigin();
        trustServer();
        serverSetting();
        serve();
        const win = createWindow();
        // SOIGNEUR_SMOKE=1: load, ask the account server through /api, print, quit (a build check)
        if(process.env.SOIGNEUR_SMOKE) {
            win.hide();
            win.webContents.once('did-finish-load', async () => {
                const out = await win.webContents.executeJavaScript(`(async () => {
                    const api = await fetch('/api/setup').then(r => r.status + ' ' + r.headers.get('content-type')).catch(e => 'error ' + e.message);
                    // a POST with a body: a wrong login is refused, not lost on the way
                    const post = await fetch('/api/auth/login', {method: 'POST', headers: {'content-type': 'application/json'}, body: JSON.stringify({email: 'smoke@invalid', password: 'x'})})
                        .then(async r => r.status + ' ' + (await r.text()).slice(0, 60)).catch(e => 'error ' + e.message);
                    return {api, post, title: document.title, app: !!document.querySelector('body > *'), bluetooth: 'bluetooth' in navigator, server: await window.soigneurDesktop?.server(),
                        // saving the address as a rider types it (no scheme) gives it back whole
                        saved: await window.soigneurDesktop?.setServer(${JSON.stringify(origin.replace(/^https:\/\//, ''))}).catch(e => 'error ' + e.message)};
                })()`);
                console.log(`smoke: server=${origin} ${JSON.stringify(out)}`);
                // SOIGNEUR_SMOKE=trust: a server not trusted yet is offered, trusted as a rider would, asked again
                if(process.env.SOIGNEUR_SMOKE === 'trust') {
                    const trust = await win.webContents.executeJavaScript(`(async () => {
                        const first = await fetch('/api/setup').then(async r => ({status: r.status, body: await r.json().catch(() => null)}));
                        const fp = first.body?.reason === 'untrusted-certificate' ? first.body.fingerprint : null;
                        const trusted = fp ? await window.soigneurDesktop.trustRoot(fp) : null;
                        const wrong = await window.soigneurDesktop.trustRoot('00:11');
                        const after = await fetch('/api/setup').then(r => r.status + ' ' + r.headers.get('content-type')).catch(e => 'error ' + e.message);
                        return {first: first.status + ' ' + (first.body?.reason ?? ''), fingerprint: fp, trusted, wrong, after};
                    })()`);
                    console.log(`smoke: trust ${JSON.stringify(trust)}`);
                }
                if(process.env.SOIGNEUR_SMOKE === 'bluetooth') {
                    const bt = await win.webContents.executeJavaScript(
                        `navigator.bluetooth.requestDevice({acceptAllDevices: true}).then(d => 'chose ' + d.name, e => e.name)`, true);
                    console.log(`smoke: requestDevice -> ${bt}`);
                }
                app.exit(0);
            });
        }
    });
    app.on('window-all-closed', () => app.quit());
}
