// Auto-pause: by power on the trainer, by speed outdoors (or cadence), as the rider chose.
import { createAutoPause } from '../src/auto-pause.js';

function rig(sources = {}) {
    const calls = [];
    const state = {started: true, paused: false};
    const ap = createAutoPause({
        pause: () => { calls.push('pause'); state.started = false; state.paused = true; },
        resume: () => { calls.push('resume'); state.started = true; state.paused = false; },
    });
    ap.configure(sources);
    const tick = (watts = 0, n = 1) => { for(let i = 0; i < n; i++) ap.tick({watts, ...state, enabled: true}); };
    return {ap, calls, state, tick};
}

test('outdoors without power: 0 W pauses nothing; a stop below 3 km/h does, and riding on goes on', () => {
    const {ap, calls, tick} = rig();
    ap.speed(8);                 // 29 km/h from GPS
    tick(0, 10);
    expect(calls).toEqual([]);   // before: 0 W paused an outdoor ride after 4 s
    ap.speed(0.5);               // 1.8 km/h: a red light
    tick(0, 3);
    expect(calls).toEqual([]);
    tick(0, 1);
    expect(calls).toEqual(['pause']);
    ap.speed(4);
    tick(0, 1);
    expect(calls).toEqual(['pause']);
    tick(0, 1);
    expect(calls).toEqual(['pause', 'resume']);
});

test('on the trainer power rules: 4 s at 0 W pauses, above 40 W goes on at once', () => {
    const {ap, calls, tick} = rig();
    ap.speed(9);
    tick(200, 5);
    tick(0, 4);
    expect(calls).toEqual(['pause']);
    tick(30, 3);
    expect(calls).toEqual(['pause']);
    tick(150, 1);
    expect(calls).toEqual(['pause', 'resume']);
});

test('chosen: cadence, or speed below the rider\'s own threshold', () => {
    const c = rig({autoPauseBy: 'cadence'});
    c.ap.cadence(85);
    c.tick(200, 5);
    c.ap.cadence(0);
    c.tick(200, 4);
    expect(c.calls).toEqual(['pause']);
    const s = rig({autoPauseBy: 'speed', autoPauseKmh: 8});
    s.ap.speed(7 / 3.6);         // 7 km/h: below 8
    s.tick(250, 4);
    expect(s.calls).toEqual(['pause']);
    expect([s.ap.by, s.ap.kmh]).toEqual(['speed', 8]);
});

test('a pause by hand stays; switched off: nothing', () => {
    const {ap, calls, state, tick} = rig({autoPauseBy: 'speed'});
    ap.speed(0);
    state.started = false; state.paused = true;
    ap.manual();
    ap.speed(10);
    tick(0, 5);
    expect(calls).toEqual([]);
    const off = rig();
    off.ap.speed(0);
    off.ap.tick({watts: 0, started: true, paused: false, enabled: false});
    for(let i = 0; i < 6; i++) off.ap.tick({watts: 0, started: true, paused: false, enabled: false});
    expect(off.calls).toEqual([]);
});
