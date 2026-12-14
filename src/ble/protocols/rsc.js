// @ts-check
//
// Running Speed and Cadence (0x1814): foot pods (Stryd, Polar, Garmin over
// Bluetooth, Zwift RunPod). The measurement (0x2A53) carries:
//
//   flags                 uint8   bit 0 stride length, bit 1 total distance, bit 2 running (1) or walking (0)
//   instantaneous speed   uint16  1/256 m/s
//   instantaneous cadence uint8   steps per minute
//   stride length         uint16  0.01 m   (bit 0)
//   total distance        uint32  0.1 m    (bit 1)
//

/**
 * @param {DataView | ArrayBuffer | ArrayBufferView} input
 * @returns {DataView}
 */
function toDataView(input) {
    if (input instanceof DataView) return input;
    if (ArrayBuffer.isView(input)) return new DataView(input.buffer, input.byteOffset, input.byteLength);
    return new DataView(input);
}

/**
 * Decode an RSC Measurement. Speed in m/s, cadence in steps per minute,
 * stride in m, distance in m; null when the packet is too short.
 *
 * @param {DataView | ArrayBuffer | ArrayBufferView} raw
 * @returns {{ speed: number, cadence: number, running: boolean, strideLength?: number, distance?: number } | null}
 */
function decodeRscMeasurement(raw) {
    const view = toDataView(raw);
    if (view.byteLength < 4) return null;
    const flags = view.getUint8(0);
    /** @type {{ speed: number, cadence: number, running: boolean, strideLength?: number, distance?: number }} */
    const result = {
        speed: view.getUint16(1, true) / 256,
        cadence: view.getUint8(3),
        running: (flags & 0b100) !== 0,
    };
    let offset = 4;
    if (flags & 0b001) {
        if (offset + 2 > view.byteLength) return result;
        result.strideLength = view.getUint16(offset, true) * 0.01;
        offset += 2;
    }
    if (flags & 0b010) {
        if (offset + 4 > view.byteLength) return result;
        result.distance = view.getUint32(offset, true) * 0.1;
        offset += 4;
    }
    return result;
}

export { decodeRscMeasurement };
