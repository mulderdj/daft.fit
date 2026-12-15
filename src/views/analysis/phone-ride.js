// @ts-check
//
// A ride copied from the rider's phone (Phase 4): its summary and its file,
// as this computer's read-only copy keeps them (daft-backend/device-sync.js).
// Only reads; the files were fetched and checked when the computer connected
// to the phone, and replica.view checks each one again on the way out.
//

/** @typedef {{phones: {list(): any[]}, replica: {view: any}}} PhoneStores */

const PHONE_REASONS = Object.freeze({
  'phone-missing': 'This ride\'s file isn\'t on this computer yet. Connect to your phone again to copy it.',
  'phone-deleted': 'This ride was deleted on your phone, so its file isn\'t kept on this computer.',
});

/** the app's stores, loaded only when a ride isn't on this device @returns {Promise<PhoneStores>} */
async function appStores() {
  const { pairedPhones, replica } = await import('../../daft-backend/index.js');
  return { phones: pairedPhones, replica };
}

/** the riders whose phones this computer is connected to @param {PhoneStores} s @returns {string[]} */
const riders = (s) => s.phones.list().map((p) => p?.rider).filter((r) => typeof r === 'string');

/**
 * The phone's summary of a ride, or null if no connected phone has it.
 * @param {string} id
 * @param {PhoneStores} [stores]
 */
async function phoneRideSummary(id, stores) {
  const s = stores ?? await appStores();
  for (const rider of riders(s)) {
    const r = await s.replica.view.get(rider, 'rides', id);
    if (r?.data) return { ...r.data, id, onPhone: true };
  }
  return null;
}

/**
 * A phone ride's file for the ride page: {view} with the checked bytes, or
 * {reason, message} when the ride is a phone ride whose file isn't here
 * (not copied yet, or the ride was deleted on the phone); null when no
 * connected phone knows the ride.
 * @param {string} id
 * @param {PhoneStores} [stores]
 * @returns {Promise<{view: DataView} | {reason: keyof typeof PHONE_REASONS, message: string} | null>}
 */
async function phoneRideFile(id, stores) {
  const s = stores ?? await appStores();
  /** @type {keyof typeof PHONE_REASONS | null} */
  let found = null;
  for (const rider of riders(s)) {
    const status = await s.replica.view.rideFileStatus(rider, id);
    if (status === 'available') {
      const f = await s.replica.view.rideFile(rider, id);
      if (f) return { view: new DataView(f.bytes.buffer, f.bytes.byteOffset, f.bytes.byteLength) };
      found ??= 'phone-missing';   // a damaged copy is as good as none
    } else if (status === 'deleted') {
      found = 'phone-deleted';
    } else if (!found && await s.replica.view.get(rider, 'rides', id)) {
      found = 'phone-missing';
    }
  }
  return found ? { reason: found, message: PHONE_REASONS[found] } : null;
}

export { PHONE_REASONS, phoneRideFile, phoneRideSummary };
