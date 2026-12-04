// @ts-check
//
// A sensor that drops out mid-ride is easy to miss: its tile just keeps the last
// number. This marks the tiles it feeds (body[data-lost]) so they dim, and says so
// once in a toast; reconnecting clears it. Only while a ride is running or paused.
//
// Pure DOM + `xf`; the mapping from sensor to tile is the table below.
//

import { xf } from '../functions.js';
import { showToast } from './toast.js';

// sensor identifier -> [what the toast calls it, the metrics it feeds]
const SENSORS = {
    'ble:heartRateMonitor':   ['Heart rate sensor', ['hr']],
    'ant:hrm':                ['Heart rate sensor', ['hr']],
    'ble:powerMeter':         ['Power meter', ['power']],
    'ble:controllable':       ['Trainer', ['power', 'cadence', 'speed']],
    'ant:controllable':       ['Trainer', ['power', 'cadence', 'speed']],
    'ble:speedCadenceSensor': ['Speed / cadence sensor', ['cadence', 'speed']],
};

/** @type {Map<string, Set<string>>} metric -> identifiers currently lost */
const lost = new Map();
let riding = false;

function paint() {
    if(typeof document === 'undefined' || !document.body) return;
    const metrics = [...lost].filter(([, ids]) => ids.size).map(([m]) => m);
    if(metrics.length) document.body.dataset.lost = metrics.join(' ');
    else delete document.body.dataset.lost;
}

function markLost(identifier) {
    const entry = SENSORS[identifier];
    if(!entry || !riding) return;
    for(const m of entry[1]) {
        if(!lost.has(m)) lost.set(m, new Set());
        lost.get(m)?.add(identifier);
    }
    paint();
    showToast({text: `${entry[0]} lost. Trying to reconnect.`, tone: 'warn', duration: 4000});
}

function markBack(identifier) {
    const entry = SENSORS[identifier];
    if(!entry) return;
    for(const m of entry[1]) lost.get(m)?.delete(identifier);
    paint();
}

function clearAll() {
    lost.clear();
    paint();
}

for(const identifier of Object.keys(SENSORS)) {
    xf.sub(`${identifier}:disconnected`, () => markLost(identifier));
    xf.sub(`${identifier}:connected`, () => markBack(identifier));
}
xf.sub('sensor:connected', info => { if(info?.identifier) markBack(info.identifier); });
xf.sub('db:watchStatus', status => {
    riding = status === 'started' || status === 'paused';
    if(!riding) clearAll();
});

export { markLost, markBack, clearAll, SENSORS };
