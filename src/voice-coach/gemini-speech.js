// @ts-check
//
// Optional Gemini API TTS engine (Bring Your Own Key).
// Calls generativelanguage.googleapis.com with the user's own API key, wraps
// the returned 24 kHz 16-bit mono PCM into a WAV Blob for universal playback,
// caches repeated cues in memory, and automatically falls back to the local
// speech engine (Android TextToSpeech or browser speechSynthesis) whenever
// offline, unconfigured, or if the API request fails/times out.
//

const GEMINI_TTS_MODEL = 'gemini-2.5-flash-preview-tts';
const GEMINI_TTS_URL = `https://generativelanguage.googleapis.com/v1beta/models/${GEMINI_TTS_MODEL}:generateContent`;
const DEFAULT_VOICE = 'Kore';
const DEFAULT_SAMPLE_RATE = 24000;
const DEFAULT_TIMEOUT_MS = 5000;
const MAX_CACHE_ENTRIES = 32;

const GEMINI_VOICES = Object.freeze([
    {id: 'Kore',         name: 'Kore · Firm',          lang: 'Gemini'},
    {id: 'Puck',         name: 'Puck · Upbeat',        lang: 'Gemini'},
    {id: 'Charon',       name: 'Charon · Informative', lang: 'Gemini'},
    {id: 'Fenrir',       name: 'Fenrir · Excitable',   lang: 'Gemini'},
    {id: 'Aoede',        name: 'Aoede · Breezy',       lang: 'Gemini'},
    {id: 'Zephyr',       name: 'Zephyr · Bright',      lang: 'Gemini'},
    {id: 'Orus',         name: 'Orus · Crisp',         lang: 'Gemini'},
    {id: 'Leda',         name: 'Leda · Youthful',      lang: 'Gemini'},
]);

const TONE_DIRECTIONS = {
    1: 'Speak like an enthusiastic, upbeat cycling cheerleader: ',
    2: 'Speak like a warm, encouraging cycling coach: ',
    3: 'Speak like a calm, clear cycling coach: ',
    4: 'Speak like a direct, no-nonsense cycling coach: ',
    5: 'Speak with dry, playful sarcasm like a tough cycling coach: ',
};

/**
 * Decode a base64 string into a Uint8Array.
 * @param {string} b64
 * @returns {Uint8Array}
 */
function base64ToBytes(b64) {
    const bin = atob(b64);
    const out = new Uint8Array(bin.length);
    for(let i = 0; i < bin.length; i++) out[i] = bin.charCodeAt(i);
    return out;
}

/**
 * Wrap raw signed 16-bit little-endian mono PCM bytes in a standard 44-byte WAV header.
 * @param {Uint8Array} pcm
 * @param {number} [sampleRate]
 * @returns {Uint8Array}
 */
function pcm16ToWav(pcm, sampleRate = DEFAULT_SAMPLE_RATE) {
    const channels = 1;
    const bitsPerSample = 16;
    const byteRate = sampleRate * channels * (bitsPerSample / 8);
    const blockAlign = channels * (bitsPerSample / 8);
    const buf = new ArrayBuffer(44 + pcm.byteLength);
    const v = new DataView(buf);
    const writeStr = (/** @type {number} */ off, /** @type {string} */ s) => {
        for(let i = 0; i < s.length; i++) v.setUint8(off + i, s.charCodeAt(i));
    };
    writeStr(0, 'RIFF');
    v.setUint32(4, 36 + pcm.byteLength, true);
    writeStr(8, 'WAVE');
    writeStr(12, 'fmt ');
    v.setUint32(16, 16, true);
    v.setUint16(20, 1, true); // PCM
    v.setUint16(22, channels, true);
    v.setUint32(24, sampleRate, true);
    v.setUint32(28, byteRate, true);
    v.setUint16(32, blockAlign, true);
    v.setUint16(34, bitsPerSample, true);
    writeStr(36, 'data');
    v.setUint32(40, pcm.byteLength, true);
    new Uint8Array(buf, 44).set(pcm);
    return new Uint8Array(buf);
}

/**
 * Parse sample rate from a Gemini audio mimeType like "audio/L16;codec=pcm;rate=24000".
 * @param {string} mimeType
 * @returns {number}
 */
function parseSampleRate(mimeType) {
    const m = /rate=(\d+)/i.exec(mimeType || '');
    const rate = m ? Number(m[1]) : DEFAULT_SAMPLE_RATE;
    return Number.isFinite(rate) && rate >= 8000 && rate <= 96000 ? rate : DEFAULT_SAMPLE_RATE;
}

/**
 * @param {{
 *   apiKey?: string,
 *   fallback?: {available(): boolean, voices(): any[], say(text: string, opts?: any): boolean, cancel(): void, onVoicesChanged(fn: () => void): void},
 *   fetch?: typeof fetch,
 *   createAudio?: (url: string) => HTMLAudioElement,
 *   timeoutMs?: number,
 * }} [deps]
 */
function createGeminiSpeech(deps = {}) {
    let key = typeof deps.apiKey === 'string' ? deps.apiKey.trim() : '';
    const fallback = deps.fallback;
    const fetchFn = deps.fetch ?? (typeof globalThis.fetch === 'function' ? globalThis.fetch.bind(globalThis) : null);
    const makeAudio = deps.createAudio ?? (url => new Audio(url));
    const timeoutMs = deps.timeoutMs ?? DEFAULT_TIMEOUT_MS;

    /** @type {Map<string, Blob>} */
    const cache = new Map();
    /** @type {AbortController | null} */
    let activeAbort = null;
    /** @type {HTMLAudioElement | null} */
    let activeAudio = null;
    /** @type {string | null} */
    let activeUrl = null;
    let busy = false;

    function available() {
        return Boolean(key && fetchFn) || Boolean(fallback?.available?.());
    }

    function voices() {
        return GEMINI_VOICES.map(v => ({...v}));
    }

    /** @param {string} nextKey */
    function setApiKey(nextKey) {
        key = typeof nextKey === 'string' ? nextKey.trim() : '';
    }

    function cleanupAudio() {
        if(activeAudio) {
            try { activeAudio.pause(); } catch(_) {}
            activeAudio = null;
        }
        if(activeUrl) {
            try { URL.revokeObjectURL(activeUrl); } catch(_) {}
            activeUrl = null;
        }
    }

    function cancel() {
        if(activeAbort) {
            try { activeAbort.abort(); } catch(_) {}
            activeAbort = null;
        }
        cleanupAudio();
        busy = false;
        fallback?.cancel?.();
    }

    /** @param {string} cacheKey @param {Blob} blob */
    function cachePut(cacheKey, blob) {
        if(cache.has(cacheKey)) cache.delete(cacheKey);
        cache.set(cacheKey, blob);
        while(cache.size > MAX_CACHE_ENTRIES) {
            const oldest = cache.keys().next().value;
            if(oldest !== undefined) cache.delete(oldest);
        }
    }

    /**
     * @param {Blob} blob
     * @param {number} volume
     * @returns {Promise<void>}
     */
    function playBlob(blob, volume) {
        cleanupAudio();
        const url = URL.createObjectURL(blob);
        activeUrl = url;
        const audio = makeAudio(url);
        activeAudio = audio;
        audio.volume = Math.max(0, Math.min(1, Number.isFinite(volume) ? volume : 1));
        return new Promise((resolve, reject) => {
            const finish = () => {
                if(activeAudio === audio) {
                    cleanupAudio();
                    busy = false;
                }
                resolve();
            };
            audio.onended = finish;
            audio.onerror = () => {
                if(activeAudio === audio) {
                    cleanupAudio();
                    busy = false;
                }
                reject(new Error('Audio playback failed'));
            };
            const p = audio.play();
            if(p && typeof p.catch === 'function') {
                p.catch(err => {
                    if(activeAudio === audio) {
                        cleanupAudio();
                        busy = false;
                    }
                    reject(err);
                });
            }
        });
    }

    /**
     * @param {string} text
     * @param {string} voiceName
     * @param {number} tone
     * @param {AbortSignal} signal
     * @returns {Promise<Blob>}
     */
    async function synthesize(text, voiceName, tone, signal) {
        const prefix = TONE_DIRECTIONS[/** @type {keyof typeof TONE_DIRECTIONS} */ (tone)] ?? TONE_DIRECTIONS[3];
        const res = await /** @type {typeof fetch} */ (fetchFn)(GEMINI_TTS_URL, {
            method: 'POST',
            headers: {
                'Content-Type': 'application/json',
                'x-goog-api-key': key,
            },
            body: JSON.stringify({
                contents: [{parts: [{text: `${prefix}${text}`}]}],
                generationConfig: {
                    responseModalities: ['AUDIO'],
                    speechConfig: {
                        voiceConfig: {
                            prebuiltVoiceConfig: {voiceName},
                        },
                    },
                },
            }),
            signal,
        });
        if(!res.ok) throw new Error(`Gemini TTS HTTP ${res.status}`);
        const json = await res.json();
        const inline = json?.candidates?.[0]?.content?.parts?.[0]?.inlineData;
        if(!inline?.data) throw new Error('Gemini TTS returned no audio');
        const raw = base64ToBytes(inline.data);
        const mime = String(inline.mimeType || 'audio/L16;codec=pcm;rate=24000');
        if(/pcm|L16/i.test(mime)) {
            const wav = pcm16ToWav(raw, parseSampleRate(mime));
            return new Blob([/** @type {BlobPart} */ (wav)], {type: 'audio/wav'});
        }
        return new Blob([/** @type {BlobPart} */ (raw)], {type: mime});
    }

    /**
     * @param {string} text
     * @param {{priority?: 'high' | 'normal' | 'low', voice?: string, volume?: number, tone?: number}} [opts]
     */
    function say(text, opts = {}) {
        if(!text) return false;
        const offline = typeof navigator !== 'undefined' && navigator.onLine === false;
        if(!key || !fetchFn || offline) {
            return Boolean(fallback?.say?.(text, opts));
        }

        const priority = opts.priority ?? 'normal';
        if(priority === 'low' && busy) return false;
        if(priority === 'high' && busy) cancel();

        const voiceName = GEMINI_VOICES.some(v => v.id === opts.voice) ? /** @type {string} */ (opts.voice) : DEFAULT_VOICE;
        const tone = Number.isFinite(opts.tone) ? /** @type {number} */ (opts.tone) : 3;
        const volume = Number.isFinite(opts.volume) ? /** @type {number} */ (opts.volume) : 1;
        const cacheKey = `${voiceName}|${tone}|${text}`;

        busy = true;
        const abort = new AbortController();
        activeAbort = abort;
        const timer = setTimeout(() => abort.abort(), timeoutMs);

        const cached = cache.get(cacheKey);
        const task = cached
            ? Promise.resolve(cached)
            : synthesize(text, voiceName, tone, abort.signal).then(blob => {
                cachePut(cacheKey, blob);
                return blob;
            });

        task.then(blob => {
            clearTimeout(timer);
            if(abort.signal.aborted) return;
            return playBlob(blob, volume);
        }).catch(() => {
            clearTimeout(timer);
            const wasCancelledByHigh = activeAbort !== abort;
            if(activeAbort === abort) {
                activeAbort = null;
                busy = false;
            }
            if(!wasCancelledByHigh) {
                fallback?.say?.(text, opts);
            }
        });

        return true;
    }

    /** @param {() => void} _fn */
    function onVoicesChanged(_fn) {}

    return Object.freeze({available, voices, say, cancel, onVoicesChanged, setApiKey});
}

export { GEMINI_VOICES, pcm16ToWav, createGeminiSpeech };
