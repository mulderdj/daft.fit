// @ts-check
//
// Sports and their kinds. Models and load use two families (cycling and
// running) plus other; the kind of ride or run (subSport, kept from Garmin
// and intervals.icu, see server/garmin.js) is a tag used where it changes
// what can be compared:
//   - indoor (virtual, trainer, treadmill) or outdoor, for the power curve;
//   - comparable pace: road and track runs (and runs of no known kind). Trail
//     pace isn't comparable with road pace even graded (footing), and a
//     treadmill or virtual run's pace isn't comparable outdoors.
// Rides recorded in Soigneur are on a trainer: indoor.
//

const FAMILIES = ['cycling', 'running', 'other'];
const FAMILY_NAMES = {cycling: 'Cycling', running: 'Running', other: 'Other'};
// the colour of each family, as a design token
const FAMILY_TOKENS = {cycling: '--accent', running: '--good', other: '--muted'};

const SUB_NAMES = {
    cycling: {road: 'Road ride', gravel: 'Gravel ride', mtb: 'Mountain bike ride', cx: 'Cyclo-cross', track: 'Track ride',
              virtual: 'Virtual ride', indoor: 'Indoor ride', ebike: 'E-bike ride'},
    running: {road: 'Road run', trail: 'Trail run', track: 'Track run', treadmill: 'Treadmill run', virtual: 'Virtual run'},
};
const INDOOR = new Set(['virtual', 'indoor', 'treadmill']);
const PACE_NOT_COMPARABLE = new Set(['trail', 'treadmill', 'virtual']);

/** @param {Record<string, any> | null | undefined} s */
function familyOf(s) {
    const sport = String(s?.sport ?? 'cycling').toLowerCase();
    if(!s?.sport || sport === 'cycling') return 'cycling';
    return /run/.test(sport) ? 'running' : 'other';
}

// a ride recorded in Soigneur has no source: on the trainer
const ownRide = s => !s?.source && !/^(garmin|icu|fit)-/.test(String(s?.id ?? ''));

/** @param {Record<string, any> | null | undefined} s */
function subSportOf(s) {
    if(s?.subSport) return s.subSport;
    return familyOf(s) === 'cycling' && ownRide(s) ? 'indoor' : null;
}

/** "Trail run", "Virtual ride", … or '' when the kind isn't known */
function subSportName(s) {
    const sub = subSportOf(s);
    return (sub && SUB_NAMES[familyOf(s)]?.[sub]) ?? '';
}

const isIndoor = s => INDOOR.has(subSportOf(s) ?? '');

/** where: 'all' | 'indoor' | 'outdoor' */
const isWhere = (s, where = 'all') => where === 'all' || (where === 'indoor' ? isIndoor(s) : !isIndoor(s));

// a run whose pace compares with road pace (best times, threshold pace)
const paceComparable = s => familyOf(s) === 'running' && !PACE_NOT_COMPARABLE.has(subSportOf(s) ?? '');

export { FAMILIES, FAMILY_NAMES, FAMILY_TOKENS, familyOf, subSportOf, subSportName, isIndoor, isWhere, paceComparable };
