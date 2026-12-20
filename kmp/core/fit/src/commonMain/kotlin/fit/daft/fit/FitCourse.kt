package fit.daft.fit

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

data class FitCourseMeta(
    val name: String,
    val author: String = "n/a",
    val category: String = "Course",
    val description: String = "",
    val distance: Double = 0.0,
)

data class FitCoursePoint(
    val x: Double,
    val y: Double,
    val r: Double,
    val slope: Double,
    val distance: Double,
    val positionLat: Int? = null,
    val positionLong: Int? = null,
    val latDeg: Double? = null,
    val lonDeg: Double? = null,
)

data class FitCourse(
    val meta: FitCourseMeta,
    val points: List<FitCoursePoint>,
    val pointsSimplified: List<FitCoursePoint>,
)

data class FitTrackPoint(
    val lat: Double,
    val lon: Double,
    val alt: Double? = null,
    val distance: Double? = null,
)

data class FitCourseEncodePoint(
    val distance: Double,
    val altitude: Double? = null,
    val lat: Double,
    val lon: Double,
)

/**
 * Pure-Kotlin `.fit` course decoder/encoder ported from `src/fit/local-course.js`
 * with Douglas-Peucker simplification ported from `src/views/graph.js`.
 */
object LocalCourse {
    private const val EARTH_RADIUS_M: Double = 6_371_008.8
    private const val SIMPLIFY_TOLERANCE: Double = 0.5
    private val FIT_EXT_REGEX = Regex("""\.fit$""", RegexOption.IGNORE_CASE)
    private val SEPARATORS_REGEX = Regex("""[_-]+""")

    private fun grade(rise: Double, horizontal: Double): Double =
        if (horizontal > 0.0) (rise / horizontal) * 100.0 else 0.0

    private fun courseName(messages: List<FitMessage>, fileName: String): String {
        val fromFile = messages.firstOrNull { it.name == "course" }?.fields?.stringOrNull("name")?.trim()
        val raw = if (!fromFile.isNullOrEmpty()) fromFile else fileName.ifEmpty { "Course" }
        val tidy = raw.replace(FIT_EXT_REGEX, "").replace(SEPARATORS_REGEX, " ").trim()
        return tidy.ifEmpty { "Course" }
    }

    private data class RawCourseRec(
        val distance: Double,
        val altitude: Double?,
        val positionLat: Int? = null,
        val positionLong: Int? = null,
        val latDeg: Double? = null,
        val lonDeg: Double? = null,
    )

    private fun profile(records: List<RawCourseRec>): List<FitCoursePoint> {
        val firstKnown = records.firstNotNullOfOrNull { r -> r.altitude?.takeIf { it.isFinite() } } ?: 0.0
        var lastAlt = firstKnown
        val alts = DoubleArray(records.size) { i ->
            val a = records[i].altitude
            if (a != null && a.isFinite()) lastAlt = a
            lastAlt
        }
        val out = ArrayList<FitCoursePoint>(records.size)
        var horizontal = 0.0
        for (i in records.indices) {
            val f = records[i]
            val nextD = if (i + 1 < records.size) records[i + 1].distance else f.distance
            val nextAlt = if (i + 1 < records.size) alts[i + 1] else alts[i]
            val along = nextD - f.distance
            val rise = nextAlt - alts[i]
            val across = if (along == 0.0) 0.0 else sqrt(abs(along * along - rise * rise))
            out.add(
                FitCoursePoint(
                    x = horizontal,
                    y = alts[i],
                    r = along,
                    slope = grade(rise, across),
                    distance = f.distance,
                    positionLat = f.positionLat,
                    positionLong = f.positionLong,
                    latDeg = f.latDeg,
                    lonDeg = f.lonDeg,
                ),
            )
            horizontal += across
        }
        return out
    }

    private fun sqSegmentDist(point: FitCoursePoint, start: FitCoursePoint, end: FitCoursePoint): Double {
        var x = start.x
        var y = start.y
        val dx = end.x - x
        val dy = end.y - y
        if (dx != 0.0 || dy != 0.0) {
            val proj = ((point.x - x) * dx + (point.y - y) * dy) / (dx * dx + dy * dy)
            when {
                proj > 1.0 -> { x = end.x; y = end.y }
                proj > 0.0 -> { x += dx * proj; y += dy * proj }
            }
        }
        val px = point.x - x
        val py = point.y - y
        return px * px + py * py
    }

    private fun rdpSubdivide(
        points: List<FitCoursePoint>,
        startIdx: Int,
        endIdx: Int,
        sqTolerance: Double,
        out: MutableList<FitCoursePoint>,
    ) {
        var maxDistSq = sqTolerance
        var splitIdx = -1
        for (i in (startIdx + 1) until endIdx) {
            val dSq = sqSegmentDist(points[i], points[startIdx], points[endIdx])
            if (dSq > maxDistSq) {
                maxDistSq = dSq
                splitIdx = i
            }
        }
        if (splitIdx != -1 && maxDistSq > sqTolerance) {
            if (splitIdx - startIdx > 1) rdpSubdivide(points, startIdx, splitIdx, sqTolerance, out)
            out.add(points[splitIdx])
            if (endIdx - splitIdx > 1) rdpSubdivide(points, splitIdx, endIdx, sqTolerance, out)
        }
    }

    private fun simplify(points: List<FitCoursePoint>, tolerance: Double): List<FitCoursePoint> {
        if (points.size <= 2) return points
        val sqTol = tolerance * tolerance
        val out = ArrayList<FitCoursePoint>()
        out.add(points.first())
        rdpSubdivide(points, 0, points.lastIndex, sqTol, out)
        out.add(points.last())
        return out
    }

    private fun thinned(points: List<FitCoursePoint>): List<FitCoursePoint> {
        val kept = simplify(points, SIMPLIFY_TOLERANCE)
        return kept.mapIndexed { i, p ->
            val q = kept.getOrNull(i + 1) ?: p
            val dx = q.x - p.x
            val dy = q.y - p.y
            p.copy(r = hypot(dx, dy), slope = grade(dy, dx))
        }
    }

    private fun build(records: List<RawCourseRec>, name: String): FitCourse {
        val pts = profile(records)
        return FitCourse(
            meta = FitCourseMeta(
                name = name,
                distance = records.lastOrNull()?.distance ?: 0.0,
            ),
            points = pts,
            pointsSimplified = thinned(pts),
        )
    }

    fun decode(bytes: ByteArray, fileName: String = ""): FitCourse {
        val messages = FitCodec.decodeFit(bytes)
        val records = messages
            .filter { it.name == "record" }
            .mapNotNull { msg ->
                val d = msg.fields.doubleOrNull("distance")?.takeIf { it.isFinite() } ?: return@mapNotNull null
                val alt = msg.fields.doubleOrNull("altitude")?.takeIf { it.isFinite() }
                    ?: msg.fields.doubleOrNull("enhanced_altitude")?.takeIf { it.isFinite() }
                val lat = msg.fields.intOrNull("position_lat")
                val lon = msg.fields.intOrNull("position_long")
                RawCourseRec(
                    distance = d,
                    altitude = alt,
                    positionLat = lat,
                    positionLong = lon,
                    latDeg = lat?.let { LocalActivity.semicirclesToDegrees(it) },
                    lonDeg = lon?.let { LocalActivity.semicirclesToDegrees(it) },
                )
            }
        return build(records, courseName(messages, fileName))
    }

    fun encode(
        courseName: String?,
        points: List<FitCourseEncodePoint>,
        sport: String = "cycling",
        timeCreatedSec: Long = 0L,
        useEnhancedAltitude: Boolean = false,
    ): ByteArray {
        val writer = FitWriter()
        writer.onMesg(
            FitMesgNum.FILE_ID,
            mapOf(
                "type" to "course",
                "manufacturer" to "garmin",
                "timeCreated" to timeCreatedSec,
            ),
        )
        if (courseName != null) {
            writer.onMesg(
                FitMesgNum.COURSE,
                mapOf(
                    "name" to courseName,
                    "sport" to sport,
                ),
            )
        }
        points.forEachIndexed { idx, pt ->
            val rec = LinkedHashMap<String, Any?>()
            rec["timestamp"] = timeCreatedSec + idx
            rec["distance"] = pt.distance
            rec["positionLat"] = LocalActivity.degreesToSemicircles(pt.lat)
            rec["positionLong"] = LocalActivity.degreesToSemicircles(pt.lon)
            if (pt.altitude != null && pt.altitude.isFinite()) {
                if (useEnhancedAltitude) rec["enhancedAltitude"] = pt.altitude
                else rec["altitude"] = pt.altitude
            }
            writer.onMesg(FitMesgNum.RECORD, rec)
        }
        return writer.close()
    }

    private fun haversine(a: FitTrackPoint, b: FitTrackPoint): Double {
        val rad = PI / 180.0
        val dLat = (b.lat - a.lat) * rad
        val dLon = (b.lon - a.lon) * rad
        val h = sin(dLat / 2.0) * sin(dLat / 2.0) +
            cos(a.lat * rad) * cos(b.lat * rad) * sin(dLon / 2.0) * sin(dLon / 2.0)
        return 2.0 * EARTH_RADIUS_M * asin(min(1.0, sqrt(h)))
    }

    fun fromTrack(track: List<FitTrackPoint>, name: String): FitCourse {
        val pts = track.filter { it.lat.isFinite() && it.lon.isFinite() }
        val ownDistance = pts.size > 1 && pts.indices.all { i ->
            val d = pts[i].distance
            d != null && d.isFinite() && (i == 0 || d >= pts[i - 1].distance!!)
        }
        var along = 0.0
        val records = pts.mapIndexed { i, p ->
            if (i > 0) along += haversine(pts[i - 1], p)
            RawCourseRec(
                distance = if (ownDistance) p.distance!! - pts[0].distance!! else along,
                altitude = p.alt?.takeIf { it.isFinite() },
                positionLat = LocalActivity.degreesToSemicircles(p.lat),
                positionLong = LocalActivity.degreesToSemicircles(p.lon),
                latDeg = p.lat,
                lonDeg = p.lon,
            )
        }
        return build(records, name)
    }
}
