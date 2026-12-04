// @ts-check
//
// Client for the self-hosted account server (server/app.js), served on the
// same origin under /api. The Android app carries its own files, so there
// the server's address comes from the build (SOIGNEUR_API_ORIGIN, e.g.
// https://192.168.1.116:8443).
//

import { riders } from '../riders.js';
import { legacyServer } from './legacy-server.js';

class ApiError extends Error {
    constructor(status, message, reason = null) {
        super(message);
        this.status = status;
        this.reason = reason;      // the server's machine-readable reason, where it gives one
    }
}

// @ts-ignore: set by vite.config.mjs
const BUILT_ORIGIN = typeof __SOIGNEUR_API_ORIGIN__ === 'string' ? __SOIGNEUR_API_ORIGIN__ : '';
const ORIGIN_KEY = 'soigneur:server-origin';   // Settings -> Server, in the Android app

/**
 * "192.168.1.20:8443" -> "https://192.168.1.20:8443"; "" stays "".
 * @param {string} text
 */
function normalizeOrigin(text) {
    const t = String(text ?? '').trim().replace(/\/+$/, '');
    if(!t) return '';
    const url = new URL(/^[a-z]+:\/\//i.test(t) ? t : `https://${t}`);
    if(!/^https?:$/.test(url.protocol)) throw new Error('Use an http(s) address.');
    return url.origin;
}

// the address set in Settings, else the one the app was built with, else this page's own
function serverOrigin() {
    let saved = null;
    try { saved = localStorage.getItem(ORIGIN_KEY); } catch(_) {}
    return String(saved ?? BUILT_ORIGIN).replace(/\/+$/, '');
}

/** @param {string} text an address, or "" for the default */
function setServerOrigin(text) {
    const origin = normalizeOrigin(text);
    if(origin) localStorage.setItem(ORIGIN_KEY, origin);
    else localStorage.removeItem(ORIGIN_KEY);
    availability = null;
    return serverOrigin();
}

const PROBE_TIMEOUT_MS = 8000;   // a server that does not answer is "offline", not a hang
const REQUEST_TIMEOUT_MS = 15000;

let availability; // Promise<{available, needsSetup, signup}> or {available: false, offline: true}

// is an account server behind /api? (no server -> 404/502 from the static host)
function probe(force = false) {
    // local-first: no server unless this device turned it on
    if(!legacyServer.enabled()) return Promise.resolve({available: false, localOnly: true});
    if(availability && !force) return availability;
    availability = (async () => {
        if(navigator.onLine === false) return {available: false, offline: true};
        const ac = typeof AbortController === 'function' ? new AbortController() : null;
        const timer = setTimeout(() => ac?.abort(), PROBE_TIMEOUT_MS);
        try {
            const res = await fetch(`${serverOrigin()}/api/setup`, {
                headers: {Accept: 'application/json'},
                ...(ac ? {signal: ac.signal} : {}),
            });
            const isJson = String(res.headers.get('content-type')).includes('json');
            if(!res.ok && res.status === 502 && isJson) {
                // the desktop app's own answer: the server's certificate isn't trusted yet, or no answer
                const why = await res.json().catch(() => ({}));
                if(why?.reason === 'untrusted-certificate' && why.fingerprint) {
                    return {available: false, untrusted: {fingerprint: String(why.fingerprint), subject: String(why.subject ?? '')}};
                }
                if(why?.reason === 'unreachable') return {available: false, offline: true};
            }
            if(!res.ok || !isJson) return {available: false};
            const s = await res.json();
            return {available: true, needsSetup: !!s.needsSetup, signup: !!s.signup, setupCode: !!s.setupCode};
        } catch(e) {
            return {available: false, offline: true};   // no answer at all: not reachable now, not "no server"
        } finally {
            clearTimeout(timer);
        }
    })();
    // an unreachable or untrusted server is asked again next time
    availability.then(s => { if(s.offline || s.untrusted) availability = null; });
    return availability;
}

function tokenOf(rider = riders.current()) {
    return rider?.account?.token;
}

/**
 * @param {string} method
 * @param {string} path
 * @param {{body?: any, token?: string, raw?: boolean, athlete?: string, timeoutMs?: number}} [opts]
 *   athlete: act on this athlete's training under a share (sharing)
 */
async function request(method, path, {body, token = tokenOf(), raw = false, athlete, timeoutMs = REQUEST_TIMEOUT_MS} = {}) {
    if(!legacyServer.enabled()) {
        throw new ApiError(0, 'Your data is kept on this device; the account server is turned off.', 'local-only');
    }
    let res;
    const ac = typeof AbortController === 'function' ? new AbortController() : null;
    const timer = timeoutMs > 0 ? setTimeout(() => ac?.abort(), timeoutMs) : null;
    try {
        res = await fetch(`${serverOrigin()}/api${path}`, {
            method,
            headers: {
                Accept: 'application/json',
                ...(body !== undefined ? {'Content-Type': 'application/json'} : {}),
                ...(token ? {Authorization: `Bearer ${token}`} : {}),
                ...(athlete ? {'X-Soigneur-Athlete': athlete} : {}),
            },
            body: body !== undefined ? JSON.stringify(body) : undefined,
            ...(ac ? {signal: ac.signal} : {}),
        });
    } catch(e) {
        throw new ApiError(0, 'The account server cannot be reached.');
    } finally {
        if(timer !== null) clearTimeout(timer);
    }
    if(raw && res.ok) return res;
    let data = null;
    try { data = await res.json(); } catch(e) {}
    if(!res.ok) {
        if(res.status === 401 && token) {
            window.dispatchEvent(new CustomEvent('account:signed-out', {detail: {data: data?.error}}));
        }
        throw new ApiError(res.status, data?.error ?? `Request failed (${res.status}).`, data?.reason ?? null);
    }
    return data;
}

const api = {
    probe,
    get:    (path, opts) => request('GET', path, opts),
    post:   (path, body, opts = {}) => request('POST', path, {...opts, body}),
    put:    (path, body, opts = {}) => request('PUT', path, {...opts, body}),
    patch:  (path, body, opts = {}) => request('PATCH', path, {...opts, body}),
    delete: (path, opts) => request('DELETE', path, opts),
    raw:    (path, opts = {}) => request('GET', path, {...opts, raw: true}),
};

export { api, ApiError, serverOrigin, setServerOrigin, normalizeOrigin };
