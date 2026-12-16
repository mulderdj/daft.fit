/**
 * @jest-environment jsdom
 */
import './browser-stubs.js';
import { UPlotCard } from '../../src/views/training/uplot-chart.js';
import { progressionChart } from '../../src/views/training/personal-bests-card.js';
import { pbOverview } from '../../src/training/personal-bests.js';

const TODAY = '2026-12-01';
const run = (id, day, bestEfforts) => ({id, day, sport: 'running', subSport: 'road', name: `Run ${id}`, bestEfforts});
const ride = (id, day, best) => ({id, day, sport: 'cycling', name: `Ride ${id}`, best});
const SUMMARIES = [
    run('a', '2024-05-01', {1000: 230, 5000: 1250}),
    run('b', '2026-03-01', {1000: 240, 5000: 1220, 10000: 2600}),
    run('c', '2026-06-01', {1000: 245, 5000: 1300, 10000: 2550}),
    ride('r', '2026-04-01', {5: 900, 300: 320, 1200: 280}),
];

let plots;
beforeEach(() => {
    plots = [];
    UPlotCard.uPlot = class {
        constructor(o, d, root) { plots.push({o, d}); this.over = document.createElement('div'); root.append(this.over); }
        setScale() {} setSize() {} destroy() {}
    };
});

// on Progress the page tags each card with data-sport (its topic, "all" here)
function card(summaries = SUMMARIES) {
    const el = document.createElement('personal-bests-card');
    el.dataset.sport = 'all';
    document.body.replaceChildren(el);
    el.data = {today: TODAY, summaries};
    return el;
}
const choose = (el, attr, value) => {
    const s = el.querySelector(`option[data-${attr}="${value}"]`).closest('select');
    s.value = value;
    s.dispatchEvent(new Event('change', {bubbles: true}));
};
const cells = el => [...el.querySelectorAll('.pb-cell')];
const labels = el => cells(el).map(c => c.querySelector('.pb-cell__label').textContent);
const text = el => el.textContent.replace(/\s+/g, ' ');

describe('<personal-bests-card>', () => {
    test('overview: a strip per distance, a star for a best set in the period (1 year by default), and the % chart', () => {
        const el = card();
        expect(labels(el)).toEqual(['1 km', '1 mile', '5 km', '10 km', 'Half', 'Marathon']);
        const five = el.querySelector('.pb-cell[data-pb-key="5000"]');
        expect(five.querySelector('.pb-cell__value').textContent).toBe('20:20');   // 1220 s, set in March
        expect(five.querySelector('svg.pb-cell__new use').getAttribute('href')).toBe('#icon-star-fill');
        expect(five.querySelector('svg.pb-cell__new').getAttribute('aria-label')).toBe('Set in this period');
        expect(five.querySelector('.pb-cell__sub').textContent).toBe('−30 s');     // on 1250 before the year
        expect(el.querySelector('.pb-cell[data-pb-key="1000"] .pb-cell__new')).toBeNull();   // 2024's still stands
        expect(el.querySelector('.pb-cell[data-pb-key="10000"] .pb-cell__sub').textContent).toBe('new');   // first run in the period
        expect(el.querySelector('.pb-cell:disabled')).not.toBeNull();                 // no marathon yet
        const svg = el.querySelector('svg.pb-chart');
        expect(svg).not.toBeNull();
        expect(svg.querySelectorAll('.pb-bin').length).toBeGreaterThan(0);
        expect(svg.querySelector('.pb-period')).not.toBeNull();
        expect(svg.querySelectorAll('.pb-dot--new')).toHaveLength(2);                // 5 km and 10 km
        expect(text(el)).toMatch(/New in this period: 5 km, 10 km/);
        expect(text(el)).toMatch(/Oldest: 1 km/);
        expect(plots).toHaveLength(0);
    });

    test('a tap shows that distance\'s history as steps; again, or Back, the overview', () => {
        const el = card();
        el.querySelector('.pb-cell[data-pb-key="5000"]').click();
        expect(el.querySelector('.pb-cell[data-pb-key="5000"]').getAttribute('aria-pressed')).toBe('true');
        expect(text(el)).toMatch(/5 km: history/);
        const {o, d} = plots.at(-1);
        expect(o.series[1].label).toBe('5 km');
        expect(d[1].map(Math.round)).toEqual([98, 100, 100]);   // 1250 → 1220, held to today
        el.querySelector('.pb-cell[data-pb-key="5000"]').click();
        expect(el.querySelector('svg.pb-chart')).not.toBeNull();
        el.querySelector('.pb-hit[data-pb-key="10000"]').dispatchEvent(new MouseEvent('click', {bubbles: true}));
        expect(text(el)).toMatch(/10 km: history/);
        el.querySelector('[data-pb-back]').click();
        expect(el.querySelector('svg.pb-chart')).not.toBeNull();
        expect(el.querySelector('[data-pb-back]')).toBeNull();
    });

    test('clicks in the card keep its bests (it carries data-sport="all"); the dropdowns switch sport and period', () => {
        const el = card();
        el.querySelector('select').click();
        el.querySelector('.pb-strip').click();
        expect(cells(el)).toHaveLength(6);
        choose(el, 'pb-sport', 'ride');
        expect(labels(el)).toEqual(['5 s', '1 min', '5 min', '20 min', '1 h', '2 h']);
        expect(el.querySelector('.pb-cell[data-pb-key="300"] .pb-cell__value').textContent).toBe('320 W');
        expect(el.querySelector('.pb-cell[data-pb-key="300"] .pb-cell__new')).not.toBeNull();
        el.querySelector('select').click();
        expect(cells(el)).toHaveLength(6);
        choose(el, 'pb-period', 'all');
        expect(el.querySelector('.pb-cell__new')).toBeNull();
        expect(el.querySelector('.pb-period')).toBeNull();
        choose(el, 'pb-sport', 'run');
        expect(el.querySelector('.pb-cell[data-pb-key="5000"] .pb-cell__value').textContent).toBe('20:20');
    });

    test('empty while activities are read; running once a run has a best', () => {
        const el = card([]);
        expect(el.querySelector('.uc-empty').textContent).toMatch(/as your activities are read/);
        el.data = {today: TODAY, summaries: [ride('r', '2026-04-01', {300: 300})]};
        expect(el.querySelector('.pb-cell[data-pb-key="300"]')).not.toBeNull();
        el.data = {today: TODAY, summaries: SUMMARIES};
        expect(el.querySelector('.pb-cell[data-pb-key="5000"]')).not.toBeNull();
    });
});

describe('progressionChart', () => {
    test('% of the best at each new best, held to today; the read-out has time, pace and what it gained', () => {
        const o = pbOverview(SUMMARIES, {sport: 'run', today: TODAY});
        const {model, readout} = progressionChart(o, 5000, TODAY, {accent: 'red'});
        expect(model.series.map(s => s.kind)).toEqual(['step', 'points']);
        expect(model.series[1].values.at(-1)).toBeNull();
        const r = readout(1);
        expect(r.day).toBe('2026-03-01');
        expect(r.rows.map(x => x.value)).toEqual(['20:20', '4:04 /km', '100 %', '−30 s', 'Run b']);
        expect(readout(2).title).toMatch(/still your best/);
    });
});
