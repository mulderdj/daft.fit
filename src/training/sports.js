// @ts-check
//
// Sports and their kinds. Models and load use two families (cycling and
// running) plus other; the kind of ride or run (subSport, kept from Garmin
// and intervals.icu) is a tag used where it changes
// what can be compared:
//   - indoor (virtual, trainer, treadmill) or outdoor, for the power curve;
//   - comparable pace: road and track runs (and runs of no known kind). Trail
//     pace isn't comparable with road pace even graded (footing), and a
//     treadmill or virtual run's pace isn't comparable outdoors.
// Rides recorded in DAFT.fit are on a trainer: indoor.
//

import { t } from '../i18n/index.js';

const FAMILIES = ['cycling', 'running', 'other'];
const FAMILY_NAMES = {cycling: 'Cycling', running: 'Running', other: 'Other'};
// the colour of each family, as a design token
const FAMILY_TOKENS = {cycling: '--accent', running: '--good', other: '--muted'};

// the kinds with a name (sport.sub.<family>.<kind> in the locale files)
const SUB_NAMES = {
    cycling: new Set(['road', 'gravel', 'mtb', 'cx', 'track', 'virtual', 'indoor', 'ebike']),
    running: new Set(['road', 'trail', 'track', 'treadmill', 'virtual']),
};
const INDOOR = new Set(['virtual', 'indoor', 'treadmill']);
const PACE_NOT_COMPARABLE = new Set(['trail', 'treadmill', 'virtual']);

/** @param {Record<string, any> | null | undefined} s */
function familyOf(s) {
    const sport = String(s?.sport ?? 'cycling').toLowerCase();
    if(!s?.sport || sport === 'cycling') return 'cycling';
    return /run/.test(sport) ? 'running' : 'other';
}

// a ride recorded in DAFT.fit has no source: on the trainer
const ownRide = s => !s?.source && !/^(garmin|icu|fit)-/.test(String(s?.id ?? ''));

/** @param {Record<string, any> | null | undefined} s */
function subSportOf(s) {
    if(s?.subSport) return s.subSport;
    return familyOf(s) === 'cycling' && ownRide(s) ? 'indoor' : null;
}

/** "Trail run", "Virtual ride", … in the rider's language, or '' when the kind isn't known */
function subSportName(s) {
    const sub = subSportOf(s), family = familyOf(s);
    return sub && SUB_NAMES[family]?.has(sub) ? t(`sport.sub.${family}.${sub}`) : '';
}

const isIndoor = s => INDOOR.has(subSportOf(s) ?? '');

/** where: 'all' | 'indoor' | 'outdoor' */
const isWhere = (s, where = 'all') => where === 'all' || (where === 'indoor' ? isIndoor(s) : !isIndoor(s));

// a run whose pace compares with road pace (best times, threshold pace)
const paceComparable = s => familyOf(s) === 'running' && !PACE_NOT_COMPARABLE.has(subSportOf(s) ?? '');

export { FAMILIES, FAMILY_NAMES, FAMILY_TOKENS, familyOf, subSportOf, subSportName, isIndoor, isWhere, paceComparable };
