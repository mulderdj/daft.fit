//
// Phone pairing, desktop side: the WebSocket to the rider's phone, pinned to
// the certificate named in the pairing link (src/daft-protocol/pairing-v2.ts).
//
// Every connection gets a brand-new in-memory session whose only job is that
// one socket: it accepts exactly the phone's certificate (SHA-256 of the DER)
// at exactly the address being dialled, and lets no other request out.
// Chromium remembers a certificate it accepted for the life of a session, so a
// session is never reused: when the connection ends (or the pin changes) its
// session is disposed: it refuses every certificate and request from then on.
// Ordinary browsing (the app's own session) never trusts the phone.
//
// The page never names a URL: main builds wss://<private IPv4>:<port>/ from a
// checked pin. The socket itself lives in a hidden, sandboxed window with its
// own preload (pairing-socket-preload.cjs); main relays text frames between
// that window and the app page that opened it. Frames are already sealed by
// the pairing channel, so main never sees the rider's data in the clear.
//
// Failures reach the page as codes: bad-link, pin-mismatch, unreachable,
// closed, not-allowed.
//

const crypto = require('node:crypto');
const path = require('node:path');

const MAX_FRAME = 5 * 1024 * 1024;   // above the channel's own 4 MiB limit
const MAX_LINK = 1024;
const CONNECT_TIMEOUT_MS = 8000;

class PinError extends Error {
    constructor(code, message) { super(message); this.code = code; }
}

/** Wi-Fi or hotspot, or Tailscale (100.64/10): the same rule as pairing-v2.ts */
function isPrivateIPv4(ip) {
    const m = /^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$/.exec(String(ip));
    if(!m) return false;
    const o = m.slice(1).map(Number);
    if(o.some((n, i) => n > 255 || String(n) !== m[i + 1])) return false;
    return o[0] === 10 || (o[0] === 172 && o[1] >= 16 && o[1] <= 31) || (o[0] === 192 && o[1] === 168)
        || (o[0] === 100 && o[1] >= 64 && o[1] <= 127);
}

/** A pin from the page: {hosts: [private IPv4, ≤2], port, fingerprint: base64url SHA-256}. */
function checkPin(pin) {
    const hosts = Array.isArray(pin?.hosts) ? pin.hosts : [];
    if(hosts.length < 1 || hosts.length > 2 || new Set(hosts).size !== hosts.length || !hosts.every(isPrivateIPv4)) {
        throw new PinError('bad-link', 'The phone\'s address must be one or two private IPv4 addresses');
    }
    const port = pin.port;
    if(!Number.isInteger(port) || port < 1024 || port > 65535) throw new PinError('bad-link', 'Bad port');
    const fp = typeof pin.fingerprint === 'string' && /^[A-Za-z0-9_-]{43}$/.test(pin.fingerprint)
        ? Buffer.from(pin.fingerprint, 'base64url') : null;
    if(!fp || fp.length !== 32 || fp.toString('base64url') !== pin.fingerprint) throw new PinError('bad-link', 'Bad certificate fingerprint');
    return {hosts: [...hosts], port, fingerprint: fp};
}

/** SHA-256 of a certificate's DER, from the PEM Electron hands the verify proc. */
function certificateSha256(pem) {
    return crypto.createHash('sha256').update(new crypto.X509Certificate(pem).raw).digest();
}

/** The pairing link among command-line arguments (Windows/Linux deep links), or null. */
function pairingLinkFromArgv(argv) {
    for(const a of Array.isArray(argv) ? argv : []) {
        if(typeof a === 'string' && a.startsWith('daftfit://pair?') && a.length <= MAX_LINK && !/\s/.test(a)) return a;
    }
    return null;
}

/**
 * @param {{electron: any, isTrusted: (e: any) => boolean, preload?: string, connectTimeoutMs?: number}} o
 */
function createPairingTransport({electron, isTrusted, preload = path.join(__dirname, 'pairing-socket-preload.cjs'), connectTimeoutMs = CONNECT_TIMEOUT_MS}) {
    const {BrowserWindow, session} = electron;
    const bySocket = new Map();   // socket window's webContents id -> conn
    const byId = new Map();       // connection id -> conn
    let counter = 0;
    let live = 0;                 // sessions not yet disposed

    function disposeSession(ses) {
        try {
            ses.setCertificateVerifyProc((_req, cb) => cb(-2));
            ses.webRequest.onBeforeRequest((_d, cb) => cb({cancel: true}));
            ses.closeAllConnections?.().catch?.(() => {});
            ses.clearCache?.().catch?.(() => {});
        } catch(_) { /* already gone */ }
        live--;
    }

    /** A session that trusts one certificate at one address and lets nothing else out. */
    function pinnedSession(host, port, fingerprint, state = {}) {
        const ses = session.fromPartition(`daftfit-pin-${process.pid}-${++counter}-${crypto.randomBytes(8).toString('hex')}`, {cache: false});
        live++;
        const url = `wss://${host}:${port}/`;
        ses.setCertificateVerifyProc((req, cb) => {
            let ok = false;
            try { ok = req.hostname === host && certificateSha256(req.certificate.data).equals(fingerprint); } catch(_) { ok = false; }
            if(ok) state.verified = true; else state.rejected = 'pin-mismatch';
            cb(ok ? 0 : -2);
        });
        ses.webRequest.onBeforeRequest((d, cb) => cb({cancel: !(d.url === url || d.url.startsWith('data:'))}));
        ses.setPermissionRequestHandler((_wc, _perm, cb) => cb(false));
        ses.setPermissionCheckHandler(() => false);
        return ses;
    }

    function teardown(conn) {
        if(conn.gone) return;
        conn.gone = true;
        clearTimeout(conn.timer);
        bySocket.delete(conn.socketId);
        byId.delete(conn.id);
        try { if(!conn.win.isDestroyed()) conn.win.destroy(); } catch(_) {}
        disposeSession(conn.ses);
    }

    function emit(conn, event) {
        const owner = conn.owner;
        if(owner && !owner.isDestroyed()) owner.send('pairing:event', {id: conn.id, ...event});
    }

    /** One address: resolves {ok, conn} once the socket is open, or {ok: false, code}. */
    function dial(host, pin, owner) {
        return new Promise(resolve => {
            const state = {};
            const ses = pinnedSession(host, pin.port, pin.fingerprint, state);
            const win = new BrowserWindow({
                show: false,
                webPreferences: {session: ses, sandbox: true, contextIsolation: true, nodeIntegration: false, preload, spellcheck: false},
            });
            const conn = {
                id: `p${counter}-${crypto.randomBytes(6).toString('hex')}`,
                url: `wss://${host}:${pin.port}/`, host, win, ses, owner, socketId: win.webContents.id,
                opened: false, gone: false, timer: null, state,
            };
            bySocket.set(conn.socketId, conn);
            conn.settle = (ok, code) => {
                if(conn.settled) return;
                conn.settled = true;
                clearTimeout(conn.timer);
                if(ok) { byId.set(conn.id, conn); resolve({ok: true, conn}); }
                else { teardown(conn); resolve({ok: false, code}); }
            };
            conn.timer = setTimeout(() => conn.settle(false, state.rejected ?? 'unreachable'), connectTimeoutMs);
            win.on('closed', () => {
                if(!conn.settled) conn.settle(false, state.rejected ?? 'unreachable');
                else if(!conn.gone) { emit(conn, {type: 'closed', code: 'closed'}); teardown(conn); }
            });
            win.loadURL('data:text/html;charset=utf-8,<!doctype html><title>pairing</title>').catch(() => {});
        });
    }

    /** @returns {Promise<{ok: true, id: string} | {ok: false, code: string}>} */
    async function connect(pinIn, owner) {
        let pin;
        try { pin = checkPin(pinIn); } catch(e) { return {ok: false, code: e.code ?? 'bad-link'}; }
        let code = 'unreachable';
        for(const host of pin.hosts) {
            const r = await dial(host, pin, owner);
            if(r.ok) return {ok: true, id: r.conn.id};
            if(r.code === 'pin-mismatch') code = 'pin-mismatch';   // a wrong certificate outranks silence
        }
        return {ok: false, code};
    }

    function closeConn(conn, notify) {
        if(conn.gone) return;
        try { conn.win.webContents.send('pairsock:close'); } catch(_) {}
        if(notify) emit(conn, {type: 'closed', code: 'closed'});
        // give the close frame a moment, then make sure
        setTimeout(() => teardown(conn), 200);
        conn.closing = true;
    }

    function register(ipcMain) {
        // --- from the hidden socket windows ---
        const socketOf = e => bySocket.get(e.sender.id);
        ipcMain.handle('pairsock:url', e => socketOf(e)?.url ?? null);
        ipcMain.on('pairsock:open', e => {
            const c = socketOf(e);
            if(c) { c.opened = true; c.settle(true); }
        });
        ipcMain.on('pairsock:message', (e, text) => {
            const c = socketOf(e);
            if(!c || !c.opened || c.closing || typeof text !== 'string') return;
            if(text.length > MAX_FRAME) { emit(c, {type: 'closed', code: 'closed'}); closeConn(c, false); return; }
            emit(c, {type: 'message', data: text});
        });
        ipcMain.on('pairsock:closed', (e, info) => {
            const c = socketOf(e);
            if(!c) return;
            if(!c.settled) { c.settle(false, c.state.rejected ?? 'unreachable'); return; }
            if(!c.closing) emit(c, {type: 'closed', code: info?.opened ? 'closed' : (c.state.rejected ?? 'unreachable')});
            teardown(c);
        });

        // --- from the app page ---
        const owned = (e, id) => {
            const c = byId.get(String(id));
            return c && c.owner === e.sender && !c.gone ? c : null;
        };
        ipcMain.handle('pairing:connect', async (e, pin) => {
            if(!isTrusted(e)) return {ok: false, code: 'not-allowed'};
            const owner = e.sender;
            if(!owner.__daftfitPairingCleanup) {
                owner.__daftfitPairingCleanup = true;
                const closeAll = () => { for(const c of [...byId.values()]) if(c.owner === owner) closeConn(c, false); };
                owner.once('destroyed', closeAll);
                owner.on('did-navigate', closeAll);   // a reload: its connections go with it
            }
            return connect(pin, owner);
        });
        ipcMain.handle('pairing:send', (e, id, text) => {
            const c = isTrusted(e) ? owned(e, id) : null;
            if(!c || c.closing || typeof text !== 'string' || text.length > MAX_FRAME) return false;
            c.win.webContents.send('pairsock:send', text);
            return true;
        });
        ipcMain.handle('pairing:close', (e, id) => {
            const c = isTrusted(e) ? owned(e, id) : null;
            if(c) closeConn(c, false);
            return !!c;
        });
    }

    return {
        register,
        connect,
        /** for tests: sessions still able to accept anything */
        liveSessions: () => live,
        openConnections: () => byId.size,
        _internals: {pinnedSession, disposeSession},
    };
}

module.exports = {createPairingTransport, checkPin, isPrivateIPv4, pairingLinkFromArgv, certificateSha256, PinError};
