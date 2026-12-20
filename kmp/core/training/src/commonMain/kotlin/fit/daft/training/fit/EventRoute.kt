package fit.daft.training.fit

import fit.daft.domain.math.jsRoundInt
import fit.daft.domain.workouts.RouteFileParser
import fit.daft.fit.LocalCourse
import fit.daft.training.model.EventRoute
import fit.daft.training.model.PolylineCodec
import fit.daft.training.model.TrackCoord
import kotlin.math.ceil
import kotlin.math.max

/**
 * Pure-Kotlin port of `src/training/event-route.js`.
 * Uses standalone [PolylineCodec] so `:core:training` remains free of `:core:protocol`.
 */
object EventRouteCodec {
    private const val POINTS: Int = 600
    private const val HEIGHTS: Int = 120
    private const val POLYLINE_MAX: Int = 20_000
    private const val SEMICIRCLES_TO_DEG: Double = 180.0 / 2147483648.0

    fun routeForEvent(
        track: List<TrackCoord>,
        name: String = "",
        distanceM: Double = 0.0,
        climbM: Double? = null,
    ): EventRoute? {
        val pts = track.filter {
            it.lat.isFinite() && it.lon.isFinite() && !(it.lat == 0.0 && it.lon == 0.0)
        }
        if (pts.size < 2) return null
        val step = max(1, ceil(pts.size.toDouble() / POINTS).toInt())
        val line = pts.filterIndexed { i, _ -> i % step == 0 || i == pts.lastIndex }
        val alts = pts.mapNotNull { it.altitude?.takeIf { a -> a.isFinite() } }
        val count = minOf(HEIGHTS, alts.size)
        val elevation = if (alts.size >= 2) {
            List(count) { i ->
                val idx = jsRoundInt((i.toDouble() * (alts.size - 1)) / max(1, count - 1))
                jsRoundInt(alts[idx])
            }
        } else {
            emptyList()
        }
        return EventRoute(
            name = name.trim().take(120),
            polyline = PolylineCodec.encode(line).take(POLYLINE_MAX),
            elevation = elevation,
            distanceM = max(0, jsRoundInt(if (distanceM.isFinite()) distanceM else 0.0)),
            climbM = climbM?.takeIf { it.isFinite() }?.let { jsRoundInt(it) },
        )
    }

    fun routeFromFile(bytes: ByteArray, fileName: String): EventRoute {
        val isFit = fileName.endsWith(".fit", ignoreCase = true) ||
            (bytes.size > 12 && bytes.copyOfRange(8, 12).decodeToString() == ".FIT")
        val track: List<TrackCoord>
        val name: String
        val distanceM: Double
        val simpleHeights: List<Double>
        if (isFit) {
            val course = LocalCourse.decode(bytes, fileName)
            track = course.points.mapNotNull { p ->
                val lat = p.positionLat?.let { it * SEMICIRCLES_TO_DEG } ?: p.latDeg ?: return@mapNotNull null
                val lon = p.positionLong?.let { it * SEMICIRCLES_TO_DEG } ?: p.lonDeg ?: return@mapNotNull null
                TrackCoord(lat, lon, p.y)
            }
            name = course.meta.name
            distanceM = course.meta.distance
            simpleHeights = (if (course.pointsSimplified.isNotEmpty()) course.pointsSimplified else course.points).map { it.y }
        } else {
            val course = RouteFileParser.parse(bytes.decodeToString(), fileName)
            track = course.points.mapNotNull { p ->
                val lat = p.positionLat ?: return@mapNotNull null
                val lon = p.positionLon ?: return@mapNotNull null
                TrackCoord(lat, lon, p.y)
            }
            name = course.meta.name
            distanceM = course.meta.distance ?: 0.0
            val simple = if (course.pointsSimplified.isNotEmpty()) course.pointsSimplified else course.points
            simpleHeights = simple.map { it.y }
        }

        var climb = 0.0
        for (i in 1 until simpleHeights.size) {
            val d = simpleHeights[i] - simpleHeights[i - 1]
            if (d.isFinite() && d > 0.0) climb += d
        }
        return routeForEvent(
            track = track,
            name = name,
            distanceM = distanceM,
            climbM = if (climb.isFinite() && climb > 0.0) climb else null,
        ) ?: throw IllegalArgumentException("$fileName has no route.")
    }

    fun eventRoutePoints(route: EventRoute): List<TrackCoord> {
        val line = PolylineCodec.decode(route.polyline)
        val e = route.elevation
        return line.mapIndexed { i, p ->
            val alt = if (e.size >= 2) {
                val idx = jsRoundInt((i.toDouble() * (e.size - 1)) / max(1, line.size - 1))
                e[idx].toDouble()
            } else {
                null
            }
            p.copy(altitude = alt)
        }
    }

    fun readEventRoute(route: EventRoute?): EventRoute? {
        if (route == null || route.polyline.length < 2 || route.polyline.length > POLYLINE_MAX) return null
        return EventRoute(
            name = route.name.take(120),
            polyline = route.polyline,
            elevation = route.elevation.take(HEIGHTS),
            distanceM = max(0, route.distanceM),
            climbM = route.climbM?.takeIf { it >= 0 },
        )
    }
}
