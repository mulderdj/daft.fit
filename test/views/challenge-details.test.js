/**
 * @jest-environment jsdom
 */
// A challenge's details: what it asks, when and where, limits, and its segment, workout or stages.
const mockDefinition = jest.fn(() => null);
jest.mock('../../src/daft-backend/index.js', () => ({
  challenges: { assetsOf: async () => ({}), definition: (...a) => mockDefinition(...a) },
  shareCircles: {}, daftBackend: {},
}));

import { sha256 } from '@noble/hashes/sha2.js';
import { bytesToHex } from '@noble/hashes/utils.js';
import { shareCircles } from '../../src/daft-backend/index.js';
import { finalizeEvent, generateSecretKey } from 'nostr-tools/pure';
import { buildChallengeV2Template, parseChallenge, encodePolyline } from '../../src/daft-protocol/challenges.js';
import { setLocale } from '../../src/i18n/index.js';
import '../../src/views/challenge-details.js';

const sk = generateSecretKey();
const sign = (input) => finalizeEvent(buildChallengeV2Template(input, 1_796_000_000), sk);
const tick = () => new Promise((r) => setTimeout(r, 0));
const line = encodePolyline(Array.from({ length: 11 }, (_, i) => ({ lat: 45.2 + i * 0.001, lon: 5.7 })));
const segment = sign({
  id: '1234567890abcdef', title: 'Col du test', description: 'Up the hairpins.', sport: 'cycling',
  spec: {
    v: 2, gv: 2, env: 'outdoor', window: { kind: 'dates', from: '2026-12-01', to: '2026-12-31' }, limits: { maxAvgHrBpm: 160 },
    block: { kind: 'segment', polyline: line, lengthM: 1110, startBearingDeg: 0, finishBearingDeg: 0, gateM: 25, corridorM: 40, minCoveragePct: 90,
      elevation: [200, 220, 240, 238, 260, 300], medals: { bronze: 600, silver: 480, gold: 360 } },
  },
});

const show = async (ev, by = 'Anna') => {
  const el = document.createElement('challenge-details');
  el.dataset.event = JSON.stringify(ev);
  el.dataset.by = by;
  document.body.append(el);
  await tick(); await tick();
  return el;
};

beforeEach(() => { document.body.innerHTML = ''; setLocale('en'); });

test('a segment: map, elevation profile, medals as times, dates, place, limits, climb and organiser', async () => {
  const el = await show(segment);
  expect(el.querySelector('route-map[data-det-map]')).not.toBeNull();
  expect(el.querySelector('svg.elev-svg')).not.toBeNull();
  const text = el.textContent.replace(/\s+/g, ' ');
  expect(text).toContain('Up the hairpins.');
  expect(text).toContain('Bronze 10:00 · Silver 8:00 · Gold 6:00');
  expect(text).toContain('2026-12-01 to 2026-12-31');
  expect(text).toContain('Outdoor only');
  expect(text).toContain('Maximum average heart rate (bpm): 160');
  expect(text).toContain('Climb100 m');
  expect(text).toContain('OrganiserAnna');
});

test('a quest lists its stages by name; a broken definition shows nothing; fr and nl have no raw keys', async () => {
  mockDefinition.mockImplementation((p) => (p.endsWith('aaaaaaaaaaaaaaaa') ? { rules: { title: 'Stage one' } } : null));
  const pk = parseChallenge(segment).issuer;
  const quest = sign({ id: 'fedcba0987654321', title: 'Two stages', sport: 'cycling', spec: { v: 2, gv: 2, block: { kind: 'quest', mode: 'ordered', medalRule: 'lowest',
    parts: [`30009:${pk}:daft.fit:challenge:aaaaaaaaaaaaaaaa`, `30009:${pk}:daft.fit:challenge:bbbbbbbbbbbbbbbb`] } } });
  const el = await show(quest);
  expect([...el.querySelectorAll('.ch-stages li')].map((li) => li.textContent.trim())).toEqual(['Stage one', 'A challenge you don’t have yet']);
  expect((await show({ ...segment, sig: '0'.repeat(128) })).innerHTML).toBe('');
  for (const lang of ['fr', 'nl']) {
    setLocale(lang);
    const t = (await show(segment)).textContent;
    expect(t).not.toMatch(/ch\.(det|studio|tier)\./);
  }
});

test('a segment kept only in the circle\'s encrypted file is drawn before joining, and only when it matches', async () => {
  const bytes = new TextEncoder().encode(line);
  const inFile = sign({
    id: 'abcdefabcdefabcd', title: 'Long climb', sport: 'cycling', blob: { sha256: bytesToHex(sha256(bytes)), kind: 'segment' },
    spec: { v: 2, gv: 2, block: { kind: 'segment', lengthM: 1110, startBearingDeg: 0, finishBearingDeg: 0, gateM: 25, corridorM: 40, minCoveragePct: 90,
      medals: { bronze: 600 } } },
  });
  const showWith = async (file) => {
    shareCircles.fetchFile = jest.fn(async () => file);
    const el = document.createElement('challenge-details');
    el.dataset.event = JSON.stringify(inFile);
    el.dataset.asset = JSON.stringify({ sha256: 'f'.repeat(64), key: 'k' });
    document.body.append(el);
    for (let i = 0; i < 4; i++) await tick();
    return el;
  };
  expect((await showWith(bytes)).querySelector('route-map[data-det-map]')).not.toBeNull();
  expect(shareCircles.fetchFile).toHaveBeenCalledWith({ sha256: 'f'.repeat(64), key: 'k' });
  document.body.innerHTML = '';
  expect((await showWith(new TextEncoder().encode('tampered'))).querySelector('route-map[data-det-map]')).toBeNull();
});
