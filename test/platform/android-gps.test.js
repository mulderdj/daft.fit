/**
 * @jest-environment jsdom
 */
// The Android app's GPS: navigator.geolocation over the native plugin.

const mockPlugin = {
    callbacks: {},
    addWatcher: jest.fn(async (opts, cb) => { const id = `w${Object.keys(mockPlugin.callbacks).length + 1}`; mockPlugin.callbacks[id] = cb; return id; }),
    removeWatcher: jest.fn(async () => {}),
};
jest.mock('@capacitor/core', () => ({registerPlugin: () => mockPlugin}));

const { nativeGeolocation, installNativeGeolocation } = require('../../src/platform/android/gps.js');

const flush = () => new Promise(r => setTimeout(r, 0));

describe('native geolocation', () => {
    test('fixes arrive as browser positions, with no notification of their own', async () => {
        const seen = [];
        const id = nativeGeolocation.watchPosition(p => seen.push(p));
        await flush();
        const [opts] = mockPlugin.addWatcher.mock.calls[0];
        expect(opts.backgroundMessage).toBeUndefined();   // the ride's service keeps it going: one notification
        mockPlugin.callbacks.w1({latitude: 45.1, longitude: 5.7, accuracy: 4, altitude: 210, speed: 8.2, bearing: 90, time: 1000});
        expect(seen[0]).toEqual({coords: {latitude: 45.1, longitude: 5.7, accuracy: 4, altitude: 210,
            altitudeAccuracy: null, heading: 90, speed: 8.2, speedAccuracy: null}, timestamp: 1000});

        mockPlugin.callbacks.w1({latitude: 45.2, longitude: 5.7, accuracy: 4, speed: 8.4, speedAccuracy: 0.35, time: 2000});
        expect(seen[1].coords.speedAccuracy).toBe(0.35);

        nativeGeolocation.clearWatch(id);
        await flush();
        expect(mockPlugin.removeWatcher).toHaveBeenCalledWith({id: 'w1'});
        mockPlugin.callbacks.w1({latitude: 1, longitude: 1, accuracy: 1, time: 3000});
        expect(seen).toHaveLength(2);   // nothing after clearWatch
    });

    test('a refused permission is code 1, as in the browser', async () => {
        const errors = [];
        nativeGeolocation.watchPosition(() => {}, e => errors.push(e.code));
        await flush();
        mockPlugin.callbacks.w2(undefined, {code: 'NOT_AUTHORIZED', message: 'no'});
        expect(errors).toEqual([1]);
    });

    test('installs as navigator.geolocation', () => {
        installNativeGeolocation();
        expect(navigator.geolocation).toBe(nativeGeolocation);
    });
});

describe('getCurrentPosition timeout', () => {
    test('gives up with code 3 and removes the watcher', async () => {
        jest.useFakeTimers();
        try {
            mockPlugin.removeWatcher.mockClear();
            const errors = [];
            nativeGeolocation.getCurrentPosition(() => {}, e => errors.push(e.code), {timeout: 50});
            await jest.advanceTimersByTimeAsync(100);
            expect(errors).toEqual([3]);
            expect(mockPlugin.removeWatcher).toHaveBeenCalled();
        } finally { jest.useRealTimers(); }
    });
});
