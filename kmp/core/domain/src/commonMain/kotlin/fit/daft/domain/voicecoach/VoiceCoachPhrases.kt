package fit.daft.domain.voicecoach

import fit.daft.domain.math.jsRoundInt
import kotlin.math.floor
import kotlin.random.Random

/**
 * Voice coach phrases ported from `src/voice-coach/phrases.js` with embedded English
 * defaults from `src/i18n/locales/en.js` (`vc.*` keys).
 */
enum class CoachMoment(val wireName: String) {
    NEXT("next"),
    NEXT_EASY("nextEasy"),
    GO("go"),
    RECAP_ON("recapOn"),
    RECAP_OVER("recapOver"),
    RECAP_UNDER("recapUnder"),
    HALFWAY("halfway"),
    LAST_MINUTE("lastMinute"),
    MOTIVATION("motivation"),
    DRIFT_HIGH("driftHigh"),
    DRIFT_LOW("driftLow"),
    DONE("done");

    companion object {
        fun fromWire(value: String?): CoachMoment? = entries.firstOrNull { it.wireName == value }
    }
}

data class ToneInfo(val key: Int, val label: String)

enum class SpokenDistance { METRES, KILOMETRES, MILES }

interface PhraseProvider {
    fun toneLabel(tone: Int): String
    fun chattinessLabel(chattiness: Int): String
    fun variants(tone: Int, moment: CoachMoment): List<String>
    fun seconds(n: Int): String
    fun minute(): String
    fun minutes(n: Int): String
    fun ramp(a: Int, b: Int): String
    fun atWatts(w: Int): String
    /** What to say in a run instead of [variants], where that would speak of watts. Empty: nothing of its own. */
    fun runVariants(tone: Int, moment: CoachMoment): List<String> = emptyList()
    fun pace(min: Int, sec: Int): String = if (sec == 0) "$min minutes" else "$min minutes $sec"
    fun atPace(p: String, imperial: Boolean): String = "at $p per ${if (imperial) "mile" else "kilometre"}"
    fun paceRamp(a: String, b: String, imperial: Boolean): String = "from $a to $b per ${if (imperial) "mile" else "kilometre"}"

    /** [amount] is written out: `800` metres, `1.2` kilometres or miles. */
    fun distance(amount: String, unit: SpokenDistance): String = "$amount ${unit.name.lowercase()}"
    fun atPercent(p: String): String
}

object EnglishPhraseProvider : PhraseProvider {
    private val toneLabels = listOf("Cheerleader", "Encouraging", "Coach", "Drill sergeant", "Roast")
    private val chattinessLabels = listOf("Off", "Intervals", "Plus recap", "Plus during")

    override fun toneLabel(tone: Int): String = toneLabels[VoiceCoachPhrases.cleanTone(tone) - 1]
    override fun chattinessLabel(chattiness: Int): String = chattinessLabels[cleanChattiness(chattiness)]
    override fun seconds(n: Int): String = fill("{n} seconds", mapOf("n" to n.toString()))
    override fun minute(): String = "1 minute"
    override fun minutes(n: Int): String = fill("{n} minutes", mapOf("n" to n.toString()))
    override fun ramp(a: Int, b: Int): String = fill("ramping from {a} to {b} watts", mapOf("a" to a.toString(), "b" to b.toString()))
    override fun atWatts(w: Int): String = fill("at {w} watts", mapOf("w" to w.toString()))
    override fun atPercent(p: String): String = fill("at {p} percent", mapOf("p" to p))

    private val table: Map<Pair<Int, CoachMoment>, List<String>> = mapOf(
        (1 to CoachMoment.NEXT) to listOf(
            "You're doing amazing! Next up: {desc}. You've totally got this!",
            "Great job so far! Coming up: {desc}. Let's shine!",
            "Look at you go! Next: {desc}. I believe in you!",
            "Wonderful! Get ready for {desc}. You're going to crush it!"
        ),
        (1 to CoachMoment.NEXT_EASY) to listOf(
            "Beautiful work! Next: {desc}. Enjoy it, you earned it!",
            "So proud of that! Coming up: {desc} to recover.",
            "Lovely! Next is {desc}. Breathe and smile.",
            "You were fantastic! Time for {desc}."
        ),
        (1 to CoachMoment.GO) to listOf(
            "Go, superstar!",
            "Here we go, you're brilliant!",
            "Go go go, you've got this!",
            "And go! Show them how it's done!"
        ),
        (1 to CoachMoment.RECAP_ON) to listOf(
            "Perfect! {avg} watts, right on target. You're a natural!",
            "Wow, {avg} watts, spot on! Absolutely brilliant!",
            "Nailed it! {avg} against {target}. So impressive!",
            "{avg} watts, exactly right. You make it look easy!"
        ),
        (1 to CoachMoment.RECAP_OVER) to listOf(
            "Incredible! {avg} watts, even above the {target} target!",
            "Look at that power! {avg} watts, {pct} percent. Amazing!",
            "{avg} watts! You went beyond the target, superstar!",
            "Above and beyond! {avg} against {target}. Wow!"
        ),
        (1 to CoachMoment.RECAP_UNDER) to listOf(
            "{avg} watts, that's still a great effort! Proud of you!",
            "Good work! {avg} against {target}, and every watt counts!",
            "{avg} watts. You kept going, and that's what matters!",
            "Nice effort, {avg} watts! You'll get even closer next time!"
        ),
        (1 to CoachMoment.HALFWAY) to listOf(
            "Halfway already! You're flying!",
            "Half done, and you look fantastic!",
            "Halfway there, keep shining!",
            "That's half! You're doing so well!"
        ),
        (1 to CoachMoment.LAST_MINUTE) to listOf(
            "One minute left, you're amazing!",
            "Last minute! Finish like the star you are!",
            "Just one more minute, you've got this!",
            "Final minute! So close, keep it up!"
        ),
        (1 to CoachMoment.MOTIVATION) to listOf(
            "You're looking so strong right now!",
            "Every pedal stroke is making you better!",
            "This is your ride, and you're owning it!",
            "I love this energy, keep it coming!",
            "You're tougher than you think, and it shows!"
        ),
        (1 to CoachMoment.DRIFT_HIGH) to listOf(
            "Ooh, lots of power! Ease off a touch to stay on target.",
            "You're so strong you're above target! Back off a little.",
            "Love the enthusiasm! Bring it down slightly.",
            "A bit over, superstar. Save some for later!"
        ),
        (1 to CoachMoment.DRIFT_LOW) to listOf(
            "You can do it! Lift the power a little.",
            "Just a touch more power and you're there!",
            "Come on, a little more, you're so close!",
            "Bring it up a bit, I know you've got it!"
        ),
        (1 to CoachMoment.DONE) to listOf(
            "Workout complete! You were absolutely amazing!",
            "All done! What a fantastic ride!",
            "You did it! So incredibly proud of you!",
            "Finished! That was brilliant from start to end!"
        ),
        (2 to CoachMoment.NEXT) to listOf(
            "Nice work. Next: {desc}. Settle in and find your rhythm.",
            "Coming up: {desc}. You're ready for this.",
            "Next: {desc}. Smooth and steady.",
            "Good riding. Get ready for {desc}."
        ),
        (2 to CoachMoment.NEXT_EASY) to listOf(
            "Well done. Next: {desc}. Spin it out.",
            "Good effort. Coming up: {desc} to recover.",
            "Next: {desc}. Relax your shoulders and breathe.",
            "That's the hard part done. Now {desc}."
        ),
        (2 to CoachMoment.GO) to listOf(
            "Go.",
            "Here we go.",
            "And go, smooth start.",
            "Let's go."
        ),
        (2 to CoachMoment.RECAP_ON) to listOf(
            "{avg} watts, right on target. Well done.",
            "Good one: {avg} against {target}.",
            "{avg} watts. Exactly where it should be.",
            "On target with {avg} watts. Nice control."
        ),
        (2 to CoachMoment.RECAP_OVER) to listOf(
            "{avg} watts, a bit above the {target} target. Strong.",
            "{avg} watts, {pct} percent. Feeling good today.",
            "Above target at {avg}. Keep some in reserve.",
            "{avg} against {target}. Plenty of power there."
        ),
        (2 to CoachMoment.RECAP_UNDER) to listOf(
            "{avg} watts against {target}. A little short, but solid work.",
            "{avg} watts, {pct} percent. Aim a bit higher on the next one.",
            "Slightly under at {avg}. You'll get the next one.",
            "{avg} watts. Not quite there, still good training."
        ),
        (2 to CoachMoment.HALFWAY) to listOf(
            "Halfway. Looking good.",
            "Half done. Keep it steady.",
            "That's halfway, stay smooth.",
            "Halfway there. Nice and relaxed."
        ),
        (2 to CoachMoment.LAST_MINUTE) to listOf(
            "One minute to go. Finish strong.",
            "Last minute. Stay with it.",
            "One minute left, you're nearly there.",
            "Final minute. Hold it."
        ),
        (2 to CoachMoment.MOTIVATION) to listOf(
            "Smooth pedal strokes. You're doing well.",
            "Stay relaxed and keep breathing.",
            "This is where the fitness comes from.",
            "Good rhythm. Keep it rolling.",
            "Steady and strong, that's the way."
        ),
        (2 to CoachMoment.DRIFT_HIGH) to listOf(
            "A little above target. Ease off slightly.",
            "Bit high, bring it down a touch.",
            "Over target. Settle back in.",
            "Easy, a few watts too many."
        ),
        (2 to CoachMoment.DRIFT_LOW) to listOf(
            "A little under. Lift it slightly.",
            "Bit low, add a few watts.",
            "Under target. Pick it up a touch.",
            "Bring the power up a little."
        ),
        (2 to CoachMoment.DONE) to listOf(
            "Workout done. Nice job today.",
            "That's it. Well ridden.",
            "All done. Good session.",
            "Finished. Time to recover."
        ),
        (3 to CoachMoment.NEXT) to listOf(
            "Next: {desc}, starting in 10 seconds.",
            "Coming up: {desc}.",
            "Next interval: {desc}.",
            "In 10 seconds: {desc}."
        ),
        (3 to CoachMoment.NEXT_EASY) to listOf(
            "Next: {desc}. Recovery.",
            "Coming up: {desc}, easy.",
            "Next interval: {desc}. Keep it light.",
            "In 10 seconds: {desc}."
        ),
        (3 to CoachMoment.GO) to listOf(
            "Go.",
            "Start.",
            "Now.",
            "Begin."
        ),
        (3 to CoachMoment.RECAP_ON) to listOf(
            "{avg} watts. On target.",
            "Average {avg}, target {target}. Good.",
            "{avg} watts, {pct} percent. On target.",
            "That one: {avg} watts. Within range."
        ),
        (3 to CoachMoment.RECAP_OVER) to listOf(
            "{avg} watts, {pct} percent of target. Above.",
            "Average {avg}, target {target}. Too high.",
            "{avg} watts. Over target, watch the pacing.",
            "That one: {avg} watts. Above range."
        ),
        (3 to CoachMoment.RECAP_UNDER) to listOf(
            "{avg} watts, {pct} percent of target. Under.",
            "Average {avg}, target {target}. Short.",
            "{avg} watts. Below target.",
            "That one: {avg} watts. Under range."
        ),
        (3 to CoachMoment.HALFWAY) to listOf(
            "Halfway.",
            "Half done.",
            "Halfway point.",
            "That's half."
        ),
        (3 to CoachMoment.LAST_MINUTE) to listOf(
            "One minute.",
            "Last minute.",
            "One minute remaining.",
            "Final minute."
        ),
        (3 to CoachMoment.MOTIVATION) to listOf(
            "Hold the target.",
            "Keep the cadence steady.",
            "Relax your upper body.",
            "Steady breathing.",
            "Stay focused."
        ),
        (3 to CoachMoment.DRIFT_HIGH) to listOf(
            "Above target. Ease off.",
            "Too high. Reduce power.",
            "Over target.",
            "Power high. Back off."
        ),
        (3 to CoachMoment.DRIFT_LOW) to listOf(
            "Below target. Increase power.",
            "Too low. Lift it.",
            "Under target.",
            "Power low. Pick it up."
        ),
        (3 to CoachMoment.DONE) to listOf(
            "Workout complete.",
            "Session done.",
            "That's the workout.",
            "Finished."
        ),
        (4 to CoachMoment.NEXT) to listOf(
            "{desc}. No excuses. Get ready.",
            "Next: {desc}. Eyes up, legs ready.",
            "{desc} coming. You will hold it.",
            "Listen up. {desc}. Ten seconds."
        ),
        (4 to CoachMoment.NEXT_EASY) to listOf(
            "{desc}. Recover. You'll need it.",
            "Next: {desc}. Don't get comfortable.",
            "{desc}. Breathe. Then we go again.",
            "Easy now: {desc}. It won't last."
        ),
        (4 to CoachMoment.GO) to listOf(
            "Go! Now!",
            "Move!",
            "Go! Hit it!",
            "Now! Drive!"
        ),
        (4 to CoachMoment.RECAP_ON) to listOf(
            "{avg} watts. On target. That's the standard.",
            "{avg} against {target}. Acceptable. Do it again.",
            "{avg} watts. Good. I expect nothing less.",
            "On target. {avg}. Don't let up."
        ),
        (4 to CoachMoment.RECAP_OVER) to listOf(
            "{avg} watts. Over target. Discipline, not ego.",
            "{avg} against {target}. Too hot. Follow the plan.",
            "{pct} percent. I said {target}, not {avg}.",
            "Above target. Control it next time."
        ),
        (4 to CoachMoment.RECAP_UNDER) to listOf(
            "{avg} watts. Under target. Not good enough.",
            "{avg} against {target}. You're better than that.",
            "{pct} percent. That's a miss. Fix it.",
            "Short. {avg} watts. Dig deeper next time."
        ),
        (4 to CoachMoment.HALFWAY) to listOf(
            "Halfway! Don't you dare quit!",
            "Half done! Hold it!",
            "Halfway! Stay on it!",
            "That's half! Keep driving!"
        ),
        (4 to CoachMoment.LAST_MINUTE) to listOf(
            "One minute! Empty the tank!",
            "Last minute! Hold it, hold it!",
            "Sixty seconds! No quitting now!",
            "Final minute! Push!"
        ),
        (4 to CoachMoment.MOTIVATION) to listOf(
            "Pain is temporary. Hold the line!",
            "Nobody's coming to save you. Pedal!",
            "You signed up for this. Deliver!",
            "Head down, legs turning. Go!",
            "Weakness is leaving the body. Keep going!"
        ),
        (4 to CoachMoment.DRIFT_HIGH) to listOf(
            "Too high! Back to target!",
            "Control the power! Down!",
            "Over! Follow the plan!",
            "Ease off! Now!"
        ),
        (4 to CoachMoment.DRIFT_LOW) to listOf(
            "Too low! Get it up!",
            "Power! Now!",
            "Under! Push harder!",
            "Lift it! Don't slack!"
        ),
        (4 to CoachMoment.DONE) to listOf(
            "Done. Dismissed.",
            "Workout complete. Recover and report back tomorrow.",
            "That's it. Earned, not given.",
            "Finished. Not bad, soldier."
        ),
        (5 to CoachMoment.NEXT) to listOf(
            "{desc}. Try not to fall apart this time.",
            "Next: {desc}. I've seen grandmas do this on a shopping bike.",
            "Coming up: {desc}. Don't panic, it's only pedalling.",
            "{desc}. Let's see how long until you start whining."
        ),
        (5 to CoachMoment.NEXT_EASY) to listOf(
            "{desc}. Your favourite part, obviously.",
            "Next: {desc}. Finally, something at your level.",
            "{desc}. Go on, have a little rest. Again.",
            "Recovery: {desc}. Your legs are thanking me, at least."
        ),
        (5 to CoachMoment.GO) to listOf(
            "Go. Any time now.",
            "Go. Or don't, I'm not your mum.",
            "Go. Pretend you're fast.",
            "Go. Try to look like a cyclist."
        ),
        (5 to CoachMoment.RECAP_ON) to listOf(
            "{avg} watts, on target. I'm genuinely shocked.",
            "{avg} against {target}. Even a broken clock is right twice a day.",
            "On target. Did someone else ride that one?",
            "{avg} watts. Fine. Don't let it go to your head."
        ),
        (5 to CoachMoment.RECAP_OVER) to listOf(
            "{avg} watts against {target}. Showing off for the trainer?",
            "{pct} percent. Bold. Let's see you pay for it later.",
            "Over target. Who are you trying to impress, the wall?",
            "{avg} watts. Too much. Pacing is clearly a mystery to you."
        ),
        (5 to CoachMoment.RECAP_UNDER) to listOf(
            "{avg} watts against {target}. Was that a warm-up?",
            "{pct} percent. The trainer did most of that work.",
            "{avg} watts. My phone charger puts out more.",
            "Under target. I've seen faster commutes."
        ),
        (5 to CoachMoment.HALFWAY) to listOf(
            "Halfway. Only half the suffering left.",
            "Half done. Still alive, apparently.",
            "Halfway. Don't get excited.",
            "That's half. Your face says otherwise."
        ),
        (5 to CoachMoment.LAST_MINUTE) to listOf(
            "One minute. You can survive one minute. Probably.",
            "Last minute. Try not to embarrass yourself.",
            "One minute left. Even you can manage that.",
            "Final minute. Dig in, if there's anything to dig."
        ),
        (5 to CoachMoment.MOTIVATION) to listOf(
            "Your pedal stroke looks like a washing machine.",
            "Somewhere, a pro is doing this while laughing.",
            "Breathe louder, I don't think the neighbours heard.",
            "Don't worry, the sweat makes you look faster.",
            "Keep going. Your ego is watching."
        ),
        (5 to CoachMoment.DRIFT_HIGH) to listOf(
            "Too high. Calm down, Pogačar.",
            "Over target. Saving it for nothing, I see.",
            "Easy, hero. That's not the plan.",
            "Above target. Pacing, look it up."
        ),
        (5 to CoachMoment.DRIFT_LOW) to listOf(
            "Too low. Are you texting?",
            "Under target. Did you fall asleep?",
            "Power, please. Any amount will do.",
            "Lift it. The trainer's getting bored."
        ),
        (5 to CoachMoment.DONE) to listOf(
            "Done. You survived. Barely.",
            "Workout over. Go lie on the floor.",
            "Finished. Not entirely embarrassing.",
            "That's it. Same time tomorrow, if you dare."
        )
    )

    override fun variants(tone: Int, moment: CoachMoment): List<String> =
        table[VoiceCoachPhrases.cleanTone(tone) to moment].orEmpty()
}

private val PLACEHOLDER_REGEX = Regex("""\{(\w+)\}""")

internal fun fill(template: String, values: Map<String, String>): String =
    PLACEHOLDER_REGEX.replace(template) { m -> values[m.groupValues[1]] ?: "" }

object VoiceCoachPhrases {
    val TONE_KEYS: List<Int> = listOf(1, 2, 3, 4, 5)

    fun cleanTone(tone: Int): Int = if (tone in 1..5) tone else 3

    fun cleanTone(tone: Double): Int {
        if (!tone.isFinite()) return 3
        val t = jsRoundInt(tone)
        return if (t in 1..5) t else 3
    }

    fun tones(provider: PhraseProvider = EnglishPhraseProvider): List<ToneInfo> =
        TONE_KEYS.map { ToneInfo(it, provider.toneLabel(it)) }

    fun toneLabel(tone: Int, provider: PhraseProvider = EnglishPhraseProvider): String =
        provider.toneLabel(cleanTone(tone))

    /**
     * Pick a variant (avoiding the last one used for this tone and moment) and fill placeholders.
     */
    /** Words of a bike, in the languages of the app. */
    private val BIKE_WORDS = Regex(
        "watt|power|pedal|\\bspin|trainer|bike|\\brid(e|ing|den)|p[ée]dal|puissance|v[ée]lo|\\broul|moulin|fiets|vermogen|trap|\\brit\\b|\\brijd|gereden|\\bdraai",
        RegexOption.IGNORE_CASE,
    )

    private fun runPhrases(provider: PhraseProvider, tone: Int, moment: CoachMoment): List<String> =
        provider.runVariants(tone, moment).ifEmpty {
            val all = provider.variants(tone, moment)
            all.filterNot { BIKE_WORDS.containsMatchIn(it) }.ifEmpty { all }
        }

    fun phrase(
        tone: Int,
        moment: CoachMoment,
        values: Map<String, String> = emptyMap(),
        rng: () -> Double = { Random.nextDouble() },
        last: MutableMap<String, Int>? = null,
        provider: PhraseProvider = EnglishPhraseProvider,
        run: Boolean = false,
    ): String {
        val t = cleanTone(tone)
        val list = if (run) runPhrases(provider, t, moment) else provider.variants(t, moment)
        if (list.isEmpty()) return ""
        val key = "$t:${moment.wireName}"
        var i = floor(rng() * list.size).toInt().mod(list.size)
        if (list.size > 1 && last?.get(key) == i) i = (i + 1) % list.size
        last?.put(key, i)
        return fill(list[i], values)
    }
}
