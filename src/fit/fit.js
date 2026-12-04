// @ts-check
//
// Soigneur Studio's FIT files: reading (FITjs.decode / decodeFit), writing a
// recorded ride (localActivity.encode), reading a course (localCourse.decode)
// and CRCs. Our own codec (codec.js, profile.js), from the FIT protocol.
//

import { crc16, checkIntegrity, toBytes, readFit, FitWriter } from './codec.js';
import { MESG_NUM, FIT_EPOCH_MS } from './profile.js';
import { FITjs, decodeFit } from './decoder.js';
import { localActivity } from './local-activity.js';
import { localCourse } from './local-course.js';

const CRC = Object.freeze({
    size: 2,
    /** FIT CRC-16 over bytes [start, end) @param {ArrayBuffer | ArrayBufferView} input @param {number} [start] @param {number} [end] */
    calculate(input, start = 0, end) {
        const bytes = toBytes(input);
        return crc16(bytes, start, end ?? bytes.byteLength);
    },
    /** the header CRC of a 14-byte header @param {DataView} view */
    getHeaderCRC(view) {
        const number = view.getUint16(12, true);
        return {number, array: [number & 0xFF, (number >> 8) & 0xFF]};
    },
    /** the file CRC, the last two bytes @param {DataView} view */
    getFileCRC(view) {
        const number = view.getUint16(view.byteLength - 2, true);
        return {number, array: [number & 0xFF, (number >> 8) & 0xFF]};
    },
    /** header and file CRCs both right @param {ArrayBuffer | ArrayBufferView} input */
    isValid(input) {
        return checkIntegrity(input);
    },
});

const fit = Object.freeze({localActivity, localCourse, FITjs, CRC, decodeFit, readFit, FitWriter, MESG_NUM, FIT_EPOCH_MS});

export { fit, FITjs, CRC, localActivity, localCourse, decodeFit, readFit, FitWriter, MESG_NUM, FIT_EPOCH_MS };
