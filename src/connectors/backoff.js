// @ts-check
//
// The wait a 429 (or 503) asks for with Retry-After: seconds or a date.
//

/**
 * @param {Response} res
 * @param {number} nowMs
 * @returns {number} ms; 0 when the answer doesn't say
 */
function askedWaitMs(res, nowMs) {
    const header = res.headers?.get?.('retry-after')?.trim();
    if (!header) return 0;
    const seconds = Number(header);
    if (Number.isFinite(seconds)) return Math.max(0, seconds * 1000);
    const at = Date.parse(header);
    return Number.isFinite(at) ? Math.max(0, at - nowMs) : 0;
}

export { askedWaitMs };
