package fit.daft.ui.charts

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Min-max bucket preserving the exact local trough and peak inside a horizontal pixel bucket.
 */
data class DecimatedBucket(
    val xStart: Int,
    val xEnd: Int,
    val minIndex: Int,
    val maxIndex: Int,
    val minValue: Double,
    val maxValue: Double,
)

/**
 * Pure, unit-testable math helpers for custom Compose `Canvas` charts.
 */
object ChartMath {
    /** Exact GoldenCheetah / DAFT.fit 7-power-zone upper thresholds (% of FTP). */
    val POWER_ZONE_BOUNDS: DoubleArray = doubleArrayOf(0.54, 0.75, 0.87, 0.94, 1.05, 1.20)

    /** Maps [watts] relative to [ftp] to zone 1..7. */
    fun powerZoneFor(watts: Double, ftp: Double): Int {
        if (!watts.isFinite() || !ftp.isFinite() || ftp <= 0.0) return 1
        val ratio = watts / ftp
        for (i in POWER_ZONE_BOUNDS.indices) {
            if (ratio <= POWER_ZONE_BOUNDS[i]) return i + 1
        }
        return 7
    }

    /**
     * Peak-preserving min-max bucket decimation. Null and non-finite entries are skipped cleanly;
     * every 1-second sprint spike inside any bucket is preserved verbatim.
     */
    fun minMaxDecimate(
        values: List<Double?>,
        maxBuckets: Int,
        startIndex: Int = 0,
        endIndex: Int = values.size,
    ): List<DecimatedBucket> {
        val lo = startIndex.coerceIn(0, values.size)
        val hi = endIndex.coerceIn(lo, values.size)
        val count = hi - lo
        if (count == 0 || maxBuckets <= 0) return emptyList()

        val buckets = minOf(count, maxBuckets)
        val out = ArrayList<DecimatedBucket>(buckets)
        for (b in 0 until buckets) {
            val bStart = lo + ((b.toLong() * count.toLong()) / buckets.toLong()).toInt()
            val bEnd = (lo + (((b + 1).toLong() * count.toLong()) / buckets.toLong()).toInt()).coerceAtLeast(bStart + 1)
            val clampedEnd = bEnd.coerceAtMost(hi)
            var minV = Double.POSITIVE_INFINITY
            var maxV = Double.NEGATIVE_INFINITY
            var minI = -1
            var maxI = -1
            for (i in bStart until clampedEnd) {
                val v = values[i] ?: continue
                if (!v.isFinite()) continue
                if (v < minV) {
                    minV = v
                    minI = i
                }
                if (v > maxV) {
                    maxV = v
                    maxI = i
                }
            }
            if (minI >= 0 && maxI >= 0) {
                out += DecimatedBucket(
                    xStart = bStart,
                    xEnd = clampedEnd - 1,
                    minIndex = minI,
                    maxIndex = maxI,
                    minValue = minV,
                    maxValue = maxV,
                )
            }
        }
        return out
    }

    /**
     * Largest-Triangle-Three-Buckets (LTTB) decimation for smoother trend curves.
     */
    fun lttbDecimate(
        points: List<Pair<Double, Double>>,
        threshold: Int,
    ): List<Pair<Double, Double>> {
        val n = points.size
        if (threshold >= n || threshold <= 2) return points
        val out = ArrayList<Pair<Double, Double>>(threshold)
        out += points.first()
        val every = (n - 2).toDouble() / (threshold - 2).toDouble()
        var a = 0
        for (i in 0 until threshold - 2) {
            val avgRangeStart = (floor((i + 1) * every).toInt() + 1).coerceIn(0, n - 1)
            val avgRangeEnd = (floor((i + 2) * every).toInt() + 1).coerceIn(avgRangeStart + 1, n)
            var avgX = 0.0
            var avgY = 0.0
            val avgLen = (avgRangeEnd - avgRangeStart).toDouble()
            for (j in avgRangeStart until avgRangeEnd) {
                avgX += points[j].first
                avgY += points[j].second
            }
            avgX /= avgLen
            avgY /= avgLen

            val rangeOffs = (floor(i * every).toInt() + 1).coerceIn(0, n - 1)
            val rangeTo = (floor((i + 1) * every).toInt() + 1).coerceIn(rangeOffs + 1, n)
            val pointAX = points[a].first
            val pointAY = points[a].second

            var maxArea = -1.0
            var nextA = rangeOffs
            for (j in rangeOffs until rangeTo) {
                val area = abs(
                    (pointAX - avgX) * (points[j].second - pointAY) -
                        (pointAX - points[j].first) * (avgY - pointAY),
                ) * 0.5
                if (area > maxArea) {
                    maxArea = area
                    nextA = j
                }
            }
            out += points[nextA]
            a = nextA
        }
        out += points.last()
        return out
    }

    /**
     * Generates clean "nice" axis tick values spanning `[min, max]`.
     */
    fun niceTicks(min: Double, max: Double, targetCount: Int = 5): List<Double> {
        if (!min.isFinite() || !max.isFinite()) return emptyList()
        val count = targetCount.coerceAtLeast(2)
        if (max <= min) return listOf(min)
        val range = niceNumber(max - min, round = false)
        val spacing = niceNumber(range / (count - 1).toDouble(), round = true)
        if (spacing <= 0.0 || !spacing.isFinite()) return listOf(min, max)
        val niceMin = floor(min / spacing) * spacing
        val niceMax = ceil(max / spacing) * spacing
        val ticks = ArrayList<Double>()
        var cur = niceMin
        var guard = 0
        while (cur <= niceMax + spacing * 0.5 && guard < 100) {
            ticks += if (abs(cur) < spacing * 1e-9) 0.0 else cur
            cur += spacing
            guard += 1
        }
        return ticks
    }

    private fun niceNumber(range: Double, round: Boolean): Double {
        if (range <= 0.0 || !range.isFinite()) return 1.0
        val exponent = floor(log10(range))
        val fraction = range / 10.0.pow(exponent)
        val niceFraction = if (round) {
            when {
                fraction < 1.5 -> 1.0
                fraction < 3.0 -> 2.0
                fraction < 7.0 -> 5.0
                else -> 10.0
            }
        } else {
            when {
                fraction <= 1.0 -> 1.0
                fraction <= 2.0 -> 2.0
                fraction <= 5.0 -> 5.0
                else -> 10.0
            }
        }
        return niceFraction * 10.0.pow(exponent)
    }

    /** Formats seconds as `m:ss` or `h:mm:ss` for chart axes. */
    fun formatClock(seconds: Int): String {
        val s = seconds.coerceAtLeast(0)
        val h = s / 3600
        val m = (s % 3600) / 60
        val sec = s % 60
        val mm = if (h > 0) m.toString().padStart(2, '0') else m.toString()
        val ss = sec.toString().padStart(2, '0')
        return if (h > 0) "$h:$mm:$ss" else "$mm:$ss"
    }
}

/**
 * Logarithmic duration axis (`5 s` to `60 min`) for [PowerDurationChart].
 */
class LogTimeAxis(
    val minSec: Double = 5.0,
    val maxSec: Double = 3600.0,
) {
    private val lnMin = ln(minSec.coerceAtLeast(0.1))
    private val lnMax = ln(maxSec.coerceAtLeast(minSec + 1.0))
    private val span = (lnMax - lnMin).coerceAtLeast(1e-9)

    fun timeToFraction(seconds: Double): Float {
        if (!seconds.isFinite()) return 0f
        val clamped = seconds.coerceIn(minSec, maxSec)
        return ((ln(clamped) - lnMin) / span).toFloat().coerceIn(0f, 1f)
    }

    fun fractionToTime(fraction: Float): Double {
        val f = fraction.coerceIn(0f, 1f).toDouble()
        return kotlin.math.exp(lnMin + f * span)
    }

    companion object {
        val standardTicks: List<Int> = listOf(5, 15, 30, 60, 180, 300, 600, 1200, 1800, 3600)

        fun formatDurationTick(seconds: Int): String = when {
            seconds < 60 -> "${seconds}s"
            seconds % 3600 == 0 -> "${seconds / 3600}h"
            seconds % 60 == 0 -> "${seconds / 60}m"
            else -> "${(seconds / 60.0).roundToInt()}m"
        }
    }
}
