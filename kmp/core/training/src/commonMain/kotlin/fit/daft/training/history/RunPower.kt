package fit.daft.training.history

import fit.daft.domain.date.LocalDates
import fit.daft.domain.math.jsRoundInt
import fit.daft.training.analysis.RideAnalysis
import fit.daft.training.analysis.RunAnalysis
import fit.daft.training.model.PauseRange
import fit.daft.training.model.RideSample
import fit.daft.training.model.RideSummary

/**
 * What a run's watts mean: they are the watch's or pod's own estimate, on a scale of its own, so they are
 * read against a running threshold power from the same device and never against the bike's FTP.
 */
object RunPower {
    const val KEY: String = "daft.rider.runningPower"
    /** The last estimate, "watts|source|runs", for the profile's threshold field. */
    const val ESTIMATE_KEY: String = "daft.rider.runningPowerEstimate"
    val RANGE: IntRange = 80..700

    enum class Source { TYPED, EFFORTS, HEART }

    data class Threshold(val watts: Int, val source: Source, val runs: Int = 0) {
        fun encoded(): String = "$watts|${source.name}|$runs"
    }

    fun decode(raw: String?): Threshold? {
        val p = raw?.split("|")?.takeIf { it.size == 3 } ?: return null
        return Threshold(p[0].toIntOrNull() ?: return null, Source.entries.firstOrNull { it.name == p[1] } ?: return null, p[2].toIntOrNull() ?: 0)
    }

    /** The threshold in use now: the rider's own, else the last estimate. */
    fun inUse(kv: KeyValueStore): Int? =
        kv.getString(KEY)?.toIntOrNull()?.takeIf { it in RANGE } ?: decode(kv.getString(ESTIMATE_KEY))?.watts

    private const val DAYS = 90
    private const val MIN_RUNS = 3
    private const val MIN_SECONDS = 1200.0
    /** Below this share of the threshold heart rate, stretching a run up to the threshold is guessing. */
    private const val MIN_HR = 0.8
    private const val MAX_HR = 1.05
    /** The longest best power stands for the run's average when it covers at least this much of it. */
    private const val MIN_COVER = 0.6

    /**
     * Running threshold power on [day], from the runs of the [DAYS] days up to it with one device's power
     * ([device], else the one used most): the higher of
     *  - critical power, from hard efforts of 2 to 20 minutes. Without real all-out efforts it comes out too low.
     *  - the power at the threshold heart rate: power rises with the share of the heart-rate reserve, so each
     *    steady run gives one estimate, and the median run counts.
     */
    fun estimate(
        summaries: List<RideSummary>,
        lthr: Double?,
        restingHrOn: (String) -> Double?,
        day: String,
        device: String? = null,
    ): Threshold? {
        val from = LocalDates.addDays(day, -(DAYS - 1))
        val withPower = summaries.filter { !it.hidden && RunAnalysis.isRunSport(it.sport) && it.day in from..day && it.bestRunPower.isNotEmpty() }
        val source = device ?: withPower.groupingBy { it.runPowerDevice }.eachCount().maxByOrNull { it.value }?.key
        val runs = withPower.filter { it.runPowerDevice == source }
        val efforts = RunningProgress.runningCp(runs, day, DAYS).let { r -> r.cp?.let { Threshold(it, Source.EFFORTS, r.runs) } }
        val heart = lthr?.takeIf { it > 0.0 }?.let { threshold ->
            val each = runs.mapNotNull { s ->
                val (seconds, watts) = s.bestRunPower.maxByOrNull { it.key } ?: return@mapNotNull null
                val hr = s.avgHr ?: return@mapNotNull null
                if (s.duration < MIN_SECONDS || seconds < s.duration * MIN_COVER || hr !in threshold * MIN_HR..threshold * MAX_HR) return@mapNotNull null
                val rest = restingHrOn(s.day) ?: LoadSources.DEFAULT_REST
                watts * (threshold - rest) / (hr - rest)
            }.sorted()
            if (each.size < MIN_RUNS) null else Threshold(jsRoundInt((each[(each.size - 1) / 2] + each[each.size / 2]) / 2.0), Source.HEART, each.size)
        }
        return listOfNotNull(efforts, heart).filter { it.watts in RANGE }.maxByOrNull { it.watts }
    }

    /** Stryd's five zones, as shares of the threshold; anything below the easy zone counts as easy. */
    val TOPS: DoubleArray = doubleArrayOf(0.80, 0.90, 1.00, 1.15)
    private val NAMES = listOf("Easy", "Moderate", "Threshold", "Interval", "Repetition")

    /** Zone of [watts], 0 to 4. */
    fun zoneIndex(watts: Double, threshold: Double): Int =
        TOPS.indexOfFirst { watts / threshold < it }.let { if (it < 0) NAMES.lastIndex else it }

    fun zones(samples: List<RideSample>, pauses: List<PauseRange>, threshold: Int): List<RideAnalysis.ZoneBucket>? {
        val counts = IntArray(NAMES.size)
        samples.forEachIndexed { i, s ->
            val p = s.power?.takeIf { it.isFinite() && it > 0.0 } ?: return@forEachIndexed
            if (pauses.any { i >= it.start && i < it.end }) return@forEachIndexed
            counts[zoneIndex(p, threshold.toDouble())]++
        }
        return if (counts.sum() == 0) null else NAMES.mapIndexed { i, n -> RideAnalysis.ZoneBucket("Z${i + 1}", n, counts[i]) }
    }
}
