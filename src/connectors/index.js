// @ts-check
//
// Phase 5 connector orchestrator: wires the sealed credential vault, Garmin
// Personal API, intervals.icu (pull + two-way plan sync), wellness store,
// ignoredExternalIds deletion isolation, startup/background throttling, and
// 429 rate-limit cooldowns.
//

import { xf as defaultXf } from '../functions.js';
import { idb as defaultIdb } from '../storage/idb.js';
import { durable } from '../storage/durable.js';
import { platformSealers } from '../storage/key-vault.js';
import { platform } from '../platform/index.js';
import { riders as defaultRiders } from '../riders.js';
import { history as defaultHistory } from '../training/history.js';
import { thresholds as defaultThresholds } from '../training/rider-thresholds.js';
import { sameRide } from '../training/merge.js';
import { createConnectorVault } from './vault.js';
import { upsertWellnessBatch } from './wellness-store.js';
import { connectorFetch } from './transport.js';
import { createGarminFiles } from './garmin-files.js';
import {
    PERSONAL_USE_NOTICE,
    REVOKED_MESSAGE,
    buildGarminDateWindows,
    computeGarminStatus,
    createGarminClient,
    extractFitPayload,
    garminActivityToSummary,
    garminThresholdsFrom,
    garminWellnessFrom,
} from './garmin.js';
import {
    computeIntervalsStatus,
    createIntervalsClient,
    gunzipped,
    intervalsActivityToSummary,
    intervalsFitFilePath,
    intervalsOriginalFilePath,
    intervalsWellnessFrom,
    isIntervalsStub,
    normalizeAthleteId,
    parseZwoLite,
    syncIntervalsPlanTwoWay,
    writeZwoLite,
} from './intervals.js';

const DAY_MS = 86_400_000;
const DEFAULT_MIN_SYNC_INTERVAL_MS = 15 * 60 * 1000;
const DEFAULT_COOLDOWN_BASE_MS = 30_000;
const DEFAULT_MAX_COOLDOWN_MS = 60 * 60 * 1000;
const GARMIN_HEALTH_FIRST_DAYS = 90;
const GARMIN_HEALTH_OVERLAP_DAYS = 3;
const GARMIN_ACTIVITY_FIRST_DAYS = 365;
const GARMIN_ACTIVITY_OVERLAP_DAYS = 7;
const INTERVALS_FIRST_DAYS = 365;
const INTERVALS_OVERLAP_DAYS = 7;
const FAILED_PAUSE_MS = 60_000;        // before a background sync tries again after one that failed
const GARMIN_PAGE_SIZE = 100;
const GARMIN_FILES_BACKGROUND = 25;   // .fit files per sync the rider didn't ask for; Sync Now gets them all (intervals.icu's too)
const GARMIN_FILES_NOTIFY = 25;       // the screens follow after this many files
const GARMIN_FILE_PAUSE_MS = 250;
const GARMIN_FILE_FAILURES = 3;
// older history, on the rider's request: a few 28-day health windows per sync
// (8 requests each), so Garmin never sees a burst; activities in one go
const GARMIN_HISTORY_RANGES = /** @type {const} */ ({ '3m': 91, '6m': 182, '1y': 365, '2y': 730, all: null });
const GARMIN_HISTORY_ALL_FROM = '2000-01-01';
const GARMIN_HISTORY_WINDOWS = 3;
const GARMIN_HISTORY_WINDOWS_MANUAL = 6;
const GARMIN_HISTORY_EMPTY_STOP = 4;      // 'all': this many empty windows in a row, nothing older
const GARMIN_HISTORY_PAUSE_MS = 1500;
const GARMIN_WINDOW_DAYS = 28;       // in a row: leave the rest for the next sync

/** @param {number} ms */
function isoDay(ms) {
    return new Date(ms).toISOString().slice(0, 10);
}

/**
 * Creates an isolated or singleton connector orchestrator.
 * @param {{
 *   vault?: ReturnType<typeof createConnectorVault>,
 *   storage?: import('./vault.js').KeyValue,
 *   sealers?: import('../storage/key-vault.js').Sealer[],
 *   idb?: typeof defaultIdb,
 *   xf?: typeof defaultXf,
 *   riders?: typeof defaultRiders,
 *   history?: typeof defaultHistory,
 *   thresholds?: typeof defaultThresholds,
 *   fetch?: typeof globalThis.fetch,
 *   garminBaseUrl?: string,
 *   intervalsBaseUrl?: string,
 *   now?: () => number,
 *   sleep?: (ms: number) => Promise<void>,
 *   minSyncIntervalMs?: number,
 *   cooldownBaseMs?: number,
 *   maxCooldownMs?: number,
 *   baseBackoffMs?: number,
 *   maxBackoffMs?: number,
 *   maxRetries?: number,
 *   parseWorkout?: (text: string) => any,
 *   toZwo?: (workout: any) => string | null,
 *   profile?: (day?: string) => { ftp?: number, weight?: number },
 * }} [options] profile: the rider's FTP and weight; on a day, the FTP the rider had then
 */
function createConnectorSync(options = {}) {
    const idb = options.idb ?? defaultIdb;
    const bus = options.xf ?? defaultXf;
    const riders = options.riders ?? defaultRiders;
    const history = options.history ?? defaultHistory;
    const thresholds = options.thresholds ?? defaultThresholds;
    const now = options.now ?? (() => Date.now());
    const minSyncIntervalMs = options.minSyncIntervalMs ?? DEFAULT_MIN_SYNC_INTERVAL_MS;
    const cooldownBaseMs = options.cooldownBaseMs ?? DEFAULT_COOLDOWN_BASE_MS;
    const maxCooldownMs = options.maxCooldownMs ?? DEFAULT_MAX_COOLDOWN_MS;
    let parseWorkout = options.parseWorkout ?? parseZwoLite;
    let toZwo = options.toZwo ?? writeZwoLite;
    let profile = options.profile ?? (() => ({}));
    const fetchImpl = options.fetch ?? connectorFetch;
    const sleep = options.sleep ?? ((ms) => new Promise((r) => { setTimeout(r, ms); }));
    const files = createGarminFiles({ idb, profile: (day) => profile(day) });

    /**
     * Allows the browser app shell to wire full DOM ZWO codecs and the rider's FTP (of a day) and weight at startup.
     * @param {{ parseWorkout?: (text: string) => any, toZwo?: (workout: any) => string | null, profile?: (day?: string) => { ftp?: number, weight?: number } }} codecs
     */
    function connect(codecs = {}) {
        if (typeof codecs.parseWorkout === 'function') parseWorkout = codecs.parseWorkout;
        if (typeof codecs.toZwo === 'function') toZwo = codecs.toZwo;
        if (typeof codecs.profile === 'function') profile = codecs.profile;
    }

    const vault = options.vault ?? createConnectorVault({
        storage: options.storage ?? durable,
        sealers: options.sealers ?? [],
        riderKey: (k) => riders.key(k),
    });

    const garminClient = createGarminClient({
        fetch: fetchImpl,
        baseUrl: options.garminBaseUrl,
        now,
        sleep: options.sleep,
        baseBackoffMs: options.baseBackoffMs,
        maxBackoffMs: options.maxBackoffMs,
        maxRetries: options.maxRetries,
    });

    const intervalsClient = createIntervalsClient({
        fetch: fetchImpl,
        baseUrl: options.intervalsBaseUrl,
        now,
        sleep: options.sleep,
        baseBackoffMs: options.baseBackoffMs,
        maxBackoffMs: options.maxBackoffMs,
        maxRetries: options.maxRetries,
    });

    /** @type {Map<string, Promise<any>>} */
    const inFlight = new Map();
    let backgroundTimer = null;
    /** @type {AbortController | null} */
    let lifecycleAbort = null;

    function currentRiderId() {
        return riders.current?.()?.id ?? 'default';
    }

    /**
     * @param {number} strikes
     * @param {number} [retryAfterMs]
     */
    function computeRateLimitCooldownMs(strikes, retryAfterMs = 0) {
        const expMs = cooldownBaseMs * (2 ** Math.max(0, strikes - 1));
        return Math.max(retryAfterMs || 0, Math.min(maxCooldownMs, expMs));
    }

    /**
     * Whether a sync nobody asked for should wait: one worked or was tried a moment ago.
     * @param {Record<string, any>} meta
     * @param {number} t
     */
    function tooSoon(meta, t) {
        return t - (meta.lastSyncAt ?? -Infinity) < minSyncIntervalMs
            || t - (meta.lastAttemptAt ?? -Infinity) < Math.min(minSyncIntervalMs, FAILED_PAUSE_MS);
    }

    function emitStatus() {
        const snap = getStatus();
        bus.dispatch('connectors:status', snap);
        if (snap.garmin.state === 'expiring-soon' || snap.garmin.state === 'revoked') {
            bus.dispatch('connectors:warning', {
                service: 'garmin',
                state: snap.garmin.state,
                expiresOn: snap.garmin.expiresOn,
                daysRemaining: snap.garmin.daysRemaining,
                message: snap.garmin.lastError,
            });
        }
        if (snap.intervals.state === 'revoked') {
            bus.dispatch('connectors:warning', {
                service: 'intervals',
                state: snap.intervals.state,
                message: snap.intervals.lastError,
            });
        }
        return snap;
    }

    function notifyTrainingChanged() {
        bus.dispatch('training:changed', now());
    }

    async function ignoredSet() {
        const set = new Set();
        try {
            if (typeof history.ignoredExternalIds === 'function') {
                for (const id of await history.ignoredExternalIds()) set.add(String(id));
            }
            const rows = (await idb.getAll('ignoredExternalIds')) ?? [];
            for (const r of rows) {
                if (r?.id) set.add(String(r.id));
                if (r?.externalId) set.add(String(r.externalId));
            }
        } catch { /* store optional in minimal test harnesses */ }
        return set;
    }

    /**
     * @param {Record<string, any>} summary
     * @param {Set<string>} ignored
     */
    function isIgnoredSummary(summary, ignored) {
        if (!summary) return true;
        if (ignored.has(String(summary.id))) return true;
        if (summary.remote?.externalId && ignored.has(`${summary.source}:${summary.remote.externalId}`)) return true;
        if (summary.remote?.externalId && ignored.has(String(summary.remote.externalId))) return true;
        return false;
    }

    /**
     * Single-flight wrapper per `(rider, service)` so concurrent sync calls coalesce.
     * @template T
     * @param {string} key
     * @param {() => Promise<T>} fn
     * @returns {Promise<T>}
     */
    function singleFlight(key, fn) {
        const slot = `${currentRiderId()}:${key}`;
        if (inFlight.has(slot)) return /** @type {Promise<T>} */ (inFlight.get(slot));
        const p = fn().finally(() => {
            if (inFlight.get(slot) === p) inFlight.delete(slot);
        });
        inFlight.set(slot, p);
        return p;
    }

    function getStatus() {
        const t = now();
        return {
            personalUseNotice: PERSONAL_USE_NOTICE,
            garmin: computeGarminStatus(vault.getMeta('garmin'), t),
            intervals: computeIntervalsStatus(vault.getMeta('intervals'), t),
        };
    }

    /**
     * Validates a Garmin Personal API key via token exchange, seals it in the
     * vault, and runs an initial sync.
     * @param {{ apiKey: string, expiresOn?: string | null, syncOnConnect?: boolean }} input
     */
    async function connectGarmin({ apiKey, expiresOn = null, syncOnConnect = true }) {
        const cleanKey = typeof apiKey === 'string' ? apiKey.trim() : '';
        if (!cleanKey || cleanKey.length < 8) {
            throw new Error('Enter your Garmin Personal API key.');
        }
        const cleanExp = typeof expiresOn === 'string' && /^\d{4}-\d{2}-\d{2}$/.test(expiresOn.trim())
            ? expiresOn.trim()
            : null;
        const { token, tokenExp } = await garminClient.exchangeToken(cleanKey);
        await vault.saveCredentials(
            'garmin',
            { apiKey: cleanKey, token, tokenExp },
            {
                expiresOn: cleanExp,
                connectedAt: now(),
                revoked: false,
                rateLimitedUntil: null,
                lastError: null,
            },
        );
        emitStatus();
        if (syncOnConnect) {
            await syncGarmin({ manual: true, maxFiles: GARMIN_FILES_BACKGROUND });
        }
        return getStatus().garmin;
    }

    /**
     * Wipes the Garmin Personal API key and cached token from storage and memory.
     * Synced rides and wellness data remain on-device.
     */
    function disconnectGarmin() {
        vault.wipeCredentials('garmin');
        return emitStatus().garmin;
    }

    /** @param {Record<string, any>} creds */
    function garminSession(creds) {
        return garminClient.session({
            apiKey: creds.apiKey,
            token: creds.token ?? null,
            tokenExp: creds.tokenExp ?? null,
            onToken: async ({ token, tokenExp }) => {
                await vault.saveCredentials('garmin', { apiKey: creds.apiKey, token, tokenExp }, {}, { ifKey: creds.apiKey });
            },
        });
    }

    /**
     * Records why Garmin stopped answering: the key wiped when revoked, a
     * longer wait after each 429, else the message. Nothing when the key it
     * happened with was wiped or replaced meanwhile.
     * @param {any} e
     * @param {string} apiKey
     * @returns {{ error?: string, skipped?: string, revoked?: boolean, rateLimited?: boolean, cooldownMs?: number, strikes?: number, status: ReturnType<typeof computeGarminStatus> }}
     */
    function garminFailure(e, apiKey) {
        if (!vault.holds('garmin', apiKey)) return { skipped: 'disconnected', status: getStatus().garmin };
        const meta = vault.getMeta('garmin') ?? {};
        if (e?.revoked) {
            vault.wipeCredentials('garmin', {
                keepMeta: {
                    expiresOn: meta.expiresOn ?? null,
                    lastSyncAt: now(),
                    revoked: true,
                    lastError: REVOKED_MESSAGE,
                },
            });
            emitStatus();
            return { error: REVOKED_MESSAGE, revoked: true, status: getStatus().garmin };
        }
        if (e?.rateLimited || e?.status === 429) {
            const strikes = Number(meta.rateLimitStrikes ?? 0) + 1;
            const waitMs = computeRateLimitCooldownMs(strikes, e.retryAfterMs);
            vault.updateMeta('garmin', {
                rateLimitStrikes: strikes,
                rateLimitedUntil: now() + waitMs,
                lastError: e.message || 'Garmin rate limit reached.',
            });
            emitStatus();
            return { error: e.message, rateLimited: true, cooldownMs: waitMs, strikes, status: getStatus().garmin };
        }
        const message = String(e?.message ?? e).slice(0, 300);
        vault.updateMeta('garmin', { lastError: message });
        emitStatus();
        return { error: message, status: getStatus().garmin };
    }

    /**
     * Downloads one activity's original file and keeps it. False when Garmin
     * has no readable .fit for it; throws when Garmin refuses or can't be reached.
     * @param {ReturnType<typeof garminSession>} session
     * @param {string} id garmin-<activityId>
     */
    async function downloadFit(session, id) {
        const activityId = id.replace(/^garmin-/, '');
        let archive = null;
        try {
            archive = await session.get(
                `/download-service/files/activity/${encodeURIComponent(activityId)}`,
                { raw: true, accept: 'application/zip, application/x-zip-compressed, application/octet-stream' },
            );
        } catch (err) {
            if (/** @type {any} */ (err)?.status !== 404) throw err;
        }
        const bytes = archive ? await extractFitPayload(archive) : null;
        if (!bytes) {
            await files.markNone(id);
            return false;
        }
        return files.keep(id, bytes);
    }

    /**
     * Gets the .fit of every activity of a service that misses it, newest
     * first. What is stored stays stored when the service stops answering halfway.
     * @param {'garmin' | 'intervals'} source
     * @param {(id: string) => Promise<boolean>} download
     * @param {Set<string>} ignored
     * @param {number} max
     * @param {() => boolean} connected
     */
    async function downloadMissingFits(source, download, ignored, max, connected) {
        const ids = (await files.missing((row) => isIgnoredSummary(row, ignored), source)).slice(0, max);
        let stored = 0;
        let failures = 0;
        /** @type {string | null} */
        let problem = null;
        let asked = false;
        try {
            for (const id of ids) {
                if (!connected()) break;
                if (await files.relink(id)) { stored += 1; continue; }
                if (asked) await sleep(GARMIN_FILE_PAUSE_MS);
                asked = true;
                try {
                    if (await download(id)) stored += 1;
                    failures = 0;
                } catch (err) {
                    const e = /** @type {any} */ (err);
                    if (e?.revoked || e?.rateLimited || e?.name === 'QuotaExceededError') throw e;
                    problem = `Some activity files could not be downloaded. ${String(e?.message ?? e)}`.slice(0, 300);
                    failures += 1;
                    if (failures >= GARMIN_FILE_FAILURES) break;
                }
                if (stored > 0 && stored % GARMIN_FILES_NOTIFY === 0) notifyTrainingChanged();
            }
        } finally {
            if (stored > 0) notifyTrainingChanged();
        }
        return { stored, problem };
    }

    /**
     * The file of a Garmin or intervals.icu activity the rider opened,
     * downloaded when it isn't here: Garmin's copy first, else intervals.icu's.
     * @param {string} id the ride's id (or that of the ride a service's copy was merged into)
     * @returns {Promise<{ stored?: boolean, reason?: 'not-garmin' | 'garmin-not-connected' | 'garmin-rate-limited' | 'garmin-no-file' | 'garmin-failed' | 'intervals-not-connected' | 'intervals-rate-limited' | 'intervals-no-file' | 'intervals-failed' }>}
     */
    async function ensureRideFile(id) {
        const isGarmin = (/** @type {any} */ x) => String(x).startsWith('garmin-');
        const isIcu = (/** @type {any} */ x) => String(x).startsWith('icu-');
        const ids = [id, ...((await history.summaries()).find((s) => s.id === id || s.mergedIds?.includes?.(id))?.mergedIds ?? [])];
        const here = async (/** @type {any} */ x) => Boolean(x && (await idb.get('externalRides', x))?.id);
        const garminId = ids.find(isGarmin);
        const icuId = ids.find(isIcu);
        if (await here(garminId)) {
            const got = await ensureGarminFile(/** @type {string} */ (garminId));
            if (got.stored || !(await here(icuId))) return got;
        }
        if (await here(icuId)) return ensureIntervalsFile(/** @type {string} */ (icuId));
        return { reason: 'not-garmin' };
    }

    /** @param {string} garminId @returns {Promise<{ stored?: boolean, reason?: any }>} */
    async function ensureGarminFile(garminId) {
        return singleFlight(`file:${garminId}`, async () => {
            if (await files.relink(garminId)) return { stored: true };
            const meta = vault.getMeta('garmin');
            if (!meta?.hasSecret) return { reason: 'garmin-not-connected' };
            if (meta.rateLimitedUntil > now()) return { reason: 'garmin-rate-limited' };
            const creds = await vault.openCredentials('garmin').catch(() => null);
            if (!creds?.apiKey) return { reason: 'garmin-not-connected' };
            try {
                if (!await downloadFit(garminSession(creds), garminId)) return { reason: 'garmin-no-file' };
                notifyTrainingChanged();
                return { stored: true };
            } catch (err) {
                const failed = garminFailure(err, creds.apiKey);
                if (failed.revoked || failed.skipped) return { reason: 'garmin-not-connected' };
                return { reason: failed.rateLimited ? 'garmin-rate-limited' : 'garmin-failed' };
            }
        });
    }

    /**
     * Downloads one intervals.icu activity's file and keeps it: the original
     * when it is a .fit (gzipped or not), else the .fit intervals.icu makes.
     * False when there is none (or the activity came from Strava, whose
     * files intervals.icu doesn't give); throws when intervals.icu refuses
     * or can't be reached.
     * @param {ReturnType<typeof intervalsClient.session>} session
     * @param {string} id icu-<activityId>
     */
    async function downloadIntervalsFile(session, id) {
        const row = await idb.get('externalRides', id);
        if (!row?.id) return false;
        if (String(row.remote?.source ?? '').toUpperCase() === 'STRAVA') {
            await files.markNone(id);
            return false;
        }
        const activityId = id.replace(/^icu-/, '');
        let bytes = null;
        for (const path of [intervalsOriginalFilePath(activityId), intervalsFitFilePath(activityId)]) {
            const got = await session.request('GET', path, undefined, { raw: true, missingOk: true });
            bytes = got ? await extractFitPayload(await gunzipped(got)) : null;
            if (bytes) break;
        }
        if (!bytes) {
            await files.markNone(id);
            return false;
        }
        return files.keep(id, bytes);
    }

    /** @param {string} icuId @returns {Promise<{ stored?: boolean, reason?: any }>} */
    async function ensureIntervalsFile(icuId) {
        return singleFlight(`file:${icuId}`, async () => {
            if (await files.relink(icuId)) return { stored: true };
            const meta = vault.getMeta('intervals');
            if (!meta?.hasSecret) return { reason: 'intervals-not-connected' };
            if (meta.rateLimitedUntil > now()) return { reason: 'intervals-rate-limited' };
            const creds = await vault.openCredentials('intervals').catch(() => null);
            if (!creds?.apiKey) return { reason: 'intervals-not-connected' };
            const aid = normalizeAthleteId(meta.athleteId);
            try {
                if (!await downloadIntervalsFile(intervalsClient.session({ apiKey: creds.apiKey, athleteId: aid }), icuId)) return { reason: 'intervals-no-file' };
                notifyTrainingChanged();
                return { stored: true };
            } catch (err) {
                const failed = intervalsFailure(err, creds.apiKey, aid, meta);
                if (failed.revoked || failed.skipped) return { reason: 'intervals-not-connected' };
                return { reason: failed.rateLimited ? 'intervals-rate-limited' : 'intervals-failed' };
            }
        });
    }

    /**
     * Why intervals.icu stopped answering, recorded as for Garmin (garminFailure).
     * @param {any} e @param {string} apiKey @param {string} aid @param {Record<string, any>} meta
     * @returns {{ error?: string, skipped?: string, revoked?: boolean, rateLimited?: boolean, cooldownMs?: number, strikes?: number, status: ReturnType<typeof computeIntervalsStatus> }}
     */
    function intervalsFailure(e, apiKey, aid, meta) {
        if (!vault.holds('intervals', apiKey)) return { skipped: 'disconnected', status: getStatus().intervals };
        if (e?.revoked) {
            vault.wipeCredentials('intervals', {
                keepMeta: {
                    athleteId: aid,
                    lastSyncAt: now(),
                    revoked: true,
                    lastError: e.message || 'intervals.icu rejected the API key.',
                },
            });
            emitStatus();
            return { error: e.message, revoked: true, status: getStatus().intervals };
        }
        if (e?.rateLimited || e?.status === 429) {
            const strikes = Number(meta.rateLimitStrikes ?? 0) + 1;
            const waitMs = computeRateLimitCooldownMs(strikes, e.retryAfterMs);
            vault.updateMeta('intervals', {
                rateLimitStrikes: strikes,
                rateLimitedUntil: now() + waitMs,
                lastError: e.message || 'intervals.icu rate limit reached.',
            });
            emitStatus();
            return { error: e.message, rateLimited: true, cooldownMs: waitMs, strikes, status: getStatus().intervals };
        }
        const message = String(e?.message ?? e).slice(0, 300);
        vault.updateMeta('intervals', { lastError: message });
        emitStatus();
        return { error: message, status: getStatus().intervals };
    }

    /**
     * One window of Garmin daily health, saved. @returns {Promise<any[]>} the days saved
     * @param {ReturnType<typeof garminSession>} session @param {string} a @param {string} b @param {string} riderId
     */
    async function fetchHealth(session, a, b, riderId) {
        const q = `startDate=${a}&endDate=${b}`;
        const daysMap = garminWellnessFrom({
            hrv: await session.get(`/hrv-service/hrv/daily/${a}/${b}`, { optional: true }),
            daily: await session.get(`/usersummary-service/v2/dailysummaries?${q}`, { optional: true }),
            sleep: await session.get(`/sleep-service/sleep/dailySleepSummariesByDate?${q}`, { optional: true }),
            bodyBattery: await session.get(`/wellness-service/wellness/bodyBattery/reports/daily?${q}`, { optional: true }),
            stress: await session.get(`/usersummary-service/stats/stress/daily/${a}/${b}`, { optional: true }),
            spo2: await session.get(`/wellness-service/wellness/dailySpo2/${a}/${b}`, { optional: true }),
            weight: await session.get(`/weight-service/weight/range/${a}/${b}?includeAll=true`, { optional: true }),
            vo2: await session.get(`/metrics-service/metrics/maxmet/daily/${a}/${b}`, { optional: true }),
        });
        return upsertWellnessBatch({ rider: riderId, source: 'garmin', days: daysMap, idb, now: now() });
    }

    /**
     * Garmin's activities between two days, stored; figures read from a file stay.
     * @param {ReturnType<typeof garminSession>} session @param {string} fromAct @param {string} toAct @param {Set<string>} ignored
     */
    async function importActivities(session, fromAct, toAct, ignored) {
        let imported = 0;
        let skipped = 0;
        for (let start = 0, page = 0; page < 50; start += GARMIN_PAGE_SIZE, page++) {
            const res = await session.get(
                `/activitylist-service/activities/search/activities?start=${start}&limit=${GARMIN_PAGE_SIZE}&startDate=${fromAct}&endDate=${toAct}`,
            );
            const list = Array.isArray(res) ? res : (Array.isArray(res?.activityList) ? res.activityList : []);
            for (const raw of list) {
                const summary = garminActivityToSummary(raw);
                if (!summary) continue;
                if (isIgnoredSummary(summary, ignored)) {
                    skipped += 1;
                    continue;
                }
                const prev = await idb.get('externalRides', summary.id);
                // figures read from the activity's own file stay; its name may change at Garmin
                const merged = prev?.hasFit ? { ...summary, ...prev, name: summary.name, notes: prev.notes ?? summary.notes ?? null } : {
                    ...summary,
                    fitStatus: prev?.fitStatus ?? null,
                    notes: prev?.notes ?? summary.notes ?? null,
                    workoutId: prev?.workoutId ?? summary.workoutId ?? null,
                    decoupling: prev?.decoupling ?? summary.decoupling ?? null,
                    durability: prev?.durability ?? summary.durability ?? null,
                };
                await idb.put('externalRides', merged);
                imported += 1;
            }
            if (list.length < GARMIN_PAGE_SIZE) break;
        }
        return { imported, skipped };
    }

    /** How far back Garmin history goes, and how far it got. */
    function garminHistory() {
        const m = vault.getMeta('garmin') ?? {};
        const t = now();
        return {
            range: typeof m.historyRange === 'string' ? m.historyRange : null,
            from: m.historyFrom ?? null,
            healthOldest: m.healthOldest ?? isoDay(t - GARMIN_HEALTH_FIRST_DAYS * DAY_MS),
            activitiesOldest: m.actOldest ?? isoDay(t - GARMIN_ACTIVITY_FIRST_DAYS * DAY_MS),
            done: !m.historyFrom || !!m.historyDone,
        };
    }

    /**
     * Goes back further: '3m' … '2y' or 'all'. Activities come at once; health
     * a few weeks per sync, until it reaches that day (or, for all, finds
     * nothing older). Starts a sync now.
     * @param {keyof typeof GARMIN_HISTORY_RANGES} range
     */
    async function setGarminHistory(range) {
        if (!(range in GARMIN_HISTORY_RANGES)) throw new Error('Unknown history range');
        const days = GARMIN_HISTORY_RANGES[range];
        const from = days === null ? GARMIN_HISTORY_ALL_FROM : isoDay(now() - days * DAY_MS);
        vault.updateMeta('garmin', { historyRange: range, historyFrom: from, historyAll: days === null, historyDone: false, historyEmpty: 0 });
        emitStatus();
        return syncGarmin({ manual: true });
    }

    /**
     * One step of the history the rider asked for: activities back to that
     * day, and a few health windows going back from the oldest one here.
     * @param {ReturnType<typeof garminSession>} session @param {Set<string>} ignored @param {boolean} manual @param {() => boolean} connected
     */
    async function backfillHistory(session, ignored, manual, connected) {
        const m = vault.getMeta('garmin') ?? {};
        if (!m.historyFrom || m.historyDone) return { activities: 0, health: 0 };
        const from = m.historyFrom;
        const h = garminHistory();
        let activities = 0;
        if (h.activitiesOldest > from) {
            activities = (await importActivities(session, from, h.activitiesOldest, ignored)).imported;
            vault.updateMeta('garmin', { actOldest: from });
        }
        const riderId = currentRiderId();
        let oldest = h.healthOldest;
        let empty = m.historyEmpty ?? 0;
        let health = 0;
        const max = manual ? GARMIN_HISTORY_WINDOWS_MANUAL : GARMIN_HISTORY_WINDOWS;
        const fromMs = Date.parse(`${from}T00:00:00Z`);
        for (let i = 0; i < max && oldest > from && !(m.historyAll && empty >= GARMIN_HISTORY_EMPTY_STOP); i++) {
            if (!connected()) break;
            if (i > 0) await sleep(GARMIN_HISTORY_PAUSE_MS);
            const endMs = Date.parse(`${oldest}T00:00:00Z`) - DAY_MS;
            const a = isoDay(Math.max(fromMs, endMs - (GARMIN_WINDOW_DAYS - 1) * DAY_MS));
            const saved = await fetchHealth(session, a, isoDay(endMs), riderId);
            health += saved.length;
            empty = saved.length ? 0 : empty + 1;
            oldest = a;
            vault.updateMeta('garmin', { healthOldest: oldest, historyEmpty: empty });
        }
        if (oldest <= from || (m.historyAll && empty >= GARMIN_HISTORY_EMPTY_STOP)) vault.updateMeta('garmin', { historyDone: true });
        return { activities, health };
    }

    /**
     * Pulls Garmin LTHR zones, 28-day wellness windows, activities, and the
     * .fit files still missing (all of them on Sync Now).
     * @param {{ manual?: boolean, maxFiles?: number }} [opts]
     * @returns {Promise<Record<string, any>>}
     */
    async function syncGarmin({ manual = false, maxFiles = manual ? Infinity : GARMIN_FILES_BACKGROUND } = {}) {
        return singleFlight('garmin', async () => {
            const t = now();
            const meta = vault.getMeta('garmin');
            if (!meta?.hasSecret) {
                return { skipped: 'not-connected', status: getStatus().garmin };
            }
            if (typeof meta.rateLimitedUntil === 'number' && meta.rateLimitedUntil > t) {
                emitStatus();
                return { skipped: 'rate-limited', status: getStatus().garmin };
            }
            if (!manual && tooSoon(meta, t)) {
                return { skipped: 'throttled', status: getStatus().garmin };
            }

            const creds = await vault.openCredentials('garmin');
            if (!creds?.apiKey) {
                return { skipped: 'locked', status: getStatus().garmin };
            }

            const session = garminSession(creds);
            const connected = () => vault.holds('garmin', creds.apiKey);
            vault.updateMeta('garmin', { lastAttemptAt: t });

            try {
                // 1. Heart rate threshold zones
                const zones = await session.get('/biometric-service/heartRateZones/v2', { optional: true });
                if (zones && thresholds?.setGarmin) {
                    thresholds.setGarmin(garminThresholdsFrom(zones));
                }

                // 2. Daily wellness in 28-day windows
                const riderId = currentRiderId();
                const existingExternal = ((await idb.getAll('externalRides')) ?? []).filter((r) => r?.source === 'garmin');
                const fromHealth = meta.lastHealthDay
                    ? isoDay(Date.parse(`${meta.lastHealthDay}T00:00:00Z`) - GARMIN_HEALTH_OVERLAP_DAYS * DAY_MS)
                    : isoDay(now() - GARMIN_HEALTH_FIRST_DAYS * DAY_MS);
                const toHealth = isoDay(now());

                let wellnessUpdated = 0;
                let newestHealthDay = meta.lastHealthDay ?? null;
                for (const [a, b] of buildGarminDateWindows(fromHealth, toHealth)) {
                    const saved = await fetchHealth(session, a, b, riderId);
                    wellnessUpdated += saved.length;
                    for (const row of saved) {
                        if (!newestHealthDay || row.day > newestHealthDay) newestHealthDay = row.day;
                    }
                }

                // 3. Activities
                const newestActDay = existingExternal.reduce(
                    (max, r) => (typeof r.day === 'string' && (!max || r.day > max) ? r.day : max),
                    /** @type {string | null} */ (null),
                );
                const fromAct = newestActDay && meta.activitiesBackfilled
                    ? isoDay(Date.parse(`${newestActDay}T00:00:00Z`) - GARMIN_ACTIVITY_OVERLAP_DAYS * DAY_MS)
                    : isoDay(now() - GARMIN_ACTIVITY_FIRST_DAYS * DAY_MS);
                const toAct = isoDay(now() + DAY_MS);
                const ignored = await ignoredSet();

                const got = await importActivities(session, fromAct, toAct, ignored);
                let activitiesImported = got.imported;
                const activitiesIgnored = got.skipped;

                if (!connected()) return { skipped: 'disconnected', status: getStatus().garmin };
                // what came in so far counts, whatever happens to the files
                vault.updateMeta('garmin', { lastHealthDay: newestHealthDay, activitiesBackfilled: true });
                // 3b. older history, if the rider asked for it: a step per sync
                const older = await backfillHistory(session, ignored, manual, connected);
                activitiesImported += older.activities;
                wellnessUpdated += older.health;
                if (wellnessUpdated > 0 || activitiesImported > 0) notifyTrainingChanged();

                // 4. The .fit files still missing, also of activities imported earlier
                const { stored: fitFilesStored, problem } = await downloadMissingFits('garmin', (id) => downloadFit(session, id), ignored, maxFiles, connected);
                if (!connected()) return { skipped: 'disconnected', status: getStatus().garmin };

                vault.updateMeta('garmin', {
                    lastSyncAt: now(),
                    lastError: problem,
                    rateLimitedUntil: null,
                    rateLimitStrikes: 0,
                    revoked: false,
                });
                emitStatus();
                return {
                    activitiesImported,
                    activitiesIgnored,
                    wellnessUpdated,
                    fitFilesStored,
                    status: getStatus().garmin,
                };
            } catch (err) {
                return garminFailure(err, creds.apiKey);
            }
        });
    }

    /**
     * Validates `intervals.icu` credentials, seals them in the vault, and runs initial sync.
     * @param {{ apiKey: string, athleteId?: string, syncOnConnect?: boolean }} input
     */
    async function connectIntervals({ apiKey, athleteId = '0', syncOnConnect = true }) {
        const cleanKey = typeof apiKey === 'string' ? apiKey.trim() : '';
        if (!cleanKey) {
            throw new Error('Enter your intervals.icu API key.');
        }
        const aid = normalizeAthleteId(athleteId);
        // Verify credentials with a lightweight read
        const checkSession = intervalsClient.session({ apiKey: cleanKey, athleteId: aid });
        const todayIso = isoDay(now());
        await checkSession.request('GET', `${checkSession.athletePath}/wellness?oldest=${todayIso}&newest=${todayIso}`);

        await vault.saveCredentials(
            'intervals',
            { apiKey: cleanKey },
            {
                athleteId: aid,
                connectedAt: now(),
                revoked: false,
                rateLimitedUntil: null,
                lastError: null,
            },
        );
        emitStatus();
        if (syncOnConnect) {
            await syncIntervals({ manual: true, maxFiles: GARMIN_FILES_BACKGROUND });
        }
        return getStatus().intervals;
    }

    /**
     * Wipes the `intervals.icu` API key from storage and memory.
     */
    function disconnectIntervals() {
        vault.wipeCredentials('intervals');
        return emitStatus().intervals;
    }

    /**
     * Pulls `intervals.icu` activities, power curves, daily wellness, runs
     * deterministic two-way workout & plan sync, and gets the activities'
     * files still missing (all of them on Sync Now).
     * @param {{ manual?: boolean, maxFiles?: number }} [opts]
     * @returns {Promise<Record<string, any>>}
     */
    async function syncIntervals({ manual = false, maxFiles = manual ? Infinity : GARMIN_FILES_BACKGROUND } = {}) {
        return singleFlight('intervals', async () => {
            const t = now();
            const meta = vault.getMeta('intervals');
            if (!meta?.hasSecret) {
                return { skipped: 'not-connected', status: getStatus().intervals };
            }
            if (typeof meta.rateLimitedUntil === 'number' && meta.rateLimitedUntil > t) {
                emitStatus();
                return { skipped: 'rate-limited', status: getStatus().intervals };
            }
            if (!manual && tooSoon(meta, t)) {
                return { skipped: 'throttled', status: getStatus().intervals };
            }

            const creds = await vault.openCredentials('intervals');
            if (!creds?.apiKey) {
                return { skipped: 'locked', status: getStatus().intervals };
            }

            const aid = normalizeAthleteId(meta.athleteId);
            const session = intervalsClient.session({ apiKey: creds.apiKey, athleteId: aid });
            const connected = () => vault.holds('intervals', creds.apiKey);
            vault.updateMeta('intervals', { lastAttemptAt: t });

            try {
                const riderId = currentRiderId();
                const ignored = await ignoredSet();
                const existingExternal = ((await idb.getAll('externalRides')) ?? []).filter((r) => r?.source === 'intervals');
                const newestDay = existingExternal.reduce(
                    (max, r) => (typeof r.day === 'string' && (!max || r.day > max) ? r.day : max),
                    /** @type {string | null} */ (null),
                );
                const oldest = newestDay && meta.activitiesBackfilled
                    ? isoDay(Date.parse(`${newestDay}T00:00:00Z`) - INTERVALS_OVERLAP_DAYS * DAY_MS)
                    : isoDay(now() - INTERVALS_FIRST_DAYS * DAY_MS);
                const newest = isoDay(now() + DAY_MS);

                // 1. Activities + cycling power curves
                const rawActivities = await session.request(
                    'GET',
                    `${session.athletePath}/activities?oldest=${oldest}&newest=${newest}`,
                );
                let activitiesImported = 0;
                let activitiesIgnored = 0;
                let stubsSkipped = 0;
                /** @type {Map<string, Record<string, any>>} */
                const importedIcuById = new Map();

                for (const raw of Array.isArray(rawActivities) ? rawActivities : []) {
                    if (!raw?.id) continue;
                    if (isIntervalsStub(raw)) {
                        stubsSkipped += 1;
                        continue;
                    }
                    const candidateId = `icu-${raw.id}`;
                    if (ignored.has(candidateId) || (raw.external_id && ignored.has(String(raw.external_id)))) {
                        activitiesIgnored += 1;
                        continue;
                    }

                    let powerCurve = null;
                    const hasPower = Number(raw.icu_weighted_avg_watts) > 0
                        || Number(raw.icu_average_watts) > 0
                        || raw.device_watts === true;
                    const prev = await idb.get('externalRides', candidateId);
                    if (hasPower && String(raw.type ?? '').toLowerCase().includes('ride') && !prev?.best?.[300] && !prev?.hasFit) {
                        powerCurve = await session.request(
                            'GET',
                            `/activity/${encodeURIComponent(String(raw.id))}/power-curve`,
                            undefined,
                            { optional: true },
                        );
                    }

                    const summary = intervalsActivityToSummary(raw, { powerCurve });
                    if (!summary) continue;
                    // figures read from the activity's own file stay; its name may change at intervals.icu
                    const merged = prev?.hasFit ? { ...summary, ...prev, name: summary.name, notes: prev.notes ?? summary.notes ?? null } : {
                        ...summary,
                        best: powerCurve ? summary.best : (prev?.best ?? summary.best),
                        notes: prev?.notes ?? summary.notes ?? null,
                        workoutId: prev?.workoutId ?? summary.workoutId ?? null,
                        fitStatus: prev?.fitStatus ?? null,
                    };
                    await idb.put('externalRides', merged);
                    importedIcuById.set(String(raw.id), merged);
                    if (merged.rpe && !(await idb.get('rideRatings', merged.id))) {
                        await idb.put('rideRatings', { id: merged.id, rpe: merged.rpe, dirty: false });
                    }
                    activitiesImported += 1;
                }

                // 2. Daily wellness (precedence: manual > garmin > intervals)
                const fromWellness = meta.lastWellnessDay
                    ? isoDay(Date.parse(`${meta.lastWellnessDay}T00:00:00Z`) - 3 * DAY_MS)
                    : isoDay(now() - 90 * DAY_MS);
                const toWellness = isoDay(now());
                const rawWellness = await session.request(
                    'GET',
                    `${session.athletePath}/wellness?oldest=${fromWellness}&newest=${toWellness}`,
                    undefined,
                    { optional: true },
                );
                const wellnessRows = intervalsWellnessFrom(rawWellness);
                const savedWellness = await upsertWellnessBatch({
                    rider: riderId,
                    source: 'intervals',
                    days: wellnessRows,
                    idb,
                    now: now(),
                });

                // 3. Two-way workout & plan sync (resolving rideId <-> intervals activity without duplicating rides)
                const allOwn = (await idb.getAll('rideSummaries')) ?? [];
                const allExt = ((await idb.getAll('externalRides')) ?? []).filter((r) => !r?.deleted);
                const canonicalSummaries = await history.summaries();

                const resolveRideId = (/** @type {string} */ rawActId) => {
                    const icuId = rawActId.startsWith('icu-') ? rawActId : `icu-${rawActId}`;
                    const icuSum = importedIcuById.get(rawActId.replace(/^icu-/, ''))
                        ?? allExt.find((r) => r.id === icuId);
                    if (icuSum) {
                        const winner = canonicalSummaries.find((s) => s.id === icuId || s.mergedIds?.includes?.(icuId) || sameRide(s, icuSum));
                        if (winner) return winner.id;
                    }
                    return icuId;
                };

                const resolveIntervalsActivityId = (/** @type {string} */ localRideId) => {
                    if (localRideId.startsWith('icu-')) return localRideId.slice('icu-'.length);
                    const localSum = allOwn.find((s) => s.id === localRideId)
                        ?? allExt.find((s) => s.id === localRideId);
                    if (!localSum) return null;
                    const matchIcu = allExt.find((r) => r.source === 'intervals' && (r.auukiRideId === localRideId || sameRide(localSum, r)));
                    return matchIcu ? matchIcu.id.replace(/^icu-/, '') : null;
                };

                const planResult = await syncIntervalsPlanTwoWay({
                    session,
                    getPlanEntries: async () => (await idb.getAll('plan')) ?? [],
                    savePlanEntry: async (entry) => { await idb.put('plan', entry); },
                    parseWorkout,
                    toZwo,
                    resolveRideId,
                    resolveIntervalsActivityId,
                    now,
                });

                if (!connected()) return { skipped: 'disconnected', status: getStatus().intervals };
                // what came in so far counts, whatever happens to the files
                vault.updateMeta('intervals', { activitiesBackfilled: true });
                if (activitiesImported > 0 || savedWellness.length > 0 || planResult.pulled > 0 || planResult.pushed > 0 || planResult.deleted > 0) {
                    notifyTrainingChanged();
                }

                // 4. The activities' files still missing, also of activities imported earlier
                const { stored: filesStored, problem } = await downloadMissingFits('intervals', (id) => downloadIntervalsFile(session, id), ignored, maxFiles, connected);
                if (!connected()) return { skipped: 'disconnected', status: getStatus().intervals };
                vault.updateMeta('intervals', {
                    lastSyncAt: now(),
                    lastError: problem,
                    rateLimitedUntil: null,
                    rateLimitStrikes: 0,
                    revoked: false,
                    activitiesBackfilled: true,
                    lastWellnessDay: savedWellness.at(-1)?.day ?? meta.lastWellnessDay ?? null,
                    stubsSkipped,
                });
                emitStatus();
                return {
                    activitiesImported,
                    activitiesIgnored,
                    stubsSkipped,
                    wellnessUpdated: savedWellness.length,
                    plan: planResult,
                    filesStored,
                    status: getStatus().intervals,
                };
            } catch (err) {
                return intervalsFailure(err, creds.apiKey, aid, meta);
            }
        });
    }

    /**
     * Runs all connected services respecting startup/background throttling & rate-limit windows.
     * @param {{ manual?: boolean }} [opts]
     */
    async function syncAll({ manual = false } = {}) {
        const out = { garmin: null, intervals: null };
        if (vault.getMeta('garmin')?.hasSecret) {
            out.garmin = await syncGarmin({ manual });
        }
        if (vault.getMeta('intervals')?.hasSecret) {
            out.intervals = await syncIntervals({ manual });
        }
        // one run's new rides, for the sync notification (notify/sources.js)
        const imported = (Number(out.garmin?.activitiesImported) || 0) + (Number(out.intervals?.activitiesImported) || 0);
        if (imported > 0) bus.dispatch('connectors:imported', { count: imported });
        return out;
    }

    /**
     * Initializes platform sealers and background/startup sync triggers.
     */
    async function start() {
        if (!options.sealers?.length) {
            vault.useSealers(await platformSealers(platform));
        }
        emitStatus();
        // activities read from their files with older maths or another FTP: read again, in the background
        recalcFiles().catch(() => {});
        await syncAll({ manual: false }).catch(() => {});
        if (!lifecycleAbort) {
            lifecycleAbort = new AbortController();
            const sig = { signal: lifecycleAbort.signal };
            if (typeof window !== 'undefined' && typeof window.addEventListener === 'function') {
                window.addEventListener('online', () => { syncAll({ manual: false }).catch(() => {}); }, sig);
            }
            if (typeof document !== 'undefined' && typeof document.addEventListener === 'function') {
                document.addEventListener('visibilitychange', () => {
                    if (document.visibilityState === 'visible') {
                        syncAll({ manual: false }).catch(() => {});
                    }
                }, sig);
            }
        }
        if (!backgroundTimer && minSyncIntervalMs > 0 && typeof setInterval === 'function') {
            backgroundTimer = setInterval(() => {
                syncAll({ manual: false }).catch(() => {});
            }, minSyncIntervalMs);
            /** @type {any} */ (backgroundTimer)?.unref?.();
        }
    }

    /** @type {Promise<number> | null} */
    let recalcing = null;
    let recalcAgain = false;
    /**
     * Reads again, from the files here, the activities read with older maths
     * or another FTP than the rider's of their day (after a change to the
     * rider's thresholds: again once a run going on is done). The screens
     * follow every few. Resolves to how many were read again.
     */
    function recalcFiles() {
        if (recalcing) {
            recalcAgain = true;
            return recalcing;
        }
        recalcing = (async () => {
            let n = 0;
            do {
                recalcAgain = false;
                n += await files.recalc({ onBatch: notifyTrainingChanged });
            } while (recalcAgain);
            return n;
        })().finally(() => { recalcing = null; });
        return recalcing;
    }

    function stop() {
        if (backgroundTimer) {
            clearInterval(backgroundTimer);
            backgroundTimer = null;
        }
        if (lifecycleAbort) {
            lifecycleAbort.abort();
            lifecycleAbort = null;
        }
    }

    return Object.freeze({
        vault,
        connect,
        getStatus,
        connectGarmin,
        disconnectGarmin,
        syncGarmin,
        setGarminHistory,
        garminHistory,
        ensureRideFile,
        recalcFiles,
        connectIntervals,
        disconnectIntervals,
        syncIntervals,
        syncAll,
        start,
        stop,
    });
}

const connectors = createConnectorSync();

export {
    DEFAULT_MIN_SYNC_INTERVAL_MS,
    createConnectorSync,
    connectors,
};
