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
     * @param {{priority?: 'high' | 'normal' | 'low', voice?: string, volume?: number}} [opts]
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

export { createBrowserSpeech };
