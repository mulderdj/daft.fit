/**
 * @jest-environment jsdom
 */
const mockBle = jest.fn(() => { throw new Error('ble boom'); });
const mockGps = jest.fn();
const mockCutout = jest.fn();
jest.mock('@capacitor/core', () => ({
    Capacitor: { isNativePlatform: () => true, isPluginAvailable: () => false },
    registerPlugin: () => ({ takeDeepLink: async () => ({}) }),
    SystemBars: { setStyle: async () => {}, hide: async () => {}, show: async () => {} },
    SystemBarsStyle: { Dark: 'DARK', Light: 'LIGHT' },
}));
jest.mock('@capacitor-community/keep-awake', () => ({ KeepAwake: { keepAwake: async () => {}, allowSleep: async () => {} } }));
jest.mock('@capacitor/preferences', () => ({ Preferences: { get: async () => ({ value: null }), set: async () => {}, remove: async () => {}, keys: async () => ({ keys: [] }) } }));
jest.mock('../../src/platform/android/bluetooth.js', () => ({ installNativeBluetooth: (...a) => mockBle(...a) }));
jest.mock('../../src/platform/android/gps.js', () => ({ installNativeGeolocation: (...a) => mockGps(...a) }));
jest.mock('../../src/platform/android/cutout.js', () => ({ startCutout: (...a) => mockCutout(...a), shareNativeFile: async () => {} }));

describe('android adapter install', () => {
    test('GPS and cutout still install when Bluetooth fails', () => {
        jest.spyOn(console, 'warn').mockImplementation(() => {});
        const mod = require('../../src/platform/android/index.js');
        expect(mockBle).toHaveBeenCalled();
        expect(mockGps).toHaveBeenCalled();
        expect(mockCutout).toHaveBeenCalled();
        expect(typeof mod.initAndroidPlatform).toBe('function');
    });
});
