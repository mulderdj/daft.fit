// @ts-check
//
// What the app tells the rider while it runs, from the events the source
// modules already send (they don't know about notifications):
//
//   circle     circles:changed / circles:mentioned  new posts, comments and kudos on the
//              rider's posts (or threads they are in), @mentions; never the rider's own
//   challenge  challenges:graded   a medal earned, a new personal best (segment, best effort)
//              challenges:changed and hourly: a joined challenge ending within 24 h
//   sync       connectors:imported, plan:matched, backup:written: one summary per run
//   workout    workoutReminder(day): today's planned workout, once, at the chosen time
//
// The pure parts (circleNews, newBests, endingSoon, reminderFor, syncSummary)
// are exported for tests; startNotifySources() wires them. notifySettled()
// tells the sync summary now and waits for what is being told (a background
// run, src/background/run.js, before the app goes back to sleep).
//
import { xf } from '../functions.js';
import { t } from '../i18n/index.js';
import { notify, notifySettings, notifyState, seen } from './index.js';
import { workoutSteps, plannedTss } from '../training/plan.js';
import { isGoalEvent } from '../training/season.js';
import { today as todayDay } from '../training/dates.js';
import { circlePostCoordinate } from '../daft-protocol/circles.js';

const HOUR = 3_600_000;
const DAY = 24 * HOUR;
// news older than this never notifies (the seen ledger is short)
const CIRCLE_WINDOW_S = 2 * 24 * 3600;
const SYNC_SETTLE_MS = 4000;

// ---------- circles ----------

/** @typedef {{id: string, type: 'post' | 'comment' | 'kudos', by: string, circle: string, at: number}} CircleNews */

/**
 * What others did in the rider's circles after `since` (seconds). Posts and
 * comments naming the rider are left out: they are told as mentions.
 * @param {{posts: any[], comments: Map<string, any[]>, reactions: Map<string, any[]>, isMine: (x: any) => boolean, since: number, mentionsMe?: (x: any) => boolean}} o
 * @returns {CircleNews[]}
 */
function circleNews({posts, comments, reactions, isMine, since, mentionsMe = () => false}) {
    /** @type {CircleNews[]} */
    const out = [];
    const coordOf = (/** @type {any} */ p) => { try { return circlePostCoordinate(p); } catch { return ''; } };
    const byCoord = new Map(posts.map(p => [coordOf(p), p]));
    // threads the rider is in: their own posts and posts they commented on
    const mine = new Set(posts.filter(isMine).map(coordOf));
    for(const [on, list] of comments) if(list.some(isMine)) mine.add(on);
    for(const p of posts) {
        if(isMine(p) || !(p.createdAt > since) || mentionsMe(p)) continue;
        out.push({id: `post:${p.eventId ?? coordOf(p)}`, type: 'post', by: p.by ?? '', circle: p.circle, at: p.createdAt});
    }
    for(const [on, list] of comments) {
        if(!mine.has(on)) continue;
        for(const c of list) {
            if(isMine(c) || !(c.createdAt > since) || !String(c.text ?? '').trim() || mentionsMe(c)) continue;
            out.push({id: `comment:${c.id}`, type: 'comment', by: c.by ?? '', circle: byCoord.get(on)?.circle ?? '', at: c.createdAt});
        }
    }
    for(const [on, list] of reactions) {
        const post = byCoord.get(on);
        if(!post || !isMine(post)) continue;
        for(const r of list) {
            if(isMine(r) || !(r.createdAt > since)) continue;
            out.push({id: `kudos:${on}:${r.author}:${r.createdAt}`, type: 'kudos', by: r.by ?? '', circle: post.circle, at: r.createdAt});
        }
    }
    return out.sort((a, b) => a.at - b.at);
}

/** One notice for some circle news (one item named, more summed up). @param {CircleNews[]} items @param {(id: string) => string} circleName */
function circleNotice(items, circleName) {
    if(items.length === 1) {
        const [x] = items;
        const name = x.by || t('beacon.someone');
        return {title: t(`notify.circle.${x.type}`, {name}), body: circleName(x.circle)};
    }
    return {title: t('notify.circle.many', {count: items.length}), body: [...new Set(items.map(x => circleName(x.circle)).filter(Boolean))].join(', ')};
}

// ---------- challenges ----------

/** Higher is better, except times. @param {any} c a challenge */
const lowerIsBetter = (c) => c?.spec?.block?.kind === 'segment' || (c?.spec?.block?.kind === 'best_effort' && c.spec.block.metric === 'run_distance_s');
/** Per-ride challenges have bests; totals, workouts and quests don't. @param {any} c */
const hasBests = (c) => c?.version === 2 && ['segment', 'best_effort'].includes(c?.spec?.block?.kind);

/**
 * New personal bests in a grading's progress, beside the bests kept before.
 * A challenge seen for the first time sets its best without a notice.
 * @param {Record<string, {value: number | null}>} progress
 * @param {Record<string, number>} bests
 * @param {(coordinate: string) => any} challengeOf
 * @returns {{bests: Record<string, number>, improved: Array<{coordinate: string, value: number, before: number}>}}
 */
function newBests(progress, bests, challengeOf) {
    const next = {...bests};
    const improved = [];
    for(const [coordinate, p] of Object.entries(progress ?? {})) {
        const c = challengeOf(coordinate);
        const v = p?.value;
        if(!hasBests(c) || typeof v !== 'number' || !Number.isFinite(v)) continue;
        const before = next[coordinate];
        if(typeof before !== 'number') { next[coordinate] = v; continue; }
        if(lowerIsBetter(c) ? v < before : v > before) {
            improved.push({coordinate, value: v, before});
            next[coordinate] = v;
        }
    }
    return {bests: next, improved};
}

/**
 * Joined challenges with dates that end within a day.
 * @param {Array<{challenge: any}>} joined @param {number} now
 * @returns {Array<{coordinate: string, title: string, to: string, endsAt: number}>}
 */
function endingSoon(joined, now) {
    const out = [];
    for(const {challenge: c} of joined ?? []) {
        const w = c?.spec?.window;
        if(w?.kind !== 'dates' || !w.to) continue;
        const endsAt = new Date(`${w.to}T23:59:59`).getTime();
        if(endsAt > now && endsAt - now <= DAY) out.push({coordinate: c.coordinate, title: c.rules?.title ?? '', to: w.to, endsAt});
    }
    return out;
}

// ---------- workout reminder ----------

/** '1 h 15 min' / '45 min' @param {number} s */
function durationText(s) {
    const m = Math.round(s / 60);
    return m >= 60 ? t('notify.workout.hours', {h: Math.floor(m / 60), m: String(m % 60).padStart(2, '0')}) : t('notify.workout.minutes', {m});
}

/**
 * The reminder for a day's planned workout, or null (nothing planned, or done).
 * @param {any[]} entries plan entries @param {string} day 'YYYY-MM-DD' @param {number} [ftp]
 * @returns {{id: string, title: string, body: string} | null}
 */
function reminderFor(entries, day, ftp = 250) {
    const e = (entries ?? []).find(x => x && !x.deleted && !isGoalEvent(x) && x.day === day && !x.rideId && (x.workout || x.name));
    if(!e) return null;
    const name = e.workout?.meta?.name || e.name || t('notify.workout.unnamed');
    const secs = e.workout ? workoutSteps(e.workout).reduce((a, s) => a + s.duration, 0) : 0;
    const tss = e.workout ? Math.round(plannedTss(e.workout, ftp)) : 0;
    const parts = [secs > 0 ? durationText(secs) : '', tss > 0 ? `${tss} TSS` : ''].filter(Boolean);
    return {id: `${day}:${e.id}`, title: t('notify.workout.title', {name}), body: parts.join(' · ')};
}

/**
 * Today's (or that day's) reminder from the rider's plan.
 * @param {string} [day] @param {{entries?: () => Promise<any[]>, ftp?: () => number}} [deps]
 */
async function workoutReminder(day = todayDay(), deps = {}) {
    const entries = deps.entries ?? (async () => (await import('../training/history.js')).history.planEntries());
    const ftp = deps.ftp ?? (() => 250);
    return reminderFor(await entries().catch(() => []), day, ftp());
}

/** Whether the reminder is due: past the time and not given today. @param {Date} now @param {string} at 'HH:MM' @param {string | undefined} lastDay */
function reminderDue(now, at, lastDay, day = todayDay()) {
    if(lastDay === day) return false;
    const [h, m] = at.split(':').map(Number);
    return now.getHours() * 60 + now.getMinutes() >= h * 60 + m;
}

/**
 * Tells today's planned workout once, when past the reminder time (the app
 * each minute, a background run). Whether it was due.
 * @param {{now?: () => number, entries?: () => Promise<any[]>, ftp?: () => number}} [deps]
 */
async function remindIfDue(deps = {}) {
    const s = notifySettings.get();
    const day = todayDay();
    if(!reminderDue(new Date((deps.now ?? Date.now)()), s.reminderAt, notifyState.get().reminderDay, day)) return false;
    notifyState.set({reminderDay: day});
    const r = await workoutReminder(day, {entries: deps.entries, ftp: deps.ftp});
    if(r) await notify({kind: 'workout', ...r, open: 'plan', tag: 'workout'});
    return true;
}

// ---------- sync ----------

/** @typedef {{rides: number, matched: string[], backup: boolean}} SyncRun */

/** The summary of a sync run, or null when nothing happened. @param {SyncRun} run */
function syncSummary(run) {
    const parts = [];
    if(run.rides > 0) parts.push(t('notify.sync.rides', {count: run.rides}));
    if(run.matched.length === 1) parts.push(t('notify.sync.matched', {name: run.matched[0]}));
    else if(run.matched.length > 1) parts.push(t('notify.sync.matchedMany', {count: run.matched.length}));
    if(run.backup) parts.push(t('notify.sync.backup'));
    if(!parts.length) return null;
    const open = run.rides > 0 ? 'feed' : run.matched.length ? 'plan' : 'settings/account';
    return {title: t('notify.sync.title'), body: parts.join(' · '), open};
}

// ---------- wiring ----------

let started = false;
/** @type {Set<Promise<any>>} what is being told now */
const pending = new Set();
/** @type {(() => void) | null} tells the waiting sync summary now */
let flushSync = null;
/** @param {Promise<any>} p */
function track(p) {
    pending.add(p);
    p.finally(() => pending.delete(p)).catch(() => {});
    return p;
}

/** The sync summary told now, and everything being told done. */
async function notifySettled() {
    flushSync?.();
    while(pending.size) await Promise.allSettled([...pending]);
}

/**
 * Subscribes the sources. deps: the backend and the clock, for tests.
 * @param {{backend?: () => Promise<any>, now?: () => number, ftp?: () => number, entries?: () => Promise<any[]>, refreshEveryMs?: number}} [deps]
 */
function startNotifySources(deps = {}) {
    if(started) return () => {};
    started = true;
    const now = deps.now ?? Date.now;
    const backend = deps.backend ?? (() => import('../daft-backend/index.js'));
    const abort = new AbortController();
    const signal = {signal: abort.signal};
    /** @type {any[]} */
    const timers = [];

    // circles: news since the last look (at most two days back); the first look only sets the mark
    async function scanCircles() {
        const {shareCircles, daftBackend} = await backend();
        const st = notifyState.get();
        const nowS = Math.floor(now() / 1000);
        if(typeof st.circleSince !== 'number') { notifyState.set({circleSince: nowS}); return; }
        const since = Math.max(st.circleSince, nowS - CIRCLE_WINDOW_S);
        const posts = [...(shareCircles.rides?.() ?? []), ...(shareCircles.notes?.() ?? [])];
        const all = circleNews({posts, comments: shareCircles.comments?.() ?? new Map(), reactions: shareCircles.reactions?.() ?? new Map(),
            isMine: (/** @type {any} */ x) => shareCircles.isMine(x), since, mentionsMe: mentionsOf(daftBackend)});
        const fresh = all.filter(x => seen.add(`circle:${x.id}`));
        notifyState.set({circleSince: Math.max(st.circleSince, ...all.map(x => x.at))});
        if(!fresh.length) return;
        const name = (/** @type {string} */ id) => shareCircles.get?.(id)?.name ?? '';
        await notify({kind: 'circle', ...circleNotice(fresh, name), open: 'circles', tag: 'circle'});
    }
    /** the rider named in a post or comment (told by circles:mentioned) @param {any} b */
    function mentionsOf(b) {
        let me = '';
        try { me = b?.identity?.ensureIdentity?.()?.pubkey ?? ''; } catch { /* no key open */ }
        return (/** @type {any} */ x) => !!me && Array.isArray(x?.mentions) && x.mentions.includes(me);
    }
    const circles = () => { track(scanCircles().catch(e => console.warn(':notify :circles', e))); };
    xf.sub('circles:changed', circles, signal);
    xf.sub('circles:mentioned', (/** @type {Array<{post: any, by: string, comment: boolean}>} */ named) => {
        for(const m of named ?? []) {
            const key = (() => { try { return circlePostCoordinate(m.post); } catch { return ''; } })();
            track(notify({kind: 'circle', id: `mention:${key}:${m.post?.createdAt ?? ''}:${m.by}`, title: t('notify.circle.mention', {name: m.by || t('beacon.someone')}),
                body: m.post?.title ?? '', open: 'circles', tag: `mention-${key}`,
                // in front, mentions.js shows its own message
                toldInApp: true}));
        }
    }, signal);
    // new circle posts arrive when the feed asks: ask now and then while the app runs
    const refreshEvery = deps.refreshEveryMs ?? 5 * 60_000;
    if(refreshEvery > 0) timers.push(setInterval(() => { backend().then(b => b.refreshCircles?.()).catch(() => {}); }, refreshEvery));

    // challenges
    xf.sub('challenges:graded', (/** @type {{newlyEarned?: any[], progress?: Record<string, any>}} */ res) => track((async () => {
        const {challenges} = await backend();
        const defOf = (/** @type {string} */ coordinate) => challenges.definitions?.().find((/** @type {any} */ c) => c.coordinate === coordinate);
        for(const e of res?.newlyEarned ?? []) {
            const c = defOf(e.coordinate);
            await notify({kind: 'challenge', id: `medal:${e.coordinate}:${e.medal}`, title: t('notify.challenge.medal', {medal: t(`ch.tier.${e.medal}`)}),
                body: c?.rules?.title ?? '', open: 'challenges', tag: `medal-${e.coordinate}`});
        }
        const st = notifyState.get();
        const {bests, improved} = newBests(res?.progress ?? {}, st.challengeBests ?? {}, defOf);
        notifyState.set({challengeBests: bests});
        for(const b of improved) {
            await notify({kind: 'challenge', id: `pb:${b.coordinate}:${b.value}`, title: t('notify.challenge.best'),
                body: defOf(b.coordinate)?.rules?.title ?? '', open: 'challenges', tag: `pb-${b.coordinate}`});
        }
    })().catch(e => console.warn(':notify :challenges', e))), signal);
    async function checkEnding() {
        const {challenges} = await backend();
        for(const c of endingSoon(challenges.joinedChallenges?.() ?? [], now())) {
            await notify({kind: 'challenge', id: `ending:${c.coordinate}:${c.to}`, title: t('notify.challenge.ending', {name: c.title}),
                body: t('notify.challenge.endingBody'), open: 'challenges', tag: `ending-${c.coordinate}`});
        }
    }
    const ending = () => { track(checkEnding().catch(e => console.warn(':notify :ending', e))); };
    xf.sub('challenges:changed', ending, signal);
    timers.push(setInterval(ending, HOUR));
    ending();

    // sync: what one run brought, told once it settles
    /** @type {SyncRun} */
    let run = {rides: 0, matched: [], backup: false};
    /** @type {any} */
    let settle = null;
    const tell = () => {
        clearTimeout(settle);
        const s = syncSummary(run);
        run = {rides: 0, matched: [], backup: false};
        if(s) track(notify({kind: 'sync', ...s, tag: 'sync'}));
    };
    flushSync = tell;
    const later = () => {
        clearTimeout(settle);
        settle = setTimeout(tell, SYNC_SETTLE_MS);
    };
    xf.sub('connectors:imported', (/** @type {{count?: number}} */ d) => { run.rides += Math.max(0, Number(d?.count) || 0); later(); }, signal);
    xf.sub('plan:matched', (/** @type {{name?: string}} */ d) => { run.matched.push(String(d?.name ?? '')); later(); }, signal);
    xf.sub('backup:written', () => { run.backup = true; later(); }, signal);

    // the workout reminder, while the app is open
    const reminder = () => { track(remindIfDue({now, entries: deps.entries, ftp: deps.ftp}).catch(e => console.warn(':notify :reminder', e))); };
    // checked each minute; the first time once the rider's database is surely open
    timers.push(setInterval(reminder, 60_000));

    return () => {
        abort.abort();
        timers.forEach(clearInterval);
        clearTimeout(settle);
        flushSync = null;
        started = false;
    };
}

export { startNotifySources, notifySettled, remindIfDue, workoutReminder, reminderFor, reminderDue, circleNews, circleNotice, newBests, endingSoon, syncSummary };
