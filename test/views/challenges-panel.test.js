/**
 * @jest-environment jsdom
 */
// Slice 2: the Athlete Hub's tabs, the kept Trophy Case pick, member names
// instead of codes, and a quest's stage map.
const mockME = 'a'.repeat(64);
const mockFRIEND = 'b'.repeat(64);
const mockCLUB = 'c'.repeat(64);
const mockCoord = (n) => `30009:${mockCLUB}:daft.fit:challenge:${String(n).repeat(16)}`;
let mockPick = [];
let mockDefs = [];
const mockWithdraw = jest.fn(async () => 'withdrawn');
const mockForget = jest.fn(async () => {});
const mockSetPick = jest.fn((ids) => { mockPick = ids; return ids; });
const mockAward = {
  id: 'e'.repeat(64), issuer: mockCLUB, athlete: mockME, coordinate: mockCoord(1), trust: 'curated', createdAt: 1,
  proof: { v: 2, gv: 2, medal: 'gold', fit_sha256_prefix: 'abcdefabcdef', completed_at: '2026-12-01T10:00:00Z', duration_s: 600, compliance_pct: 96, cardiac_drift_pct: null, min_w_bal_pct: null },
  witnesses: [{ pubkey: mockFRIEND, sig: 'x' }],
  challenge: { coordinate: mockCoord(1), rules: { title: 'Sweet spot', tier: 'gold' }, spec: { block: { kind: 'workout' } } },
};
const mockStage = (n, title) => ({ coordinate: mockCoord(n), rules: { title, tier: 'gold' }, version: 2, spec: { v: 2, gv: 2, block: { kind: 'workout', medals: { gold: 90 } } } });
const mockQuestDef = { coordinate: mockCoord(3), rules: { title: 'Two stages', tier: 'gold', sport: 'cycling' }, version: 2, event: {}, spec: { v: 2, gv: 2, block: { kind: 'quest', mode: 'ordered', parts: [mockCoord(1), mockCoord(2)], medalRule: 'lowest' } } };

jest.mock('../../src/daft-backend/index.js', () => ({
  challenges: {
    joinedChallenges: () => [{ challenge: mockQuestDef, joinedAt: 0 }],
    earned: () => [],
    awards: () => [mockAward],
    trophySelection: () => mockPick,
    setTrophySelection: (ids) => mockSetPick(ids),
    questStages: () => [{ quest: mockQuestDef, parts: [{ coordinate: mockCoord(1), challenge: mockStage(1, 'Stage one'), medal: 'silver' }, { coordinate: mockCoord(2), challenge: mockStage(2, 'Stage two'), medal: null }], next: [{ coordinate: mockCoord(2) }], medal: null }],
    definitions: () => mockDefs,
    openInvite: () => null,
  },
  clubs: { list: () => [], nameOf: () => '', isClub: () => true },
  shareCircles: {
    list: () => [], may: () => false, get: () => null,
    rides: () => [{ author: mockFRIEND, by: 'Sam', createdAt: 5 }],
    notes: () => [],
  },
  witnessing: {},
  daftBackend: { identity: { publicKey: () => mockME } },
}));
jest.mock('../../src/views/challenge-actions.js', () => ({
  publishChallenge: jest.fn(), publishEarnedAward: jest.fn(), verifyPost: jest.fn(),
  refreshActiveProgress: jest.fn(async () => ({ newlyEarned: [], progress: {} })),
  dryRunDraft: jest.fn(), publishStudioChallenge: jest.fn(), completedBy: jest.fn(), claimFor: jest.fn(),
  withdrawChallenge: (...a) => mockWithdraw(...a), forgetChallenge: (...a) => mockForget(...a),
}));

import { setLocale } from '../../src/i18n/index.js';
import { xf } from '../../src/functions.js';
import '../../src/views/challenges-panel.js';

const tab = (el, k) => el.querySelector(`[data-ch="tab"][data-arg="${k}"]`);

describe('<challenges-panel> Athlete Hub', () => {
  beforeEach(() => { setLocale('en'); document.body.innerHTML = ''; mockPick = []; mockSetPick.mockClear(); });

  test('your own challenge can be withdrawn after a yes; someone else\'s can be removed from this device', async () => {
    const mine = { ...mockStage(7, 'My climb'), issuer: mockME, coordinate: `30009:${mockME}:daft.fit:challenge:${'7'.repeat(16)}`, event: {} };
    const theirs = { ...mockStage(8, 'Club loop'), issuer: mockCLUB, event: {} };
    mockDefs = [mine, theirs];
    const el = document.createElement('challenges-panel');
    el.setAttribute('section', 'challenges');
    document.body.append(el);
    tab(el, 'join').click();
    const ask = el.querySelector(`[data-ch="withdraw-ask"][data-arg="${mine.coordinate}"]`);
    expect(el.querySelector(`[data-ch="withdraw-ask"][data-arg="${theirs.coordinate}"]`)).toBeNull();
    ask.click();
    expect(el.textContent).toContain('Members keep the medals they earned.');
    el.querySelector('[data-ch="withdraw-no"]').click();
    expect(el.querySelector('[data-ch="withdraw"]')).toBeNull();
    expect(mockWithdraw).not.toHaveBeenCalled();
    el.querySelector(`[data-ch="withdraw-ask"][data-arg="${mine.coordinate}"]`).click();
    el.querySelector('[data-ch="withdraw"]').click();
    await new Promise((r) => setTimeout(r, 0));
    expect(mockWithdraw).toHaveBeenCalledWith(mine.coordinate);
    el.querySelector(`[data-ch="forget"][data-arg="${theirs.coordinate}"]`).click();
    expect(mockForget).toHaveBeenCalledWith(theirs.coordinate);
    mockDefs = [];
  });

  test('every kept challenge, joined or not, opens its details from the list', () => {
    const theirs = { ...mockStage(8, 'Club loop'), issuer: mockCLUB, event: { kind: 30009 } };
    mockDefs = [theirs];
    const el = document.createElement('challenges-panel');
    el.setAttribute('section', 'challenges');
    document.body.append(el);
    tab(el, 'join').click();
    const btn = el.querySelector(`[data-ch="details"][data-arg="${theirs.coordinate}"]`);
    expect(btn.getAttribute('aria-expanded')).toBe('false');
    btn.click();
    expect(el.querySelector('challenge-details')).not.toBeNull();
    el.querySelector(`[data-ch="details"][data-arg="${theirs.coordinate}"]`).click();
    expect(el.querySelector('challenge-details')).toBeNull();
    mockDefs = [];
  });

  test('three tabs; Active shows the quest mockStage map', () => {
    const el = document.createElement('challenges-panel');
    el.setAttribute('section', 'challenges');
    document.body.append(el);
    expect([...el.querySelectorAll('[role="tab"]')].map((b) => b.textContent)).toEqual(['Active', 'Trophies', 'Organisers & join']);
    expect(tab(el, 'active').getAttribute('aria-selected')).toBe('true');
    const stages = [...el.querySelectorAll('.ch-stages li')];
    expect(stages.map((li) => li.className)).toEqual(['is-done', 'is-next']);
    expect(stages[1].textContent).toContain('Ride next');
  });

  test('Trophies: the pick is kept, and witnesses show by name', () => {
    const el = document.createElement('challenges-panel');
    el.setAttribute('section', 'challenges');
    document.body.append(el);
    tab(el, 'trophies').click();
    expect(tab(el, 'trophies').getAttribute('aria-selected')).toBe('true');
    const pick = el.querySelector('[data-ch-pick]');
    pick.checked = true;
    pick.dispatchEvent(new Event('change', { bubbles: true }));
    expect(mockSetPick).toHaveBeenLastCalledWith([mockAward.id]);
    el.remove();
    const again = document.createElement('challenges-panel');
    again.setAttribute('section', 'challenges');
    document.body.append(again);
    tab(again, 'trophies').click();
    expect(again.querySelector('[data-ch-pick]').checked).toBe(true);
    expect(again.textContent).toContain('Sam');
    expect(again.textContent).not.toContain(mockFRIEND.slice(0, 8));
  });
});

describe('<challenges-panel> camera lifecycle', () => {
  afterEach(() => {
    Object.defineProperty(document, 'hidden', { value: false, configurable: true });
    document.body.innerHTML = '';
  });

  test('visibilitychange (hidden) and db:page stop camera tracks, clear scan timer, and detach video', async () => {
    const track = { stop: jest.fn() };
    Object.defineProperty(navigator, 'mediaDevices', {
      value: { getUserMedia: jest.fn(async () => ({ getTracks: () => [track] })) },
      configurable: true,
    });
    HTMLMediaElement.prototype.play = () => Promise.resolve();
    const el = document.createElement('challenges-panel');
    el.setAttribute('section', 'challenges');
    document.body.append(el);
    tab(el, 'join').click();

    await el.startScan();
    const video = el.querySelector('video.ch-scan');
    expect(video).not.toBeNull();
    expect(video.srcObject).not.toBeNull();
    expect(el._scanTimer).not.toBeNull();

    Object.defineProperty(document, 'hidden', { value: true, configurable: true });
    document.dispatchEvent(new Event('visibilitychange'));
    expect(track.stop).toHaveBeenCalledTimes(1);
    expect(video.srcObject).toBeNull();
    expect(el._scanTimer).toBeNull();
    expect(el._scanning).toBe(false);

    // Second scan stopped by db:page navigation
    Object.defineProperty(document, 'hidden', { value: false, configurable: true });
    const track2 = { stop: jest.fn() };
    Object.defineProperty(navigator, 'mediaDevices', {
      value: { getUserMedia: jest.fn(async () => ({ getTracks: () => [track2] })) },
      configurable: true,
    });
    await el.startScan();
    expect(el._scanning).toBe(true);
    xf.dispatch('db:page', 'training');
    expect(track2.stop).toHaveBeenCalledTimes(1);
    expect(el._scanning).toBe(false);
    expect(el._scanTimer).toBeNull();
  });
});
