//
// The current rider's threshold heart rates (see thresholds.js). A change
// to the rider's own values is announced as 'training:thresholds', so the
// account sync sends it with the profile and the Training page recounts.
//
// And the rider's thresholds through time (threshold-history.js): a change
// to it is announced as 'training:threshold-history' with the first day it
// may change, so rides from outside are read again.
//

import { xf } from '../functions.js';
import { riders } from '../riders.js';
import { createThresholds } from './thresholds.js';
import { createThresholdHistory } from './threshold-history.js';
import { today } from './dates.js';

const thresholds = createThresholds({
    key: k => riders.key(k),
    onChange: v => xf.dispatch('training:thresholds', v),
});

const thresholdHistory = createThresholdHistory({
    key: k => riders.key(k),
    today,
    onChange: from => xf.dispatch('training:threshold-history', from),
});

const pos = x => (Number.isFinite(Number(x)) && Number(x) > 0 ? Number(x) : null);

// the rider's thresholds on a day: the history's, else today's (FTP: the one given)
function thresholdsOn(day, currentFtp) {
    const h = thresholdHistory.on(day), now = thresholds.effective();
    return {
        ftp: h.ftp ?? pos(currentFtp),
        cycling: h.cycling ?? now.cycling,
        running: h.running ?? now.running,
        runningPace: h.runningPace ?? now.runningPace,
    };
}

export { thresholds, thresholdHistory, thresholdsOn };
