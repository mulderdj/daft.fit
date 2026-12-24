package fit.daft.training.history

import fit.daft.domain.date.LocalDates
import fit.daft.domain.math.jsRoundDecimals
import fit.daft.training.model.RideSummary
import fit.daft.training.model.ThresholdValues
import fit.daft.training.model.WellnessDay
import kotlin.math.min

/**
 * Pure-Kotlin port of `src/training/load-sources.js`.
 * Load hierarchy: `tss` (`power`/`garmin`/`intervals`) > `pace` > `hr` > `rpe` > `estimate`.
 */
object LoadSources {
    val PER_HOUR: Map<String, Int> = mapOf(
        "cycling" to 50,
        "run" to 60,
        "swim" to 50,
        "walk" to 20,
        "hike" to 35,
        "weighttraining" to 30,
        "yoga" to 15,
        "other" to 40,
    )
    val RPE_PER_HOUR: IntArray = intArrayOf(0, 20, 30, 40, 50, 60, 70, 80, 100, 120, 140)
    const val DEFAULT_REST: Double = 60.0
    const val MAX_IF: Double = 1.2
    const val REST_LOOKBACK_DAYS: Int = 7
    private const val FLAT_GAIN_M_PER_KM: Double = 10.0

    data class EffectiveLoad(
        val tss: Double,
        val loadSource: String,
    )

    private fun round1(x: Double): Double = jsRoundDecimals(x, 1)
    private fun pos(x: Double?): Double? = if (x != null && x.isFinite() && x > 0.0) x else null

    private fun normalizeSportKey(sport: String?): String {
        val s = sport?.lowercase()?.trim().orEmpty()
        return when {
            s.isEmpty() || s == "cycling" -> "cycling"
            s.contains("run") -> "run"
            s.contains("swim") -> "swim"
            s.contains("walk") -> "walk"
            s.contains("hik") -> "hike"
            s.contains("weight") || s.contains("strength") -> "weighttraining"
            s.contains("yoga") -> "yoga"
            else -> "other"
        }
    }

    fun thresholdFor(sport: String?, thresholds: ThresholdValues = ThresholdValues()): Double? =
        when (normalizeSportKey(sport)) {
            "cycling" -> pos(thresholds.cycling)
            "run", "walk", "hike" -> pos(thresholds.running)
            else -> null
        }

    fun mergeThresholds(primary: ThresholdValues, fallback: ThresholdValues): ThresholdValues =
        ThresholdValues(
            ftp = pos(primary.ftp) ?: pos(fallback.ftp),
            cycling = pos(primary.cycling) ?: pos(fallback.cycling),
            running = pos(primary.running) ?: pos(fallback.running),
            runningPace = pos(primary.runningPace) ?: pos(fallback.runningPace),
        )

    fun tssOrigin(summary: RideSummary): String {
        summary.loadFrom?.let { return it }
        if ((summary.source == "garmin" || summary.source == "intervals") && summary.hasFit != true) {
            return summary.source
        }
        return "power"
    }

    fun restingHrOn(day: String?, wellnessByDay: Map<String, WellnessDay>): Double? {
        if (day.isNullOrEmpty() || wellnessByDay.isEmpty()) return null
        for (back in 0..REST_LOOKBACK_DAYS) {
            val d = LocalDates.addDays(day, -back)
            val w = wellnessByDay[d] ?: continue
            val r = pos(w.rhr) ?: pos(w.restingHR)
            if (r != null) return r
        }
        return null
    }

    fun paceLoad(summary: RideSummary, thresholdPaceSecPerKm: Double?): Double? {
        if (normalizeSportKey(summary.sport) != "run") return null
        val tPace = pos(thresholdPaceSecPerKm) ?: return null
        if (!(summary.duration > 0.0)) return null
        val thresholdSpeed = 1000.0 / tPace
        val ngp = pos(summary.ngp)
        val speed = when {
            ngp != null -> ngp
            (summary.distance ?: 0.0) > 0.0 -> {
                val distKm = summary.distance!! / 1000.0
                val gain = summary.elevationGain
                if (gain != null && gain.isFinite() && gain / distKm > FLAT_GAIN_M_PER_KM) return null
                summary.distance / summary.duration
            }
            else -> return null
        }
        val intensity = min(MAX_IF, speed / thresholdSpeed)
        return round1((summary.duration / 3600.0) * intensity * intensity * 100.0)
    }

    fun effectiveLoad(
        summary: RideSummary,
        rating: Int? = null,
        thresholds: ThresholdValues = ThresholdValues(),
        restingHr: Double? = null,
    ): EffectiveLoad {
        // 1. Existing TSS (power, Garmin summary, or intervals.icu summary)
        // A run's own TSS from power was worked out with the bike's FTP, which says nothing about running watts.
        val ownTss = pos(summary.tss)
        if (ownTss != null && !(normalizeSportKey(summary.sport) == "run" && tssOrigin(summary) == "power")) {
            return EffectiveLoad(round1(ownTss), tssOrigin(summary))
        }

        val hours = if (summary.duration > 0.0) summary.duration / 3600.0 else 0.0

        // 2. Pace-based rTSS for running
        val pTss = paceLoad(summary, thresholds.runningPace)
        if (pTss != null) {
            return EffectiveLoad(pTss, "pace")
        }

        // 3. Heart-rate load
        val thr = thresholdFor(summary.sport, thresholds)
        val avgHr = pos(summary.avgHr)
        val rest = pos(restingHr) ?: DEFAULT_REST
        if (thr != null && avgHr != null && thr > rest && hours > 0.0) {
            val intensity = min(MAX_IF, ((avgHr - rest) / (thr - rest)).coerceAtLeast(0.0))
            return EffectiveLoad(round1(hours * intensity * intensity * 100.0), "hr")
        }

        // 4. RPE rating (1..10)
        val rpe = (rating ?: summary.rating ?: summary.rpe)?.takeIf { it in 1..10 }
        if (rpe != null && hours > 0.0) {
            return EffectiveLoad(round1(hours * RPE_PER_HOUR[rpe]), "rpe")
        }

        // 5. Fallback sport estimate
        val perHour = PER_HOUR[normalizeSportKey(summary.sport)] ?: PER_HOUR.getValue("other")
        return EffectiveLoad(round1(hours * perHour), "estimate")
    }
}
