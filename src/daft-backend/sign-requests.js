// @ts-check
//
// What the phone does once the rider says yes to a paired computer's sign
// request (Phase 9b Batch 2). The computer sends only what to do; the phone
// grades or re-grades the ride itself, from its own copy, and signs with the
// rider's key. Declining drops the request without signing anything.

import { gradeRide } from './challenge-grader.js';
import { checkStudioBundle } from './studio-bundle.js';
import { parseChallenge } from '../daft-protocol/challenges.js';

/**
 * @param {{
 *   challenges: any, circles: any, witnessing: any,
 *   loadRide: (id: string) => Promise<{ride: any, bytes: Uint8Array, summary?: any} | null>,
 *   athlete: (summary?: any) => {ftp?: number, cp?: number | null, wprime?: number, lthr?: number | null, runningPace?: number | null},
 *   drop: (id: string) => Promise<void>,
 * }} deps
 */
function createSignRequests({ challenges, circles, witnessing, loadRide, athlete, drop }) {
  /** A ride read for grading again, with the thresholds kept from its own day. @param {string} id */
  async function entryFor(id) {
    const loaded = await loadRide(id);
    return loaded ? { rideId: id, ride: loaded.ride, fitBytes: loaded.bytes, summary: loaded.summary ?? null, athlete: athlete(loaded.summary) } : null;
  }
  /** @param {any} req */
  async function run(req) {
    switch (req.type) {
      case 'challenge':
        return { type: 'challenge', challenge: await challenges.create(req.rules) };
      case 'studio-publish': {
        // checked again here: the stored request is what gets signed
        const b = checkStudioBundle(req.bundle);
        const published = [];
        for (const input of b.definitions) {
          const assetBytes = input.blob ? b.assets.get(input.blob.sha256) ?? null : null;
          const { blob: _blob, ...rest } = input;
          published.push(await challenges.createV2(rest, { assetBytes }));
        }
        const main = published[published.length - 1];
        const mainInput = b.definitions[b.definitions.length - 1];
        const challengeChildren = questChildren(challenges, main);
        for (const circle of b.circles) {
          await circles.post({
            circle, text: b.noteText, challenge: main.event,
            challengeAsset: mainInput.blob ? b.assets.get(mainInput.blob.sha256) ?? null : null,
            ...(challengeChildren.length ? { challengeChildren } : {}),
          });
        }
        return { type: 'studio-publish', published: published.length, challenge: main };
      }
      case 'challenge-withdraw': {
        await challenges.withdraw(req.coordinate);
        await retractPosts(circles, req.coordinate);
        return { type: 'challenge-withdraw' };
      }
      case 'trophy-case':
        await challenges.publishTrophyCase(req.awardIds);
        return { type: 'trophy-case' };
      case 'block-claim':
      case 'quest-claim': {
        /** @type {any[]} */
        const entries = [];
        for (const id of req.type === 'block-claim' ? req.rideIds : []) {
          const entry = await entryFor(id);
          if (entry) entries.push(entry);
        }
        const res = await challenges.claimRegraded(req.coordinate, entries);
        return { type: req.type, ...res };
      }
      case 'claim': {
        const challenge = challenges.definition(req.coordinate);
        if (!challenge) throw new Error('This phone does not have that challenge yet');
        const entry = await entryFor(req.rideId);
        if (!entry) throw new Error('This phone does not have that ride');
        if (challenge.version === 2 || challenge.rules?.minSessions !== undefined) {
          // a Studio challenge, or one over several sessions: graded again here as a whole,
          // so one ride never stands in for a block
          const res = await challenges.claimRegraded(req.coordinate, [entry]);
          return { type: 'claim', ...res };
        }
        const graded = gradeRide({ ride: entry.ride, fitBytes: entry.fitBytes, rules: challenge.rules, athlete: entry.athlete });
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

/**
 * A quest's stages, as signed definitions kept on this device, so a circle member who joins
 * the quest gets them too.
 * @param {any} challenges @param {any} c
 * @returns {any[]}
 */
function questChildren(challenges, c) {
  if (c?.spec?.block?.kind !== 'quest') return [];
  return c.spec.block.parts.map((/** @type {string} */ p) => challenges.definition(p)?.event).filter(Boolean);
}

/**
 * The rider's own circle posts of a challenge, taken back (a deletion each).
 * @param {any} circles @param {string} coordinate
 */
async function retractPosts(circles, coordinate) {
  const mine = (circles.notes?.() ?? []).filter((/** @type {any} */ n) => n.challenge && circles.isMine?.(n)
    && parseChallenge(n.challenge)?.coordinate === coordinate);
  for (const n of mine) await circles.takeBack(n).catch(() => null);
  return mine.length;
}

export { createSignRequests, questChildren, retractPosts };
