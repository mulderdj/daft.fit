// @ts-check
//
// What the figures mean, in a few plain sentences each. <term-tips>
// (term-tips.js) shows them when a label is tapped. Labels are matched by
// their text (see LABELS), so a card only needs a <dt> with that text, or
// data-term="<key>" on any other element.
//

/** @type {Record<string, {title: string, text: string}>} */
const GLOSSARY = {
    tss: {title: 'TSS · Training Stress Score',
        text: 'How much a session took out of you, in one number. An hour flat out at FTP is 100. From power (NP and IF) when there is power; otherwise from heart rate, your RPE or an estimate from duration and sport.'},
    if: {title: 'IF · Intensity Factor',
        text: 'NP divided by FTP: how hard the session was for you. Around 0.65–0.75 is endurance, 0.75–0.85 tempo, 0.85–0.95 sweet spot and threshold work, and about 1.00 an all-out hour or a race.'},
    np: {title: 'NP · Normalized Power',
        text: 'The steady power that would have cost the same as this ride. Hard surges cost more than their average suggests, so NP is above average power when the ride was uneven and close to it when it was steady.'},
    xpower: {title: 'xPower',
        text: 'Like NP: the steady power that would have cost the same, weighting recent seconds more (a 25 s exponential average). Used for BikeScore.'},
    bikescore: {title: 'BikeScore',
        text: 'Load from xPower, scaled like TSS: an hour at FTP is about 100.'},
    vi: {title: 'Variability · VI',
        text: 'NP divided by average power. 1.00–1.05 is a steady ride (a time trial, ERG work); above 1.10 means surges, like a group ride or race.'},
    kj: {title: 'kJ · work',
        text: 'The work you put into the pedals, in kilojoules. Because the body is about 22–25 % efficient, it is close to the kilocalories burned.'},
    ftp: {title: 'FTP · Functional Threshold Power',
        text: 'The power you can hold for about an hour. Zones, IF, TSS and workout targets are set from it.'},
    pctFtp: {title: '% FTP',
        text: 'Average power as a share of your FTP.'},
    aboveFtp: {title: 'Above FTP',
        text: 'The work done above FTP, in kJ: the hard part of the ride, the part that empties W′.'},
    cp: {title: 'CP · Critical Power',
        text: 'The highest power you can keep up for a long time without tiring quickly, fitted from your best 2 to 20 minute efforts of the last 90 days. Usually a little above FTP.'},
    wprime: {title: 'W′ · W prime',
        text: 'The energy, in kJ, you can spend above CP before you have to ease off. It runs down above CP and refills below it.'},
    wbal: {title: 'W′ balance',
        text: 'What is left of your W′ during the ride. Near zero means you were close to your limit; it refills when you ride below CP.'},
    matches: {title: 'Matches',
        text: 'Hard efforts that took a large bite (2 kJ or more) out of W′ before you eased off: the matches you burnt.'},
    fit: {title: 'Fit (R²)',
        text: 'How well your best efforts follow the CP model: 1 is a perfect fit. Below about 0.95 the CP and W′ are less certain; a few more all-out efforts of 3 to 20 minutes help.'},
    fitness: {title: 'Fitness · CTL',
        text: 'Your training load over the last six weeks (42-day average of daily TSS). It rises slowly with steady training.'},
    fatigue: {title: 'Fatigue · ATL',
        text: 'Your training load over the last week (7-day average of daily TSS). It rises and falls quickly.'},
    form: {title: 'Form · TSB',
        text: 'Fitness minus fatigue. Below about −30 is a lot of strain, −10 to −30 productive training, around zero fresh, and +5 to +25 rested, as before a race.'},
    rampRate: {title: 'Ramp rate',
        text: 'How fast fitness (CTL) is rising, per week. Up to about 5 a week is sustainable for most athletes; much more risks overreaching.'},
    ef: {title: 'Efficiency factor · EF',
        text: 'NP divided by average heart rate: how much power you get per heartbeat. On similar rides, a rising EF means better aerobic fitness.'},
    decoupling: {title: 'Decoupling',
        text: 'How much your heart rate drifted up against your power from the first half of a steady ride to the second. Under 5 % means your aerobic fitness covers that duration well.'},
    durability: {title: 'Durability',
        text: 'Your best 5 and 20 minute power after you have already done 1,000, 2,000 or 3,000 kJ of work, against when you were fresh. The closer, the more durable.'},
    fade: {title: 'Fade',
        text: 'Average power in the second half of the interval against the first half. A few percent down is normal; a large drop means it started too hard.'},
    hrDrift: {title: 'HR drift',
        text: 'Average heart rate in the second half of the interval against the first half, in beats per minute.'},
    onTarget: {title: 'On target',
        text: 'The share of the interval spent within 5 % (at least 5 W) of the target power.'},
    diffTarget: {title: '± target',
        text: 'Average power minus the target power of the rep.'},
    vam: {title: 'VAM',
        text: 'Velocità ascensionale media: metres climbed per hour. About 600–900 is a steady climb for most riders; 1,500 and up is a strong rider going hard.'},
    wkg: {title: 'W/kg',
        text: 'Power per kilogram of body weight: what counts on climbs. Average power divided by your weight.'},
    gradient: {title: 'Gradient',
        text: 'The climb\'s average steepness (height ÷ length), and the steepest 100 m.'},
    height: {title: 'Height',
        text: 'Metres climbed from the foot of the climb to the top, from the smoothed altitude.'},
    category: {title: 'Climb category',
        text: 'From length (m) × average gradient (%), as Strava and most head units score it: Cat 4 from 8,000, Cat 3 from 16,000, Cat 2 from 32,000, Cat 1 from 64,000 and HC from 80,000. Shorter or gentler climbs get no category.'},
    load: {title: 'Load',
        text: 'The load you completed against the load you planned, over the last four weeks.'},
    done: {title: '4-week compliance',
        text: 'The planned workouts you completed in the last four weeks, against the ones that were due.'},
    hrv: {title: 'HRV · heart rate variability',
        text: 'How much the time between heartbeats varies overnight, in ms. Higher than your own normal range usually means well recovered; clearly lower means stress, illness or fatigue. Compare it only with your own values.'},
    restingHr: {title: 'Resting heart rate',
        text: 'Your lowest heart rate at rest. A few beats above your normal often comes with fatigue, illness, heat or alcohol.'},
    lthr: {title: 'LTHR · threshold heart rate',
        text: 'The heart rate you can hold for about an hour. Heart-rate zones and load from heart rate are set from it.'},
    pace: {title: 'Pace',
        text: 'Time per kilometre while moving (stops left out). Lower is faster.'},
    gap: {title: 'GAP · grade-adjusted pace',
        text: 'Your pace as if the run were flat: uphill counts faster, downhill a little slower, by the energy cost of running on a gradient (Minetti, 2002). It lets you compare hilly and flat runs.'},
    ngp: {title: 'NGP · normalized graded pace',
        text: 'Grade-adjusted pace weighted the way NP weights power, so surges and hills count for what they cost. Used for the run\'s load (rTSS).'},
    rtss: {title: 'rTSS · running training stress',
        text: 'The load of a run from pace: moving hours × (NGP ÷ threshold pace)² × 100. An hour at threshold pace is 100, like TSS on the bike.'},
    thresholdPace: {title: 'Threshold pace',
        text: 'The pace you can hold for about an hour, a little slower than your 10 km race pace. Set it in Profile & Thresholds, or take the estimate from your runs (heart rate against grade-adjusted pace, read at your running threshold heart rate).'},
    criticalSpeed: {title: 'Critical speed · D′',
        text: 'The fastest pace you can keep up for a long time without tiring ever faster, about the pace of a 30–60 minute race; the running counterpart of critical power. D′ is how far you can run faster than it before you have to slow down. Both come from your best efforts of 3 to 20 minutes.'},
    vdot: {title: 'VDOT',
        text: 'Jack Daniels\' measure of running fitness: the VO2max your race times or paces stand for. Here from each run\'s grade-adjusted pace against its heart rate (the way Runalyze does), so easy runs count too. One point is about 1–2 % faster at every distance.'},
    marathonShape: {title: 'Marathon shape',
        text: 'How trained you are for long races, after Runalyze: two thirds weekly kilometres over the last 26 weeks, one third long runs over 13 km in the last 70 days, against what your VDOT asks for. 100 % is enough for a marathon, about 43 % for a half, 17 % for a 10 km. A rule of thumb, not science.'},
    cadence: {title: 'Cadence',
        text: 'On the bike, pedal turns per minute (rpm). On a run, steps per minute (spm): most runners land between 160 and 190; a few more steps often means less overstriding.'},
    stepLength: {title: 'Step length',
        text: 'The distance from one foot landing to the other, in metres. Speed is cadence × step length.'},
    gct: {title: 'Ground contact time',
        text: 'How long each foot stays on the ground per step, in milliseconds. Shorter at faster paces; most runners are between 200 and 300 ms.'},
    gctBalance: {title: 'GCT balance',
        text: 'Ground contact time of the left foot as a share of both. 50 % is even; a lasting difference of more than about 2 % can point to an imbalance or a niggle.'},
    verticalOscillation: {title: 'Vertical oscillation',
        text: 'How far your body bounces up and down with each step, in centimetres. Less bounce usually means less wasted energy; 6–13 cm is common.'},
    verticalRatio: {title: 'Vertical ratio',
        text: 'Vertical oscillation ÷ step length, in %. Lower is more economical; under about 8 % is good.'},
    splits: {title: 'Splits',
        text: 'Each kilometre on its own: pace, grade-adjusted pace, heart rate, cadence and metres up and down.'},
    rpe: {title: 'RPE · rating of perceived exertion',
        text: 'How hard the session felt, from 1 (very easy) to 10 (maximal). Used for the load when there is no power or heart rate.'},
};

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
    const key = LABELS[clean];
    return key && GLOSSARY[key] ? key : null;
}

/** @param {string} key */
function termFor(key) {
    return GLOSSARY[key] ?? null;
}

export { GLOSSARY, LABELS, termKey, termFor };
