// @ts-check
//
// Voice coach wiring: feeds the coach one snapshot per ride second while a
// workout runs and speaks what it returns.
//
// Settings live in `sources` (this device's settings):
//   coachChattiness  0 off, 1 intervals, 2 + recap, 3 + during (default 0)
//   coachTone        1 cheerleader … 5 roast (default 3)
//   coachVoice       the chosen voice id, '' for the device's voice in the rider's language
// Speech volume follows the app's sound volume (0 = silent).
//

import { xf as defaultXf } from '../functions.js';
import { createCoach, speakDuration } from './coach.js';
import { t } from '../i18n/index.js';
import { createBrowserSpeech } from './speech.js';
import { phrase } from './phrases.js';

/**
 * @param {{xf?: typeof defaultXf, speech?: ReturnType<typeof createBrowserSpeech>, rng?: () => number}} [options]
 */
function startVoiceCoach(options = {}) {
    const bus = options.xf ?? defaultXf;
    const speech = options.speech ?? createBrowserSpeech();
    const coach = createCoach({rng: options.rng});
    const abortController = new AbortController();
    const signal = {signal: abortController.signal};

    let voice = '';
    let tone = 3;
    let volume = 0;
    let workout = null;
    let ftp = 200;
    let elapsed = 0;
    let intervalIndex = 0;
    let lapTime = 0;
    let power = 0;
    let powerTarget = 0;
    let workoutStatus = 'stopped';
    let watchStatus = 'stopped';

    /** @param {{text: string, priority: 'high' | 'normal' | 'low'}[]} lines */
    function speak(lines) {
        if(!(volume > 0)) return;
        for(const l of lines) speech.say(l.text, {priority: l.priority, voice, volume: volume / 100});
    }

    function tick() {
        if(workoutStatus !== 'started' || watchStatus !== 'started') return;
        speak(coach.tick({
            elapsed,
            intervalIndex,
            lapTime,
            intervals: workout?.intervals ?? [],
            ftp,
            power,
            powerTarget,
        }));
    }

    bus.sub('db:sources', s => {
        if(!s) return;
        coach.configure({chattiness: s.coachChattiness ?? 0, tone: s.coachTone ?? 3});
        tone = s.coachTone ?? 3;
        voice = typeof s.coachVoice === 'string' ? s.coachVoice : '';
        if(!(Number(s.coachChattiness) > 0)) speech.cancel();
    }, signal);
    bus.sub('db:volume', x => { volume = Number.isFinite(x) ? x : 0; }, signal);
    bus.sub('db:workout', w => { workout = w; coach.reset(); }, signal);
    bus.sub('db:ftp', x => { if(Number(x) > 0) ftp = Number(x); }, signal);
    bus.sub('db:power1s', x => { power = Number(x) || 0; }, signal);
    bus.sub('db:powerTarget', x => { powerTarget = Number(x) || 0; }, signal);
    bus.sub('db:elapsed', x => { elapsed = Number(x) || 0; }, signal);
    bus.sub('db:lapTime', x => { lapTime = Number(x) || 0; tick(); }, signal);
    bus.sub('db:intervalIndex', x => { intervalIndex = Number(x) || 0; tick(); }, signal);

    bus.sub('db:workoutStatus', status => {
        workoutStatus = status;
        if(status === 'done') speak(coach.done());
        if(status === 'stopped') coach.reset();
    }, signal);
    bus.sub('db:watchStatus', status => {
        watchStatus = status;
        if(status === 'paused') speech.cancel();
        if(status === 'stopped') {
            speech.cancel();
            coach.reset();
        }
    }, signal);

    // Settings → Preview: a sample line in the chosen tone and voice.
    bus.sub('ui:coachPreview', () => {
        speech.say(phrase(tone, 'next', {desc: `${speakDuration(480)} ${t('vc.atWatts', {w: 280})}`}), {
            priority: 'high',
            voice,
            volume: volume > 0 ? volume / 100 : 0.8,
        });
    }, signal);

    return Object.freeze({
        stop: () => { speech.cancel(); abortController.abort(); },
        speech,
    });
}

export { startVoiceCoach };
