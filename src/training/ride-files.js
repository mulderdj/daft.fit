// @ts-check
//
// The 'activity' store holds every .fit file on this device: the rides
// recorded here, and the files downloaded from Garmin for rides in
// externalRides (same id, source 'garmin-fit'), those downloaded from
// intervals.icu (same id, source 'intervals-fit'), and imported .fit files
// (same id as their row there, source 'imported-fit'). Only the recorded ones are
// in the list of recorded rides, count for "rides kept" and get a summary of
// their own.
//

const GARMIN_FIT = 'garmin-fit';
const IMPORTED_FIT = 'imported-fit';
const INTERVALS_FIT = 'intervals-fit';

/** @param {any} record an 'activity' record */
const isRecordedHere = (record) => record?.source !== GARMIN_FIT && record?.source !== IMPORTED_FIT && record?.source !== INTERVALS_FIT;

export { GARMIN_FIT, IMPORTED_FIT, INTERVALS_FIT, isRecordedHere };
