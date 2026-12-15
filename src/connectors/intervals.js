// @ts-check
//
// intervals.icu client, activity & wellness mappers, and deterministic two-way
// workout & plan sync (`https://intervals.icu/api/v1`) with zero server.
//

import { DURATIONS } from '../training/summary.js';
import { askedWaitMs } from './backoff.js';

const INTERVALS_BASE_URL = 'https://intervals.icu';
const SWEET_SPOT_ZONE = 3;
const DAY_MS = 86_400_000;
const PLAN_BACK_DAYS = 14;
const PLAN_AHEAD_DAYS = 90;

const CYCLING_TYPES = new Set([
    'Ride',
    'VirtualRide',
    'GravelRide',
    'MountainBikeRide',
    'EBikeRide',
    'EMountainBikeRide',
    'TrackRide',
]);

/** @type {Record<string, string>} */
const SUB_TYPES = {
    VirtualRide: 'virtual',
    GravelRide: 'gravel',
    MountainBikeRide: 'mtb',
    TrackRide: 'track',
    EBikeRide: 'ebike',
    EMountainBikeRide: 'ebike',
    TrailRun: 'trail',
    VirtualRun: 'virtual',
};

class IntervalsConnectorError extends Error {
    /**
     * @param {string} message
     * @param {{ code?: string, status?: number, revoked?: boolean, rateLimited?: boolean, retryAfterMs?: number }} [opts]
     */
    constructor(message, opts = {}) {
        super(message);
        this.name = 'IntervalsConnectorError';
        this.code = opts.code ?? 'intervals-error';
        this.status = opts.status ?? 0;
        this.revoked = Boolean(opts.revoked);
        this.rateLimited = Boolean(opts.rateLimited);
        this.retryAfterMs = opts.retryAfterMs ?? 0;
    }
}

/** @param {string} text */
function encodeBase64Utf8(text) {
    const bytes = new TextEncoder().encode(text);
    let bin = '';
    for (const b of bytes) bin += String.fromCharCode(b);
    return btoa(bin);
}

/** @param {string} b64 */
function decodeBase64Utf8(b64) {
    try {
        const norm = String(b64).replace(/\s+/g, '').replace(/-/g, '+').replace(/_/g, '/');
        const pad = norm + '='.repeat((4 - (norm.length % 4)) % 4);
        const bin = atob(pad);
        const bytes = new Uint8Array(bin.length);
        for (let i = 0; i < bin.length; i++) bytes[i] = bin.charCodeAt(i);
        return new TextDecoder().decode(bytes);
    } catch {
        return null;
    }
}

/** @param {string} xml */
function decodeXmlEntities(xml) {
    return xml
        .replace(/&quot;/g, '"')
        .replace(/&apos;/g, "'")
        .replace(/&lt;/g, '<')
        .replace(/&gt;/g, '>')
        .replace(/&amp;/g, '&');
}

/** @param {string} s */
function encodeXmlEntities(s) {
    return String(s ?? '')
        .replace(/&/g, '&amp;')
        .replace(/</g, '&lt;')
        .replace(/>/g, '&gt;')
        .replace(/"/g, '&quot;');
}

/**
 * Zero-DOM `.zwo` parser fallback for headless / Node environments without `DOMParser`.
 * @param {string} zwoText
 */
function parseZwoLite(zwoText) {
    if (typeof zwoText !== 'string' || !zwoText.includes('<workout')) return null;
    const tagText = (/** @type {string} */ tag) => {
        const m = new RegExp(`<${tag}[^>]*>([\\s\\S]*?)</${tag}>`, 'i').exec(zwoText);
        return m ? decodeXmlEntities(m[1].trim()) : '';
    };
    const name = tagText('name') || 'Workout';
    const author = tagText('author') || '';
    const description = tagText('description') || '';
    const workoutMatch = /<workout[^>]*>([\s\S]*?)<\/workout>/i.exec(zwoText);
    const body = workoutMatch ? workoutMatch[1] : '';
    /** @type {Array<Record<string, any>>} */
    const intervals = [];
    const stepRe = /<(SteadyState|Warmup|Cooldown|Ramp|IntervalsT|FreeRide)\b([^>]*?)\/?>/gi;
    let match;
    while ((match = stepRe.exec(body)) !== null) {
        const kind = match[1].toLowerCase();
        const attrsRaw = match[2];
        /** @param {string} attr */
        const attrNum = (attr) => {
            const am = new RegExp(`\\b${attr}\\s*=\\s*["']([^"']+)["']`, 'i').exec(attrsRaw);
            const v = am ? Number(am[1]) : NaN;
            return Number.isFinite(v) ? v : null;
        };
        if (kind === 'intervalst') {
            const rep = Math.max(1, Math.round(attrNum('Repeat') ?? 1));
            const onDur = Math.max(1, Math.round(attrNum('OnDuration') ?? 60));
            const offDur = Math.max(1, Math.round(attrNum('OffDuration') ?? 60));
            const onPow = attrNum('OnPower') ?? 1.0;
            const offPow = attrNum('OffPower') ?? 0.5;
            const steps = [];
            for (let i = 0; i < rep; i++) {
                steps.push({ duration: onDur, power: onPow });
                steps.push({ duration: offDur, power: offPow });
            }
            intervals.push({ duration: rep * (onDur + offDur), steps });
        } else if (kind === 'warmup' || kind === 'cooldown' || kind === 'ramp') {
            const dur = Math.max(1, Math.round(attrNum('Duration') ?? 300));
            const low = attrNum('PowerLow') ?? attrNum('Power') ?? 0.5;
            const high = attrNum('PowerHigh') ?? attrNum('Power') ?? low;
            intervals.push({ duration: dur, steps: [{ duration: dur, power: (low + high) / 2, powerStart: low, powerEnd: high, ramp: true }] });
        } else {
            const dur = Math.max(1, Math.round(attrNum('Duration') ?? 300));
            const pow = kind === 'freeride' ? (attrNum('Power') ?? 0.65) : (attrNum('Power') ?? 0.75);
            intervals.push({ duration: dur, steps: [{ duration: dur, power: pow }] });
        }
    }
    if (intervals.length === 0) return null;
    return {
        meta: { name, author, description },
        intervals,
    };
}

/**
 * Zero-DOM `.zwo` writer fallback for headless / Node environments.
 * @param {Record<string, any>} workout
 */
function writeZwoLite(workout) {
    if (!workout || typeof workout !== 'object') return null;
    const intervals = Array.isArray(workout.intervals) ? workout.intervals : [];
    const lines = [];
    for (const iv of intervals) {
        const steps = Array.isArray(iv?.steps) && iv.steps.length > 0 ? iv.steps : [iv];
        for (const st of steps) {
            const dur = Math.round(Number(st?.duration) || 0);
            if (dur <= 0) continue;
            const pow = Number.isFinite(Number(st?.power))
                ? Number(st.power)
                : (Number.isFinite(Number(st?.powerEnd)) ? Number(st.powerEnd) : 0.7);
            if (st?.ramp && Number.isFinite(Number(st?.powerStart)) && Number.isFinite(Number(st?.powerEnd))) {
                lines.push(`    <Ramp Duration="${dur}" PowerLow="${Number(st.powerStart)}" PowerHigh="${Number(st.powerEnd)}"/>`);
            } else {
                lines.push(`    <SteadyState Duration="${dur}" Power="${pow}"/>`);
            }
        }
    }
    if (lines.length === 0) return null;
    const name = encodeXmlEntities(workout.meta?.name || 'Workout');
    const author = workout.meta?.author ? `<author>${encodeXmlEntities(workout.meta.author)}</author>` : '';
    const desc = workout.meta?.description ? `<description>${encodeXmlEntities(workout.meta.description)}</description>` : '';
    return `<workout_file>${author}<name>${name}</name>${desc}<sportType>bike</sportType><workout>\n${lines.join('\n')}\n  </workout></workout_file>`;
}

// An activity's files (intervals.icu API, documented at
// https://intervals.icu/api/v1/docs): GET /activity/{id}/file is the original
// upload (.fit, .tcx or .gpx, possibly gzipped as it was uploaded; not for
// activities from Strava), GET /activity/{id}/fit-file a .fit intervals.icu
// makes of it. The original first, when it is a .fit.
/** @param {string} id */
const intervalsOriginalFilePath = (id) => `/activity/${encodeURIComponent(id)}/file`;
/** @param {string} id */
const intervalsFitFilePath = (id) => `/activity/${encodeURIComponent(id)}/fit-file`;

/**
 * The bytes, inflated when they are gzipped (as intervals.icu keeps an
 * original uploaded as .fit.gz); as they are when they can't be.
 * @param {Uint8Array} bytes
 */
async function gunzipped(bytes) {
    if (!(bytes instanceof Uint8Array) || bytes.length < 18 || bytes[0] !== 0x1f || bytes[1] !== 0x8b) return bytes;
    if (typeof DecompressionStream !== 'function') return bytes;
    try {
        const stream = new Blob([/** @type {any} */ (bytes)]).stream().pipeThrough(new DecompressionStream('gzip'));
        return new Uint8Array(await new Response(stream).arrayBuffer());
    } catch {
        return bytes;
    }
}

/** @param {number} ms */
function isoDay(ms) {
    return new Date(ms).toISOString().slice(0, 10);
}

/** @param {unknown} x */
function num(x) {
    if (typeof x === 'number' && Number.isFinite(x)) return x;
    if (typeof x === 'string' && x.trim() !== '' && Number.isFinite(Number(x))) return Number(x);
    return null;
}

/** @param {string | undefined | null} raw */
function normalizeAthleteId(raw) {
    const clean = typeof raw === 'string' ? raw.trim() : '';
    return clean || '0';
}

/** @param {string | undefined} rawBase */
function normalizeIntervalsApiRoot(rawBase) {
    const clean = (rawBase ?? INTERVALS_BASE_URL).replace(/\/+$/, '');
    return clean.endsWith('/api/v1') ? clean : `${clean}/api/v1`;
}

/** @param {unknown} type */
function intervalsSportOf(type) {
    if (!type) return 'other';
    if (CYCLING_TYPES.has(String(type))) return 'cycling';
    const k = String(type).toLowerCase();
    if (/run$/.test(k)) return 'run';
    if (/swim$/.test(k)) return 'swim';
    return k;
}

/** @param {Record<string, any>} a */
function intervalsSubSportOf(a) {
    const type = String(a?.type ?? '');
    if (SUB_TYPES[type]) return SUB_TYPES[type];
    if (type === 'Ride') return a.trainer === true ? 'indoor' : 'road';
    if (type === 'Run') return a.trainer === true ? 'treadmill' : 'road';
    return null;
}

/** @param {Record<string, any> | null | undefined} a */
function isIntervalsStub(a) {
    if (!a || typeof a.start_date_local !== 'string') return true;
    return !Number.isFinite(Number(a.moving_time)) && !Number.isFinite(Number(a.elapsed_time));
}

/** @param {any} curve */
function curvePoints(curve) {
    if (!curve) return [];
    if (Array.isArray(curve)) return curve;
    if (Array.isArray(curve.list)) return curve.list;
    if (Array.isArray(curve.secs) && Array.isArray(curve.watts ?? curve.values)) {
        const watts = curve.watts ?? curve.values;
        return curve.secs.map((/** @type {number} */ secs, /** @type {number} */ i) => ({ secs, watts: watts[i] }));
    }
    return [];
}

/** @param {any} curve */
function bestFromPowerCurve(curve) {
    const points = curvePoints(curve);
    /** @type {Record<number, number | null>} */
    const best = {};
    for (const w of DURATIONS) {
        const p = points.find((/** @type {any} */ x) => Number(x?.secs) === w);
        const watts = Number(p?.watts ?? p?.value);
        best[w] = Number.isFinite(watts) && watts > 0 ? Math.round(watts) : null;
    }
    return best;
}

/** @param {any} zoneTimes */
function zonesFromZoneTimes(zoneTimes) {
    const zones = Array(7).fill(0);
    if (!Array.isArray(zoneTimes)) return zones;
    zoneTimes.forEach((z, i) => {
        if (typeof z === 'number' && Number.isFinite(z)) {
            if (i < 7) zones[i] += z;
            return;
        }
        const secs = Number(z?.secs);
        if (!Number.isFinite(secs)) return;
        const id = String(z.id ?? '');
        const m = /^Z(\d)$/i.exec(id);
        if (m && Number(m[1]) >= 1 && Number(m[1]) <= 7) zones[Number(m[1]) - 1] += secs;
        else if (id.toUpperCase() === 'SS') zones[SWEET_SPOT_ZONE] += secs;
    });
    return zones;
}

/**
 * Maps an `intervals.icu` activity into a DAFT.fit ride summary.
 * @param {Record<string, any>} a
 * @param {{ powerCurve?: any, auukiRideId?: string | null }} [opts]
 */
function intervalsActivityToSummary(a, { powerCurve = null, auukiRideId = null } = {}) {
    if (!a?.id || isIntervalsStub(a)) return null;
    const sport = intervalsSportOf(a.type);
    const cycling = sport === 'cycling';
    const startUtc = Date.parse(a.start_date);
    const startLocal = Date.parse(a.start_date_local);
    const start = Number.isFinite(startUtc) ? startUtc : startLocal;
    const duration = Math.round(num(a.moving_time) ?? num(a.elapsed_time) ?? 0);
    const np = num(a.icu_weighted_avg_watts);
    const avgPower = num(a.icu_average_watts);
    const avgHr = num(a.average_heartrate);
    const steady = cycling && (np ?? 0) > 0 && (avgPower ?? 0) > 0
        && (np ?? 0) / (avgPower ?? 1) <= 1.10 && duration >= 45 * 60 && (avgHr ?? 0) > 0;
    const notes = typeof a.description === 'string' && a.description.trim() ? a.description.trim() : null;
    const feelRpe = num(a.icu_rpe ?? a.rpe);
    const rpe = feelRpe !== null && feelRpe >= 1 && feelRpe <= 10 ? Math.round(feelRpe) : null;

    return {
        version: 1,
        id: `icu-${a.id}`,
        source: 'intervals',
        telemetryRank: 1,
        sport,
        subSport: intervalsSubSportOf(a),
        start,
        day: a.start_date_local.slice(0, 10),
        name: a.name || a.type || 'Activity',
        notes,
        rpe,
        workoutId: null,
        duration,
        distance: num(a.distance),
        elevationGain: num(a.total_elevation_gain),
        tss: num(a.icu_training_load),
        if: num(a.icu_intensity) !== null ? /** @type {number} */ (num(a.icu_intensity)) / 100 : null,
        np,
        avgPower,
        kj: num(a.icu_joules) !== null ? Math.round(/** @type {number} */ (num(a.icu_joules)) / 1000) : null,
        zoneSeconds: cycling ? zonesFromZoneTimes(a.icu_zone_times) : Array(7).fill(0),
        best: cycling ? bestFromPowerCurve(powerCurve) : bestFromPowerCurve(null),
        decoupling: steady && num(a.decoupling) !== null ? Math.round(/** @type {number} */ (num(a.decoupling)) * 10) / 10 : null,
        durability: null,
        avgHr,
        maxHr: num(a.max_heartrate),
        ftp: num(a.icu_ftp),
        weight: num(a.icu_weight),
        remote: {
            source: a.source ?? 'intervals',
            externalId: a.external_id != null ? String(a.external_id) : String(a.id),
        },
        pairedEventId: a.paired_event_id != null ? String(a.paired_event_id) : null,
        auukiRideId: auukiRideId ?? null,
    };
}

/**
 * Maps `intervals.icu` `/wellness` records into `{ day, ...metrics }` entries.
 * @param {any} payload
 */
function intervalsWellnessFrom(payload) {
    const items = Array.isArray(payload) ? payload : (Array.isArray(payload?.data) ? payload.data : []);
    /** @type {Array<{ day: string, [k: string]: any }>} */
    const out = [];
    for (const w of items) {
        const day = typeof w?.id === 'string' && /^\d{4}-\d{2}-\d{2}/.test(w.id)
            ? w.id.slice(0, 10)
            : (typeof w?.date === 'string' && /^\d{4}-\d{2}-\d{2}/.test(w.date) ? w.date.slice(0, 10) : null);
        if (!day) continue;
        /** @type {{ day: string, [k: string]: any }} */
        const row = { day };
        const hrv = num(w.hrv ?? w.rmssd ?? w.hrvRMSSD);
        if (hrv !== null && hrv > 0) row.hrv = hrv;
        const restingHr = num(w.restingHR ?? w.restingHr);
        if (restingHr !== null && restingHr > 0) row.restingHr = restingHr;
        const sleepSecs = num(w.sleepSecs ?? w.sleepSeconds);
        if (sleepSecs !== null && sleepSecs > 0) row.sleepSeconds = sleepSecs;
        const sleepScore = num(w.sleepScore ?? w.sleepQuality);
        if (sleepScore !== null && sleepScore > 0) row.sleepScore = sleepScore;
        const bodyBattery = num(w.bodyBattery ?? w.readiness);
        if (bodyBattery !== null && bodyBattery > 0) row.bodyBattery = bodyBattery;
        const stress = num(w.stress);
        if (stress !== null && stress >= 0) row.stress = stress;
        const spo2 = num(w.spO2 ?? w.spo2);
        if (spo2 !== null && spo2 > 0) row.spo2 = spo2;
        const weight = num(w.weight);
        if (weight !== null && weight > 0) row.weight = weight;
        const vo2max = num(w.vo2max ?? w.vo2Max);
        if (vo2max !== null && vo2max > 0) row.vo2max = vo2max;
        out.push(row);
    }
    return out;
}

/**
 * Deterministic `external_id` & `uid` helpers for two-way plan sync.
 * @param {string} entryId
 */
function localPlanExternalId(entryId) {
    return `daftfit:${entryId}`;
}

/** @param {string} entryId */
function localPlanUid(entryId) {
    return `daftfit-${entryId}`;
}

/**
 * Extracts local plan entry ID if a remote event carries our deterministic `external_id` or `uid`.
 * @param {Record<string, any>} ev
 * @returns {string | null}
 */
function extractLocalEntryIdFromEvent(ev) {
    for (const candidate of [ev?.external_id, ev?.uid]) {
        if (typeof candidate !== 'string') continue;
        if (candidate.startsWith('daftfit:')) return candidate.slice('daftfit:'.length);
        if (candidate.startsWith('daftfit-')) return candidate.slice('daftfit-'.length);
        if (candidate.startsWith('auuki-')) return candidate.slice('auuki-'.length);
    }
    return null;
}

/**
 * Builds the `intervals.icu` event request body for a DAFT.fit plan entry.
 * @param {Record<string, any>} entry
 * @param {{ pairedActivityId?: string | null }} [opts]
 */
function buildIntervalsEventBody(entry, { pairedActivityId = null } = {}) {
    const name = entry.workout?.meta?.name || entry.name || 'Workout';
    const safeFile = String(name).replace(/[^A-Za-z0-9 _-]/g, '').trim().slice(0, 60) || 'workout';
    const sport = String(entry.workout?.sport ?? entry.sport ?? 'cycling').toLowerCase();
    const type = /run/.test(sport) ? 'Run' : 'Ride';
    /** @type {Record<string, any>} */
    const body = {
        uid: localPlanUid(entry.id),
        external_id: entry.externalId && String(entry.externalId).startsWith('daftfit:')
            ? entry.externalId
            : localPlanExternalId(entry.id),
        category: 'WORKOUT',
        type,
        name,
        start_date_local: `${entry.day}T00:00:00`,
        filename: `${safeFile}.zwo`,
    };
    if (entry.zwo) body.file_contents = entry.zwo;
    if (entry.workout?.meta?.description) body.description = entry.workout.meta.description;
    if (pairedActivityId) body.paired_activity_id = pairedActivityId;
    return body;
}

/**
 * Converts an `intervals.icu` planned workout event into a local `plan` store record.
 * @param {Record<string, any>} ev
 * @param {{
 *   existing?: Record<string, any> | null,
 *   parseWorkout?: ((zwo: string) => any) | null,
 *   resolveRideId?: ((icuActivityId: string) => string | null) | null,
 *   now?: number,
 * }} [opts]
 */
function planEntryFromIntervalsEvent(ev, { existing = null, parseWorkout = null, resolveRideId = null, now = Date.now() } = {}) {
    const evId = String(ev.id);
    const zwoText = typeof ev.workout_file_base64 === 'string' && ev.workout_file_base64
        ? decodeBase64Utf8(ev.workout_file_base64)
        : (typeof ev.file_contents === 'string' && ev.file_contents ? ev.file_contents : (existing?.zwo ?? null));
    const name = ev.name || existing?.workout?.meta?.name || existing?.name || 'Workout';
    let workout = existing?.workout ?? { id: `icu-ev-${evId}`, meta: { name }, intervals: [] };
    if (zwoText && typeof parseWorkout === 'function') {
        try {
            const parsed = parseWorkout(zwoText);
            if (parsed && Array.isArray(parsed.intervals) && parsed.intervals.length > 0) {
                workout = {
                    ...parsed,
                    id: existing?.workout?.id ?? `icu-ev-${evId}`,
                    meta: { ...(parsed.meta ?? {}), name },
                };
            }
        } catch {
            workout = { ...(existing?.workout ?? { id: `icu-ev-${evId}`, intervals: [] }), meta: { name } };
        }
    } else {
        workout = { ...workout, meta: { ...(workout.meta ?? {}), name } };
    }

    let rideId = existing?.rideId ?? null;
    if (ev.paired_activity_id != null) {
        const pairedRaw = String(ev.paired_activity_id);
        rideId = resolveRideId?.(pairedRaw) ?? `icu-${pairedRaw}`;
    }

    const remoteMs = typeof ev.updated === 'string' && Number.isFinite(Date.parse(ev.updated))
        ? Date.parse(ev.updated)
        : now;
    const syncedAt = Math.max(now, remoteMs);

    return {
        ...(existing ? { ...existing } : {}),
        id: existing?.id ?? `icu-ev-${evId}`,
        day: String(ev.start_date_local).slice(0, 10),
        name,
        workout,
        zwo: zwoText,
        origin: existing?.origin ?? 'intervals',
        externalId: ev.external_id ?? existing?.externalId ?? `intervals:${evId}`,
        intervalsEventId: evId,
        intervalsUpdated: ev.updated ?? null,
        intervalsSyncedAt: syncedAt,
        rideId,
        deleted: false,
        dirty: false,
        updatedAt: syncedAt,
    };
}

/**
 * Computes connection status for the `intervals.icu` card.
 * @param {Record<string, any> | null | undefined} meta
 * @param {number} [nowMs]
 * @returns {{
 *   state: 'disconnected' | 'active' | 'revoked' | 'rate-limited',
 *   connected: boolean,
 *   athleteId: string,
 *   rateLimitedUntil: number | null,
 *   lastSyncAt: number | null,
 *   lastError: string | null,
 * }}
 */
function computeIntervalsStatus(meta, nowMs = Date.now()) {
    const rateLimitedUntil = typeof meta?.rateLimitedUntil === 'number' && meta.rateLimitedUntil > nowMs
        ? meta.rateLimitedUntil
        : null;
    const athleteId = normalizeAthleteId(meta?.athleteId);
    const lastSyncAt = typeof meta?.lastSyncAt === 'number' ? meta.lastSyncAt : null;
    const lastError = typeof meta?.lastError === 'string' && meta.lastError ? meta.lastError : null;

    if (meta?.revoked) {
        return {
            state: 'revoked',
            connected: false,
            athleteId,
            rateLimitedUntil: null,
            lastSyncAt,
            lastError: lastError ?? 'intervals.icu rejected the API key. Enter a valid key and reconnect.',
        };
    }
    if (!meta?.hasSecret) {
        return {
            state: 'disconnected',
            connected: false,
            athleteId,
            rateLimitedUntil: null,
            lastSyncAt,
            lastError,
        };
    }
    if (rateLimitedUntil !== null) {
        return {
            state: 'rate-limited',
            connected: true,
            athleteId,
            rateLimitedUntil,
            lastSyncAt,
            lastError,
        };
    }
    return {
        state: 'active',
        connected: true,
        athleteId,
        rateLimitedUntil: null,
        lastSyncAt,
        lastError,
    };
}

/**
 * Creates an `intervals.icu` HTTP client with Basic auth, pacing, 429 exponential
 * backoff, and 401/403 revocation errors.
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
function createIntervalsClient(options = {}) {
    const fetchImpl = options.fetch ?? globalThis.fetch;
    const apiRoot = normalizeIntervalsApiRoot(options.baseUrl);
    const now = options.now ?? (() => Date.now());
    const sleep = options.sleep ?? ((ms) => new Promise((r) => { const t = setTimeout(r, ms); /** @type {any} */ (t)?.unref?.(); }));
    const baseBackoffMs = options.baseBackoffMs ?? 1000;
    const maxBackoffMs = options.maxBackoffMs ?? 60_000;
    const maxRetries = options.maxRetries ?? 3;
    const pauseMs = options.pauseMs ?? 0;

    let lastRequestAt = 0;

    async function pace() {
        if (pauseMs <= 0) return;
        const gap = lastRequestAt + pauseMs - now();
        if (gap > 0) await sleep(gap);
        lastRequestAt = now();
    }

    /**
     * @param {Response} res
     * @param {number} attempt
     */
    function computeRetryDelayMs(res, attempt) {
        return askedWaitMs(res, now()) || Math.min(baseBackoffMs * (2 ** Math.max(0, attempt - 1)), maxBackoffMs);
    }

    /**
     * @param {{ apiKey: string, athleteId?: string }} creds
     */
    function session({ apiKey, athleteId = '0' }) {
        const cleanKey = typeof apiKey === 'string' ? apiKey.trim() : '';
        if (!cleanKey) {
            throw new IntervalsConnectorError('Enter a valid intervals.icu API key.', { code: 'invalid-key', status: 400 });
        }
        const aid = encodeURIComponent(normalizeAthleteId(athleteId));
        const auth = `Basic ${encodeBase64Utf8(`API_KEY:${cleanKey}`)}`;

        /**
         * @param {'GET' | 'POST' | 'PUT' | 'DELETE'} method
         * @param {string} path relative to `/api/v1` (e.g. `/athlete/${aid}/events`)
         * @param {any} [body]
         * @param {{ raw?: boolean, optional?: boolean, missingOk?: boolean }} [reqOpts] optional: any
         *   refusal of this one thing is null; missingOk: only 'not there' (403, 404, 410, 422) is
         */
        async function request(method, path, body = undefined, { raw = false, optional = false, missingOk = false } = {}) {
            let attempts = 0;
            const rel = path.startsWith('/api/v1/')
                ? path.slice('/api/v1'.length)
                : (path.startsWith('/') ? path : `/${path}`);
            for (;;) {
                await pace();
                const res = await fetchImpl(`${apiRoot}${rel}`, {
                    method,
                    headers: {
                        Authorization: auth,
                        Accept: raw ? 'application/octet-stream' : 'application/json',
                        ...(body !== undefined ? { 'Content-Type': 'application/json' } : {}),
                    },
                    body: body !== undefined ? JSON.stringify(body) : undefined,
                });
                // one thing this key may not read says nothing about the key
                if (res.status === 403 && optional) return null;
                if (missingOk && [403, 404, 410, 422].includes(res.status)) return null;
                if (res.status === 401 || res.status === 403) {
                    throw new IntervalsConnectorError('intervals.icu rejected the API key. Check your key and Athlete ID.', {
                        code: 'revoked',
                        status: res.status,
                        revoked: true,
                    });
                }
                if (res.status === 429) {
                    attempts += 1;
                    const retryAfterMs = computeRetryDelayMs(res, attempts);
                    if (attempts >= maxRetries || retryAfterMs > maxBackoffMs) {
                        throw new IntervalsConnectorError('intervals.icu rate limit reached.', {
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
                    throw new IntervalsConnectorError(`intervals.icu answered ${res.status}.`, { status: res.status });
                }
                if (raw) return new Uint8Array(await res.arrayBuffer());
                if (res.status === 204) return null;
                const text = await res.text();
                return text ? JSON.parse(text) : null;
            }
        }

        return { request, athletePath: `/athlete/${aid}`, athleteId: normalizeAthleteId(athleteId) };
    }

    return Object.freeze({ session });
}

/**
 * Executes deterministic two-way workout & plan sync with `intervals.icu`.
 * @param {{
 *   session: ReturnType<ReturnType<typeof createIntervalsClient>['session']>,
 *   getPlanEntries: () => Promise<Array<Record<string, any>>>,
 *   savePlanEntry: (entry: Record<string, any>) => Promise<void>,
 *   parseWorkout?: ((zwo: string) => any) | null,
 *   toZwo?: ((workout: any) => string | null) | null,
 *   resolveRideId?: ((icuActivityId: string) => string | null) | null,
 *   resolveIntervalsActivityId?: ((localRideId: string) => string | null) | null,
 *   now?: () => number,
 * }} opts
 */
async function syncIntervalsPlanTwoWay({
    session,
    getPlanEntries,
    savePlanEntry,
    parseWorkout = null,
    toZwo = null,
    resolveRideId = null,
    resolveIntervalsActivityId = null,
    now = () => Date.now(),
}) {
    const t0 = now();
    const fromDay = isoDay(t0 - PLAN_BACK_DAYS * DAY_MS);
    const toDay = isoDay(t0 + PLAN_AHEAD_DAYS * DAY_MS);
    const inWindow = (/** @type {unknown} */ d) => typeof d === 'string' && d >= fromDay && d <= toDay;

    const remoteEventsRaw = await session.request(
        'GET',
        `${session.athletePath}/events?oldest=${fromDay}&newest=${toDay}&category=WORKOUT&ext=zwo`,
    );
    const remoteEvents = Array.isArray(remoteEventsRaw) ? remoteEventsRaw : [];

    const localRows = (await getPlanEntries()) ?? [];
    /** @type {Map<string, any>} */
    const byId = new Map(localRows.map((r) => [String(r.id), { ...r }]));
    /** @type {Map<string, any>} */
    const byEventId = new Map();
    /** @type {Map<string, any>} */
    const byExternalId = new Map();

    for (const r of byId.values()) {
        if (r.intervalsEventId != null) byEventId.set(String(r.intervalsEventId), r);
        if (typeof r.externalId === 'string' && r.externalId) byExternalId.set(r.externalId, r);
    }

    const seenRemoteIds = new Set();
    let pulled = 0;
    let pushed = 0;
    let deleted = 0;
    let skipped = 0;

    /** @param {Record<string, any>} entry */
    const ensureZwo = (entry) => {
        if (entry.zwo) return entry.zwo;
        if (entry.workout && typeof toZwo === 'function') {
            try { return toZwo(entry.workout) || null; } catch { return null; }
        }
        return null;
    };

    for (const ev of remoteEvents) {
        if (ev?.id == null || typeof ev.start_date_local !== 'string') continue;
        const evId = String(ev.id);
        seenRemoteIds.add(evId);

        let local = byEventId.get(evId) ?? null;
        if (!local && typeof ev.external_id === 'string') {
            local = byExternalId.get(ev.external_id) ?? null;
        }
        if (!local) {
            const matchedLocalId = extractLocalEntryIdFromEvent(ev);
            if (matchedLocalId && byId.has(matchedLocalId)) {
                local = byId.get(matchedLocalId) ?? null;
            }
        }
        if (!local && byId.has(`icu-ev-${evId}`)) {
            local = byId.get(`icu-ev-${evId}`) ?? null;
        }

        if (!local) {
            const created = planEntryFromIntervalsEvent(ev, { parseWorkout, resolveRideId, now: now() });
            await savePlanEntry(created);
            byId.set(created.id, created);
            byEventId.set(evId, created);
            pulled += 1;
            continue;
        }

        // Link previously unlinked local entry that matched via deterministic external_id / uid
        if (local.intervalsEventId == null && !local.deleted) {
            const syncedAt = now();
            const linked = {
                ...local,
                externalId: local.externalId ?? localPlanExternalId(local.id),
                intervalsEventId: evId,
                intervalsUpdated: ev.updated ?? null,
                intervalsSyncedAt: syncedAt,
                rideId: local.rideId ?? (ev.paired_activity_id != null
                    ? (resolveRideId?.(String(ev.paired_activity_id)) ?? `icu-${ev.paired_activity_id}`)
                    : null),
                dirty: false,
            };
            await savePlanEntry(linked);
            byId.set(linked.id, linked);
            byEventId.set(evId, linked);
            continue;
        }

        const remoteUpdatedMs = typeof ev.updated === 'string' && Number.isFinite(Date.parse(ev.updated))
            ? Date.parse(ev.updated)
            : 0;
        const remoteChanged = (ev.updated ?? null) !== (local.intervalsUpdated ?? null)
            || (ev.paired_activity_id != null && !local.rideId);
        const localChanged = (local.updatedAt ?? 0) > (local.intervalsSyncedAt ?? 0) || local.dirty === true;
        const remoteNewer = remoteUpdatedMs > (local.updatedAt ?? 0);

        if (local.deleted) {
            if (remoteChanged && remoteNewer) {
                const revived = planEntryFromIntervalsEvent(ev, {
                    existing: local,
                    parseWorkout,
                    resolveRideId,
                    now: now(),
                });
                await savePlanEntry(revived);
                byId.set(revived.id, revived);
                pulled += 1;
            } else {
                await session.request('DELETE', `${session.athletePath}/events/${encodeURIComponent(evId)}`);
                const cleaned = {
                    ...local,
                    intervalsEventId: null,
                    intervalsSyncedAt: now(),
                    dirty: false,
                };
                await savePlanEntry(cleaned);
                byId.set(cleaned.id, cleaned);
                deleted += 1;
            }
            continue;
        }

        if (remoteChanged && (!localChanged || remoteNewer)) {
            const updatedLocal = planEntryFromIntervalsEvent(ev, {
                existing: local,
                parseWorkout,
                resolveRideId,
                now: now(),
            });
            await savePlanEntry(updatedLocal);
            byId.set(updatedLocal.id, updatedLocal);
            pulled += 1;
        } else if (localChanged) {
            const zwoText = ensureZwo(local);
            if (!zwoText) {
                skipped += 1;
                continue;
            }
            const nextLocal = { ...local, zwo: zwoText };
            const pairedActId = nextLocal.rideId ? (resolveIntervalsActivityId?.(nextLocal.rideId) ?? null) : null;
            const out = await session.request(
                'PUT',
                `${session.athletePath}/events/${encodeURIComponent(evId)}`,
                buildIntervalsEventBody(nextLocal, { pairedActivityId: pairedActId }),
            );
            const syncedAt = now();
            const saved = {
                ...nextLocal,
                externalId: out?.external_id ?? nextLocal.externalId ?? localPlanExternalId(nextLocal.id),
                intervalsEventId: String(out?.id ?? evId),
                intervalsUpdated: out?.updated ?? nextLocal.intervalsUpdated ?? null,
                intervalsSyncedAt: syncedAt,
                dirty: false,
                updatedAt: syncedAt,
            };
            await savePlanEntry(saved);
            byId.set(saved.id, saved);
            pushed += 1;
        }
    }

    // Handle local entries not returned in the remote window
    for (const local of byId.values()) {
        if (local.kind === 'event' || local.event) continue; // Season goal events stay local
        if (local.intervalsEventId != null) {
            const evId = String(local.intervalsEventId);
            if (seenRemoteIds.has(evId) || !inWindow(local.day)) continue;
            // Deleted on intervals.icu
            if (!local.deleted) {
                const tombstoned = {
                    ...local,
                    deleted: true,
                    intervalsEventId: null,
                    intervalsSyncedAt: now(),
                    dirty: false,
                    updatedAt: now(),
                };
                await savePlanEntry(tombstoned);
                deleted += 1;
            }
            continue;
        }

        if (local.deleted || local.origin === 'intervals' || !inWindow(local.day)) continue;
        const zwoText = ensureZwo(local);
        if (!zwoText) {
            skipped += 1;
            continue;
        }
        const entryWithZwo = {
            ...local,
            zwo: zwoText,
            externalId: local.externalId ?? localPlanExternalId(local.id),
        };
        const pairedActId = entryWithZwo.rideId ? (resolveIntervalsActivityId?.(entryWithZwo.rideId) ?? null) : null;
        const out = await session.request(
            'POST',
            `${session.athletePath}/events?upsertOnUid=true`,
            buildIntervalsEventBody(entryWithZwo, { pairedActivityId: pairedActId }),
        );
        if (out?.id == null) {
            throw new IntervalsConnectorError('intervals.icu did not return an event ID for the created workout.');
        }
        const syncedAt = now();
        const saved = {
            ...entryWithZwo,
            origin: entryWithZwo.origin ?? 'daftfit',
            externalId: out.external_id ?? entryWithZwo.externalId,
            intervalsEventId: String(out.id),
            intervalsUpdated: out.updated ?? null,
            intervalsSyncedAt: syncedAt,
            dirty: false,
            updatedAt: syncedAt,
        };
        await savePlanEntry(saved);
        pushed += 1;
    }

    return { pulled, pushed, deleted, skipped };
}

export {
    INTERVALS_BASE_URL,
    PLAN_BACK_DAYS,
    PLAN_AHEAD_DAYS,
    IntervalsConnectorError,
    encodeBase64Utf8,
    decodeBase64Utf8,
    parseZwoLite,
    writeZwoLite,
    normalizeAthleteId,
    intervalsSportOf,
    intervalsSubSportOf,
    isIntervalsStub,
    bestFromPowerCurve,
    zonesFromZoneTimes,
    intervalsActivityToSummary,
    intervalsWellnessFrom,
    localPlanExternalId,
    localPlanUid,
    extractLocalEntryIdFromEvent,
    buildIntervalsEventBody,
    planEntryFromIntervalsEvent,
    computeIntervalsStatus,
    createIntervalsClient,
    syncIntervalsPlanTwoWay,
    intervalsOriginalFilePath,
    intervalsFitFilePath,
    gunzipped,
};
