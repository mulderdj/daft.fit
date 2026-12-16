/**
 * @jest-environment jsdom
 */
import '../training/browser-stubs.js';
import { xf } from '../../src/functions.js';
import { db } from '../../src/db.js';
import { RIDE_METRICS, gapSpeed } from '../../src/views/ride-metric.js';
import { RIDE_TILES } from '../../src/layout/tiles.js';

describe('<ride-metric> standalone tiles', () => {
    beforeEach(() => {
        document.body.innerHTML = '';
    });

    test('renders Avg HR and Max HR live updates independently', () => {
        const avgEl = document.createElement('ride-metric');
        avgEl.dataset.metric = 'hr-avg';
        const maxEl = document.createElement('ride-metric');
        maxEl.dataset.metric = 'hr-max';
        document.body.append(avgEl, maxEl);

        xf.dispatch('db:heartRateAvg', {heartRateAvg: 148.4});
        xf.dispatch('db:heartRateMax', {heartRateMax: 176});

        expect(avgEl.querySelector('[data-rm-val]').textContent).toBe('148');
        expect(maxEl.querySelector('[data-rm-val]').textContent).toBe('176');
    });

    test('renders analytics-based Normalized Power and TSS', () => {
        const npEl = document.createElement('ride-metric');
        npEl.dataset.metric = 'power-np';
        const tssEl = document.createElement('ride-metric');
        tssEl.dataset.metric = 'tss';
        document.body.append(npEl, tssEl);

        xf.dispatch('analytics:update', {summary: () => ({np: 241.6, tss: 63.2, intensity: 0.86, kj: 512, maxPower: 680})});

        expect(npEl.querySelector('[data-rm-val]').textContent).toBe('242');
        expect(tssEl.querySelector('[data-rm-val]').textContent).toBe('63');
    });

    test('renders Avg Speed in metric and imperial', () => {
        db.measurement = 'metric';
        db.distance = 10000; // 10 km
        db.elapsed = 1000;   // 1000 s => 10 m/s = 36.0 km/h
        const el = document.createElement('ride-metric');
        el.dataset.metric = 'speed-avg';
        document.body.append(el);
        expect(el.querySelector('[data-rm-val]').textContent).toBe('36.0');
        expect(el.querySelector('[data-rm-unit]').textContent).toBe('km/h');
    });

    test('every RIDE_METRICS id is registered in RIDE_TILES with a category', () => {
        const byId = new Map(RIDE_TILES.map(t => [t.id, t]));
        for(const id of Object.keys(RIDE_METRICS)) {
            expect(byId.get(id)).toBeDefined();
            expect(byId.get(id).category).toBeTruthy();
        }
    });
});

describe('a run\'s pace tiles', () => {
    const tile = id => { const el = document.createElement('ride-metric'); el.dataset.metric = id; document.body.append(el); return el; };
    const val = el => el.querySelector('[data-rm-val]').textContent;
    beforeEach(() => { document.body.innerHTML = ''; db.measurement = 'metric'; });

    test('average pace over the run, per km or mile', () => {
        db.distance = 2000; db.elapsed = 600;
        expect(val(tile('pace-avg'))).toBe('5:00');
        db.measurement = 'imperial';
        const el = tile('pace-avg');
        expect(val(el)).toBe('8:03');
        expect(el.querySelector('[data-rm-unit]').textContent).toBe('/mi');
    });

    test('lap pace counts from the last lap, and from zero in the next run', () => {
        db.distance = 1000; db.elapsed = 300;
        xf.dispatch('watch:lap');
        db.distance = 2000; db.elapsed = 540;
        expect(val(tile('pace-lap'))).toBe('4:00');
        db.distance = 0; db.elapsed = 0;
        xf.dispatch('db:elapsed', {elapsed: 0});
        db.distance = 100; db.elapsed = 30;
        expect(val(tile('pace-lap'))).toBe('5:00');
    });

    test('grade-adjusted speed: the speed itself on the flat, faster uphill, none standing still', () => {
        const at = (t, d, alt) => ({t, d, alt});
        expect(gapSpeed([at(0, 0, 100), at(20, 60, 100)])).toBeCloseTo(3);
        expect(gapSpeed([at(0, 0, NaN), at(20, 60, NaN)])).toBeCloseTo(3);
        expect(gapSpeed([at(0, 0, 100), at(20, 60, 103)])).toBeGreaterThan(3.5);
        expect(gapSpeed([at(0, 60, 100), at(20, 60, 100)])).toBe(0);
        expect(gapSpeed([])).toBe(0);
    });
});
