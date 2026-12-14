/**
 * @jest-environment jsdom
 */
import './browser-stubs.js';
import '../../src/views/training/feed.js';

const ride = (id, day) => ({id, day, start: Date.parse(`${day}T09:00:00Z`), name: id, duration: 3600, tss: 50, zoneSeconds: [600, 3000]});

describe('<activity-feed> notes', () => {
    test('a ride shows its own notes and its day\'s comments, the latest as a preview; the bar under both parts', () => {
        const el = document.createElement('activity-feed');
        document.body.append(el);
        el.data = {
            summaries: [ride('a', '2026-11-30'), ride('b', '2026-11-30')],
            comments: [
                {id: '1', day: '2026-11-30', rideId: 'a', text: 'Legs heavy', createdAt: 1, role: 'athlete', author: {name: 'DJ'}},
                {id: '2', day: '2026-11-30', rideId: null, text: 'Rest tomorrow', createdAt: 2, role: 'coach', author: {name: 'Anna'}},
                {id: '3', day: '2026-11-30', rideId: 'a', text: 'Even reps.', createdAt: 3, role: 'ai', author: {name: 'DJ'}},
            ],
        };
        const a = el.querySelector('df-activity-row.af-item[data-analyse="a"]'), b = el.querySelector('df-activity-row.af-item[data-analyse="b"]');
        expect(a.querySelector('.af-notes').textContent).toContain('3');
        expect(a.querySelector('.af-latest').textContent).toMatch(/AI:\s+Even reps\./);
        expect(b.querySelector('.af-notes').textContent).toContain('1');       // only the day's comment
        expect(a.querySelector(':scope > df-zone-bar.df-activity-row__zones')).not.toBeNull();
        expect(a.querySelector('[data-day]')).toBeNull();                     // the whole card opens the ride
    });
});

describe('<activity-feed> order', () => {
    test('newest day first; a start time that disagrees with its day doesn\'t move a ride', () => {
        const el = document.createElement('activity-feed');
        document.body.append(el);
        const at = (id, day, start) => ({...ride(id, day), start});
        el.data = {summaries: [
            at('old', '2024-06-17', Date.UTC(2027, 0, 1)),        // a start gone wrong
            at('new', '2026-12-14', Date.UTC(2026, 11, 14, 22)),
            at('mid', '2026-12-05', Date.UTC(2026, 11, 5, 9)),
        ], comments: []};
        const ids = [...el.querySelectorAll('df-activity-row.af-item')].map(r => r.dataset.analyse);
        expect(ids).toEqual(['new', 'mid', 'old']);
    });
});
