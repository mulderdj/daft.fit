//
// Soigneur Studio account server
//
// Accounts, roles and sync for profiles, workouts and rides. No dependencies:
// node:http + node:sqlite (Node 22.13+) + node:crypto.
//
// All routes live under /api and are served from the same origin as the app
// (Caddy or the Vite dev server proxies /api here), so no CORS is needed.
//

'use strict';

const http = require('node:http');
const crypto = require('node:crypto');
const fs = require('node:fs');
const { DatabaseSync } = require('node:sqlite');
const { createConnections } = require('./connections.js');
const { createIntervalsSync } = require('./intervals-sync.js');
const { createGarminSync } = require('./garmin-sync.js');
const { sealAll, sealJson, openJson } = require('./secrets.js');
const totp = require('./totp.js');
const { isCommonPassword } = require('./passwords.js');
const { createRideFiles } = require('./ride-files.js');

const SESSION_DAYS = 90;
const MAX_JSON_BYTES = 1 * 1024 * 1024;       // profile, workouts, user edits
const MAX_RIDE_BYTES = 25 * 1024 * 1024;      // a ride upload (base64 .fit + summary)
const LOGIN_WINDOW_MS = 10 * 60 * 1000;
const LOGIN_MAX_FAILS = 10;
const LOGIN_IP_MAX_FAILS = 30;
const LOGIN_NAME_MAX_FAILS = 50;              // one account, from every address together (a botnet)
// what one account may keep: generous for a rider, a limit for a misused account
const QUOTA = {workouts: 5000, plan: 20000, ratings: 50000, hidden: 50000, comments: 20000, rideBytes: 2 * 1024 ** 3};
const MAX_RATE_ENTRIES = 1000;
const MAX_ACCESS_TOKENS = 20;
const MAX_AVATAR_LEN = 48000;
const AVATAR_RE = /^data:image\/(jpeg|png|webp);base64,[A-Za-z0-9+/=]+$/;
// what an access token (AI access, MCP) may reach: reading, and with the
// 'plan' scope the training plan. Everything else needs a sign-in session.
// all a session may reach while two-step sign-in is required but not set up
const TWO_FACTOR_SETUP_ROUTES = new Set([
    'GET /api/me', 'PATCH /api/me', 'POST /api/auth/logout',
    'GET /api/me/2fa', 'POST /api/me/2fa/setup', 'POST /api/me/2fa/enable',
]);
const TOKEN_ROUTES = {
    read: new Set([
        'GET /api/me', 'GET /api/me/profile', 'GET /api/me/workouts', 'GET /api/me/plan',
        'GET /api/me/activities', 'GET /api/me/activities/:id/fit', 'GET /api/me/rides/:id/file',
        'GET /api/me/external-rides', 'GET /api/me/wellness', 'GET /api/me/ride-ratings',
        'GET /api/me/hidden-rides', 'GET /api/me/thresholds', 'GET /api/me/ride-intervals',
    ]),
    plan: new Set(['PUT /api/me/plan/:id', 'DELETE /api/me/plan/:id', 'POST /api/me/plan/batch']),
    // an AI access (either scope) reads the comments and writes its analysis of a ride
    comment: new Set(['GET /api/me/comments', 'POST /api/me/comments']),
};
// sharing (coach, club, family): another account reads an athlete's training
// through the same routes as AI access, sending the athlete's id in this
// header; health data needs the share's health permission, plan changes its
// plan permission
const ATHLETE_HEADER = 'x-soigneur-athlete';
const HEALTH_ROUTES = new Set(['GET /api/me/wellness', 'GET /api/me/thresholds']);
// comments on an athlete's days: read and written under a share only with its
// comment permission
const COMMENT_ROUTES = new Set(['GET /api/me/comments', 'POST /api/me/comments', 'DELETE /api/me/comments/:id']);
const MAX_COMMENT_LEN = 1000;
const MAX_RIDE_COMMENT_LEN = 4000;
const MAX_SHARES = 50;
// what only a riding account does (a coach account follows its athletes)
const RIDER_ONLY = new Set([
    'POST /api/me/activities', 'POST /api/me/activities/:id/upload/:service',
    'POST /api/me/connections/strava/start', 'PUT /api/me/connections/intervals', 'PUT /api/me/connections/garmin',
    'POST /api/me/tokens', 'POST /api/me/shares',
]);
const USERNAME_RE = /^[a-z0-9][a-z0-9._-]{1,31}$/i;
// letters, digits, - and _; or a hex id in curly braces, as older apps made
// on pages that weren't secure
const ID_RE = /^(?:[A-Za-z0-9_-]{1,64}|\{[0-9A-Fa-f-]{1,62}\})$/;

// --- helpers ---------------------------------------------------------------

function now() { return Date.now(); }

function newId() { return crypto.randomUUID(); }

function sha256(s) { return crypto.createHash('sha256').update(s).digest('hex'); }

function hashPassword(password) {
    const salt = crypto.randomBytes(16);
    const hash = crypto.scryptSync(password, salt, 64, {N: 16384, r: 8, p: 1});
    return `scrypt$16384$8$1$${salt.toString('base64')}$${hash.toString('base64')}`;
}

function hashPasswordAsync(password) {
    return new Promise((resolve, reject) => {
        const salt = crypto.randomBytes(16);
        crypto.scrypt(password, salt, 64, {N: 16384, r: 8, p: 1}, (err, hash) => {
            if(err) return reject(err);
            resolve(`scrypt$16384$8$1$${salt.toString('base64')}$${hash.toString('base64')}`);
        });
    });
}

function verifyPassword(password, stored) {
    try {
        const [kind, N, r, p, saltB64, hashB64] = String(stored).split('$');
        if(kind !== 'scrypt') return false;
        const expected = Buffer.from(hashB64, 'base64');
        const actual = crypto.scryptSync(password, Buffer.from(saltB64, 'base64'), expected.length,
                                         {N: +N, r: +r, p: +p});
        return crypto.timingSafeEqual(expected, actual);
    } catch(e) {
        return false;
    }
}

function verifyPasswordAsync(password, stored) {
    return new Promise(resolve => {
        try {
            const [kind, N, r, p, saltB64, hashB64] = String(stored).split('$');
            if(kind !== 'scrypt') return resolve(false);
            const expected = Buffer.from(hashB64, 'base64');
            crypto.scrypt(password, Buffer.from(saltB64, 'base64'), expected.length, {N: +N, r: +r, p: +p}, (err, actual) => {
                if(err || actual.length !== expected.length) return resolve(false);
                resolve(crypto.timingSafeEqual(expected, actual));
            });
        } catch(e) {
            resolve(false);
        }
    });
}

const DUMMY_HASH = hashPassword('not-a-real-password-soigneur');

class HttpError extends Error {
    constructor(status, message, reason = null) {
        super(message);
        this.status = status;
        this.reason = reason;
    }
}

function fail(status, message, reason = null) { throw new HttpError(status, message, reason); }

// at least 12 characters, not a well-known password, not the username,
// not one character or a run of them repeated (passwords set before keep working)
const PASSWORD_MIN = 12;
function validPassword(pw, username = '') {
    if(typeof pw !== 'string' || pw.length < PASSWORD_MIN) fail(400, `Password must be at least ${PASSWORD_MIN} characters.`, 'weak-password');
    if(pw.length > 200) fail(400, 'Password is too long.');
    const lower = pw.toLowerCase();
    const name = String(username ?? '').toLowerCase();
    if(name.length >= 3 && lower.includes(name)) fail(400, 'Choose a password that doesn\'t contain your username.', 'weak-password');
    if(isCommonPassword(lower)) fail(400, 'That password is too common: it is among the first ones guessed. Choose another.', 'weak-password');
    return pw;
}

function validUsername(name) {
    if(typeof name !== 'string' || !USERNAME_RE.test(name)) {
        fail(400, 'Username: 2 to 32 letters, digits, dots, dashes or underscores.');
    }
    return name.toLowerCase();
}

function validDisplayName(name, fallback) {
    if(name === undefined || name === null || name === '') return fallback;
    if(typeof name !== 'string' || name.length > 64) fail(400, 'Display name: at most 64 characters.');
    return name.trim() || fallback;
}

function validId(id) {
    if(typeof id !== 'string' || !ID_RE.test(id)) fail(400, 'Invalid id.');
    return id;
}

const INTERVAL_MODES = new Set(['laps', 'found', 'km', 'mile', 'none', 'mine']);
const MAX_MARKED = 200;
const MAX_RIDE_S = 7 * 24 * 3600;

// {mode, intervals?: [{start, end}]}: 'mine' with the rider's own (seconds, start < end)
function validIntervalChoice(body) {
    const mode = body?.mode;
    if(!INTERVAL_MODES.has(mode)) fail(400, `Expected {mode: ${[...INTERVAL_MODES].join(' | ')}}.`);
    if(mode !== 'mine') return {mode};
    const list = Array.isArray(body.intervals) ? body.intervals : null;
    if(!list || list.length > MAX_MARKED) fail(400, `Expected {intervals: [{start, end}]}, at most ${MAX_MARKED}.`);
    const intervals = list.map(iv => {
        const start = iv?.start, end = iv?.end;
        if(!Number.isInteger(start) || !Number.isInteger(end) || start < 0 || end <= start || end > MAX_RIDE_S) fail(400, 'Each interval is {start, end} in whole seconds, start before end.');
        return {start, end};
    }).sort((a, b) => a.start - b.start);
    return {mode, intervals};
}

function publicUser(u) {
    return {
        id: u.id,
        username: u.username,
        displayName: u.display_name,
        role: u.role,
        disabled: !!u.disabled,
        twoFactor: !!u.totp_secret,
        createdAt: u.created_at,
    };
}

function readBody(req, limit) {
    return new Promise((resolve, reject) => {
        let size = 0;
        let tooLarge = false;
        let done = false;
        const chunks = [];
        req.on('data', chunk => {
            if(done) return;
            size += chunk.length;
            if(size > limit) {
                tooLarge = true;
                chunks.length = 0;
                // allow small excess to drain for a clean 413, abort huge floods
                if(size > limit + 64 * 1024) {
                    done = true;
                    req.destroy();
                    reject(new HttpError(413, 'Request too large.'));
                }
                return;
            }
            chunks.push(chunk);
        });
        req.on('end', () => {
            if(done) return;
            done = true;
            if(tooLarge) return reject(new HttpError(413, 'Request too large.'));
            if(size === 0) return resolve({});
            try {
                const value = JSON.parse(Buffer.concat(chunks).toString('utf8'));
                if(value === null || typeof value !== 'object' || Array.isArray(value)) {
                    return reject(new HttpError(400, 'Expected a JSON object.'));
                }
                resolve(value);
            } catch(e) {
                reject(new HttpError(400, 'Invalid JSON.'));
            }
        });
        req.on('error', reject);
    });
}

function send(res, status, body, headers = {}) {
    const isBuffer = Buffer.isBuffer(body);
    const payload = isBuffer ? body : (body === undefined ? '' : JSON.stringify(body));
    res.writeHead(status, {
        'Content-Type': isBuffer ? 'application/octet-stream' : 'application/json; charset=utf-8',
        'Cache-Control': 'no-store',
        'X-Content-Type-Options': 'nosniff',
        ...headers,
    });
    res.end(payload);
}

// --- database --------------------------------------------------------------

function openDatabase(path) {
    const db = new DatabaseSync(path);
    db.exec(`
        PRAGMA journal_mode = WAL;
        PRAGMA synchronous = NORMAL;
        PRAGMA busy_timeout = 5000;
        PRAGMA foreign_keys = ON;
        CREATE TABLE IF NOT EXISTS users (
            id            TEXT PRIMARY KEY,
            username      TEXT NOT NULL UNIQUE,
            display_name  TEXT NOT NULL,
            password_hash TEXT NOT NULL,
            role          TEXT NOT NULL CHECK (role IN ('admin', 'rider', 'coach')),
            disabled      INTEGER NOT NULL DEFAULT 0,
            created_at    INTEGER NOT NULL,
            updated_at    INTEGER NOT NULL
        );
        CREATE TABLE IF NOT EXISTS sessions (
            token_hash   TEXT PRIMARY KEY,
            user_id      TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
            created_at   INTEGER NOT NULL,
            expires_at   INTEGER NOT NULL,
            user_agent   TEXT
        );
        CREATE TABLE IF NOT EXISTS access_tokens (
            token_hash   TEXT PRIMARY KEY,
            id           TEXT NOT NULL UNIQUE,
            user_id      TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
            name         TEXT NOT NULL,
            scope        TEXT NOT NULL CHECK (scope IN ('read', 'plan')),
            created_at   INTEGER NOT NULL,
            last_used_at INTEGER
        );
        CREATE TABLE IF NOT EXISTS profiles (
            user_id    TEXT PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE,
            data       TEXT NOT NULL,
            updated_at INTEGER NOT NULL
        );
        CREATE TABLE IF NOT EXISTS workouts (
            user_id    TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
            id         TEXT NOT NULL,
            data       TEXT NOT NULL,
            deleted    INTEGER NOT NULL DEFAULT 0,
            updated_at INTEGER NOT NULL,
            PRIMARY KEY (user_id, id)
        );
        CREATE TABLE IF NOT EXISTS ride_intervals (
            user_id    TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
            ride_id    TEXT NOT NULL,
            data       TEXT NOT NULL,
            updated_at INTEGER NOT NULL,
            PRIMARY KEY (user_id, ride_id)
        );
        CREATE TABLE IF NOT EXISTS ride_ratings (
            user_id    TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
            ride_id    TEXT NOT NULL,
            rpe        INTEGER NOT NULL,
            updated_at INTEGER NOT NULL,
            PRIMARY KEY (user_id, ride_id)
        );
        CREATE TABLE IF NOT EXISTS hidden_rides (
            user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
            ride_id TEXT NOT NULL,
            PRIMARY KEY (user_id, ride_id)
        );
        CREATE TABLE IF NOT EXISTS plan (
            user_id    TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
            id         TEXT NOT NULL,
            data       TEXT NOT NULL,
            deleted    INTEGER NOT NULL DEFAULT 0,
            updated_at INTEGER NOT NULL,
            PRIMARY KEY (user_id, id)
        );
        CREATE TABLE IF NOT EXISTS shares (
            id          TEXT PRIMARY KEY,
            athlete_id  TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
            coach_id    TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
            health      INTEGER NOT NULL DEFAULT 0,
            plan        INTEGER NOT NULL DEFAULT 0,
            comment     INTEGER NOT NULL DEFAULT 0,
            status      TEXT NOT NULL CHECK (status IN ('pending', 'active')),
            created_at  INTEGER NOT NULL,
            updated_at  INTEGER NOT NULL,
            UNIQUE (athlete_id, coach_id)
        );
        CREATE INDEX IF NOT EXISTS idx_shares_coach ON shares(coach_id);
        CREATE TABLE IF NOT EXISTS comments (
            id          TEXT PRIMARY KEY,
            athlete_id  TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
            day         TEXT NOT NULL,
            author_id   TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
            text        TEXT NOT NULL,
            created_at  INTEGER NOT NULL
        );
        CREATE INDEX IF NOT EXISTS idx_comments_athlete ON comments(athlete_id, created_at);
        CREATE TABLE IF NOT EXISTS comment_reads (
            user_id     TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
            athlete_id  TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
            read_at     INTEGER NOT NULL,
            PRIMARY KEY (user_id, athlete_id)
        );
        CREATE TABLE IF NOT EXISTS activities (
            user_id    TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
            id         TEXT NOT NULL,
            summary    TEXT NOT NULL,
            fit        BLOB NOT NULL,
            created_at INTEGER NOT NULL,
            PRIMARY KEY (user_id, id)
        );
        CREATE INDEX IF NOT EXISTS idx_sessions_expires ON sessions(expires_at);
        CREATE INDEX IF NOT EXISTS idx_workouts_sync ON workouts(user_id, updated_at);
        CREATE INDEX IF NOT EXISTS idx_plan_sync ON plan(user_id, updated_at);
    `);
    // comments on a ride (its analysis) besides its day; source 'ai' for an AI's
    const commentCols = db.prepare('PRAGMA table_info(comments)').all().map(c => c.name);
    if(!commentCols.includes('ride_id')) db.exec('ALTER TABLE comments ADD COLUMN ride_id TEXT');
    if(!commentCols.includes('source')) db.exec('ALTER TABLE comments ADD COLUMN source TEXT');
    db.exec('CREATE INDEX IF NOT EXISTS idx_comments_ride ON comments(athlete_id, ride_id)');
    allowCoachRole(db, path);
    // two-step sign-in (after the coach-role migration, which rebuilds the table)
    const userCols = db.prepare('PRAGMA table_info(users)').all().map(c => c.name);
    for(const [col, type] of [['totp_secret', 'TEXT'], ['totp_pending', 'TEXT'], ['totp_last_step', 'INTEGER'], ['backup_codes', 'TEXT']]) {
        if(!userCols.includes(col)) db.exec(`ALTER TABLE users ADD COLUMN ${col} ${type}`);
    }
    db.exec('CREATE TABLE IF NOT EXISTS login_fails (key TEXT PRIMARY KEY, count INTEGER NOT NULL, since INTEGER NOT NULL)');
    return db;
}

// databases made before the coach role only allow 'admin' and 'rider'. SQLite
// can't change a CHECK, so the users table is rebuilt: a copy of the database
// first, foreign keys off so dropping the old table cascades nothing, and
// every row copied as it is.
function allowCoachRole(db, path) {
    const sql = db.prepare("SELECT sql FROM sqlite_master WHERE type = 'table' AND name = 'users'").get()?.sql ?? '';
    if(sql.includes("'coach'")) return;
    if(path && path !== ':memory:') {
        const backup = `${path}.before-coach-role`;
        if(!fs.existsSync(backup)) db.exec(`VACUUM INTO '${backup.replace(/'/g, "''")}'`);
    }
    db.exec('PRAGMA foreign_keys = OFF');
    try {
        db.exec(`BEGIN;
            CREATE TABLE users_new (
                id            TEXT PRIMARY KEY,
                username      TEXT NOT NULL UNIQUE,
                display_name  TEXT NOT NULL,
                password_hash TEXT NOT NULL,
                role          TEXT NOT NULL CHECK (role IN ('admin', 'rider', 'coach')),
                disabled      INTEGER NOT NULL DEFAULT 0,
                created_at    INTEGER NOT NULL,
                updated_at    INTEGER NOT NULL
            );
            INSERT INTO users_new (id, username, display_name, password_hash, role, disabled, created_at, updated_at)
                SELECT id, username, display_name, password_hash, role, disabled, created_at, updated_at FROM users;
            DROP TABLE users;
            ALTER TABLE users_new RENAME TO users;
            COMMIT;`);
        const broken = db.prepare('PRAGMA foreign_key_check').all();
        if(broken.length) throw new Error(`foreign keys broken after the users migration: ${broken.length}`);
    } catch(e) {
        try { db.exec('ROLLBACK'); } catch(_) {}
        throw e;
    } finally {
        db.exec('PRAGMA foreign_keys = ON');
    }
}

const ROLES = new Set(['admin', 'rider', 'coach']);
const roleOf = role => (ROLES.has(role) ? role : 'rider');

// --- app -------------------------------------------------------------------

function createApp(options = {}) {
    const db = openDatabase(options.dbPath ?? ':memory:');
    const allowSignup = !!options.allowSignup;
    // two-step sign-in required for: 'off' (nobody), 'admin', or 'all'
    const twoFactorPolicy = ['admin', 'all'].includes(options.twoFactor) ? options.twoFactor : 'off';
    const twoFactorRequired = u => twoFactorPolicy === 'all' || (twoFactorPolicy === 'admin' && u.role === 'admin');
    const log = options.log ?? console;
    const quota = {...QUOTA, ...(options.quota ?? {})};   // tests set small ones
    // the admin's first account needs this code when SETUP_CODE is set
    const setupCode = typeof options.setupCode === 'string' && options.setupCode.trim() ? options.setupCode.trim() : null;
    const connections = createConnections({db, fail, options: options.connections});
    const intervalsSync = createIntervalsSync({db, options: options.intervals});
    connections.setIntervalsStatus(userId => intervalsSync.status(userId));
    const garminSync = createGarminSync({db, options: options.garmin});
    connections.setGarminStatus(userId => garminSync.status(userId));
    // service keys still stored plain are sealed once SOIGNEUR_SECRET is set (secrets.js)
    sealAll(db, options.log ?? console);

    const q = {
        userCount:     db.prepare('SELECT COUNT(*) AS n FROM users'),
        adminCount:    db.prepare("SELECT COUNT(*) AS n FROM users WHERE role = 'admin' AND disabled = 0"),
        userByName:    db.prepare('SELECT * FROM users WHERE username = ?'),
        userById:      db.prepare('SELECT * FROM users WHERE id = ?'),
        users:         db.prepare('SELECT * FROM users ORDER BY username'),
        insertUser:    db.prepare(`INSERT INTO users (id, username, display_name, password_hash, role, disabled, created_at, updated_at)
                                   VALUES (?, ?, ?, ?, ?, 0, ?, ?)`),
        deleteUser:    db.prepare('DELETE FROM users WHERE id = ?'),
        insertSession: db.prepare('INSERT INTO sessions (token_hash, user_id, created_at, expires_at, user_agent) VALUES (?, ?, ?, ?, ?)'),
        session:       db.prepare('SELECT * FROM sessions WHERE token_hash = ?'),
        deleteSession: db.prepare('DELETE FROM sessions WHERE token_hash = ?'),
        deleteUserSessions: db.prepare('DELETE FROM sessions WHERE user_id = ?'),
        deleteOtherSessions: db.prepare('DELETE FROM sessions WHERE user_id = ? AND token_hash <> ?'),
        failGet:    db.prepare('SELECT count, since FROM login_fails WHERE key = ?'),
        failDelete: db.prepare('DELETE FROM login_fails WHERE key = ?'),
        failPrune:  db.prepare('DELETE FROM login_fails WHERE since < ?'),
        failCount:  db.prepare('SELECT COUNT(*) AS n FROM login_fails'),
        failTrim:   db.prepare('DELETE FROM login_fails WHERE key NOT IN (SELECT key FROM login_fails ORDER BY since DESC LIMIT ?)'),
        // one more in the window (failPrune has removed the windows that ended)
        failNote:   db.prepare(`INSERT INTO login_fails (key, count, since) VALUES (?, 1, ?)
                                ON CONFLICT(key) DO UPDATE SET count = count + 1`),
        setTotp:        db.prepare('UPDATE users SET totp_secret = ?, totp_pending = ?, totp_last_step = ?, backup_codes = ? WHERE id = ?'),
        setTotpPending: db.prepare('UPDATE users SET totp_pending = ? WHERE id = ?'),
        setTotpStep:    db.prepare('UPDATE users SET totp_last_step = ? WHERE id = ?'),
        setBackupCodes: db.prepare('UPDATE users SET backup_codes = ? WHERE id = ?'),
        purgeSessions: db.prepare('DELETE FROM sessions WHERE expires_at < ?'),
        accessToken:   db.prepare('SELECT * FROM access_tokens WHERE token_hash = ?'),
        accessTokens:  db.prepare('SELECT id, name, scope, created_at, last_used_at FROM access_tokens WHERE user_id = ? ORDER BY created_at'),
        accessTokenCount: db.prepare('SELECT COUNT(*) AS n FROM access_tokens WHERE user_id = ?'),
        insertAccessToken: db.prepare('INSERT INTO access_tokens (token_hash, id, user_id, name, scope, created_at) VALUES (?, ?, ?, ?, ?, ?)'),
        deleteAccessToken: db.prepare('DELETE FROM access_tokens WHERE user_id = ? AND id = ?'),
        touchAccessToken: db.prepare('UPDATE access_tokens SET last_used_at = ? WHERE token_hash = ?'),
        profile:       db.prepare('SELECT data, updated_at FROM profiles WHERE user_id = ?'),
        upsertProfile: db.prepare(`INSERT INTO profiles (user_id, data, updated_at) VALUES (?, ?, ?)
                                   ON CONFLICT(user_id) DO UPDATE SET data = excluded.data, updated_at = excluded.updated_at`),
        workouts:      db.prepare('SELECT id, data, deleted, updated_at FROM workouts WHERE user_id = ? AND updated_at >= ? ORDER BY updated_at'),
        upsertWorkout: db.prepare(`INSERT INTO workouts (user_id, id, data, deleted, updated_at) VALUES (?, ?, ?, 0, ?)
                                   ON CONFLICT(user_id, id) DO UPDATE SET data = excluded.data, deleted = 0, updated_at = excluded.updated_at`),
        deleteWorkout: db.prepare(`UPDATE workouts SET deleted = 1, data = '{}', updated_at = ? WHERE user_id = ? AND id = ?`),
        activities:    db.prepare('SELECT id, summary, created_at, length(fit) AS bytes FROM activities WHERE user_id = ? ORDER BY created_at DESC'),
        activity:      db.prepare('SELECT summary, fit FROM activities WHERE user_id = ? AND id = ?'),
        activitySummary: db.prepare('SELECT summary FROM activities WHERE user_id = ? AND id = ?'),
        updateActivitySummary: db.prepare('UPDATE activities SET summary = ? WHERE user_id = ? AND id = ?'),
        plan:          db.prepare('SELECT id, data, deleted, updated_at FROM plan WHERE user_id = ? AND updated_at >= ? ORDER BY updated_at'),
        upsertPlan:    db.prepare(`INSERT INTO plan (user_id, id, data, deleted, updated_at) VALUES (?, ?, ?, 0, ?)
                                   ON CONFLICT (user_id, id) DO UPDATE SET data = excluded.data, deleted = 0, updated_at = excluded.updated_at`),
        // a deleted entry keeps its intervals.icu link until the sync has deleted the event
        deletePlan:    db.prepare(`UPDATE plan SET deleted = 1, updated_at = ?,
                                   data = CASE WHEN json_extract(data, '$.intervalsEventId') IS NULL THEN '{}'
                                          ELSE json_object('day', json_extract(data, '$.day'),
                                                           'intervalsEventId', json_extract(data, '$.intervalsEventId'),
                                                           'intervalsUpdated', json_extract(data, '$.intervalsUpdated')) END
                                   WHERE user_id = ? AND id = ?`),
        planData:      db.prepare('SELECT data, deleted FROM plan WHERE user_id = ? AND id = ?'),
        hiddenRides:   db.prepare('SELECT ride_id FROM hidden_rides WHERE user_id = ? ORDER BY ride_id'),
        ratings:       db.prepare('SELECT ride_id, rpe FROM ride_ratings WHERE user_id = ? ORDER BY ride_id'),
        rate:          db.prepare(`INSERT INTO ride_ratings (user_id, ride_id, rpe, updated_at) VALUES (?, ?, ?, ?)
                                   ON CONFLICT (user_id, ride_id) DO UPDATE SET rpe = excluded.rpe, updated_at = excluded.updated_at`),
        unrate:        db.prepare('DELETE FROM ride_ratings WHERE user_id = ? AND ride_id = ?'),
        intervalChoices: db.prepare('SELECT ride_id, data FROM ride_intervals WHERE user_id = ? ORDER BY ride_id'),
        setIntervals:  db.prepare(`INSERT INTO ride_intervals (user_id, ride_id, data, updated_at) VALUES (?, ?, ?, ?)
                                   ON CONFLICT (user_id, ride_id) DO UPDATE SET data = excluded.data, updated_at = excluded.updated_at`),
        dropIntervals: db.prepare('DELETE FROM ride_intervals WHERE user_id = ? AND ride_id = ?'),
        hideRide:      db.prepare('INSERT OR IGNORE INTO hidden_rides (user_id, ride_id) VALUES (?, ?)'),
        showRide:      db.prepare('DELETE FROM hidden_rides WHERE user_id = ? AND ride_id = ?'),
        insertActivity: db.prepare(`INSERT INTO activities (user_id, id, summary, fit, created_at) VALUES (?, ?, ?, ?, ?)
                                    ON CONFLICT(user_id, id) DO NOTHING`),
        deleteActivity: db.prepare('DELETE FROM activities WHERE user_id = ? AND id = ?'),
        shareById:     db.prepare('SELECT * FROM shares WHERE id = ?'),
        sharePair:     db.prepare('SELECT * FROM shares WHERE athlete_id = ? AND coach_id = ?'),
        sharesGiven:   db.prepare(`SELECT s.*, u.username, u.display_name FROM shares s JOIN users u ON u.id = s.coach_id
                                   WHERE s.athlete_id = ? ORDER BY u.username`),
        sharesReceived: db.prepare(`SELECT s.*, u.username, u.display_name FROM shares s JOIN users u ON u.id = s.athlete_id
                                    WHERE s.coach_id = ? AND u.disabled = 0 ORDER BY u.username`),
        shareCount:    db.prepare('SELECT COUNT(*) AS n FROM shares WHERE athlete_id = ?'),
        insertShare:   db.prepare(`INSERT INTO shares (id, athlete_id, coach_id, health, plan, comment, status, created_at, updated_at)
                                   VALUES (?, ?, ?, ?, ?, ?, 'pending', ?, ?)`),
        updateSharePerms: db.prepare('UPDATE shares SET health = ?, plan = ?, comment = ?, updated_at = ? WHERE id = ?'),
        acceptShare:   db.prepare("UPDATE shares SET status = 'active', updated_at = ? WHERE id = ?"),
        deleteShare:   db.prepare('DELETE FROM shares WHERE id = ?'),
        comments:      db.prepare(`SELECT c.*, u.display_name AS author_name FROM comments c JOIN users u ON u.id = c.author_id
                                   WHERE c.athlete_id = ? AND c.day >= ? AND c.day <= ? ORDER BY c.created_at`),
        comment:       db.prepare('SELECT * FROM comments WHERE id = ?'),
        rideComments:  db.prepare(`SELECT c.*, u.display_name AS author_name FROM comments c JOIN users u ON u.id = c.author_id
                                   WHERE c.athlete_id = ? AND c.ride_id = ? ORDER BY c.created_at`),
        insertComment: db.prepare('INSERT INTO comments (id, athlete_id, day, author_id, text, created_at, ride_id, source) VALUES (?, ?, ?, ?, ?, ?, ?, ?)'),
        deleteComment: db.prepare('DELETE FROM comments WHERE id = ?'),
        commentCount:  db.prepare('SELECT COUNT(*) AS n FROM comments WHERE athlete_id = ? AND day = ?'),
        unread:        db.prepare(`SELECT c.athlete_id, COUNT(*) AS n, GROUP_CONCAT(DISTINCT u.display_name) AS authors
                                   FROM comments c JOIN users u ON u.id = c.author_id
                                   LEFT JOIN comment_reads r ON r.user_id = ? AND r.athlete_id = c.athlete_id
                                   WHERE (c.author_id <> ? OR c.source = 'ai') AND c.created_at > COALESCE(r.read_at, 0)
                                     AND (c.athlete_id = ? OR c.athlete_id IN
                                          (SELECT athlete_id FROM shares WHERE coach_id = ? AND status = 'active' AND comment = 1))
                                   GROUP BY c.athlete_id`),
        markRead:      db.prepare(`INSERT INTO comment_reads (user_id, athlete_id, read_at) VALUES (?, ?, ?)
                                   ON CONFLICT (user_id, athlete_id) DO UPDATE SET read_at = excluded.read_at`),
    };

    // the account as the app sees it, with what this server asks of it
    const me = u => ({...publicUser(u), twoFactorRequired: twoFactorRequired(u)});

    // a code from the authenticator app (each one once), or a backup code (used up)
    function secondFactor(user, code) {
        const {secret} = openJson(user.totp_secret);
        if(/^\d{6}$/.test(code.replace(/\s+/g, ''))) {
            const step = totp.verify(secret, code, {lastStep: user.totp_last_step ?? -1});
            if(step === null) return false;
            q.setTotpStep.run(step, user.id);
            return true;
        }
        const codes = JSON.parse(user.backup_codes ?? '[]');
        const i = codes.indexOf(totp.hashBackup(code));
        if(i < 0) return false;
        codes.splice(i, 1);
        q.setBackupCodes.run(JSON.stringify(codes), user.id);
        return true;
    }

    function setupNeeded() {
        return q.userCount.get().n === 0;
    }

    function inImmediateTx(fn) {
        db.exec('BEGIN IMMEDIATE');
        try {
            const out = fn();
            db.exec('COMMIT');
            return out;
        } catch(e) {
            try { db.exec('ROLLBACK'); } catch(_) {}
            throw e;
        }
    }

    async function createUser({username, password, displayName, role, check}) {
        const name = validUsername(username);
        validPassword(password, name);
        const display = validDisplayName(displayName, name);
        const hash = await hashPasswordAsync(password);
        return inImmediateTx(() => {
            const resolvedRole = check ? check() : role;
            if(q.userByName.get(name)) fail(409, 'That username is taken.');
            const t = now();
            const id = newId();
            try {
                q.insertUser.run(id, name, display, hash, roleOf(resolvedRole), t, t);
            } catch(e) {
                if(/UNIQUE/i.test(String(e?.message))) fail(409, 'That username is taken.');
                throw e;
            }
            return q.userById.get(id);
        });
    }

    function issueSession(user, req) {
        const token = crypto.randomBytes(32).toString('base64url');
        const t = now();
        q.insertSession.run(sha256(token), user.id, t, t + SESSION_DAYS * 864e5,
                            String(req.headers['user-agent'] ?? '').slice(0, 200));
        return token;
    }

    // with the athlete header, a signed-in account acts on an athlete's
    // training under an active share
    function authenticate(req) {
        const auth = authenticateCaller(req);
        const athleteId = req.headers[ATHLETE_HEADER];
        if(athleteId === undefined) return auth;
        if(auth.access) fail(403, 'AI access can only reach its own account.');
        const share = q.sharePair.get(String(athleteId), auth.user.id);
        if(!share || share.status !== 'active') fail(403, 'This athlete hasn\'t shared their training with you.');
        const athlete = q.userById.get(share.athlete_id);
        if(!athlete || athlete.disabled) fail(403, 'This athlete\'s account is disabled.');
        return {user: athlete, tokenHash: auth.tokenHash, coach: auth.user, share};
    }

    // what a shared account may reach: reading (health only with that
    // permission) and, with the plan permission, the plan
    function allowShare(share, key) {
        if(HEALTH_ROUTES.has(key) && !share.health) fail(403, 'This athlete hasn\'t shared their health data with you.');
        if(COMMENT_ROUTES.has(key)) {
            if(share.comment) return;
            fail(403, 'This athlete hasn\'t allowed you to comment.');
        }
        if(TOKEN_ROUTES.read.has(key)) return;
        if(TOKEN_ROUTES.plan.has(key)) {
            if(share.plan) return;
            fail(403, 'This athlete hasn\'t allowed you to change their plan.');
        }
        fail(403, 'A shared athlete\'s account can only be read and planned.');
    }

    function publicShare(s, side) {
        return {
            id: s.id,
            [side]: {id: side === 'coach' ? s.coach_id : s.athlete_id, username: s.username, displayName: s.display_name},
            health: !!s.health, plan: !!s.plan, comment: !!s.comment,
            status: s.status, createdAt: s.created_at, updatedAt: s.updated_at,
        };
    }

    const flag = (v, name) => {
        if(v === undefined) return undefined;
        if(typeof v !== 'boolean') fail(400, `Expected ${name} to be true or false.`);
        return v ? 1 : 0;
    };

    function authenticateCaller(req) {
        const header = String(req.headers.authorization ?? '');
        const m = header.match(/^Bearer ([A-Za-z0-9_-]{20,})$/);
        if(!m) fail(401, 'Sign in required.');
        const hash = sha256(m[1]);
        const s = q.session.get(hash);
        if(s && s.expires_at >= now()) {
            const user = q.userById.get(s.user_id);
            if(!user || user.disabled) fail(401, 'This account is disabled.');
            return {user, tokenHash: s.token_hash};
        }
        const a = q.accessToken.get(hash);
        if(!a) fail(401, s ? 'Your session has ended. Sign in again.' : 'Sign in required.');
        const user = q.userById.get(a.user_id);
        if(!user || user.disabled) fail(401, 'This account is disabled.');
        // at most once a minute, so reads don't write every time
        if(!a.last_used_at || now() - a.last_used_at > 60e3) q.touchAccessToken.run(now(), hash);
        return {user, tokenHash: hash, access: {id: a.id, scope: a.scope}};
    }

    // an access token reaches only TOKEN_ROUTES; 'plan' includes 'read'
    function allowToken(access, key) {
        if(TOKEN_ROUTES.read.has(key) || TOKEN_ROUTES.comment.has(key)) return;
        if(access.scope === 'plan' && TOKEN_ROUTES.plan.has(key)) return;
        fail(403, access.scope === 'plan' || !TOKEN_ROUTES.plan.has(key)
            ? 'AI access can only read your training and change your plan.'
            : 'This AI access can only read. Create one that may change your plan.');
    }

    function publicToken(t) {
        return {id: t.id, name: t.name, scope: t.scope, createdAt: t.created_at, lastUsedAt: t.last_used_at ?? null};
    }

    function requireAdmin(user) {
        if(user.role !== 'admin') fail(403, 'Only an admin can do that.');
    }

    function clientIp(req) {
        const xff = String(req.headers['x-forwarded-for'] ?? '');
        const parts = xff.split(',').map(s => s.trim()).filter(Boolean);
        return parts.at(-1) || String(req.socket.remoteAddress ?? '');
    }

    function clientKey(req, username) {
        return `${clientIp(req)}|${String(username).toLowerCase()}`;
    }

    // failed sign-ins per address and per address + username, in the
    // database so a restart doesn't wipe them; older than the window: gone
    function checkRate(key, max, req, username) {
        const entry = q.failGet.get(key);
        if(!entry) return;
        if(now() - entry.since > LOGIN_WINDOW_MS) { q.failDelete.run(key); return; }
        if(entry.count >= max) {
            log.warn(`soigneur: sign-in blocked user=${logSafe(username)} ip=${clientIp(req)}`);
            fail(429, 'Too many failed sign-ins. Wait 10 minutes and try again.');
        }
    }

    function noteFail(key) {
        const t = now();
        q.failPrune.run(t - LOGIN_WINDOW_MS);
        if(q.failCount.get().n >= MAX_RATE_ENTRIES * 10) q.failTrim.run(MAX_RATE_ENTRIES);
        q.failNote.run(key, t);
    }

    const logSafe = v => String(v ?? '').replace(/[^\w.@-]/g, '?').slice(0, 64);

    function checkLoginRate(req, username) {
        checkRate(`ip:${clientIp(req)}`, LOGIN_IP_MAX_FAILS, req, username);
        checkRate(`user:${clientKey(req, username)}`, LOGIN_MAX_FAILS, req, username);
        checkRate(`name:${String(username ?? '').toLowerCase()}`, LOGIN_NAME_MAX_FAILS, req, username);
    }

    // a new row past the account's limit is refused (changing a row it has is fine)
    function checkQuota(table, userCol, idCol, userId, id, max, what, extra = '') {
        const n = db.prepare(`SELECT COUNT(*) AS n FROM ${table} WHERE ${userCol} = ? ${extra}`).get(userId).n;
        if(n < max) return;
        if(id !== undefined && db.prepare(`SELECT 1 FROM ${table} WHERE ${userCol} = ? AND ${idCol} = ? ${extra}`).get(userId, id)) return;
        fail(413, `This account has reached the limit of ${max} ${what} on this server.`, 'quota');
    }

    // one line per failed sign-in for fail2ban and the like:
    //   soigneur: sign-in failed user=<name> ip=<address>
    function noteLoginFail(req, username) {
        log.warn(`soigneur: sign-in failed user=${logSafe(username)} ip=${clientIp(req)}`);
        noteFail(`ip:${clientIp(req)}`);
        noteFail(`user:${clientKey(req, username)}`);
        noteFail(`name:${String(username ?? '').toLowerCase()}`);
    }

    // keeps at least one enabled admin
    function guardLastAdmin(target, change) {
        if(target.role !== 'admin' || target.disabled) return;
        const losesAdmin = change.delete || change.disabled === true || (change.role && change.role !== 'admin');
        if(losesAdmin && q.adminCount.get().n <= 1) fail(409, 'Keep at least one admin.');
    }

    // routes: [method, regex, handler(ctx)]
    const routes = [];
    const route = (method, path, handler, opts = {}) => {
        const re = new RegExp('^' + path.replace(/:(\w+)/g, '(?<$1>[^/]+)') + '$');
        routes.push({method, re, handler, opts, key: `${method} ${path}`});
    };

    route('GET', '/api/health', () => ({ok: true}));

    route('GET', '/api/setup', () => ({needsSetup: setupNeeded(), signup: allowSignup || setupNeeded(), ...(setupNeeded() && setupCode ? {setupCode: true} : {})}));

    // first user becomes admin; later self sign-up only when ALLOW_SIGNUP is on
    route('POST', '/api/auth/register', async ({body, req}) => {
        const first = setupNeeded();
        if(!first && !allowSignup) fail(403, 'Sign-up is closed. Ask an admin to create your account.');
        // the first account (the admin) only with the code from the server's .env, when one is set
        if(first && setupCode) {
            checkLoginRate(req, 'setup');
            const given = sha256(String(body.setupCode ?? '').trim()), want = sha256(setupCode);
            if(!crypto.timingSafeEqual(Buffer.from(given), Buffer.from(want))) {
                noteLoginFail(req, 'setup');
                fail(403, 'Enter the setup code from the server\'s .env (SETUP_CODE).', 'setup-code');
            }
        }
        const user = await createUser({
            ...body,
            check: () => {
                const isFirst = setupNeeded();
                if(!isFirst && !allowSignup) fail(403, 'Sign-up is closed. Ask an admin to create your account.');
                return isFirst ? 'admin' : 'rider';
            },
        });
        return {status: 201, body: {token: issueSession(user, req), user: me(user)}};
    });

    route('POST', '/api/auth/login', async ({body, req}) => {
        checkLoginRate(req, body.username);
        const user = typeof body.username === 'string' ? q.userByName.get(body.username.toLowerCase()) : undefined;
        // always run scrypt to prevent timing-based username enumeration
        const matched = await verifyPasswordAsync(String(body.password ?? ''), user ? user.password_hash : DUMMY_HASH);
        if(!user || !matched) {
            noteLoginFail(req, body.username);
            fail(401, 'Wrong username or password.');
        }
        const authCheck = inImmediateTx(() => {
            const current = q.userById.get(user.id);
            if(!current || current.disabled) return {status: 403, message: 'This account is disabled.'};
            if(current.totp_secret) {
                const code = String(body.code ?? '').trim();
                if(!code) return {status: 401, message: 'Enter the 6-digit code from your authenticator app, or a backup code.', reason: 'two-factor'};
                if(!secondFactor(current, code)) return {status: 401, message: 'That code is wrong or was already used.', reason: 'two-factor', failed: true};
            }
            return {ok: true, user: current};
        });
        if(!authCheck.ok) {
            if(authCheck.failed) noteLoginFail(req, body.username);
            fail(authCheck.status, authCheck.message, authCheck.reason);
        }
        q.failDelete.run(`user:${clientKey(req, body.username)}`);
        q.purgeSessions.run(now());
        return {token: issueSession(authCheck.user, req), user: me(authCheck.user)};
    });

    route('POST', '/api/auth/logout', ({auth}) => {
        q.deleteSession.run(auth.tokenHash);
        return {ok: true};
    }, {auth: true});

    route('GET', '/api/me', ({auth}) => ({user: me(auth.user)}), {auth: true});

    route('PATCH', '/api/me', async ({auth, body}) => {
        const u = auth.user;
        const displayName = validDisplayName(body.displayName, u.display_name);
        let hash = u.password_hash;
        if(body.newPassword !== undefined) {
            if(!await verifyPasswordAsync(String(body.currentPassword ?? ''), u.password_hash)) fail(403, 'Current password is wrong.');
            hash = await hashPasswordAsync(validPassword(body.newPassword, u.username));
            q.deleteOtherSessions.run(u.id, auth.tokenHash);
        }
        db.prepare('UPDATE users SET display_name = ?, password_hash = ?, updated_at = ? WHERE id = ?')
          .run(displayName, hash, now(), u.id);
        return {user: me(q.userById.get(u.id))};
    }, {auth: true});

    // two-step sign-in: set up (a secret for the authenticator app), switch
    // on with a first code (backup codes shown once), switch off with the password
    route('GET', '/api/me/2fa', ({auth}) => ({
        enabled: !!auth.user.totp_secret,
        required: twoFactorRequired(auth.user),
        backupCodesLeft: auth.user.totp_secret ? JSON.parse(auth.user.backup_codes ?? '[]').length : 0,
    }), {auth: true});

    route('POST', '/api/me/2fa/setup', ({auth}) => {
        if(auth.user.totp_secret) fail(409, 'Two-step sign-in is already on.');
        const secret = totp.newSecret();
        q.setTotpPending.run(sealJson({secret}), auth.user.id);
        return {secret: secret.replace(/(.{4})/g, '$1 ').trim(), uri: totp.otpauthUri(secret, auth.user.username)};
    }, {auth: true});

    route('POST', '/api/me/2fa/enable', ({auth, body}) => {
        const u = auth.user;
        if(u.totp_secret) fail(409, 'Two-step sign-in is already on.');
        if(!u.totp_pending) fail(409, 'Start the set-up first.');
        const {secret} = openJson(u.totp_pending);
        const step = totp.verify(secret, body.code);
        if(step === null) fail(400, 'That code is wrong. Check that the time on your phone is set automatically.', 'two-factor');
        const codes = totp.newBackupCodes();
        q.setTotp.run(sealJson({secret}), null, step, JSON.stringify(codes.map(totp.hashBackup)), u.id);
        q.deleteOtherSessions.run(u.id, auth.tokenHash);
        return {enabled: true, backupCodes: codes};
    }, {auth: true});

    route('POST', '/api/me/2fa/disable', async ({auth, body}) => {
        const u = auth.user;
        if(!u.totp_secret) return {enabled: false};
        if(twoFactorRequired(u)) fail(409, 'This server requires two-step sign-in for your account.');
        if(!await verifyPasswordAsync(String(body.password ?? ''), u.password_hash)) fail(403, 'The password is wrong.');
        q.setTotp.run(null, null, null, null, u.id);
        return {enabled: false};
    }, {auth: true});

    // AI access: named tokens for an MCP server or another tool, shown once
    route('GET', '/api/me/tokens', ({auth}) =>
        ({tokens: q.accessTokens.all(auth.user.id).map(publicToken)}), {auth: true});

    route('POST', '/api/me/tokens', ({auth, body}) => {
        const name = typeof body.name === 'string' ? body.name.trim().slice(0, 60) : '';
        if(!name) fail(400, 'Give it a name, for example "Claude Code on my PC".');
        if(body.scope !== 'read' && body.scope !== 'plan') fail(400, "Expected scope 'read' or 'plan'.");
        if(q.accessTokenCount.get(auth.user.id).n >= MAX_ACCESS_TOKENS) fail(409, `At most ${MAX_ACCESS_TOKENS} AI accesses. Remove one first.`);
        const token = 'sst_' + crypto.randomBytes(32).toString('base64url');
        const id = newId();
        const t = now();
        q.insertAccessToken.run(sha256(token), id, auth.user.id, name, body.scope, t);
        return {status: 201, body: {token, access: publicToken({id, name, scope: body.scope, created_at: t})}};
    }, {auth: true});

    route('DELETE', '/api/me/tokens/:id', ({auth, params}) => {
        q.deleteAccessToken.run(auth.user.id, validId(params.id));
        return {ok: true};
    }, {auth: true});

    // sharing: `given` are the accounts this athlete shares with, `received`
    // the athletes who share with this account (pending until accepted)
    route('GET', '/api/me/shares', ({auth}) => ({
        given: q.sharesGiven.all(auth.user.id).map(s => publicShare(s, 'coach')),
        received: q.sharesReceived.all(auth.user.id).map(s => publicShare(s, 'athlete')),
    }), {auth: true});

    route('POST', '/api/me/shares', ({auth, body}) => {
        if(auth.access) fail(403, 'AI access can\'t share your training.');
        const coach = typeof body.username === 'string' ? q.userByName.get(body.username.trim().toLowerCase()) : null;
        if(!coach || coach.disabled) fail(404, 'No account with that username.');
        if(coach.id === auth.user.id) fail(400, 'You can\'t share with yourself.');
        if(q.sharePair.get(auth.user.id, coach.id)) fail(409, 'You already share with that account.');
        if(q.shareCount.get(auth.user.id).n >= MAX_SHARES) fail(400, `At most ${MAX_SHARES} shares.`);
        const t = now();
        const id = newId();
        q.insertShare.run(id, auth.user.id, coach.id, flag(body.health, 'health') ?? 0, flag(body.plan, 'plan') ?? 0,
                          flag(body.comment, 'comment') ?? 0, t, t);
        const s = q.sharesGiven.all(auth.user.id).find(x => x.id === id);
        return {status: 201, body: {share: publicShare(s, 'coach')}};
    }, {auth: true});

    // the athlete changes what they share
    route('PATCH', '/api/me/shares/:id', ({auth, body, params}) => {
        if(auth.access) fail(403, 'AI access can\'t change sharing.');
        const s = q.shareById.get(validId(params.id));
        if(!s || s.athlete_id !== auth.user.id) fail(404, 'Not found.');
        q.updateSharePerms.run(flag(body.health, 'health') ?? s.health, flag(body.plan, 'plan') ?? s.plan,
                               flag(body.comment, 'comment') ?? s.comment, now(), s.id);
        return {share: publicShare(q.sharesGiven.all(auth.user.id).find(x => x.id === s.id), 'coach')};
    }, {auth: true});

    // the other account accepts an invite
    route('POST', '/api/me/shares/:id/accept', ({auth, params}) => {
        if(auth.access) fail(403, 'AI access can\'t accept shares.');
        const s = q.shareById.get(validId(params.id));
        if(!s || s.coach_id !== auth.user.id) fail(404, 'Not found.');
        const athlete = q.userById.get(s.athlete_id);
        if(!athlete || athlete.disabled) fail(404, 'Not found.');
        q.acceptShare.run(now(), s.id);
        return {share: publicShare(q.sharesReceived.all(auth.user.id).find(x => x.id === s.id), 'athlete')};
    }, {auth: true});

    // either side ends it: the athlete revokes, the other declines or leaves
    route('DELETE', '/api/me/shares/:id', ({auth, params}) => {
        if(auth.access) fail(403, 'AI access can\'t change sharing.');
        const s = q.shareById.get(validId(params.id));
        if(!s || (s.athlete_id !== auth.user.id && s.coach_id !== auth.user.id)) fail(404, 'Not found.');
        q.deleteShare.run(s.id);
        return {ok: true};
    }, {auth: true});

    // comments on the athlete's days (their own, or under a share with the
    // comment permission); one thread per day, a ride's comments (its
    // analysis, by the athlete, a coach or an AI) also carry the ride
    function publicComment(c, viewer) {
        const role = c.source === 'ai' ? 'ai' : c.author_id === c.athlete_id ? 'athlete' : 'coach';
        return {id: c.id, day: c.day, rideId: c.ride_id ?? null, text: c.text, createdAt: c.created_at,
                author: {id: c.author_id, name: c.author_name}, role,
                mine: c.author_id === viewer.id && (c.source === 'ai') === !!viewer.ai};
    }

    const viewerOf = auth => (auth.access ? {...auth.user, ai: true} : (auth.coach ?? auth.user));

    route('GET', '/api/me/comments', ({auth, url}) => {
        const viewer = viewerOf(auth);
        const ride = url.searchParams.get('ride');
        if(ride !== null) return {comments: q.rideComments.all(auth.user.id, validId(ride)).map(c => publicComment(c, viewer))};
        const from = url.searchParams.get('from') ?? '0000-00-00';
        const to = url.searchParams.get('to') ?? '9999-99-99';
        return {comments: q.comments.all(auth.user.id, from, to).map(c => publicComment(c, viewer))};
    }, {auth: true});

    route('POST', '/api/me/comments', ({auth, body}) => {
        if(!validPlanDay(body.day)) fail(400, 'Expected a YYYY-MM-DD day.');
        const rideId = body.rideId === undefined || body.rideId === null ? null : validId(body.rideId);
        if(auth.access && !rideId) fail(403, 'AI access writes its analysis on a ride: send rideId.');
        // an analysis runs longer than a remark
        const max = rideId ? MAX_RIDE_COMMENT_LEN : MAX_COMMENT_LEN;
        const text = typeof body.text === 'string' ? body.text.trim() : '';
        if(!text || text.length > max) fail(400, `A comment is 1 to ${max} characters.`);
        if(q.commentCount.get(auth.user.id, body.day).n >= 200) fail(400, 'Too many comments on that day.');
        checkQuota('comments', 'athlete_id', 'id', auth.user.id, undefined, quota.comments, 'comments');
        const author = viewerOf(auth);
        const source = auth.access ? 'ai' : null;
        const id = newId();
        const t = now();
        q.insertComment.run(id, auth.user.id, body.day, author.id, text, t, rideId, source);
        // writing in a thread means you've read it (an AI's note is news to its rider)
        if(!source) q.markRead.run(author.id, auth.user.id, t);
        return {status: 201, body: {comment: publicComment({id, athlete_id: auth.user.id, day: body.day, ride_id: rideId, source, text,
                                                            created_at: t, author_id: author.id, author_name: author.display_name}, author)}};
    }, {auth: true});

    route('DELETE', '/api/me/comments/:id', ({auth, params}) => {
        if(auth.access) fail(403, 'AI access can\'t delete comments.');
        const c = q.comment.get(validId(params.id));
        const viewer = auth.coach ?? auth.user;
        // your own comments (an AI's notes on your rides are written as you)
        if(!c || c.athlete_id !== auth.user.id || c.author_id !== viewer.id) fail(404, 'Not found.');
        q.deleteComment.run(c.id);
        return {ok: true};
    }, {auth: true});

    // new comments by others: on your own days, and on the days of athletes
    // you may comment for; `read` marks one athlete's (or your own) as read
    route('GET', '/api/me/comments/unread', ({auth}) => {
        if(auth.access || auth.coach) fail(403, 'Only for your own account.');
        const id = auth.user.id;
        return {unread: q.unread.all(id, id, id, id).map(r => ({athleteId: r.athlete_id, count: r.n,
                                                             authors: String(r.authors ?? '').split(',').filter(Boolean)}))};
    }, {auth: true});

    route('POST', '/api/me/comments/read', ({auth, body}) => {
        if(auth.access || auth.coach) fail(403, 'Only for your own account.');
        const athleteId = typeof body.athleteId === 'string' ? body.athleteId : auth.user.id;
        if(athleteId !== auth.user.id) {
            const s = q.sharePair.get(athleteId, auth.user.id);
            if(!s || s.status !== 'active') fail(404, 'Not found.');
        }
        q.markRead.run(auth.user.id, athleteId, now());
        return {ok: true};
    }, {auth: true});

    // profile: FTP, weight, W', settings. Last write wins.
    route('GET', '/api/me/profile', ({auth}) => {
        const row = q.profile.get(auth.user.id);
        return row ? {data: JSON.parse(row.data), updatedAt: row.updated_at} : {data: null, updatedAt: 0};
    }, {auth: true});

    route('PUT', '/api/me/profile', ({auth, body}) => {
        if(typeof body.data !== 'object' || body.data === null || Array.isArray(body.data)) fail(400, 'Expected {data: {...}}.');
        if('palette' in body.data && body.data.palette !== null &&
           (typeof body.data.palette !== 'string' || !/^[a-z0-9-]{1,32}$/.test(body.data.palette))) {
            fail(400, 'Invalid palette.');
        }
        if('avatar' in body.data && body.data.avatar !== null &&
           (typeof body.data.avatar !== 'string' || body.data.avatar.length > MAX_AVATAR_LEN || !AVATAR_RE.test(body.data.avatar))) {
            fail(400, 'Invalid avatar.');
        }
        const prevRow = q.profile.get(auth.user.id);
        const prev = prevRow ? JSON.parse(prevRow.data) : {};
        const merged = {...prev, ...body.data};
        const t = now();
        q.upsertProfile.run(auth.user.id, JSON.stringify(merged), t);
        return {updatedAt: t};
    }, {auth: true});

    // workouts: incremental sync with ?since=<updatedAt>
    route('GET', '/api/me/workouts', ({auth, url}) => {
        const since = Number(url.searchParams.get('since') ?? 0) || 0;
        const rows = q.workouts.all(auth.user.id, since);
        return {
            workouts: rows.map(r => ({id: r.id, deleted: !!r.deleted, updatedAt: r.updated_at,
                                      data: r.deleted ? null : JSON.parse(r.data)})),
            now: now(),
        };
    }, {auth: true});

    route('PUT', '/api/me/workouts/:id', ({auth, body, params}) => {
        const id = validId(params.id);
        if(typeof body.data !== 'object' || body.data === null || Array.isArray(body.data)) fail(400, 'Expected {data: {...}}.');
        checkQuota('workouts', 'user_id', 'id', auth.user.id, id, quota.workouts, 'workouts', 'AND deleted = 0');
        const t = now();
        q.upsertWorkout.run(auth.user.id, id, JSON.stringify(body.data), t);
        return {updatedAt: t};
    }, {auth: true});

    route('DELETE', '/api/me/workouts/:id', ({auth, params}) => {
        q.deleteWorkout.run(now(), auth.user.id, validId(params.id));
        return {ok: true};
    }, {auth: true});

    // training plan: incremental sync with ?since=<updatedAt>, like workouts
    route('GET', '/api/me/plan', ({auth, url}) => {
        const since = Number(url.searchParams.get('since') ?? 0) || 0;
        const rows = q.plan.all(auth.user.id, since);
        return {
            entries: rows.map(r => ({id: r.id, deleted: !!r.deleted, updatedAt: r.updated_at,
                                     data: r.deleted ? null : JSON.parse(r.data)})),
            now: now(),
        };
    }, {auth: true});

    function validPlanDay(day) {
        if(typeof day !== 'string' || !/^\d{4}-\d{2}-\d{2}$/.test(day)) return false;
        const dt = new Date(`${day}T00:00:00Z`);
        return Number.isFinite(dt.getTime()) && dt.toISOString().slice(0, 10) === day;
    }

    function validGoalEvent(ev) {
        if(!ev || typeof ev !== 'object' || Array.isArray(ev)) fail(400, 'Expected event object.');
        const name = typeof ev.name === 'string' ? ev.name.trim() : '';
        if(!name || name.length > 120) fail(400, 'Goal event name must be 1 to 120 characters.');
        const priority = typeof ev.priority === 'string' ? ev.priority.trim().toUpperCase() : '';
        if(priority !== 'A' && priority !== 'B' && priority !== 'C') {
            fail(400, "Goal event priority must be 'A', 'B' or 'C'.");
        }
        let eventType = null;
        if(ev.eventType !== undefined && ev.eventType !== null && ev.eventType !== '') {
            if(typeof ev.eventType !== 'string' || ev.eventType.trim().length > 40) {
                fail(400, 'Event type must be at most 40 characters.');
            }
            eventType = ev.eventType.trim() || null;
        }
        let targetDurationS = null;
        if(ev.targetDurationS !== undefined && ev.targetDurationS !== null && ev.targetDurationS !== '') {
            const d = Number(ev.targetDurationS);
            if(!Number.isFinite(d) || d <= 0 || d > 7 * 86400) {
                fail(400, 'Target duration must be between 1 and 604800 seconds.');
            }
            targetDurationS = Math.round(d);
        }
        let targetTss = null;
        if(ev.targetTss !== undefined && ev.targetTss !== null && ev.targetTss !== '') {
            const tss = Number(ev.targetTss);
            if(!Number.isFinite(tss) || tss <= 0 || tss > 2000) {
                fail(400, 'Target TSS must be between 1 and 2000.');
            }
            targetTss = Math.round(tss);
        }
        let notes = null;
        if(ev.notes !== undefined && ev.notes !== null && ev.notes !== '') {
            if(typeof ev.notes !== 'string' || ev.notes.trim().length > 500) {
                fail(400, 'Notes must be at most 500 characters.');
            }
            notes = ev.notes.trim() || null;
        }
        return {name, priority, eventType, targetDurationS, targetTss, notes};
    }

    // `by`: the coach planning for this athlete, if any
    function sanitizePlanData(userId, id, raw, by = null) {
        const data = {...raw};
        // who planned it is set here, never by the client
        delete data.plannedBy;
        if(by) data.plannedBy = {id: by.id, name: by.display_name};
        // server-owned intervals.icu sync metadata cannot be forged by clients
        delete data.intervalsEventId;
        delete data.intervalsUpdated;
        delete data.intervalsSyncedAt;
        if(data.kind === 'event' || data.event !== undefined) {
            if(!validPlanDay(data.day)) fail(400, 'Goal event requires a valid YYYY-MM-DD day.');
            const event = validGoalEvent(data.event);
            data.kind = 'event';
            data.event = event;
            data.name = event.name;
            data.workout = null;
            data.zwo = null;
            data.rideId = null;
            return data;
        }
        const prev = q.planData.get(userId, id);
        if(prev && !prev.deleted) {
            const old = JSON.parse(prev.data);
            for(const k of ['intervalsEventId', 'intervalsUpdated', 'intervalsSyncedAt']) {
                if(k in old) data[k] = old[k];
            }
            if(!('origin' in data) && 'origin' in old) data.origin = old.origin;
            if(!by && old.plannedBy) data.plannedBy = old.plannedBy;
        }
        return data;
    }

    route('PUT', '/api/me/plan/:id', ({auth, body, params}) => {
        const id = validId(params.id);
        if(typeof body.data !== 'object' || body.data === null || Array.isArray(body.data)) fail(400, 'Expected {data: {...}}.');
        checkQuota('plan', 'user_id', 'id', auth.user.id, id, quota.plan, 'plan entries', 'AND deleted = 0');
        const data = sanitizePlanData(auth.user.id, id, body.data, auth.coach);
        const t = now();
        q.upsertPlan.run(auth.user.id, id, JSON.stringify(data), t);
        return {updatedAt: t};
    }, {auth: true});

    route('POST', '/api/me/plan/batch', ({auth, body}) => {
        const remove = Array.isArray(body.remove) ? body.remove : [];
        const put = Array.isArray(body.put) ? body.put : [];
        if(remove.length + put.length > 400) fail(400, 'Batch too large.');
        for(const id of remove) validId(id);
        for(const item of put) {
            validId(item?.id);
            if(typeof item?.data !== 'object' || item.data === null || Array.isArray(item.data)) fail(400, 'Expected {put: [{id, data: {...}}]}.');
        }
        const have = db.prepare('SELECT COUNT(*) AS n FROM plan WHERE user_id = ? AND deleted = 0').get(auth.user.id).n;
        const known = db.prepare('SELECT 1 FROM plan WHERE user_id = ? AND id = ? AND deleted = 0');
        const added = put.filter(item => !known.get(auth.user.id, item.id)).length;
        if(added && have + added > quota.plan) fail(413, `This account has reached the limit of ${quota.plan} plan entries on this server.`, 'quota');
        const t = now();
        db.exec('BEGIN IMMEDIATE');
        try {
            for(const id of remove) q.deletePlan.run(t, auth.user.id, id);
            for(const item of put) {
                const data = sanitizePlanData(auth.user.id, item.id, item.data, auth.coach);
                q.upsertPlan.run(auth.user.id, item.id, JSON.stringify(data), t);
            }
            db.exec('COMMIT');
        } catch(e) {
            db.exec('ROLLBACK');
            throw e;
        }
        return {ok: true, updatedAt: t};
    }, {auth: true});

    route('DELETE', '/api/me/plan/:id', ({auth, params}) => {
        q.deletePlan.run(now(), auth.user.id, validId(params.id));
        return {ok: true};
    }, {auth: true});

    // how hard a workout felt (1–10): its load when it has no power or heart rate
    route('GET', '/api/me/ride-ratings', ({auth}) =>
        ({ratings: Object.fromEntries(q.ratings.all(auth.user.id).map(r => [r.ride_id, r.rpe]))}), {auth: true});

    route('PUT', '/api/me/ride-ratings/:id', ({auth, body, params}) => {
        const id = validId(params.id);
        if(!Number.isInteger(body?.rpe) || body.rpe < 1 || body.rpe > 10) fail(400, 'Expected {rpe: 1 to 10}.');
        checkQuota('ride_ratings', 'user_id', 'ride_id', auth.user.id, id, quota.ratings, 'ride ratings');
        q.rate.run(auth.user.id, id, body.rpe, now());
        return {ok: true};
    }, {auth: true});

    route('DELETE', '/api/me/ride-ratings/:id', ({auth, params}) => {
        q.unrate.run(auth.user.id, validId(params.id));
        return {ok: true};
    }, {auth: true});

    // the intervals the rider chose for a ride or run: how they're found
    // (laps, found, every km or mile, none) or marked by hand (seconds on its time line)
    route('GET', '/api/me/ride-intervals', ({auth}) =>
        ({choices: Object.fromEntries(q.intervalChoices.all(auth.user.id).map(r => [r.ride_id, JSON.parse(r.data)]))}), {auth: true});

    route('PUT', '/api/me/ride-intervals/:id', ({auth, body, params}) => {
        const id = validId(params.id);
        const choice = validIntervalChoice(body);
        checkQuota('ride_intervals', 'user_id', 'ride_id', auth.user.id, id, quota.hidden, 'interval choices');
        q.setIntervals.run(auth.user.id, id, JSON.stringify(choice), now());
        return {ok: true};
    }, {auth: true});

    route('DELETE', '/api/me/ride-intervals/:id', ({auth, params}) => {
        q.dropIntervals.run(auth.user.id, validId(params.id));
        return {ok: true};
    }, {auth: true});

    // rides the rider hid on the Training page (duplicates the matching missed)
    route('GET', '/api/me/hidden-rides', ({auth}) =>
        ({ids: q.hiddenRides.all(auth.user.id).map(r => r.ride_id)}), {auth: true});

    route('PUT', '/api/me/hidden-rides/:id', ({auth, params}) => {
        const id = validId(params.id);
        checkQuota('hidden_rides', 'user_id', 'ride_id', auth.user.id, id, quota.hidden, 'hidden rides');
        q.hideRide.run(auth.user.id, id);
        return {ok: true};
    }, {auth: true});

    route('DELETE', '/api/me/hidden-rides/:id', ({auth, params}) => {
        q.showRide.run(auth.user.id, validId(params.id));
        return {ok: true};
    }, {auth: true});

    // a ride summary for the Training page, added to a ride saved earlier
    route('PATCH', '/api/me/activities/:id/summary', ({auth, body, params}) => {
        const id = validId(params.id);
        if(typeof body.training !== 'object' || body.training === null || Array.isArray(body.training)) {
            fail(400, 'Expected {training: {...}}.');
        }
        const row = q.activitySummary.get(auth.user.id, id);
        if(!row) fail(404, 'Ride not found.');
        const summary = {...JSON.parse(row.summary), training: body.training};
        q.updateActivitySummary.run(JSON.stringify(summary), auth.user.id, id);
        return {ok: true};
    }, {auth: true});

    // rides: .fit file + summary, kept forever (not limited to 7)
    route('GET', '/api/me/activities', ({auth}) => ({
        activities: q.activities.all(auth.user.id).map(r => ({
            ...JSON.parse(r.summary), id: r.id, createdAt: r.created_at, bytes: r.bytes,
            uploads: connections.uploadsFor(auth.user.id, r.id),
        })),
    }), {auth: true});

    route('POST', '/api/me/activities', ({auth, body}) => {
        const id = validId(String(body.id ?? ''));
        if(typeof body.fit !== 'string' || body.fit.length === 0) fail(400, 'Missing .fit data.');
        const fit = Buffer.from(body.fit, 'base64');
        if(fit.length < 14 || fit.toString('ascii', 8, 12) !== '.FIT') fail(400, 'That is not a .fit file.');
        const stored = db.prepare('SELECT COALESCE(SUM(length(fit)), 0) AS b FROM activities WHERE user_id = ?').get(auth.user.id).b;
        if(stored + fit.length > quota.rideBytes) fail(413, 'This account has reached its storage limit for rides on this server.', 'quota');
        const summary = typeof body.summary === 'object' && body.summary !== null ? body.summary : {};
        const rawDur = Number(summary.duration);
        const keep = {
            name: String(summary.name ?? 'Ride').slice(0, 200),
            timestamp: Number.isFinite(Number(summary.timestamp)) ? Number(summary.timestamp) : now(),
            duration: Number.isFinite(rawDur) ? Math.min(7 * 86400, Math.max(0, Math.round(rawDur))) : 0,
            stats: typeof summary.stats === 'object' && summary.stats !== null && !Array.isArray(summary.stats) ? summary.stats : undefined,
            ...(typeof summary.workoutId === 'string' ? {workoutId: summary.workoutId.slice(0, 128)} : {}),
            ...(typeof summary.training === 'object' && summary.training !== null && !Array.isArray(summary.training) ? {training: summary.training} : {}),
        };
        const inserted = q.insertActivity.run(auth.user.id, id, JSON.stringify(keep), fit, now());
        if(inserted.changes > 0) connections.onRideSaved(auth.user.id, id);
        return {status: 201, body: {id}};
    }, {auth: true, limit: MAX_RIDE_BYTES});

    route('GET', '/api/me/activities/:id/fit', ({auth, params}) => {
        const row = q.activity.get(auth.user.id, validId(params.id));
        if(!row) fail(404, 'Ride not found.');
        const s = JSON.parse(row.summary);
        const dt = new Date(s.timestamp);
        const day = Number.isFinite(dt.getTime()) ? dt.toISOString().slice(0, 10) : 'unknown';
        return {raw: Buffer.from(row.fit), headers: {
            'Content-Disposition': `attachment; filename="ride-${day}.fit"`,
        }};
    }, {auth: true});

    route('DELETE', '/api/me/activities/:id', ({auth, params}) => {
        q.deleteActivity.run(auth.user.id, validId(params.id));
        return {ok: true};
    }, {auth: true});

    const rideFiles = createRideFiles({
        db, garmin: garminSync, intervals: intervalsSync, ...(options.rideFiles ?? {}),
        ownFit: (userId, id) => q.activity.get(userId, id)?.fit ?? null,
    });
    garminSync.setRideFiles(rideFiles);
    intervalsSync.setRideFiles(rideFiles);
    garminSync.setOnDisconnect((userId, service) => rideFiles.forget(userId, service));
    connections.setOnRemove((userId, service) => rideFiles.forget(userId, service));
    rideFiles.routes(route, {validId});
    garminSync.routes(route, {fail, validId}); // before the generic /api/me/connections/:service routes
    connections.routes(route, {validId});
    intervalsSync.routes(route, {fail, validId});

    // --- user management (admin) ---

    route('GET', '/api/users', ({auth}) => {
        requireAdmin(auth.user);
        return {users: q.users.all().map(publicUser), signup: allowSignup};
    }, {auth: true});

    route('POST', '/api/users', async ({auth, body}) => {
        requireAdmin(auth.user);
        const user = await createUser({...body, role: roleOf(body.role)});
        return {status: 201, body: {user: publicUser(user)}};
    }, {auth: true});

    route('PATCH', '/api/users/:id', async ({auth, body, params}) => {
        requireAdmin(auth.user);
        const target = q.userById.get(params.id);
        if(!target) fail(404, 'User not found.');
        const change = {
            role: body.role === undefined ? undefined : roleOf(body.role),
            disabled: body.disabled === undefined ? undefined : !!body.disabled,
        };
        guardLastAdmin(target, change);
        const role = change.role ?? target.role;
        const disabled = change.disabled === undefined ? target.disabled : (change.disabled ? 1 : 0);
        const displayName = validDisplayName(body.displayName, target.display_name);
        let hash = target.password_hash;
        if(body.password !== undefined) {
            hash = await hashPasswordAsync(validPassword(body.password, target.username));
        }
        db.prepare('UPDATE users SET role = ?, disabled = ?, display_name = ?, password_hash = ?, updated_at = ? WHERE id = ?')
          .run(role, disabled, displayName, hash, now(), target.id);
        // a rider who lost their phone and backup codes: two-step sign-in off, set up again
        if(body.resetTwoFactor === true) q.setTotp.run(null, null, null, null, target.id);
        if(body.password !== undefined || disabled || body.resetTwoFactor === true) q.deleteUserSessions.run(target.id);
        return {user: publicUser(q.userById.get(target.id))};
    }, {auth: true});

    route('DELETE', '/api/users/:id', ({auth, params}) => {
        requireAdmin(auth.user);
        const target = q.userById.get(params.id);
        if(!target) fail(404, 'User not found.');
        if(target.id === auth.user.id) fail(409, 'You cannot delete your own account here.');
        guardLastAdmin(target, {delete: true});
        q.deleteUser.run(target.id);
        return {ok: true};
    }, {auth: true});

    async function handle(req, res) {
        try {
            const url = new URL(req.url, 'http://localhost');
            const matches = routes.filter(r => r.re.test(url.pathname));
            if(matches.length === 0) fail(404, 'Not found.');
            const r = matches.find(r => r.method === req.method);
            if(!r) fail(405, 'Method not allowed.');
            const params = url.pathname.match(r.re).groups ?? {};
            try {
                for(const k in params) params[k] = decodeURIComponent(params[k]);
            } catch(e) {
                fail(400, 'Invalid URL encoding.');
            }

            // authenticate and check token scope before buffering request body
            const auth = r.opts.auth ? authenticate(req) : undefined;
            // where two-step sign-in is required, a session without it can only set it up
            const caller = auth && !auth.access ? (auth.coach ?? auth.user) : null;
            if(caller && twoFactorRequired(caller) && !caller.totp_secret && !TWO_FACTOR_SETUP_ROUTES.has(r.key)) {
                fail(403, 'This server requires two-step sign-in: set it up under Account first.', 'two-factor-setup');
            }
            if(auth?.share) allowShare(auth.share, r.key);
            else if(auth?.access) allowToken(auth.access, r.key);
            // a coach account analyses its athletes: it records no rides of its own
            if(auth && !auth.share && auth.user.role === 'coach' && RIDER_ONLY.has(r.key)) {
                fail(403, 'A coach account doesn\'t record rides or connect services; it follows its athletes.');
            }

            const hasBody = req.method === 'POST' || req.method === 'PUT' || req.method === 'PATCH';
            if(hasBody && !String(req.headers['content-type'] ?? '').toLowerCase().startsWith('application/json')) {
                fail(415, 'Send JSON.');
            }
            const body = hasBody ? await readBody(req, r.opts.limit ?? MAX_JSON_BYTES) : {};

            const out = await r.handler({req, url, params, body, auth});
            if(out && out.raw) return send(res, 200, out.raw, out.headers);
            if(out && out.redirect) {
                res.writeHead(302, {Location: out.redirect, 'Cache-Control': 'no-store'});
                return res.end();
            }
            if(out && out.status) return send(res, out.status, out.body);
            return send(res, 200, out);
        } catch(e) {
            if(e instanceof HttpError) return send(res, e.status, e.reason ? {error: e.message, reason: e.reason} : {error: e.message});
            console.error(e);
            return send(res, 500, {error: 'Server error.'});
        }
    }

    const server = http.createServer(handle);

    return {
        server, db, connections, intervalsSync, garminSync,
        close: () => { connections.close(); intervalsSync.close(); garminSync.close(); server.closeAllConnections(); server.close(); db.close(); },
    };
}

module.exports = { createApp, hashPassword, verifyPassword };
