package fit.daft.ui.maps

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RouteTraceTest {
    /** 200 points heading north, 10 m apart: flat, then a 6% climb, power 100..300 W, no cadence. */
    private fun track(ftp: Double? = 250.0): RouteTrack {
        val pts = (0 until 200).map { i ->
            RouteTrackPoint(
                latitude = 48.0 + i * 10.0 / 111_195.0,
                longitude = 7.0,
                distanceM = i * 10.0,
                altitudeM = if (i < 100) 200.0 else 200.0 + (i - 100) * 0.6,
                power = 100.0 + i,
                heartRate = 120.0 + i / 4.0,
                speedMps = 8.0,
                sampleIndex = i * 2,
            )
        }
        return RouteTrack(pts, ftp)
    }

    @Test
    fun metricsWithDataInCapacitorOrder() {
        val t = track()
        assertEquals(
            listOf(RouteMetric.POWER, RouteMetric.HEART_RATE, RouteMetric.SPEED, RouteMetric.GRADE, RouteMetric.ELEVATION, RouteMetric.NONE),
            t.availableMetrics,
        )
        assertEquals(RouteMetric.POWER, t.resolve(null))
        assertEquals(RouteMetric.POWER, t.resolve(RouteMetric.CADENCE))
        assertEquals(RouteMetric.GRADE, t.resolve(RouteMetric.GRADE))
    }

    @Test
    fun distanceAndGradeFollowTheRoad() {
        val t = track()
        assertTrue(abs(t.totalM - 1990.0) < 1e-6)
        assertTrue(abs(t.grades[50]!!) < 0.01)
        assertTrue(abs(t.grades[150]!! - 6.0) < 0.1)
        assertEquals(MetricRange(-12.0, 12.0), t.range(RouteMetric.GRADE))
        assertEquals(120, t.indexAt(1203.0))
    }

    @Test
    fun powerUsesZonesWithAnFtpAndTheHeatRampWithout() {
        val zoned = track().colored(RouteMetric.POWER)
        assertEquals(RouteRamps.ZONES[0], zoned.first().colorArgb) // 100 W of 250 = Z1
        assertEquals(RouteRamps.ZONES[3], zoned[120].colorArgb) // 220 W = 88% = Z4 (app zones)
        val ramp = track(ftp = null).colored(RouteMetric.POWER)
        assertEquals(RouteRamps.HEAT.first(), ramp.first().colorArgb)
        assertEquals(RouteRamps.HEAT.last(), ramp.last().colorArgb)
        assertNull(track().colored(RouteMetric.NONE).first().colorArgb)
    }

    @Test
    fun gradeRampIsPaleAtFlatAndWarmUphill() {
        val c = track().colored(RouteMetric.GRADE)
        assertEquals(RouteRamps.sample(RouteRamps.GRADE, 0.5), c[50].colorArgb)
        assertEquals(RouteRamps.sample(RouteRamps.GRADE, 0.75), c[150].colorArgb)
        assertEquals("+6%", RouteMetric.GRADE.format(6.04))
    }

    @Test
    fun aRunHasPaceInPlaceOfSpeedAndFasterIsHotter() {
        val run = RouteTrack(track().points.mapIndexed { i, p -> p.copy(power = null, cadence = 86.0, speedMps = if (i == 0) 0.2 else 2.5 + i / 100.0) }, isRun = true)
        assertTrue(RouteMetric.PACE in run.availableMetrics && RouteMetric.SPEED !in run.availableMetrics)
        assertNull(run.values(RouteMetric.PACE)[0])
        assertTrue(RouteMetric.CADENCE !in run.availableMetrics)
        assertEquals(172.0, run.values(RouteMetric.STEPS)[0])
        val range = run.range(RouteMetric.PACE)!!
        assertEquals(RouteRamps.HEAT.last(), run.colorFor(RouteMetric.PACE, range.min, range))
        assertEquals(RouteRamps.HEAT.first(), run.colorFor(RouteMetric.PACE, range.max, range))
        assertEquals("4:52", RouteMetric.PACE.format(292.0))
        assertEquals("7:50", RouteMetric.PACE.format(292.0, fit.daft.ui.designsystem.DaftUnits.IMPERIAL))
    }
}
