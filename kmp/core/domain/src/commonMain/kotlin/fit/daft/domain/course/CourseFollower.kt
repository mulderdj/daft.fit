package fit.daft.domain.course

import fit.daft.domain.model.ControlMode
import fit.daft.domain.model.CoursePoint
import fit.daft.domain.model.Workout
import kotlin.math.max

data class CoursePosition(
    val positionLat: Double?,
    val positionLon: Double?,
    val altitude: Double,
    val distance: Double,
)

data class CourseProgress(
    val distance: Double,
    val total: Double,
    val left: Double,
    val climb: Double,
    val climbTotal: Double,
    val climbLeft: Double,
)

sealed interface CourseEffect {
    data class SlopeChanged(val index: Int, val slope: Double) : CourseEffect
    data class PositionChanged(val position: CoursePosition) : CourseEffect
    data class ProgressChanged(val progress: CourseProgress) : CourseEffect
    data class ClimbTotalChanged(val total: Double?) : CourseEffect
    data class InitialAltitude(val altitude: Double) : CourseEffect
    data class ControlModeChanged(val mode: ControlMode) : CourseEffect
    data class Finished(val distance: Double) : CourseEffect
}

/**
 * Pure route follower ported from `src/course.js`.
 */
class CourseFollower {
    companion object {
        fun indexAt(pts: List<CoursePoint>, d: Double, from: Int = 0): Int {
            if (pts.isEmpty()) return 0
            var i = from.coerceIn(0, pts.lastIndex)
            if (pts[i].distance > d) i = 0
            while (i < pts.lastIndex && pts[i + 1].distance <= d) i += 1
            return i
        }

        fun positionAt(pts: List<CoursePoint>, d: Double, index: Int): CoursePosition {
            val a = pts[index]
            val b = pts.getOrNull(index + 1)
            if (b == null || !(b.distance > a.distance)) {
                return CoursePosition(a.positionLat, a.positionLon, a.y, d)
            }
            val t = ((d - a.distance) / (b.distance - a.distance)).coerceIn(0.0, 1.0)
            fun mix(x: Double?, y: Double?): Double? =
                if (x != null && y != null && x.isFinite() && y.isFinite()) x + (y - x) * t else x
            return CoursePosition(
                positionLat = mix(a.positionLat, b.positionLat),
                positionLon = mix(a.positionLon, b.positionLon),
                altitude = a.y + (b.y - a.y) * t,
                distance = d,
            )
        }

        fun climbs(pts: List<CoursePoint>): DoubleArray {
            if (pts.isEmpty()) return doubleArrayOf(0.0)
            val out = DoubleArray(pts.size)
            for (i in 1 until pts.size) {
                val rise = pts[i].y - pts[i - 1].y
                out[i] = out[i - 1] + max(0.0, if (rise.isFinite()) rise else 0.0)
            }
            return out
        }
    }

    var active: Boolean = false
        private set
    var finished: Boolean = false
        private set

    private var currentPoints: List<CoursePoint> = emptyList()
    private var currentSegments: List<CoursePoint> = emptyList()
    private var totalDistance: Double = 0.0
    private var segmentIndex: Int = -1
    private var pointCursor: Int = 0
    private var climbed: DoubleArray = doubleArrayOf(0.0)

    private fun climbTotal(): Double = climbed.lastOrNull() ?: 0.0

    private fun climbAt(d: Double, i: Int): Double {
        val a = currentPoints[i]
        val b = currentPoints.getOrNull(i + 1) ?: return climbed[i]
        if (!(b.distance > a.distance)) return climbed[i]
        val rise = b.y - a.y
        val t = ((d - a.distance) / (b.distance - a.distance)).coerceIn(0.0, 1.0)
        return climbed[i] + max(0.0, rise) * t
    }

    private fun progress(d: Double, climb: Double) = CourseProgress(
        distance = d,
        total = totalDistance,
        left = totalDistance - d,
        climb = climb,
        climbTotal = climbTotal(),
        climbLeft = climbTotal() - climb,
    )

    fun loadWorkout(workout: Workout?): List<CourseEffect> {
        val pts = workout?.points.orEmpty()
        currentPoints = pts
        currentSegments = workout?.pointsSimplified?.takeIf { it.isNotEmpty() } ?: pts
        active = false
        finished = false
        segmentIndex = -1
        pointCursor = 0
        totalDistance = if (pts.size > 1) workout?.meta?.distance ?: 0.0 else 0.0
        climbed = if (pts.size > 1) climbs(pts) else doubleArrayOf(0.0)
        val effects = ArrayList<CourseEffect>()
        effects.add(CourseEffect.ClimbTotalChanged(if (pts.size > 1) climbTotal() else null))
        if (pts.size > 1) {
            effects.add(CourseEffect.InitialAltitude(pts.first().y))
        }
        return effects
    }

    fun start(): List<CourseEffect> {
        if (active || finished || currentPoints.size <= 1 || !(totalDistance > 0.0)) return emptyList()
        active = true
        segmentIndex = -1
        val effects = ArrayList<CourseEffect>()
        effects.addAll(setSegment(0))
        effects.add(CourseEffect.ControlModeChanged(ControlMode.SIM))
        effects.add(CourseEffect.ProgressChanged(progress(0.0, 0.0)))
        return effects
    }

    fun onDistance(distance: Double): List<CourseEffect> {
        if (!active || currentPoints.size <= 1 || !(totalDistance > 0.0) || !distance.isFinite() || distance < 0.0) {
            return emptyList()
        }
        if (distance >= totalDistance) {
            active = false
            finished = true
            return listOf(
                CourseEffect.SlopeChanged(segmentIndex, 0.0),
                CourseEffect.ProgressChanged(progress(totalDistance, climbTotal())),
                CourseEffect.Finished(totalDistance),
            )
        }
        pointCursor = indexAt(currentPoints, distance, pointCursor)
        val effects = ArrayList<CourseEffect>()
        effects.add(CourseEffect.PositionChanged(positionAt(currentPoints, distance, pointCursor)))
        effects.addAll(setSegment(indexAt(currentSegments, distance, max(0, segmentIndex))))
        effects.add(CourseEffect.ProgressChanged(progress(distance, climbAt(distance, pointCursor))))
        return effects
    }

    fun onStopped() {
        active = false
        finished = false
        segmentIndex = -1
        pointCursor = 0
    }

    private fun setSegment(idx: Int): List<CourseEffect> {
        if (idx == segmentIndex) return emptyList()
        segmentIndex = idx
        val slope = currentSegments.getOrNull(idx)?.slope ?: 0.0
        return listOf(CourseEffect.SlopeChanged(idx, slope))
    }
}
