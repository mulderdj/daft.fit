/**
 * @jest-environment jsdom
 */
// The leaderboard inside a circle: its members' published medals, by the names they post under.
const mockA = 'a'.repeat(64), mockB = 'b'.repeat(64), mockGone = 'c'.repeat(64);
const mockStandings = jest.fn(async () => [
  { athlete: mockB, medal: 'gold', value: 340.2, at: '2026-12-02T10:00:00Z', witnesses: 1 },
  { athlete: mockA, medal: 'silver', value: 452.5, at: '2026-12-01T10:00:00Z', witnesses: 0 },
]);
jest.mock('../../src/daft-backend/index.js', () => ({
  challenges: { standings: (...a) => mockStandings(...a), assetsOf: async () => ({}), definition: () => null },
  shareCircles: {
    get: () => ({ members: [{ pubkey: mockA, status: 'member' }, { pubkey: mockB, status: 'member' }, { pubkey: mockGone, status: 'left' }] }),
    rides: () => [{ author: mockA, circle: 'c1', by: 'Anna', createdAt: 2 }],
    notes: () => [{ author: mockB, circle: 'c1', by: 'Bram', createdAt: 1 }, { author: mockB, circle: 'other', by: 'B. elsewhere', createdAt: 9 }],
  },
  daftBackend: {},
}));

import { finalizeEvent, generateSecretKey } from 'nostr-tools/pure';
import { buildChallengeV2Template } from '../../src/daft-protocol/challenges.js';
import { setLocale } from '../../src/i18n/index.js';
import '../../src/views/challenge-standings.js';

const ev = finalizeEvent(buildChallengeV2Template({ id: '4'.repeat(16), title: 'Col', sport: 'cycling', spec: { v: 2, gv: 2,
  block: { kind: 'segment', polyline: '_p~iF~ps|U_ulLnnqC_mqNvxq`@', lengthM: 1200, startBearingDeg: 10, finishBearingDeg: 20, gateM: 25, corridorM: 40, minCoveragePct: 90, medals: { gold: 360 } } } }, 1_796_000_000), generateSecretKey());

test('ranked rows with the circle names and segment times; only current members are asked for', async () => {
  setLocale('en');
  const el = document.createElement('challenge-standings');
  el.dataset.circle = 'c1';
  el.dataset.event = JSON.stringify(ev);
  document.body.append(el);
  await new Promise((r) => setTimeout(r, 0));
  expect(mockStandings.mock.calls[0][1]).toEqual([mockA, mockB]);
  const rows = [...el.querySelectorAll('.ch-board li')].map((li) => [...li.children].map((x) => x.textContent.trim()));
  expect(rows).toEqual([['1', 'Bram', 'Gold', '5:40.2'], ['2', 'Anna', 'Silver', '7:32.5']]);
  expect(el.textContent).toContain('Only medals members chose to publish');
});

test('on the feed tile: the first rows only, without the note, and nothing while nobody has a medal', async () => {
  setLocale('en');
  const show = async () => {
    const el = document.createElement('challenge-standings');
    el.dataset.circle = 'c1';
    el.dataset.top = '1';
    el.dataset.event = JSON.stringify(ev);
    document.body.append(el);
    await new Promise((r) => setTimeout(r, 0));
    return el;
  };
  const el = await show();
  expect([...el.querySelectorAll('.ch-board li')].map((li) => li.children[1].textContent)).toEqual(['Bram']);
  expect(el.textContent).not.toContain('Only medals members chose to publish');
  mockStandings.mockResolvedValueOnce([]);
  expect((await show()).innerHTML).toBe('');
});
