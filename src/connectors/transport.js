// @ts-check
//
// How the connectors reach Garmin and intervals.icu. A page may not call them
// itself (CORS), so each app goes through its native side, with bodies as
// bytes all the way:
//
//   desktop  electron/connector-http.cjs (the main process fetches)
//   android  CapacitorHttp patches window.fetch; a GET is streamed through
//            the WebView's local server, so a .fit or .zip arrives untouched
//   web      plain fetch
//

/**
 * @param {string | URL | Request} url
 * @param {RequestInit} [init]
 * @returns {Promise<Response>}
 */
async function connectorFetch(url, init = {}) {
    const bridge = /** @type {any} */ (globalThis).daftDesktop?.connectorFetch;
    if (typeof bridge !== 'function') return globalThis.fetch(url, init);
    const res = await bridge({
        url: String(url),
        method: init.method ?? 'GET',
        headers: Object.fromEntries(new Headers(init.headers)),
        body: typeof init.body === 'string' ? init.body : null,
    });
    const empty = res.status === 204 || res.status === 205 || res.status === 304;
    return new Response(empty ? null : res.body, { status: res.status, headers: res.headers });
}

export { connectorFetch };
