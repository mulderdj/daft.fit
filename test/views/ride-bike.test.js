/**
 * @jest-environment jsdom
 */
const mockHistory = {
    report: [],
    next: null,
    bikeReport: async () => mockHistory.report,
    nextRideBike: () => mockHistory.next,
    setNextRideBike: (id) => { mockHistory.next = id; },
};
jest.mock('../../src/training/history.js', () => ({ history: new Proxy({}, { get: (_, k) => (...a) => mockHistory[k](...a) }) }));

import '../../src/views/ride-bike.js';

const tick = () => new Promise(r => setTimeout(r, 0));
const row = (id, name, type, o = {}, warning = null) => ({bike: {id, name, type, ...o}, km: 100, hours: 3, rides: 2, sinceService: 470, serviceKm: 500, share: 0.94, warning});

beforeEach(() => { mockHistory.next = null; });

test('hidden without a bike in use', async () => {
    mockHistory.report = [row('old', 'Old', 'road', {retiredAt: '2026-01-01'})];
    document.body.innerHTML = '<ride-bike hidden></ride-bike>';
    await tick();
    expect(document.querySelector('ride-bike').hidden).toBe(true);
});

test('the indoor default with its service pill; a pick is kept for the next ride and never blocks', async () => {
    mockHistory.report = [row('i', 'Trainer bike', 'indoor', {isDefault: true}, 'serviceSoon'), row('r', 'Canyon', 'road', {isDefault: true})];
    document.body.innerHTML = '<ride-bike hidden></ride-bike>';
    await tick();
    const el = document.querySelector('ride-bike');
    expect(el.hidden).toBe(false);
    const sel = el.querySelector('select');
    expect(sel.options[0].textContent).toBe('Default: Trainer bike');
    expect(el.querySelector('.ride-bike__pill').textContent).toBe('Service in 30 km');
    expect(el.querySelector('.ride-bike__pill').getAttribute('href')).toBe('#you/equipment');
    sel.value = 'r';
    sel.dispatchEvent(new Event('change', {bubbles: true}));
    expect(mockHistory.next).toBe('r');
    expect(el.querySelector('.ride-bike__pill')).toBeNull();
    expect(el.querySelector('select').value).toBe('r');
});
