// @ts-check
//
// decodeFit(input) / FITjs.decode(input): a FIT file as an ordered list of
//   {type: 'data', name: '<snake_case>', mesgNum, fields: {<snake_case>: value}}
// with Unix-ms times, scaled values and enum names; absent or invalid fields
// left out; developer fields by name (also in `fields` when that name is
// free). Never throws on damaged or truncated files.
//

import { readFit } from './codec.js';

/** @param {any} input */
function decodeFit(input) {
    if(!input) return [];
    try {
        return readFit(input);
    } catch(e) {
        return [];
    }
}

const FITjs = Object.freeze({decode: decodeFit});

export { FITjs, decodeFit };
