/**
 * @jest-environment jsdom
 */
import { xf } from '../src/functions.js';
import {
    needsSpinDown,
    trainerEntry,
    nextSpinDownSetting,
    formatSpinDownSetting,
    formatSpinDownStatus,
    spinDownReminder,
    startSpinDown,
} from '../src/spin-down.js';
import '../src/views/data-views.js';

describe('spin-down reminder', () => {
    test('known trainers default to every 10 rides, others to off', () => {
        expect(needsSpinDown('Tacx Flux 12345')).toBe(true);
        expect(needsSpinDown('KICKR SNAP 1A2B')).toBe(true);
        expect(needsSpinDown('Tacx Neo 2T 4567')).toBe(false);
        expect(needsSpinDown('Elite Suito')).toBe(false);
        expect(trainerEntry({}, 'a', 'Tacx Flux 1')).toEqual({name: 'Tacx Flux 1', every: 10, rides: 0, at: null});
        expect(trainerEntry({}, 'b', 'Tacx Neo 2T').every).toBe(0);
        // a stored choice wins over the default
        expect(trainerEntry({spinDownTrainers: {b: {name: 'Tacx Neo 2T', every: 20}}}, 'b').every).toBe(20);
        expect(trainerEntry({spinDownTrainers: {a: {name: 'Tacx Flux 1', every: 0}}}, 'a').every).toBe(0);
    });

    test('formatting and due check', () => {
        expect(nextSpinDownSetting(10)).toBe(15);
        expect(nextSpinDownSetting(30)).toBe(0);
        expect(formatSpinDownSetting(0)).toBe('Off');
        expect(formatSpinDownSetting(10)).toBe('Every 10 rides');
        expect(formatSpinDownStatus({rides: 1, at: '2026-11-01'})).toMatch(/^1 ride since /);
        expect(formatSpinDownStatus({rides: 0, at: null})).toBe('Not marked');
        expect(spinDownReminder({every: 10, rides: 9})).toBeNull();
        expect(spinDownReminder({every: 10, rides: 10})).toMatch(/10 rides since/);
        expect(spinDownReminder({every: 0, rides: 50})).toBeNull();
    });

    function setup(sources) {
        const toasts = [];
        const patches = [];
        const states = [];
        const svc = startSpinDown({xf});
        xf.sub('ui:toast', t => toasts.push(t));
        xf.sub('sources', p => patches.push(p));
        xf.sub('spin-down:state', s => states.push(s));
        xf.dispatch('db:sources', {sources});
        return {toasts, patches, states, stop: () => svc.stop()};
    }

    const flux = {identifier: 'ble:controllable', id: 'flux-1', name: 'Tacx Flux 1'};

    test('counts saved rides of 10+ minutes on the trainer that was connected', () => {
        const {patches, stop} = setup({spinDownTrainers: {'flux-1': {name: 'Tacx Flux 1', every: 10, rides: 3, at: null}}});
        try {
            xf.dispatch('sensor:connected', flux);
            xf.dispatch('db:elapsed', {elapsed: 1800});
            xf.dispatch('activity:save:success');
            expect(patches.at(-1).spinDownTrainers['flux-1']).toMatchObject({rides: 4});

            patches.length = 0;
            xf.dispatch('db:elapsed', {elapsed: 300});
            xf.dispatch('db:elapsed', {elapsed: 0}); // the app resets elapsed on save
            xf.dispatch('activity:save:success');
            expect(patches).toEqual([]);

            // trainer gone before the next ride: not counted
            xf.dispatch('ble:controllable:disconnected');
            xf.dispatch('db:elapsed', {elapsed: 1800});
            xf.dispatch('activity:save:success'); // ends the ride that had the trainer
            patches.length = 0;
            xf.dispatch('activity:save:success');
            expect(patches).toEqual([]);
        } finally { stop(); }
    });

    test('reminds on connect only for a trainer that is due', () => {
        const {toasts, stop} = setup({spinDownTrainers: {'flux-1': {name: 'Tacx Flux 1', every: 10, rides: 12, at: null}}});
        try {
            xf.dispatch('sensor:connected', {identifier: 'ble:controllable', id: 'neo-1', name: 'Tacx Neo 2T'});
            expect(toasts).toHaveLength(0);
            xf.dispatch('sensor:connected', {identifier: 'ble:heartRateMonitor', id: 'hr', name: 'HRM-Pro'});
            expect(toasts).toHaveLength(0);
            xf.dispatch('sensor:connected', flux);
            expect(toasts).toHaveLength(1);
            expect(toasts[0]).toMatchObject({tone: 'warn'});
            expect(toasts[0].text).toMatch(/12 rides/);
        } finally { stop(); }
    });

    test('card actions change only the connected trainer', () => {
        const {patches, stop} = setup({spinDownTrainers: {other: {name: 'KICKR', every: 5, rides: 7, at: null}}});
        try {
            xf.dispatch('ui:spinDownDone'); // no trainer: ignored
            expect(patches).toEqual([]);
            xf.dispatch('sensor:connected', flux);
            xf.dispatch('ui:spinDownEvery');
            expect(patches.at(-1).spinDownTrainers['flux-1'].every).toBe(15);
            expect(patches.at(-1).spinDownTrainers.other).toMatchObject({rides: 7});
            xf.dispatch('ui:spinDownDone');
            expect(patches.at(-1).spinDownTrainers['flux-1']).toMatchObject({rides: 0});
            expect(patches.at(-1).spinDownTrainers['flux-1'].at).toMatch(/^\d{4}-\d{2}-\d{2}$/);
        } finally { stop(); }
    });

    test('the Smart Trainer card panel shows only while a trainer is connected', () => {
        const panel = document.createElement('spin-down-panel');
        document.body.append(panel);
        const {stop} = setup({});
        try {
            expect(panel.hidden).toBe(true);
            xf.dispatch('sensor:connected', flux);
            expect(panel.hidden).toBe(false);
            expect(panel.textContent).toMatch(/Every 10 rides/);
            expect(panel.textContent).toMatch(/Not marked/);
            xf.dispatch('ble:controllable:disconnected');
            expect(panel.hidden).toBe(true);
        } finally { stop(); panel.remove(); }
    });
});
