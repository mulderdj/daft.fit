//
// DAFT.fit as a desktop app (Electron). The window shows the same
// build as the web app (dist/), served as app://daft/; everything the
// rider keeps stays on this computer.
//
// Linux (AppImage) and Windows (portable .exe, zip): npm run desktop:dist /
// desktop:win. Web Bluetooth works as in Chrome; Electron has no device chooser of its
// own, so this one waits a few seconds for devices and asks.
//

let electronApi = {};
try { electronApi = require('electron'); } catch(_) {}
const { app, BrowserWindow, protocol, net, session, dialog, shell, ipcMain, screen, nativeTheme, Menu, safeStorage, powerMonitor } = electronApi;
const path = require('node:path');
const fs = require('node:fs');
const { pathToFileURL } = require('node:url');
const { createPairingTransport, pairingLinkFromArgv } = require('./pairing-transport.cjs');
const { createConnectorHttp } = require('./connector-http.cjs');
const { createAiAccess } = require('./ai-bridge.cjs');
const { createBackupFolder } = require('./backup-folder.cjs');
const { withSecurityHeaders } = require('./app-csp.cjs');

const SCHEME = 'app';
const HOST = 'daft';
const ROOT = path.join(__dirname, '..', 'dist');
const IN_ELECTRON = !!(app && typeof app.commandLine?.appendSwitch === 'function');

if(IN_ELECTRON) {
    // Web Bluetooth is behind this switch on Linux
    if(process.platform === 'linux') {
        app.commandLine.appendSwitch('enable-experimental-web-platform-features');
    }
    app.setName('DAFT.fit');

    protocol.registerSchemesAsPrivileged([
        {scheme: SCHEME, privileges: {standard: true, secure: true, supportFetchAPI: true, corsEnabled: true, stream: true}},
    ]);
}

function readJson(file) {
    try { return JSON.parse(fs.readFileSync(file, 'utf8')); } catch(_) { return null; }
}

// only the app's own page may use the bridge
const fromApp = e => String(e.senderFrame?.url ?? '').startsWith(`${SCHEME}://${HOST}/`);

function keyVault() {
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

}

// --- phone pairing: the pinned connection and daftfit://pair links ---------------

let pendingLink = null;

/** a daftfit://pair link from the OS: handed to the page, never connected to by itself */
function deliverPairingLink(uri) {
    if(!uri) return;
    const [win] = BrowserWindow.getAllWindows();
    if(win && !win.webContents.isLoading()) {
        win.webContents.send('pairing:link', uri);
        if(win.isMinimized()) win.restore();
        win.focus();
    } else {
        pendingLink = uri;
    }
}

function phonePairing() {
    createPairingTransport({electron: electronApi, isTrusted: fromApp}).register(ipcMain);
    ipcMain.handle('pairing:takeLink', e => {
        if(!fromApp(e)) return null;
        const uri = pendingLink;
        pendingLink = null;
        return uri;
    });
    if(app.isPackaged && !process.env.DAFT_SMOKE) app.setAsDefaultProtocolClient('daftfit');
}

function serve() {
    protocol.handle(SCHEME, async req => {
        const url = new URL(req.url);
        // the app's own files; anything else is the app (it routes by hash)
        let pathname = '/index.html';
        try { pathname = decodeURIComponent(url.pathname); } catch(_) {}
        const file = path.normalize(path.join(ROOT, pathname));
        const inside = file.startsWith(ROOT + path.sep);
        const target = inside && fs.existsSync(file) && fs.statSync(file).isFile() ? file : path.join(ROOT, 'index.html');
        return withSecurityHeaders(await net.fetch(pathToFileURL(target).toString()));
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
        const next = {mode: mode ?? prev.mode ?? 'dark', bg: bg ?? prev.bg ?? '#101112'};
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
        if(process.env.DAFT_SMOKE) {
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
    const bg = typeof savedTheme.bg === 'string' && /^#[0-9a-fA-F]{6}$/.test(savedTheme.bg) ? savedTheme.bg : '#101112';
    const displays = screen?.getAllDisplays?.() ?? [];
    const bounds = clampWindowBounds(saved, displays);
    const win = new BrowserWindow({
        ...bounds,
        minWidth: 360, minHeight: 560,
        title: 'DAFT.fit',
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
    module.exports = { clampWindowBounds };
} else if(!app.requestSingleInstanceLock()) {
    app.quit();
} else {
    pendingLink = pairingLinkFromArgv(process.argv);
    app.on('second-instance', (_e, argv) => {
        const [win] = BrowserWindow.getAllWindows();
        if(win) { if(win.isMinimized()) win.restore(); win.focus(); }
        deliverPairingLink(pairingLinkFromArgv(argv));
    });
    app.on('open-url', (e, url) => {   // macOS
        e.preventDefault();
        deliverPairingLink(pairingLinkFromArgv([url]));
    });
    app.whenReady().then(() => {
        keyVault();
        phonePairing();
        createConnectorHttp({net, isTrusted: fromApp}).register(ipcMain);
        const backupFolder = createBackupFolder({app, dialog, isTrusted: fromApp});
        backupFolder.register(ipcMain);
        const dataDir = app.getPath('userData');
        const aiAccess = createAiAccess({dataDir, grantsFile: path.join(dataDir, 'ai-access.json'), mcpFile: path.join(__dirname, 'daft-mcp.mjs'), isTrusted: fromApp});
        aiAccess.register(ipcMain);
        if(!process.env.DAFT_SMOKE) aiAccess.start();
        const sendPowerState = state => {
            for(const w of BrowserWindow.getAllWindows()) {
                if(!w.isDestroyed()) w.webContents.send('desktop:power-state', state);
            }
        };
        powerMonitor?.on('suspend', () => sendPowerState('suspend'));
        powerMonitor?.on('resume', () => sendPowerState('resume'));
        app.on('will-quit', () => {
            backupFolder.cleanupAll?.();
            aiAccess.stop();
        });
        serve();
        const win = createWindow();
        // DAFT_SMOKE=1: load, print what the page has, quit (a build check)
        if(process.env.DAFT_SMOKE) {
            win.hide();
            win.webContents.once('did-finish-load', async () => {
                const out = await win.webContents.executeJavaScript(`(async () => ({
                    title: document.title, app: !!document.querySelector('body > *'), bluetooth: 'bluetooth' in navigator,
                    keyVault: await window.daftDesktop?.keyVault.available().catch(e => 'error ' + e.message),
                }))()`);
                console.log(`smoke: ${JSON.stringify(out)}`);
                if(process.env.DAFT_SMOKE === 'bluetooth') {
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
