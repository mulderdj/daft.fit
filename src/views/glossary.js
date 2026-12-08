// @ts-check
//
// What the figures mean, in a few plain sentences each. <term-tips>
// (term-tips.js) shows them when a label is tapped. Labels are matched by
// their text (see LABELS), so a card only needs a <dt> with that text, or
// data-term="<key>" on any other element.
//

import { t } from '../i18n/index.js';

// the texts live in the locale files, as term.<key>.title and term.<key>.text
const KEYS = [
    'tss', 'if', 'np', 'xpower', 'bikescore', 'vi', 'kj', 'ftp', 'pctFtp', 'aboveFtp', 'cp',
    'wprime', 'wbal', 'matches', 'fit', 'fitness', 'fatigue', 'form', 'rampRate', 'ef',
    'decoupling', 'durability', 'fade', 'hrDrift', 'onTarget', 'diffTarget', 'vam', 'wkg',
    'gradient', 'height', 'category', 'load', 'done', 'hrv', 'restingHr', 'lthr', 'pace', 'gap',
    'ngp', 'rtss', 'thresholdPace', 'criticalSpeed', 'vdot', 'marathonShape', 'cadence',
    'stepLength', 'gct', 'gctBalance', 'verticalOscillation', 'verticalRatio', 'splits', 'rpe',
    'powerMatch', 'simulation', 'servers',
];

/** @type {Record<string, {title: string, text: string}>} */
const GLOSSARY = {};
for(const key of KEYS) {
    Object.defineProperty(GLOSSARY, key, {enumerable: true,
        get: () => ({title: t(`term.${key}.title`), text: t(`term.${key}.text`)})});
}

// label text (lower case, units in brackets dropped) → glossary key
const LABELS = {
    'tss': 'tss', 'training stress score': 'tss',
    'if': 'if', 'intensity factor': 'if',
    'np': 'np', 'normalized power': 'np',
    'xpower': 'xpower', 'bikescore': 'bikescore',
    'variability': 'vi', 'vi': 'vi', 'variability index': 'vi',
    'kj': 'kj', 'work': 'kj',
    'ftp': 'ftp', '% ftp': 'pctFtp', 'above ftp': 'aboveFtp',
    'cp': 'cp', 'critical power': 'cp',
    'w′': 'wprime', "w'": 'wprime',
    'w′bal': 'wbal', 'w′ balance': 'wbal', "w'bal": 'wbal',
    'matches': 'matches', 'fit': 'fit',
    'fitness': 'fitness', 'ctl': 'fitness',
    'fatigue': 'fatigue', 'atl': 'fatigue',
    'form': 'form', 'tsb': 'form',
    'ramp rate': 'rampRate', 'ramp': 'rampRate',
    'efficiency': 'ef', 'efficiency factor': 'ef', 'ef': 'ef',
    'decoupling': 'decoupling', 'power:hr drift': 'decoupling',
    'durability': 'durability',
    'fade': 'fade', 'hr drift': 'hrDrift',
    'on target': 'onTarget', '± target': 'diffTarget',
    'vam': 'vam', 'w/kg': 'wkg', 'average w/kg': 'wkg',
    'gradient': 'gradient', 'height': 'height', 'category': 'category',
    'load': 'load', '4-wk done': 'done',
    'hrv': 'hrv', 'resting hr': 'restingHr', 'resting heart rate': 'restingHr',
    'lthr': 'lthr', 'threshold hr': 'lthr', 'rpe': 'rpe',
    'pace': 'pace', 'gap': 'gap', 'ngp': 'ngp', 'rtss': 'rtss',
    'threshold pace': 'thresholdPace', 'threshold pace, running': 'thresholdPace',
    'critical speed': 'criticalSpeed', 'vdot': 'vdot', 'marathon shape': 'marathonShape',
    'cadence': 'cadence', 'step length': 'stepLength',
    'ground contact': 'gct', 'ground contact time': 'gct', 'gct': 'gct', 'gct balance': 'gctBalance',
    'vertical oscillation': 'verticalOscillation', 'vertical ratio': 'verticalRatio',
    'splits': 'splits',
};

/** @param {string | null | undefined} label */
function termKey(label) {
    const clean = String(label ?? '')
        .replace(/\s*\([^)]*\)\s*$/, '')        // "Efficiency (NP/HR)" → "efficiency"
        .replace(/\s+/g, ' ')
        .trim()
        .toLowerCase();
    if(!clean || clean.length > 30) return null;
    const key = LABELS[clean] ?? localKey(clean);
    return key && GLOSSARY[key] ? key : null;
}

// a label in the rider's language: a term's title, or a part of it ("Conditie · CTL")
/** @param {string} clean */
function localKey(clean) {
    for(const key of KEYS) {
        const title = t(`term.${key}.title`).toLowerCase();
        if(title === clean || title.split(' · ').includes(clean)) return key;
    }
    return null;
}

/** @param {string} key */
function termFor(key) {
    return GLOSSARY[key] ?? null;
}

export { GLOSSARY, LABELS, termKey, termFor };
