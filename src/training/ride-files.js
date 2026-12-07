// @ts-check
//
// The 'activity' store holds every .fit file on this device: the rides
// recorded here, and the files downloaded from Garmin for rides in
// externalRides (same id, source 'garmin-fit'). Only the recorded ones are
// in the list of recorded rides, count for "rides kept" and get a summary of
// their own.
//

const GARMIN_FIT = 'garmin-fit';

/** @param {any} record an 'activity' record */
const isRecordedHere = (record) => record?.source !== GARMIN_FIT;

export { GARMIN_FIT, isRecordedHere };
