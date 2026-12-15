/**
 * @jest-environment jsdom
 */
import { hrvRangeOn, sortedDays } from '../../src/training/wellness.js';
import { fmtDay } from '../../src/views/training/format.js';
import { dayToDate } from '../../src/training/dates.js';
import { setLocale, dateLocale } from '../../src/i18n/index.js';

// shortcuts taken for speed give what the slow way gave

describe('hrvRangeOn over a list already in order', () => {
    const night = (i, hrv) => ({day: new Date(Date.UTC(2026, 0, 1 + i)).toISOString().slice(0, 10), hrv});
    const nights = Array.from({length: 120}, (_, i) => night(i, 50 + ((i * 7) % 13)));

    test('the same ranges for every day as from the list unsorted; the list left as it was', () => {
        const shuffled = [...nights].reverse();
        shuffled.splice(3, 0, {hrv: 60}, null);              // not days: left out
        const sorted = sortedDays(shuffled);
        const copy = JSON.stringify(sorted);
        for(const d of nights) expect(hrvRangeOn(d.day, sorted)).toEqual(hrvRangeOn(d.day, shuffled));
        expect(JSON.stringify(sorted)).toBe(copy);
    });

    test('two nights on one day: in the order given, as sorting kept them', () => {
        const twice = [night(0, 50), ...nights.slice(1, 40), {...night(20, 99), hrvBaseline: {low: 40, high: 70}}];
        const sorted = sortedDays(twice);
        for(const d of nights.slice(0, 40)) expect(hrvRangeOn(d.day, sorted)).toEqual(hrvRangeOn(d.day, twice));
    });
});

describe('fmtDay with one formatter per language and options', () => {
    const OPTS = [undefined, {weekday: 'long', day: 'numeric', month: 'long'}, {day: 'numeric', month: 'short', year: 'numeric'}, {month: 'short'}, {hour: '2-digit'}, {}];
    afterAll(() => setLocale('en', {persist: false}));

    test.each(['en', 'fr', 'nl'])('as toLocaleDateString (%s), also again and for a day that isn\'t one', (locale) => {
        setLocale(locale, {persist: false});
        for(const opts of OPTS) {
            for(const day of ['2026-12-15', '2024-02-29', 'not-a-day']) {
                const expected = dayToDate(day).toLocaleDateString(dateLocale(), opts ?? {weekday: 'short', day: 'numeric', month: 'short'});
                expect(fmtDay(day, opts)).toBe(expected);
                expect(fmtDay(day, opts)).toBe(expected);
            }
        }
    });
});
