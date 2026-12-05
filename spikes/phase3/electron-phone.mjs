// SPIKE (Phase 3, Batch 0): the desktop half of the on-device check.
// Start KeystoreWssSpikeTest with holdSeconds, read the PIN line from
// `adb logcat -s DaftSpike`, then:
//   npx electron spikes/phase3/electron-phone.mjs wss://192.168.1.42:48731/ <fp base64url>
import { app, session, BrowserWindow } from 'electron';
import { X509Certificate, createHash } from 'node:crypto';

const [url, fpB64] = process.argv.slice(-2);
const host = new URL(url).hostname;
const pin = Buffer.from(fpB64, 'base64url');

app.on('window-all-closed', () => {});
app.whenReady().then(async () => {
    const ses = session.fromPartition('daftfit-pairing-' + pin.toString('hex').slice(0, 16));
    ses.setCertificateVerifyProc((req, cb) => {
        if(req.hostname !== host) return cb(-3);
        const fp = createHash('sha256').update(new X509Certificate(req.certificate.data).raw).digest();
        console.log(`phone presented ${req.certificate.subjectName}, sha256 ${fp.toString('base64url')}`);
        cb(fp.equals(pin) ? 0 : -2);
    });
    const win = new BrowserWindow({show: false, webPreferences: {session: ses, sandbox: true}});
    await win.loadURL('data:text/html,pair').catch(() => {});
    const reply = await win.webContents.executeJavaScript(`new Promise(r => {
        const ws = new WebSocket(${JSON.stringify(url)});
        ws.onopen = () => ws.send('from-electron');
        ws.onmessage = e => { r(e.data); ws.close(); };
        ws.onerror = () => r(null);
        setTimeout(() => r(null), 8000);
    })`);
    console.log(reply === 'echo:from-electron' ? 'PASS  pinned WSS to the phone\'s Keystore key' : `FAIL  reply: ${reply}`);
    app.exit(reply === 'echo:from-electron' ? 0 : 1);
});
