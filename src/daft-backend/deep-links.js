// @ts-check
//
// Validated routing for daftfit:// deep links opened by Android intents or
// desktop links. Never auto-joins circles/challenges or auto-connects pairing:
// always opens the preview/confirmation screen for the rider.
//

import { xf } from '../functions.js';

const MAX_DEEP_LINK = 8192;
const ALLOWED_HOSTS = new Map([
    ['pair', 'pair'],
    ['circle', 'circle'],
    ['challenge', 'challenge'],
    ['cp', 'challenge'],
    ['club', 'challenge'],
]);

/** @type {{pair: string | null, circle: string | null, challenge: string | null}} */
const pending = { pair: null, circle: null, challenge: null };

/**
 * Parses and validates a raw `daftfit://...` deep link.
 * @param {unknown} raw
 * @returns {{kind: 'pair' | 'circle' | 'challenge', url: string} | null}
 */
function parseDeepLink(raw) {
    if(typeof raw !== 'string') return null;
    const url = raw.trim();
    if(!url || url.length > MAX_DEEP_LINK || /[\s\u0000-\u001f\u007f]/.test(url)) return null;
    if(!/^daftfit:\/\//i.test(url)) return null;
    const rest = url.slice('daftfit://'.length);
    const qAt = rest.indexOf('?');
    if(qAt <= 0 || qAt === rest.length - 1) return null;
    const host = rest.slice(0, qAt).toLowerCase();
    const kind = /** @type {'pair' | 'circle' | 'challenge' | undefined} */ (ALLOWED_HOSTS.get(host));
    if(!kind) return null;
    return { kind, url: `daftfit://${host}${rest.slice(qAt)}` };
}

/**
 * Validates, stashes, and routes a deep link to its confirmation panel.
 * @param {unknown} raw
 * @returns {{kind: 'pair' | 'circle' | 'challenge', url: string} | null}
 */
function receiveDeepLink(raw) {
    const parsed = parseDeepLink(raw);
    if(!parsed) return null;
    pending[parsed.kind] = parsed.url;
    if(parsed.kind === 'pair') {
        xf.dispatch('ui:page-set', 'settings');
    } else {
        xf.dispatch('ui:page-set', 'you');
        if(typeof window !== 'undefined' && typeof CustomEvent === 'function') {
            window.dispatchEvent(new CustomEvent('you:section', {
                detail: parsed.kind === 'circle' ? 'circles' : 'challenges',
            }));
        }
    }
    xf.dispatch('daft:deeplink', parsed);
    return parsed;
}

/**
 * Reads and clears the pending deep link for `kind`.
 * @param {'pair' | 'circle' | 'challenge'} kind
 * @returns {string | null}
 */
function takePendingDeepLink(kind) {
    const url = pending[kind] ?? null;
    pending[kind] = null;
    return url;
}

export { MAX_DEEP_LINK, parseDeepLink, receiveDeepLink, takePendingDeepLink };
