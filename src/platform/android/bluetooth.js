// @ts-check
//
// In the Android app (Capacitor) the WebView has no Web Bluetooth, so this
// stands in for navigator.bluetooth: the same calls the app makes
// (requestDevice, getDevices, gatt.connect, getPrimaryService,
// getCharacteristic, startNotifications, readValue, writeValue…, and the
// gattserverdisconnected / characteristicvaluechanged events), done by the
// native plugin @capacitor-community/bluetooth-le. In a browser it does nothing.
//

import { Capacitor } from '@capacitor/core';
import { BleClient } from '@capacitor-community/bluetooth-le';

const KNOWN = 'soigneur:native-ble-devices';   // ids of devices chosen before, for getDevices()

/** @returns {string[]} */
function knownIds() {
    try { return JSON.parse(localStorage.getItem(KNOWN) ?? '[]'); } catch(_) { return []; }
}

/** @param {string} id */
function remember(id) {
    const ids = knownIds();
    if(!ids.includes(id)) localStorage.setItem(KNOWN, JSON.stringify([...ids, id]));
}

/** @param {any} bytes */
function toDataView(bytes) {
    if(bytes instanceof DataView) return bytes;
    if(ArrayBuffer.isView(bytes)) return new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);
    return new DataView(bytes);
}

const lower = (/** @type {any} */ uuid) => String(uuid).toLowerCase();

let ready = null;
function initialize() {
    ready ??= BleClient.initialize({androidNeverForLocation: true}).catch(e => { ready = null; throw e; });
    return ready;
}

class NativeCharacteristic extends EventTarget {
    constructor(device, service, info) {
        super();
        this.device = device;
        this.service = service;
        this.uuid = lower(info.uuid);
        this.properties = info.properties;
        /** @type {DataView | null} */
        this.value = null;
    }

    _emit(view) {
        this.value = view;
        const e = new Event('characteristicvaluechanged');
        Object.defineProperty(e, 'target', {value: this});
        this.dispatchEvent(e);
    }

    async startNotifications() {
        await BleClient.startNotifications(this.device.id, this.service.uuid, this.uuid, view => this._emit(view));
        return this;
    }

    async stopNotifications() {
        await BleClient.stopNotifications(this.device.id, this.service.uuid, this.uuid);
        return this;
    }

    async readValue() {
        const view = await BleClient.read(this.device.id, this.service.uuid, this.uuid);
        this.value = view;
        return view;
    }

    writeValueWithResponse(bytes) {
        return BleClient.write(this.device.id, this.service.uuid, this.uuid, toDataView(bytes));
    }

    writeValueWithoutResponse(bytes) {
        return BleClient.writeWithoutResponse(this.device.id, this.service.uuid, this.uuid, toDataView(bytes));
    }

    writeValue(bytes) {
        return this.properties?.write === false && this.properties?.writeWithoutResponse
            ? this.writeValueWithoutResponse(bytes)
            : this.writeValueWithResponse(bytes);
    }
}

class NativeService {
    constructor(device, info) {
        this.device = device;
        this.uuid = lower(info.uuid);
        this.info = info;
    }

    async getCharacteristic(uuid) {
        const info = this.info.characteristics.find(c => lower(c.uuid) === lower(uuid));
        if(!info) throw new DOMException(`No characteristic ${uuid}`, 'NotFoundError');
        return new NativeCharacteristic(this.device, this, info);
    }
}

class NativeServer {
    constructor(device) {
        this.device = device;
        this.connected = false;
        /** @type {any[]} */
        this.services = [];
    }

    async connect() {
        await initialize();
        await BleClient.connect(this.device.id, () => {
            this.connected = false;
            this.device.dispatchEvent(new Event('gattserverdisconnected'));
        });
        this.connected = true;
        this.services = await BleClient.getServices(this.device.id);
        return this;
    }

    disconnect() {
        this.connected = false;
        BleClient.disconnect(this.device.id).catch(() => {});
    }

    async getPrimaryService(uuid) {
        const info = this.services.find(s => lower(s.uuid) === lower(uuid));
        if(!info) throw new DOMException(`No service ${uuid}`, 'NotFoundError');
        return new NativeService(this.device, info);
    }
}

class NativeDevice extends EventTarget {
    /** @param {{deviceId: string, name?: string}} d */
    constructor(d) {
        super();
        this.id = d.deviceId;
        this.name = d.name ?? '';
        this.gatt = new NativeServer(this);
    }
}

// one object per device id, so a reconnect finds the same listeners
const devices = new Map();
function deviceFor(d) {
    let dev = devices.get(d.deviceId);
    if(!dev) { dev = new NativeDevice(d); devices.set(d.deviceId, dev); }
    if(d.name) dev.name = d.name;
    return dev;
}

/**
 * Web Bluetooth's {filters: [{services}, {namePrefix}], optionalServices,
 * acceptAllDevices} as the plugin's options (its services match any of them).
 *
 * @param {any} options
 */
function scanOptions(options = {}) {
    const filters = options.acceptAllDevices ? [] : (options.filters ?? []);
    const services = [...new Set(filters.flatMap(f => f.services ?? []).map(lower))];
    const unfiltered = filters.length === 0 || filters.some(f => !f.services?.length);
    const prefix = filters.find(f => f.namePrefix)?.namePrefix;
    return {
        ...(unfiltered ? {} : {services}),
        ...(unfiltered && prefix && filters.every(f => f.namePrefix) ? {namePrefix: prefix} : {}),
        optionalServices: [...new Set([...(options.optionalServices ?? []), ...services].map(lower))],
    };
}

const nativeBluetooth = {
    async getAvailability() {
        try { await initialize(); return await BleClient.isEnabled(); } catch(_) { return false; }
    },

    async requestDevice(options) {
        await initialize();
        let d;
        try {
            d = await BleClient.requestDevice(scanOptions(options));
        } catch(e) {
            // the chooser closed without a device, as in Chrome
            throw new DOMException(/** @type {any} */ (e)?.message ?? 'No device chosen', 'NotFoundError');
        }
        remember(d.deviceId);
        return deviceFor(d);
    },

    async getDevices() {
        const ids = knownIds();
        if(!ids.length) return [];
        await initialize();
        const found = await BleClient.getDevices(ids);
        return found.map(deviceFor);
    },
};

function isNativeApp() {
    return Capacitor.isNativePlatform();
}

// in the app, before anything asks for navigator.bluetooth
function installNativeBluetooth() {
    if(!isNativeApp()) return false;
    Object.defineProperty(navigator, 'bluetooth', {value: nativeBluetooth, configurable: true});
    return true;
}

export { installNativeBluetooth, isNativeApp, nativeBluetooth, scanOptions };
