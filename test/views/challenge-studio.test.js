/**
 * @jest-environment jsdom
 */
const mockDryRun = jest.fn();
const mockPublishStudio = jest.fn();
const mockEditStudio = jest.fn();
const mockCompletedBy = jest.fn();
const mockClaimFor = jest.fn();

jest.mock('../../src/views/challenge-actions.js', () => ({
  dryRunDraft: (...args) => mockDryRun(...args),
  publishStudioChallenge: (...args) => mockPublishStudio(...args),
  editStudioChallenge: (...args) => mockEditStudio(...args),
  completedBy: (...args) => mockCompletedBy(...args),
  claimFor: (...args) => mockClaimFor(...args),
  publishChallenge: jest.fn(),
  publishEarnedAward: jest.fn(),
  refreshActiveProgress: jest.fn(async () => ({ newlyEarned: [], progress: {} })),
  verifyPost: jest.fn(),
  cropCandidates: (...args) => mockCropCandidates(...args),
  activityTrack: (...args) => mockActivityTrack(...args),
  segmentRides: (...args) => mockSegmentRides(...args),
}));
const mockCropCandidates = jest.fn(async () => []);
const mockActivityTrack = jest.fn(async () => []);
const mockSegmentRides = jest.fn(async () => []);

import { finalizeEvent, generateSecretKey } from 'nostr-tools/pure';
import { buildChallengeV2Template, encodePolyline, parseChallenge } from '../../src/daft-protocol/challenges.js';
import { setLocale } from '../../src/i18n/index.js';
import { stepsFromWorkout, v2GoalsText, stateFromChallenge, outOfWorm } from '../../src/views/challenge-studio.js';
import { trackOf } from '../../src/daft-backend/segment-crop.js';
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

    // a ride below the rider's best says so (never "upgraded from Bronze to Bronze")
    mockCompletedBy.mockResolvedValue([{
      challenge: { coordinate: '30009:aa:daft.fit:challenge:1122334455667788', rules: { title: 'Alpe Climb', tier: 'gold' }, spec: { block: { kind: 'segment' } } },
      medal: 'bronze', upgradedFrom: null, best: 'silver', graded: { proof: { segment_time_s: 800 } }, claimed: false,
    }]);
    const other = document.createElement('challenge-check');
    other.setAttribute('ride', 'ride-43');
    document.body.append(other);
    await tick(); await tick();
    expect(other.textContent).toContain('Bronze on this ride · your best is Silver');
    expect(other.textContent).not.toContain('Upgraded');
    const btn = el.querySelector('[data-claim]');
    expect(btn.textContent).toBe('Publish award');
  });

  const submitStep2 = async (el) => {
    el.querySelector('[data-cs-form="step2"]').dispatchEvent(new Event('submit', { bubbles: true, cancelable: true }));
    await tick(); await tick();
  };
  const change = (el, name, value) => {
    const input = el.querySelector(`[name="${name}"]`);
    input.value = value;
    input.dispatchEvent(new Event(input.tagName === 'SELECT' ? 'change' : 'input', { bubbles: true }));
  };

  test('workout files become challenge steps: FTP share or watts, ramps kept as from/to', () => {
    const pct = stepsFromWorkout({ intervals: [
      { duration: 300, steps: [{ duration: 150, power: 0.5 }, { duration: 150, power: 0.75 }] },
      { duration: 60, steps: [{ duration: 60, power: 1.2 }] },
      { duration: 2, steps: [{ duration: 2, power: 0.5 }] },
    ] });
    expect(pct.scale).toBe('personal');
    expect(pct.steps).toEqual([{ d: 300, from: 50, to: 75 }, { d: 62, from: 120 }]);
    const w = stepsFromWorkout({ intervals: [{ duration: 600, steps: [{ duration: 600, power: 250 }] }] });
    expect(w).toEqual({ scale: 'absolute', steps: [{ d: 600, from: 250, unit: 'w' }] });
    expect(() => stepsFromWorkout({ intervals: [{ duration: 60, steps: [] }] })).toThrow();
    // a run's workout: shares of threshold pace; in watts it has no pace
    expect(stepsFromWorkout({ intervals: [{ duration: 300, steps: [{ duration: 300, power: 1.05 }] }] }, { pace: true }).steps).toEqual([{ d: 300, from: 105 }]);
    expect(() => stepsFromWorkout({ intervals: [{ duration: 300, steps: [{ duration: 300, power: 300 }] }] }, { pace: true })).toThrow();
  });

  test('a segment cropped from an activity: pick it, move start and finish, the figures follow', async () => {
    // 3 km due north at 5 m/s, climbing 100 m over the middle km
    const track = trackOf(Array.from({ length: 601 }, (_, t) => ({ t, lat: 45.2 + (t * 5) / 111_195, lon: 5.7, altitude: 200 + Math.max(0, Math.min(100, (t * 5 - 1000) / 10)) })));
    mockCropCandidates.mockResolvedValue([{ id: 'r1', name: 'Morning climb', day: '2026-12-01', km: 3, sport: 'cycling' }, { id: 'r2', name: 'Gym', day: '2026-11-30', km: 1, sport: 'cycling' }]);
    mockActivityTrack.mockImplementation(async (id) => (id === 'r1' ? track : []));
    const el = document.createElement('challenge-studio');
    document.body.append(el);
    el.querySelector('[data-cs="pick-block"][data-arg="segment"]').click();
    await tick();
    const pick = el.querySelector('select[name="cropFrom"]');
    expect([...pick.options].map((o) => o.textContent)).toContain('2026-12-01 · Morning climb · 3 km');

    pick.value = 'r2';
    pick.dispatchEvent(new Event('change', { bubbles: true }));
    await tick();
    expect(el.textContent).toContain('no GPS track');
    expect(el.buildSpec().error).toBeTruthy();

    const pick2 = el.querySelector('select[name="cropFrom"]');
    pick2.value = 'r1';
    pick2.dispatchEvent(new Event('change', { bubbles: true }));
    await tick();
    expect(el._s.title).toBe('Morning climb');
    const start = el.querySelector('input[name="cropStart"]');
    const end = el.querySelector('input[name="cropEnd"]');
    const map = el.querySelector('route-map.cs-map');
    expect(map).not.toBeNull();
    start.value = '1000';
    start.dispatchEvent(new Event('input', { bubbles: true }));
    end.value = '2000';
    end.dispatchEvent(new Event('input', { bubbles: true }));
    expect(el.querySelector('input[name="cropStart"]')).toBe(start);   // not redrawn: focus stays
    expect(el.querySelector('route-map.cs-map')).toBe(map);            // the map stays: no reload
    expect(el.querySelector('[data-cs-seg-figs] svg.elev-svg[aria-label="Elevation profile"]')).not.toBeNull();
    const info = el.querySelector('[data-cs-seg-preview]').textContent;
    expect(info).toMatch(/(0\.99|1\.0\d) km · (9[89]|10[01]) m climb · 3:(19|2\d) on this activity/);   // fixes fall either side of the marks
    const block = el.buildSpec().spec.block;
    expect(block.kind).toBe('segment');
    expect(Math.abs(block.lengthM - 1000)).toBeLessThan(20);
    // the start cannot pass the finish
    start.value = '2500';
    start.dispatchEvent(new Event('input', { bubbles: true }));
    expect(Number(end.value)).toBeGreaterThanOrEqual(2550);
  });

  test('an uploaded .gpx with altitude carries its elevation profile; one without has none', async () => {
    const gpx = (ele) => `<?xml version="1.0"?><gpx version="1.1"><trk><name>Hill</name><trkseg>${Array.from({ length: 41 }, (_, i) =>
      `<trkpt lat="${45.2 + (i * 25) / 111_195}" lon="5.7">${ele ? `<ele>${200 + i * 2}</ele>` : ''}</trkpt>`).join('')}</trkseg></trk></gpx>`;
    const upload = async (text) => {
      document.body.innerHTML = '';
      const el = document.createElement('challenge-studio');
      document.body.append(el);
      el.querySelector('[data-cs="pick-block"][data-arg="segment"]').click();
      await tick();
      const input = el.querySelector('input[name="segmentFile"]');
      const file = new File([text], 'hill.gpx', { type: 'application/gpx+xml' });
      if (!file.text) file.text = async () => text;
      Object.defineProperty(input, 'files', { value: [file] });
      input.dispatchEvent(new Event('change', { bubbles: true }));
      for (let i = 0; i < 4; i++) await tick();
      return el;
    };
    const withEle = await upload(gpx(true));
    expect(withEle.querySelector('[data-cs-seg-figs] svg.elev-svg')).not.toBeNull();
    const e = withEle.buildSpec().spec.block.elevation;
    expect(e[0]).toBe(200);
    expect(e.at(-1)).toBe(280);
    const flat = await upload(gpx(false));
    expect(flat.querySelector('[data-cs-seg-figs] svg.elev-svg')).toBeNull();
    expect(flat.buildSpec().spec.block.elevation).toBeUndefined();
  });

  test('a running workout becomes pace targets; running bests say treadmill and trail runs do not count', () => {
    const el = document.createElement('challenge-studio');
    document.body.append(el);
    el.querySelector('[data-cs="pick-block"][data-arg="workout"]').click();
    const running = el.querySelector('input[name="sport"][value="running"]');
    running.checked = true;
    running.dispatchEvent(new Event('change', { bubbles: true }));
    el._s.workout = { ...stepsFromWorkout({ intervals: [{ duration: 600, steps: [{ duration: 600, power: 0.8 }] }, { duration: 300, steps: [{ duration: 300, power: 1.05 }] }] }, { pace: true }), name: 'Reps', pace: true };
    el.render();
    expect(el.buildSpec().spec.block).toMatchObject({ kind: 'workout', scale: 'personal', targetType: 'pace', steps: [{ d: 600, from: 80 }, { d: 300, from: 105 }] });
    expect(el.textContent).not.toContain('Treadmill and trail runs don’t count');
    el.querySelector('[data-cs="back-1"]').click();
    el.querySelector('[data-cs="pick-block"][data-arg="best_effort"]').click();
    expect(el.textContent).toContain('Treadmill and trail runs don’t count');
  });

  test('best effort: metrics follow the sport and the spec reaches the dry run', async () => {
    mockDryRun.mockResolvedValue({ kind: 'per-ride', totalChecked: 3, passedCount: 1, bestHit: { medal: 'gold', day: '2026-12-01', value: 352 } });
    const el = document.createElement('challenge-studio');
    document.body.append(el);
    el.querySelector('[data-cs="pick-block"][data-arg="best_effort"]').click();
    const metrics = [...el.querySelectorAll('select[name="effortMetric"] option')].map((o) => o.value);
    expect(metrics).toEqual(['power_w', 'power_wkg', 'power_pct_ftp']);
    change(el, 'effortWindow', '20');
    await submitStep2(el);
    const { spec } = mockDryRun.mock.calls[0][0];
    expect(spec.block).toEqual({ kind: 'best_effort', scale: 'absolute', metric: 'power_w', targetWindow: 1200, medals: { bronze: 250, silver: 300, gold: 350 } });
    expect(el.textContent).toContain('352 W');
    expect(v2GoalsText(spec)).toContain('20 min');
  });

  test('quest: stages added, reordered with the arrows, and the medal rule', async () => {
    const el = document.createElement('challenge-studio');
    document.body.append(el);
    const P = (n) => `30009:${'a'.repeat(64)}:daft.fit:challenge:${String(n).repeat(16)}`;
    el.questCandidates = () => [1, 2, 3].map((n) => ({ coordinate: P(n), rules: { title: `Stage ${n}` } }));
    el.querySelector('[data-cs="pick-block"][data-arg="quest"]').click();
    expect(el.querySelector('[name="medal_gold"]')).toBeNull();
    expect(el.querySelector('[data-cs-form="step2"] [type="submit"]').disabled).toBe(true);
    change(el, 'questAdd', P(1));
    change(el, 'questAdd', P(2));
    change(el, 'questAdd', P(3));
    el.querySelector('[data-cs="part-up"][data-arg="2"]').click();
    expect([...el.querySelectorAll('.cs-quest-list li > span:first-child')].map((x) => x.textContent)).toEqual(['Stage 1', 'Stage 3', 'Stage 2']);
    change(el, 'questMode', 'ordered');
    change(el, 'questRule', 'fixed:silver');
    const built = el.buildSpec();
    expect(built.error).toBe('');
    expect(built.spec.block).toEqual({ kind: 'quest', mode: 'ordered', parts: [P(1), P(3), P(2)], medalRule: 'fixed', fixedTier: 'silver' });
    for (const lang of ['en', 'fr', 'nl']) {
      setLocale(lang);
      el.render();
      expect(EMOJI_RE.test(el.textContent)).toBe(false);
      expect(JARGON_RE.test(el.textContent)).toBe(false);
    }
  });

  test('editing: the Studio filled in from a challenge builds the same rules again, and saves as an edit', async () => {
    const sk = generateSecretKey();
    const pts = Array.from({ length: 30 }, (_, i) => ({ lat: 45.1 + i * 0.001, lon: 5.7 + i * 0.0005 }));
    const specs = [
      { v: 2, gv: 2, env: 'outdoor', window: { kind: 'dates', from: '2026-12-01', to: '2026-12-31', countEarlierInWindow: true },
        limits: { minDurationS: 1800, maxDriftTenths: 55 }, block: { kind: 'totals', metric: 'distance_m', medals: { bronze: 100_000, gold: 312_500 }, minSessionS: 2700 } },
      { v: 2, gv: 2, window: { kind: 'rolling', days: 14 }, block: { kind: 'segment', polyline: encodePolyline(pts), lengthM: 3300, startBearingDeg: 20, finishBearingDeg: 25,
        gateM: 40, corridorM: 40, minCoveragePct: 90, elevation: [200, 260, 330], medals: { bronze: 900, silver: 750.5, gold: 600 } } },
      { v: 2, gv: 2, block: { kind: 'best_effort', scale: 'absolute', metric: 'power_wkg', targetWindow: 1200, medals: { bronze: 3.2, gold: 4.25 } } },
    ];
    for (const spec of specs) {
      const c = parseChallenge(finalizeEvent(buildChallengeV2Template({ id: 'abcdefabcdef0123', title: 'Ed', description: 'Again', sport: 'cycling', emblem: { shape: 'shield', color: '#2e86de' }, spec }, 1_800_000_000), sk));
      const el = document.createElement('challenge-studio');
      document.body.append(el);
      el._s = stateFromChallenge(c);
      expect(el._s.editing).toBe(c.coordinate);
      expect([el._s.id, el._s.title, el._s.description, el._s.emblem.shape]).toEqual(['abcdefabcdef0123', 'Ed', 'Again', 'shield']);
      expect(el.buildSpec().spec).toEqual(c.spec);
      el.remove();
    }
    // the last step saves an edit: no circles to pick, Save changes
    const c = parseChallenge(finalizeEvent(buildChallengeV2Template({ id: 'abcdefabcdef0123', title: 'Ed', sport: 'cycling', spec: specs[0] }, 1_800_000_000), sk));
    const el = document.createElement('challenge-studio');
    document.body.append(el);
    el._s = { ...stateFromChallenge(c), step: 4 };
    el.render();
    expect(el.querySelector('h4').textContent).toBe('Edit challenge');
    expect(el.querySelector('[name=circle]')).toBeNull();
    mockEditStudio.mockResolvedValue({ state: 'edited', challenge: c, circles: 2 });
    el.querySelector('[data-cs-form=step4]').requestSubmit();
    await tick(); await tick();
    expect(mockEditStudio).toHaveBeenCalledWith(expect.objectContaining({ id: 'abcdefabcdef0123', title: 'Ed', spec: c.spec }), { assetBytes: null });
    expect(el.textContent).toContain('Saved. The new version went to 2 circle post(s).');
    expect(mockPublishStudio).not.toHaveBeenCalled();
  });

  test('the worm: its width on a slider (20 m to start), tested on the rider\'s own rides; a ride drawn over it, red where out', async () => {
    const track = trackOf(Array.from({ length: 601 }, (_, t) => ({ t, lat: 45.2 + (t * 5) / 111_195, lon: 5.7, altitude: 200 })));
    mockCropCandidates.mockResolvedValue([{ id: 'r1', name: 'Morning climb', day: '2026-12-01', km: 3, sport: 'cycling' }]);
    mockActivityTrack.mockImplementation(async () => track);
    // two rides along it: one on the line, one 30 m to the side the whole way
    const ride = (east) => Array.from({ length: 640 }, (_, t) => ({ t, lat: 45.2 + (t * 5 - 60) / 111_195, lon: 5.7 + east / (111_195 * Math.cos((45.2 * Math.PI) / 180)) }));
    mockSegmentRides.mockResolvedValue([{ id: 'a', name: 'On the line', day: '2026-12-02', samples: ride(0) }, { id: 'b', name: 'Beside it', day: '2026-12-03', samples: ride(30) }]);
    const worm = jest.spyOn(customElements.get('route-map').prototype, 'setWorm');
    const ridden = jest.spyOn(customElements.get('route-map').prototype, 'setRidden');
    const el = document.createElement('challenge-studio');
    document.body.append(el);
    el.querySelector('[data-cs="pick-block"][data-arg="segment"]').click();
    await tick();
    const pick = el.querySelector('select[name="cropFrom"]');
    pick.value = 'r1';
    pick.dispatchEvent(new Event('change', { bubbles: true }));
    await tick();
    const slider = el.querySelector('input[name="wormM"]');
    expect([slider.min, slider.max, slider.value]).toEqual(['10', '40', '20']);
    expect(worm).toHaveBeenLastCalledWith(expect.objectContaining({ radiusM: 20 }));
    expect(el.buildSpec().spec.block.corridorM).toBe(20);

    el.querySelector('[data-cs="tries"]').click();
    await tick(); await tick();
    const rows = () => [...el.querySelectorAll('.cs-try')].map((b) => b.textContent.replace(/\s+/g, ' ').trim());
    expect(rows()[0]).toMatch(/^2026-12-02 · On the line ?Counts: \d+:\d\d \(100 % in the worm\)$/);
    expect(rows()[1]).toMatch(/Does not count/);
    expect(el.textContent).toContain('1 of your 2 rides here would count');
    // the first is drawn: all in
    expect(ridden.mock.lastCall[0].every((p) => !p.out)).toBe(true);

    // wider: the one beside it counts too; the slider kept, the map not reloaded
    const map = el.querySelector('route-map.cs-map');
    slider.value = '35';
    slider.dispatchEvent(new Event('input', { bubbles: true }));
    expect(el.querySelector('input[name="wormM"]')).toBe(slider);
    expect(el.querySelector('route-map.cs-map')).toBe(map);
    expect(worm).toHaveBeenLastCalledWith(expect.objectContaining({ radiusM: 35 }));
    expect(el.textContent).toContain('2 of your 2 rides here would count');
    expect(el.buildSpec().spec.block.corridorM).toBe(35);

    // tap the second: drawn, red where out of a 20 m worm
    slider.value = '20';
    slider.dispatchEvent(new Event('input', { bubbles: true }));
    el.querySelectorAll('.cs-try')[1].click();
    expect(ridden.mock.lastCall[0].some((p) => p.out)).toBe(true);
    worm.mockRestore();
    ridden.mockRestore();
  });

  test('out of the worm: further from the line than its width', () => {
    const line = [{ lat: 45, lon: 6 }, { lat: 45.01, lon: 6 }];
    const east = (m) => ({ lat: 45.005, lon: 6 + m / (111_195 * Math.cos((45 * Math.PI) / 180)) });
    expect(outOfWorm([east(5), east(19), east(21), { lat: 45.0102, lon: 6 }], line, 20)).toEqual([false, false, true, true]);
  });
});
