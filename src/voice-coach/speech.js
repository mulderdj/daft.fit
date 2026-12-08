// @ts-check
//
// Speech output for the voice coach, behind one small interface so another
// engine (e.g. a cloud voice) can replace the browser's later:
//   available()                 whether speech works here
//   voices()                    [{id, name, lang}] voices in the rider's language first
//   say(text, {priority, voice, volume})
//   cancel()
//   onVoicesChanged(fn)
//

import { dateLocale } from '../i18n/index.js';

/**
 * @param {{synth?: any, Utterance?: any, lang?: () => string}} [deps] lang: the
 *   rider's language as a BCP 47 tag ('fr-FR'); the coach speaks it
 */
function createBrowserSpeech(deps = {}) {
    const lang = deps.lang ?? (() => dateLocale() ?? 'en-GB');
    /** voices of the rider's language: 'fr-FR' matches 'fr', 'fr-CA', 'fr_FR' */
    const ofLang = (/** @type {string} */ voiceLang) => String(voiceLang).toLowerCase().slice(0, 2) === lang().toLowerCase().slice(0, 2);
    const synth = deps.synth ?? (typeof window !== 'undefined' ? window.speechSynthesis : undefined);
    const Utterance = deps.Utterance ?? (typeof window !== 'undefined' ? window.SpeechSynthesisUtterance : undefined);

    function available() {
        return Boolean(synth && Utterance);
    }

    function rawVoices() {
        try { return available() ? (synth.getVoices() ?? []) : []; } catch(_) { return []; }
    }

    function voices() {
        const list = rawVoices().map(v => ({id: v.voiceURI || v.name, name: v.name, lang: v.lang || ''}));
        return [...list.filter(v => ofLang(v.lang)), ...list.filter(v => !ofLang(v.lang))];
    }

    /** @param {string} id */
    function findVoice(id) {
        const all = rawVoices();
        return all.find(v => (v.voiceURI || v.name) === id) ??
            all.find(v => ofLang(v.lang) && v.default) ??
            all.find(v => ofLang(v.lang)) ?? null;
    }

    /**
     * @param {string} text
     * @param {{priority?: 'high' | 'normal' | 'low', voice?: string, volume?: number, tone?: number}} [opts]
     */
    function say(text, opts = {}) {
        if(!available() || !text) return false;
        const priority = opts.priority ?? 'normal';
        const busy = Boolean(synth.speaking || synth.pending);
        if(priority === 'low' && busy) return false;
        if(priority === 'high' && busy) synth.cancel();
        const u = new Utterance(text);
        const voice = findVoice(opts.voice ?? '');
        if(voice) {
            u.voice = voice;
            u.lang = voice.lang;
        } else {
            u.lang = lang();
        }
        u.volume = Math.max(0, Math.min(1, Number.isFinite(opts.volume) ? /** @type {number} */ (opts.volume) : 1));
        synth.speak(u);
        return true;
    }

    function cancel() {
        try { if(available()) synth.cancel(); } catch(_) {}
    }

    /** @param {() => void} fn */
    function onVoicesChanged(fn) {
        if(!available()) return;
        try { synth.addEventListener?.('voiceschanged', fn); } catch(_) {}
    }

    return Object.freeze({available, voices, say, cancel, onVoicesChanged});
}

/**
 * Native Android TextToSpeech adapter backed by the Capacitor NativeTts plugin.
 * @param {any} plugin
 * @param {{lang?: () => string}} [deps] lang: the rider's language as a BCP 47 tag; with no
 *   voice chosen, the phone speaks in a voice of that language
 */
function createNativeSpeech(plugin, deps = {}) {
    const lang = deps.lang ?? (() => dateLocale() ?? 'en-GB');
    const ofLang = (/** @type {string} */ voiceLang) => String(voiceLang).toLowerCase().slice(0, 2) === lang().toLowerCase().slice(0, 2);
    /** @type {{id: string, name: string, lang: string}[]} */
    let cachedVoices = [];
    /** @type {Set<() => void>} */
    const listeners = new Set();

    function notify() {
        for(const fn of listeners) {
            try { fn(); } catch(_) {}
        }
    }

    function refreshVoices() {
        if(!plugin?.getVoices) return;
        Promise.resolve(plugin.getVoices()).then(res => {
            const list = Array.isArray(res?.voices) ? res.voices : [];
            cachedVoices = list.map((/** @type {any} */ v) => ({
                id: String(v.id || v.name || ''),
                name: String(v.name || v.id || ''),
                lang: String(v.lang || ''),
            })).filter((/** @type {{id: string}} */ v) => Boolean(v.id));
            notify();
        }).catch(() => {});
    }

    if(plugin?.addListener) {
        try {
            plugin.addListener('voicesChanged', () => refreshVoices());
        } catch(_) {}
    }
    refreshVoices();

    function available() {
        return Boolean(plugin?.speak);
    }

    // voices in the rider's language first
    function voices() {
        const list = cachedVoices.map(v => ({...v}));
        return [...list.filter(v => ofLang(v.lang)), ...list.filter(v => !ofLang(v.lang))];
    }

    /**
     * @param {string} text
     * @param {{priority?: 'high' | 'normal' | 'low', voice?: string, volume?: number, tone?: number}} [opts]
     */
    function say(text, opts = {}) {
        if(!available() || !text) return false;
        const volume = Math.max(0, Math.min(1, Number.isFinite(opts.volume) ? /** @type {number} */ (opts.volume) : 1));
        Promise.resolve(plugin.speak({
            text,
            priority: opts.priority ?? 'normal',
            voice: opts.voice ?? '',
            lang: lang(),
            volume,
        })).catch(() => {});
        return true;
    }

    function cancel() {
        try { Promise.resolve(plugin?.stop?.()).catch(() => {}); } catch(_) {}
    }

    /** @param {() => void} fn */
    function onVoicesChanged(fn) {
        listeners.add(fn);
        if(cachedVoices.length === 0) refreshVoices();
    }

    return Object.freeze({available, voices, say, cancel, onVoicesChanged});
}

/** @type {ReturnType<typeof createNativeSpeech> | null} */
let nativeSpeechInstance = null;
/** @type {Set<() => void>} */
const localVoiceListeners = new Set();

/**
 * Called by src/platform/android/index.js when running inside Capacitor on Android.
 * @param {any} plugin
 */
function setNativeSpeechPlugin(plugin) {
    nativeSpeechInstance = plugin ? createNativeSpeech(plugin) : null;
    if(nativeSpeechInstance) {
        nativeSpeechInstance.onVoicesChanged(() => {
            for(const fn of localVoiceListeners) {
                try { fn(); } catch(_) {}
            }
        });
        for(const fn of localVoiceListeners) {
            try { fn(); } catch(_) {}
        }
    }
}

/**
 * Pick native Android TextToSpeech when registered by the Android platform layer,
 * otherwise fall back to browser speechSynthesis.
 * @param {{synth?: any, Utterance?: any, nativePlugin?: any}} [deps]
 */
function createLocalSpeech(deps = {}) {
    if(deps.nativePlugin) return createNativeSpeech(deps.nativePlugin);
    const browser = createBrowserSpeech(deps);
    const active = () => nativeSpeechInstance ?? browser;

    return Object.freeze({
        available: () => active().available(),
        voices: () => active().voices(),
        /**
         * @param {string} text
         * @param {{priority?: 'high' | 'normal' | 'low', voice?: string, volume?: number, tone?: number}} [opts]
         */
        say: (text, opts) => active().say(text, opts),
        cancel: () => active().cancel(),
        /** @param {() => void} fn */
        onVoicesChanged: fn => {
            localVoiceListeners.add(fn);
            browser.onVoicesChanged(fn);
            nativeSpeechInstance?.onVoicesChanged(fn);
        },
    });
}

export { createBrowserSpeech, createNativeSpeech, createLocalSpeech, setNativeSpeechPlugin };
