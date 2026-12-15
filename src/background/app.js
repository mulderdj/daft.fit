// @ts-check
//
// Background work wired to the running app (src/background/run.js):
//
//   android   WorkManager runs it (BackgroundPlugin.java, BackgroundWorker.java):
//             every few hours and at the reminder time. With this page alive
//             in the background, the worker asks it ('daft:background-run');
//             with the app closed, a page without a window does it
//             (src/background.html). This side tells the plugin the settings
//             and the coming days' reminders, so the reminder needs no page.
//   elsewhere while the app is open: a run every few hours, and when the app
//             comes back after more than an hour away.
//
import { xf } from '../functions.js';
import { platform } from '../platform/index.js';
import { bgSettings, bgLast } from './settings.js';
import { runBackgroundJobs } from './run.js';
import { notifySettings, notifyState, seen } from '../notify/settings.js';
import { reminderFor } from '../notify/sources.js';
import { today as todayDay, addDays } from '../training/dates.js';

const HOUR = 3_600_000;
const AWAY_MS = HOUR;
const TICK_MS = 5 * 60_000;
// the reminders the plugin keeps: today and the next days
const REMINDER_DAYS = 7;

/**
 * The reminders of the coming days, for the plugin to show without a page.
 * @param {any[]} entries @param {string} from 'YYYY-MM-DD' @param {number} days @param {number} [ftp]
 * @returns {Array<{day: string, id: string, title: string, body: string}>}
 */
function reminderDigest(entries, from, days, ftp) {
    const out = [];
    for(let i = 0; i < days; i++) {
        const day = addDays(from, i);
        const r = reminderFor(entries, day, ftp);
        if(r) out.push({day, ...r});
    }
    return out;
}

/** Whether a run is due by the clock. @param {any} last @param {number} everyH @param {number} now */
function runDue(last, everyH, now) {
    const at = Date.parse(last?.at ?? '');
    return !Number.isFinite(at) || now - at >= everyH * HOUR;
}

/** @param {string} reason */
function run(reason) {
    return runBackgroundJobs({reason}).then(res => { xf.dispatch('background:ran', res); return res; })
        .catch(e => { console.warn(':background', e); return {ran: false, error: String(e)}; });
}

// ---------- Android ----------

// the rider's plan and FTP, for the reminders
const appData = {
    planEntries: async () => (await import('../training/history.js')).history.planEntries(),
    ftp: async () => Number((await import('../db.js')).db.ftp) || 250,
};

/** @param {any} plugin @param {typeof appData} data */
function startAndroid(plugin, data) {
    let busy = false;
    let again = false;
    // what the plugin needs to schedule and to remind with no page
    async function configure() {
        if(busy) { again = true; return; }
        busy = true;
        try {
            const s = bgSettings.get();
            const n = notifySettings.get();
            const entries = await data.planEntries().catch(() => []);
            await plugin.configure({
                on: s.on, everyH: s.everyH,
                reminderOn: notifySettings.enabled('workout'), reminderAt: n.reminderAt,
                remindedDay: notifyState.get().reminderDay ?? '',
                reminders: reminderDigest(entries, todayDay(), REMINDER_DAYS, await data.ftp().catch(() => 250)),
            });
        } catch(e) {
            console.warn(':background :configure', e);
        } finally {
            busy = false;
            if(again) { again = false; configure(); }
        }
    }
    // reminders the plugin showed with no page: told, not again
    async function takeShown() {
        const res = await plugin.takeShown().catch(() => null);
        for(const r of res?.shown ?? []) {
            seen.add(`workout:${r.id}`);
            if(r.day === todayDay()) notifyState.set({reminderDay: r.day});
        }
    }
    window.addEventListener('daft:background-run', e => {
        const d = /** @type {CustomEvent} */ (e).detail ?? {};
        run(String(d.reason ?? 'android')).then(res => plugin.done({id: String(d.id ?? ''), result: res}).catch(() => {}));
    });
    takeShown();
    xf.sub('activity:restore', configure, {once: true});
    for(const topic of ['background:settings', 'training:changed', 'plan:matched', 'background:ran']) xf.sub(topic, configure);
    // back in front: what was shown meanwhile; going away: what the page told today
    document.addEventListener('visibilitychange', () => { if(document.visibilityState === 'visible') takeShown(); else configure(); });
}

// ---------- the desktop app and the browser ----------

function startTimers() {
    let hiddenAt = 0;
    const tick = () => {
        const s = bgSettings.get();
        if(s.on && runDue(bgLast.get(), s.everyH, Date.now())) run('timer');
    };
    setInterval(tick, TICK_MS);
    const back = () => {
        if(hiddenAt && Date.now() - hiddenAt > AWAY_MS && bgSettings.get().on) run('focus');
        hiddenAt = 0;
    };
    document.addEventListener('visibilitychange', () => {
        if(document.visibilityState === 'hidden') hiddenAt ||= Date.now();
        else back();
    });
    window.addEventListener('blur', () => { hiddenAt ||= Date.now(); });
    window.addEventListener('focus', back);
}

let started = false;

/** Starts background work for this platform. @param {{plugin?: any} & Partial<typeof appData>} [deps] */
function startBackground(deps = {}) {
    if(started) return;
    started = true;
    if(platform.android) {
        const data = {...appData, ...deps};
        const plugin = deps.plugin ?? null;
        if(plugin) startAndroid(plugin, data);
        else import('@capacitor/core').then(({registerPlugin}) => startAndroid(registerPlugin('Background'), data))
            .catch(e => console.warn(':background :android', e));
    } else {
        startTimers();
    }
}

export { startBackground, reminderDigest, runDue, run as runInApp };
