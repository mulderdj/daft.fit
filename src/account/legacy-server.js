// @ts-check
//
// The legacy account server (server/), off by default.
//
// This device is the only source of truth for rides, workouts, training
// history, settings and keys. The account server is reached only on a device
// where it was turned on (setEnabled(true)); otherwise src/account/api.js
// makes no request, nothing syncs, and the app behaves as with no server at
// all. The server goes away in Phase 2.
//

import { durable } from '../storage/durable.js';

const KEY = 'daftfit:legacy-server';

function enabled() {
    return durable.getItem(KEY) === 'on';
}

/** @param {boolean} on */
function setEnabled(on) {
    try {
        if(on) durable.setItem(KEY, 'on');
        else durable.removeItem(KEY);
    } catch(e) { /* restricted storage: stays off */ }
}

const legacyServer = Object.freeze({KEY, enabled, setEnabled});

export { legacyServer };
