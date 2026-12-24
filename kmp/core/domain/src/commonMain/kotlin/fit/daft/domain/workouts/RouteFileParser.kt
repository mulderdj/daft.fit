package fit.daft.domain.workouts

import fit.daft.domain.course.CourseBuilder
import fit.daft.domain.model.Course
import fit.daft.domain.model.TrackPointInput

/**
 * Parses `.gpx` and `.tcx` route files using the pure-Kotlin [SimpleXmlParser]
 * and builds a rideable [Course] via [CourseBuilder]. Ported from `src/workouts/route-file.js`.
 */
object RouteFileParser {
    private val ROUTE_EXT = Regex("""\.(gpx|tcx)$""", RegexOption.IGNORE_CASE)
    private val ROUTE_TAG = Regex("""<gpx[\s>]|<TrainingCenterDatabase[\s>]""")

    fun isRoute(source: String, fileName: String = ""): Boolean =
        ROUTE_EXT.containsMatchIn(fileName) || ROUTE_TAG.containsMatchIn(source.take(2000))

    fun parse(source: String, fileName: String = ""): Course {
        val label = fileName.ifEmpty { "This file" }
        val root = try {
            SimpleXmlParser.parse(source)
        } catch (e: XmlParseException) {
            throw IllegalArgumentException("$label is not a readable route: ${e.message}", e)
        }

        val (track, name) = if (root.localName == "TrainingCenterDatabase") readTcx(root) else readGpx(root)
        val located = track.filter { it.lat.isFinite() && it.lon.isFinite() }
        if (located.size < 2) {
            throw IllegalArgumentException("$label has no route: no track points with a position.")
        }
        val course = CourseBuilder.fromTrack(located, tidyName(name, fileName))
        if (!((course.meta.distance ?: 0.0) > 0.0)) {
            throw IllegalArgumentException("$label has no route: its points don't go anywhere.")
        }
        return course
    }

    private fun readGpx(root: XmlNode): Pair<List<TrackPointInput>, String> {
        var pts = root.findAll("trkpt")
        if (pts.size < 2) pts = root.findAll("rtept")
        val track = pts.mapNotNull { p ->
            val lat = p.attr("lat")?.trim()?.toDoubleOrNull() ?: return@mapNotNull null
            val lon = p.attr("lon")?.trim()?.toDoubleOrNull() ?: return@mapNotNull null
            val alt = p.findFirst("ele")?.text?.trim()?.toDoubleOrNull()
            TrackPointInput(lat = lat, lon = lon, alt = alt)
        }
        val name = root.findFirst("metadata")?.findFirst("name")?.text?.trim().orEmpty()
            .ifEmpty { root.findFirst("trk")?.findFirst("name")?.text?.trim().orEmpty() }
            .ifEmpty { root.findFirst("rte")?.findFirst("name")?.text?.trim().orEmpty() }
            .ifEmpty { root.findFirst("name")?.text?.trim().orEmpty() }
        return track to name
    }

    private fun readTcx(root: XmlNode): Pair<List<TrackPointInput>, String> {
        val track = root.findAll("Trackpoint").mapNotNull { p ->
            val lat = p.findFirst("LatitudeDegrees")?.text?.trim()?.toDoubleOrNull() ?: return@mapNotNull null
            val lon = p.findFirst("LongitudeDegrees")?.text?.trim()?.toDoubleOrNull() ?: return@mapNotNull null
            val alt = p.findFirst("AltitudeMeters")?.text?.trim()?.toDoubleOrNull()
            val dist = p.findFirst("DistanceMeters")?.text?.trim()?.toDoubleOrNull()
            TrackPointInput(lat = lat, lon = lon, alt = alt, distance = dist)
        }
        val name = root.findFirst("Course")?.findFirst("Name")?.text?.trim().orEmpty()
        return track to name
    }

    private fun tidyName(name: String, fileName: String): String {
        val raw = name.ifEmpty { fileName.replace(ROUTE_EXT, "") }.ifEmpty { "Route" }
        return raw.replace(Regex("""[_-]+"""), " ").trim().ifEmpty { "Route" }
    }
}
