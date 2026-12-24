package fit.daft.feature.training.plan

import fit.daft.domain.model.Course
import fit.daft.domain.model.CoursePoint
import fit.daft.domain.model.Workout
import fit.daft.domain.model.WorkoutMeta
import fit.daft.domain.workouts.RouteFileParser
import fit.daft.fit.FitCoursePoint
import fit.daft.fit.LocalCourse
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put
import kotlin.math.abs

/** Routes (.gpx, .tcx, .fit courses) as workouts to ride, kept in the workouts store in the web app's shape. */
internal object RouteRows {
    private const val SEMICIRCLES_TO_DEG: Double = 180.0 / 2147483648.0

    fun isRoute(row: JsonObject): Boolean = row["points"] is JsonArray && row["intervals"] !is JsonArray

    /** Reads a route file; throws when it holds no route. */
    fun fromFile(bytes: ByteArray, fileName: String): Workout {
        if (!fileName.endsWith(".fit", ignoreCase = true)) {
            val c: Course = RouteFileParser.parse(bytes.decodeToString(), fileName)
            return Workout(meta = c.meta, points = c.points, pointsSimplified = c.pointsSimplified)
        }
        val c = LocalCourse.decode(bytes, fileName)
        require(c.points.size > 1 && c.meta.distance > 0.0 && c.points.any { it.positionLat != null || it.latDeg != null }) { "$fileName has no route." }
        fun point(p: FitCoursePoint) = CoursePoint(
            x = p.x, y = p.y, r = p.r, slope = p.slope, distance = p.distance,
            positionLat = p.latDeg ?: p.positionLat?.let { it * SEMICIRCLES_TO_DEG },
            positionLon = p.lonDeg ?: p.positionLong?.let { it * SEMICIRCLES_TO_DEG },
        )
        return Workout(
            meta = WorkoutMeta(name = c.meta.name, author = c.meta.author, category = c.meta.category, description = c.meta.description, distance = c.meta.distance),
            points = c.points.map(::point),
            pointsSimplified = c.pointsSimplified.map(::point),
        )
    }

    fun toRow(route: Workout, id: String, updatedAt: Long): JsonObject = buildJsonObject {
        put("id", id)
        put("updatedAt", updatedAt)
        put("meta", buildJsonObject {
            put("name", route.meta.name)
            put("author", route.meta.author)
            put("category", route.meta.category)
            put("description", route.meta.description)
            put("distance", route.meta.distance ?: 0.0)
        })
        put("points", points(route.points.orEmpty()))
        put("pointsSimplified", points(route.pointsSimplified.orEmpty()))
    }

    fun fromRow(row: JsonObject): Workout? {
        val meta = row["meta"] as? JsonObject ?: return null
        fun text(k: String) = (meta[k] as? JsonPrimitive)?.contentOrNull.orEmpty()
        val points = points(row["points"]).takeIf { it.size > 1 } ?: return null
        return Workout(
            id = (row["id"] as? JsonPrimitive)?.contentOrNull,
            meta = WorkoutMeta(
                name = text("name").ifBlank { "Route" },
                author = text("author"),
                category = text("category").ifBlank { "Course" },
                description = text("description"),
                distance = (meta["distance"] as? JsonPrimitive)?.doubleOrNull ?: points.last().distance,
            ),
            points = points,
            pointsSimplified = points(row["pointsSimplified"]).ifEmpty { points },
        )
    }

    private fun points(list: List<CoursePoint>) = JsonArray(
        list.map { p ->
            buildJsonObject {
                put("x", p.x)
                put("y", p.y)
                put("r", p.r)
                put("slope", p.slope)
                put("distance", p.distance)
                p.positionLat?.let { put("position_lat", it) }
                p.positionLon?.let { put("position_long", it) }
            }
        },
    )

    private fun points(raw: Any?): List<CoursePoint> = (raw as? JsonArray).orEmpty().mapNotNull { e ->
        val o = e as? JsonObject ?: return@mapNotNull null
        fun n(k: String) = (o[k] as? JsonPrimitive)?.doubleOrNull
        // The web app keeps a .fit course's positions in semicircles, a .gpx one's in degrees.
        fun deg(k: String) = n(k)?.let { if (abs(it) <= 180.0) it else it * SEMICIRCLES_TO_DEG }
        CoursePoint(
            x = n("x") ?: return@mapNotNull null,
            y = n("y") ?: 0.0,
            r = n("r") ?: 0.0,
            slope = n("slope") ?: 0.0,
            distance = n("distance") ?: return@mapNotNull null,
            positionLat = deg("position_lat"),
            positionLon = deg("position_long"),
        )
    }
}
