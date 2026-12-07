//
// Asks the running DAFT.fit desktop app for one tool, over its local socket
// (electron/ai-bridge.cjs). One connection per request; the app checks the key
// every time, so a removed key stops at once.
//

import net from 'node:net';
import endpoint from '../../electron/ai-endpoint.cjs';

const CLOSED = 'DAFT.fit is not open on this computer, or it has no AI access key. Open the desktop app (Account, AI access) and try again.';
const MAX_ANSWER = 8 * 1024 * 1024;

/** a message for the AI app */
class DaftError extends Error {
    constructor(message, code = 'failed') { super(message); this.code = code; }
}

function createClient({token, dataDir = endpoint.appDataDir(), timeoutMs = 75 * 1000}) {
    return function call(tool, args = {}) {
        const address = endpoint.readEndpoint(dataDir);
        if(!address) return Promise.reject(new DaftError(CLOSED, 'closed'));
        return new Promise((resolve, reject) => {
            const socket = net.connect(address);
            const parts = [];
            let size = 0;
            const fail = e => { clearTimeout(timer); socket.destroy(); reject(e); };
            const timer = setTimeout(() => fail(new DaftError('DAFT.fit did not answer in time.', 'timeout')), timeoutMs);
            socket.on('connect', () => socket.write(JSON.stringify({v: 1, token, tool, args}) + '\n'));
            socket.on('data', c => {
                size += c.length;
                if(size > MAX_ANSWER) { fail(new DaftError('The answer is too large. Ask for a shorter period.', 'too-large')); return; }
                parts.push(c);
            });
            socket.on('error', () => fail(new DaftError(CLOSED, 'closed')));
            socket.on('end', () => {
                clearTimeout(timer);
                socket.end();
                let got = null;
                try { got = JSON.parse(Buffer.concat(parts).toString('utf8')); } catch(_) {}
                if(got?.ok === true) resolve(got.result);
                else if(got) reject(new DaftError(String(got.message ?? 'Something went wrong in DAFT.fit.'), got.code));
                else reject(new DaftError(CLOSED, 'closed'));
            });
        });
    };
}

export { createClient, DaftError };
