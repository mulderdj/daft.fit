/**
 * @jest-environment jsdom
 */
const mockPlatform = {android: true};
jest.mock('../../src/platform/index.js', () => ({get platform() { return mockPlatform; }}));

import { xf } from '../../src/functions.js';
import { setLocale, t } from '../../src/i18n/index.js';
import { seen, notifyState } from '../../src/notify/settings.js';
import { reminderDigest, runDue, startBackground } from '../../src/background/app.js';
import { lastRunText } from '../../src/views/background-settings.js';
import { bgSettings } from '../../src/background/settings.js';
import { today, addDays } from '../../src/training/dates.js';
import '../../src/views/background-settings.js';

const flush = async () => { for(let i = 0; i < 12; i++) await Promise.resolve(); };
const workout = {id: 'w1', meta: {name: 'Sweet spot'}, intervals: [{duration: 3600, steps: [{duration: 3600, power: 0.9}]}]};

beforeEach(() => {
    localStorage.clear();
    document.body.innerHTML = '';
    setLocale('en', {persist: false});
});

describe('reminderDigest', () => {
    test('the coming days\' planned workouts, not the done or deleted', () => {
        const entries = [
            {id: 'a', day: '2026-12-15', workout},
            {id: 'b', day: '2026-12-16', name: 'Easy spin'},
            {id: 'c', day: '2026-12-17', workout, rideId: 'r1'},
            {id: 'd', day: '2026-12-18', workout, deleted: true},
            {id: 'e', day: '2026-12-30', workout},
        ];
        const out = reminderDigest(entries, '2026-12-15', 7, 250);
        expect(out.map(r => [r.day, r.id, r.title])).toEqual([
            ['2026-12-15', '2026-12-15:a', 'Today: Sweet spot'],
            ['2026-12-16', '2026-12-16:b', 'Today: Easy spin'],
        ]);
    });
});

describe('runDue', () => {
    test('due when never run or the interval has passed', () => {
        const now = Date.parse('2026-12-15T12:00:00Z');
        expect(runDue(null, 3, now)).toBe(true);
        expect(runDue({at: '2026-12-15T10:00:00Z'}, 3, now)).toBe(false);
        expect(runDue({at: '2026-12-15T09:00:00Z'}, 3, now)).toBe(true);
    });
});

describe('Android', () => {
    test('a run the worker asks for is answered with done; reminders shown with no page are told', async () => {
        const day = today();
        const plugin = {
            done: jest.fn(async () => {}),
            configure: jest.fn(async () => {}),
            takeShown: jest.fn(async () => ({shown: [{day, id: `${day}:a`}, {day: addDays(day, -1), id: 'old'}]})),
        };
        startBackground({plugin, planEntries: async () => [{id: 'a', day, name: 'Easy spin'}], ftp: async () => 250});
        await flush();
        expect(seen.has(`workout:${day}:a`)).toBe(true);
        expect(notifyState.get().reminderDay).toBe(day);

        window.dispatchEvent(new CustomEvent('daft:background-run', {detail: {id: 'run-1', reason: 'android'}}));
        for(let i = 0; i < 5; i++) await flush();
        // no rider in this test page: the run says so, and the worker hears it
        expect(plugin.done).toHaveBeenCalledWith({id: 'run-1', result: {ran: false, skipped: 'no-rider'}});
        // after a run, the plugin hears the settings and the coming reminders
        expect(plugin.configure).toHaveBeenLastCalledWith(expect.objectContaining({
            on: true, everyH: 3, reminderOn: true, reminderAt: '07:30', remindedDay: day,
            reminders: [{day, id: `${day}:a`, title: 'Today: Easy spin', body: ''}],
        }));
    });
});

describe('<background-settings>', () => {
    test('the switch and the interval are stored and announced', async () => {
        const heard = [];
        xf.sub('background:settings', s => heard.push(s));
        const el = document.createElement('background-settings');
        document.body.append(el);
        const on = el.querySelector('[name="bgOn"]');
        const every = el.querySelector('[name="bgEvery"]');
        expect(on.checked).toBe(true);
        expect(every.value).toBe('3');
        expect([...every.options].map(o => o.value)).toEqual(['1', '3', '6', '12']);
        every.value = '6';
        every.dispatchEvent(new Event('change', {bubbles: true}));
        expect(bgSettings.get().everyH).toBe(6);
        // drawn again: the switch is a new element
        const on2 = el.querySelector('[name="bgOn"]');
        on2.checked = false;
        on2.dispatchEvent(new Event('change', {bubbles: true}));
        expect(bgSettings.get()).toEqual({on: false, everyH: 6});
        expect(heard).toEqual([{on: true, everyH: 6}, {on: false, everyH: 6}]);
        expect(el.querySelector('[name="bgEvery"]').disabled).toBe(true);
        expect(el.querySelector('[data-bg-last]').textContent).toBe('Has not run yet.');
    });

    test('the last run in a line', () => {
        const last = {ran: true, at: '2026-12-15T13:05:00Z', jobs: {
            sync: {ok: true, rides: 2}, plan: {ok: true, linked: 1}, challenges: {ok: true, graded: true, medals: 1},
            backup: {ok: true, written: true}, circles: {error: 'timeout'}, notify: {ok: true},
        }};
        const text = lastRunText(last, t, 'en-GB');
        expect(text).toMatch(/^Last run .+: rides imported: 2, planned workouts done: 1, medals earned: 1, backup written\. Not done: circles\.$/);
        expect(lastRunText({ran: true, at: '2026-12-15T13:05:00Z', jobs: {challenges: {ok: true, graded: false}}}, t, 'en-GB'))
            .toMatch(/: nothing new\.$/);
        expect(lastRunText(null, t)).toBe('Has not run yet.');
    });
});
