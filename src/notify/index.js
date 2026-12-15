// @ts-check
//
// One way to tell the rider something happened, whatever the platform:
//
//   notify({kind, title, body, open, tag, id})
//       kind   'circle' | 'workout' | 'challenge' | 'sync' (each switchable in Settings)
//       open   where a tap takes the rider: 'circles', 'feed', 'challenges', 'plan',
//              'settings/<section>' or a page name
//       tag    the same tag replaces the notification before it
//       id     the event: told once, ever (the seen ledger)
//       toldInApp  the app shows its own message for it: no toast in front
//     -> 'off' | 'seen' | 'here' | 'toast' | 'system' | 'none'
//   ensurePermission()     asks the platform when it hasn't been asked; the state
//   permissionState()      'granted' | 'denied' | 'default' | 'unsupported'
//   openTarget(open)       goes there in the app
//
// In front (the app visible): nothing when the rider is on that page already,
// else a toast with Open. Behind: a system notification, on Android through the
// Notify plugin (one channel per kind), elsewhere the web Notification API.
//
import { xf } from '../functions.js';
import { t, onLocaleChange } from '../i18n/index.js';
import { platform } from '../platform/index.js';
import { LocalStorageItem } from '../storage/local-storage.js';
import { KINDS, notifySettings, seen } from './settings.js';

/** @typedef {import('./settings.js').NotifyKind} NotifyKind */
/** @typedef {{kind: NotifyKind, title: string, body?: string, open?: string, tag?: string, id?: string, toldInApp?: boolean}} Notice */
/** @typedef {'granted' | 'denied' | 'default' | 'unsupported'} PermissionState */
/**
 * @typedef {{
 *   name: string,
 *   permission: () => Promise<PermissionState>,
 *   request: () => Promise<PermissionState>,
 *   show: (n: Notice) => Promise<boolean>,
 * }} Backend
 */

const OPEN_RE = /^[a-z]+(\/[a-z]+)?$/;
const PAGES = new Set(['home', 'training', 'plan', 'progress', 'workouts', 'settings', 'you']);

/** the page a target is on @param {string} open */
function pageOf(open) {
    if(open === 'circles' || open === 'feed') return 'training';
    if(open === 'challenges') return 'you';
    if(open.startsWith('settings/')) return 'settings';
    return PAGES.has(open) ? open : null;
}

let page = 'home';
xf.sub('db:page', (/** @type {any} */ p) => { page = typeof p === 'string' ? p : (p?.page ?? page); });

const feedView = () => LocalStorageItem({key: 'feed:view', fallback: 'mine'}).get();

/** Whether the rider is looking at that already. @param {string | undefined} open */
function onPage(open) {
    if(!open || !OPEN_RE.test(open)) return false;
    if(pageOf(open) !== page) return false;
    if(open === 'circles') return feedView() === 'circles';
    if(open === 'feed') return feedView() !== 'circles';
    return true;
}

/** Goes to a notification's target in the app. @param {unknown} open */
function openTarget(open) {
    const o = String(open ?? '');
    if(!OPEN_RE.test(o)) return false;
    const to = pageOf(o);
    if(!to) return false;
    if(o === 'circles' || o === 'feed') LocalStorageItem({key: 'feed:view', fallback: 'mine'}).set(o === 'circles' ? 'circles' : 'mine');
    xf.dispatch('ui:page-set', to);
    if(o === 'challenges') window.dispatchEvent(new CustomEvent('you:section', {detail: 'challenges'}));
    if(o.startsWith('settings/')) window.dispatchEvent(new CustomEvent('settings:section', {detail: o.slice('settings/'.length)}));
    return true;
}

// the Android app's page with no window (src/background.html) is never in front
const inFront = () => typeof document !== 'undefined' && !(/** @type {any} */ (globalThis).DaftHeadless) && document.visibilityState === 'visible'
    && (typeof document.hasFocus !== 'function' || document.hasFocus());

// ---------- platforms ----------

/** The web Notification API (browsers, the desktop app). @param {any} N @returns {Backend} */
function webBackend(N) {
    const state = () => /** @type {PermissionState} */ (['granted', 'denied'].includes(N.permission) ? N.permission : 'default');
    return {
        name: 'web',
        permission: async () => state(),
        async request() {
            if(state() !== 'default') return state();
            try { await N.requestPermission(); } catch { /* old callback form, or refused */ }
            return state();
        },
        async show(n) {
            if(state() !== 'granted') return false;
            try {
                const note = new N(n.title, {body: n.body ?? '', tag: n.tag ? `daft-${n.tag}` : undefined});
                note.onclick = () => {
                    try { window.focus(); } catch { /* not allowed */ }
                    openTarget(n.open);
                    note.close?.();
                };
                return true;
            } catch {
                return false;   // not allowed here
            }
        },
    };
}

/** Android: the Notify plugin (NotifyPlugin.java). @param {any} plugin @returns {Backend} */
function androidBackend(plugin) {
    let channelsFor = '';
    const channels = async () => {
        const names = KINDS.map(k => t(`notify.kind.${k}`)).join('|');
        if(names === channelsFor) return;
        channelsFor = names;
        await plugin.setChannels({channels: KINDS.map(k => ({id: k, name: t(`notify.kind.${k}`), description: t(`notify.kind.${k}.hint`)}))});
    };
    const state = (/** @type {any} */ r) => /** @type {PermissionState} */ (r?.notifications === 'granted' ? 'granted' : r?.notifications === 'denied' ? 'denied' : 'default');
    return {
        name: 'android',
        permission: async () => state(await plugin.checkPermissions().catch(() => null)),
        async request() {
            const now = state(await plugin.checkPermissions().catch(() => null));
            if(now !== 'default') return now;
            return state(await plugin.requestPermissions().catch(() => null));
        },
        async show(n) {
            try {
                await channels();
                const r = await plugin.show({kind: n.kind, title: n.title, body: n.body ?? '', open: n.open ?? '', tag: n.tag ?? n.id ?? `${n.kind}-${Date.now()}`});
                return r?.shown !== false;   // false: notifications blocked on the device
            } catch(e) {
                console.warn(':notify :android', e);
                return false;
            }
        },
    };
}

/** @type {Backend | null | undefined} */
let backend;
/** @type {any} */
let androidPlugin = null;

/**
 * The platform's way to notify: Android's plugin, else the web API, else none.
 * @param {{android?: boolean, plugin?: any, Notification?: any}} [env]
 * @returns {Backend | null}
 */
function pickBackend(env = {}) {
    const android = env.android ?? platform.android;
    if(android) {
        const plugin = env.plugin ?? androidPlugin;
        return plugin ? androidBackend(plugin) : null;
    }
    const N = 'Notification' in env ? env.Notification : globalThis.Notification;
    return N ? webBackend(N) : null;
}

const current = () => (backend === undefined ? (backend = pickBackend()) : backend);

/** For the Android patch and for tests: the plugin, or a whole backend. @param {{plugin?: any, backend?: Backend | null}} o */
function useNotifyBackend({plugin, backend: b} = {}) {
    if(plugin !== undefined) { androidPlugin = plugin; backend = undefined; }
    if(b !== undefined) backend = b;
}

/** @returns {Promise<PermissionState>} */
async function permissionState() {
    const b = current();
    return b ? b.permission() : 'unsupported';
}

/** Asks for permission when it was never asked. @returns {Promise<PermissionState>} */
async function ensurePermission() {
    const b = current();
    return b ? b.request() : 'unsupported';
}

const ASKED_KEY = 'daft:notify:asked.v1';

/**
 * Once per device on Android: asks for permission while any notification is
 * switched on and it was never asked. Android 13+ starts with none, and every
 * kind is on by default, so the switches alone would never ask.
 * @returns {Promise<boolean>} whether it asked
 */
async function askOnce() {
    if(!platform.android) return false;
    try { if(localStorage.getItem(ASKED_KEY)) return false; } catch { return false; }
    if(!KINDS.some(k => notifySettings.enabled(k))) return false;
    if(await permissionState() !== 'default') return false;
    try { localStorage.setItem(ASKED_KEY, '1'); } catch { /* still ask */ }
    await ensurePermission();
    return true;
}

/**
 * Tells the rider, or not (see the top of this file).
 * @param {Notice} n
 * @returns {Promise<'off' | 'seen' | 'here' | 'toast' | 'system' | 'none'>}
 */
async function notify(n) {
    if(!n || !KINDS.includes(/** @type {any} */ (n.kind)) || !n.title) return 'off';
    if(!notifySettings.enabled(n.kind)) return 'off';
    if(n.id && !seen.add(`${n.kind}:${n.id}`)) return 'seen';
    if(inFront()) {
        if(n.toldInApp || onPage(n.open)) return 'here';
        const text = n.body ? `${n.title}: ${n.body}` : n.title;
        xf.dispatch('ui:toast', n.open && pageOf(n.open)
            ? {text, actionLabel: t('notify.open'), onAction: () => openTarget(n.open), duration: 8000}
            : {text, duration: 6000});
        return 'toast';
    }
    const b = current();
    return b && await b.show(n) ? 'system' : 'none';
}

// Android: the channels' names follow the language
onLocaleChange?.(() => { if(backend?.name === 'android') backend = undefined; });

export { notify, askOnce, ensurePermission, permissionState, openTarget, pickBackend, useNotifyBackend, onPage, pageOf, webBackend, androidBackend };
export { notifySettings, seen, notifyState, KINDS } from './settings.js';
