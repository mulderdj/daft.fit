// @ts-check
//
// FIT reader and writer, from the FIT protocol (profile.js lists the
// messages and fields DAFT.fit uses).
//
//   crc16(bytes, start?, end?)  the FIT CRC over bytes[start, end)
//   isFit(bytes)                a FIT header?
//   checkIntegrity(bytes)       header and file CRCs both right?
//   readFit(input)              [{type: 'data', name, mesgNum, fields, developer_fields?, developerFields?}]
//                               snake_case field names; scaled values; enums as names;
//                               times as Unix ms; invalid values left out. Never throws:
//                               a damaged or truncated file gives what came before.
//   new FitWriter()             .onMesg(mesgNum, fields) then .close() -> Uint8Array
//                               fields by name (snake_case or camelCase) in their units;
//                               enum values by name; times as Unix ms or FIT seconds
//

import { FIT_EPOCH_MS, BASE, BASE_BY_ID, TYPES, MESG_BY_NUM, ENUM_VALUE } from './profile.js';

// --- CRC ------------------------------------------------------------------------

const CRC_TABLE = [0x0000, 0xCC01, 0xD801, 0x1400, 0xF001, 0x3C00, 0x2800, 0xE401,
                   0xA001, 0x6C00, 0x7800, 0xB401, 0x5000, 0x9C01, 0x8801, 0x4400];

/** @param {Uint8Array} bytes @param {number} [start] @param {number} [end] */
function crc16(bytes, start = 0, end = bytes.length) {
    let crc = 0;
    for(let i = start; i < end; i++) {
        const b = bytes[i];
        let tmp = CRC_TABLE[crc & 0xF];
        crc = (crc >> 4) & 0x0FFF;
        crc = crc ^ tmp ^ CRC_TABLE[b & 0xF];
        tmp = CRC_TABLE[crc & 0xF];
        crc = (crc >> 4) & 0x0FFF;
        crc = crc ^ tmp ^ CRC_TABLE[(b >> 4) & 0xF];
    }
    return crc;
}

// --- helpers --------------------------------------------------------------------

/** @param {any} input @returns {Uint8Array} */
function toBytes(input) {
    if(input instanceof Uint8Array) return input;
    if(input instanceof ArrayBuffer) return new Uint8Array(input);
    if(ArrayBuffer.isView(input)) return new Uint8Array(input.buffer, input.byteOffset, input.byteLength);
    throw new TypeError('Expected DataView, Uint8Array or ArrayBuffer');
}

/** @param {string} s */
const snake = s => String(s)
    .replace(/([A-Z]+)([A-Z][a-z])/g, '$1_$2')
    .replace(/([a-z])([A-Z0-9])/g, '$1_$2')
    .replace(/([0-9])([A-Z])/g, '$1_$2')
    .toLowerCase();

const td = typeof TextDecoder === 'function' ? new TextDecoder('utf-8') : null;
const te = typeof TextEncoder === 'function' ? new TextEncoder() : null;

/** @param {Uint8Array} bytes */
function isFit(bytes) {
    const b = toBytes(bytes);
    if(b.length < 12) return false;
    const size = b[0];
    if(size !== 12 && size !== 14) return false;
    return b[8] === 0x2E && b[9] === 0x46 && b[10] === 0x49 && b[11] === 0x54; // ".FIT"
}

/** @param {any} input */
function checkIntegrity(input) {
    try {
        const b = toBytes(input);
        if(!isFit(b)) return false;
        const size = b[0];
        const view = new DataView(b.buffer, b.byteOffset, b.byteLength);
        const dataSize = view.getUint32(4, true);
        if(size === 14) {
            const headerCrc = view.getUint16(12, true);
            if(headerCrc !== 0 && headerCrc !== crc16(b, 0, 12)) return false;
        }
        const end = size + dataSize;
        if(end + 2 > b.length) return false;
        return view.getUint16(end, true) === crc16(b, 0, end);
    } catch(e) {
        return false;
    }
}

// --- reader ---------------------------------------------------------------------

/**
 * One value of a base type at offset, or null when it's the type's invalid value.
 * @param {DataView} view @param {number} at @param {string} base @param {boolean} little
 */
function readOne(view, at, base, little) {
    const t = BASE[base];
    let v;
    switch(base) {
        case 'sint8': v = view.getInt8(at); break;
        case 'sint16': v = view.getInt16(at, little); break;
        case 'uint16': case 'uint16z': v = view.getUint16(at, little); break;
        case 'sint32': v = view.getInt32(at, little); break;
        case 'uint32': case 'uint32z': v = view.getUint32(at, little); break;
        case 'float32': {
            if(view.getUint32(at, little) === 0xFFFFFFFF) return null;
            return view.getFloat32(at, little);
        }
        case 'float64': {
            if(view.getUint32(at, true) === 0xFFFFFFFF && view.getUint32(at + 4, true) === 0xFFFFFFFF) return null;
            return view.getFloat64(at, little);
        }
        case 'sint64': v = view.getBigInt64(at, little); break;
        case 'uint64': case 'uint64z': v = view.getBigUint64(at, little); break;
        default: v = view.getUint8(at);
    }
    if(v === t.invalid) return null;
    return typeof v === 'bigint' ? Number(v) : v;
}

/**
 * A field's raw value(s): a number, an array of numbers (nulls for invalid
 * elements), a string, or null when nothing in it is valid.
 * @param {DataView} view @param {number} at @param {number} size @param {string} base @param {boolean} little
 */
function readField(view, at, size, base, little) {
    if(base === 'string') {
        const bytes = new Uint8Array(view.buffer, view.byteOffset + at, size);
        let end = bytes.indexOf(0);
        if(end < 0) end = size;
        if(end === 0) return null;
        const slice = bytes.subarray(0, end);
        return td ? td.decode(slice) : String.fromCharCode(...slice);
    }
    const one = BASE[base].size;
    if(size === one) return readOne(view, at, base, little);
    if(size % one !== 0) return null;
    const out = [];
    for(let i = 0; i < size; i += one) out.push(readOne(view, at + i, base, little));
    return out.some(v => v !== null) ? out : null;
}

/** @param {any} raw @param {any} def a profile field */
function toValue(raw, def) {
    if(raw === null || raw === undefined) return undefined;
    const one = v => {
        if(v === null) return null;
        if(def.date) return v * 1000 + FIT_EPOCH_MS;
        if(def.enumType) return TYPES[def.enumType].values[v] ?? v;
        if(def.scale !== 1 || def.offset !== 0) return v / def.scale - def.offset;
        return v;
    };
    if(typeof raw === 'string') return raw;
    return Array.isArray(raw) ? raw.map(one) : one(raw);
}

/**
 * @param {any} input
 * @returns {Array<{type: 'data', name: string, mesgNum: number, fields: Record<string, any>, developer_fields?: Record<string, any>, developerFields?: Record<string, any>}>}
 */
function readFit(input) {
    let bytes;
    try { bytes = toBytes(input); } catch(e) { return []; }
    if(!isFit(bytes)) return [];
    const view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);
    const out = [];
    /** @type {Map<string, any>} dev field descriptions by "index_number" */
    const devFields = new Map();
    let pos = 0;
    // chained files: one header after another
    while(pos + 12 <= bytes.length && isFit(bytes.subarray(pos))) {
        const headerSize = bytes[pos];
        const dataSize = view.getUint32(pos + 4, true);
        const start = pos + headerSize;
        // an unfinished file can leave the data size at 0 (or too large): read to the end
        const end = dataSize > 0 && start + dataSize <= bytes.length ? start + dataSize : bytes.length;
        readRecords(view, start, end, out, devFields);
        if(dataSize === 0 || start + dataSize + 2 > bytes.length) break;
        pos = start + dataSize + 2;
    }
    return out;
}

/** @param {DataView} view @param {number} start @param {number} end @param {any[]} out @param {Map<string, any>} devFields */
function readRecords(view, start, end, out, devFields) {
    /** @type {Array<any>} definitions by local type */
    const defs = [];
    let lastTimestamp = null;
    let at = start;
    try {
        while(at < end) {
            const header = view.getUint8(at++);
            if(header & 0x80) {
                // compressed timestamp: local type in bits 5–6, seconds offset in bits 0–4
                const def = defs[(header >> 5) & 0x03];
                if(!def || at + def.size > end) break;
                const offset = header & 0x1F;
                if(lastTimestamp !== null) {
                    let ts = (lastTimestamp & ~0x1F) + offset;
                    if(offset < (lastTimestamp & 0x1F)) ts += 0x20;
                    lastTimestamp = ts;
                }
                const msg = readData(view, at, def, devFields);
                at += def.size;
                delete msg.rawTimestamp;
                if(lastTimestamp !== null) msg.fields.timestamp = lastTimestamp * 1000 + FIT_EPOCH_MS;
                out.push(msg);
                continue;
            }
            const local = header & 0x0F;
            if(header & 0x40) {
                // definition
                if(at + 5 > end) break;
                const little = view.getUint8(at + 1) === 0;
                const mesgNum = view.getUint16(at + 2, little);
                const count = view.getUint8(at + 4);
                at += 5;
                if(at + count * 3 > end) break;
                const fields = [];
                for(let i = 0; i < count; i++, at += 3) {
                    fields.push({num: view.getUint8(at), size: view.getUint8(at + 1), base: BASE_BY_ID.get(view.getUint8(at + 2) & 0x1F) ?? 'byte'});
                }
                const dev = [];
                if(header & 0x20) {
                    if(at + 1 > end) break;
                    const n = view.getUint8(at++);
                    if(at + n * 3 > end) break;
                    for(let i = 0; i < n; i++, at += 3) {
                        dev.push({num: view.getUint8(at), size: view.getUint8(at + 1), index: view.getUint8(at + 2)});
                    }
                }
                const size = fields.reduce((s, f) => s + f.size, 0) + dev.reduce((s, f) => s + f.size, 0);
                defs[local] = {mesgNum, little, fields, dev, size};
                continue;
            }
            const def = defs[local];
            if(!def || at + def.size > end) break;
            const msg = readData(view, at, def, devFields);
            at += def.size;
            if(Number.isFinite(msg.rawTimestamp)) lastTimestamp = msg.rawTimestamp;
            delete msg.rawTimestamp;
            out.push(msg);
        }
    } catch(e) {
        // truncated or damaged: keep what was read
    }
}

/** @param {DataView} view @param {number} at @param {any} def @param {Map<string, any>} devFields */
function readData(view, at, def, devFields) {
    const prof = MESG_BY_NUM.get(def.mesgNum);
    /** @type {Record<string, any>} */
    const fields = {};
    let rawTimestamp;
    for(const f of def.fields) {
        const pdef = prof?.byNum.get(f.num);
        // the profile's base type when the sizes agree, else the file's
        const base = pdef && BASE[pdef.base].size <= f.size && f.size % BASE[pdef.base].size === 0 && (pdef.base === 'string') === (f.base === 'string') ? pdef.base : f.base;
        const raw = readField(view, at, f.size, base, def.little);
        at += f.size;
        if(f.num === 253 && typeof raw === 'number') rawTimestamp = raw;
        const value = pdef ? toValue(raw, pdef) : raw;
        if(value === undefined || value === null) continue;
        fields[pdef ? pdef.name : `field_${f.num}`] = value;
    }
    // the enhanced fields are the full-range ones: fill them from the short ones
    if(def.mesgNum === 20) {
        if(fields.enhanced_speed === undefined && typeof fields.speed === 'number') fields.enhanced_speed = fields.speed;
        if(fields.enhanced_altitude === undefined && typeof fields.altitude === 'number') fields.enhanced_altitude = fields.altitude;
    }
    const name = prof?.name ?? `message_${def.mesgNum}`;
    /** @type {any} */
    const msg = {type: 'data', name, mesgNum: def.mesgNum, fields, rawTimestamp};
    if(def.dev.length) {
        const named = Object.create(null), indexed = Object.create(null);
        for(const d of def.dev) {
            const key = `${d.index}_${d.num}`;
            const desc = devFields.get(key);
            const base = BASE_BY_ID.get((desc?.fit_base_type_id ?? 0x0D) & 0x1F) ?? 'byte';
            let v = readField(view, at, d.size, base, def.little);
            at += d.size;
            if(v === null || v === undefined) continue;
            const scale = Number.isFinite(desc?.scale) && desc.scale !== 0 ? desc.scale : 1;
            const offset = Number.isFinite(desc?.offset) ? desc.offset : 0;
            const sc = x => (typeof x === 'number' ? x / scale - offset : x);
            if(scale !== 1 || offset !== 0) v = Array.isArray(v) ? v.map(sc) : sc(v);
            indexed[key] = v;
            if(typeof desc?.field_name === 'string' && desc.field_name.trim()) {
                const n = snake(desc.field_name.trim().replace(/\s+/g, '_'));
                if(n === '__proto__' || n === 'constructor' || n === 'prototype') continue;
                named[n] = v;
                if(fields[n] === undefined) fields[n] = v;
            }
        }
        if(Object.keys(indexed).length) {
            msg.developer_fields = named;
            msg.developerFields = indexed;
        }
    }
    if(def.mesgNum === 206 && Number.isFinite(fields.developer_data_index) && Number.isFinite(fields.field_definition_number)) {
        devFields.set(`${fields.developer_data_index}_${fields.field_definition_number}`, fields);
    }
    return msg;
}

// --- writer ---------------------------------------------------------------------

class FitWriter {
    constructor() {
        /** @type {Uint8Array[]} */
        this.chunks = [];
        this.length = 0;
        /** @type {Map<string, number>} definition key -> local type */
        this.locals = new Map();
        /** @type {Array<string | undefined>} local type -> definition key */
        this.byLocal = [];
        this.next = 0;
    }

    /** @param {Uint8Array} b */
    push(b) {
        this.chunks.push(b);
        this.length += b.length;
    }

    /**
     * Write one message. Unknown fields and absent values are skipped.
     * @param {number} mesgNum
     * @param {Record<string, any>} values
     */
    onMesg(mesgNum, values) {
        const prof = MESG_BY_NUM.get(mesgNum);
        if(!prof) throw new Error(`FIT: message ${mesgNum} isn't in the profile`);
        const fields = [];
        for(const [key, value] of Object.entries(values ?? {})) {
            if(value === undefined || value === null) continue;
            const def = prof.byName.get(snake(key));
            if(!def) continue;
            const enc = encodeField(def, value);
            if(enc) fields.push(enc);
        }
        if(!fields.length) return;
        fields.sort((a, b) => a.num - b.num);
        const key = `${mesgNum}:${fields.map(f => `${f.num}/${f.size}/${f.base}`).join(',')}`;
        let local = this.locals.get(key);
        if(local === undefined) {
            local = this.next;
            this.next = (this.next + 1) % 16;
            const old = this.byLocal[local];
            if(old) this.locals.delete(old);
            this.byLocal[local] = key;
            this.locals.set(key, local);
            const d = new Uint8Array(6 + fields.length * 3);
            d[0] = 0x40 | local;
            d[1] = 0;
            d[2] = 0; // little-endian
            d[3] = mesgNum & 0xFF;
            d[4] = mesgNum >> 8;
            d[5] = fields.length;
            fields.forEach((f, i) => {
                d[6 + i * 3] = f.num;
                d[7 + i * 3] = f.size;
                d[8 + i * 3] = BASE[f.base].id;
            });
            this.push(d);
        }
        const size = fields.reduce((s, f) => s + f.size, 0);
        const rec = new Uint8Array(1 + size);
        rec[0] = local;
        let at = 1;
        for(const f of fields) { rec.set(f.bytes, at); at += f.size; }
        this.push(rec);
    }

    /** @returns {Uint8Array} the whole file: header, records, CRC */
    close() {
        const out = new Uint8Array(14 + this.length + 2);
        const view = new DataView(out.buffer);
        out[0] = 14;
        out[1] = 0x20;                    // protocol 2.0
        view.setUint16(2, 2100, true);    // profile 21.00
        view.setUint32(4, this.length, true);
        out.set([0x2E, 0x46, 0x49, 0x54], 8);
        view.setUint16(12, crc16(out, 0, 12), true);
        let at = 14;
        for(const c of this.chunks) { out.set(c, at); at += c.length; }
        view.setUint16(at, crc16(out, 0, at), true);
        return out;
    }
}

/**
 * A field's bytes (little-endian), or null when the value can't be written.
 * @param {any} def @param {any} value
 */
function encodeField(def, value) {
    const t = BASE[def.base];
    if(def.base === 'string') {
        const s = String(value);
        const utf = te ? te.encode(s) : Uint8Array.from(s, c => c.charCodeAt(0) & 0xFF);
        const bytes = new Uint8Array(Math.min(utf.length, 254) + 1);
        bytes.set(utf.subarray(0, bytes.length - 1));
        return {num: def.num, size: bytes.length, base: def.base, bytes};
    }
    const items = Array.isArray(value) ? value : [value];
    const raw = items.map(v => rawValue(def, v));
    if(raw.every(v => v === null)) return null;
    const bytes = new Uint8Array(t.size * raw.length);
    const view = new DataView(bytes.buffer);
    raw.forEach((v, i) => writeOne(view, i * t.size, def.base, v));
    return {num: def.num, size: bytes.length, base: def.base, bytes};
}

/**
 * A value as the base type stores it, or null when it can't be: absent, or out of the
 * type's range or equal to its invalid value (a reader would take that as absent, or
 * the bytes would wrap round to another number).
 * @param {any} def @param {any} v @returns {number | null}
 */
function rawValue(def, v) {
    const raw = rawOf(def, v);
    const t = BASE[def.base];
    if(raw === null || t.float || t.big) return raw;
    const bits = t.size * 8;
    const min = t.signed ? -(2 ** (bits - 1)) : 0;
    const max = t.signed ? 2 ** (bits - 1) - 1 : 2 ** bits - 1;
    return raw < min || raw > max || raw === t.invalid ? null : raw;
}

/** @param {any} def @param {any} v @returns {number | null} */
function rawOf(def, v) {
    if(v === null || v === undefined) return null;
    if(def.date) {
        const ms = v instanceof Date ? v.getTime() : Number(v);
        if(!Number.isFinite(ms)) return null;
        return Math.max(0, Math.round(ms >= 1e10 ? (ms - FIT_EPOCH_MS) / 1000 : ms));
    }
    if(def.enumType && typeof v === 'string') {
        const n = ENUM_VALUE[def.enumType].get(snake(v));
        return n === undefined ? null : n;
    }
    const n = Number(v);
    if(!Number.isFinite(n)) return null;
    const scaled = (n + def.offset) * def.scale;
    return BASE[def.base]?.float ? scaled : Math.round(scaled);
}

/** @param {DataView} view @param {number} at @param {string} base @param {number | bigint | null} v */
function writeOne(view, at, base, v) {
    const t = BASE[base];
    if(v === null) {
        if(t.float) { for(let i = 0; i < t.size; i++) view.setUint8(at + i, 0xFF); return; }
        v = t.invalid ?? 0;
    }
    switch(base) {
        case 'sint8': view.setInt8(at, Number(v)); break;
        case 'sint16': view.setInt16(at, Number(v), true); break;
        case 'uint16': case 'uint16z': view.setUint16(at, Number(v), true); break;
        case 'sint32': view.setInt32(at, Number(v), true); break;
        case 'uint32': case 'uint32z': view.setUint32(at, Number(v), true); break;
        case 'float32': view.setFloat32(at, Number(v), true); break;
        case 'float64': view.setFloat64(at, Number(v), true); break;
        case 'sint64': view.setBigInt64(at, typeof v === 'bigint' ? v : BigInt(Math.round(v)), true); break;
        case 'uint64': case 'uint64z': view.setBigUint64(at, typeof v === 'bigint' ? v : BigInt(Math.round(v)), true); break;
        default: view.setUint8(at, Number(v));
    }
}

export { crc16, isFit, checkIntegrity, readFit, FitWriter, toBytes, snake };
