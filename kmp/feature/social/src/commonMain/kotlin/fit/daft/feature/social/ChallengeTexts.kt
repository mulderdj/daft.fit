package fit.daft.feature.social

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import fit.daft.protocol.BlockSpec
import fit.daft.protocol.Challenge
import fit.daft.protocol.ChallengeRules
import fit.daft.protocol.ChallengeSpecV2
import fit.daft.protocol.DateWindow
import fit.daft.protocol.MedalThresholds
import fit.daft.protocol.Proof
import fit.daft.sync.social.ChallengesManager
import fit.daft.ui.designsystem.i18n.DaftStrings
import fit.daft.ui.designsystem.i18n.LocalDaftLocale
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** The medals an organiser can set a threshold for, low to high. */
internal val MEDALS = listOf("bronze", "silver", "gold")

/** [v] with at most [decimals] decimals, without trailing zeros unless [fixed]. */
internal fun decimals(v: Double, decimals: Int, fixed: Boolean = false): String {
    var unit = 1L
    repeat(decimals) { unit *= 10 }
    val n = (abs(v) * unit).roundToLong()
    val whole = "${if (v < 0 && n != 0L) "-" else ""}${n / unit}"
    if (decimals == 0) return whole
    val rest = (n % unit).toString().padStart(decimals, '0').let { if (fixed) it else it.trimEnd('0') }
    return if (rest.isEmpty()) whole else "$whole.$rest"
}

/** "12:30" or "12:30.4". */
internal fun formatElapsedS(s: Double): String {
    if (!s.isFinite() || s <= 0) return ""
    val tenths = (s * 10).roundToLong()
    val rest = tenths % 600
    return "${tenths / 600}:${(rest / 10).toString().padStart(2, '0')}" + if (rest % 10 > 0) ".${rest % 10}" else ""
}

/** Reads "12:30", "12:30.5" or plain seconds. Null when empty; NaN when it is no time. */
internal fun parseElapsedInput(raw: String): Double? {
    val s = raw.trim().replace(',', '.')
    if (s.isEmpty()) return null
    val m = Regex("^(\\d{1,3}):([0-5]\\d(?:\\.\\d)?)$").matchEntire(s)
    val v = if (m != null) m.groupValues[1].toInt() * 60 + m.groupValues[2].toDouble() else s.toDoubleOrNull() ?: Double.NaN
    return if (v.isFinite() && v > 0) (v * 10).roundToLong() / 10.0 else Double.NaN
}

/** The metric of a block that has one (totals, best effort). */
internal val BlockSpec.metricName: String?
    get() = when (this) {
        is BlockSpec.Totals -> metric
        is BlockSpec.BestEffort -> metric
        else -> null
    }

/** What a challenge asks and what a result says, in the rider's language. Ported from the web app's challenge views. */
class ChallengeTexts(private val t: (String, Map<String, String>) -> String) {
    private fun say(key: String, vararg p: Pair<String, Any?>) = t(key, p.associate { it.first to it.second.toString() })

    fun tier(medal: String?): String = if (medal == null) "" else say("ch.tier.$medal")

    /** A result or a target of a block, in units people read. */
    fun value(kind: String, metric: String?, raw: Double?): String {
        if (raw == null || !raw.isFinite()) return "–"
        fun whole() = raw.roundToLong()
        return when (kind) {
            "segment" -> formatElapsedS(raw)
            "workout" -> say("ch.unit.pct", "n" to whole())
            "best_effort" -> when (metric) {
                "power_w" -> say("ch.unit.w", "n" to whole())
                "power_wkg" -> say("ch.unit.wkg", "n" to decimals(raw, 2, fixed = true))
                "run_distance_s" -> formatElapsedS(raw)
                else -> say("ch.unit.pct", "n" to whole())
            }
            else -> when (metric) {
                "distance_m" -> say("ch.unit.km", "n" to if (raw % 1000.0 == 0.0) decimals(raw / 1000, 0) else decimals(raw / 1000, 1, fixed = true))
                "duration_s" -> say("ch.unit.min", "n" to (raw / 60).roundToLong())
                "climb_m" -> say("ch.unit.m", "n" to whole())
                "work_kj" -> say("ch.goal.work", "kj" to whole())
                "tss" -> say("ch.goal.tss", "tss" to whole())
                "streak_days" -> say("ch.unit.days", "n" to whole())
                else -> whole().toString()
            }
        }
    }

    fun value(spec: ChallengeSpecV2, raw: Double?): String = value(spec.block.kind, spec.block.metricName, raw)

    private fun medals(m: MedalThresholds, order: List<String>, b: BlockSpec) =
        order.mapNotNull { k -> m[k]?.let { "${tier(k)} ${value(b.kind, b.metricName, it)}" } }

    /** A Studio challenge in one line. */
    fun goals(spec: ChallengeSpecV2): String = buildList {
        when (val b = spec.block) {
            is BlockSpec.Segment -> add(say("ch.goal.segment", "km" to decimals(b.lengthM / 1000.0, 1, fixed = true)))
            is BlockSpec.Totals -> add(say("ch.studio.metric.${b.metric}"))
            is BlockSpec.BestEffort -> {
                add(say("ch.studio.effort.${b.metric}"))
                add(
                    if (b.metric == "run_distance_s") say("ch.unit.km", "n" to decimals(b.targetWindow / 1000.0, 3))
                    else say("ch.unit.min", "n" to decimals(b.targetWindow / 60.0, 1)),
                )
            }
            is BlockSpec.Workout -> add(say("ch.goal.workout", "n" to (b.steps?.size ?: "")).trim().trimStart('-'))
            is BlockSpec.Quest -> add(say("ch.studio.quest.mode.${b.mode}", "n" to (b.minParts ?: b.parts.size), "of" to b.parts.size))
        }
        ChallengesManager.medalsOf(spec.block)?.let { m ->
            val list = medals(m, listOf("gold", "silver", "bronze", "signature"), spec.block)
            if (list.isNotEmpty()) add(say("ch.goal.medals", "list" to list.joinToString(" / ")))
        }
        spec.env?.takeIf { it != "any" }?.let { add(say("ch.studio.env.$it")) }
        when (val w = spec.window) {
            is DateWindow.Dates -> add("${w.from} – ${w.to}")
            is DateWindow.Rolling -> add(say("ch.unit.days", "n" to w.days))
            null -> Unit
        }
    }.joinToString(" · ")

    fun goals(c: Challenge): String = c.spec?.let(::goals) ?: goals(c.rules)

    fun goals(r: ChallengeRules): String = buildList {
        r.minDistanceM?.takeIf { it > 0 }?.let { add(say("ch.goal.distance", "km" to (it / 1000.0).roundToInt())) }
        r.minClimbM?.takeIf { it > 0 }?.let { add(say("ch.goal.climb", "m" to it)) }
        r.minDurationS?.takeIf { it > 0 }?.let { add(say("ch.goal.duration", "min" to (it / 60.0).roundToInt())) }
        r.minCompliancePct?.takeIf { it > 0 }?.let { add(say("ch.goal.compliance", "pct" to it)) }
        r.maxDriftTenths?.let { add(say("ch.goal.drift", "pct" to decimals(it / 10.0, 1))) }
        r.minSessions?.takeIf { it > 0 }?.let { add(say("ch.goal.sessions", "n" to it, "days" to r.windowDays)) }
    }.joinToString(" · ")

    /** The one number that best shows a ride met a challenge. */
    fun headline(c: Challenge?, p: Proof?): String {
        if (p == null) return ""
        val block = c?.spec?.block
        val r = c?.rules
        val total = p.totalValue
        return when {
            p.segmentTimeS != null -> formatElapsedS(p.segmentTimeS!!)
            total != null && block is BlockSpec.Totals -> value("totals", block.metric, total)
            p.bestValue != null && block is BlockSpec.BestEffort -> value("best_effort", block.metric, p.bestValue)
            r?.minDistanceM != null && p.distanceM != null -> say("ch.unit.km", "n" to decimals(p.distanceM!! / 1000.0, 1, fixed = true))
            r?.minClimbM != null && p.climbM != null -> say("ch.unit.m", "n" to p.climbM)
            r?.minSessions != null && p.sessions != null -> say("ch.goal.sessions", "n" to p.sessions, "days" to r.windowDays)
            r?.minCompliancePct != null && p.compliancePct != null -> say("ch.metric.compliance", "pct" to p.compliancePct)
            else -> say("ch.unit.min", "n" to (p.durationS / 60.0).roundToInt())
        }
    }

    /** The label and value of each thing a rider wants to know before joining. */
    fun details(c: Challenge, by: String): List<Pair<String, String>> = buildList {
        val spec = c.spec
        val b = spec?.block
        // the web app leaves this empty for a classic challenge; its goals belong here too
        add(say("ch.det.goal") to goals(c))
        val medals = b?.let(ChallengesManager::medalsOf)
        if (b != null && medals != null) {
            add(say("ch.det.medals") to medals(medals, MEDALS, b).joinToString(" · "))
        } else if (spec == null) {
            add(say("ch.det.medals") to tier(c.rules.tier))
        }
        add(
            say("ch.det.when") to when (val w = spec?.window) {
                is DateWindow.Dates -> say("ch.det.dates", "from" to w.from, "to" to w.to)
                is DateWindow.Rolling -> say("ch.det.rolling", "n" to w.days)
                null -> say("ch.det.open")
            },
        )
        add(say("ch.det.where") to listOfNotNull(say("ch.sport.${c.rules.sport}"), spec?.env?.takeIf { it != "any" }?.let { say("ch.studio.env.$it") }).joinToString(" · "))
        val lim = spec?.limits
        val limits = listOfNotNull(
            lim?.minDurationS?.let { "${say("ch.studio.limitDuration")}: ${(it / 60.0).roundToInt()}" },
            lim?.maxAvgHrBpm?.let { "${say("ch.studio.limitHrBpm")}: $it" },
            lim?.maxAvgHrPctLthr?.let { "${say("ch.studio.limitHrPct")}: $it" },
            lim?.maxDriftTenths?.let { "${say("ch.studio.limitDrift")}: ${decimals(it / 10.0, 1)}" },
            lim?.minWbalPct?.let { "${say("ch.studio.limitWbal")}: $it" },
        )
        add(say("ch.det.limits") to limits.joinToString(" · "))
        (b as? BlockSpec.Segment)?.elevation?.let { add(say("ch.det.climb") to say("ch.det.climbM", "m" to climbOf(it))) }
        add(say("ch.det.by") to by)
    }.filter { it.second.isNotBlank() }

    companion object {
        /** Climb over a segment's heights, with a little hysteresis. */
        fun climbOf(heights: List<Int>): Int {
            var climb = 0
            var base = heights.firstOrNull() ?: return 0
            for (m in heights) {
                if (base - m >= 3) {
                    base = m
                } else if (m - base >= 3) {
                    climb += m - base
                    base = m
                }
            }
            return climb
        }

        /** How full a bar towards [target] is, 0 to 1. */
        fun share(value: Double?, target: Double): Float = (floor((value ?: 0.0) / maxOf(1.0, target) * 100) / 100).coerceIn(0.0, 1.0).toFloat()
    }
}

@Composable
internal fun challengeTexts(): ChallengeTexts {
    val locale = LocalDaftLocale.current
    return remember(locale) { ChallengeTexts { key, params -> DaftStrings.t(key, params, locale) } }
}
