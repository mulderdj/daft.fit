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
import { assertNoSecrets } from '../daft-protocol/device-sync.js';
import { createAnswerer } from './bridge.js';
import { createReadTools } from './read.js';
import { createWriteTools } from './write.js';
import { createNoteTools } from './notes.js';
import { libraryOf } from './library.js';

const bridge = globalThis.daftDesktop?.aiAccess;

const source = {
    today,
    rider: () => riders.current().id,
    profile: () => ({ftp: db.ftp, weight: db.weight, wprime: loadWprime(), model: modelSettings.get()}),
    thresholds: () => thresholds.effective(),
    summaries: () => history.summaries(),
    shoes: () => history.shoeReport(),
    bikes: () => history.bikeReport(),
    planEntries: () => history.planEntries(),
    wellnessDays: () => history.wellnessDays(),
    rideFile: id => history.rideFile(id),
    intervalChoice: id => history.rideIntervals(id),
    library: async () => libraryOf(db.workouts ?? [], new Set(((await idb.getAll('workouts')) ?? []).map(w => String(w.id)))),
};

// the only ways to write: planned workouts, checked against the plan as it is,
// and notes on a ride, apart from the rider's own
const planner = {...source, planRevision: () => history.planRevision(), changePlan: c => history.changePlan(c)};

const noter = {summaries: source.summaries, assertNoSecrets, addNote: (id, text) => history.addAiNote(id, text)};

const tools = {...createReadTools(source), ...createWriteTools(planner), ...createNoteTools(noter)};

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
