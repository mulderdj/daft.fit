/**
 * @jest-environment jsdom
 */
import { analyseRide } from '../../src/analysis/ride.js';
import '../../src/views/analysis/interval-table.js';
const { FTP, workout, rideOf, steady } = require('./fixtures.js');

const base = {ftp: FTP, wprime: 20000, lthr: 170, summaries: []};
function table(analysis) {
    document.body.innerHTML = '<interval-table></interval-table>';
    const el = document.querySelector('interval-table');
    el.data = {analysis, ftp: FTP};
    return el;
}

describe('the intervals table', () => {
    test('a line per interval, recoveries folded away until asked for, numbers in place', () => {
        const w = workout(), {samples, pauses} = rideOf(w);
        const el = table(analyseRide({...base, samples, pauses, workout: w}));
        expect(el.querySelectorAll('[data-iv]')).toHaveLength(5);
        el.querySelector('[data-rests]').click();
        expect(el.querySelectorAll('[data-iv]')).toHaveLength(12);
        expect(el.querySelector('[data-rests]').textContent).toMatch(/Hide recoveries \(7\)/);
        expect(el.querySelectorAll('.it-row.is-work')).toHaveLength(5);
        expect(el.querySelector('.it-row.is-work').textContent).toMatch(/Rep 1/);
        expect(el.querySelector('.it-row.is-work').textContent).toMatch(/27\d/);       // ~275 W
        expect(el.textContent).not.toMatch(/NaN|undefined|null/);
    });

    test('planned against actual: target, difference and status only for a workout', () => {
        const w = workout(), {samples, pauses} = rideOf(w, {stopAt: 1560 + 90});
        const el = table(analyseRide({...base, samples, pauses, workout: w}));
        expect(el.querySelector('.it-row.is-work .it-avg').textContent).toMatch(/\d+ \/ \d+ W/);   // average / target
        expect(el.textContent).toMatch(/Cut short/);
        expect(el.textContent).toMatch(/Skipped/);
        const detected = table(analyseRide({...base, samples: rideOf(workout()).samples, pauses: []}));
        expect(detected.querySelector('.it-row.is-work .it-avg').textContent).not.toMatch(/\//);
        expect(detected.querySelector('.it-source').textContent).toMatch(/found from your power/i);
    });

    test('a row\'s button asks the chart to zoom to it', () => {
        const w = workout(), {samples, pauses} = rideOf(w);
        const el = table(analyseRide({...base, samples, pauses, workout: w}));
        const zooms = [];
        el.addEventListener('interval-zoom', e => zooms.push(e.detail));
        el.querySelector('.it-row.is-work [data-zoom]').click();
        expect(zooms).toEqual([{start: 300, end: 540}]);
    });

    test('a tap opens one interval\'s details at a time; a second tap closes them', () => {
        const w = workout(), {samples, pauses} = rideOf(w);
        const el = table(analyseRide({...base, samples, pauses, workout: w}));
        const [first, second] = el.querySelectorAll('.it-row.is-work [data-toggle]');
        first.click();
        expect(el.querySelectorAll('.it-detail')).toHaveLength(1);
        expect(el.querySelector('.it-row.is-open .it-detail').textContent).toMatch(/NP.*On target.*HR drift.*Cadence/s);
        el.querySelectorAll('.it-row.is-work [data-toggle]')[1].click();
        expect(el.querySelectorAll('.it-detail')).toHaveLength(1);
        expect(el.querySelector('.it-row.is-open .it-name').textContent).toBe('Rep 2');
        el.querySelector('.it-row.is-open [data-toggle]').click();
        expect(el.querySelectorAll('.it-detail')).toHaveLength(0);
        expect(second).toBeTruthy();
    });

    test('a click on the chart opens the interval holding that second, a recovery too', () => {
        const w = workout(), {samples, pauses} = rideOf(w);
        const el = table(analyseRide({...base, samples, pauses, workout: w}));
        expect(el.openAt(400)).toBe(true);                          // in rep 1 (300–540)
        expect(el.querySelector('.it-row.is-open .it-name').textContent).toBe('Rep 1');
        expect(el.openAt(560)).toBe(true);                          // the recovery after it
        expect(el.querySelector('.it-row.is-open .it-name').textContent).toBe('Recovery');
        expect(el.querySelector('[data-rests]').getAttribute('aria-pressed')).toBe('true');
    });

    test('no intervals: says so', () => {
        const el = table(analyseRide({...base, samples: steady({seconds: 3600, power: 150}), pauses: []}));
        expect(el.textContent).toMatch(/No intervals/);
    });

    test('times as m:ss, and a change that rounds to nothing is ±0, not −0', () => {
        const w = workout(), {samples, pauses} = rideOf(w);
        const el = table(analyseRide({...base, samples, pauses, workout: w}));
        expect(el.querySelector('.it-row.is-work [data-l="Time"]').textContent).toBe('4:00');
        expect(el.textContent).not.toMatch(/[−-]0 %/);
    });

    test('no power and no laps: says there is no power to find efforts from', () => {
        const el = table(analyseRide({...base, samples: steady({withPower: false}), pauses: []}));
        expect(el.textContent).toMatch(/no power/i);
        expect(el.textContent).not.toMatch(/88 %/);
    });
});
