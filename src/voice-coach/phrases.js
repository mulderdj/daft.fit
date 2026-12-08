// @ts-check
//
// Voice coach phrases. The words live in the locale files as
// vc.p.<tone>.<moment>.<n>, so every language speaks the same moments.
//
// Five tones, gentlest to harshest; every tone has the same moments, with at
// least four variants each so a session doesn't repeat itself too soon.
// Placeholders: {desc} interval ("8 minutes at 280 watts"), {avg} average
// watts, {target} target watts, {pct} average as a percentage of target.
//

import { t as tr, getLocale } from '../i18n/index.js';

/** @typedef {1 | 2 | 3 | 4 | 5} Tone */
/** @typedef {'next' | 'nextEasy' | 'go' | 'recapOn' | 'recapOver' | 'recapUnder' |
 *   'halfway' | 'lastMinute' | 'motivation' | 'driftHigh' | 'driftLow' | 'done'} Moment */

const MOMENTS = /** @type {const} */ ([
    'next', 'nextEasy', 'go', 'recapOn', 'recapOver', 'recapUnder',
    'halfway', 'lastMinute', 'motivation', 'driftHigh', 'driftLow', 'done',
]);

// the tones, each with its name in the rider's language (vc.tone.<key>)
const TONES = Object.freeze(/** @type {const} */ ([1, 2, 3, 4, 5]).map(key =>
    Object.freeze({key, get label() { return tr(`vc.tone.${key}`); }})));

/**
 * The variants of a moment in a tone, in the rider's language: vc.p.<tone>.<moment>.<n>
 * in the locale files, counted from 0 until one is missing.
 * @param {number} tone @param {string} moment @param {string} [locale]
 * @returns {string[]}
 */
function variants(tone, moment, locale = getLocale()) {
    const out = [];
    for(let i = 0; ; i++) {
        const key = `vc.p.${tone}.${moment}.${i}`;
        const text = tr(key, undefined, locale);
        if(text === key) return out;
        out.push(text);
    }
}

/** PHRASES[tone][moment]: the variants, read in the rider's language each time
 * @type {Readonly<Record<Tone, Readonly<Record<Moment, string[]>>>>} */
const PHRASES = /** @type {any} */ (Object.freeze(Object.fromEntries(TONES.map(({key}) => [key,
    Object.freeze(Object.defineProperties({}, Object.fromEntries(MOMENTS.map(m =>
        [m, {get: () => variants(key, m), enumerable: true}]))))]))));

/**
 * @param {number} tone
 * @returns {Tone}
 */
function cleanTone(tone) {
    const t = Math.round(Number(tone));
    return /** @type {Tone} */ (t >= 1 && t <= 5 ? t : 3);
}

/** @param {number} tone */
function toneLabel(tone) {
    return tr(`vc.tone.${cleanTone(tone)}`);
}

/**
 * Pick a variant (avoiding the last one used for this tone and moment) and
 * fill its placeholders.
 * @param {number} tone
 * @param {Moment} moment
 * @param {Record<string, string | number>} [values]
 * @param {{rng?: () => number, last?: Map<string, number>}} [opts]
 */
function phrase(tone, moment, values = {}, opts = {}) {
    const t = cleanTone(tone);
    const list = variants(t, moment);
    const rng = opts.rng ?? Math.random;
    const key = `${t}:${moment}`;
    let i = Math.floor(rng() * list.length) % list.length;
    if(list.length > 1 && opts.last?.get(key) === i) i = (i + 1) % list.length;
    opts.last?.set(key, i);
    return list[i].replace(/\{(\w+)\}/g, (_, k) => String(values[k] ?? ''));
}

export { TONES, MOMENTS, PHRASES, cleanTone, toneLabel, phrase };
