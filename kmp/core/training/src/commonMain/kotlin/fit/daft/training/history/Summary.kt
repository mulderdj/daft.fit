package fit.daft.training.history

import fit.daft.domain.analytics.SessionStats
import fit.daft.domain.analytics.TelemetrySample
import fit.daft.domain.math.jsRoundDecimals
import fit.daft.domain.math.jsRoundInt
import fit.daft.training.model.RideSample
import fit.daft.training.model.RideSummary
import kotlinx.datetime.Instant
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

/**
 * Pure-Kotlin port of `src/training/summary.js`.
 * Reuses `:core:domain`'s [SessionStats] directly so post-ride summaries match
 * the live dashboard identically.
 */
object Summary {
    const val SUMMARY_VERSION: Int = 4
    val DURATIONS: IntArray = intArrayOf(
        1, 2, 5, 10, 15, 20, 30, 60, 120, 180, 240, 300, 420, 600, 720, 900, 1200, 1800, 2700, 3600, 5400, 7200,
    )
    val BEST_SECONDS: IntArray = DURATIONS
    const val DECOUPLING_MIN: Int = 45 * 60
    const val DECOUPLING_SKIP: Int = 10 * 60
    const val STEADY_VI: Double = 1.10
    val DURABILITY_KJ: IntArray = intArrayOf(1000, 2000, 3000)
    val DURABILITY_WINDOWS: IntArray = intArrayOf(300, 1200)

    fun bestPowers(powers: DoubleArray): Map<Int, Double> {
        val out = LinkedHashMap<Int, Double>()
        val prefix = DoubleArray(powers.size + 1)
        for (i in powers.indices) {
            prefix[i + 1] = prefix[i] + if (powers[i] > 0.0) powers[i] else 0.0
        }
        for (d in DURATIONS) {
            if (powers.size < d) continue
            var best = 0.0
            for (i in d..powers.size) {
                val s = prefix[i] - prefix[i - d]
                if (s > best) best = s
            }
            if (best > 0.0) out[d] = jsRoundInt(best / d).toDouble()
        }
        return out
    }

    fun decouplingOf(samples: List<RideSample>): Double? {
        if (samples.size < DECOUPLING_MIN) return null
        val use = samples.subList(DECOUPLING_SKIP, samples.size)
        val mid = use.size / 2
        if (mid < 60) return null
        fun ef(slice: List<RideSample>): Double? {
            var pSum = 0.0; var hSum = 0.0; var n = 0
            for (s in slice) {
                val p = s.power ?: continue
                val h = s.heartRate ?: continue
                if (p.isFinite() && p > 0.0 && h.isFinite() && h > 0.0) {
                    pSum += p; hSum += h; n++
                }
            }
            return if (n >= 60 && hSum > 0.0) pSum / hSum else null
        }
        val e1 = ef(use.subList(0, mid)) ?: return null
        val e2 = ef(use.subList(mid, use.size)) ?: return null
        if (!(e1 > 0.0)) return null
        return jsRoundDecimals((1.0 - e2 / e1) * 100.0, 1)
    }

    fun durabilityPowers(powers: DoubleArray): Map<String, Double> {
        val out = LinkedHashMap<String, Double>()
        var cumJ = 0.0
        val startAt = HashMap<Int, Int>()
        for (i in powers.indices) {
            if (powers[i] > 0.0) cumJ += powers[i]
            val kj = cumJ / 1000.0
            for (mark in DURABILITY_KJ) {
                if (!startAt.containsKey(mark) && kj >= mark) startAt[mark] = i + 1
            }
        }
        for (mark in DURABILITY_KJ) {
            val s = startAt[mark] ?: continue
            val tailLen = powers.size - s
            for (w in DURABILITY_WINDOWS) {
                if (tailLen < w) continue
                var sum = 0.0
                var best = 0.0
                for (i in s until powers.size) {
                    val v = if (powers[i] > 0.0) powers[i] else 0.0
                    sum += v
                    if (i - s >= w) {
                        val prev = if (powers[i - w] > 0.0) powers[i - w] else 0.0
                        sum -= prev
                    }
                    if (i - s + 1 >= w) {
                        val avg = sum / w
                        if (avg > best) best = avg
                    }
                }
                if (best > 0.0) out["$mark:$w"] = jsRoundInt(best).toDouble()
            }
        }
        return out
    }

    private fun localDayFromMs(ms: Long, timeZone: TimeZone = TimeZone.currentSystemDefault()): String =
        Instant.fromEpochMilliseconds(ms).toLocalDateTime(timeZone).date.toString()

    fun rideSummary(
        samples: List<RideSample>,
        id: String,
        start: Long,
        name: String? = null,
        workoutId: String? = null,
        ftp: Double = 200.0,
        weight: Double = 75.0,
        distance: Double? = null,
        sport: String = "cycling",
        subSport: String? = null,
        lthr: Int? = null,
        runningPace: Int? = null,
        timeZone: TimeZone = TimeZone.currentSystemDefault(),
    ): RideSummary {
        val effFtp = if (ftp.isFinite() && ftp > 0.0) ftp else 200.0
        val effWeight = if (weight.isFinite() && weight > 0.0) weight else 75.0
        val stats = SessionStats(ftp = effFtp, weight = effWeight)
        val powers = DoubleArray(samples.size)
        for (i in samples.indices) {
            val s = samples[i]
            val p = s.power?.takeIf { it.isFinite() } ?: 0.0
            powers[i] = p
            stats.push(
                TelemetrySample(
                    power = p,
                    heartRate = s.heartRate?.takeIf { it.isFinite() && it > 0.0 },
                    cadence = s.cadence?.takeIf { it.isFinite() && it > 0.0 },
                ),
            )
        }
        val sum = stats.summary()
        val hasPower = powers.any { it > 0.0 }
        val steady = hasPower && sum.vi > 0.0 && sum.vi <= STEADY_VI
        val day = localDayFromMs(start, timeZone)

        return RideSummary(
            id = id,
            day = day,
            start = start,
            name = name,
            workoutId = workoutId,
            sport = sport,
            subSport = subSport,
            version = SUMMARY_VERSION,
            duration = samples.size.toDouble(),
            distance = distance?.takeIf { it.isFinite() && it > 0.0 },
            avgPower = if (hasPower) jsRoundInt(sum.avgPower).toDouble() else null,
            maxPower = if (hasPower) jsRoundInt(sum.maxPower).toDouble() else null,
            np = if (hasPower && sum.np > 0.0) jsRoundInt(sum.np).toDouble() else null,
            intensity = if (hasPower && sum.intensity > 0.0) jsRoundDecimals(sum.intensity, 3) else null,
            vi = if (hasPower && sum.vi > 0.0) jsRoundDecimals(sum.vi, 2) else null,
            tss = if (hasPower && sum.tss > 0.0) jsRoundDecimals(sum.tss, 1) else null,
            kj = if (hasPower && sum.kj > 0.0) jsRoundDecimals(sum.kj, 0) else null,
            avgHr = if (sum.avgHR > 0.0) jsRoundInt(sum.avgHR).toDouble() else null,
            maxHr = if (sum.maxHR > 0.0) jsRoundInt(sum.maxHR).toDouble() else null,
            avgCadence = if (sum.avgCadence > 0.0) jsRoundInt(sum.avgCadence).toDouble() else null,
            ef = if (hasPower && sum.ef > 0.0) jsRoundDecimals(sum.ef, 2) else null,
            decoupling = if (steady && sum.avgHR > 0.0) decouplingOf(samples) else null,
            ftp = effFtp,
            weight = effWeight,
            lthr = lthr?.takeIf { it > 0 },
            runningPace = runningPace?.takeIf { it > 0 },
            zoneSeconds = if (hasPower) sum.zones.map { it.seconds.toDouble() } else emptyList(),
            best = if (hasPower) bestPowers(powers) else emptyMap(),
            durability = if (hasPower) durabilityPowers(powers) else emptyMap(),
        )
    }
}
