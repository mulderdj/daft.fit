/**
 * @jest-environment jsdom
 */
// The Android app's ride service: started with a ride, its notification
// updated about once a second, stopped once the ride is saved or discarded,
// and its buttons doing what the ride's own buttons do.

jest.mock('@capacitor/core', () => ({registerPlugin: () => ({})}));

const { installRideService, refreshRideService } = require('../../src/platform/android/ride-service.js');

function fakeBus() {
    /** @type {Map<string, Function[]>} */
    const subs = new Map();
    const dispatched = [];
    return {
        dispatched,
        sub: (name, fn) => { subs.set(name, [...(subs.get(name) ?? []), fn]); },
        dispatch: (name, data) => { dispatched.push(name); (subs.get(name) ?? []).forEach(fn => fn(data)); },
        emit: (name, data) => (subs.get(name) ?? []).forEach(fn => fn(data)),
    };
}

function fakePlugin() {
    const plugin = {
        listener: null,
        start: jest.fn(async () => {}),
        update: jest.fn(async () => {}),
        stop: jest.fn(async () => {}),
        addListener: jest.fn(async (name, fn) => { plugin.listener = fn; return {remove: () => {}}; }),
    };
    return plugin;
}

function setup() {
    const bus = fakeBus();
    const plugin = fakePlugin();
    let clock = 0;
    installRideService({plugin, bus, now: () => clock});
    return {bus, plugin, tick: ms => { clock += ms; }};
}

describe('ride service', () => {
    test('starts with the ride, stays through a pause, stops once saved', () => {
        const {bus, plugin} = setup();
        bus.emit('db:watchStatus', 'stopped');
        expect(plugin.start).not.toHaveBeenCalled();

        bus.emit('db:watchStatus', 'started');
        expect(plugin.start).toHaveBeenCalledTimes(1);
        expect(plugin.start.mock.calls[0][0]).toMatchObject({title: 'Ride', pause: 'Pause', resume: 'Resume', lap: 'Lap'});

        bus.emit('db:watchStatus', 'paused');
        bus.emit('db:watchStatus', 'started');
        expect(plugin.start).toHaveBeenCalledTimes(1);

        bus.emit('db:watchStatus', 'stopped');   // saving: the service keeps going until it's done
        expect(plugin.stop).not.toHaveBeenCalled();
        bus.emit('activity:save:success');
        expect(plugin.stop).toHaveBeenCalledTimes(1);
        bus.emit('activity:discarded');
        expect(plugin.stop).toHaveBeenCalledTimes(1);
    });

    test('stops when the ride is discarded or its save failed', () => {
        const {bus, plugin} = setup();
        bus.emit('db:watchStatus', 'started');
        bus.emit('db:watchStatus', 'stopped');
        bus.emit('activity:discarded');
        expect(plugin.stop).toHaveBeenCalledTimes(1);

        bus.emit('db:watchStatus', 'started');
        expect(plugin.start).toHaveBeenCalledTimes(2);
        bus.emit('activity:save:fail');
        expect(plugin.stop).toHaveBeenCalledTimes(2);
    });

    test('notification updates: at most about once a second, never the same twice', () => {
        const {bus, plugin, tick} = setup();
        bus.emit('db:watchStatus', 'started');
        expect(plugin.update).toHaveBeenCalledTimes(1);   // the status, at once
        expect(plugin.update.mock.calls[0][0]).toEqual({elapsed: 0, power: -1, hr: -1, paused: false, title: 'Ride'});

        tick(1000);
        bus.emit('db:elapsed', 1);
        expect(plugin.update).toHaveBeenCalledTimes(2);

        tick(200);
        bus.emit('db:power1s', 251.4);
        bus.emit('db:heartRate', 140);
        expect(plugin.update).toHaveBeenCalledTimes(2);   // too soon

        tick(800);
        bus.emit('db:elapsed', 2);
        expect(plugin.update).toHaveBeenCalledTimes(3);
        expect(plugin.update.mock.calls[2][0]).toEqual({elapsed: 2, power: 251, hr: 140, paused: false, title: 'Ride'});

        tick(1000);
        bus.emit('db:power1s', 251);   // unchanged
        expect(plugin.update).toHaveBeenCalledTimes(3);

        bus.emit('db:watchStatus', 'paused');   // a status change doesn't wait
        expect(plugin.update).toHaveBeenCalledTimes(4);
        expect(plugin.update.mock.calls[3][0].paused).toBe(true);
    });

    test('no updates before a ride or after it', () => {
        const {bus, plugin, tick} = setup();
        bus.emit('db:elapsed', 5);
        expect(plugin.update).not.toHaveBeenCalled();
        bus.emit('db:watchStatus', 'started');
        bus.emit('db:watchStatus', 'stopped');
        bus.emit('activity:save:success');
        const n = plugin.update.mock.calls.length;
        tick(5000);
        bus.emit('db:power1s', 300);
        expect(plugin.update).toHaveBeenCalledTimes(n);
    });

    test('title: the running workout\'s name, else Ride', () => {
        const {bus, plugin, tick} = setup();
        bus.emit('db:workout', {meta: {name: 'Over-unders'}});
        bus.emit('db:watchStatus', 'started');
        expect(plugin.start.mock.calls[0][0].title).toBe('Ride');   // loaded, not started
        tick(1000);
        bus.emit('db:workoutStatus', 'started');
        expect(plugin.update.mock.calls.at(-1)[0].title).toBe('Over-unders');
    });

    test('Pause, Resume and Lap do what the ride\'s buttons do', async () => {
        const {bus, plugin} = setup();
        await Promise.resolve();
        expect(plugin.addListener).toHaveBeenCalledWith('action', expect.any(Function));

        bus.emit('db:watchStatus', 'started');
        plugin.listener({action: 'lap'});
        plugin.listener({action: 'resume'});    // not paused: nothing
        plugin.listener({action: 'pause'});
        expect(bus.dispatched).toEqual(['ui:watchLap', 'ui:watchPause']);

        bus.emit('db:watchStatus', 'paused');
        plugin.listener({action: 'lap'});       // paused: no lap
        plugin.listener({action: 'resume'});
        expect(bus.dispatched).toEqual(['ui:watchLap', 'ui:watchPause', 'ui:watchStart', 'ui:workoutStart']);

        plugin.listener({action: 'bogus'});
        expect(bus.dispatched).toHaveLength(4);
    });

    test('refresh starts the running service again (GPS just turned on), not an idle one', () => {
        const {bus, plugin} = setup();
        refreshRideService();
        expect(plugin.start).not.toHaveBeenCalled();
        bus.emit('db:watchStatus', 'started');
        refreshRideService();
        expect(plugin.start).toHaveBeenCalledTimes(2);
    });

    test('a failing plugin only warns', async () => {
        const warn = jest.spyOn(console, 'warn').mockImplementation(() => {});
        const bus = fakeBus();
        const plugin = fakePlugin();
        plugin.start.mockRejectedValue(new Error('no service'));
        installRideService({plugin, bus, now: () => 0});
        bus.emit('db:watchStatus', 'started');
        await new Promise(r => setTimeout(r, 0));
        expect(warn).toHaveBeenCalled();
        warn.mockRestore();
    });
});
