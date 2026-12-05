// SPIKE (Phase 3, Batch 0): Electron pins the phone's certificate for the
// pairing connection only, then runs pairing v2 over that pinned WSS.
//   npx electron spikes/phase3/electron-pin.mjs
// The "phone" is simulated by a Node wss server on this machine's LAN IP.
// Certificates (git-ignored), made once with:
//   for n in good evil; do openssl req -x509 -newkey ec -pkeyopt ec_paramgen_curve:P-256 -nodes -days 2 \
//     -subj "/CN=daftfit-phone-$n" -keyout spikes/phase3/certs/$n.key -out spikes/phase3/certs/$n.crt; done
import { app, session, BrowserWindow } from 'electron';
import { X509Certificate, createHash } from 'node:crypto';
import { readFileSync } from 'node:fs';
import https from 'node:https';
import os from 'node:os';
import { WebSocketServer } from 'ws';
import { schnorr } from '@noble/curves/secp256k1.js';
import { createPhonePairing, createDesktopPairing, authorize } from './pairing-v2.mjs';

const dir = new URL('./certs/', import.meta.url);
const pem = n => readFileSync(new URL(`${n}.crt`, dir), 'utf8');
const derSha256 = p => createHash('sha256').update(new X509Certificate(p).raw).digest();
const lanIp = Object.values(os.networkInterfaces()).flat()
    .find(a => a.family === 'IPv4' && /^(10\.|192\.168\.|172\.(1[6-9]|2\d|3[01])\.)/.test(a.address)).address;

// ---------- the simulated phone ----------
const riderSk = schnorr.utils.randomSecretKey();
const riderSkHex = Buffer.from(riderSk).toString('hex');
const grants = new Map();
let phone;

function phoneServer(name, port) {
    const srv = https.createServer({cert: pem(name), key: readFileSync(new URL(`${name}.key`, dir))});
    const wss = new WebSocketServer({server: srv});
    wss.on('connection', ws => {
        let ch = null, device = null;
        ws.on('message', raw => {
            const msg = JSON.parse(raw);
            try {
                if(msg.type === 'hello') {
                    const shown = phone.hello(msg);
                    console.log(`  phone: "Allow ${shown.name}?"  code ${shown.code}  -> rider taps Allow`);
                    const r = phone.approve(grants);
                    ch = r.channel; device = msg.device;
                    ws.send(JSON.stringify(r.frame));
                } else if(msg.type === 'req') {
                    const verdict = authorize(grants, device, 'REQ');
                    ws.send(JSON.stringify(verdict.ok ? ch.seal({type: 'rides', rides: [{id: 'r1', name: 'Zwift-free Tuesday', tss: 62}]}) : {error: verdict.reason}));
                } else if(msg.type === 'event') {
                    ws.send(JSON.stringify({error: authorize(grants, device, 'EVENT').reason}));
                }
            } catch(e) { ws.send(JSON.stringify({error: e.message})); }
        });
    });
    return new Promise(r => srv.listen(port, '0.0.0.0', () => r(srv)));
}

// ---------- the desktop ----------
// One dedicated session; only it has a verify proc. A pin is an exact
// (address, port-less hostname, certificate sha256) — nothing global.
function pairingSession(pin) {
    // one in-memory partition per pin: Chromium caches verification results per
    // session, so a changed pin must never reuse an earlier session
    const ses = session.fromPartition('daftfit-pairing-' + Buffer.from(pin.fingerprint).toString('hex').slice(0, 16));
    ses.setCertificateVerifyProc((req, cb) => {
        if(!pin.hosts.includes(req.hostname)) return cb(-3);           // not ours: normal Chromium rules
        const fp = derSha256(req.certificate.data);
        cb(Buffer.compare(fp, Buffer.from(pin.fingerprint)) === 0 ? 0 : -2);
    });
    return ses;
}

// open a wss from a hidden, sandboxed page in the given session; send the
// given messages in order, collect one reply for each
async function exchange(ses, url, messages) {
    const win = new BrowserWindow({show: false, webPreferences: {session: ses, sandbox: true, contextIsolation: true}});
    await win.loadURL('data:text/html,pair').catch(() => {});
    try {
        return await win.webContents.executeJavaScript(`new Promise(resolve => {
            const out = [], todo = ${JSON.stringify(messages)};
            const ws = new WebSocket(${JSON.stringify(url)});
            ws.onopen = () => ws.send(JSON.stringify(todo.shift()));
            ws.onmessage = e => { out.push(JSON.parse(e.data)); todo.length ? ws.send(JSON.stringify(todo.shift())) : (ws.close(), resolve({ok: true, out})); };
            ws.onerror = () => resolve({ok: false, out});
            setTimeout(() => resolve({ok: false, out, timeout: true}), 5000);
        })`);
    } finally { win.destroy(); }
}

app.on('window-all-closed', () => {});   // keep running between hidden windows
const results = [];
const check = (name, cond, detail = '') => { results.push(cond); console.log(`${cond ? 'PASS' : 'FAIL'}  ${name}${detail ? '  — ' + detail : ''}`); };

app.whenReady().then(async () => {
    const good = await phoneServer('good', 48731);
    const evil = await phoneServer('evil', 48732);
    const fresh = () => createPhonePairing({certFingerprint: derSha256(pem('good')), hosts: [lanIp], port: 48731,
                                             riderPubkey: Buffer.from(schnorr.getPublicKey(riderSk)).toString('hex')});
    console.log(`phone at wss://${lanIp}:48731 (evil twin on :48732)`);

    // 1. full run: pinned TLS, enrollment, read-only data
    phone = fresh();
    const deviceSk = schnorr.utils.randomSecretKey();
    const d = createDesktopPairing({link: phone.link, deviceSk, name: 'Electron on this PC'});
    console.log(`  desktop shows code ${d.code}`);
    const ses = pairingSession(d.pin);
    const r = await exchange(ses, `wss://${lanIp}:48731/`, [d.hello, {type: 'req'}, {type: 'event'}]);
    const ch = d.channel();
    const approved = r.ok && ch.open(r.out[0]);
    const data = r.ok && ch.open(r.out[1]);
    check('pinned WSS to the right certificate at the right address', r.ok);
    check('device enrolled with read-only grant', approved?.grant?.scope === 'read');
    check('desktop reads the rider\'s rides over the session', data?.rides?.[0]?.id === 'r1', JSON.stringify(data?.rides));
    check('desktop may not publish as the rider', /read-only/.test(r.out[2]?.error ?? ''), r.out[2]?.error);
    check('root secret never on the wire', !JSON.stringify(r.out).includes(riderSkHex) && !JSON.stringify(d.hello).includes(riderSkHex));

    // 2. wrong certificate (the evil twin) at the pinned address
    const r2 = await exchange(ses, `wss://${lanIp}:48732/`, [{type: 'req'}]);
    check('wrong certificate is refused', !r2.ok);

    // 3. the right certificate at an address that wasn't in the QR
    const r3 = await exchange(ses, `wss://127.0.0.1:48731/`, [{type: 'req'}]);
    check('right certificate at an unexpected address is refused', !r3.ok);

    // 4. the default session knows nothing of the pin
    const r4 = await exchange(session.defaultSession, `wss://${lanIp}:48731/`, [{type: 'req'}]);
    check('default session (ordinary browsing) does not trust the phone', !r4.ok);

    // 5. a changed certificate (phone re-keyed) under an old pin
    phone = fresh();
    const stale = {...createDesktopPairing({link: phone.link, deviceSk, name: 'x'}).pin, fingerprint: derSha256(pem('evil'))};
    const r5 = await exchange(pairingSession(stale), `wss://${lanIp}:48731/`, [{type: 'req'}]);
    check('changed certificate under an old pin is refused', !r5.ok);

    good.close(); evil.close();
    console.log(results.every(Boolean) ? '\nALL PASS' : '\nSOME FAILED');
    app.exit(results.every(Boolean) ? 0 : 1);
});
