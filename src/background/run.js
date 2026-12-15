// @ts-check
//
// Background work: what the app does by itself now and then, also while it is
// in the background or closed (Android: BackgroundWorker.java; the desktop and
// the browser: a timer while the app is open, src/background/app.js).
//
//   runBackgroundJobs({reason, budgetMs, only})
//     -> {ran: true, at, reason, ms, jobs: {<job>: {ok, ...} | {skipped} | {error}}}
//      | {ran: false, skipped: 'off' | 'busy' | 'no-rider'}
//
// The jobs, in this order:
//   sync        the connectors (Garmin, intervals.icu): new rides and the plan
//   circles     new posts, comments and kudos from the rider's circles and follows
//   plan        rides that arrived linked to the planned workout of their day
//   challenges  the joined challenges graded, when rides arrived: medals, bests
//   backup      a backup, when one is due
//   reminder    today's planned workout, when past the reminder time
//   notify      what the jobs found told (notify/sources.js), once
//
// One run at a time (a lock in localStorage that expires), within a time budget
// (a job that doesn't fit is skipped, one that takes too long is left behind),
// and each job on its own: one failing never stops the next. The notifications
// come from the events the jobs send, through the notify module: its switches
// and its seen ledger, so a second run never tells the same thing twice.
//
import { bgSettings, bgLast, bgState } from './settings.js';

const JOBS = /** @type {const} */ (['sync', 'circles', 'plan', 'challenges', 'backup', 'reminder', 'notify']);
/** @typedef {typeof JOBS[number]} JobName */
/** @typedef {{reason: string, results: Record<string, any>, deadline: number}} JobContext */
/** @typedef {(ctx: JobContext) => Promise<Record<string, any> | void>} Job */

const LOCK_KEY = 'daft:bg:lock';
// runs while the app is open: its own minute timer gives the reminder
const IN_APP = ['timer', 'focus'];
const DEFAULT_BUDGET_MS = 60_000;
// what the notify job always gets, even when the others used the budget
const NOTIFY_RESERVE_MS = 3_000;
// rides from these last days may be linked to their planned workout
const PLAN_DAYS = 3;
const CONSIDERED_MAX = 300;
const DAY_MS = 86_400_000;

// ---------- the lock ----------

/** @param {any} storage @param {number} now @param {number} ttl @returns {string | null} the lock's id, or null when another run holds it */
function takeLock(storage, now, ttl) {
    try {
        const cur = JSON.parse(storage.getItem(LOCK_KEY) ?? 'null');
        if(cur && Number(cur.until) > now) return null;
        const id = `${now}-${Math.random().toString(36).slice(2)}`;
        storage.setItem(LOCK_KEY, JSON.stringify({id, until: now + ttl}));
        // two at once: the one written last holds it
        return JSON.parse(storage.getItem(LOCK_KEY) ?? 'null')?.id === id ? id : null;
    } catch {
        return null;
    }
}

/** @param {any} storage @param {string} id */
function releaseLock(storage, id) {
    try {
        if(JSON.parse(storage.getItem(LOCK_KEY) ?? 'null')?.id === id) storage.removeItem(LOCK_KEY);
    } catch { /* gone */ }
}

// ---------- the plan ----------

/** 'YYYY-MM-DD' of a time, local @param {number} ms */
function dayOf(ms) {
    const d = new Date(ms);
    return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`;
}

/**
 * Which recent rides go with which planned workout: a ride of the last days not
 * linked yet and never looked at before, to an open entry of its day (the
 * entry with its workout first, as a saved ride is matched).
 * @param {any[]} summaries @param {any[]} entries
 * @param {{sinceDay: string, considered: string[], match: (s: any, entries: any[]) => string | null}} o
 * @returns {{links: Array<{entryId: string, rideId: string}>, looked: string[]}}
 */
function planLinks(summaries, entries, {sinceDay, considered, match}) {
    const seen = new Set(considered.map(String));
    const linked = new Set(entries.filter(e => e?.rideId).map(e => String(e.rideId)));
    let open = entries.slice();
    const links = [];
    const looked = [];
    for(const s of summaries ?? []) {
        const id = String(s?.id ?? '');
        if(!id || !s.day || s.day < sinceDay || s.hidden || seen.has(id) || linked.has(id)) continue;
        looked.push(id);
        const entryId = match(s, open);
        if(!entryId) continue;
        links.push({entryId, rideId: id});
        open = open.map(e => (e.id === entryId ? {...e, rideId: id} : e));
    }
    return {links, looked};
}

/** A mark of the rider's rides: it changes when one arrives or goes. @param {any[]} summaries */
function ridesMark(summaries) {
    const ids = (summaries ?? []).map(s => String(s?.id ?? '')).filter(Boolean).sort();
    return `${ids.length}:${ids[ids.length - 1] ?? ''}`;
}

// ---------- the jobs ----------

// the app's modules the jobs use, loaded when a job runs (tests give their own)
const MODULES = {
    connectors: () => import('../connectors/index.js'),
    backend: () => import('../daft-backend/index.js'),
    history: () => import('../training/history.js'),
    plan: () => import('../training/plan.js'),
    challengeActions: () => import('../views/challenge-actions.js'),
    backup: () => import('../backup/app.js'),
    sources: () => import('../notify/sources.js'),
    db: () => import('../db.js'),
    functions: () => import('../functions.js'),
};
/** @typedef {{[K in keyof typeof MODULES]: () => Promise<any>}} Modules */

/** The app's own jobs. @param {Modules} m @returns {Record<JobName, Job>} */
function defaultJobs(m) {
    return {
        async sync() {
            const {connectors} = await m.connectors();
            const out = await connectors.syncAll({manual: false});
            const rides = (Number(out?.garmin?.activitiesImported) || 0) + (Number(out?.intervals?.activitiesImported) || 0);
            const errors = [out?.garmin?.error, out?.intervals?.error].filter(Boolean);
            return {rides, ...(errors.length ? {warn: String(errors[0]).slice(0, 200)} : {})};
        },
        async circles() {
            const {refreshCircles} = await m.backend();
            await refreshCircles();
            return {};
        },
        async plan() {
            const [{history}, {matchRide}] = await Promise.all([m.history(), m.plan()]);
            const [summaries, entries] = await Promise.all([history.summaries(), history.planEntries()]);
            const st = bgState.get();
            const {links, looked} = planLinks(summaries, entries, {
                sinceDay: dayOf(Date.now() - PLAN_DAYS * DAY_MS), considered: st.planConsidered ?? [], match: matchRide,
            });
            for(const l of links) await history.linkRide(l.entryId, l.rideId);   // sends plan:matched
            bgState.set({planConsidered: [...(st.planConsidered ?? []), ...looked].slice(-CONSIDERED_MAX)});
            return {linked: links.length};
        },
        async challenges(ctx) {
            const {history} = await m.history();
            const mark = ridesMark(await history.summaries());
            const arrived = Number(ctx.results.sync?.rides) > 0;
            if(!arrived && bgState.get().challengesMark === mark) return {graded: false};
            // exactly what the Challenges panel does: grades, records medals, sends challenges:graded
            const {refreshActiveProgress} = await m.challengeActions();
            const res = await refreshActiveProgress();
            bgState.set({challengesMark: mark});
            return {graded: true, medals: res?.newlyEarned?.length ?? 0};
        },
        async backup() {
            const [{schedule}, {xf}] = await Promise.all([m.backup(), m.functions()]);
            const file = await schedule.runIfDue();
            if(file) xf.dispatch('backup:written', {name: file.name});
            return {written: Boolean(file)};
        },
        async reminder() {
            const [{remindIfDue}, {db}] = await Promise.all([m.sources(), m.db()]);
            return {due: await remindIfDue({ftp: () => Number(db.ftp) || 250})};
        },
        async notify() {
            const {notifySettled} = await m.sources();
            await notifySettled();
            return {};
        },
    };
}

/** Whether there is a rider to work for: the welcome done and the key open. */
async function riderReady() {
    try {
        if(globalThis.localStorage?.getItem('daft:welcome-skipped') !== '1') return false;
        const {getVaultStatus} = await MODULES.backend();
        return getVaultStatus() === 'ready';
    } catch {
        return false;
    }
}

const TIMEOUT = Symbol('timeout');

/** @template T @param {Promise<T>} p @param {number} ms @returns {Promise<T | typeof TIMEOUT>} */
function within(p, ms) {
    /** @type {any} */
    let timer;
    return Promise.race([p, new Promise(resolve => { timer = setTimeout(() => resolve(TIMEOUT), ms); })])
        .finally(() => clearTimeout(timer));
}

let running = /** @type {Promise<any> | null} */ (null);

/**
 * Runs the background jobs once (see the top of this file).
 * @param {{
 *   reason?: string,
 *   budgetMs?: number,
 *   only?: JobName[],
 *   jobs?: Partial<Record<JobName, Job>>,
 *   modules?: Partial<Modules>,
 *   ready?: () => Promise<boolean>,
 *   now?: () => number,
 *   storage?: any,
 *   force?: boolean,
 * }} [opts]
 */
async function runBackgroundJobs(opts = {}) {
    const reason = opts.reason ?? 'timer';
    const now = opts.now ?? Date.now;
    const storage = opts.storage ?? globalThis.localStorage;
    const budget = Math.max(1000, opts.budgetMs ?? DEFAULT_BUDGET_MS);
    // the reminder is the notifications' switch, not this one
    if(!opts.force && reason !== 'reminder' && !bgSettings.get().on) return {ran: false, skipped: 'off'};
    // the reminder is small and told once a day anyway: it never waits for a run
    const alone = reason !== 'reminder';
    if(alone && running) return {ran: false, skipped: 'busy'};
    const lock = alone ? takeLock(storage, now(), budget + 30_000) : '';
    if(lock === null) return {ran: false, skipped: 'busy'};
    // a job left behind still runs: the lock then stays until it expires
    let leftBehind = false;
    const run = (async () => {
        try {
            if(!await (opts.ready ?? riderReady)()) return {ran: false, skipped: 'no-rider'};
            const jobs = {...defaultJobs({...MODULES, ...(opts.modules ?? {})}), ...(opts.jobs ?? {})};
            const only = opts.only ?? (reason === 'reminder' ? ['reminder', 'notify'] : JOBS.filter(j => j !== 'reminder' || !IN_APP.includes(reason)));
            const start = now();
            const deadline = start + budget;
            /** @type {Record<string, any>} */
            const results = {};
            for(const name of JOBS) {
                if(!only.includes(name)) continue;
                const left = Math.max(deadline - now(), name === 'notify' ? NOTIFY_RESERVE_MS : 0);
                if(left <= 0) { results[name] = {skipped: 'budget'}; continue; }
                try {
                    const out = await within(Promise.resolve().then(() => jobs[name]({reason, results, deadline})), left);
                    if(out === TIMEOUT) leftBehind = true;
                    results[name] = out === TIMEOUT ? {error: 'timeout'} : {ok: true, ...(out ?? {})};
                } catch(e) {
                    results[name] = {error: String(e instanceof Error ? e.message : e).slice(0, 200)};
                    console.warn(`:background :${name}`, e);
                }
            }
            const done = {ran: true, at: new Date(start).toISOString(), reason, ms: now() - start, jobs: results};
            try { bgLast.set(done); } catch { /* storage full */ }
            return done;
        } finally {
            if(lock && !leftBehind) releaseLock(storage, lock);
        }
    })();
    if(!alone) return run;
    running = run;
    try { return await run; } finally { running = null; }
}

export { runBackgroundJobs, planLinks, ridesMark, takeLock, releaseLock, riderReady, dayOf, JOBS, LOCK_KEY, DEFAULT_BUDGET_MS };
