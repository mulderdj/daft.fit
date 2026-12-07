/**
 * @jest-environment jsdom
 */
const mockHistory = {
    report: [],
    calls: [],
    bikeReport: async () => mockHistory.report,
    addBike: async (o) => { mockHistory.calls.push(['add', o]); return 'n1'; },
    editBike: async (id, o) => mockHistory.calls.push(['edit', id, o]),
    setDefaultBike: async (id) => mockHistory.calls.push(['default', id]),
    retireBike: async (id) => mockHistory.calls.push(['retire', id]),
    logService: async (id) => { mockHistory.calls.push(['service', id]); return null; },
    undoService: async (id, at) => mockHistory.calls.push(['undo', id, at]),
};
const mockToasts = [];
const mockUnits = {measurement: 'metric'};
jest.mock('../../src/storage/local-storage.js', () => ({ LocalStorageItem: () => ({ get: () => mockUnits.measurement }) }));
jest.mock('../../src/training/history.js', () => ({ history: new Proxy({}, { get: (_, k) => (...a) => mockHistory[k](...a) }) }));
jest.mock('../../src/views/confirm.js', () => ({ confirmAction: async () => true }));
jest.mock('../../src/views/toast.js', () => ({ showToast: (o) => mockToasts.push(o) }));

import '../../src/views/bikes-panel.js';

const tick = () => new Promise(r => setTimeout(r, 0));
const row = (id, name, km, o = {}, serviceKm = null, since = km) => ({bike: {id, name, type: 'road', ...o}, km, hours: 12, rides: 7, sinceService: since, serviceKm,
    share: serviceKm ? since / serviceKm : null, warning: o.retiredAt || !serviceKm ? null : since >= serviceKm ? 'service' : since >= serviceKm * 0.9 ? 'serviceSoon' : null});

beforeEach(() => { mockHistory.calls = []; mockToasts.length = 0; mockUnits.measurement = 'metric'; });

test('each bike with its totals and service bar; retired ones folded away', async () => {
    mockHistory.report = [row('a', 'Canyon', 1234, {isDefault: true}, 500, 380), row('b', 'Trainer', 300, {type: 'indoor'}, 200, 210), row('c', 'Old', 9000, {retiredAt: '2026-01-01'})];
    document.body.innerHTML = '<bikes-panel></bikes-panel>';
    await tick();
    const el = document.querySelector('bikes-panel');
    const rows = el.querySelectorAll('.sp-row');
    expect(rows).toHaveLength(2);
    expect(rows[0].textContent).toMatch(/1,234 km · 12 h · 7 rides/);
    expect(rows[0].textContent).toMatch(/Service in 120 km/);
    expect(rows[0].querySelector('.sp-bar').getAttribute('aria-valuenow')).toBe('76');
    expect(rows[0].querySelector('[data-bike-act="default"]')).toBeNull();
    expect(rows[1].dataset.warning).toBe('service');
    expect(rows[1].textContent).toMatch(/Service due/);
    el.querySelector('[data-bike-act="toggle-retired"]').click();
    expect(el.querySelectorAll('.sp-row')).toHaveLength(3);
    expect(el.querySelector('[data-bike="c"] .sp-bar')).toBeNull();
    expect(el.textContent).not.toMatch(/undefined|NaN/);
});

test('add, default, log service with undo, and retire go to the history', async () => {
    mockHistory.report = [row('b', 'Gravel', 100, {}, 1000)];
    document.body.innerHTML = '<bikes-panel></bikes-panel>';
    await tick();
    const el = document.querySelector('bikes-panel');
    el.querySelector('[data-bike-act="new"]').click();
    el.querySelector('input[name="name"]').value = 'Tarmac';
    el.querySelector('select[name="type"]').value = 'road';
    el.querySelector('input[name="start"]').value = '2026-03-01';
    el.querySelector('input[name="initial"]').value = '2500';
    el.querySelector('input[name="service"]').value = '400';
    el.querySelector('input[name="older"]').checked = true;
    el.querySelector('form').dispatchEvent(new Event('submit', {cancelable: true, bubbles: true}));
    await tick();
    expect(mockHistory.calls[0]).toEqual(['add', {name: 'Tarmac', type: 'road', startDate: '2026-03-01', initialKm: 2500, serviceKm: 400, isDefault: true, olderRides: true}]);
    el.querySelector('[data-bike-act="default"]').click();
    await tick();
    el.querySelector('[data-bike-act="service"]').click();
    await tick();
    expect(mockToasts[0].text).toBe('Service logged. Counting from zero.');
    mockToasts[0].onAction();
    el.querySelector('[data-bike-act="retire"]').click();
    await tick(); await tick();
    expect(mockHistory.calls.slice(1)).toEqual([['default', 'b'], ['service', 'b'], ['undo', 'b', null], ['retire', 'b']]);
});

test('miles: distances shown and saved as the rider measures; no interval, no Log service', async () => {
    mockUnits.measurement = 'imperial';
    mockHistory.report = [row('a', 'Road', 1609.344)];
    document.body.innerHTML = '<bikes-panel></bikes-panel>';
    await tick();
    const el = document.querySelector('bikes-panel');
    expect(el.textContent).toMatch(/1,000 mi/);
    expect(el.querySelector('[data-bike-act="service"]')).toBeNull();
    el.querySelector('[data-bike-act="edit"]').click();
    el.querySelector('input[name="service"]').value = '100';
    el.querySelector('form').dispatchEvent(new Event('submit', {cancelable: true, bubbles: true}));
    await tick();
    expect(mockHistory.calls[0][2].serviceKm).toBe(160.9);
});
