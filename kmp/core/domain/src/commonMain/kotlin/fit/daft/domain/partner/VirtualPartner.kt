package fit.daft.domain.partner

import fit.daft.domain.course.CourseFollower
import fit.daft.domain.math.jsRound
import fit.daft.domain.model.CoursePoint
import fit.daft.domain.model.Workout
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

enum class PartnerMode(val wireName: String) {
    BEST("best"),
    STEADY("steady"),
    OFF("off");

    companion object {
        fun fromWire(value: String?): PartnerMode = entries.firstOrNull { it.wireName == value } ?: BEST
    }
}

data class PartnerAttempt(
    val dateMs: Long,
    val time: Double,
    val splits: List<Double>,
)

data class PartnerUpdate(
    val distance: Double,
    val gap: Double,
    val lat: Double?,
    val lon: Double?,
    val kind: String,
)

data class PartnerResult(
    val routeKey: String,
    val attempt: PartnerAttempt,
    val best: Boolean,
    val previous: Double?,
)

interface PartnerCurve {
    val kind: String
    val time: Double
    fun timeAt(distance: Double): Double
    fun distanceAt(time: Double): Double

    companion object {
        fun fromSplits(best: PartnerAttempt, total: Double): PartnerCurve = object : PartnerCurve {
            private val t = best.splits
            override val kind: String = "best"
            override val time: Double = best.time
            private fun dAt(i: Int): Double = min(i * VirtualPartner.STEP, total)

            override fun timeAt(distance: Double): Double {
                if (distance >= total) return best.time
                val i = floor(distance / VirtualPartner.STEP).toInt()
                if (i + 1 >= t.size) return best.time
                val a = dAt(i)
                val b = dAt(i + 1)
                return t[i] + (t[i + 1] - t[i]) * if (b > a) (distance - a) / (b - a) else 0.0
            }

            override fun distanceAt(time: Double): Double {
                if (time >= best.time) return total
                var i = 0
                while (i + 1 < t.size && t[i + 1] <= time) i++
                if (i + 1 >= t.size) return total
                val span = t[i + 1] - t[i]
                return min(total, dAt(i) + (dAt(i + 1) - dAt(i)) * if (span > 0.0) (time - t[i]) / span else 0.0)
            }
        }

        fun steady(speedKmh: Double, total: Double): PartnerCurve {
            val v = speedKmh / 3.6
            return object : PartnerCurve {
                override val kind: String = "steady"
                override val time: Double = total / v
                override fun timeAt(distance: Double): Double = min(distance, total) / v
                override fun distanceAt(time: Double): Double = min(total, max(0.0, time) * v)
            }
        }
    }
}

/**
 * Pure virtual partner logic ported from `src/partner.js`.
 */
object VirtualPartner {
    const val STEP: Double = 50.0
    const val KEEP: Int = 3
    const val DEFAULT_SPEED_KMH: Double = 25.0

    fun routeKey(workout: Workout?): String? {
        val pts = workout?.points ?: return null
        if (pts.size <= 1) return null
        val name = workout.meta.name.ifEmpty { "Route" }
        val dist = jsRound(workout.meta.distance ?: 0.0)
        return "$name|$dist"
    }

    fun choose(
        mode: PartnerMode,
        speedKmh: Double,
        totalDistance: Double,
        savedAttempts: List<PartnerAttempt>,
    ): PartnerCurve? {
        if (mode == PartnerMode.OFF || !(totalDistance > 0.0)) return null
        val best = if (mode == PartnerMode.BEST) savedAttempts.minByOrNull { it.time } else null
        return if (best != null) PartnerCurve.fromSplits(best, totalDistance) else PartnerCurve.steady(speedKmh, totalDistance)
    }

    fun mergeAttempts(existing: List<PartnerAttempt>, attempt: PartnerAttempt): List<PartnerAttempt> =
        (existing + attempt).sortedBy { it.time }.take(KEEP)
}

class PartnerTracker(
    private var mode: PartnerMode = PartnerMode.BEST,
    private var speedKmh: Double = VirtualPartner.DEFAULT_SPEED_KMH,
) {
    private var points: List<CoursePoint> = emptyList()
    private var key: String? = null
    private var total: Double = 0.0
    private var curve: PartnerCurve? = null
    private var riding: Boolean = false
    private var done: Boolean = false
    private var mine: Double = 0.0
    private var splits: MutableList<Double> = mutableListOf()
    private var nextMark: Double = VirtualPartner.STEP
    private var savedAttempts: List<PartnerAttempt> = emptyList()

    fun configure(nextMode: PartnerMode, nextSpeedKmh: Double) {
        mode = nextMode
        if (nextSpeedKmh in 5.0..80.0) speedKmh = nextSpeedKmh
        if (riding && !done) {
            curve = VirtualPartner.choose(mode, speedKmh, total, savedAttempts)
        }
    }

    fun loadWorkout(workout: Workout?, attempts: List<PartnerAttempt> = emptyList()) {
        val pts = workout?.points.orEmpty()
        points = if (pts.size > 1) pts else emptyList()
        key = VirtualPartner.routeKey(workout)
        total = if (points.isNotEmpty()) workout?.meta?.distance ?: 0.0 else 0.0
        savedAttempts = attempts
        reset()
    }

    fun reset() {
        riding = false
        done = false
        curve = null
        mine = 0.0
        splits = mutableListOf()
        nextMark = VirtualPartner.STEP
    }

    fun start(elapsedSec: Double = 0.0): PartnerUpdate? {
        if (points.isEmpty() || riding) return null
        reset()
        riding = true
        splits = mutableListOf(0.0)
        curve = VirtualPartner.choose(mode, speedKmh, total, savedAttempts)
        return onElapsed(elapsedSec)
    }

    fun onProgress(distance: Double, elapsedSec: Double) {
        if (!riding || done || !distance.isFinite()) return
        mine = distance
        while (mine >= nextMark && nextMark < total) {
            splits.add(elapsedSec)
            nextMark += VirtualPartner.STEP
        }
    }

    fun onElapsed(elapsedSec: Double): PartnerUpdate? {
        val active = curve ?: return null
        if (!riding) return null
        val d = active.distanceAt(elapsedSec)
        val pos = CourseFollower.positionAt(points, d, CourseFollower.indexAt(points, d))
        val gap = if (mine > 0.0) elapsedSec - active.timeAt(mine) else 0.0
        return PartnerUpdate(distance = d, gap = gap, lat = pos.positionLat, lon = pos.positionLon, kind = active.kind)
    }

    fun onFinished(elapsedSec: Double, nowMs: Long): PartnerResult? {
        val routeKey = key ?: return null
        if (!riding || done || !(elapsedSec > 0.0)) return null
        done = true
        mine = total
        val previous = savedAttempts.minByOrNull { it.time }?.time
        val attempt = PartnerAttempt(dateMs = nowMs, time = elapsedSec, splits = splits + elapsedSec)
        savedAttempts = VirtualPartner.mergeAttempts(savedAttempts, attempt)
        return PartnerResult(
            routeKey = routeKey,
            attempt = attempt,
            best = previous == null || elapsedSec < previous,
            previous = previous,
        )
    }
}
