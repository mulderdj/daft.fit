// @ts-check
//
// Garmin Personal API client, response mappers, ZIP/.fit extractor, and
// connection/expiry status calculation. Runs 100% client-side with zero
// account server.
//

import { DURATIONS } from '../training/summary.js';

const GARMIN_BASE_URL = 'https://personal.connectapi.garmin.com';
const TOKEN_PATH = '/personalapitoken-service/personal-api/personal-api-key/token';
const WINDOW_DAYS = 28;
const DAY_MS = 86_400_000;
const EXPIRING_SOON_DAYS = 7;
const RENEW_BEFORE_S = 3600;
const PERSONAL_USE_NOTICE = 'Personal use only: Garmin Personal API keys are issued solely for your own Garmin Connect account and data on your own device.';
const REVOKED_MESSAGE = 'Garmin no longer accepts this Personal API key (expired or revoked). Generate a new key on Garmin Connect Web and reconnect.';

const EOCD = 0x06054b50;
const CENTRAL = 0x02014b50;
const LOCAL = 0x04034b50;
const MAX_FIT_BYTES = 32 * 1024 * 1024;

class GarminConnectorError extends Error {
    /**
     * @param {string} message
     * @param {{ code?: string, status?: number, revoked?: boolean, rateLimited?: boolean, retryAfterMs?: number }} [opts]
     */
    constructor(message, opts = {}) {
        super(message);
        this.name = 'GarminConnectorError';
        this.code = opts.code ?? 'garmin-error';
        this.status = opts.status ?? 0;
        this.revoked = Boolean(opts.revoked);
        this.rateLimited = Boolean(opts.rateLimited);
        this.retryAfterMs = opts.retryAfterMs ?? 0;
    }
}

/** @param {unknown} x */
function num(x) {
    if (typeof x === 'number' && Number.isFinite(x)) return x;
    if (typeof x === 'string' && x.trim() !== '' && Number.isFinite(Number(x))) return Number(x);
    return null;
}

/** @param {...unknown} xs */
function first(...xs) {
    for (const x of xs) {
        const n = num(x);
        if (n !== null) return n;
    }
    return null;
}

/** @param {number} ms */
function isoDay(ms) {
    return new Date(ms).toISOString().slice(0, 10);
}

/** @param {unknown} s */
function dayOf(s) {
    return typeof s === 'string' && /^\d{4}-\d{2}-\d{2}/.test(s) ? s.slice(0, 10) : null;
}

/** @param {unknown} s */
function utcMs(s) {
    if (typeof s !== 'string' || s.length < 10) return null;
    const iso = s.trim().replace(' ', 'T');
    const t = Date.parse(/[zZ]|[+-]\d\d:?\d\d$/.test(iso) ? iso : `${iso}Z`);
    return Number.isFinite(t) ? t : null;
}

/**
 * Decodes JWT `exp` (seconds) in browser & Node without `Buffer`.
 * @param {string} token
 * @returns {number | null}
 */
function parseJwtExp(token) {
    try {
        const part = String(token).split('.')[1];
        if (!part) return null;
        const norm = part.replace(/-/g, '+').replace(/_/g, '/');
        const pad = norm + '='.repeat((4 - (norm.length % 4)) % 4);
        const bin = atob(pad);
        const bytes = new Uint8Array(bin.length);
        for (let i = 0; i < bin.length; i++) bytes[i] = bin.charCodeAt(i);
        const payload = JSON.parse(new TextDecoder().decode(bytes));
        return typeof payload?.exp === 'number' && Number.isFinite(payload.exp) ? payload.exp : null;
    } catch {
        return null;
    }
}

const CYCLING = /(cycling|biking|_ride$|^ride$|virtual_ride|e_bike|bmx|cyclocross)/;

/** @param {unknown} typeKey */
function sportOf(typeKey) {
    const k = String(typeKey ?? '').toLowerCase();
    if (!k) return 'other';
    if (CYCLING.test(k)) return 'cycling';
    if (/running|_run$|^run$/.test(k)) return 'run';
    if (/swimming|swim/.test(k)) return 'swim';
    if (/walking|^walk/.test(k)) return 'walk';
    if (/hiking/.test(k)) return 'hike';
    if (k === 'strength_training') return 'weighttraining';
    return k;
}

/** @type {Array<[RegExp, string]>} */
const SUB_SPORTS = [
    [/virtual_ride|zwift/, 'virtual'],
    [/indoor_cycling|indoor_hand|spin/, 'indoor'],
    [/gravel/, 'gravel'],
    [/mountain|downhill|enduro_mtb|bmx/, 'mtb'],
    [/cyclocross/, 'cx'],
    [/track_cycling/, 'track'],
    [/e_bike/, 'ebike'],
    [/road_biking/, 'road'],
    [/trail_running|ultra_run/, 'trail'],
    [/treadmill|indoor_running/, 'treadmill'],
    [/track_running/, 'track'],
    [/virtual_run/, 'virtual'],
    [/street_running|^running$/, 'road'],
];

/** @param {unknown} typeKey */
function subSportOf(typeKey) {
    const k = String(typeKey ?? '').toLowerCase();
    return SUB_SPORTS.find(([re]) => re.test(k))?.[1] ?? null;
}

/**
 * Maps a Garmin Personal API activity item into a DAFT.fit ride summary.
 * @param {Record<string, any>} a
 */
function garminActivityToSummary(a) {
    if (!a || typeof a !== 'object') return null;
    const rawId = a.activityId ?? a.activityID ?? a.id;
    const day = dayOf(a.startTimeLocal) ?? dayOf(a.startTimeGMT);
    if (rawId == null || !day) return null;

    const typeKey = a.activityType?.typeKey ?? a.activityTypeDTO?.typeKey ?? a.activityType;
    const sport = sportOf(typeKey);
    const subSport = sport === 'cycling' || sport === 'run' ? subSportOf(typeKey) : null;
    const duration = Math.round(first(a.movingDuration, a.duration, a.elapsedDuration) ?? 0);
    const cycling = sport === 'cycling';
    const avgPower = cycling ? first(a.avgPower, a.averagePower) : null;
    const npVal = cycling ? first(a.normPower, a.normalizedPower) : null;
    const hasPower = cycling && ((avgPower ?? 0) > 0 || (npVal ?? 0) > 0);
    const p = (/** @type {number | null} */ x) => (hasPower ? x : null);

    /** @type {Record<number, number | null>} */
    const best = {};
    for (const w of DURATIONS) best[w] = p(first(a[`maxAvgPower_${w}`]));
    const zones = Array.from({ length: 7 }, (_, i) => first(a[`powerTimeInZone_${i + 1}`]));
    const zoneSeconds = hasPower && zones.every((z) => z !== null)
        ? zones.map((z) => Math.round(/** @type {number} */ (z)))
        : Array(7).fill(0);

    const start = utcMs(a.startTimeGMT) ?? utcMs(a.startTimeLocal) ?? Date.parse(`${day}T00:00:00Z`);
    const notes = typeof a.description === 'string' && a.description.trim() ? a.description.trim() : null;

    return {
        version: 1,
        id: `garmin-${rawId}`,
        source: 'garmin',
        telemetryRank: 2,
        sport,
        subSport,
        start,
        day,
        name: typeof a.activityName === 'string' && a.activityName.trim() ? a.activityName.trim() : 'Activity',
        notes,
        workoutId: null,
        duration,
        distance: first(a.distance),
        elevationGain: first(a.elevationGain, a.totalElevationGain),
        tss: p(first(a.trainingStressScore)),
        if: p(first(a.intensityFactor)),
        np: p(npVal),
        avgPower: p(avgPower),
        kj: hasPower && (avgPower ?? 0) > 0 ? Math.round(((avgPower ?? 0) * duration) / 1000) : null,
        zoneSeconds,
        best,
        decoupling: null,
        durability: null,
        avgHr: first(a.averageHR, a.averageHr, a.avgHr),
        maxHr: first(a.maxHR, a.maxHr),
        ftp: first(a.functionalThresholdPower, a.ftp),
        weight: null,
        remote: { source: 'garmin', externalId: String(rawId) },
        auukiRideId: null,
    };
}

/**
 * @param {any} res
 * @param {...string} keys
 * @returns {any[]}
 */
function listOf(res, ...keys) {
    if (Array.isArray(res)) return res;
    if (!res || typeof res !== 'object') return [];
    for (const k of keys) if (Array.isArray(res[k])) return res[k];
    return [];
}

/**
 * Merges Garmin Personal API daily health responses into a `Map<day, metrics>`.
 * @param {{
 *   hrv?: any,
 *   daily?: any,
 *   sleep?: any,
 *   bodyBattery?: any,
 *   stress?: any,
 *   spo2?: any,
 *   weight?: any,
 *   vo2?: any,
 * }} [responses]
 */
function garminWellnessFrom({
    hrv = undefined,
    daily = undefined,
    sleep = undefined,
    bodyBattery = undefined,
    stress = undefined,
    spo2 = undefined,
    weight = undefined,
    vo2 = undefined,
} = {}) {
    /** @type {Map<string, Record<string, any>>} */
    const days = new Map();
    /**
     * @param {string | null} day
     * @param {string} key
     * @param {any} value
     */
    const set = (day, key, value) => {
        if (!day || value === null || value === undefined) return;
        if (!days.has(day)) days.set(day, { day });
        days.get(day)[key] = value;
    };

    for (const h of listOf(hrv, 'hrvSummaries', 'data')) {
        const day = dayOf(h?.calendarDate ?? h?.date);
        set(day, 'hrv', first(h?.lastNightAvg, h?.lastNight, h?.hrv));
        set(day, 'hrvWeekly', first(h?.weeklyAvg));
        if (typeof h?.status === 'string') set(day, 'hrvStatus', h.status);
        const low = first(h?.baseline?.balancedLow);
        const high = first(h?.baseline?.balancedUpper, h?.baseline?.balancedHigh);
        if (low !== null && high !== null) set(day, 'hrvBaseline', { low, high });
    }
    for (const d of listOf(daily, 'data', 'dailySummaries')) {
        const day = dayOf(d?.calendarDate ?? d?.date);
        set(day, 'restingHr', first(d?.restingHeartRate, d?.heartRate?.restingValue, d?.restingHeartRateValue));
        set(day, 'spo2', first(d?.averageSpo2, d?.avgSpo2Value, d?.latestSpo2));
    }
    for (const raw of listOf(sleep, 'dailySleepSummaries', 'data')) {
        const s = raw?.dailySleepDTO ?? raw;
        const day = dayOf(s?.calendarDate ?? s?.date);
        set(day, 'sleepSeconds', first(s?.sleepTimeSeconds, s?.sleepSeconds));
        set(day, 'sleepScore', first(s?.sleepScores?.overall?.value, s?.sleepScore, raw?.sleepScore));
        set(day, 'spo2', first(s?.averageSpO2Value, s?.avgSleepSpo2));
    }
    for (const b of listOf(bodyBattery, 'data', 'bodyBatteryReports')) {
        const day = dayOf(b?.calendarDate ?? b?.date);
        const values = Array.isArray(b?.bodyBatteryValuesArray)
            ? b.bodyBatteryValuesArray.map((/** @type {any} */ v) => num(Array.isArray(v) ? v[1] : null)).filter((/** @type {any} */ v) => v !== null)
            : [];
        set(day, 'bodyBattery', first(b?.bodyBatteryHighestValue, b?.highest, values.length ? Math.max(.../** @type {number[]} */ (values)) : null));
    }
    for (const s of listOf(stress, 'values', 'data')) {
        const day = dayOf(s?.calendarDate ?? s?.date);
        set(day, 'stress', first(s?.values?.overallStressLevel, s?.overallStressLevel, s?.averageStressLevel));
    }
    for (const sp of listOf(spo2, 'data', 'dailySpo2Summaries')) {
        const day = dayOf(sp?.calendarDate ?? sp?.date);
        set(day, 'spo2', first(sp?.averageSpO2, sp?.averageSpo2, sp?.avgValue, sp?.spo2));
    }
    for (const w of listOf(weight, 'dailyWeightSummaries', 'dateWeightList', 'data')) {
        const day = dayOf(w?.summaryDate ?? w?.calendarDate ?? w?.date);
        const rawWeight = first(w?.latestWeight?.weight, w?.weight);
        // Garmin returns grams when > 300, or kg directly if already scaled
        const kg = rawWeight === null ? null : (rawWeight > 300 ? Math.round(rawWeight / 10) / 100 : Math.round(rawWeight * 100) / 100);
        set(day, 'weight', kg);
    }
    for (const v of listOf(vo2, 'data')) {
        const day = dayOf(v?.cycling?.calendarDate ?? v?.generic?.calendarDate ?? v?.calendarDate);
        set(day, 'vo2max', first(
            v?.cycling?.vo2MaxPreciseValue,
            v?.cycling?.vo2MaxValue,
            v?.generic?.vo2MaxPreciseValue,
            v?.generic?.vo2MaxValue,
            v?.vo2MaxValue,
        ));
    }
    return days;
}

/** @param {any} zones */
function garminThresholdsFrom(zones) {
    const list = listOf(zones, 'data');
    const of = (/** @type {string} */ sport) => first(
        list.find((z) => String(z?.sport).toUpperCase() === sport)?.lactateThresholdHeartRateUsed,
    );
    const def = of('DEFAULT');
    return { cycling: of('CYCLING') ?? def, running: of('RUNNING') ?? def };
}

/** @param {Uint8Array} bytes */
function isFitBytes(bytes) {
    if (!(bytes instanceof Uint8Array) || bytes.length < 14) return false;
    if (bytes[8] !== 0x2e || bytes[9] !== 0x46 || bytes[10] !== 0x49 || bytes[11] !== 0x54) return false; // '.FIT'
    // all of it: the header, the data it announces and the checksum
    const dataSize = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength).getUint32(4, true);
    return bytes[0] >= 12 && bytes[0] + dataSize + 2 <= bytes.length;
}

/**
 * Extracts a `.fit` payload from either raw `.fit` bytes or a single-entry Garmin PKZIP archive.
 * @param {Uint8Array} bytes
 * @returns {Promise<Uint8Array | null>}
 */
async function extractFitPayload(bytes) {
    if (!(bytes instanceof Uint8Array) || bytes.length < 14) return null;
    if (isFitBytes(bytes)) return bytes;
    if (bytes.length < 22) return null;
    const view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);
    let end = -1;
    for (let i = bytes.length - 22; i >= Math.max(0, bytes.length - 22 - 65535); i--) {
        if (view.getUint32(i, true) === EOCD && i + 22 + view.getUint16(i + 20, true) === bytes.length) {
            end = i;
            break;
        }
    }
    if (end < 0) return null;
    const count = view.getUint16(end + 10, true);
    let p = view.getUint32(end + 16, true);
    const dec = new TextDecoder();
    for (let i = 0; i < count; i++) {
        if (p + 46 > bytes.length || view.getUint32(p, true) !== CENTRAL) return null;
        const method = view.getUint16(p + 10, true);
        const compSize = view.getUint32(p + 20, true);
        const uncompSize = view.getUint32(p + 24, true);
        const nameLen = view.getUint16(p + 28, true);
        const extraLen = view.getUint16(p + 30, true);
        const commentLen = view.getUint16(p + 32, true);
        const localOffset = view.getUint32(p + 42, true);
        const name = dec.decode(bytes.subarray(p + 46, p + 46 + nameLen));
        p += 46 + nameLen + extraLen + commentLen;
        if (!name.toLowerCase().endsWith('.fit') || compSize > MAX_FIT_BYTES || uncompSize > MAX_FIT_BYTES) continue;
        if (localOffset + 30 > bytes.length || view.getUint32(localOffset, true) !== LOCAL) return null;
        const dataStart = localOffset + 30 + view.getUint16(localOffset + 26, true) + view.getUint16(localOffset + 28, true);
        if (dataStart + compSize > bytes.length) return null;
        const body = bytes.subarray(dataStart, dataStart + compSize);
        if (method === 0) return isFitBytes(body) ? body.slice() : null;
        if (method === 8 && typeof DecompressionStream === 'function') {
            try {
                const stream = new Blob([new Uint8Array(body)]).stream().pipeThrough(new DecompressionStream('deflate-raw'));
                const out = new Uint8Array(await new Response(stream).arrayBuffer());
                if (out.length <= MAX_FIT_BYTES && isFitBytes(out)) return out;
            } catch { /* a damaged archive */ }
        }
        return null;
    }
    return null;
}

/**
 * Computes connection/expiry status for the Garmin Personal API card.
 * @param {Record<string, any> | null | undefined} meta
 * @param {number} [nowMs]
 * @returns {{
 *   state: 'disconnected' | 'active' | 'expiring-soon' | 'revoked' | 'rate-limited',
 *   connected: boolean,
 *   daysRemaining: number | null,
 *   expiresOn: string | null,
 *   rateLimitedUntil: number | null,
 *   lastSyncAt: number | null,
 *   lastError: string | null,
 * }}
 */
function computeGarminStatus(meta, nowMs = Date.now()) {
    const expiresOn = typeof meta?.expiresOn === 'string' && /^\d{4}-\d{2}-\d{2}$/.test(meta.expiresOn)
        ? meta.expiresOn
        : null;
    const rateLimitedUntil = typeof meta?.rateLimitedUntil === 'number' && meta.rateLimitedUntil > nowMs
        ? meta.rateLimitedUntil
        : null;
    const lastSyncAt = typeof meta?.lastSyncAt === 'number' ? meta.lastSyncAt : null;
    const lastError = typeof meta?.lastError === 'string' && meta.lastError ? meta.lastError : null;

    let daysRemaining = null;
    if (expiresOn) {
        const endOfExpiryMs = Date.parse(`${expiresOn}T23:59:59Z`);
        if (Number.isFinite(endOfExpiryMs)) {
            daysRemaining = Math.ceil((endOfExpiryMs - nowMs) / DAY_MS);
        }
    }

    if (meta?.revoked) {
        return {
            state: 'revoked',
            connected: false,
            daysRemaining,
            expiresOn,
            rateLimitedUntil: null,
            lastSyncAt,
            lastError: lastError ?? REVOKED_MESSAGE,
        };
    }

    if (!meta?.hasSecret) {
        return {
            state: 'disconnected',
            connected: false,
            daysRemaining: null,
            expiresOn: null,
            rateLimitedUntil: null,
            lastSyncAt,
            lastError,
        };
    }

    if (rateLimitedUntil !== null) {
        return {
            state: 'rate-limited',
            connected: true,
            daysRemaining,
            expiresOn,
            rateLimitedUntil,
            lastSyncAt,
            lastError,
        };
    }

    if (daysRemaining !== null && daysRemaining <= EXPIRING_SOON_DAYS) {
        return {
            state: 'expiring-soon',
            connected: true,
            daysRemaining,
            expiresOn,
            rateLimitedUntil: null,
            lastSyncAt,
            lastError,
        };
    }

    return {
        state: 'active',
        connected: true,
        daysRemaining,
        expiresOn,
        rateLimitedUntil: null,
        lastSyncAt,
        lastError,
    };
}

/**
 * Splits `[fromDay, toDay]` into 28-day windows for Garmin daily endpoints.
 * @param {string} fromDay
 * @param {string} toDay
 * @returns {Array<[string, string]>}
 */
function buildGarminDateWindows(fromDay, toDay) {
    /** @type {Array<[string, string]>} */
    const out = [];
    const end = Date.parse(`${toDay}T00:00:00Z`);
    for (let cur = Date.parse(`${fromDay}T00:00:00Z`); cur <= end; cur += WINDOW_DAYS * DAY_MS) {
        const stop = Math.min(cur + (WINDOW_DAYS - 1) * DAY_MS, end);
        out.push([isoDay(cur), isoDay(stop)]);
    }
    return out;
}

/**
 * Creates a Garmin Personal API HTTP client with token exchange, 429 exponential
 * backoff, and 401/403 revocation detection.
 * @param {{
 *   fetch?: typeof globalThis.fetch,
 *   baseUrl?: string,
 *   now?: () => number,
 *   sleep?: (ms: number) => Promise<void>,
 *   baseBackoffMs?: number,
 *   maxBackoffMs?: number,
 *   maxRetries?: number,
 *   pauseMs?: number,
 * }} [options]
 */
function createGarminClient(options = {}) {
    const fetchImpl = options.fetch ?? globalThis.fetch;
    const base = (options.baseUrl ?? GARMIN_BASE_URL).replace(/\/+$/, '');
    const now = options.now ?? (() => Date.now());
    const sleep = options.sleep ?? ((ms) => new Promise((r) => { const t = setTimeout(r, ms); /** @type {any} */ (t)?.unref?.(); }));
    const baseBackoffMs = options.baseBackoffMs ?? 1000;
    const maxBackoffMs = options.maxBackoffMs ?? 60_000;
    const maxRetries = options.maxRetries ?? 3;
    const pauseMs = options.pauseMs ?? 0;

    let lastRequestAt = 0;

    async function pace() {
        if (pauseMs <= 0) return;
        const waitMs = lastRequestAt + pauseMs - now();
        if (waitMs > 0) await sleep(waitMs);
        lastRequestAt = now();
    }

    /**
     * @param {Response} res
     * @param {number} attempt
     */
    function computeRetryDelayMs(res, attempt) {
        const header = res.headers?.get?.('retry-after');
        const parsedSec = header != null && header.trim() !== '' ? Number(header) : NaN;
        if (Number.isFinite(parsedSec) && parsedSec > 0) {
            return Math.min(parsedSec * 1000, maxBackoffMs);
        }
        return Math.min(baseBackoffMs * (2 ** Math.max(0, attempt - 1)), maxBackoffMs);
    }

    /**
     * Exchanges a Garmin Personal API key for a short-lived Bearer JWT.
     * @param {string} apiKey
     */
    async function exchangeToken(apiKey) {
        const trimmed = typeof apiKey === 'string' ? apiKey.trim() : '';
        if (!trimmed || trimmed.length < 8) {
            throw new GarminConnectorError('Enter a valid Garmin Personal API key.', { code: 'invalid-key', status: 400 });
        }
        let attempts = 0;
        for (;;) {
            await pace();
            const res = await fetchImpl(`${base}${TOKEN_PATH}`, {
                method: 'POST',
                headers: {
                    Accept: '*/*',
                    Authorization: `ApiKey ${trimmed}`,
                },
            });
            if (res.status === 401 || res.status === 403) {
                throw new GarminConnectorError(REVOKED_MESSAGE, { code: 'revoked', status: res.status, revoked: true });
            }
            if (res.status === 429) {
                attempts += 1;
                const retryAfterMs = computeRetryDelayMs(res, attempts);
                if (attempts >= maxRetries) {
                    throw new GarminConnectorError('Garmin Personal API rate limit reached.', {
                        code: 'rate-limited',
                        status: 429,
                        rateLimited: true,
                        retryAfterMs,
                    });
                }
                await sleep(retryAfterMs);
                continue;
            }
            const text = (await res.text().catch(() => '')).trim();
            if (!res.ok || !text) {
                throw new GarminConnectorError(`Garmin token request failed (${res.status}).`, { status: res.status });
            }
            let token = text;
            if (text.startsWith('{')) {
                try {
                    const obj = JSON.parse(text);
                    token = String(obj.access_token ?? obj.token ?? text).trim();
                } catch { /* raw JWT */ }
            }
            const exp = parseJwtExp(token) ?? (Math.floor(now() / 1000) + 23 * 3600);
            return { token, tokenExp: exp };
        }
    }

    /**
     * Creates a bound session that reuses/renews the 24h Bearer token.
     * @param {{
     *   apiKey: string,
     *   token?: string | null,
     *   tokenExp?: number | null,
     *   onToken?: (next: { token: string, tokenExp: number }) => Promise<void> | void,
     * }} credentials
     */
    function session({ apiKey, token: initialToken = null, tokenExp: initialExp = null, onToken }) {
        let curToken = initialToken;
        let curExp = initialExp;
        let renewedOnce = false;

        async function getBearer(force = false) {
            const nowSec = Math.floor(now() / 1000);
            if (!force && curToken && typeof curExp === 'number' && curExp - nowSec > RENEW_BEFORE_S) {
                return curToken;
            }
            const next = await exchangeToken(apiKey);
            curToken = next.token;
            curExp = next.tokenExp;
            await onToken?.(next);
            return curToken;
        }

        /**
         * @param {string} path
         * @param {{ raw?: boolean, accept?: string, optional?: boolean }} [reqOpts]
         */
        async function get(path, { raw = false, accept = 'application/json', optional = false } = {}) {
            let attempts = 0;
            for (;;) {
                const bearer = await getBearer(false);
                await pace();
                const res = await fetchImpl(`${base}${path}`, {
                    method: 'GET',
                    headers: {
                        Accept: accept,
                        Authorization: `Bearer ${bearer}`,
                    },
                });
                if (res.status === 401 || res.status === 403) {
                    if (!renewedOnce) {
                        renewedOnce = true;
                        await getBearer(true);
                        continue;
                    }
                    if (optional) return null;
                    throw new GarminConnectorError(`Garmin refused request (${res.status}).`, { status: res.status });
                }
                if (res.status === 429) {
                    attempts += 1;
                    const retryAfterMs = computeRetryDelayMs(res, attempts);
                    if (attempts >= maxRetries) {
                        throw new GarminConnectorError('Garmin Personal API rate limit reached.', {
                            code: 'rate-limited',
                            status: 429,
                            rateLimited: true,
                            retryAfterMs,
                        });
                    }
                    await sleep(retryAfterMs);
                    continue;
                }
                if (!res.ok) {
                    if (optional) return null;
                    throw new GarminConnectorError(`Garmin answered ${res.status}.`, { status: res.status });
                }
                if (raw) {
                    return new Uint8Array(await res.arrayBuffer());
                }
                const text = await res.text();
                return text ? JSON.parse(text) : null;
            }
        }

        return { get, getBearer };
    }

    return Object.freeze({
        exchangeToken,
        session,
    });
}

export {
    GARMIN_BASE_URL,
    PERSONAL_USE_NOTICE,
    REVOKED_MESSAGE,
    EXPIRING_SOON_DAYS,
    GarminConnectorError,
    parseJwtExp,
    sportOf as garminSportOf,
    subSportOf as garminSubSportOf,
    garminActivityToSummary,
    garminWellnessFrom,
    garminThresholdsFrom,
    extractFitPayload,
    isFitBytes,
    computeGarminStatus,
    buildGarminDateWindows,
    createGarminClient,
};
