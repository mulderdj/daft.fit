/**
 * @jest-environment jsdom
 */
const mockState = {rsvps: new Map(), file: null};
const mockHistory = {added: [], updated: [], planEntries: async () => []};
jest.mock('../../src/daft-backend/index.js', () => ({
    get shareCircles() {
        return {rsvps: () => mockState.rsvps, isMine: x => x.author === 'me', get: () => ({name: 'Crew'}), fetchFile: async () => mockState.file};
    },
}));
jest.mock('../../src/training/history.js', () => ({history: {
    planEntries: (...a) => mockHistory.planEntries(...a),
    addGoalEvent: async (day, event, id) => { mockHistory.added.push({day, event, id}); return {id: 'e1'}; },
    updateGoalEvent: async (id, patch) => { mockHistory.updated.push({id, patch}); },
}}));

import { setLocale } from '../../src/i18n/index.js';
import { goingTo, readRoute, planGroupRide } from '../../src/views/group-rides.js';

const C = 'c'.repeat(32), P = 'd'.repeat(32);
const ride = (author) => ({circle: C, post: P, author, by: 'Ann', type: 'ride', ride: {title: 'Loop', startAt: 1, place: '', route: null}});
const answers = list => new Map([[`30078:${'ab'.repeat(32)}:daft.fit:circle:${C}:${P}`, list]]);

beforeEach(() => setLocale('en'));

describe('group rides', () => {
    test('who comes: the organiser unless they said no, and the members who said going', () => {
        mockState.rsvps = answers([{author: 'me', by: 'Me', answer: 'no'}, {author: 'cas', by: 'Cas', answer: 'going'}]);
        expect(goingTo(ride('ab'.repeat(32)))).toEqual({going: [{author: 'ab'.repeat(32), by: 'Ann'}, {author: 'cas', by: 'Cas'}], mine: 'no'});
        mockState.rsvps = answers([{author: 'ab'.repeat(32), by: 'Ann', answer: 'no'}]);
        expect(goingTo(ride('ab'.repeat(32))).going).toEqual([]);
    });

    test('the organiser is going unless they said otherwise', () => {
        mockState.rsvps = new Map();
        expect(goingTo(ride('me')).mine).toBe('going');
    });

    test('a route: .gpx read for its distance, climb and track; anything else refused', () => {
        const gpx = `<gpx><metadata><name>Hill loop</name></metadata><trk><trkseg>
            <trkpt lat="52.0" lon="5.0"><ele>10</ele></trkpt><trkpt lat="52.01" lon="5.0"><ele>60</ele></trkpt><trkpt lat="52.02" lon="5.0"><ele>20</ele></trkpt>
            </trkseg></trk></gpx>`;
        const r = readRoute(new TextEncoder().encode(gpx), 'hill.gpx');
        expect(r.format).toBe('gpx');
        expect(r.name).toBe('Hill loop');
        expect(Math.round(r.distanceM / 10)).toBe(222);
        expect(Math.round(r.climbM)).toBe(50);
        expect(r.track[1]).toEqual(expect.objectContaining({lat: 52.01, lon: 5}));
        expect(() => readRoute(new TextEncoder().encode('hello'), 'notes.txt')).toThrow(/not a route file/);
    });

    test('in the calendar at once; its route goes on the event once it is here', async () => {
        const pts = Array.from({length: 20}, (_, i) => `<trkpt lat="${45.2 + i * 0.001}" lon="5.7"><ele>${300 + i * 5}</ele></trkpt>`).join('');
        mockState.file = new TextEncoder().encode(`<?xml version="1.0"?><gpx version="1.1" xmlns="http://www.topografix.com/GPX/1/1"><trk><name>Loop</name><trkseg>${pts}</trkseg></trk></gpx>`);
        const n = {...ride('me'), ride: {title: 'Loop', startAt: Date.UTC(2026, 11, 20, 8), place: 'Church', route: {sha256: 'a'.repeat(64), key: 'k', format: 'gpx', name: 'Loop', distanceM: 2100, climbM: 95}}};
        await planGroupRide(n);
        expect(mockHistory.added).toHaveLength(1);
        expect(mockHistory.added[0].event.route).toBeUndefined();
        await new Promise(r => setTimeout(r, 0)); await new Promise(r => setTimeout(r, 0));
        expect(mockHistory.updated).toHaveLength(1);
        expect(mockHistory.updated[0].id).toBe('e1');
        expect(mockHistory.updated[0].patch.route).toMatchObject({name: 'Loop', distanceM: 2100, climbM: 95});
        expect(mockHistory.updated[0].patch.route.elevation[0]).toBe(300);
    });
});
