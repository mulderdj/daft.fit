package fit.daft.training.history

import fit.daft.domain.date.LocalDates
import fit.daft.training.model.RideSummary
import fit.daft.training.model.Sports
import kotlin.math.abs

/**
 * Pure-Kotlin port of `src/training/personal-bests.js`.
 */
object PersonalBests {
    val RUN_DISTANCES: IntArray = intArrayOf(1000, 1609, 5000, 10_000, 21_097, 42_195)
    val RIDE_DURATIONS: IntArray = intArrayOf(5, 60, 300, 1200, 3600, 7200)

    data class Effort(
        val value: Double,
        val day: String,
        val id: String,
        val name: String?,
    )

    data class KeyPb(
        val key: Int,
        val ever: Effort?,
        val period: Effort?,
        val before: Double?,
        val gain: Double?,
        val progression: List<Effort>,
        val isNew: Boolean,
        val efforts: List<Double>,
        val periodPct: Double?,
    )

    data class PbOverviewResult(
        val sport: String,
        val lower: Boolean,
        val from: String?,
        val keys: List<KeyPb>,
        val newKeys: List<Int>,
        val oldest: Int?,
        val any: Boolean,
    )

    private fun isRun(s: RideSummary): Boolean = !s.hidden && s.sport.lowercase().contains("run")

    fun pbOverview(
        summaries: List<RideSummary>,
        sport: String = "run",
        today: String? = null,
        days: Int? = null,
    ): PbOverviewResult {
        val isRide = sport == "ride"
        val keyList = if (isRide) RIDE_DURATIONS else RUN_DISTANCES
        val lower = !isRide
        val from = if (days != null && today != null) LocalDates.addDays(today, -(days - 1)) else null

        fun better(a: Double, b: Double): Boolean = if (lower) a < b else a > b
        fun ok(s: RideSummary): Boolean = if (isRide) !s.hidden && Merge.isCycling(s) else isRun(s) && Sports.paceComparable(s)
        fun read(s: RideSummary, k: Int): Double? = if (isRide) s.best[k] else s.bestEfforts[k]

        val list = summaries
            .filter { it.day.isNotEmpty() && (today == null || it.day <= today) && ok(it) }
            .sortedWith(compareBy<RideSummary> { it.day }.thenBy { it.id })

        val keys = keyList.map { key ->
            val progression = ArrayList<Effort>()
            var period: Effort? = null
            var before: Double? = null
            val inPeriod = ArrayList<Double>()
            for (s in list) {
                val v = read(s, key) ?: continue
                if (!v.isFinite() || v <= 0.0) continue
                val e = Effort(v, s.day, s.id, s.name)
                val last = progression.lastOrNull()
                if (last == null || better(v, last.value)) progression.add(e)
                if (from != null && s.day < from) {
                    if (before == null || better(v, before)) before = v
                } else {
                    inPeriod.add(v)
                    if (period == null || better(v, period.value)) period = e
                }
            }
            val ever = progression.lastOrNull()
            fun pct(v: Double): Double = (if (lower) ever!!.value / v else v / ever!!.value) * 100.0
            if (from == null && progression.size > 1) before = progression[progression.size - 2].value
            val gain = if (period != null && before != null && better(period.value, before)) abs(period.value - before) else null
            KeyPb(
                key = key,
                ever = ever,
                period = period,
                before = before,
                gain = gain,
                progression = progression,
                isNew = from != null && ever != null && ever.day >= from,
                efforts = if (ever != null) inPeriod.map { pct(it) } else emptyList(),
                periodPct = if (ever != null && period != null) pct(period.value) else null,
            )
        }

        val withBest = keys.filter { it.ever != null }
        val oldest = withBest.minByOrNull { it.ever!!.day }?.key
        return PbOverviewResult(
            sport = if (isRide) "ride" else "run",
            lower = lower,
            from = from,
            keys = keys,
            newKeys = keys.filter { it.isNew }.map { it.key },
            oldest = oldest,
            any = withBest.isNotEmpty(),
        )
    }
}
