// Jest's pretend browser window does not include Node's text encoder.
// The jsdom package asks for it the moment a test imports it.
const { TextDecoder, TextEncoder } = require('node:util');

if (typeof globalThis.TextEncoder === 'undefined') {
    globalThis.TextEncoder = TextEncoder;
}

if (typeof globalThis.TextDecoder === 'undefined') {
    globalThis.TextDecoder = TextDecoder;
}

// The jsdom environment has no fetch. Modules read globalThis.fetch at import
// time as a default argument; tests that need it stub it themselves.
if (typeof globalThis.fetch === 'undefined') {
    globalThis.fetch = () => Promise.reject(new Error('fetch is not available in this test'));
}
