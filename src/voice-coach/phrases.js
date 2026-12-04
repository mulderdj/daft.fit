// @ts-check
//
// Voice coach phrase lists (English).
//
// Five tones, gentlest to harshest; every tone has the same moments, with at
// least four variants each so a session doesn't repeat itself too soon.
// Placeholders: {desc} interval ("8 minutes at 280 watts"), {avg} average
// watts, {target} target watts, {pct} average as a percentage of target.
//

/** @typedef {1 | 2 | 3 | 4 | 5} Tone */
/** @typedef {'next' | 'nextEasy' | 'go' | 'recapOn' | 'recapOver' | 'recapUnder' |
 *   'halfway' | 'lastMinute' | 'motivation' | 'driftHigh' | 'driftLow' | 'done'} Moment */

const TONES = /** @type {const} */ ([
    {key: 1, label: 'Cheerleader'},
    {key: 2, label: 'Encouraging'},
    {key: 3, label: 'Coach'},
    {key: 4, label: 'Drill sergeant'},
    {key: 5, label: 'Roast'},
]);

const MOMENTS = /** @type {const} */ ([
    'next', 'nextEasy', 'go', 'recapOn', 'recapOver', 'recapUnder',
    'halfway', 'lastMinute', 'motivation', 'driftHigh', 'driftLow', 'done',
]);

/** @type {Record<Tone, Record<Moment, string[]>>} */
const PHRASES = {
    1: {
        next: [
            "You're doing amazing! Next up: {desc}. You've totally got this!",
            "Great job so far! Coming up: {desc}. Let's shine!",
            "Look at you go! Next: {desc}. I believe in you!",
            "Wonderful! Get ready for {desc}. You're going to crush it!",
        ],
        nextEasy: [
            "Beautiful work! Next: {desc}. Enjoy it, you earned it!",
            "So proud of that! Coming up: {desc} to recover.",
            "Lovely! Next is {desc}. Breathe and smile.",
            "You were fantastic! Time for {desc}.",
        ],
        go: ["Go, superstar!", "Here we go, you're brilliant!", "Go go go, you've got this!", "And go! Show them how it's done!"],
        recapOn: [
            "Perfect! {avg} watts, right on target. You're a natural!",
            "Wow, {avg} watts, spot on! Absolutely brilliant!",
            "Nailed it! {avg} against {target}. So impressive!",
            "{avg} watts, exactly right. You make it look easy!",
        ],
        recapOver: [
            "Incredible! {avg} watts, even above the {target} target!",
            "Look at that power! {avg} watts, {pct} percent. Amazing!",
            "{avg} watts! You went beyond the target, superstar!",
            "Above and beyond! {avg} against {target}. Wow!",
        ],
        recapUnder: [
            "{avg} watts, that's still a great effort! Proud of you!",
            "Good work! {avg} against {target}, and every watt counts!",
            "{avg} watts. You kept going, and that's what matters!",
            "Nice effort, {avg} watts! You'll get even closer next time!",
        ],
        halfway: ["Halfway already! You're flying!", "Half done, and you look fantastic!", "Halfway there, keep shining!", "That's half! You're doing so well!"],
        lastMinute: ["One minute left, you're amazing!", "Last minute! Finish like the star you are!", "Just one more minute, you've got this!", "Final minute! So close, keep it up!"],
        motivation: [
            "You're looking so strong right now!",
            "Every pedal stroke is making you better!",
            "This is your ride, and you're owning it!",
            "I love this energy, keep it coming!",
            "You're tougher than you think, and it shows!",
        ],
        driftHigh: ["Ooh, lots of power! Ease off a touch to stay on target.", "You're so strong you're above target! Back off a little.", "Love the enthusiasm! Bring it down slightly.", "A bit over, superstar. Save some for later!"],
        driftLow: ["You can do it! Lift the power a little.", "Just a touch more power and you're there!", "Come on, a little more, you're so close!", "Bring it up a bit, I know you've got it!"],
        done: ["Workout complete! You were absolutely amazing!", "All done! What a fantastic ride!", "You did it! So incredibly proud of you!", "Finished! That was brilliant from start to end!"],
    },
    2: {
        next: [
            "Nice work. Next: {desc}. Settle in and find your rhythm.",
            "Coming up: {desc}. You're ready for this.",
            "Next: {desc}. Smooth and steady.",
            "Good riding. Get ready for {desc}.",
        ],
        nextEasy: [
            "Well done. Next: {desc}. Spin it out.",
            "Good effort. Coming up: {desc} to recover.",
            "Next: {desc}. Relax your shoulders and breathe.",
            "That's the hard part done. Now {desc}.",
        ],
        go: ["Go.", "Here we go.", "And go, smooth start.", "Let's go."],
        recapOn: [
            "{avg} watts, right on target. Well done.",
            "Good one: {avg} against {target}.",
            "{avg} watts. Exactly where it should be.",
            "On target with {avg} watts. Nice control.",
        ],
        recapOver: [
            "{avg} watts, a bit above the {target} target. Strong.",
            "{avg} watts, {pct} percent. Feeling good today.",
            "Above target at {avg}. Keep some in reserve.",
            "{avg} against {target}. Plenty of power there.",
        ],
        recapUnder: [
            "{avg} watts against {target}. A little short, but solid work.",
            "{avg} watts, {pct} percent. Aim a bit higher on the next one.",
            "Slightly under at {avg}. You'll get the next one.",
            "{avg} watts. Not quite there, still good training.",
        ],
        halfway: ["Halfway. Looking good.", "Half done. Keep it steady.", "That's halfway, stay smooth.", "Halfway there. Nice and relaxed."],
        lastMinute: ["One minute to go. Finish strong.", "Last minute. Stay with it.", "One minute left, you're nearly there.", "Final minute. Hold it."],
        motivation: [
            "Smooth pedal strokes. You're doing well.",
            "Stay relaxed and keep breathing.",
            "This is where the fitness comes from.",
            "Good rhythm. Keep it rolling.",
            "Steady and strong, that's the way.",
        ],
        driftHigh: ["A little above target. Ease off slightly.", "Bit high, bring it down a touch.", "Over target. Settle back in.", "Easy, a few watts too many."],
        driftLow: ["A little under. Lift it slightly.", "Bit low, add a few watts.", "Under target. Pick it up a touch.", "Bring the power up a little."],
        done: ["Workout done. Nice job today.", "That's it. Well ridden.", "All done. Good session.", "Finished. Time to recover."],
    },
    3: {
        next: [
            "Next: {desc}, starting in 10 seconds.",
            "Coming up: {desc}.",
            "Next interval: {desc}.",
            "In 10 seconds: {desc}.",
        ],
        nextEasy: [
            "Next: {desc}. Recovery.",
            "Coming up: {desc}, easy.",
            "Next interval: {desc}. Keep it light.",
            "In 10 seconds: {desc}.",
        ],
        go: ["Go.", "Start.", "Now.", "Begin."],
        recapOn: [
            "{avg} watts. On target.",
            "Average {avg}, target {target}. Good.",
            "{avg} watts, {pct} percent. On target.",
            "That one: {avg} watts. Within range.",
        ],
        recapOver: [
            "{avg} watts, {pct} percent of target. Above.",
            "Average {avg}, target {target}. Too high.",
            "{avg} watts. Over target, watch the pacing.",
            "That one: {avg} watts. Above range.",
        ],
        recapUnder: [
            "{avg} watts, {pct} percent of target. Under.",
            "Average {avg}, target {target}. Short.",
            "{avg} watts. Below target.",
            "That one: {avg} watts. Under range.",
        ],
        halfway: ["Halfway.", "Half done.", "Halfway point.", "That's half."],
        lastMinute: ["One minute.", "Last minute.", "One minute remaining.", "Final minute."],
        motivation: [
            "Hold the target.",
            "Keep the cadence steady.",
            "Relax your upper body.",
            "Steady breathing.",
            "Stay focused.",
        ],
        driftHigh: ["Above target. Ease off.", "Too high. Reduce power.", "Over target.", "Power high. Back off."],
        driftLow: ["Below target. Increase power.", "Too low. Lift it.", "Under target.", "Power low. Pick it up."],
        done: ["Workout complete.", "Session done.", "That's the workout.", "Finished."],
    },
    4: {
        next: [
            "{desc}. No excuses. Get ready.",
            "Next: {desc}. Eyes up, legs ready.",
            "{desc} coming. You will hold it.",
            "Listen up. {desc}. Ten seconds.",
        ],
        nextEasy: [
            "{desc}. Recover. You'll need it.",
            "Next: {desc}. Don't get comfortable.",
            "{desc}. Breathe. Then we go again.",
            "Easy now: {desc}. It won't last.",
        ],
        go: ["Go! Now!", "Move!", "Go! Hit it!", "Now! Drive!"],
        recapOn: [
            "{avg} watts. On target. That's the standard.",
            "{avg} against {target}. Acceptable. Do it again.",
            "{avg} watts. Good. I expect nothing less.",
            "On target. {avg}. Don't let up.",
        ],
        recapOver: [
            "{avg} watts. Over target. Discipline, not ego.",
            "{avg} against {target}. Too hot. Follow the plan.",
            "{pct} percent. I said {target}, not {avg}.",
            "Above target. Control it next time.",
        ],
        recapUnder: [
            "{avg} watts. Under target. Not good enough.",
            "{avg} against {target}. You're better than that.",
            "{pct} percent. That's a miss. Fix it.",
            "Short. {avg} watts. Dig deeper next time.",
        ],
        halfway: ["Halfway! Don't you dare quit!", "Half done! Hold it!", "Halfway! Stay on it!", "That's half! Keep driving!"],
        lastMinute: ["One minute! Empty the tank!", "Last minute! Hold it, hold it!", "Sixty seconds! No quitting now!", "Final minute! Push!"],
        motivation: [
            "Pain is temporary. Hold the line!",
            "Nobody's coming to save you. Pedal!",
            "You signed up for this. Deliver!",
            "Head down, legs turning. Go!",
            "Weakness is leaving the body. Keep going!",
        ],
        driftHigh: ["Too high! Back to target!", "Control the power! Down!", "Over! Follow the plan!", "Ease off! Now!"],
        driftLow: ["Too low! Get it up!", "Power! Now!", "Under! Push harder!", "Lift it! Don't slack!"],
        done: ["Done. Dismissed.", "Workout complete. Recover and report back tomorrow.", "That's it. Earned, not given.", "Finished. Not bad, soldier."],
    },
    5: {
        next: [
            "{desc}. Try not to fall apart this time.",
            "Next: {desc}. I've seen grandmas do this on a shopping bike.",
            "Coming up: {desc}. Don't panic, it's only pedalling.",
            "{desc}. Let's see how long until you start whining.",
        ],
        nextEasy: [
            "{desc}. Your favourite part, obviously.",
            "Next: {desc}. Finally, something at your level.",
            "{desc}. Go on, have a little rest. Again.",
            "Recovery: {desc}. Your legs are thanking me, at least.",
        ],
        go: ["Go. Any time now.", "Go. Or don't, I'm not your mum.", "Go. Pretend you're fast.", "Go. Try to look like a cyclist."],
        recapOn: [
            "{avg} watts, on target. I'm genuinely shocked.",
            "{avg} against {target}. Even a broken clock is right twice a day.",
            "On target. Did someone else ride that one?",
            "{avg} watts. Fine. Don't let it go to your head.",
        ],
        recapOver: [
            "{avg} watts against {target}. Showing off for the trainer?",
            "{pct} percent. Bold. Let's see you pay for it later.",
            "Over target. Who are you trying to impress, the wall?",
            "{avg} watts. Too much. Pacing is clearly a mystery to you.",
        ],
        recapUnder: [
            "{avg} watts against {target}. Was that a warm-up?",
            "{pct} percent. The trainer did most of that work.",
            "{avg} watts. My phone charger puts out more.",
            "Under target. I've seen faster commutes.",
        ],
        halfway: ["Halfway. Only half the suffering left.", "Half done. Still alive, apparently.", "Halfway. Don't get excited.", "That's half. Your face says otherwise."],
        lastMinute: ["One minute. You can survive one minute. Probably.", "Last minute. Try not to embarrass yourself.", "One minute left. Even you can manage that.", "Final minute. Dig in, if there's anything to dig."],
        motivation: [
            "Your pedal stroke looks like a washing machine.",
            "Somewhere, a pro is doing this while laughing.",
            "Breathe louder, I don't think the neighbours heard.",
            "Don't worry, the sweat makes you look faster.",
            "Keep going. Your ego is watching.",
        ],
        driftHigh: ["Too high. Calm down, Pogačar.", "Over target. Saving it for nothing, I see.", "Easy, hero. That's not the plan.", "Above target. Pacing, look it up."],
        driftLow: ["Too low. Are you texting?", "Under target. Did you fall asleep?", "Power, please. Any amount will do.", "Lift it. The trainer's getting bored."],
        done: ["Done. You survived. Barely.", "Workout over. Go lie on the floor.", "Finished. Not entirely embarrassing.", "That's it. Same time tomorrow, if you dare."],
    },
};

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
    return TONES.find(t => t.key === cleanTone(tone))?.label ?? 'Coach';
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
    const list = PHRASES[t][moment];
    const rng = opts.rng ?? Math.random;
    const key = `${t}:${moment}`;
    let i = Math.floor(rng() * list.length) % list.length;
    if(list.length > 1 && opts.last?.get(key) === i) i = (i + 1) % list.length;
    opts.last?.set(key, i);
    return list[i].replace(/\{(\w+)\}/g, (_, k) => String(values[k] ?? ''));
}

export { TONES, MOMENTS, PHRASES, cleanTone, toneLabel, phrase };
