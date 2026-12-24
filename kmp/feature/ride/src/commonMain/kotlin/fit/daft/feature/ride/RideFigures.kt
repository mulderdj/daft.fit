package fit.daft.feature.ride

import fit.daft.training.analysis.RunAnalysis
import kotlin.math.max
import kotlin.math.min

/** Lap averages and the figures worked out over the last seconds of the ride (null = nothing to show yet). */
data class RideFigures(
    val lapPower: Double? = null,
    val lapHr: Double? = null,
    val lapCadence: Double? = null,
    val lapSpeedMps: Double? = null,
    val avgSpeedMps: Double? = null,
    /** Grade-adjusted speed over the last [RideFiguresTracker.GAP_WINDOW] s. */
    val gapSpeedMps: Double? = null,
    /** Climbing speed (m/h) over the last 30 s and 3 s. */
    val vam30: Double? = null,
    val vam3: Double? = null,
)

/** Port of the live figures of `src/views/ride-metric.js`; fed once a second. */
class RideFiguresTracker {
    private class Mean {
        var sum = 0.0
        var n = 0
        fun add(v: Double?) {
            if (v != null && v.isFinite()) { sum += v; n++ }
        }
        fun get(): Double? = if (n > 0) sum / n else null
    }

    private class Point(val t: Double, val d: Double, val alt: Double?)

    private var power = Mean()
    private var hr = Mean()
    private var cadence = Mean()
    private var lapDistance = 0.0
    private var lapElapsed = 0.0
    private var last: Point? = null
    private val recent = ArrayDeque<Point>()

    fun reset() {
        last = null
        recent.clear()
        markLap()
    }

    /** A new lap or interval starts here. */
    fun markLap() {
        power = Mean()
        hr = Mean()
        cadence = Mean()
        lapDistance = last?.d ?: 0.0
        lapElapsed = last?.t ?: 0.0
    }

    fun push(elapsed: Double, distanceM: Double, altitudeM: Double?, power: Double?, hr: Double?, cadence: Double?): RideFigures {
        this.power.add(power)
        // A strap or cadence sensor that reads 0 is one that reads nothing.
        this.hr.add(hr?.takeIf { it > 0.0 })
        this.cadence.add(cadence?.takeIf { it > 0.0 })
        val now = Point(elapsed, distanceM, altitudeM?.takeIf { it.isFinite() })
        last = now
        recent.addLast(now)
        while (recent.first().t < elapsed - KEEP) recent.removeFirst()
        return RideFigures(
            lapPower = this.power.get(),
            lapHr = this.hr.get(),
            lapCadence = this.cadence.get(),
            lapSpeedMps = speed(distanceM - lapDistance, elapsed - lapElapsed),
            avgSpeedMps = speed(distanceM, elapsed),
            gapSpeedMps = gap(now),
            vam30 = vam(now, 30.0),
            vam3 = vam(now, 3.0),
        )
    }

    private fun speed(d: Double, s: Double): Double? = if (d > 0.0 && s > 0.0) d / s else null

    private fun gap(now: Point): Double? {
        val then = recent.first { it.t >= now.t - GAP_WINDOW }
        if (now.t - then.t < 5.0 || now.d <= then.d) return null
        val grade = if (now.alt != null && then.alt != null) (now.alt - then.alt) / (now.d - then.d) else 0.0
        return (now.d - then.d) / (now.t - then.t) * RunAnalysis.gapFactor(grade)
    }

    private fun vam(now: Point, window: Double): Double? {
        val then = recent.first { it.t >= now.t - window }
        if (now.alt == null || then.alt == null || now.t - then.t < min(window, 3.0) * 0.66) return null
        return max(0.0, (now.alt - then.alt) / (now.t - then.t) * 3600.0)
    }

    companion object {
        const val GAP_WINDOW: Double = 20.0
        private const val KEEP: Double = 32.0
    }
}
