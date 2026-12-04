// @ts-check
//
// The account server's address in the apps (Settings > Server). The
// Android app calls the server itself (src/account/api.js keeps the
// address); the desktop app's page always uses /api, which its main process
// passes on (electron/main.cjs, through electron/preload.cjs). The web app
// has no setting: its own server is the one.
//

import { platform } from './index.js';
import { serverOrigin, setServerOrigin } from '../account/api.js';

const desktop = () => /** @type {any} */ (globalThis).soigneurDesktop ?? null;

const serverSetting = {
    get available() { return !!platform.android || (!!platform.desktop && !!desktop()); },

    /** @returns {Promise<string>} the address in use ("" for none) */
    async get() {
        return platform.desktop ? (await desktop()?.server()) ?? '' : serverOrigin();
    },

    /**
     * @param {string} text an address ("192.168.1.20:8443"), or "" for the app's default
     * @returns {Promise<string>} the address now in use; throws when it isn't one
     */
    async set(text) {
        return platform.desktop ? desktop().setServer(text) : setServerOrigin(text);
    },

    /** the desktop app can trust a server's own root (src/views/trust-server.js) */
    get canTrust() { return !!platform.desktop && !!desktop()?.trustRoot; },

    /**
     * @param {string} fingerprint the root's SHA-256 fingerprint the rider confirmed
     * @returns {Promise<boolean>}
     */
    async trustRoot(fingerprint) {
        return this.canTrust ? !!(await desktop().trustRoot(fingerprint)) : false;
    },
};

export { serverSetting };
