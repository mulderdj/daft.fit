/**
 * @jest-environment jsdom
 */
// Grading the joined challenges: not again for the same rides, challenges and day; only rides that can count.
const DAY = 86_400_000;
const HOUR = 3_600_000;
let mockSummaries = [];
let mockKey = '1:1:r';
let mockJoined = [];
let mockEarned = [];
let mockLasts = Infinity;
let mockRider = null;
const mockRideFile = jest.fn(async () => ({ view: new DataView(new ArrayBuffer(4)) }));
const mockSummariesFn = jest.fn(async () => mockSummaries);
let mockPlan = [];
const mockGrade = jest.fn(async (entries) => ({
  newlyEarned: [{ coordinate: 'c1' }],
  progress: Object.fromEntries(mockJoined.map((j) => [j.challenge.coordinate, { value: entries.length }])),
}));

jest.mock('../../src/training/history.js', () => ({
  history: {
    summaries: (...a) => mockSummariesFn(...a),
    rideFile: (...a) => mockRideFile(...a),
    planEntries: async () => mockPlan,
    changeKey: () => mockKey,
    get changeKeyLasts() { return mockLasts; },
  },
}));
jest.mock('../../src/riders.js', () => ({ riders: { current: () => mockRider } }));
jest.mock('../../src/training/fit-records.js', () => ({ readRide: () => ({ start: 0, samples: [], workout: {} }) }));
jest.mock('../../src/training/rider-model-wiring.js', () => ({ modelNow: async () => null }));
jest.mock('../../src/views/training-dashboard.js', () => ({ session: { wprime: 20000 } }));
jest.mock('../../src/platform/index.js', () => ({ platform: { desktop: false } }));
jest.mock('../../src/daft-backend/studio-bundle.js', () => ({ studioBundle: {} }));
jest.mock('../../src/daft-backend/index.js', () => ({
  challenges: {
    joinedChallenges: () => mockJoined,
    autoGradeRides: (...a) => mockGrade(...a),
    questStages: () => [],
    earned: () => mockEarned,
  },
}));

import { refreshActiveProgress, loadEntriesForGrading, gradingFrom } from '../../src/views/challenge-actions.js';
import { db } from '../../src/db.js';

const ride = (id, start) => ({ id, start, day: new Date(start).toISOString().slice(0, 10), sport: 'cycling' });
const v1 = (coordinate, joinedAt) => ({ challenge: { version: 1, coordinate, rules: { sport: 'cycling' } }, joinedAt });
const v2 = (coordinate, joinedAt, block, window) => ({ challenge: { version: 2, coordinate, rules: { sport: 'cycling' }, spec: { block: { kind: block }, ...(window ? { window } : {}) } }, joinedAt });
const readIds = () => mockRideFile.mock.calls.map((c) => String(c[0]));

beforeEach(() => { mockRideFile.mockClear(); mockSummariesFn.mockClear(); mockGrade.mockClear(); });

describe('refreshActiveProgress', () => {
  const now = Date.now();
  beforeAll(() => {
    mockSummaries = [ride('m1', now - 3 * DAY), ride('m2', now - 2 * DAY)];
    mockJoined = [v1('c1', now - 10 * DAY)];
  });

  test('the remembered result without reading rides when nothing changed', async () => {
    const first = await refreshActiveProgress();
    expect(first.newlyEarned).toHaveLength(1);
    expect(mockGrade).toHaveBeenCalledTimes(1);
    mockRideFile.mockClear(); mockSummariesFn.mockClear();

    const again = await refreshActiveProgress();
    expect(again).toEqual({ ...first, newlyEarned: [] });
    expect(mockGrade).toHaveBeenCalledTimes(1);
    expect(mockSummariesFn).not.toHaveBeenCalled();
    expect(mockRideFile).not.toHaveBeenCalled();
  });

  test('graded again after a write, an announced change, another day or other joined challenges', async () => {
    await refreshActiveProgress();
    mockGrade.mockClear();

    mockKey = '1:2:r'; // a write
    await refreshActiveProgress();
    expect(mockGrade).toHaveBeenCalledTimes(1);

    mockKey = '2:2:r'; // an announced change
    await refreshActiveProgress();
    expect(mockGrade).toHaveBeenCalledTimes(2);

    const day = jest.spyOn(Date.prototype, 'toDateString').mockReturnValue('Tomorrow');
    await refreshActiveProgress();
    expect(mockGrade).toHaveBeenCalledTimes(3);
    day.mockRestore();
    await refreshActiveProgress(); // back to today: a different key again
    expect(mockGrade).toHaveBeenCalledTimes(4);
    await refreshActiveProgress();
    expect(mockGrade).toHaveBeenCalledTimes(4);

    mockJoined = [v1('c1', now - 10 * DAY), v1('c2', now - DAY)];
    await refreshActiveProgress();
    expect(mockGrade).toHaveBeenCalledTimes(5);

    mockKey = null; // not known: always graded
    await refreshActiveProgress();
    await refreshActiveProgress();
    expect(mockGrade).toHaveBeenCalledTimes(7);
    mockKey = '3:3:r';
  });

  test('only rides from a day before the earliest join are read and graded', async () => {
    mockSummaries = [ride('old1', now - 40 * DAY), ride('old2', now - 21 * DAY), ride('new1', now - 5 * DAY), ride('new2', now - DAY)];
    mockJoined = [v1('c1', now - 20 * DAY), v2('c3', now - 6 * DAY, 'totals')];
    mockKey = '4:4:r';
    await refreshActiveProgress();
    const graded = mockGrade.mock.calls[0][0].map((e) => e.rideId);
    expect(graded).toEqual(['new2', 'new1', 'old2']);
    expect(readIds()).not.toContain('old1');
  });

  test('a joined one-ride challenge still gets every ride (up to the cap)', async () => {
    mockJoined = [v1('c1', now - 20 * DAY), v2('c4', now - 6 * DAY, 'segment')];
    mockKey = '5:5:r';
    await refreshActiveProgress();
    expect(mockGrade.mock.calls[0][0].map((e) => e.rideId)).toEqual(['new2', 'new1', 'old2', 'old1']);
  });

  test('no ride since joining: the newest earlier one is still graded, so progress shows a zero, not nothing', async () => {
    mockJoined = [v2('c3', now - 12 * HOUR, 'totals')];
    mockSummaries = [ride('old2', now - 21 * DAY), ride('new1', now - 5 * DAY)];
    mockKey = '6:6:r';
    await refreshActiveProgress();
    expect(mockGrade.mock.calls[0][0].map((e) => e.rideId)).toEqual(['new1']);
  });

  test('graded again when a medal was recorded elsewhere (completedBy), the rides unchanged', async () => {
    mockKey = '7:7:r';
    await refreshActiveProgress();
    await refreshActiveProgress();
    expect(mockGrade).toHaveBeenCalledTimes(1);
    mockEarned = [{ coordinate: 'c3', medal: 'bronze' }];
    await refreshActiveProgress();
    expect(mockGrade).toHaveBeenCalledTimes(2);
    mockEarned = [];
  });

  test('on a computer (another window may write) the remembered result lasts only briefly', async () => {
    mockKey = '8:8:r';
    mockLasts = 2000;
    const clock = jest.spyOn(Date, 'now');
    try {
      clock.mockReturnValue(now);
      await refreshActiveProgress();
      clock.mockReturnValue(now + 1000);
      await refreshActiveProgress();
      expect(mockGrade).toHaveBeenCalledTimes(1);
      clock.mockReturnValue(now + 3000);
      await refreshActiveProgress();
      expect(mockGrade).toHaveBeenCalledTimes(2);
    } finally { clock.mockRestore(); mockLasts = Infinity; }
  });
});

describe('kept across starts', () => {
  const now = Date.now();
  beforeEach(() => {
    localStorage.clear();
    mockRider = { id: 'r1' };
    mockSummaries = [ride('k1', now - 3 * DAY), ride('k2', now - 2 * DAY)];
    mockJoined = [v2('seg', now - 10 * DAY, 'segment')];
    mockEarned = [];
  });
  afterAll(() => { mockRider = null; });

  test('the same rides, challenges and rider after a start: no file read, no grading', async () => {
    mockKey = '20:1:r';
    const first = await refreshActiveProgress();
    expect(mockGrade).toHaveBeenCalledTimes(1);
    mockRideFile.mockClear();
    mockKey = '0:0:r'; // a new start: what was kept in memory is gone
    const again = await refreshActiveProgress();
    expect(mockGrade).toHaveBeenCalledTimes(1);
    expect(mockRideFile).not.toHaveBeenCalled();
    expect(again).toEqual({ progress: first.progress, newlyEarned: [] });
  });

  test('graded again when a summary, the challenges, the medals or the rider changed', async () => {
    mockKey = '21:1:r';
    await refreshActiveProgress();
    mockSummaries = [ride('k1', now - 3 * DAY), { ...ride('k2', now - 2 * DAY), ftp: 280 }];
    mockKey = '21:2:r';
    await refreshActiveProgress();
    expect(mockGrade).toHaveBeenCalledTimes(2);
    mockJoined = [v2('seg', now - 10 * DAY, 'segment'), v1('c9', now - DAY)];
    mockKey = '21:3:r';
    await refreshActiveProgress();
    expect(mockGrade).toHaveBeenCalledTimes(3);
    mockEarned = [{ coordinate: 'seg', medal: 'gold' }];
    mockKey = '21:4:r';
    await refreshActiveProgress();
    expect(mockGrade).toHaveBeenCalledTimes(4);
    mockRider = { id: 'r2' };
    mockKey = '21:5:r';
    await refreshActiveProgress();
    expect(mockGrade).toHaveBeenCalledTimes(5);
  });

  test('kept when the workout library only got new ids (it does every start)', async () => {
    db.workouts = [{ id: 'a', name: 'Sweet spot', steps: [1] }];
    mockKey = '26:1:r';
    await refreshActiveProgress();
    db.workouts = [{ id: 'b', name: 'Sweet spot', steps: [1] }];
    mockKey = '26:2:r';
    await refreshActiveProgress();
    expect(mockGrade).toHaveBeenCalledTimes(1);
    db.workouts = [{ id: 'b', name: 'Sweet spot', steps: [2] }];
    mockKey = '26:3:r';
    await refreshActiveProgress();
    expect(mockGrade).toHaveBeenCalledTimes(2);
  });

  test('graded again when the plan changed (a ride linked to its workout)', async () => {
    mockKey = '23:1:r';
    await refreshActiveProgress();
    mockPlan = [{ id: 'p1', rideId: 'k2' }];
    mockKey = '23:2:r';
    await refreshActiveProgress();
    expect(mockGrade).toHaveBeenCalledTimes(2);
    mockPlan = [];
  });

  test('not kept when a joined challenge could not be graded (its segment not here yet)', async () => {
    mockGrade.mockImplementationOnce(async () => ({ newlyEarned: [], progress: {} }));
    mockKey = '24:1:r';
    await refreshActiveProgress();
    mockKey = '24:2:r';
    await refreshActiveProgress();
    expect(mockGrade).toHaveBeenCalledTimes(2);
  });

  test('kept with a file missing that will not be downloaded (a ride from before joining)', async () => {
    mockSummaries = [ride('k4', now - 20 * DAY), ride('k2', now - 2 * DAY)];
    mockRideFile.mockImplementationOnce(async () => null);
    mockKey = '25:1:r';
    await refreshActiveProgress();
    mockKey = '25:2:r';
    await refreshActiveProgress();
    expect(mockGrade).toHaveBeenCalledTimes(1);
  });

  test('not kept with a ride file missing (it may be downloaded), nor when the rides are not known', async () => {
    mockSummaries = [ride('k3', now - DAY)]; // not decoded before
    mockRideFile.mockImplementationOnce(async () => null);
    mockKey = '22:1:r';
    await refreshActiveProgress();
    mockKey = '22:2:r';
    await refreshActiveProgress();
    expect(mockGrade).toHaveBeenCalledTimes(2);
    mockKey = null;
    await refreshActiveProgress();
    await refreshActiveProgress();
    expect(mockGrade).toHaveBeenCalledTimes(4);
  });
});

test('loadEntriesForGrading: rides before `from` left out, rides without a start kept, newest first', async () => {
  const t0 = Date.UTC(2026, 0, 10);
  mockSummaries = [ride('f1', t0 - DAY), ride('f2', t0), ride('f3', t0 + DAY), { id: 'f4', day: '', sport: 'cycling' }];
  const ids = (await loadEntriesForGrading({ from: t0 })).map((e) => e.rideId);
  expect(ids).toEqual(['f3', 'f2', 'f4']);
  expect(readIds()).not.toContain('f1');
  expect((await loadEntriesForGrading({})).map((e) => e.rideId)).toEqual(['f3', 'f2', 'f1', 'f4']);
  expect((await loadEntriesForGrading({ from: t0, maxRides: 1 })).map((e) => e.rideId)).toEqual(['f3']);
});

describe('gradingFrom', () => {
  const j = Date.UTC(2026, 5, 1);
  test('a day before the earliest join of v1 and totals challenges', () => {
    expect(gradingFrom([v1('a', j), v2('b', j + 5 * DAY, 'totals', { kind: 'rolling', days: 7 })])).toBe(j - DAY);
    expect(gradingFrom([v2('b', j, 'totals')])).toBe(j - DAY);
  });
  test('dates: their first day when earlier rides in the window count, else the later of join and first day', () => {
    const from = Date.parse('2026-05-01T00:00:00');
    expect(gradingFrom([v2('b', j, 'totals', { kind: 'dates', from: '2026-05-01', to: '2026-07-01', countEarlierInWindow: true })])).toBe(from - DAY);
    expect(gradingFrom([v2('b', j, 'totals', { kind: 'dates', from: '2026-05-01', to: '2026-07-01' })])).toBe(j - DAY);
    expect(gradingFrom([v2('b', from - 9 * DAY, 'totals', { kind: 'dates', from: '2026-05-01', to: '2026-07-01' })])).toBe(from - DAY);
  });
  test('every ride when one could count or show any of them', () => {
    expect(gradingFrom([v1('a', j), v2('s', j, 'segment')])).toBe(0);
    expect(gradingFrom([v1('a', j), v2('w', j, 'best_effort')])).toBe(0);
    expect(gradingFrom([v2('r', j, 'totals', { kind: 'rolling', days: 7, countEarlierInWindow: true })])).toBe(0);
    expect(gradingFrom([v1('a', null)])).toBe(0);
    expect(gradingFrom([])).toBe(0);
  });
  test('quests are graded from medals: no bound of their own', () => {
    expect(gradingFrom([v2('q', 1, 'quest'), v1('a', j)])).toBe(j - DAY);
  });
});
