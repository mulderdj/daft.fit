// @ts-check
//
// What the phone does once the rider says yes to a paired computer's sign
// request (Phase 9b Batch 2). The computer sends only what to do; the phone
// grades or re-grades the ride itself, from its own copy, and signs with the
// rider's key. Declining drops the request without signing anything.

import { gradeRide } from './challenge-grader.js';

/**
 * @param {{
 *   challenges: any, circles: any, witnessing: any,
 *   loadRide: (id: string) => Promise<{ride: any, bytes: Uint8Array} | null>,
 *   athlete: () => {ftp?: number, cp?: number | null, wprime?: number},
 *   drop: (id: string) => Promise<void>,
 * }} deps
 */
function createSignRequests({ challenges, circles, witnessing, loadRide, athlete, drop }) {
  /** @param {any} req */
  async function run(req) {
    switch (req.type) {
      case 'challenge':
        return { type: 'challenge', challenge: await challenges.create(req.rules) };
      case 'claim': {
        const challenge = challenges.definition(req.coordinate);
        if (!challenge) throw new Error('This phone does not have that challenge yet');
        const loaded = await loadRide(req.rideId);
        if (!loaded) throw new Error('This phone does not have that ride');
        const graded = gradeRide({ ride: loaded.ride, fitBytes: loaded.bytes, rules: challenge.rules, athlete: athlete() });
        if (!graded.pass) return { type: 'claim', passed: false, reasons: graded.reasons };
        return { type: 'claim', passed: true, award: await challenges.claim({ coordinate: req.coordinate, graded, rideId: req.rideId }) };
      }
      case 'witness': {
        const post = (await circles.feed(req.circle)).find((/** @type {any} */ p) => p.post === req.post);
        if (!post) throw new Error('That ride is no longer in the circle');
        return { type: 'witness', mark: await witnessing.verify(post) };
      }
      default:
        throw new Error('Unknown request');
    }
  }

  return {
    /** The rider said yes: do it, then drop the request. @param {any} req */
    async confirm(req) {
      const result = await run(req);
      await drop(req.id);
      return result;
    },
    /** The rider said no. @param {any} req */
    decline: (req) => drop(req.id),
  };
}

export { createSignRequests };
