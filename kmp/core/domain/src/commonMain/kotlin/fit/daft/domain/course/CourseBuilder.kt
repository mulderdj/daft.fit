package fit.daft.domain.course

import fit.daft.domain.model.Course
import fit.daft.domain.model.CoursePoint
import fit.daft.domain.model.TrackPointInput
import fit.daft.domain.model.WorkoutMeta
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure route geometry & profile builder ported from `src/fit/local-course.js`
 * and Douglas-Peucker simplification from `src/views/graph.js`.
 */
object CourseBuilder {
    const val EARTH_RADIUS_M: Double = 6_371_008.8

    fun haversineMeters(aLat: Double, aLon: Double, bLat: Double, bLon: Double): Double {
        val rad = PI / 180.0
        val dLat = (bLat - aLat) * rad
        val dLon = (bLon - aLon) * rad
        val sinLat = sin(dLat / 2.0)
        val sinLon = sin(dLon / 2.0)
        val h = sinLat * sinLat + cos(aLat * rad) * cos(bLat * rad) * sinLon * sinLon
        return 2.0 * EARTH_RADIUS_M * asin(min(1.0, sqrt(h)))
    }

    private fun grade(rise: Double, horizontal: Double): Double =
        if (horizontal > 0.0) (rise / horizontal) * 100.0 else 0.0

    fun fromTrack(track: List<TrackPointInput>, name: String): Course {
        val pts = track.filter { it.lat.isFinite() && it.lon.isFinite() }
        val ownDistance = pts.size > 1 && pts.indices.all { i ->
            val d = pts[i].distance
            d != null && d.isFinite() && (i == 0 || d >= pts[i - 1].distance!!)
        }
        var along = 0.0
        val distances = DoubleArray(pts.size)
        val altitudes = DoubleArray(pts.size)
        val firstKnownAlt = pts.firstOrNull { it.alt != null && it.alt.isFinite() }?.alt ?: 0.0
        var lastAlt = firstKnownAlt

        for (i in pts.indices) {
            if (i > 0) {
                along += haversineMeters(pts[i - 1].lat, pts[i - 1].lon, pts[i].lat, pts[i].lon)
            }
            distances[i] = if (ownDistance) pts[i].distance!! - pts[0].distance!! else along
            val a = pts[i].alt
            if (a != null && a.isFinite()) lastAlt = a
            altitudes[i] = lastAlt
        }

        val points = ArrayList<CoursePoint>(pts.size)
        var horizontal = 0.0
        for (i in pts.indices) {
            val d = distances[i]
            val alt = altitudes[i]
            val nextD = if (i + 1 < pts.size) distances[i + 1] else d
            val nextAlt = if (i + 1 < pts.size) altitudes[i + 1] else alt
            val segAlong = nextD - d
            val rise = nextAlt - alt
            val across = if (segAlong == 0.0) 0.0 else sqrt(abs(segAlong * segAlong - rise * rise))
            points.add(
                CoursePoint(
                    x = horizontal,
                    y = alt,
                    r = segAlong,
                    slope = grade(rise, across),
                    distance = d,
                    positionLat = pts[i].lat,
                    positionLon = pts[i].lon,
                ),
            )
            horizontal += across
        }

        val kept = simplify(points, tolerance = 0.5, highestQuality = true)
        val simplified = kept.mapIndexed { idx, p ->
            val q = if (idx + 1 < kept.size) kept[idx + 1] else p
            val dx = q.x - p.x
            val dy = q.y - p.y
            p.copy(r = hypot(dx, dy), slope = grade(dy, dx))
        }

        return Course(
            meta = WorkoutMeta(
                name = name,
                author = "n/a",
                category = "Course",
                description = "",
                distance = if (distances.isNotEmpty()) distances.last() else 0.0,
            ),
            points = points,
            pointsSimplified = simplified,
        )
    }

    fun simplify(points: List<CoursePoint>, tolerance: Double = 1.0, highestQuality: Boolean = false): List<CoursePoint> {
        if (points.size <= 2) return points
        val sqTol = tolerance * tolerance
        val candidates = if (highestQuality) points else filterByRadialDistance(points, sqTol)
        return simplifyDouglasPeucker(candidates, sqTol)
    }

    private fun sqDist(a: CoursePoint, b: CoursePoint): Double {
        val dx = a.x - b.x
        val dy = a.y - b.y
        return dx * dx + dy * dy
    }

    private fun sqSegDist(p: CoursePoint, a: CoursePoint, b: CoursePoint): Double {
        var x = a.x
        var y = a.y
        var dx = b.x - x
        var dy = b.y - y
        if (dx != 0.0 || dy != 0.0) {
            val t = ((p.x - x) * dx + (p.y - y) * dy) / (dx * dx + dy * dy)
            when {
                t > 1.0 -> { x = b.x; y = b.y }
                t > 0.0 -> { x += dx * t; y += dy * t }
            }
        }
        dx = p.x - x
        dy = p.y - y
        return dx * dx + dy * dy
    }

    private fun filterByRadialDistance(points: List<CoursePoint>, sqTol: Double): List<CoursePoint> {
        val result = ArrayList<CoursePoint>()
        var prev = points[0]
        result.add(prev)
        for (i in 1 until points.size) {
            val p = points[i]
            if (sqDist(p, prev) > sqTol) {
                result.add(p)
                prev = p
            }
        }
        if (prev != points.last()) result.add(points.last())
        return result
    }

    private fun simplifyDouglasPeucker(points: List<CoursePoint>, sqTol: Double): List<CoursePoint> {
        val out = ArrayList<CoursePoint>()
        out.add(points.first())
        dpStep(points, 0, points.lastIndex, sqTol, out)
        out.add(points.last())
        return out
    }

    private fun dpStep(points: List<CoursePoint>, first: Int, last: Int, sqTol: Double, out: MutableList<CoursePoint>) {
        var maxSqDist = sqTol
        var index = -1
        for (i in first + 1 until last) {
            val d = sqSegDist(points[i], points[first], points[last])
            if (d > maxSqDist) {
                index = i
                maxSqDist = d
            }
        }
        if (index != -1) {
            if (index - first > 1) dpStep(points, first, index, sqTol, out)
            out.add(points[index])
            if (last - index > 1) dpStep(points, index, last, sqTol, out)
        }
    }
}
