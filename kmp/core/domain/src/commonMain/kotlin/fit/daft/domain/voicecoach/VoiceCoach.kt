package fit.daft.domain.voicecoach

import fit.daft.domain.math.formatJsNumber
import fit.daft.domain.math.jsRound
import fit.daft.domain.math.jsRoundInt
import fit.daft.domain.model.ActivityKind
import fit.daft.domain.model.WorkoutInterval
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.random.Random

/**
 * Pure voice-coach rule engine ported from `src/voice-coach/coach.js`.
 * Decides what to say and when; no audio/TTS I/O here.
 */
enum class CoachPriority(val wireName: String) {
    HIGH("high"),
    NORMAL("normal"),
    LOW("low"),
}

data class CoachLine(
    val moment: CoachMoment,
    val text: String,
    val priority: CoachPriority,
)

data class ChattinessInfo(val key: Int, val label: String)

data class IntervalDescription(
    val duration: Double,
    val target: Int?,
    val slope: Double?,
    val work: Boolean,
    val desc: String,
    /** A run's target speed, m/s. */
    val speed: Double? = null,
)

data class CoachSnapshot(
    val elapsed: Int,
    val intervalIndex: Int,
    val lapTime: Double,
    val intervals: List<WorkoutInterval>,
    val ftp: Double,
    val power: Double,
    val powerTarget: Double? = null,
    /** Set in a run: its targets are paces. */
    val run: RunCoaching? = null,
)

/** What the coach needs in a run: the rider's threshold pace, their speed now and their unit. */
data class RunCoaching(
    val thresholdPaceSecPerKm: Double?,
    val speedMps: Double?,
    val imperial: Boolean = false,
)

fun cleanChattiness(chattiness: Int): Int = if (chattiness in 0..3) chattiness else 0

fun cleanChattiness(chattiness: Double): Int {
    if (!chattiness.isFinite()) return 0
    val c = jsRoundInt(chattiness)
    return if (c in 0..3) c else 0
}

fun chattinessLabel(chattiness: Int, provider: PhraseProvider = EnglishPhraseProvider): String =
    provider.chattinessLabel(cleanChattiness(chattiness))

fun speakDuration(seconds: Double, provider: PhraseProvider = EnglishPhraseProvider): String {
    val s = max(0, jsRoundInt(seconds))
    val m = s / 60
    val r = s % 60
    val mins = if (m == 1) provider.minute() else provider.minutes(m)
    if (m == 0) return provider.seconds(r)
    if (r == 0) return mins
    return "$mins ${provider.seconds(r)}"
}

private const val WATTS_FROM = 10.0
private const val WORK_IF = 0.75
/** An easy run is already at three quarters of threshold pace, so work starts higher than on a bike. */
private const val RUN_WORK_IF = 0.88
private const val METERS_PER_MILE = 1609.344
private const val WORK_SLOPE = 3.0
private const val ANNOUNCE_AT = 10.0
private const val RECAP_DELAY = 3
private const val RECAP_MIN = 30.0
private const val HALFWAY_MIN = 120.0
private const val LAST_MINUTE_MIN = 180.0
private const val MOTIVATION_MIN = 300.0
private const val ON_TARGET = 0.03
private const val DRIFT = 0.05
private const val DRIFT_SECONDS = 20
private const val NUDGE_GAP = 60
private const val SETTLE = 15.0

private fun toWatts(p: Double, ftp: Double): Double = if (p >= WATTS_FROM) p else p * ftp
private fun round5(w: Int): Int = jsRoundInt(w / 5.0) * 5

fun describeInterval(
    interval: WorkoutInterval?,
    ftp: Double,
    provider: PhraseProvider = EnglishPhraseProvider,
): IntervalDescription {
    val steps = interval?.steps.orEmpty()
    val duration = interval?.duration?.takeIf { it != 0.0 }
        ?: steps.sumOf { it.duration ?: 0.0 }
    val powered = steps.filter { val p = it.power; p != null && p.isFinite() && p > 0.0 }
    val sloped = steps.filter { val s = it.slope; s != null && s.isFinite() }

    var target: Int? = null
    var first: Int? = null
    var last: Int? = null
    if (powered.isNotEmpty()) {
        var sum = 0.0
        var dur = 0.0
        for (s in powered) {
            val d = s.duration?.takeIf { it != 0.0 } ?: 1.0
            sum += toWatts(s.power!!, ftp) * d
            dur += d
        }
        target = jsRoundInt(sum / dur)
        first = jsRoundInt(toWatts(powered.first().power!!, ftp))
        last = jsRoundInt(toWatts(powered.last().power!!, ftp))
    }
    val slope: Double? = if (sloped.isNotEmpty()) {
        sloped.sumOf { it.slope!! } / sloped.size
    } else {
        null
    }

    val what = when {
        target != null && first != null && last != null && abs(last - first) > 0.1 * max(first, last) ->
            provider.ramp(round5(first), round5(last))
        target != null ->
            provider.atWatts(round5(target))
        slope != null ->
            provider.atPercent(formatJsNumber(jsRound(slope * 10.0) / 10.0))
        else -> ""
    }

    val work = (target != null && ftp > 0.0 && target / ftp >= WORK_IF) ||
        (target == null && slope != null && slope >= WORK_SLOPE)

    val desc = listOf(speakDuration(duration, provider), what)
        .filter { it.isNotEmpty() }
        .joinToString(" ")

    return IntervalDescription(
        duration = duration,
        target = target,
        slope = slope,
        work = work,
        desc = desc,
    )
}

private fun speakPace(mps: Double, imperial: Boolean, provider: PhraseProvider): String {
    val sec = jsRoundInt((if (imperial) METERS_PER_MILE else 1000.0) / mps)
    return provider.pace(sec / 60, sec % 60)
}

private fun speakDistance(meters: Double, imperial: Boolean, provider: PhraseProvider): String {
    if (meters < 1000.0) return provider.distance(jsRoundInt(meters).toString(), SpokenDistance.METRES)
    val v = formatJsNumber(jsRound(meters / (if (imperial) METERS_PER_MILE else 1000.0) * 10.0) / 10.0)
    return provider.distance(v, if (imperial) SpokenDistance.MILES else SpokenDistance.KILOMETRES)
}

/** An interval of a run in words: `800 metres at 4 minutes 15 per kilometre`. */
fun describeRunInterval(
    interval: WorkoutInterval?,
    run: RunCoaching,
    provider: PhraseProvider = EnglishPhraseProvider,
): IntervalDescription {
    val steps = interval?.steps.orEmpty()
    val duration = interval?.duration?.takeIf { it != 0.0 } ?: steps.sumOf { it.duration ?: 0.0 }
    val meters = steps.sumOf { it.distance ?: 0.0 }.takeIf { it > 0.0 }
    val paced = steps.map { it to ActivityKind.runStepTargets(it, run.thresholdPaceSecPerKm) }.filter { it.second.speed > 0.0 }
    val seconds = paced.sumOf { it.first.duration ?: 0.0 }
    val speed = when {
        paced.isEmpty() -> null
        seconds > 0.0 -> paced.sumOf { (s, t) -> t.speed * (s.duration ?: 0.0) } / seconds
        else -> paced.first().second.speed
    }
    val slope = steps.mapNotNull { it.slope }.takeIf { it.isNotEmpty() }?.average()
    val steep = slope != null && slope >= WORK_SLOPE
    val what = if (speed == null) {
        ""
    } else {
        val a = paced.first().second.speed
        val b = paced.last().second.speed
        if (abs(b - a) > 0.05 * max(a, b)) {
            provider.paceRamp(speakPace(a, run.imperial, provider), speakPace(b, run.imperial, provider), run.imperial)
        } else {
            provider.atPace(speakPace(speed, run.imperial, provider), run.imperial)
        }
    }
    val climb = if (steep) provider.atPercent(formatJsNumber(jsRound(slope!! * 10.0) / 10.0)) else ""
    val threshold = ActivityKind.speedForShare(1.0, run.thresholdPaceSecPerKm)
    return IntervalDescription(
        duration = duration,
        target = null,
        slope = slope,
        work = steep || (speed != null && speed / threshold >= RUN_WORK_IF) || steps.any { it.effort != null },
        desc = listOf(if (meters != null) speakDistance(meters, run.imperial, provider) else speakDuration(duration, provider), what, climb)
            .filter { it.isNotEmpty() }.joinToString(" "),
        speed = speed,
    )
}

class VoiceCoach(
    chattiness: Int = 0,
    tone: Int = 3,
    private val rng: () -> Double = { Random.nextDouble() },
    private val provider: PhraseProvider = EnglishPhraseProvider,
) {
    var chattiness: Int = cleanChattiness(chattiness)
        private set
    var tone: Int = VoiceCoachPhrases.cleanTone(tone)
        private set

    private val lastVariant = HashMap<String, Int>()
    private var cur: ActiveInterval? = null
    private var pendingRecap: PendingRecap? = null
    private var lastTalk: Int = Int.MIN_VALUE
    private var lastElapsed: Int = -1
    private var run: RunCoaching? = null

    private class ActiveInterval(
        val index: Int,
        val info: IntervalDescription,
        var nextMotivation: Int,
    ) {
        var sum: Double = 0.0
        var n: Int = 0
        /** The seconds left a tick ago: a step by distance can jump past a moment. */
        var before: Double? = null
        val window: ArrayDeque<Double> = ArrayDeque()
        var off: Int = 0
        var lastNudge: Int = Int.MIN_VALUE
    }

    private data class RecapData(
        val moment: CoachMoment,
        val values: Map<String, String>,
    )

    private data class PendingRecap(
        val moment: CoachMoment,
        val values: Map<String, String>,
        val at: Int,
    )

    private fun line(
        moment: CoachMoment,
        priority: CoachPriority,
        values: Map<String, String> = emptyMap(),
    ): CoachLine = CoachLine(
        moment = moment,
        priority = priority,
        text = VoiceCoachPhrases.phrase(
            tone = tone,
            moment = moment,
            values = values,
            rng = rng,
            last = lastVariant,
            provider = provider,
            run = run != null,
        ),
    )

    fun reset() {
        cur = null
        pendingRecap = null
        lastTalk = Int.MIN_VALUE
        lastElapsed = -1
    }

    fun configure(chattiness: Int? = null, tone: Int? = null) {
        if (chattiness != null) this.chattiness = cleanChattiness(chattiness)
        if (tone != null) this.tone = VoiceCoachPhrases.cleanTone(tone)
    }

    private fun recapFor(c: ActiveInterval?): RecapData? {
        val r = run
        if (c != null && r != null) return runRecapFor(c, r)
        if (c == null || !c.info.work || c.info.target == null || c.info.duration < RECAP_MIN || c.n == 0) {
            return null
        }
        val avg = jsRoundInt(c.sum / c.n)
        val ratio = avg.toDouble() / c.info.target.toDouble()
        val moment = when {
            ratio > 1.0 + ON_TARGET -> CoachMoment.RECAP_OVER
            ratio < 1.0 - ON_TARGET -> CoachMoment.RECAP_UNDER
            else -> CoachMoment.RECAP_ON
        }
        return RecapData(
            moment = moment,
            values = mapOf(
                "avg" to avg.toString(),
                "target" to round5(c.info.target).toString(),
                "pct" to jsRoundInt(ratio * 100.0).toString(),
            ),
        )
    }

    private fun runRecapFor(c: ActiveInterval, r: RunCoaching): RecapData? {
        val target = c.info.speed
        if (!c.info.work || target == null || c.info.duration < RECAP_MIN || c.n == 0 || c.sum <= 0.0) return null
        val avg = c.sum / c.n
        val ratio = avg / target
        val moment = when {
            ratio > 1.0 + ON_TARGET -> CoachMoment.RECAP_OVER
            ratio < 1.0 - ON_TARGET -> CoachMoment.RECAP_UNDER
            else -> CoachMoment.RECAP_ON
        }
        return RecapData(
            moment,
            mapOf(
                "avg" to speakPace(avg, r.imperial, provider),
                "target" to speakPace(target, r.imperial, provider),
                "pct" to jsRoundInt(ratio * 100.0).toString(),
            ),
        )
    }

    private fun describe(interval: WorkoutInterval?, ftp: Double): IntervalDescription =
        run?.let { describeRunInterval(interval, it, provider) } ?: describeInterval(interval, ftp, provider)

    fun tick(snap: CoachSnapshot): List<CoachLine> {
        val out = ArrayList<CoachLine>()
        val existing = cur
        if (snap.elapsed == lastElapsed && existing != null && existing.index == snap.intervalIndex) {
            return out
        }
        lastElapsed = snap.elapsed
        run = snap.run

        val ftp = if (snap.ftp > 0.0) snap.ftp else 200.0
        val idx = snap.intervalIndex
        if (idx !in snap.intervals.indices) return out

        var active = cur
        if (active == null || active.index != idx) {
            val prev = active
            val info = describe(snap.intervals[idx], ftp)
            active = ActiveInterval(
                index = idx,
                info = info,
                nextMotivation = 150 + floor(rng() * 30.0).toInt(),
            )
            cur = active
            if (chattiness >= 2) {
                val r = recapFor(prev)
                pendingRecap = r?.let { PendingRecap(it.moment, it.values, snap.elapsed + RECAP_DELAY) }
            }
            if (chattiness >= 1) {
                if (prev == null) {
                    out.add(
                        line(
                            moment = if (info.work) CoachMoment.NEXT else CoachMoment.NEXT_EASY,
                            priority = CoachPriority.HIGH,
                            values = mapOf("desc" to info.desc),
                        ),
                    )
                } else if (info.work) {
                    out.add(line(CoachMoment.GO, CoachPriority.HIGH))
                }
            }
        }

        val info = active.info
        val remaining = max(0.0, if (snap.lapTime.isFinite()) snap.lapTime else 0.0)
        val secsIn = info.duration - remaining
        val before = active.before
        active.before = remaining
        fun reached(left: Double): Boolean = remaining == left || (before != null && before > left && remaining < left)
        val measured = if (snap.run != null) snap.run.speedMps ?: 0.0 else snap.power
        val power = if (measured.isFinite() && measured > 0.0) measured else 0.0
        active.sum += power
        active.n += 1

        if (chattiness >= 1 && reached(ANNOUNCE_AT) && idx + 1 < snap.intervals.size) {
            val next = describe(snap.intervals[idx + 1], ftp)
            out.add(
                line(
                    moment = if (next.work) CoachMoment.NEXT else CoachMoment.NEXT_EASY,
                    priority = CoachPriority.HIGH,
                    values = mapOf("desc" to next.desc),
                ),
            )
        }

        val recap = pendingRecap
        if (recap != null && snap.elapsed >= recap.at) {
            out.add(line(recap.moment, CoachPriority.NORMAL, recap.values))
            pendingRecap = null
        }

        if (chattiness >= 3 && info.work) {
            val sinceTalk = if (lastTalk == Int.MIN_VALUE) Double.POSITIVE_INFINITY else (snap.elapsed - lastTalk).toDouble()
            when {
                info.duration >= HALFWAY_MIN && reached(info.duration - jsRound(info.duration / 2.0)) ->
                    out.add(line(CoachMoment.HALFWAY, CoachPriority.NORMAL))
                info.duration >= LAST_MINUTE_MIN && reached(60.0) ->
                    out.add(line(CoachMoment.LAST_MINUTE, CoachPriority.NORMAL))
                info.duration >= MOTIVATION_MIN && secsIn >= active.nextMotivation && remaining > 30.0 && sinceTalk >= 20.0 -> {
                    out.add(line(CoachMoment.MOTIVATION, CoachPriority.LOW))
                    active.nextMotivation = secsIn.toInt() + 150 + floor(rng() * 30.0).toInt()
                }
            }

            val target = if (snap.run != null) info.speed else snap.powerTarget?.takeIf { it > 0.0 } ?: info.target?.toDouble()
            if (target != null && power > 0.0 && secsIn >= SETTLE) {
                active.window.addLast(power)
                if (active.window.size > 10) active.window.removeFirst()
                val avg = active.window.sum() / active.window.size
                val off = avg / target - 1.0
                active.off = if (abs(off) > DRIFT) active.off + 1 else 0
                val sinceNudge = if (active.lastNudge == Int.MIN_VALUE) Double.POSITIVE_INFINITY else (snap.elapsed - active.lastNudge).toDouble()
                if (active.off >= DRIFT_SECONDS && sinceNudge >= NUDGE_GAP && remaining > 10.0) {
                    out.add(line(if (off > 0.0) CoachMoment.DRIFT_HIGH else CoachMoment.DRIFT_LOW, CoachPriority.LOW))
                    active.lastNudge = snap.elapsed
                    active.off = 0
                }
            }
        }

        if (out.isNotEmpty()) lastTalk = snap.elapsed
        return out
    }

    fun done(): List<CoachLine> {
        val out = ArrayList<CoachLine>()
        if (chattiness >= 2) {
            val r = recapFor(cur)
            if (r != null) out.add(line(r.moment, CoachPriority.HIGH, r.values))
        }
        if (chattiness >= 1) {
            out.add(line(CoachMoment.DONE, if (out.isNotEmpty()) CoachPriority.NORMAL else CoachPriority.HIGH))
        }
        reset()
        return out
    }

    companion object {
        val CHATTINESS_KEYS: List<Int> = listOf(0, 1, 2, 3)

        fun chattinessOptions(provider: PhraseProvider = EnglishPhraseProvider): List<ChattinessInfo> =
            CHATTINESS_KEYS.map { ChattinessInfo(it, provider.chattinessLabel(it)) }
    }
}
