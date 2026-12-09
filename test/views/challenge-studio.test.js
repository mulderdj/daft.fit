/**
 * @jest-environment jsdom
 */
const mockDryRun = jest.fn();
const mockPublishStudio = jest.fn();
const mockCompletedBy = jest.fn();
const mockClaimFor = jest.fn();

jest.mock('../../src/views/challenge-actions.js', () => ({
  dryRunDraft: (...args) => mockDryRun(...args),
  publishStudioChallenge: (...args) => mockPublishStudio(...args),
  completedBy: (...args) => mockCompletedBy(...args),
  claimFor: (...args) => mockClaimFor(...args),
  publishChallenge: jest.fn(),
  publishEarnedAward: jest.fn(),
  refreshActiveProgress: jest.fn(async () => ({ newlyEarned: [], progress: {} })),
  verifyPost: jest.fn(),
}));

import { finalizeEvent, generateSecretKey } from 'nostr-tools/pure';
import { buildChallengeV2Template } from '../../src/daft-protocol/challenges.js';
import { setLocale } from '../../src/i18n/index.js';
import '../../src/views/challenge-studio.js';
import '../../src/views/challenge-check.js';

const tick = () => new Promise((r) => setTimeout(r, 0));
const EMOJI_RE = /\p{Extended_Pictographic}/u;
const JARGON_RE = /\b(npub|pubkey|NIP-\d+|SHA-256|LTHR|Blossom)\b/i;

describe('<challenge-studio> and <challenge-check>', () => {
  beforeEach(() => {
    setLocale('en');
    document.body.innerHTML = '';
    mockDryRun.mockReset();
    mockPublishStudio.mockReset();
    mockCompletedBy.mockReset();
    mockClaimFor.mockReset();
  });

  test('4-step Totals authoring, dry-run calibration, QR render, and zero jargon/emoji in en, fr, nl', async () => {
    const sk = generateSecretKey();
    const signedEv = finalizeEvent(buildChallengeV2Template({
      id: '1122334455667788',
      title: 'Spring Base',
      sport: 'cycling',
      spec: {
        v: 2,
        gv: 2,
        block: { kind: 'totals', metric: 'distance_m', medals: { bronze: 100_000, silver: 250_000, gold: 500_000 } },
      },
    }, 1_765_300_000), sk);

    mockDryRun.mockResolvedValue({
      kind: 'totals',
      totalChecked: 8,
      passed: true,
      medal: 'silver',
      value: 280_000,
      qualifyingSessions: 6,
    });
    mockPublishStudio.mockResolvedValue({
      state: 'published',
      challenge: {
        issuer: signedEv.pubkey,
        d: 'daft.fit:challenge:1122334455667788',
        coordinate: `30009:${signedEv.pubkey}:daft.fit:challenge:1122334455667788`,
        rules: { id: '1122334455667788', title: 'Spring Base', tier: 'gold', sport: 'cycling' },
        version: 2,
        graderVersion: 2,
        event: signedEv,
      },
    });

    const el = document.createElement('challenge-studio');
    document.body.append(el);

    for (const lang of ['en', 'fr', 'nl']) {
      setLocale(lang);
      expect(EMOJI_RE.test(el.textContent)).toBe(false);
      expect(JARGON_RE.test(el.textContent)).toBe(false);
    }
    setLocale('en');

    // Step 1 -> pick Totals
    el.querySelector('[data-cs="pick-block"][data-arg="totals"]').click();
    expect(el.querySelector('[data-cs-form="step2"]')).not.toBeNull();
    expect(JARGON_RE.test(el.textContent)).toBe(false);

    // Step 2 -> submit to Step 3 (triggers automatic dry-run)
    el.querySelector('[data-cs-form="step2"]').dispatchEvent(new Event('submit', { bubbles: true, cancelable: true }));
    await tick(); await tick();
    expect(mockDryRun).toHaveBeenCalledTimes(1);
    expect(el.textContent).toContain('Silver');
    expect(el.textContent).toContain('280 km');

    // Step 3 -> fill name and advance to Step 4
    const nameInput = el.querySelector('input[name="title"]');
    nameInput.value = 'Spring Base';
    nameInput.dispatchEvent(new Event('input', { bubbles: true }));
    el.querySelector('[data-cs-form="step3"]').dispatchEvent(new Event('submit', { bubbles: true, cancelable: true }));
    expect(el.querySelector('[data-cs-form="step4"]')).not.toBeNull();

    // Step 4 -> publish -> renders offline Invite QR
    el.querySelector('[data-cs-form="step4"]').dispatchEvent(new Event('submit', { bubbles: true, cancelable: true }));
    await tick(); await tick();
    expect(mockPublishStudio).toHaveBeenCalledTimes(1);
    expect(el.querySelector('.ch-qr svg')).not.toBeNull();
    expect(el.textContent).toContain('Offline Invite QR');
  });

  test('<challenge-check> shows local unpublished medal vs explicit Publish award confirmation', async () => {
    mockCompletedBy.mockResolvedValue([{
      challenge: {
        coordinate: '30009:aa:daft.fit:challenge:1122334455667788',
        rules: { title: 'Alpe Climb', tier: 'gold' },
        spec: { block: { kind: 'segment' } },
      },
      medal: 'silver',
      upgradedFrom: 'bronze',
      graded: { proof: { segment_time_s: 738 } },
      claimed: false,
    }]);
    mockClaimFor.mockResolvedValue('claimed');

    const el = document.createElement('challenge-check');
    el.setAttribute('ride', 'ride-42');
    document.body.append(el);
    await tick(); await tick();

    expect(el.textContent).toContain('Upgraded from Bronze to Silver');
    expect(el.textContent).toContain('12:18');
    const btn = el.querySelector('[data-claim]');
    expect(btn.textContent).toBe('Publish award');
  });
});
