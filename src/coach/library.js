//
// The workout library for AI apps. The app gives its built-in workouts a new
// id at every start; here they get one from their name, so an id from
// list_workouts still works later.
//

import { TEST_IDS } from '../tests/protocols.js';

const TESTS = new Set(Object.values(TEST_IDS));
const slug = name => String(name ?? 'workout').toLowerCase().replace(/[^a-z0-9]+/g, '-').replace(/^-|-$/g, '') || 'workout';

/** @param {any[]} workouts as in db.workouts  @param {Set<string>} ownIds the rider's own (stored) ones */
function libraryOf(workouts, ownIds) {
    const taken = new Set();
    return workouts.filter(w => w?.intervals?.length > 0).map(w => {
        const id = String(w.id);
        if(ownIds.has(id)) return {...w, id, source: 'own'};
        if(TESTS.has(id)) return {...w, id, source: 'test'};
        let lasting = `builtin-${slug(w.meta?.name)}`;
        for(let n = 2; taken.has(lasting); n++) lasting = `builtin-${slug(w.meta?.name)}-${n}`;
        taken.add(lasting);
        return {...w, id: lasting, source: 'built-in'};
    });
}

export { libraryOf };
