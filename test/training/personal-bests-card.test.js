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
