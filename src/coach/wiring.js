//
// Connects the AI tools to the running desktop app. Elsewhere (browser,
// phone) there is no local connection, so nothing happens.
//

import { xf } from '../functions.js';
import { riders } from '../riders.js';
import { createAnswerer } from './bridge.js';

const bridge = globalThis.daftDesktop?.aiAccess;

const tools = {};

if(bridge) {
    const tellRiders = () => bridge.riders(riders.list().map(r => r.id)).catch(() => {});
    window.addEventListener('riders:changed', tellRiders);
    tellRiders();
    // the rider's database is open once their activities are restored
    let answering = false;
    xf.sub('activity:restore', () => {
        if(answering) return;
        answering = true;
        bridge.answer(createAnswerer({tools, rider: () => riders.current().id}))
            .catch(e => console.warn(':coach :bridge', e));
    });
}
