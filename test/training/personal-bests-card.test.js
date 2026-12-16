/**
 * @jest-environment jsdom
 */
import './browser-stubs.js';
import { UPlotCard } from '../../src/views/training/uplot-chart.js';
import '../../src/views/training/personal-bests-card.js';
test('data arrives later', () => {
    const orig = UPlotCard.uPlot;
    UPlotCard.uPlot = class { constructor(o, d, root) { this.over = document.createElement('div'); root.append(this.over); } setScale() {} setSize() {} destroy() {} };
    const el = document.createElement('personal-bests-card');
    document.body.replaceChildren(el);
    el.data = {today: '2026-12-01', summaries: []};
    expect(el.querySelector('.uc-empty')).not.toBeNull();
    el.data = {today: '2026-12-01', summaries: [{id: 'a', day: '2026-01-01', sport: 'running', subSport: 'road', bestEfforts: {5000: 1300}}]};
    expect(el.querySelectorAll('[data-pb]').length).toBe(1);
    UPlotCard.uPlot = orig;
});

// on Progress the page tags each card with data-sport (here "all"): a click
// anywhere in the card (a dropdown, a row) must not be read as a sport choice
test('clicks inside a card tagged data-sport="all" keep the bests; the dropdowns switch them', () => {
    const orig = UPlotCard.uPlot;
    UPlotCard.uPlot = class { constructor(o, d, root) { this.over = document.createElement('div'); root.append(this.over); } setScale() {} setSize() {} destroy() {} };
    try {
        const el = document.createElement('personal-bests-card');
        el.dataset.sport = 'all';
        document.body.replaceChildren(el);
        el.data = {today: '2026-12-01', summaries: [
            {id: 'a', day: '2026-01-01', sport: 'running', subSport: 'road', bestEfforts: {5000: 1300, 10000: 2800}},
            {id: 'c', day: '2026-02-01', sport: 'cycling', best: {300: 300, 1200: 260}},
        ]};
        const rows = () => el.querySelectorAll('tbody tr').length;
        const choose = (select, value) => { select.value = value; select.dispatchEvent(new Event('change', {bubbles: true})); };
        const selects = () => [...el.querySelectorAll('select[data-chip]')];
        expect(rows()).toBe(2);
        // opening a dropdown is a click on it; tapping a row picks it
        selects()[0].click();
        expect(rows()).toBe(2);
        el.querySelector('tbody tr').click();
        expect(rows()).toBe(2);
        choose(selects()[0], 'ride');
        choose(selects()[1], 'duration');
        expect(rows()).toBe(2);
        selects()[1].click();
        expect(rows()).toBe(2);
        choose(selects()[0], 'run');
        choose(selects()[1], 'distance');
        expect(rows()).toBe(2);
    } finally {
        UPlotCard.uPlot = orig;
    }
});
