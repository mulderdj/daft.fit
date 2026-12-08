/**
 * @jest-environment jsdom
 */
import { xf } from '../src/functions.js';
import { TONES, MOMENTS, PHRASES, phrase, toneLabel } from '../src/voice-coach/phrases.js';
import { createCoach, describeInterval, speakDuration, chattinessLabel } from '../src/voice-coach/coach.js';
import { createBrowserSpeech, createNativeSpeech } from '../src/voice-coach/speech.js';
import { createGeminiSpeech, pcm16ToWav } from '../src/voice-coach/gemini-speech.js';
import { startVoiceCoach } from '../src/voice-coach/index.js';

const FTP = 250;
// warm-up 5 min at 50 %, 4 min at 112 % (280 W), 3 min at 50 %
const intervals = [
    {duration: 300, steps: [{duration: 300, power: 0.5}]},
    {duration: 240, steps: [{duration: 240, power: 1.12}]},
    {duration: 180, steps: [{duration: 180, power: 0.5}]},
];

// Ride the workout second by second like watch.js does; returns [{t, moment, text, priority}].
function ride(coach, {power = () => 280, upTo = 720} = {}) {
    const out = [];
    let t = 0;
    for(let i = 0; i < intervals.length; i++) {
        const d = intervals[i].duration;
        // interval change: lapTime set to the full duration, then the index
        for(const l of coach.tick({elapsed: t, intervalIndex: i, lapTime: d, intervals, ftp: FTP, power: 0})) out.push({t, ...l});
        for(let left = d - 1; left >= 0 && t < upTo; left--) {
            t += 1;
            const p = power(i, d - left);
            const target = Math.round((intervals[i].steps[0].power) * FTP);
            for(const l of coach.tick({elapsed: t, intervalIndex: i, lapTime: left, intervals, ftp: FTP, power: p, powerTarget: target})) out.push({t, ...l});
        }
    }
    return out;
}

describe('voice coach phrases', () => {
    test('every tone has at least four variants for every moment, with known placeholders', () => {
        expect(TONES.map(t => t.key)).toEqual([1, 2, 3, 4, 5]);
        for(const t of TONES) {
            for(const m of MOMENTS) {
                const list = PHRASES[t.key][m];
                expect(list.length).toBeGreaterThanOrEqual(4);
                for(const s of list) {
                    for(const [, k] of s.matchAll(/\{(\w+)\}/g)) expect(['desc', 'avg', 'target', 'pct']).toContain(k);
                }
            }
        }
        expect(toneLabel(1)).toBe('Cheerleader');
        expect(toneLabel(5)).toBe('Roast');
        expect(toneLabel(99)).toBe('Coach');
    });

    test('phrase fills placeholders and does not repeat the last variant', () => {
        const last = new Map();
        const a = phrase(3, 'recapOn', {avg: 281, target: 280, pct: 100}, {rng: () => 0, last});
        const b = phrase(3, 'recapOn', {avg: 281, target: 280, pct: 100}, {rng: () => 0, last});
        expect(a).not.toMatch(/[{}]/);
        expect(a).not.toBe(b);
    });
});

describe('voice coach timing', () => {
    test('interval descriptions', () => {
        expect(speakDuration(240)).toBe('4 minutes');
        expect(speakDuration(90)).toBe('1 minute 30 seconds');
        expect(speakDuration(30)).toBe('30 seconds');
        expect(describeInterval(intervals[1], FTP)).toMatchObject({target: 280, work: true, desc: '4 minutes at 280 watts'});
        expect(describeInterval(intervals[0], FTP).work).toBe(false);
        expect(describeInterval({duration: 600, steps: [{duration: 300, power: 0.6}, {duration: 300, power: 0.9}]}, FTP).desc)
            .toBe('10 minutes ramping from 150 to 225 watts');
        expect(describeInterval({duration: 120, steps: [{duration: 120, slope: 6}]}, FTP)).toMatchObject({work: true, desc: '2 minutes at 6 percent'});
        expect(chattinessLabel(2)).toBe('Plus recap');
    });

    test('off says nothing', () => {
        expect(ride(createCoach({chattiness: 0}))).toEqual([]);
    });

    test('intervals: first interval, next interval 10 s ahead, go on work intervals', () => {
        const lines = ride(createCoach({chattiness: 1, tone: 3, rng: () => 0}));
        expect(lines.map(l => [l.t, l.moment])).toEqual([
            [0, 'nextEasy'],      // workout start
            [290, 'next'],        // 10 s before the 4 min interval
            [300, 'go'],
            [530, 'nextEasy'],    // 10 s before the recovery
        ]);
        expect(lines[1].text).toMatch(/4 minutes at 280 watts/);
        expect(lines[1].priority).toBe('high');
    });

    test('plus recap: a recap 3 s after a work interval, with the verdict', () => {
        const on = ride(createCoach({chattiness: 2, rng: () => 0}));
        const recap = on.find(l => l.moment.startsWith('recap'));
        expect(recap).toMatchObject({t: 543, moment: 'recapOn', priority: 'normal'});
        const under = ride(createCoach({chattiness: 2, rng: () => 0}), {power: () => 250});
        expect(under.find(l => l.moment.startsWith('recap')).moment).toBe('recapUnder');
        // recovery intervals get no recap
        expect(on.filter(l => l.moment.startsWith('recap'))).toHaveLength(1);
    });

    test('plus during: halfway, last minute, and a nudge when off target', () => {
        const steady = ride(createCoach({chattiness: 3, rng: () => 0}));
        const during = steady.filter(l => ['halfway', 'lastMinute', 'driftLow', 'driftHigh'].includes(l.moment));
        expect(during.map(l => [l.t, l.moment])).toEqual([[420, 'halfway'], [480, 'lastMinute']]);

        // 15 % under target from the start of the work interval: one nudge after settling + 20 s
        const low = ride(createCoach({chattiness: 3, rng: () => 0}), {power: (i) => (i === 1 ? 238 : 125)});
        const nudges = low.filter(l => l.moment === 'driftLow');
        expect(nudges.length).toBeGreaterThanOrEqual(1);
        expect(nudges[0].t).toBe(300 + 15 + 19);
        expect(nudges[0].priority).toBe('low');
        // at most one a minute
        for(let i = 1; i < nudges.length; i++) expect(nudges[i].t - nudges[i - 1].t).toBeGreaterThanOrEqual(60);
    });

    test('done: recap of the last work interval and a sign-off', () => {
        const coach = createCoach({chattiness: 2, rng: () => 0});
        coach.tick({elapsed: 0, intervalIndex: 1, lapTime: 240, intervals, ftp: FTP, power: 0});
        for(let t = 1; t <= 60; t++) coach.tick({elapsed: t, intervalIndex: 1, lapTime: 240 - t, intervals, ftp: FTP, power: 280});
        expect(coach.done().map(l => l.moment)).toEqual(['recapOn', 'done']);
    });
});

function fakeSynth() {
    const spoken = [];
    const synth = {
        speaking: false,
        pending: false,
        cancelled: 0,
        speak(u) { spoken.push(u); this.speaking = true; },
        cancel() { this.cancelled += 1; this.speaking = false; },
        getVoices: () => [
            {voiceURI: 'fr', name: 'Amélie', lang: 'fr-FR'},
            {voiceURI: 'uk', name: 'Daniel', lang: 'en-GB', default: true},
        ],
        addEventListener() {},
    };
    function Utterance(text) { this.text = text; }
    return {synth, Utterance, spoken};
}

describe('voice coach speech', () => {
    test('English voices first; high interrupts, low is dropped while speaking', () => {
        const {synth, Utterance, spoken} = fakeSynth();
        const speech = createBrowserSpeech({synth, Utterance});
        expect(speech.voices().map(v => v.name)).toEqual(['Daniel', 'Amélie']);
        speech.say('one', {priority: 'normal'});
        expect(spoken[0].voice.name).toBe('Daniel');
        expect(speech.say('drop me', {priority: 'low'})).toBe(false);
        speech.say('next', {priority: 'high', voice: 'fr'});
        expect(synth.cancelled).toBe(1);
        expect(spoken.map(u => u.text)).toEqual(['one', 'next']);
        expect(spoken[1].voice.name).toBe('Amélie');
    });

    test('wiring: speaks during a started workout, silent at volume 0, preview uses the tone', () => {
        const {synth, Utterance, spoken} = fakeSynth();
        const svc = startVoiceCoach({xf, speech: createBrowserSpeech({synth, Utterance}), rng: () => 0});
        try {
            xf.dispatch('db:sources', {sources: {coachChattiness: 1, coachTone: 3}});
            xf.dispatch('db:workout', {workout: {intervals}});
            xf.dispatch('db:ftp', {ftp: FTP});
            xf.dispatch('db:volume', {volume: 0});
            xf.dispatch('db:watchStatus', {watchStatus: 'started'});
            xf.dispatch('db:workoutStatus', {workoutStatus: 'started'});
            xf.dispatch('db:elapsed', {elapsed: 1});
            xf.dispatch('db:lapTime', {lapTime: 299});
            expect(spoken).toHaveLength(0);

            xf.dispatch('db:volume', {volume: 80});
            xf.dispatch('db:elapsed', {elapsed: 290});
            xf.dispatch('db:lapTime', {lapTime: 10});
            expect(spoken.at(-1).text).toMatch(/4 minutes at 280 watts/);
            expect(spoken.at(-1).volume).toBeCloseTo(0.8);

            xf.dispatch('db:sources', {sources: {coachChattiness: 1, coachTone: 5}});
            xf.dispatch('ui:coachPreview');
            expect(PHRASES[5].next.map(s => s.replace('{desc}', '8 minutes at 280 watts'))).toContain(spoken.at(-1).text);

            xf.dispatch('db:watchStatus', {watchStatus: 'paused'});
            expect(synth.cancelled).toBeGreaterThan(0);
        } finally { svc.stop(); }
    });

    test('native Android TTS adapter caches voices and forwards speak/stop', async () => {
        const calls = [];
        let stopped = 0;
        const plugin = {
            getVoices: async () => ({voices: [{id: 'en-gb-x-rjs-local', name: 'English (UK) · local', lang: 'en-GB'}]}),
            speak: async opts => { calls.push(opts); return {spoken: true}; },
            stop: async () => { stopped += 1; },
            addListener: () => {},
        };
        const native = createNativeSpeech(plugin);
        expect(native.available()).toBe(true);
        await new Promise(r => setTimeout(r, 0));
        expect(native.voices()).toEqual([{id: 'en-gb-x-rjs-local', name: 'English (UK) · local', lang: 'en-GB'}]);
        native.say('Go now', {priority: 'high', voice: 'en-gb-x-rjs-local', volume: 0.75});
        expect(calls).toEqual([{text: 'Go now', priority: 'high', voice: 'en-gb-x-rjs-local', lang: 'en-GB', volume: 0.75}]);
        native.cancel();
        expect(stopped).toBe(1);
    });

    test('pcm16ToWav writes valid 44-byte RIFF/WAVE header', () => {
        const pcm = new Uint8Array([0, 0, 1, 0, 2, 0, 3, 0]);
        const wav = pcm16ToWav(pcm, 24000);
        expect(wav.byteLength).toBe(44 + pcm.byteLength);
        expect(String.fromCharCode(...wav.slice(0, 4))).toBe('RIFF');
        expect(String.fromCharCode(...wav.slice(8, 12))).toBe('WAVE');
        const dv = new DataView(wav.buffer);
        expect(dv.getUint32(24, true)).toBe(24000);
        expect(dv.getUint32(40, true)).toBe(pcm.byteLength);
    });

    test('Gemini TTS uses user key, caches repeated cues, and falls back to local speech when unconfigured or on error', async () => {
        const {synth, Utterance, spoken} = fakeSynth();
        const fallback = createBrowserSpeech({synth, Utterance});
        const origCreateUrl = URL.createObjectURL;
        const origRevokeUrl = URL.revokeObjectURL;
        URL.createObjectURL = () => 'blob:mock';
        URL.revokeObjectURL = () => {};
        try {
            // 1. No API key → immediate fallback to local speech
            const noKey = createGeminiSpeech({apiKey: '', fallback});
            noKey.say('Fallback line', {priority: 'high'});
            expect(spoken.at(-1).text).toBe('Fallback line');

            // 2. With user API key → calls Gemini API with header & caches repeated phrase
            let fetchCount = 0;
            let lastHeaders = null;
            const played = [];
            const fakeFetch = async (_url, init) => {
                fetchCount += 1;
                lastHeaders = init.headers;
                return {
                    ok: true,
                    json: async () => ({
                        candidates: [{content: {parts: [{inlineData: {mimeType: 'audio/L16;codec=pcm;rate=24000', data: 'AAAAAA=='}}]}}],
                    }),
                };
            };
            const createAudio = url => {
                const a = {
                    url,
                    volume: 1,
                    onended: null,
                    onerror: null,
                    pause() {},
                    play() {
                        played.push(url);
                        queueMicrotask(() => a.onended?.());
                        return Promise.resolve();
                    },
                };
                return /** @type {any} */ (a);
            };
            const gemini = createGeminiSpeech({apiKey: 'AIza-user-key', fallback, fetch: fakeFetch, createAudio});
            gemini.say('Halfway.', {priority: 'high', voice: 'Puck', tone: 2, volume: 0.9});
            await new Promise(r => setTimeout(r, 20));
            expect(fetchCount).toBe(1);
            expect(lastHeaders['x-goog-api-key']).toBe('AIza-user-key');
            expect(played).toHaveLength(1);

            // Second identical call hits in-memory cache (no second fetch)
            gemini.say('Halfway.', {priority: 'high', voice: 'Puck', tone: 2, volume: 0.9});
            await new Promise(r => setTimeout(r, 20));
            expect(fetchCount).toBe(1);
            expect(played).toHaveLength(2);

            // 3. HTTP error → falls back to local speech
            const failing = createGeminiSpeech({
                apiKey: 'AIza-bad-key',
                fallback,
                fetch: async () => ({ok: false, status: 403}),
                createAudio,
            });
            failing.say('Network failed', {priority: 'high'});
            await new Promise(r => setTimeout(r, 20));
            expect(spoken.at(-1).text).toBe('Network failed');
        } finally {
            URL.createObjectURL = origCreateUrl;
            URL.revokeObjectURL = origRevokeUrl;
        }
    });
});
