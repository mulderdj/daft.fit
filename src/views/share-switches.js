// @ts-check
//
// The share switches, grouped the way a rider thinks of a ride: what was
// measured, what it means for training, and the rest. One list for the
// Share dialog, Sharing settings and a circle's "What this circle sees".
//

/** @typedef {import('../daft-protocol/share-privacy.js').ShareCategory} ShareCategory */

/** @type {ReadonlyArray<{ id: string, label: string, cats: ReadonlyArray<[ShareCategory, string]> }>} */
const GROUPS = [
  { id: 'measured', label: 'share.grpMeasured', cats: [
    ['power', 'share.catPower'], ['hr', 'share.catHr'], ['cadence', 'share.catCadence'], ['speed', 'share.catSpeed'],
    ['elevation', 'share.catElevation'], ['gps', 'share.catGps']] },
  { id: 'training', label: 'share.grpTraining', cats: [
    ['load', 'share.catLoad'], ['thresholds', 'share.catThresholds'], ['laps', 'share.catLaps'], ['plan', 'share.catPlan']] },
  { id: 'more', label: 'share.grpMore', cats: [
    ['dynamics', 'share.catDynamics'], ['sensors', 'share.catSensors'], ['gear', 'share.catGear'], ['notes', 'share.catNotes']] },
];

/** every switch, the ride file first */
const ALL = /** @type {ReadonlyArray<[ShareCategory, string]>} */ ([['file', 'share.catFile'], ...GROUPS.flatMap((g) => g.cats)]);

/** only in the ride file: nothing of them goes without it */
const FILE_ONLY = new Set(['cadence', 'speed', 'elevation', 'gps', 'laps', 'dynamics', 'sensors']);

/** the rider's notes go to circles only */
const CIRCLE_ONLY = new Set(['notes', 'plan']);

/** only for the live beacon: not offered when sharing one ride */
const LIVE_ONLY = new Set(['plan']);

/** a hint under a switch, where its name alone doesn't say enough */
/** @type {Partial<Record<ShareCategory, string>>} */
const HINTS = { elevation: 'share.hintElevation', gps: 'share.hintGps', thresholds: 'share.hintThresholds', sensors: 'share.hintSensors', plan: 'share.hintPlan' };

export { GROUPS, ALL, FILE_ONLY, CIRCLE_ONLY, LIVE_ONLY, HINTS };
