// @ts-check
//
// Speech output for the voice coach, behind one small interface so another
// engine (e.g. a cloud voice) can replace the browser's later:
//   available()                 whether speech works here
//   voices()                    [{id, name, lang}] English voices first
//   say(text, {priority, voice, volume})
//   cancel()
//   onVoicesChanged(fn)
//

import { Capacitor, registerPlugin } from '@capacitor/core';

/**
 * @param {{synth?: any, Utterance?: any}} [deps]
 */
function createBrowserSpeech(deps = {}) {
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
        const en = list.filter(v => /^en\b/i.test(v.lang));
        const rest = list.filter(v => !/^en\b/i.test(v.lang));
        return [...en, ...rest];
    }

    /** @param {string} id */
    function findVoice(id) {
        const all = rawVoices();
        return all.find(v => (v.voiceURI || v.name) === id) ??
            all.find(v => /^en\b/i.test(v.lang) && v.default) ??
            all.find(v => /^en\b/i.test(v.lang)) ?? null;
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
            u.lang = 'en-GB';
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
 */
function createNativeSpeech(plugin) {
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

    function voices() {
        return cachedVoices.map(v => ({...v}));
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

/** @type {any} */
let nativeTtsPlugin = null;

function getNativeTtsPlugin() {
    if(!Capacitor?.isNativePlatform?.() || !Capacitor?.isPluginAvailable?.('NativeTts')) return null;
    if(!nativeTtsPlugin) nativeTtsPlugin = registerPlugin('NativeTts');
    return nativeTtsPlugin;
}

/**
 * Pick native Android TextToSpeech when running in Capacitor, otherwise browser speechSynthesis.
 * @param {{synth?: any, Utterance?: any, nativePlugin?: any}} [deps]
 */
function createLocalSpeech(deps = {}) {
    const plugin = deps.nativePlugin ?? getNativeTtsPlugin();
    if(plugin) return createNativeSpeech(plugin);
    return createBrowserSpeech(deps);
}

export { createBrowserSpeech, createNativeSpeech, createLocalSpeech };
