'use strict';

//
// intervals.icu sync, per account with intervals.icu connected:
//   activities → external_rides (ride summaries for the Training page)
//   planned workouts ↔ the plan table (both ways; added in plan sync below)
//
// Runs on a timer (start()), on request, and never twice at once for the
// same account. Requests are paced and wait on rate limits; a revoked API
// key removes the connection, the way uploads do.
//

const { isStub, toSummary, sportOf } = require('./intervals.js');
const { sealJson, openJson } = require('./secrets.js');

const DAY_MS = 86400000;
const FIRST_DAYS = 730;
const OVERLAP_DAYS = 7;
const MAX_RATE_LIMITS = 3;
const PLAN_BACK_DAYS = 14;
const PLAN_AHEAD_DAYS = 90;

class SyncError extends Error {
    constructor(message, {revoked = false} = {}) {
        super(message);
        this.revoked = revoked;
    }
}

function isoDay(ms) {
    return new Date(ms).toISOString().slice(0, 10);
}

function createIntervalsSync({db, options = {}}) {
    const fetchImpl = options.fetch ?? globalThis.fetch;
    const base = (options.base ?? 'https://intervals.icu').replace(/\/+$/, '');
    const pauseMs = options.pauseMs ?? 200;
    const maxWaitMs = options.maxWaitMs ?? 5 * 60 * 1000;
    const syncEveryMs = options.syncEveryMs ?? 15 * 60 * 1000;
    const enrichDays = options.enrichDays ?? 90;
    const enrichMax = options.enrichMax ?? 20;
    const now = options.now ?? (() => Date.now());
    const readOnly = options.readOnly === true; // pull only: never write to intervals.icu
    let rideFiles = null;
    function setRideFiles(rf) { rideFiles = rf; }

    db.exec(`
        CREATE TABLE IF NOT EXISTS external_rides (
            user_id    TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
            id         TEXT NOT NULL,
            summary    TEXT NOT NULL,
            day        TEXT NOT NULL,
            fingerprint TEXT,
            updated_at INTEGER NOT NULL,
            PRIMARY KEY (user_id, id)
        );
        CREATE TABLE IF NOT EXISTS intervals_skipped (
            user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
            id      TEXT NOT NULL,
            source  TEXT NOT NULL,
            PRIMARY KEY (user_id, id)
        );
        CREATE TABLE IF NOT EXISTS intervals_sync (
            user_id       TEXT PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE,
            last_run      INTEGER,
            last_error    TEXT,
            plan_skipped  INTEGER NOT NULL DEFAULT 0,
            backfill_done INTEGER NOT NULL DEFAULT 0
        );
    `);
    try { db.exec('ALTER TABLE intervals_sync ADD COLUMN backfill_done INTEGER NOT NULL DEFAULT 0'); } catch(e) {}
    // a ride from outside (intervals.icu, Garmin, an imported .fit) the rider
    // deleted: remembered, so no sync brings it back and other devices drop it
    db.exec(`
        CREATE TABLE IF NOT EXISTS deleted_rides (
            user_id    TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
            id         TEXT NOT NULL,
            deleted_at INTEGER NOT NULL,
            PRIMARY KEY (user_id, id)
        );
        CREATE INDEX IF NOT EXISTS idx_deleted_rides ON deleted_rides(user_id, deleted_at);
        CREATE TRIGGER IF NOT EXISTS external_rides_not_deleted BEFORE INSERT ON external_rides
        WHEN EXISTS (SELECT 1 FROM deleted_rides WHERE user_id = NEW.user_id AND id = NEW.id)
        BEGIN SELECT RAISE(IGNORE); END;
    `);

    const q = {
        key:        db.prepare("SELECT data FROM connections WHERE user_id = ? AND service = 'intervals'"),
        connected:  db.prepare("SELECT user_id FROM connections WHERE service = 'intervals'"),
        revoke:     db.prepare("DELETE FROM connections WHERE user_id = ? AND service = 'intervals'"),
        upload:     db.prepare("SELECT activity_id FROM uploads WHERE user_id = ? AND service = 'intervals' AND remote_id = ?"),
        ride:       db.prepare('SELECT summary, fingerprint FROM external_rides WHERE user_id = ? AND id = ?'),
        newestDay:  db.prepare("SELECT MAX(day) AS day FROM external_rides WHERE user_id = ? AND id LIKE 'icu-%'"),
        upsertRide: db.prepare(`INSERT INTO external_rides (user_id, id, summary, day, fingerprint, updated_at) VALUES (?, ?, ?, ?, ?, ?)
                                ON CONFLICT (user_id, id) DO UPDATE SET summary = excluded.summary, day = excluded.day,
                                fingerprint = excluded.fingerprint, updated_at = excluded.updated_at`),
        rides:      db.prepare('SELECT summary FROM external_rides WHERE user_id = ? AND updated_at >= ? ORDER BY updated_at'),
        deletedSince: db.prepare('SELECT id FROM deleted_rides WHERE user_id = ? AND deleted_at >= ?'),
        deleteRide: db.prepare('DELETE FROM external_rides WHERE user_id = ? AND id = ?'),
        unhide:     db.prepare('DELETE FROM hidden_rides WHERE user_id = ? AND ride_id = ?'),
        tombstone:  db.prepare(`INSERT INTO deleted_rides (user_id, id, deleted_at) VALUES (?, ?, ?)
                                ON CONFLICT (user_id, id) DO UPDATE SET deleted_at = excluded.deleted_at`),
        undelete:   db.prepare('DELETE FROM deleted_rides WHERE user_id = ? AND id = ?'),
        countRides: db.prepare("SELECT COUNT(*) AS n FROM external_rides WHERE user_id = ? AND id LIKE 'icu-%'"),
        staleDay:   db.prepare(`SELECT MIN(day) AS day FROM external_rides WHERE user_id = ? AND id LIKE 'icu-%'
                                AND (fingerprint IS NULL OR fingerprint NOT LIKE ?)`),
        unlisted:   db.prepare(`UPDATE external_rides SET fingerprint = ? WHERE user_id = ? AND id LIKE 'icu-%' AND day >= ?
                                AND (fingerprint IS NULL OR fingerprint NOT LIKE ?)`),
        skip:       db.prepare('INSERT OR IGNORE INTO intervals_skipped (user_id, id, source) VALUES (?, ?, ?)'),
        skipped:    db.prepare('SELECT source, COUNT(*) AS n FROM intervals_skipped WHERE user_id = ? GROUP BY source'),
        status:     db.prepare('SELECT * FROM intervals_sync WHERE user_id = ?'),
        setStatus:  db.prepare(`INSERT INTO intervals_sync (user_id, last_run, last_error, plan_skipped, backfill_done) VALUES (?, ?, ?, ?, ?)
                                ON CONFLICT (user_id) DO UPDATE SET last_run = excluded.last_run, last_error = excluded.last_error,
                                plan_skipped = excluded.plan_skipped, backfill_done = MAX(backfill_done, excluded.backfill_done)`),
        markBackfill: db.prepare(`INSERT INTO intervals_sync (user_id, backfill_done) VALUES (?, 1)
                                  ON CONFLICT (user_id) DO UPDATE SET backfill_done = 1`),
        planRows:   db.prepare('SELECT id, data, deleted, updated_at FROM plan WHERE user_id = ?'),
        planRow:    db.prepare('SELECT updated_at, deleted FROM plan WHERE user_id = ? AND id = ?'),
        planSave:   db.prepare(`INSERT INTO plan (user_id, id, data, deleted, updated_at) VALUES (?, ?, ?, 0, ?)
                                ON CONFLICT (user_id, id) DO UPDATE SET data = excluded.data, deleted = 0, updated_at = excluded.updated_at`),
        planGone:   db.prepare(`UPDATE plan SET deleted = 1, data = '{}', updated_at = ? WHERE user_id = ? AND id = ?`),
        planUnlink: db.prepare(`UPDATE plan SET data = '{}' WHERE user_id = ? AND id = ? AND deleted = 1`),
    };

    const running = new Map(); // userId -> Promise
    const pendingRun = new Map(); // userId -> Promise (at most one queued follow-up)
    const timeoutMs = options.timeoutMs ?? 30_000;
    let timer = null;

    function wait(ms) {
        return new Promise(r => { const t = setTimeout(r, ms); t.unref?.(); });
    }

    function apiKey(userId) {
        const row = q.key.get(userId);
        return row ? openJson(row.data).apiKey : null;
    }

    // one paced request; waits on 429; a revoked key throws SyncError(revoked)
    function client(key) {
        const auth = 'Basic ' + Buffer.from(`API_KEY:${key}`).toString('base64');
        let limited = 0;
        let last = 0;
        return async function request(method, path, body, {raw = false} = {}) {
            for(;;) {
                const gap = last + pauseMs - Date.now();
                if(gap > 0) await wait(gap);
                last = Date.now();
                const res = await fetchImpl(base + path, {
                    method,
                    headers: {Authorization: auth, Accept: 'application/json',
                              ...(body !== undefined ? {'Content-Type': 'application/json'} : {})},
                    body: body !== undefined ? JSON.stringify(body) : undefined,
                    ...(typeof AbortSignal?.timeout === 'function' ? {signal: AbortSignal.timeout(timeoutMs)} : {}),
                });
                if(res.status === 401 || res.status === 403) {
                    throw new SyncError('intervals.icu no longer accepts the API key. Enter it again.', {revoked: true});
                }
                if(res.status === 429) {
                    limited++;
                    if(limited >= MAX_RATE_LIMITS) throw new SyncError('intervals.icu rate limit reached; the sync continues later.');
                    const rawRetry = res.headers.get('retry-after');
                    const retry = rawRetry !== null && rawRetry.trim() !== '' ? Number(rawRetry) : NaN;
                    await wait(Math.min(Number.isFinite(retry) && retry > 0 ? retry * 1000 : 60000, maxWaitMs));
                    continue;
                }
                limited = 0;
                if(raw) {
                    if(!res.ok) { const err = new SyncError(`intervals.icu answered ${res.status}.`); err.status = res.status; throw err; }
                    return Buffer.from(await res.arrayBuffer());
                }
                const data = await res.json().catch(() => null);
                if(!res.ok) {
                    const err = new SyncError(`intervals.icu answered ${res.status}.`);
                    err.status = res.status;
                    throw err;
                }
                return data;
            }
        };
    }

    // what decides "unchanged"; MAPPING changes when toSummary maps more,
    // so rides stored before are listed and mapped again on the next sync
    const MAPPING = 'm4'; // m2: heart rate (live check, 2026-11-23); m3: best power at 21 durations (rider model); m4: subSport, elevation gain
    function fingerprint(a) {
        return [MAPPING, a.start_date_local, a.moving_time, a.elapsed_time, a.icu_training_load,
                a.icu_weighted_avg_watts, a.name, a.type, a.trainer === true ? 't' : ''].join('|');
    }

    async function syncActivities(userId, request) {
        const newest = q.newestDay.get(userId)?.day;
        const backfilled = !!q.status.get(userId)?.backfill_done;
        let oldest = newest && backfilled ?
              isoDay(Date.parse(newest) - OVERLAP_DAYS * DAY_MS) :
              isoDay(now() - FIRST_DAYS * DAY_MS);
        // rides stored by an older mapping: list them again, back to the oldest
        const stale = q.staleDay.get(userId, `${MAPPING}|%`)?.day;
        if(stale && stale < oldest) oldest = stale;
        const list = await request('GET', `/api/v1/athlete/0/activities?oldest=${oldest}&newest=${isoDay(now() + DAY_MS)}`);
        const enrichCutoff = isoDay(now() - enrichDays * DAY_MS);
        let downloads = 0;

        for(const a of Array.isArray(list) ? list : []) {
            if(!a?.id) continue;
            if(isStub(a)) {
                q.skip.run(userId, String(a.id), String(a.source ?? 'UNKNOWN'));
                continue;
            }
            const id = `icu-${a.id}`;
            const fp = fingerprint(a);
            const stored = q.ride.get(userId, id);
            if(stored && stored.fingerprint === fp) continue;

            let powerCurve = null;
            const hasPower = Number(a.icu_weighted_avg_watts) > 0 || Number(a.icu_average_watts) > 0 || a.device_watts === true;
            // stored by an older mapping, same ride: its best efforts are kept, not asked for again
            let keptBest = null;
            if(stored?.summary && String(stored.fingerprint ?? '').split('|').slice(1, 7).join('|') === fp.split('|').slice(1, 7).join('|')) {
                try { const b = JSON.parse(stored.summary).best; if(b && Object.values(b).some(v => v > 0)) keptBest = b; } catch(e) {}
            }
            if(sportOf(a.type) === 'cycling' && hasPower && !keptBest) {
                try {
                    powerCurve = await request('GET', `/api/v1/activity/${encodeURIComponent(a.id)}/power-curve`);
                } catch(e) {
                    if(e.revoked || /rate limit/.test(e.message)) throw e;
                    powerCurve = null; // keep the ride without best efforts
                }
            }
            const auukiRideId = q.upload.get(userId, String(a.id))?.activity_id ?? null;
            let summary = toSummary(a, {powerCurve, auukiRideId});
            if(keptBest) summary = {...summary, best: keptBest};
            if(stored?.summary) {
                try {
                    const prev = JSON.parse(stored.summary);
                    if(summary.decoupling === null && prev.decoupling !== null && prev.decoupling !== undefined) summary = {...summary, decoupling: prev.decoupling};
                    if(prev.durability !== null && prev.durability !== undefined) summary = {...summary, durability: prev.durability};
                } catch(e) {}
            }
            if(rideFiles && summary.durability === null) {
                const out = await rideFiles.enrichSummary(userId, summary, {allowDownload: downloads < enrichMax && summary.day >= enrichCutoff});
                summary = out.summary;
                if(out.downloaded) downloads++;
            }
            q.upsertRide.run(userId, id, JSON.stringify(summary), summary.day, fp, now());
        }
        // stale rides intervals.icu didn't list (gone there): not looked for again
        q.unlisted.run(`${MAPPING}|unlisted`, userId, oldest, `${MAPPING}|%`);
        if(!backfilled) q.markBackfill.run(userId);
    }

    //
    // Plan, both ways, for 14 days back to 90 days ahead. Each linked entry
    // remembers the event's `updated` (intervalsUpdated) and when it was last
    // in step (intervalsSyncedAt): the event changed when its `updated`
    // differs, the entry changed when its row is newer than intervalsSyncedAt.
    // When both changed, the newer change wins.
    //
    function eventBody(id, d) {
        const name = d.workout?.meta?.name || 'Workout';
        const file = name.replace(/[^A-Za-z0-9 _-]/g, '').trim().slice(0, 60) || 'workout';
        return {uid: `auuki-${id}`, category: 'WORKOUT', type: 'Ride', name,
                start_date_local: `${d.day}T00:00:00`, filename: `${file}.zwo`, file_contents: d.zwo};
    }

    function fromEvent(ev, d = {}) {
        const zwo = ev.workout_file_base64 ? Buffer.from(ev.workout_file_base64, 'base64').toString('utf8') : null;
        const workout = d.workout ?? {id: `icu-ev-${ev.id}`, intervals: []};
        return {
            rideId: null, origin: 'intervals', ...d,
            day: String(ev.start_date_local).slice(0, 10),
            workout: {...workout, meta: {...workout.meta, name: ev.name ?? workout.meta?.name ?? 'Workout'}},
            zwo: zwo ?? d.zwo ?? null,
            intervalsEventId: ev.id,
            intervalsUpdated: ev.updated ?? null,
        };
    }

    async function syncPlan(userId, request) {
        const from = isoDay(now() - PLAN_BACK_DAYS * DAY_MS);
        const to = isoDay(now() + PLAN_AHEAD_DAYS * DAY_MS);
        const inWindow = day => typeof day === 'string' && day >= from && day <= to;
        const events = await request('GET', `/api/v1/athlete/0/events?oldest=${from}&newest=${to}&category=WORKOUT&ext=zwo`);

        const rows = q.planRows.all(userId).map(r => ({id: r.id, deleted: !!r.deleted, updatedAt: r.updated_at, data: JSON.parse(r.data)}));
        const byId = new Map(rows.map(r => [r.id, r]));
        const byEvent = new Map(rows.filter(r => r.data.intervalsEventId != null).map(r => [String(r.data.intervalsEventId), r]));
        const seen = new Set();
        let error = null;
        let skipped = 0;

        const save = (row, data) => {
            // guard against TOCTOU overwrite if the app or MCP modified this row during slow HTTP calls
            if(row.updatedAt > 0) {
                const cur = q.planRow.get(userId, row.id);
                if(cur && cur.updated_at !== row.updatedAt) return;
            }
            const t = now();
            data.intervalsSyncedAt = t;
            q.planSave.run(userId, row.id, JSON.stringify(data), t);
            Object.assign(row, {data, deleted: false, updatedAt: t});
        };
        // one write to intervals.icu; an error is kept for the status and the run goes on
        const write = async (fn) => {
            if(readOnly) return;
            try { await fn(); } catch(e) {
                if(e.revoked || /rate limit/.test(e.message)) throw e;
                error ??= String(e.message ?? e).slice(0, 300);
            }
        };

        for(const ev of Array.isArray(events) ? events : []) {
            if(ev?.id == null || !ev.start_date_local) continue;
            const key = String(ev.id);
            seen.add(key);
            let row = byEvent.get(key);
            if(!row && typeof ev.uid === 'string' && ev.uid.startsWith('auuki-')) {
                // created by an earlier run that failed before it stored the id
                const own = byId.get(ev.uid.slice('auuki-'.length));
                if(own && !own.deleted && own.data.intervalsEventId == null) {
                    save(own, {...own.data, intervalsEventId: ev.id, intervalsUpdated: ev.updated ?? null});
                    byEvent.set(key, own);
                    continue;
                }
            }
            if(!row) {
                const id = `icu-ev-${key}`;
                if(byId.has(id)) continue; // an entry for this event exists already (deleted and unlinked)
                const fresh = {id, deleted: false, updatedAt: 0, data: {}};
                save(fresh, fromEvent(ev));
                byId.set(id, fresh);
                byEvent.set(key, fresh);
                continue;
            }
            const d = row.data;
            const eventChanged = (ev.updated ?? null) !== (d.intervalsUpdated ?? null);
            const eventNewer = Date.parse(ev.updated) > row.updatedAt;
            if(row.deleted) {
                if(eventChanged && eventNewer) { save(row, fromEvent(ev, {origin: 'intervals'})); continue; }
                await write(async () => {
                    await request('DELETE', `/api/v1/athlete/0/events/${encodeURIComponent(ev.id)}`);
                    q.planUnlink.run(userId, row.id);
                });
                continue;
            }
            const rowChanged = row.updatedAt > (d.intervalsSyncedAt ?? 0);
            if(eventChanged && (!rowChanged || eventNewer)) {
                save(row, fromEvent(ev, d));
            } else if(rowChanged && d.zwo) {
                await write(async () => {
                    const out = await request('PUT', `/api/v1/athlete/0/events/${encodeURIComponent(ev.id)}`, eventBody(row.id, d));
                    save(row, {...d, intervalsUpdated: out?.updated ?? d.intervalsUpdated ?? null});
                });
            }
        }

        for(const row of rows) {
            const d = row.data;
            if(d.intervalsEventId != null) {
                if(seen.has(String(d.intervalsEventId)) || !inWindow(d.day)) continue;
                // the event is gone from intervals.icu
                if(row.deleted) q.planUnlink.run(userId, row.id);
                else q.planGone.run(now(), userId, row.id);
                continue;
            }
            if(row.deleted || d.kind === 'event' || d.event || d.origin === 'intervals' || !inWindow(d.day)) continue;
            if(!d.zwo) { skipped++; continue; }
            await write(async () => {
                const out = await request('POST', '/api/v1/athlete/0/events?upsertOnUid=true', eventBody(row.id, d));
                if(out?.id == null) throw new SyncError('intervals.icu did not return the new workout.');
                save(row, {...d, origin: d.origin ?? 'auuki', intervalsEventId: out.id, intervalsUpdated: out.updated ?? null});
            });
        }
        return {error, skipped};
    }

    async function runOnce(userId) {
        const key = apiKey(userId);
        if(!key) return {error: 'intervals.icu is not connected.'};
        const request = client(key);
        let error = null;
        let planSkipped = q.status.get(userId)?.plan_skipped ?? 0;
        try {
            await syncActivities(userId, request);
            const plan = await syncPlan(userId, request);
            planSkipped = plan.skipped;
            error = plan.error;
        } catch(e) {
            error = String(e.message ?? e).slice(0, 300);
            if(e.revoked && apiKey(userId) === key) q.revoke.run(userId);
        }
        q.setStatus.run(userId, now(), error, planSkipped, error ? 0 : 1);
        return {...status(userId), error};
    }

    function run(userId) {
        if(!running.has(userId)) {
            const p = runOnce(userId).finally(() => { if(running.get(userId) === p) running.delete(userId); });
            running.set(userId, p);
            return p;
        }
        // coalesce duplicate triggers: at most one pending follow-up run
        if(!pendingRun.has(userId)) {
            const active = running.get(userId);
            const next = active.then(() => runOnce(userId), () => runOnce(userId)).finally(() => {
                if(pendingRun.get(userId) === next) pendingRun.delete(userId);
                if(running.get(userId) === next) running.delete(userId);
            });
            pendingRun.set(userId, next);
            active.finally(() => { if(pendingRun.get(userId) === next) running.set(userId, next); });
        }
        return pendingRun.get(userId);
    }

    function status(userId) {
        const row = q.status.get(userId);
        const skipped = Object.fromEntries(q.skipped.all(userId).map(r => [r.source, r.n]));
        return {
            lastRun: row?.last_run ?? null,
            error: row?.last_error ?? null,
            stored: q.countRides.get(userId).n,
            skipped,
            planSkipped: row?.plan_skipped ?? 0,
        };
    }

    function start() {
        if(timer) return;
        timer = setInterval(() => {
            for(const {user_id} of q.connected.all()) run(user_id).catch(() => {});
        }, syncEveryMs);
        timer.unref?.();
    }

    function close() {
        if(timer) clearInterval(timer);
        timer = null;
    }

    // one activity's .fit, for ride analysis; a ride that came from Strava
    // is refused by intervals.icu (Strava's terms)
    async function download(userId, n) {
        const key = apiKey(userId);
        if(!key) throw Object.assign(new Error('intervals.icu is not connected.'), {reason: 'not-connected'});
        const request = client(key);
        const id = encodeURIComponent(n);
        let failed = null;
        try {
            const fit = await request('GET', `/api/v1/activity/${id}/fit-file`, undefined, {raw: true});
            if(fit.length > 0) return fit;
        } catch(e) {
            failed = e;
        }
        // no file: a ride from Strava (whatever intervals.icu answered), else why
        const a = await request('GET', `/api/v1/activity/${id}`).catch(() => null);
        if(String(a?.source ?? '').toUpperCase() === 'STRAVA') throw Object.assign(new Error('intervals.icu doesn\'t hand out rides that came from Strava.'), {reason: 'strava'});
        if(failed?.status === 404) throw Object.assign(new Error('intervals.icu doesn\'t know this ride.'), {reason: 'not-found'});
        if(failed?.revoked) throw Object.assign(new Error(failed.message), {reason: 'refused'});
        throw Object.assign(new Error('intervals.icu refused to send this ride.'), {reason: 'refused'});
    }

    function routes(route, {fail, validId}) {
        route('GET', '/api/me/external-rides', ({auth, url}) => {
            const since = Number(url.searchParams.get('since') ?? 0) || 0;
            const t = now();
            return {rides: q.rides.all(auth.user.id, since).map(r => JSON.parse(r.summary)),
                    deleted: q.deletedSince.all(auth.user.id, since).map(r => r.id), now: t};
        }, {auth: true});

        // the rider deletes a ride from outside: gone from the account, and
        // kept out of every later sync
        route('DELETE', '/api/me/external-rides/:id', ({auth, params}) => {
            const id = validId(params.id);
            db.exec('BEGIN');
            try {
                q.deleteRide.run(auth.user.id, id);
                // its cached .fit (ride-files.js; that table is made after this module)
                try { db.prepare('DELETE FROM ride_files WHERE user_id = ? AND id = ?').run(auth.user.id, id); } catch(e) { /* no cache table */ }
                try { q.unhide.run(auth.user.id, id); } catch(e) { /* no hidden rides table yet */ }
                q.tombstone.run(auth.user.id, id, now());
                db.exec('COMMIT');
            } catch(e) {
                db.exec('ROLLBACK');
                throw e;
            }
            return {ok: true};
        }, {auth: true});

        // a ride imported from a .fit file on one device, for the rider's others
        route('PUT', '/api/me/external-rides/:id', ({auth, body, params}) => {
            const id = validId(params.id);
            if(!id.startsWith('fit-')) fail(400, 'Only imported rides (fit-…) can be stored here.');
            const s = body?.summary;
            if(typeof s !== 'object' || s === null || s.source !== 'fit' || typeof s.day !== 'string' ||
               !/^\d{4}-\d{2}-\d{2}$/.test(s.day)) fail(400, 'Expected {summary: {source: "fit", day, ...}}.');
            const summary = {...s, id};
            // a limit for a misused account: far beyond years of rides
            const n = db.prepare('SELECT COUNT(*) AS n FROM external_rides WHERE user_id = ?').get(auth.user.id).n;
            if(n >= 50000 && !db.prepare('SELECT 1 FROM external_rides WHERE user_id = ? AND id = ?').get(auth.user.id, id)) {
                fail(413, 'This account has reached the limit of 50000 rides on this server.');
            }
            // imported again on purpose: no longer deleted
            q.undelete.run(auth.user.id, id);
            q.upsertRide.run(auth.user.id, id, JSON.stringify(summary), summary.day, null, now());
            return {ok: true};
        }, {auth: true});

        route('POST', '/api/me/intervals/sync', ({auth}) => {
            if(!apiKey(auth.user.id)) fail(409, 'intervals.icu is not connected.');
            run(auth.user.id).catch(() => {});
            return {status: 202, body: {queued: true}};
        }, {auth: true});
    }

    return {run, status, start, close, routes, download, setRideFiles};
}

module.exports = { createIntervalsSync, SyncError };
