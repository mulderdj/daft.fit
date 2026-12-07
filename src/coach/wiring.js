//
// Connects the AI tools to the running desktop app. Elsewhere (browser,
// phone) there is no local connection, so nothing happens.
//

import { xf } from '../functions.js';
import { db } from '../db.js';
import { riders } from '../riders.js';
import { idb } from '../storage/idb.js';
import { history } from '../training/history.js';
import { today } from '../training/dates.js';
import { thresholds } from '../training/rider-thresholds.js';
import { modelSettings } from '../training/rider-model-settings.js';
import { loadWprime } from '../views/training-dashboard.js';
import { createAnswerer } from './bridge.js';
import { createReadTools } from './read.js';
import { libraryOf } from './library.js';

const bridge = globalThis.daftDesktop?.aiAccess;

const source = {
    today,
    profile: () => ({ftp: db.ftp, weight: db.weight, wprime: loadWprime(), model: modelSettings.get()}),
    thresholds: () => thresholds.effective(),
    summaries: () => history.summaries(),
    planEntries: () => history.planEntries(),
    wellnessDays: () => history.wellnessDays(),
    rideFile: id => history.rideFile(id),
    intervalChoice: id => history.rideIntervals(id),
    library: async () => libraryOf(db.workouts ?? [], new Set(((await idb.getAll('workouts')) ?? []).map(w => String(w.id)))),
};

const tools = createReadTools(source);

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
