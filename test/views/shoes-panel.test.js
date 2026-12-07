/**
 * @jest-environment jsdom
 */
const mockHistory = {
    report: [],
    calls: [],
    shoeReport: async () => mockHistory.report,
    addShoe: async (o) => { mockHistory.calls.push(['add', o]); return 'n1'; },
    editShoe: async (id, o) => mockHistory.calls.push(['edit', id, o]),
    setDefaultShoe: async (id) => mockHistory.calls.push(['default', id]),
    retireShoe: async (id) => mockHistory.calls.push(['retire', id]),
};
jest.mock('../../src/training/history.js', () => ({ history: new Proxy({}, { get: (_, k) => (...a) => mockHistory[k](...a) }) }));
jest.mock('../../src/views/confirm.js', () => ({ confirmAction: async () => true }));

import '../../src/views/shoes-panel.js';

const tick = () => new Promise(r => setTimeout(r, 0));
const row = (id, name, metres, o = {}) => ({shoe: {id, name, retireMeters: 700000, ...o}, metres, runs: 3, retireMeters: 700000, share: metres / 700000,
    warning: o.retiredAt ? null : metres >= 700000 ? 'retire' : metres >= 560000 ? 'near' : null});

beforeEach(() => { mockHistory.calls = []; localStorage.clear(); });

test('each shoe with its bar and warning; retired ones folded away', async () => {
    mockHistory.report = [row('a', 'Daily', 600000, {isDefault: true}), row('b', 'Race', 100000), row('c', 'Old', 800000, {retiredAt: '2026-01-01'})];
    document.body.innerHTML = '<shoes-panel></shoes-panel>';
    await tick();
    const el = document.querySelector('shoes-panel');
    const rows = el.querySelectorAll('.sp-row');
    expect(rows).toHaveLength(2);
    expect(rows[0].dataset.warning).toBe('near');
    expect(rows[0].querySelector('.sp-bar').getAttribute('aria-valuenow')).toBe('86');
    expect(rows[0].textContent).toMatch(/600 \/ 700 km/);
    expect(rows[0].querySelector('[data-shoe-act="default"]')).toBeNull();
    el.querySelector('[data-shoe-act="toggle-retired"]').click();
    expect(el.querySelectorAll('.sp-row')).toHaveLength(3);
    expect(el.textContent).not.toMatch(/undefined|NaN/);
});

test('add, default and retire go to the history', async () => {
    mockHistory.report = [row('b', 'Race', 100000)];
    document.body.innerHTML = '<shoes-panel></shoes-panel>';
    await tick();
    const el = document.querySelector('shoes-panel');
    el.querySelector('[data-shoe-act="new"]').click();
    el.querySelector('input[name="name"]').value = 'Trail';
    el.querySelector('input[name="start"]').value = '50';
    el.querySelector('input[name="older"]').checked = true;
    el.querySelector('form').dispatchEvent(new Event('submit', {cancelable: true, bubbles: true}));
    await tick();
    expect(mockHistory.calls[0]).toEqual(['add', {name: 'Trail', brand: null, startMeters: 50000, retireMeters: 700000, isDefault: true, olderRuns: true}]);
    el.querySelector('[data-shoe-act="default"]').click();
    await tick();
    el.querySelector('[data-shoe-act="retire"]').click();
    await tick(); await tick();
    expect(mockHistory.calls.slice(1)).toEqual([['default', 'b'], ['retire', 'b']]);
});
