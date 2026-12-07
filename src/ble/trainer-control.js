// @ts-check
//
// The command channel to a trainer, for one connection. One command at a time:
// it is written, and over FTMS the trainer's answer is waited for. While one is
// under way only the newest target waits behind it, so a burst of changes ends
// in one command, and a target the trainer already has is not sent again. A
// command without an answer is sent again, unless a newer target came.
//

import { FtmsResultCode, encodeRequestControl } from './protocols/ftms.js';
import { toHex } from './ble-log.js';

const CONTROL_TIMEOUT_MS = 2000;
const RETRY_MS = 250;
const ATTEMPTS = 3;

/**
 * @typedef {{ bytes: Uint8Array, what: string, fallback?: Command }} Command
 *   fallback: sent instead when the trainer doesn't support this one
 * @typedef {{ requestOpCode: number, resultCode: number, ok: boolean }} Reply
 * @typedef {{ status: 'ok' | 'timeout' | 'closed' | 'refused' | 'error', code?: number, error?: any }} Outcome
 */

/**
 * @template T
 * @param {Promise<T>} promise
 * @param {number} ms
 * @returns {Promise<T>}
 */
function withTimeout(promise, ms) {
    return new Promise((resolve, reject) => {
        const timer = setTimeout(() => reject(new Error(`timed out after ${ms} ms`)), ms);
        promise.then(resolve, reject).finally(() => clearTimeout(timer));
    });
}

/**
 * @param {{
 *   write: (bytes: Uint8Array) => Promise<any>,
 *   replies: boolean,
 *   log: (kind: string, text: string) => void,
 *   timeoutMs?: number,
 *   retryMs?: number,
 *   attempts?: number,
 * }} options replies: the trainer answers each command (FTMS), or not (FE-C)
 */
function createTrainerControl({ write, replies, log, timeoutMs = CONTROL_TIMEOUT_MS, retryMs = RETRY_MS, attempts = ATTEMPTS }) {
    let closed = false;
    let answered = false;                 // the trainer answered at least once
    let silent = !replies;                // don't wait for answers
    /** @type {{ op: number, resolve: (reply: Reply | null) => void } | null} */
    let waiter = null;
    /** @type {string | null} the target the trainer has, as hex */
    let confirmed = null;
    /** @type {Command | null} */
    let current = null;
    /** @type {Command | null} */
    let pending = null;
    /** @type {Command | null} */
    let latest = null;
    /** @type {Uint8Array[]} commands to send before the next target */
    let first = [];
    let forget = false;                   // what the trainer was told no longer counts
    /** @type {Promise<boolean> | null} */
    let running = null;

    /**
     * @param {Uint8Array} bytes
     * @returns {Promise<Outcome>}
     */
    async function exchange(bytes) {
        if (closed) return { status: 'closed' };
        // listening before the write: the answer can come before the write is done
        /** @type {Promise<Reply | null> | null} */
        const reply = silent ? null : new Promise(resolve => { waiter = { op: bytes[0], resolve }; });
        try {
            await write(bytes);
        } catch (error) {
            waiter = null;
            return closed ? { status: 'closed' } : { status: 'error', error };
        }
        if (closed) return { status: 'closed' };
        if (!reply) return { status: 'ok' };
        const got = await withTimeout(reply, timeoutMs).catch(() => undefined);
        waiter = null;
        if (closed) return { status: 'closed' };
        if (!got) return { status: 'timeout' };
        return got.ok ? { status: 'ok' } : { status: 'refused', code: got.resultCode };
    }

    /**
     * @param {Command} cmd
     * @returns {Promise<boolean>}
     */
    async function deliver(cmd) {
        let asked = false;
        log('control', cmd.what);
        for (let attempt = 1; attempt <= attempts; attempt++) {
            const out = await exchange(cmd.bytes);
            if (out.status === 'ok') return true;
            if (out.status === 'closed') return false;
            if (out.status === 'refused') {
                if (out.code === FtmsResultCode.opCodeNotSupported && cmd.fallback) return deliver(cmd.fallback);
                if (out.code !== FtmsResultCode.controlNotPermitted || asked) return false;
                asked = true;
                await exchange(encodeRequestControl());
            } else {
                const why = out.status === 'timeout' ? 'no answer' : (out.error?.message || String(out.error));
                if (attempt === attempts) {
                    log('error', `${cmd.what} not sent: ${why}`);
                    return false;
                }
                log('retry', `${cmd.what}: ${why}, trying again`);
                if (out.status === 'error') await new Promise(resolve => setTimeout(resolve, retryMs));
            }
            if (closed || pending) return false;
        }
        return false;
    }

    async function run() {
        await null;                       // changes made in one go count as one
        let sent = false;
        while (!closed && (forget || pending)) {
            if (forget) {
                forget = false;
                const list = first;
                first = [];
                for (const bytes of list) await exchange(bytes);
                confirmed = null;
                continue;
            }
            current = /** @type {Command} */ (pending);
            pending = null;
            const key = toHex(current.bytes);
            if (key === confirmed) { sent = true; continue; }
            confirmed = null;
            sent = await deliver(current);
            if (sent) confirmed = key;
        }
        current = null;
        running = null;
        return sent && !closed;
    }

    /**
     * Make this the trainer's target.
     * @param {Command} cmd
     * @returns {Promise<boolean>} whether the trainer has the newest target
     */
    function target(cmd) {
        if (closed) return Promise.resolve(false);
        latest = cmd;
        // back to what is being sent: nothing waits behind it any more
        pending = running && current && toHex(current.bytes) === toHex(cmd.bytes) ? null : cmd;
        running ??= run();
        return running;
    }

    /**
     * Commands that change who controls the trainer (request control, reset);
     * what it was told before no longer counts.
     * @param {ArrayLike<number>[]} commands
     * @param {{ resend?: boolean }} [options] resend: then send the newest target again
     */
    function again(commands, { resend = false } = {}) {
        if (closed) return Promise.resolve(false);
        forget = true;
        first.push(...commands.map(c => Uint8Array.from(c)));
        if (resend) pending ??= latest;
        running ??= run();
        return running;
    }

    /**
     * One command while setting up, sent once. A trainer that doesn't answer
     * its first is not waited for after that.
     * @param {ArrayLike<number>} command
     */
    async function request(command) {
        const out = await exchange(Uint8Array.from(command));
        if (out.status === 'timeout' && !answered) {
            silent = true;
            log('status', 'Trainer does not answer commands; sending without waiting');
        }
        if (out.status === 'error') throw out.error;
        return out.status === 'ok';
    }

    /** @param {Reply} reply */
    function onReply(reply) {
        answered = true;
        silent = !replies;
        if (waiter && waiter.op === reply.requestOpCode) waiter.resolve(reply);
    }

    function close() {
        closed = true;
        pending = null;
        first = [];
        waiter?.resolve(null);
    }

    return Object.freeze({ target, again, request, onReply, close });
}

export { CONTROL_TIMEOUT_MS, withTimeout, createTrainerControl };
