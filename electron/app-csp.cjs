// Security headers for the Electron desktop app (app://daft/).
// Keep connect-src / worker-src / img-src aligned with Caddyfile and vite.config.mjs.

const APP_CSP = [
    "default-src 'self'",
    "script-src 'self'",
    "worker-src 'self' blob:",
    "style-src 'self' 'unsafe-inline'",
    "font-src 'self'",
    "img-src 'self' data: blob: https:",
    "connect-src 'self' https: wss:",
    "object-src 'none'",
    "base-uri 'self'",
    "frame-ancestors 'none'",
].join('; ');

/** @param {Response} res @returns {Response} */
function withSecurityHeaders(res) {
    const headers = new Headers(res.headers);
    headers.set('Content-Security-Policy', APP_CSP);
    headers.set('X-Content-Type-Options', 'nosniff');
    return new Response(res.body, {
        status: res.status,
        statusText: res.statusText,
        headers,
    });
}

module.exports = { APP_CSP, withSecurityHeaders };
