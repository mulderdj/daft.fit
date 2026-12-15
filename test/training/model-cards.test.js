/**
 * @jest-environment jsdom
 */
import './browser-stubs.js';
import { UPlotCard } from '../../src/views/training/uplot-chart.js';
import '../../src/views/training/model-cards.js';
import { modelSettings } from '../../src/training/rider-model-settings.js';
import { currentModel } from '../../src/training/rider-model.js';
import { DURATIONS } from '../../src/training/summary.js';

const today = '2026-11-24';
const curve = (cp, wprime) => Object.fromEntries(DURATIONS.map(d => [d, Math.round(cp + wprime / Math.max(d, 60))]));
const rides = [{id: 'a', day: '2026-11-20', name: 'VO2 max', sport: 'cycling', best: {...curve(270, 22000), 5: 1050}}];
const model = (settings = modelSettings.get(), summaries = rides) => currentModel({summaries, today, ftp: 250, typedWprime: 20000, settings});
const flush = () => new Promise(r => setTimeout(r, 0));

function mount(tag, data = {}) {
    document.body.innerHTML = `<${tag}></${tag}>`;
    const el = document.querySelector(tag);
    el.data = {today, ftp: 250, weight: 75, summaries: rides, ...data};
    return el;
}
const changed = m => window.dispatchEvent(new CustomEvent('rider-model:changed', {detail: {data: m}}));

beforeEach(() => localStorage.clear());

describe('the CP and W′ card', () => {
    test('the fit, the efforts, CP against FTP, and the offer in Ask me', () => {
        const el = mount('model-card');
        changed(model());
        expect(el.querySelector('[data-k="cp"]').textContent).toMatch(/27\d W/);
        expect(el.querySelector('[data-k="wprime"]').textContent).toMatch(/kJ/);
        expect(el.querySelectorAll('.mc-effort').length).toBe(9);
        expect(el.textContent).toMatch(/VO2 max/);
        expect(el.textContent).toMatch(/of your FTP/);
        expect(el.querySelector('[data-mc="use"]')).not.toBeNull();
        expect(el.textContent).toMatch(/W′bal uses your FTP/);
    });
    test('Use for W′bal: saved; then Back to my settings', () => {
        const el = mount('model-card');
        changed(model());
        el.querySelector('[data-mc="use"]').click();
        expect(modelSettings.get().use.cp).toBeGreaterThan(260);
        changed(model());
        expect(el.textContent).toMatch(/W′bal uses the model/);
        el.querySelector('[data-mc="unuse"]').click();
        expect(modelSettings.get().use).toBeNull();
    });
    test('Automatically: the setting saved, no offer', () => {
        const el = mount('model-card');
        changed(model());
        el.querySelector('[data-mode="auto"]').click();
        expect(modelSettings.get().mode).toBe('auto');
        changed(model());
        expect(el.querySelector('[data-mc="use"]')).toBeNull();
        expect(el.querySelector('[data-mode="auto"]').selected).toBe(true);
    });
    test('no fit: what is missing', () => {
        const el = mount('model-card');
        changed(model(undefined, []));
        expect(el.textContent).toMatch(/No power data/);
        expect(el.textContent).not.toMatch(/NaN|undefined/);
    });
    test('no fit: Ride the 3 + 12 min test, hidden during a ride', () => {
        const el = mount('model-card');
        changed(model(undefined, []));
        const asked = [];
        const on = e => asked.push(e.detail.data);
        window.addEventListener('tests:ride', on);
        el.querySelector('[data-mc="ride-test"]').click();
        expect(asked).toEqual(['3-12']);
        const status = s => window.dispatchEvent(new CustomEvent('db:watchStatus', {detail: {data: {watchStatus: s}}}));
        status('started');
        expect(el.querySelector('[data-mc="ride-test"]')).toBeNull();
        status('stopped');
        expect(el.querySelector('[data-mc="ride-test"]')).not.toBeNull();
        window.removeEventListener('tests:ride', on);
    });
    test('with a fit: no test button', () => {
        const el = mount('model-card');
        changed(model());
        expect(el.querySelector('[data-mc="ride-test"]')).toBeNull();
    });
    test('Trend view mounts cp-trend-plot, hides mode toggle, and shows delta note', () => {
        const orig = UPlotCard.uPlot;
        const plots = [];
        UPlotCard.uPlot = class {
            constructor(opts, data, root) { this.opts = opts; this.data = data; this.over = document.createElement('div'); root.append(this.over); plots.push(this); }
            setScale() {}
            setSize() {}
            destroy() {}
        };
        try {
            const historyRides = [
                {id: 'old', day: '2026-10-10', name: 'Earlier', sport: 'cycling', best: curve(250, 18000)},
                {id: 'new', day: '2026-11-20', name: 'Recent', sport: 'cycling', best: curve(270, 22000)},
            ];
            const el = mount('model-card', {summaries: historyRides});
            changed(model(undefined, historyRides));
            el.querySelector('[data-mc-view="trend"]').click();
            expect(el.querySelector('cp-trend-plot')).not.toBeNull();
            expect(el.querySelector('[data-mode="auto"]')).toBeNull();
            expect(plots.length).toBeGreaterThan(0);
            expect(el.querySelector('[data-k="trend-delta"]').textContent).toMatch(/Since .*CP \+\d+ W, W′ \+\d+\.\d kJ/);
            el.querySelector('[data-mc-view="now"]').click();
            expect(el.querySelector('cp-trend-plot')).toBeNull();
            expect(el.querySelector('[data-mode="auto"]')).not.toBeNull();
        } finally {
            UPlotCard.uPlot = orig;
        }
    });
});

describe('the CP and W′ trend card (Progress)', () => {
    const fake = plots => class {
        constructor(opts, data, root) { this.opts = opts; this.data = data; this.over = document.createElement('div'); root.append(this.over); plots.push(this); }
        setScale() {}
        setSize() {}
        destroy() {}
    };
    // rising CP and W′, a ride a week for the last 10 weeks
    const weekly = Array.from({length: 10}, (_, i) => ({id: `r${i}`, day: new Date(Date.parse(today) - (9 - i) * 7 * 86400000).toISOString().slice(0, 10),
        name: 'Ride', sport: 'cycling', best: curve(250 + i * 2, 18000 + i * 300)}));

    test('a year of weeks, CP on the left and W′ in kJ on the right, gaps as nulls; the 6-week change', () => {
        const orig = UPlotCard.uPlot;
        const plots = [];
        UPlotCard.uPlot = fake(plots);
        try {
            const el = mount('cp-trend-card', {summaries: weekly});
            changed(model(undefined, weekly));
            const p = plots.at(-1);
            expect(p.data[0]).toHaveLength(52);
            expect(p.data[1].slice(0, 30).every(v => v === null)).toBe(true);    // before the rides: gaps, not zeros
            expect(p.data[1].at(-1)).toBeGreaterThan(260);
            expect(p.data[2].at(-1)).toBeGreaterThan(18);                       // kJ
            expect(p.opts.series[2].scale).toBe('y2');
            expect([...el.querySelectorAll('[data-range]')].map(o => o.dataset.range)).toEqual(['12w', '24w', '52w']);
            expect(el.querySelector('[data-k="change"]').textContent).toMatch(/Last 6 weeks: CP \+\d+ W \(\+\d+\.\d %\), W′ \+\d\.\d kJ\./);
            expect(el.querySelector('.card__title').textContent).toBe('CP and W′ trend');
            const tip = el.readout(51);
            expect(tip.rows.map(r => r.label)).toEqual(['CP', 'W′', 'Fit']);
            expect(tip.rows[0].value).toMatch(/^\d+ W$/);
            expect(el.readout(0).rows[0].value).toBe('–');
            expect(el.textContent).not.toMatch(/NaN|undefined/);
        } finally {
            UPlotCard.uPlot = orig;
        }
    });

    test('W/kg with a weight; no unit toggle without one', () => {
        const orig = UPlotCard.uPlot;
        const plots = [];
        UPlotCard.uPlot = fake(plots);
        try {
            const el = mount('cp-trend-card', {summaries: weekly});
            changed(model(undefined, weekly));
            const sel = el.querySelector('select[data-chip] [data-opt="wkg"]').closest('select');
            sel.value = 'wkg';
            sel.dispatchEvent(new Event('change', {bubbles: true}));
            expect(plots.at(-1).data[1].at(-1)).toBeCloseTo(268 / 75, 1);
            expect(el.readout(51).rows[0].value).toMatch(/^\d\.\d\d W\/kg$/);
            expect(el.textContent).toMatch(/CP \(W\/kg\)/);
            expect(el.querySelector('[data-k="change"]').textContent).toMatch(/Last 6 weeks: CP \+\d\.\d\d W\/kg \(\+\d+\.\d %\)/);
            const none = mount('cp-trend-card', {summaries: weekly, weight: 0});
            expect(none.querySelector('[data-opt]')).toBeNull();
        } finally {
            UPlotCard.uPlot = orig;
        }
    });

    test('too few fitted weeks: the empty note; a gap 6 weeks ago: no change sentence', () => {
        const orig = UPlotCard.uPlot;
        UPlotCard.uPlot = fake([]);
        try {
            changed(model(undefined, []));
            const el = mount('cp-trend-card', {summaries: []});
            expect(el.textContent).toMatch(/Needs 2–20 minute best efforts/);
            const recent = weekly.slice(-2);
            changed(model(undefined, recent));
            expect(el.querySelector('[data-k="change"]').textContent).toMatch(/Not enough fitted weeks/);
        } finally {
            UPlotCard.uPlot = orig;
        }
    });
});

describe('the power profile card', () => {
    test('rows with W/kg and categories, and the sentence', () => {
        const el = mount('profile-card');
        changed(model());
        const rows = [...el.querySelectorAll('.pp-row')];
        expect(rows.map(r => r.querySelector('.pp-label').textContent)).toEqual(['5 s', '1 min', '5 min', 'FTP']);
        expect(el.querySelector('.pp-row .pp-cat').textContent).toBe('Moderate');      // 1050 W / 75 kg = 14 W/kg
        expect(el.querySelector('.pp-sentence').textContent).toMatch(/Strongest at/);
    });
    test('the women\'s table, chosen on the card', () => {
        const el = mount('profile-card');
        changed(model());
        el.querySelector('[data-table="women"]').click();
        expect(modelSettings.get().table).toBe('women');
        expect(el.querySelector('[data-table="women"]').selected).toBe(true);
    });
    test('no weight: where to set it', () => {
        const el = mount('profile-card', {weight: null});
        changed(model());
        expect(el.textContent).toMatch(/Profile & Thresholds/);
        expect(el.querySelector('a[href="#you/profile"]')).not.toBeNull();
        expect(el.textContent).not.toMatch(/NaN|Infinity/);
    });
});
