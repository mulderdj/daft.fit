package fit.daft.training.analysis

import fit.daft.domain.math.jsRound
import fit.daft.domain.math.jsRoundDecimals
import fit.daft.domain.math.jsRoundInt
import fit.daft.training.model.RideSample
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * Pure-Kotlin port of `src/analysis/climbs.js`.
 */
object Climbs {
    private const val STEP = 10
    private const val SMOOTH = 50
    private const val HYSTERESIS = 3.0
    private const val DIP_MAX = 10.0
    private const val DIP_SHARE = 0.25
    private const val EDGE = 50
    private const val EDGE_GRADE = 0.02
    const val MIN_LENGTH = 500.0
    const val MIN_GAIN = 25.0
    const val MIN_GRADE = 0.03
    private const val GRADE_SPAN = 100

    private val CATEGORIES: List<Pair<Double, String>> = listOf(
        80_000.0 to "HC",
        64_000.0 to "1",
        32_000.0 to "2",
        16_000.0 to "3",
        8_000.0 to "4",
    )

    data class DetectedClimb(
        val start: Int,
        val end: Int,
        val startDistance: Int,
        val endDistance: Int,
        val length: Int,
        val gain: Int,
        val grade: Double,
        val maxGrade: Double?,
        val category: String?,
        val startAlt: Int,
        val endAlt: Int,
        val vam: Int?,
        val avgPower: Int?,
        val avgHr: Int?,
        val avgCadence: Int?,
        val avgSpeed: Double?,
        val seconds: Int,
    )

    fun categoryOf(lengthM: Double, gradePct: Double): String? {
        val score = lengthM * gradePct
        return CATEGORIES.firstOrNull { (minScore, _) -> score >= minScore }?.second
    }

    private data class TrackSample(val i: Int, val d: Double, val alt: Double)

    private fun trackOf(samples: List<RideSample>): List<TrackSample> {
        val track = ArrayList<TrackSample>()
        var last = Double.NEGATIVE_INFINITY
        samples.forEachIndexed { i, s ->
            val d = s.distance
            val alt = s.altitude
            if (d == null || !d.isFinite() || alt == null || !alt.isFinite() || d < last) return@forEachIndexed
            last = d
            track.add(TrackSample(i, d, alt))
        }
        return track
    }

    private data class Profile(val d0: Double, val alt: DoubleArray)

    private fun profileOf(track: List<TrackSample>): Profile {
        val d0 = track.first().d
        val d1 = track.last().d
        val n = floor((d1 - d0) / STEP).toInt() + 1
        val raw = DoubleArray(n)
        var j = 0
        for (k in 0 until n) {
            val d = d0 + k * STEP
            while (j < track.size - 2 && track[j + 1].d < d) j++
            val a = track[j]
            val b = track[min(j + 1, track.size - 1)]
            val f = if (b.d > a.d) (d - a.d) / (b.d - a.d) else 0.0
            raw[k] = a.alt + (b.alt - a.alt) * f
        }
        val half = max(1, jsRoundInt(SMOOTH.toDouble() / STEP / 2.0))
        val prefix = DoubleArray(n + 1)
        for (k in 0 until n) prefix[k + 1] = prefix[k] + raw[k]
        val alt = DoubleArray(n)
        for (k in 0 until n) {
            val lo = max(0, k - half)
            val hi = min(n - 1, k + half)
            alt[k] = (prefix[hi + 1] - prefix[lo]) / (hi - lo + 1)
        }
        return Profile(d0, alt)
    }

    private data class Span(var start: Int, var end: Int)

    private fun findRises(alt: DoubleArray): List<Span> {
        val out = ArrayList<Span>()
        var low = 0
        var high = 0
        var rising = false
        for (k in 1 until alt.size) {
            if (!rising) {
                if (alt[k] <= alt[low]) {
                    low = k
                } else if (alt[k] - alt[low] >= HYSTERESIS) {
                    rising = true
                    high = k
                }
            } else {
                if (alt[k] >= alt[high]) {
                    high = k
                } else if (alt[high] - alt[k] >= HYSTERESIS) {
                    out.add(Span(low, high))
                    rising = false
                    low = k
                }
            }
        }
        if (rising) out.add(Span(low, high))
        return out
    }

    private fun mergeRises(rises: List<Span>, alt: DoubleArray): List<Span> {
        val out = ArrayList<Span>()
        for (r in rises) {
            val prev = out.lastOrNull()
            if (prev == null) {
                out.add(r.copy())
                continue
            }
            val gain = alt[prev.end] - alt[prev.start]
            var lowest = alt[prev.end]
            for (k in prev.end..r.start) lowest = min(lowest, alt[k])
            val dip = alt[prev.end] - lowest
            val limit = max(DIP_MAX, DIP_SHARE * gain)
            if (dip <= limit && alt[r.end] > alt[prev.end]) {
                prev.end = r.end
            } else {
                out.add(r.copy())
            }
        }
        return out
    }

    private fun trim(span: Span, alt: DoubleArray): Span {
        var s = span.start
        var e = span.end
        val stepK = max(1, jsRoundInt(EDGE.toDouble() / STEP))
        while (s + stepK < e && (alt[s + stepK] - alt[s]) / (stepK * STEP) < EDGE_GRADE) s++
        while (e - stepK > s && (alt[e] - alt[e - stepK]) / (stepK * STEP) < EDGE_GRADE) e--
        return Span(s, e)
    }

    private fun indexAt(track: List<TrackSample>, d: Double): Int {
        var lo = 0
        var hi = track.size - 1
        while (lo < hi) {
            val mid = (lo + hi) shr 1
            if (track[mid].d < d) lo = mid + 1 else hi = mid
        }
        return track[lo].i
    }

    private fun meanOf(values: List<Double?>, start: Int, end: Int, positive: Boolean = false): Double? {
        var sum = 0.0
        var n = 0
        for (t in start until end) {
            val v = values[t]
            if (v == null || !v.isFinite()) continue
            if (positive && !(v > 0.0)) continue
            sum += v
            n++
        }
        return if (n > 0) sum / n else null
    }

    fun gradeAlong(samples: List<RideSample>, span: Int = 50): List<Double?> {
        val out = MutableList<Double?>(samples.size) { null }
        val track = trackOf(samples)
        if (track.size < 2 || track.last().d - track.first().d < span) return out
        val profile = profileOf(track)
        val alt = profile.alt
        val half = max(1, jsRoundInt(span.toDouble() / STEP / 2.0))
        var last: Double? = null
        for (i in samples.indices) {
            val d = samples[i].distance
            if (d == null || !d.isFinite()) {
                out[i] = last
                continue
            }
            val k = jsRoundInt((d - profile.d0) / STEP)
            if (k < 0 || k >= alt.size) {
                out[i] = last
                continue
            }
            val lo = max(0, k - half)
            val hi = min(alt.size - 1, k + half)
            last = if (hi > lo) (alt[hi] - alt[lo]) / ((hi - lo) * STEP) else 0.0
            out[i] = last
        }
        return out
    }

    fun detectClimbs(samples: List<RideSample>): List<DetectedClimb> {
        val track = trackOf(samples)
        if (track.size < 10) return emptyList()
        val dSpan = track.last().d - track.first().d
        if (dSpan < MIN_LENGTH) return emptyList()

        val profile = profileOf(track)
        val alt = profile.alt
        if (alt.size < 3) return emptyList()

        val rises = mergeRises(findRises(alt), alt).map { trim(it, alt) }
        val spanK = max(1, jsRoundInt(GRADE_SPAN.toDouble() / STEP))

        val powers = samples.map { it.power }
        val hrs = samples.map { it.heartRate }
        val cads = samples.map { it.cadence }
        val speeds = samples.map { it.speed }

        val out = ArrayList<DetectedClimb>()
        for (span in rises) {
            val s = span.start
            val e = span.end
            val length = (e - s) * STEP.toDouble()
            val gain = alt[e] - alt[s]
            if (length < MIN_LENGTH || gain < MIN_GAIN || gain / length < MIN_GRADE) continue

            val startDistance = profile.d0 + s * STEP
            val endDistance = profile.d0 + e * STEP
            val startIdx = indexAt(track, startDistance)
            val endIdx = min(samples.size, max(startIdx + 1, indexAt(track, endDistance) + 1))

            var maxGrade = Double.NEGATIVE_INFINITY
            for (k in s..(e - spanK)) {
                val g = (alt[k + spanK] - alt[k]) / (spanK * STEP) * 100.0
                if (g > maxGrade) maxGrade = g
            }
            val gradePct = gain / length * 100.0
            val seconds = max(1, endIdx - startIdx)
            val vam = jsRoundInt(gain / seconds * 3600.0)

            out.add(
                DetectedClimb(
                    start = startIdx,
                    end = endIdx,
                    startDistance = jsRoundInt(startDistance),
                    endDistance = jsRoundInt(endDistance),
                    length = jsRoundInt(length),
                    gain = jsRoundInt(gain),
                    grade = jsRoundDecimals(gradePct, 1),
                    maxGrade = if (maxGrade.isFinite()) jsRoundDecimals(maxGrade, 1) else null,
                    category = categoryOf(length, gradePct),
                    startAlt = jsRoundInt(alt[s]),
                    endAlt = jsRoundInt(alt[e]),
                    vam = vam,
                    avgPower = meanOf(powers, startIdx, endIdx)?.let { jsRoundInt(it) },
                    avgHr = meanOf(hrs, startIdx, endIdx, positive = true)?.let { jsRoundInt(it) },
                    avgCadence = meanOf(cads, startIdx, endIdx, positive = true)?.let { jsRoundInt(it) },
                    avgSpeed = meanOf(speeds, startIdx, endIdx)?.let { jsRoundDecimals(it, 2) },
                    seconds = seconds,
                ),
            )
        }
        return out
    }
}
