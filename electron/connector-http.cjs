//
// HTTP for the Garmin and intervals.icu connectors (src/connectors/transport.js):
// the page may not call them itself (CORS), so the main process does. Only
// those two hosts, only for the app's own page; bodies come back as bytes.
//

const HOSTS = new Set(['https://personal.connectapi.garmin.com', 'https://intervals.icu']);
const METHODS = new Set(['GET', 'POST', 'PUT', 'DELETE']);
const SEND = ['accept', 'authorization', 'content-type'];
const RETURN = ['content-type', 'retry-after'];
const MAX_BYTES = 64 * 1024 * 1024;

function allowed(raw) {
    try {
        const url = new URL(String(raw));
        return HOSTS.has(url.origin) && !url.username && !url.password ? url.href : null;
    } catch(_) { return null; }
}

function createConnectorHttp({net, isTrusted}) {
    async function request(event, req) {
        const url = allowed(req?.url);
        const method = String(req?.method ?? 'GET').toUpperCase();
        if(!isTrusted(event) || !url || !METHODS.has(method)) throw new Error('Not allowed.');
        const given = new Headers(req.headers ?? {});
        const res = await net.fetch(url, {
            method,
            headers: Object.fromEntries(SEND.filter(k => given.has(k)).map(k => [k, given.get(k)])),
            body: method === 'GET' || typeof req.body !== 'string' ? undefined : req.body,
            credentials: 'omit',
            cache: 'no-store',
        });
        if(Number(res.headers.get('content-length')) > MAX_BYTES) throw new Error('The answer is too large.');
        const body = new Uint8Array(await res.arrayBuffer());
        if(body.length > MAX_BYTES) throw new Error('The answer is too large.');
        return {
            status: res.status,
            headers: Object.fromEntries(RETURN.filter(k => res.headers.has(k)).map(k => [k, res.headers.get(k)])),
            body,
        };
    }
    return {
        request,
        register(ipcMain) { ipcMain.handle('connectors:fetch', request); },
    };
}

module.exports = { createConnectorHttp };
