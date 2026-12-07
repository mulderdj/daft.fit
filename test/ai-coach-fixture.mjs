// A rider for the AI tools' tests: rides with files, a run, health data, a
// plan and a library, as the app's own modules make them.
import { fit } from '../src/fit/fit.js';
import { readRide } from '../src/training/fit-records.js';
import { rideSummary } from '../src/training/summary.js';
import { addDays } from '../src/training/dates.js';
import { mergeRides } from '../src/training/merge.js';
import { effectiveLoad } from '../src/training/load-sources.js';
import { protocols } from '../src/tests/protocols.js';
import { libraryOf } from '../src/coach/library.js';

export const TODAY = '2026-11-26';            // a Thursday
export const RIDE_DAY = '2026-11-24';
export const FTP = 200;
export const NSEC = 'nsec1' + 'q'.repeat(58);
const at = (day, time = '17:00:00') => new Date(`${day}T${time}`).getTime();

const iv = (duration, power, extra = {}) => ({ duration, steps: [{ duration, power, ...extra }] });
// 10 min at 50 %, 4 × (4 min at 115 %, 3 min at 50 %), 10 min at 50 %
export const VO2 = {
  id: 'w-vo2', meta: { name: 'VO2 4×4' },
  intervals: [iv(600, 0.5), ...[1, 2, 3, 4].flatMap(() => [iv(240, 1.15, { cadence: 95 }), iv(180, 0.5)]), iv(600, 0.5)],
};

function vo2Ride(start, ftp = FTP) {
  const records = [];
  let t = 0;
  for (const x of VO2.intervals) {
    const hard = x.steps[0].power > 1;
    for (let i = 0; i < x.duration; i++, t++) {
      const hr = hard ? 150 + Math.min(30, i / 6) : 125 + Math.max(0, 30 - i / 2);
      records.push({ timestamp: start + t * 1000, power: Math.round(x.steps[0].power * FTP + (hard ? 3 : 0)), heart_rate: Math.round(hr), cadence: hard ? 95 : 85, speed: 9, distance: t * 9 });
    }
  }
  return fit.localActivity.encode({ records, laps: [], events: [], ftp });
}

/** an in-memory source; change its fields to change the rider */
export function rider() {
  const view = vo2Ride(at(RIDE_DAY));
  const samples = readRide(view).samples;
  const ride = {
    ...rideSummary(samples, { id: 'r-vo2', start: at(RIDE_DAY), name: 'VO2 4×4', workoutId: VO2.id, ftp: FTP, weight: 70, distance: samples.length * 9 }),
    notes: 'Legs felt good.', rating: 7,
  };
  const run = { id: 'garmin-1', source: 'garmin', sport: 'running', day: '2026-11-25', start: at('2026-11-25', '07:00:00'), duration: 2400, avgHr: 150, distance: 8000, name: 'Morning run' };
  const r = {
    day: TODAY,
    profile_: { ftp: FTP, weight: 70, wprime: 18000, model: { mode: 'ask', use: null, table: 'men' } },
    rides: [ride, run],
    files: new Map([['r-vo2', view]]),
    wellness: Array.from({ length: 15 }, (_, k) => {
      const i = 14 - k;                         // the last night's HRV is low
      return {
        day: addDays(TODAY, -i), hrv: i === 0 ? 40 : 60 + (i % 3), hrvBaseline: { low: 55, high: 70 }, restingHr: 48, sleepSeconds: 7.5 * 3600, bodyBattery: 70,
        sources: { hrv: 'garmin', restingHr: 'manual' },
      };
    }),
    plan: [
      { id: 'p-done', day: RIDE_DAY, workout: VO2, rideId: 'r-vo2', origin: 'auuki', name: 'VO2 4×4' },
      { id: 'p-next', day: '2026-11-28', workout: VO2, rideId: null, origin: 'auuki', name: 'VO2 4×4' },
    ],
    workouts: [
      { id: 'random-1', meta: { name: 'Sweet Spot 2x20', category: 'Sweet spot' }, intervals: [iv(1200, 0.9), iv(300, 0.5), iv(1200, 0.9)] },
      ...protocols(),
      { id: 'w-own', meta: { name: 'Sweet spot 3×12', category: 'Sweet spot' }, intervals: [iv(720, 0.9)] },
    ],
  };
  r.source = {
    today: () => r.day,
    profile: () => r.profile_,
    thresholds: () => ({ cycling: 172, running: null, runningPace: null }),
    summaries: async () => mergeRides(r.rides, []).map((s) => ({ ...s, ...effectiveLoad(s, { rating: s.rating ?? null, thresholds: { cycling: 172 }, restingHr: 48 }) })),
    planEntries: async () => r.plan.filter((e) => !e.deleted).map((e) => structuredClone(e)),
    wellnessDays: async () => r.wellness,
    rideFile: async (id) => (r.files.has(id) ? { view: r.files.get(id) } : { reason: 'not-on-device' }),
    intervalChoice: async () => null,
    library: async () => libraryOf(r.workouts, new Set(['w-own'])),
  };
  // writing, as history.changePlan does it: all or nothing, only at that revision
  r.writes = 0;
  const revision = () => JSON.stringify(r.plan.map((e) => [e.id, e.day, !!e.deleted, e.rideId ?? null]));
  r.planner = {
    ...r.source,
    rider: () => 'default',
    planRevision: async () => revision(),
    changePlan: async (c) => {
      if (c.revision !== revision()) return false;
      r.writes++;
      for (const id of c.remove ?? []) r.plan.find((e) => e.id === id).deleted = true;
      for (const m of c.move ?? []) r.plan.find((e) => e.id === m.id).day = m.day;
      for (const a of c.add ?? []) r.plan.push({ ...a, rideId: null, origin: 'ai', name: a.workout.meta.name });
      return true;
    },
  };
  return r;
}
