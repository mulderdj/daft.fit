/**
 * @jest-environment jsdom
 */
// The Android app's stand-in for navigator.bluetooth over the native plugin.

const mockNotify = {};
let mockOnDisconnect = null;
const mockBle = {
    initialize: jest.fn(async () => {}),
    isEnabled: jest.fn(async () => true),
    requestDevice: jest.fn(async () => ({deviceId: 'AA:BB', name: 'Tacx Flux'})),
    getDevices: jest.fn(async ids => ids.map(deviceId => ({deviceId, name: 'Tacx Flux'}))),
    connect: jest.fn(async (id, cb) => { mockOnDisconnect = cb; }),
    disconnect: jest.fn(async () => {}),
    getServices: jest.fn(async () => [{
        uuid: '00001826-0000-1000-8000-00805F9B34FB',
        characteristics: [
            {uuid: '00002ad2-0000-1000-8000-00805f9b34fb', properties: {notify: true}},
            {uuid: '00002ad9-0000-1000-8000-00805f9b34fb', properties: {write: true, indicate: true}},
        ],
    }]),
    read: jest.fn(async () => new DataView(new ArrayBuffer(2))),
    write: jest.fn(async () => {}),
    writeWithoutResponse: jest.fn(async () => {}),
    startNotifications: jest.fn(async (id, s, c, cb) => { mockNotify[c] = cb; }),
    stopNotifications: jest.fn(async () => {}),
};

jest.mock('@capacitor-community/bluetooth-le', () => ({BleClient: mockBle}));
jest.mock('@capacitor/core', () => ({Capacitor: {isNativePlatform: () => globalThis.__native === true}}));

const { nativeBluetooth, scanOptions, installNativeBluetooth } = require('../../src/platform/android/bluetooth.js');

const FTMS = '00001826-0000-1000-8000-00805f9b34fb';

beforeEach(() => localStorage.clear());

describe('native bluetooth', () => {
    test('Web Bluetooth filters become the plugin\'s scan options', () => {
        const o = scanOptions({filters: [{services: [FTMS]}, {services: ['6E40FEC1-B5A3-F393-E0A9-E50E24DCCA9E']}], optionalServices: ['0000180f-0000-1000-8000-00805f9b34fb']});
        expect(o.services).toEqual([FTMS, '6e40fec1-b5a3-f393-e0a9-e50e24dcca9e']);
        expect(o.optionalServices).toContain('0000180f-0000-1000-8000-00805f9b34fb');
        expect(scanOptions({acceptAllDevices: true, optionalServices: [FTMS]}).services).toBeUndefined();
    });

    test('choose, connect, subscribe, write, and the drop event', async () => {
        const device = await nativeBluetooth.requestDevice({filters: [{services: [FTMS]}]});
        expect(device.id).toBe('AA:BB');
        const server = await device.gatt.connect();
        expect(server.connected).toBe(true);

        const service = await server.getPrimaryService(FTMS);
        await expect(server.getPrimaryService('0000180d-0000-1000-8000-00805f9b34fb')).rejects.toThrow();
        const data = await service.getCharacteristic('00002AD2-0000-1000-8000-00805f9b34fb');
        const seen = [];
        data.addEventListener('characteristicvaluechanged', e => seen.push(e.target.value.byteLength));
        await data.startNotifications();
        mockNotify['00002ad2-0000-1000-8000-00805f9b34fb'](new DataView(new ArrayBuffer(4)));
        expect(seen).toEqual([4]);

        const cp = await service.getCharacteristic('00002ad9-0000-1000-8000-00805f9b34fb');
        await cp.writeValueWithResponse(new Uint8Array([0x05, 0xc8, 0x00]));
        const [, , , view] = mockBle.write.mock.calls[0];
        expect(view).toBeInstanceOf(DataView);
        expect(view.getUint8(0)).toBe(0x05);

        const dropped = jest.fn();
        device.addEventListener('gattserverdisconnected', dropped);
        mockOnDisconnect('AA:BB');
        expect(dropped).toHaveBeenCalled();
        expect(device.gatt.connected).toBe(false);
    });

    test('getDevices returns the devices chosen before, for a silent reconnect', async () => {
        expect(await nativeBluetooth.getDevices()).toEqual([]);
        await nativeBluetooth.requestDevice({filters: [{services: [FTMS]}]});
        const found = await nativeBluetooth.getDevices();
        expect(found.map(d => d.id)).toEqual(['AA:BB']);
    });

    test('a closed chooser is a NotFoundError, as in Chrome', async () => {
        mockBle.requestDevice.mockRejectedValueOnce(new Error('cancelled'));
        await expect(nativeBluetooth.requestDevice({})).rejects.toMatchObject({name: 'NotFoundError'});
    });

    test('only the app replaces navigator.bluetooth', () => {
        globalThis.__native = false;
        expect(installNativeBluetooth()).toBe(false);
        globalThis.__native = true;
        expect(installNativeBluetooth()).toBe(true);
        expect(navigator.bluetooth).toBe(nativeBluetooth);
    });
});
