// @ts-check
//
// The desktop app meets a server whose certificate comes from its own
// (Caddy) root, which this device doesn't know yet: show the root's
// fingerprint and trust it for that server once the rider confirms.
//

import { confirmAction } from './confirm.js';
import { serverSetting } from '../platform/server.js';

// "6B:93:00:59:5B:9C:…" in groups of four bytes, so it can wrap and be compared
const grouped = fp => String(fp ?? '').split(':').reduce((out, b, i) => out + (i && i % 4 === 0 ? ' ' : (i ? ':' : '')) + b, '');

/**
 * @param {{fingerprint: string, subject?: string}} untrusted from api.probe()
 * @returns {Promise<boolean>} trusted now
 */
async function askTrustServer(untrusted) {
    if(!untrusted?.fingerprint || !serverSetting.canTrust) return false;
    const ok = await confirmAction({
        title: 'Trust this server?',
        message: `This device doesn't know the server's certificate yet. ` +
            `Its root${untrusted.subject ? ` (${untrusted.subject})` : ''} has the SHA-256 fingerprint ${grouped(untrusted.fingerprint)}. ` +
            `Trust it only if this is your own server: on the server, ` +
            `openssl x509 -in soigneur-root.crt -noout -fingerprint -sha256 shows the same.`,
        confirmLabel: 'Trust',
    });
    if(!ok) return false;
    try { return !!(await serverSetting.trustRoot(untrusted.fingerprint)); } catch(e) { return false; }
}

export { askTrustServer, grouped };
