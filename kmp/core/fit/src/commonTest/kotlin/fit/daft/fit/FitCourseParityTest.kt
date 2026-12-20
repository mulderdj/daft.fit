package fit.daft.fit

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class FitCourseParityTest {
    private val t0 = 1_164_614_400L // 2026-11-27T08:00:00Z in FIT seconds

    @Test
    fun decodesCourseIntoMetaPointsAndSimplifiedSlopeSegments() {
        val bytes = LocalCourse.encode(
            courseName = "Alpe_d_Huez.fit",
            timeCreatedSec = t0,
            points = listOf(
                FitCourseEncodePoint(distance = 0.0, altitude = 720.0, lat = 45.0680, lon = 6.0360),
                FitCourseEncodePoint(distance = 100.0, altitude = 730.0, lat = 45.0688, lon = 6.0370),
                FitCourseEncodePoint(distance = 200.0, altitude = 740.0, lat = 45.0696, lon = 6.0380),
                FitCourseEncodePoint(distance = 400.0, altitude = 740.0, lat = 45.0712, lon = 6.0400),
                FitCourseEncodePoint(distance = 500.0, altitude = 735.0, lat = 45.0720, lon = 6.0410),
            ),
        )
        assertTrue(FitCrc.checkIntegrity(bytes))

        val course = LocalCourse.decode(bytes, fileName = "fallback.fit")
        assertEquals(FitCourseMeta(name = "Alpe d Huez", author = "n/a", category = "Course", description = "", distance = 500.0), course.meta)
        assertEquals(5, course.points.size)
        assertTrue(abs(course.points[0].y - 720.0) <= 0.1)
        assertTrue(abs(course.points[0].slope - 10.0) <= 0.2)
        assertEquals(LocalActivity.degreesToSemicircles(45.0680), course.points[0].positionLat)
        assertEquals(LocalActivity.degreesToSemicircles(6.0360), course.points[0].positionLong)

        assertTrue(course.pointsSimplified.size >= 2)
        assertTrue(course.pointsSimplified[0].slope > 9.5)
        assertEquals(0.0, course.pointsSimplified.last().r)
    }

    @Test
    fun supportsEnhancedAltitudeCarryForwardAndFilenameFallback() {
        val bytes = LocalCourse.encode(
            courseName = null,
            useEnhancedAltitude = true,
            timeCreatedSec = t0,
            points = listOf(
                FitCourseEncodePoint(distance = 0.0, altitude = 150.4, lat = 50.85, lon = 5.85),
                FitCourseEncodePoint(distance = 250.0, altitude = null, lat = 50.86, lon = 5.86),
                FitCourseEncodePoint(distance = 500.0, altitude = 175.4, lat = 50.87, lon = 5.87),
            ),
        )
        assertTrue(FitCrc.checkIntegrity(bytes))

        val course = LocalCourse.decode(bytes, fileName = "Cauberg-Loop.fit")
        assertEquals("Cauberg Loop", course.meta.name)
        assertEquals(500.0, course.meta.distance)
        assertEquals(3, course.points.size)
        assertTrue(abs(course.points[0].y - 150.4) <= 0.2)
        assertTrue(abs(course.points[1].y - 150.4) <= 0.2)
        assertTrue(abs(course.points[2].y - 175.4) <= 0.2)
    }

    @Test
    fun fromTrackBuildsCourseWithHaversineDistancesAndSimplifiedProfile() {
        val course = LocalCourse.fromTrack(
            track = listOf(
                FitTrackPoint(lat = 45.0, lon = 6.0, alt = 500.0),
                FitTrackPoint(lat = 45.005, lon = 6.0, alt = 540.0),
                FitTrackPoint(lat = 45.010, lon = 6.0, alt = 590.0),
            ),
            name = "Test Track",
        )
        assertEquals("Test Track", course.meta.name)
        assertTrue(course.meta.distance > 1000.0)
        assertEquals(3, course.points.size)
        assertTrue(course.pointsSimplified.size >= 2)
    }
}
