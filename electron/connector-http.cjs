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

function createConnectorHttp({ net, isTrusted, timeoutMs = 30_000, maxBytes = MAX_BYTES, maxRedirects = 5 }) {
    async function request(event, req) {
        const startUrl = allowed(req?.url);
        const method = String(req?.method ?? 'GET').toUpperCase();
        if(!isTrusted(event) || !startUrl || !METHODS.has(method)) throw new Error('Not allowed.');
        const given = new Headers(req.headers ?? {});
        const headers = Object.fromEntries(SEND.filter(k => given.has(k)).map(k => [k, given.get(k)]));
        let currentUrl = startUrl;
        let currentMethod = method;
        let currentBody = currentMethod === 'GET' || typeof req.body !== 'string' ? undefined : req.body;
        let res = null;

        for(let hops = 0; ; hops += 1) {
            res = await net.fetch(currentUrl, {
                method: currentMethod,
                headers,
                body: currentBody,
                credentials: 'omit',
                cache: 'no-store',
                redirect: 'manual',
                signal: AbortSignal.timeout(timeoutMs),
            });
            const loc = res.status >= 300 && res.status < 400 ? res.headers.get('location') : null;
            if(!loc) break;
            await res.body?.cancel?.().catch(() => {});
            if(hops >= maxRedirects) throw new Error('Too many redirects.');
            let nextHref = null;
            try { nextHref = new URL(loc, currentUrl).href; } catch(_) {}
            const safeNext = nextHref ? allowed(nextHref) : null;
            if(!safeNext || new URL(safeNext).origin !== new URL(currentUrl).origin) {
                throw new Error('Redirect blocked.');
            }
            currentUrl = safeNext;
            if(res.status === 303 || ((res.status === 301 || res.status === 302) && currentMethod === 'POST')) {
                currentMethod = 'GET';
                currentBody = undefined;
                delete headers['content-type'];
            }
        }

        if(Number(res.headers.get('content-length')) > maxBytes) {
            await res.body?.cancel?.().catch(() => {});
            throw new Error('The answer is too large.');
        }

        let body;
        if(res.body && typeof res.body.getReader === 'function') {
            const reader = res.body.getReader();
            const chunks = [];
            let total = 0;
            try {
                while(true) {
                    const { done, value } = await reader.read();
                    if(done) break;
                    const chunk = value instanceof Uint8Array ? value : new Uint8Array(value);
                    total += chunk.byteLength;
                    if(total > maxBytes) {
                        await reader.cancel().catch(() => {});
                        throw new Error('The answer is too large.');
                    }
                    chunks.push(chunk);
                }
            } finally {
                reader.releaseLock?.();
            }
            body = new Uint8Array(total);
            let offset = 0;
            for(const chunk of chunks) {
                body.set(chunk, offset);
                offset += chunk.byteLength;
            }
        } else {
            body = new Uint8Array(await res.arrayBuffer());
            if(body.length > maxBytes) throw new Error('The answer is too large.');
        }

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
