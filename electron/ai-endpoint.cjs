//
// Where the desktop app listens for the MCP server: a Unix socket, or on
// Windows a named pipe. The app writes the address to <its data folder>/ai/
// endpoint.json; the MCP server reads it there. No TCP port, so no web page
// and no other computer can reach it.
//

const crypto = require('node:crypto');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');

const APP = 'DAFT.fit';
const MAX_SOCKET_PATH = 100;         // the OS limit is 104 to 108 bytes

/** the desktop app's data folder, as Electron chooses it */
function appDataDir({platform = process.platform, env = process.env, home = os.homedir()} = {}) {
    if(platform === 'win32') return path.join(env.APPDATA || path.join(home, 'AppData', 'Roaming'), APP);
    if(platform === 'darwin') return path.join(home, 'Library', 'Application Support', APP);
    return path.join(env.XDG_CONFIG_HOME || path.join(home, '.config'), APP);
}

const endpointFile = dataDir => path.join(dataDir, 'ai', 'endpoint.json');

/** a folder only this user can open */
function privateDir(dir) {
    fs.mkdirSync(dir, {recursive: true, mode: 0o700});
    if(process.platform !== 'win32') fs.chmodSync(dir, 0o700);
    return dir;
}

function newAddress(dataDir) {
    const dir = privateDir(path.dirname(endpointFile(dataDir)));
    if(process.platform === 'win32') return `\\\\.\\pipe\\daft-fit-${crypto.randomBytes(16).toString('hex')}`;
    const socket = path.join(dir, 'bridge.sock');
    if(Buffer.byteLength(socket) <= MAX_SOCKET_PATH) return socket;
    return path.join(fs.mkdtempSync(path.join(os.tmpdir(), 'daft-ai-')), 'bridge.sock');
}

function writeEndpoint(dataDir, address) {
    const file = endpointFile(dataDir), tmp = `${file}.tmp`;
    fs.rmSync(tmp, {force: true});
    fs.writeFileSync(tmp, JSON.stringify({v: 1, address}) + '\n', {mode: 0o600});
    fs.renameSync(tmp, file);
}

function readEndpoint(dataDir) {
    try {
        const {v, address} = JSON.parse(fs.readFileSync(endpointFile(dataDir), 'utf8'));
        return v === 1 && typeof address === 'string' && path.isAbsolute(address) ? address : null;
    } catch(_) { return null; }
}

const clearEndpoint = dataDir => fs.rmSync(endpointFile(dataDir), {force: true});

module.exports = { appDataDir, newAddress, writeEndpoint, readEndpoint, clearEndpoint };
