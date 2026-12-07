// @ts-check
//
// Bluetooth connection log and packet recorder.
//
// The log keeps the last LOG_LIMIT events of every sensor session (connect,
// services found, drops, reconnect attempts, control commands and the
// trainer's answers) and announces each one on the bus as 'ble:log'.
//
// The raw bytes of the last RECENT_LIMIT packets of each sensor are always
// kept, so there is something to look at after a problem. The recorder is off
// until asked; while on it keeps every packet, received and sent (dir: 'out'),
// the newest PACKET_LIMIT of them, so a ride on real devices can be saved as a
// recording and replayed through the decoders in tests.
//

import { xf as defaultXf } from '../functions.js';

const LOG_LIMIT = 500;
const PACKET_LIMIT = 50000;
const RECENT_LIMIT = 200;
const RECORDING_FORMAT = 'daft-ble-recording';
const RECORDING_VERSION = 1;

/**
 * @typedef {{ t: number, id: string, kind: string, text: string }} LogEntry
 * @typedef {{ t: number, id: string, char: string, hex: string, dir?: 'out' }} Packet
 */

/**
 * The newest `limit` items, oldest first.
 * @param {number} limit
 */
function createRing(limit) {
    /** @type {Packet[]} */
    let items = [];
    let start = 0;
    return {
        /** @param {Packet} item @returns {boolean} whether an older one had to go */
        push(item) {
            if (items.length < limit) { items.push(item); return false; }
            items[start] = item;
            start = (start + 1) % limit;
            return true;
        },
        list: () => [...items.slice(start), ...items.slice(0, start)],
        clear() { items = []; start = 0; },
        size: () => items.length,
    };
}

/** @param {DataView | ArrayBuffer | ArrayBufferView} raw */
function toHex(raw) {
    const bytes = raw instanceof ArrayBuffer
        ? new Uint8Array(raw)
        : new Uint8Array(raw.buffer, raw.byteOffset, raw.byteLength);
    let out = '';
    for (const b of bytes) out += b.toString(16).padStart(2, '0');
    return out;
}

/** @param {string} hex */
function fromHex(hex) {
    const clean = hex.replace(/[^0-9a-f]/gi, '');
    const bytes = new Uint8Array(clean.length >> 1);
    for (let i = 0; i < bytes.length; i++) bytes[i] = parseInt(clean.slice(i * 2, i * 2 + 2), 16);
    return new DataView(bytes.buffer);
}

/**
 * @param {{ xf?: typeof defaultXf, now?: () => number, logLimit?: number, packetLimit?: number, recentLimit?: number }} [options]
 */
function createBleLog(options = {}) {
    const bus = options.xf ?? defaultXf;
    const now = options.now ?? (() => Date.now());
    const logLimit = options.logLimit ?? LOG_LIMIT;
    const recentLimit = options.recentLimit ?? RECENT_LIMIT;

    /** @type {LogEntry[]} */
    let entries = [];
    const packets = createRing(options.packetLimit ?? PACKET_LIMIT);
    /** @type {Map<string, ReturnType<typeof createRing>>} */
    const lately = new Map();
    let recording = false;
    let recordingStartedAt = 0;
    let dropped = 0;
    /** @type {Record<string, string>} */
    const names = {};

    /**
     * @param {string} id sensor identifier, e.g. 'ble:controllable'
     * @param {string} kind 'connect' | 'drop' | 'reconnect' | 'control' | 'reply' | 'status' | 'error' | ...
     * @param {string} text
     */
    function add(id, kind, text) {
        const entry = { t: now(), id, kind, text };
        entries.push(entry);
        if (entries.length > logLimit) entries.splice(0, entries.length - logLimit);
        bus.dispatch('ble:log', entry);
        return entry;
    }

    /** @param {string} [id] only this sensor's entries */
    function list(id) {
        return id ? entries.filter(e => e.id === id) : entries.slice();
    }

    function clear() {
        entries = [];
    }

    /** @param {string} id @param {string} name */
    function setName(id, name) {
        if (name) names[id] = name;
    }

    function startRecording() {
        packets.clear();
        dropped = 0;
        recording = true;
        recordingStartedAt = now();
        bus.dispatch('ble:recording', true);
    }

    function stopRecording() {
        recording = false;
        bus.dispatch('ble:recording', false);
        return recordingData();
    }

    /**
     * @param {string} id
     * @param {string} char characteristic UUID
     * @param {DataView | ArrayBuffer | ArrayBufferView} raw
     * @param {'in' | 'out'} [dir] received from the sensor, or sent to it
     */
    function packet(id, char, raw, dir = 'in') {
        const t = now();
        /** @type {Packet} */
        const p = { t, id, char, hex: toHex(raw), ...(dir === 'out' ? { dir } : {}) };
        let ring = lately.get(id);
        if (!ring) lately.set(id, ring = createRing(recentLimit));
        ring.push(p);
        if (recording && packets.push({ ...p, t: t - recordingStartedAt })) dropped += 1;
    }

    /** The last packets, recorded or not; t is the time of day. @param {string} [id] only this sensor's */
    function recent(id) {
        if (id) return lately.get(id)?.list() ?? [];
        return [...lately.values()].flatMap(r => r.list()).sort((a, b) => a.t - b.t);
    }

    function recordingData() {
        return {
            format: RECORDING_FORMAT,
            version: RECORDING_VERSION,
            startedAt: new Date(recordingStartedAt || now()).toISOString(),
            devices: { ...names },
            dropped,
            packets: packets.list(),
            log: entries.filter(e => e.t >= recordingStartedAt),
        };
    }

    return Object.freeze({
        add,
        list,
        clear,
        setName,
        packet,
        recent,
        startRecording,
        stopRecording,
        recordingData,
        isRecording: () => recording,
        packetCount: () => packets.size(),
    });
}

/** the app's one log, shared by every sensor session */
const bleLog = createBleLog();

export {
    LOG_LIMIT,
    PACKET_LIMIT,
    RECORDING_FORMAT,
    toHex,
    fromHex,
    createBleLog,
    bleLog,
};
