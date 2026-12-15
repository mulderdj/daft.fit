/**
 * @jest-environment jsdom
 */
// A one-ride challenge's own efforts: a trend, each effort against the best, a scan of earlier rides.
let mockEfforts = null;
const mockFind = jest.fn(async (coordinate, { onProgress }) => { onProgress(1, 2); return 3; });
const mockOpen = jest.fn();
jest.mock('../../src/daft-backend/index.js', () => ({
  challenges: { efforts: () => mockEfforts },
  shareCircles: {},
  daftBackend: {},
}));
jest.mock('../../src/views/challenge-actions.js', () => ({ findEarlierEfforts: (...a) => mockFind(...a) }));
jest.mock('../../src/views/analysis/open-ride.js', () => ({ openRide: (...a) => mockOpen(...a) }));

import { setLocale } from '../../src/i18n/index.js';
import '../../src/views/challenge-efforts.js';

const show = () => {
  const el = document.createElement('challenge-efforts');
  el.dataset.coordinate = 'coord';
  document.body.append(el);
  return el;
};

beforeEach(() => { document.body.innerHTML = ''; setLocale('en'); });

test('segment efforts: times newest first, the gap to the best, the best marked on the trend and in the list', () => {
  const best = { rideId: 'b', start: Date.UTC(2026, 5, 1), value: 340.2 };
  mockEfforts = {
    kind: 'segment', lowerIsBetter: true, best,
    list: [{ rideId: 'c', start: Date.UTC(2026, 8, 1), value: 352.4 }, best, { rideId: 'a', start: Date.UTC(2026, 1, 1), value: 380 }],
  };
  const el = show();
  expect(el.querySelector('h5').textContent).toBe('Your efforts');
  const rows = [...el.querySelectorAll('.ch-eff__row')].map((b) => [b.dataset.ride, b.querySelector('.ch-eff__value').textContent, b.children[2].textContent.trim()]);
  expect(rows).toEqual([['c', '5:52.4', '+0:12.2 on your best'], ['b', '5:40.2', 'Personal best'], ['a', '6:20', '+0:39.8 on your best']]);
  expect(el.querySelectorAll('.ch-eff__trend circle')).toHaveLength(3);
  expect(el.querySelectorAll('.ch-eff__dot--best')).toHaveLength(1);
  el.querySelector('[data-ride="a"]').click();
  expect(mockOpen).toHaveBeenCalledWith('a', 'you');
});

test('higher is better: the gap is below the best', () => {
  const best = { rideId: 'b', start: 2, value: 300 };
  mockEfforts = { kind: 'best_effort', metric: 'power_w', lowerIsBetter: false, best, list: [{ rideId: 'a', start: 3, value: 280 }, best] };
  const el = show();
  expect(el.querySelector('[data-ride="a"]').textContent).toContain('−20 W on your best');
});

test('empty, then a scan with its progress; nothing for other kinds', async () => {
  mockEfforts = { kind: 'segment', lowerIsBetter: true, best: null, list: [] };
  const el = show();
  expect(el.textContent).toContain('No efforts yet');
  expect(el.querySelector('svg')).toBeNull();
  el.querySelector('[data-eff="scan"]').click();
  expect(el.querySelector('[data-eff="scan"]').disabled).toBe(true);
  await new Promise((r) => setTimeout(r, 0));
  expect(mockFind.mock.calls[0][0]).toBe('coord');
  expect(el.querySelector('[data-eff-status]').textContent).toBe('Done. Rides with an effort: 3');
  expect(el.querySelector('[data-eff="scan"]').disabled).toBe(false);

  mockEfforts = null;
  expect(show().innerHTML).toBe('');
});

test('a gap too small to show reads as equal to the best', () => {
  const best = { rideId: 'b', start: 2, value: 300.4 };
  mockEfforts = { kind: 'best_effort', metric: 'power_w', lowerIsBetter: false, best, list: [{ rideId: 'a', start: 3, value: 300.2 }, best] };
  const el = show();
  expect(el.querySelector('[data-ride="a"]').textContent).toContain('Equal to your best');
  expect(el.querySelector('[data-ride="a"]').textContent).not.toContain('on your best');
});
