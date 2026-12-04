/**
 * @jest-environment jsdom
 */
import '../training/browser-stubs.js';
import { detectClimbs, categoryOf } from '../../src/analysis/climbs.js';
import { analyseRide } from '../../src/analysis/ride.js';
import { RideChart } from '../../src/views/analysis/ride-chart.js';
import '../../src/views/analysis/interval-table.js';

// a ride at a steady 5 m/s along a profile: sections of [metres, gradient %]
function rideAlong(sections, {noise = 0, seed = 7, power = 250} = {}) {
    let rnd = seed;
    const random = () => { rnd = (rnd * 16807) % 2147483647; return rnd / 2147483647; };
    const samples = [];
    let d = 0, alt = 100, t = 0;
    for(const [metres, grade] of sections) {
        for(let m = 0; m < metres; m += 5) {
            samples.push({t: t++, distance: d, altitude: alt + (noise ? (random() - 0.5) * 2 * noise : 0), power, heartRate: 150, cadence: 85, speed: 5});
            d += 5;
            alt += 5 * grade / 100;
        }
    }
    return samples;
}

describe('climb detection', () => {
    test('one climb between flats: length, height, gradient and where it starts', () => {
        const samples = rideAlong([[2000, 0], [2000, 6], [2000, 0]]);
        const [climb, ...rest] = detectClimbs(samples);
        expect(rest).toEqual([]);
        expect(climb.length).toBeGreaterThan(1850);
        expect(climb.length).toBeLessThan(2150);
        expect(climb.gain).toBeGreaterThan(112);
        expect(climb.gain).toBeLessThanOrEqual(121);
        expect(climb.avgGrade).toBeCloseTo(6, 0);
        expect(climb.maxGrade).toBeCloseTo(6, 0);
        expect(climb.category).toBe('4');                       // 2,000 m × 6 % = 12,000
        expect(Math.abs(climb.start - 400)).toBeLessThan(20);   // at 2 km = 400 s
        expect(Math.abs(climb.end - 800)).toBeLessThan(20);
    });

    test('GPS-like noise on flat roads is not a climb', () => {
        expect(detectClimbs(rideAlong([[10000, 0]], {noise: 2}))).toEqual([]);
        expect(detectClimbs(rideAlong([[10000, 0.5]], {noise: 1.5}))).toEqual([]);
    });

    test('a noisy climb is still found once', () => {
        const climbs = detectClimbs(rideAlong([[1000, 0], [3000, 5], [1000, 0]], {noise: 1.5}));
        expect(climbs).toHaveLength(1);
        expect(climbs[0].gain).toBeGreaterThan(130);
    });

    test('a short dip inside a climb keeps it one climb; a real descent makes two', () => {
        const dip = detectClimbs(rideAlong([[500, 0], [1000, 6], [150, -4], [1000, 6], [500, 0]]));
        expect(dip).toHaveLength(1);
        expect(dip[0].gain).toBeGreaterThan(105);
        const two = detectClimbs(rideAlong([[500, 0], [1000, 6], [1500, -5], [1000, 6], [500, 0]]));
        expect(two.map(c => c.climb)).toEqual([1, 2]);
    });

    test('too short, too low or too gentle is not a climb', () => {
        expect(detectClimbs(rideAlong([[1000, 0], [400, 8], [1000, 0]]))).toEqual([]);     // 400 m
        expect(detectClimbs(rideAlong([[1000, 0], [600, 3.5], [1000, 0]]))).toEqual([]);   // 21 m up
        expect(detectClimbs(rideAlong([[1000, 0], [3000, 2], [1000, 0]]))).toEqual([]);    // 2 %
    });

    test('a long gentle run-in is trimmed off', () => {
        const [climb] = detectClimbs(rideAlong([[1500, 1], [1500, 7], [500, 0]]));
        expect(climb.avgGrade).toBeGreaterThan(6);
        expect(climb.length).toBeLessThan(1800);
    });

    test('no distance or no altitude: no climbs', () => {
        const samples = rideAlong([[2000, 6]]);
        expect(detectClimbs(samples.map(s => ({...s, distance: null})))).toEqual([]);
        expect(detectClimbs(samples.map(s => ({...s, altitude: null})))).toEqual([]);
        expect(detectClimbs([])).toEqual([]);
    });

    test('categories from length × gradient', () => {
        expect(categoryOf(1000, 5)).toBeNull();
        expect(categoryOf(2000, 4)).toBe('4');
        expect(categoryOf(4000, 5)).toBe('3');
        expect(categoryOf(5000, 7)).toBe('2');
        expect(categoryOf(10000, 7)).toBe('1');
        expect(categoryOf(15000, 7)).toBe('HC');
    });
});

describe('climbs in the ride analysis', () => {
    test('analysed like an interval, with VAM and W/kg', () => {
        const samples = rideAlong([[2000, 0], [3000, 6], [2000, 0]], {power: 300});
        const a = analyseRide({samples, ftp: 250, weight: 75});
        expect(a.climbs).toHaveLength(1);
        const [cl] = a.climbs;
        expect(cl.stats.avgPower).toBe(300);
        expect(cl.wkg).toBe(4);
        expect(cl.vam).toBeGreaterThan(1000);                    // 5 m/s at 6 % = 1,080 m/h
        expect(cl.vam).toBeLessThan(1150);
    });

    test('the table lists climbs and a chart click opens one', () => {
        const samples = rideAlong([[2000, 0], [3000, 6], [2000, 0]], {power: 150});   // below 88 % FTP: no intervals
        const analysis = analyseRide({samples, ftp: 250, weight: 75});
        document.body.innerHTML = '<interval-table></interval-table>';
        const el = document.querySelector('interval-table');
        el.data = {analysis, ftp: 250};
        expect(el.querySelectorAll('[data-climb]')).toHaveLength(1);
        expect(el.querySelector('[data-climb] .it-name').textContent).toBe('Climb 1');
        expect(el.querySelector('[data-climb] .it-climb').textContent).toMatch(/^Cat 3 · 3\.\d km · [56]\.\d %$/);
        expect(el.textContent).not.toMatch(/NaN|undefined|null/);
        expect(el.openAt(analysis.climbs[0].start + 50)).toBe(true);
        expect(el.querySelector('.it-row.is-climb.is-open .it-detail').textContent).toMatch(/Length.*Height.*Gradient.*VAM.*W\/kg/s);
        const zooms = [];
        el.addEventListener('interval-zoom', e => zooms.push(e.detail));
        el.querySelector('.is-climb [data-toggle]').click();       // closes
        el.querySelector('.is-climb [data-toggle]').click();       // opens and zooms
        expect(zooms).toEqual([{start: analysis.climbs[0].start, end: analysis.climbs[0].end}]);
    });
});

describe('the ride chart along time or distance', () => {
    let made;
    beforeAll(() => {
        made = [];
        RideChart.uPlot = class {
            constructor(opts, data, el) { this.opts = opts; this.data = data; this.root = document.createElement('div'); el.append(this.root); this.scales = {x: {}}; this.over = document.createElement('div'); made.push(this); }
            destroy() { this.root.remove(); } setSize() {} setSeries() {} setScale(k, v) { this.scales[k] = v; } setData(d) { this.data = d; }
            valToPos(v) { return v; }
        };
        global.ResizeObserver ??= class { observe() {} disconnect() {} };
    });
    beforeEach(() => { localStorage.clear(); made.length = 0; });

    function mount(samples) {
        document.body.innerHTML = '<ride-chart></ride-chart>';
        const el = document.querySelector('ride-chart');
        el.data = {samples, analysis: {hasPower: true, target: null, wbal: null, intervals: [], climbs: []}, ftp: 250};
        return el;
    }

    test('Distance puts km on the X axis, is remembered, and zooming finds the samples\' km', () => {
        const samples = rideAlong([[3000, 2]]);
        const el = mount(samples);
        expect(el.querySelector('.rc-xaxis').hidden).toBe(false);
        expect(made.at(-1).data[0][599]).toBe(599);                       // seconds
        el.querySelector('[data-x="distance"]').click();
        const plot = made.at(-1);
        expect(plot.data[0][599]).toBeCloseTo(2.995, 3);                   // km
        expect(plot.opts.axes[0].values(plot, [1, 2.5])).toEqual(['1', '2.5']);
        expect(localStorage.getItem('ride-chart:x')).toBe('distance');
        expect(el.querySelector('[data-x="distance"]').getAttribute('aria-pressed')).toBe('true');
        el.zoomTo(200, 300);
        expect(plot.scales.x.min).toBeCloseTo(samples[190].distance / 1000, 3);
        expect(plot.scales.x.max).toBeCloseTo(samples[310].distance / 1000, 3);
        expect(mount(samples) && made.at(-1).data[0][599]).toBeCloseTo(2.995, 3);   // a new chart starts along km
    });

    test('a ride without distance has no switch and runs along time', () => {
        localStorage.setItem('ride-chart:x', 'distance');
        const el = mount(rideAlong([[1000, 0]]).map(s => ({...s, distance: null})));
        expect(el.querySelector('.rc-xaxis').hidden).toBe(true);
        expect(made.at(-1).data[0][100]).toBe(100);
    });

    test('distance holds still through a pause, so the line doesn\'t stretch', () => {
        const samples = rideAlong([[1000, 0]]);
        for(let i = 50; i < 80; i++) samples[i] = {t: i, distance: null, altitude: null, power: null};
        localStorage.setItem('ride-chart:x', 'distance');
        mount(samples);
        const xs = made.at(-1).data[0];
        expect(xs[60]).toBe(xs[49]);
        expect(xs[80]).toBeGreaterThan(xs[49]);
    });
});
