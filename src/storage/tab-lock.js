// @ts-check
//
// Cross-tab + in-process mutual exclusion helper.
// Uses Web Locks (navigator.locks.request) when available, and always chains
// same-process callers per lock name so Node/Jest/older WebViews stay serialized.
//

/** @type {Map<string, Promise<void>>} */
const queues = new Map();

/**
 * Executes `fn` while holding an exclusive lock for `name`.
 * @template T
 * @param {string} name
 * @param {() => Promise<T> | T} fn
 * @returns {Promise<T>}
 */
async function withTabLock(name, fn) {
    const key = String(name);
    const prev = queues.get(key) ?? Promise.resolve();
    /** @type {() => void} */
    let release = () => {};
    /** @type {Promise<void>} */
    const gate = new Promise((resolve) => { release = () => resolve(); });
    const tail = prev.catch(() => {}).then(() => gate);
    queues.set(key, tail);

    await prev.catch(() => {});
    try {
        const locks = globalThis.navigator?.locks;
        if (locks && typeof locks.request === 'function') {
            return await locks.request(key, async () => await fn());
        }
        return await fn();
    } finally {
        release();
        if (queues.get(key) === tail) {
            queues.delete(key);
        }
    }
}

export { withTabLock };
