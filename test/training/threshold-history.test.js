/**
 * @jest-environment jsdom
 */
import { createThresholdHistory, FIRST_DAY } from '../../src/training/threshold-history.js';
import { thresholds, thresholdHistory, thresholdsOn } from '../../src/training/rider-thresholds.js';
import { xf } from '../../src/functions.js';

const ride = (day, extra = {}) => ({id: `r-${day}`, day, start: Date.parse(`${day}T08:00:00Z`), ...extra});

describe('the rider\'s thresholds through time', () => {
    beforeEach(() => localStorage.clear());

    test('nothing known: every value is null, and nothing is recorded before the seed', () => {
        const h = createThresholdHistory({today: () => '2026-12-15'});
        expect(h.on('2026-06-01')).toEqual({ftp: null, cycling: null, running: null, runningPace: null});
        expect(h.record({ftp: 250})).toBe(false);
        expect(h.list()).toEqual([]);
    });

    test('a ride recorded today with another FTP: today\'s value starts today, so a change made later today stays', () => {
        const h = createThresholdHistory({today: () => '2026-12-15'});
        h.seed([ride('2026-12-15', {ftp: 240})], {ftp: 250});
        expect(h.list().every(e => e.day <= '2026-12-15')).toBe(true);
        expect(h.on('2026-12-15').ftp).toBe(250);
        expect(h.record({ftp: 260})).toBe(true);
        expect(h.on('2026-12-16').ftp).toBe(260);
    });

    test('seeded from the FTP the rides recorded here had, then today\'s from the day after the last ride with another', () => {
        const changes = [];
        const h = createThresholdHistory({today: () => '2026-12-15', onChange: d => changes.push(d)});
        expect(h.seed([
            ride('2026-03-10', {ftp: 230, lthr: 165}),
            ride('2026-02-01', {ftp: 220}),
            ride('2026-05-02', {ftp: 230, sport: 'run', lthr: 175, runningPace: 300}),
            ride('2026-08-20', {ftp: 245}),
        ], {ftp: 260, cycling: 168, running: 175, runningPace: 290})).toBe(true);
        expect(h.on('2025-12-31').ftp).toBe(220);       // before the first: the oldest known
        expect(h.on('2026-02-01').ftp).toBe(220);
        expect(h.on('2026-04-01').ftp).toBe(230);
        expect(h.on('2026-08-20').ftp).toBe(245);
        expect(h.on('2026-08-21').ftp).toBe(260);       // today's, from the day after the last ride
        expect(h.on('2026-12-15')).toEqual({ftp: 260, cycling: 168, running: 175, runningPace: 290});
        expect(h.on('2026-03-10')).toEqual({ftp: 230, cycling: 165, running: 175, runningPace: 300});
        // each value on its own: the cycling threshold changed after the last ride that had it
        expect(h.on('2026-04-01')).toEqual({ftp: 230, cycling: 168, running: 175, runningPace: 300});
        expect(h.on('2026-05-03').runningPace).toBe(290);
        expect(changes).toEqual(['2026-02-01']);
        // once only
        expect(h.seed([ride('2026-01-01', {ftp: 100})], {ftp: 999})).toBe(false);
        expect(h.on('2026-01-01').ftp).toBe(220);
    });

    test('without rides, today\'s values stand for every day', () => {
        const h = createThresholdHistory({today: () => '2026-12-15'});
        h.seed([], {ftp: 250, cycling: 170});
        expect(h.list()).toEqual([{day: FIRST_DAY, ftp: 250, cycling: 170}]);
        expect(h.on('2019-01-01').ftp).toBe(250);
    });

    test('a change is kept with its day; the same value again is nothing', () => {
        const changes = [];
        let day = '2026-12-01';
        const h = createThresholdHistory({today: () => day, onChange: d => changes.push(d)});
        h.seed([], {ftp: 250});
        changes.length = 0;
        expect(h.record({ftp: 250})).toBe(false);
        day = '2026-12-10';
        expect(h.record({ftp: 270, running: 176})).toBe(true);
        expect(h.record({ftp: 275})).toBe(true);   // the same day again: one entry
        expect(h.on('2026-12-09').ftp).toBe(250);
        expect(h.on('2026-12-10')).toEqual({ftp: 275, cycling: null, running: 176, runningPace: null});
        expect(h.list().filter(e => e.day === '2026-12-10')).toEqual([{day: '2026-12-10', ftp: 275, running: 176}]);
        expect(changes).toEqual(['2026-12-10', '2026-12-10']);
        // nonsense is ignored
        expect(h.record({ftp: 'abc', cycling: 400, runningPace: null})).toBe(false);
    });

    test('kept per rider, and read back after a restart', () => {
        const a = createThresholdHistory({key: k => `a:${k}`, today: () => '2026-12-15'});
        a.seed([], {ftp: 300});
        const b = createThresholdHistory({key: k => `b:${k}`, today: () => '2026-12-15'});
        expect(b.seeded()).toBe(false);
        expect(b.on('2026-12-15').ftp).toBeNull();
        const again = createThresholdHistory({key: k => `a:${k}`, today: () => '2026-12-15'});
        expect(again.on('2026-12-15').ftp).toBe(300);
        localStorage.setItem('a:training:thresholdHistory', '{broken');
        expect(createThresholdHistory({key: k => `a:${k}`}).list()).toEqual([]);
    });

    test('a day asked for again: the same values, following every change, the rider and the answer\'s own copy', () => {
        let rider = 'a';
        const h = createThresholdHistory({key: k => `${rider}:${k}`, today: () => '2026-12-15'});
        expect(h.on('2026-06-01').ftp).toBeNull();
        h.seed([ride('2026-01-10', {ftp: 240})], {ftp: 250});
        expect(h.on('2026-01-10').ftp).toBe(240);
        expect(h.on('2026-06-01').ftp).toBe(250);
        const got = h.on('2026-06-01');
        got.ftp = 1;
        expect(h.on('2026-06-01').ftp).toBe(250);
        h.record({ftp: 230}, '2026-03-01');
        expect(h.on('2026-06-01').ftp).toBe(230);
        expect(h.on('2026-02-01').ftp).toBe(250);
        rider = 'b';
        expect(h.on('2026-06-01').ftp).toBeNull();
        rider = 'a';
        expect(h.on('2026-06-01').ftp).toBe(230);
        expect(h.on('not a day')).toEqual(h.on('2026-12-15'));
    });
});

describe('thresholdsOn (rider-thresholds.js)', () => {
    beforeEach(() => localStorage.clear());

    test('the history\'s values on the day; today\'s for what it doesn\'t know; changes announced with their day', () => {
        thresholds.setOwn({cycling: 170, running: 178, runningPace: 300}, {silent: true});
        expect(thresholdsOn('2026-01-01', 250)).toEqual({ftp: 250, cycling: 170, running: 178, runningPace: 300});
        const days = [];
        xf.sub('training:threshold-history', d => days.push(d));
        thresholdHistory.seed([{id: 'r', day: '2026-03-01', start: Date.parse('2026-03-01T08:00:00Z'), ftp: 220}], {ftp: 250});
        expect(thresholdsOn('2026-03-01', 250).ftp).toBe(220);
        expect(thresholdsOn('2026-03-02', 250).ftp).toBe(250);
        expect(thresholdsOn('2026-03-01', 250).cycling).toBe(170);
        expect(days).toEqual(['2026-03-01']);
    });
});
