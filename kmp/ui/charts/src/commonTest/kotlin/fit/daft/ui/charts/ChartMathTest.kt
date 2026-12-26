package fit.daft.ui.charts

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ChartMathTest {

    @Test
    fun minMaxDecimationPreserves1SecondSprintPeaksOn4HourRide() {
        val count = 14_400 // 4 hours @ 1 Hz
        val values = MutableList<Double?>(count) { i -> 200.0 + (i % 15).toDouble() }
        values[4321] = 1150.0 // narrow 1-second sprint peak
        values[11000] = 980.0 // second sprint peak
        values[7000] = null   // missing telemetry gap
        values[8500] = 0.0    // coasting trough

        val buckets = ChartMath.minMaxDecimate(values, maxBuckets = 400)
        assertTrue(buckets.size in 390..400)
        assertEquals(1150.0, buckets.maxOf { it.maxValue })
        assertEquals(0.0, buckets.minOf { it.minValue })
        assertTrue(buckets.any { it.maxIndex == 4321 && it.maxValue == 1150.0 })
        assertTrue(buckets.any { it.maxIndex == 11000 && it.maxValue == 980.0 })
        assertTrue(buckets.any { it.minIndex == 8500 && it.minValue == 0.0 })
    }

    @Test
    fun decimationHandlesEmptyAndSingleAndAllNull() {
        assertTrue(ChartMath.minMaxDecimate(emptyList(), 100).isEmpty())
        assertTrue(ChartMath.minMaxDecimate(listOf(null, null, null), 100).isEmpty())
        val single = ChartMath.minMaxDecimate(listOf(250.0), 100)
        assertEquals(1, single.size)
        assertEquals(250.0, single.first().maxValue)
        assertEquals(250.0, single.first().minValue)
    }

    @Test
    fun decimationOfAZoomedWindowRunsForward() {
        val values: List<Double?> = List(3600) { i -> 150.0 + 40.0 * kotlin.math.sin(i * 0.7) }
        for (window in listOf(1200 to 2400, 3000 to 3100)) {
            val buckets = ChartMath.minMaxDecimate(values, maxBuckets = 200, startIndex = window.first, endIndex = window.second)
            assertEquals(window.first, buckets.first().xStart)
            assertEquals(window.second - 1, buckets.last().xEnd)
            for (i in 1 until buckets.size) assertEquals(buckets[i - 1].xEnd + 1, buckets[i].xStart)
        }
    }

    @Test
    fun lttbDecimationReducesSizeAndKeepsEndpoints() {
        val pts = (0 until 500).map { i -> i.toDouble() to kotlin.math.sin(i * 0.05) * 100.0 }
        val dec = ChartMath.lttbDecimate(pts, threshold = 40)
        assertEquals(40, dec.size)
        assertEquals(pts.first(), dec.first())
        assertEquals(pts.last(), dec.last())
    }

    @Test
    fun niceTicksGeneratesReasonableOrderedSteps() {
        val ticks = ChartMath.niceTicks(0.0, 385.0, targetCount = 5)
        assertTrue(ticks.size >= 4)
        assertTrue(ticks.first() <= 0.0)
        assertTrue(ticks.last() >= 385.0)
        for (i in 1 until ticks.size) {
            assertTrue(ticks[i] > ticks[i - 1])
        }
    }

    @Test
    fun logTimeAxisRoundTripsCleanly() {
        val axis = LogTimeAxis(minSec = 5.0, maxSec = 3600.0)
        assertEquals(0f, axis.timeToFraction(5.0), 1e-5f)
        assertEquals(1f, axis.timeToFraction(3600.0), 1e-5f)
        for (sec in LogTimeAxis.standardTicks) {
            val f = axis.timeToFraction(sec.toDouble())
            val back = axis.fractionToTime(f)
            assertTrue(abs(back - sec) < 1e-3, "Expected round-trip $sec, got $back")
        }
        assertEquals("5s", LogTimeAxis.formatDurationTick(5))
        assertEquals("5m", LogTimeAxis.formatDurationTick(300))
        assertEquals("1h", LogTimeAxis.formatDurationTick(3600))
    }

    @Test
    fun viewportZoomPanClampingAndReset() {
        val vp = ChartViewportState(minZoom = 1f, maxZoom = 16f)
        assertEquals(1f, vp.zoom)
        assertEquals(0f, vp.panOffset)

        vp.zoomAt(4f, focusFractionInView = 0.5f)
        assertEquals(4f, vp.zoom, 1e-4f)
        assertEquals(0.25f, vp.visibleSpan, 1e-4f)
        assertTrue(vp.panOffset in 0f..0.75f)

        vp.panBy(10f) // huge right pan clamps to 1 - visibleSpan
        assertEquals(0.75f, vp.panOffset, 1e-4f)
        vp.panBy(-10f) // huge left pan clamps to 0
        assertEquals(0f, vp.panOffset, 1e-4f)

        vp.zoomAt(100f, 0.5f)
        assertEquals(16f, vp.zoom, 1e-4f)

        vp.reset()
        assertEquals(1f, vp.zoom)
        assertEquals(0f, vp.panOffset)
    }

    @Test
    fun cursorStateSynchronizesFractionAndIndex() {
        val cursor = ChartCursorState()
        assertNull(cursor.activeFraction)
        assertNull(cursor.activeIndex)

        cursor.setFromFraction(0.5f, sampleCount = 101)
        assertEquals(50, cursor.activeIndex)
        assertEquals(0.5f, cursor.activeFraction!!, 1e-5f)

        cursor.setFromIndex(25, sampleCount = 101)
        assertEquals(25, cursor.activeIndex)
        assertEquals(0.25f, cursor.activeFraction!!, 1e-5f)

        cursor.clear()
        assertNull(cursor.activeIndex)
        assertNull(cursor.activeFraction)
    }

    @Test
    fun powerZoneMappingMatchesGoldenCheetahThresholds() {
        val ftp = 250.0
        assertEquals(1, ChartMath.powerZoneFor(130.0, ftp))  // 0.52
        assertEquals(2, ChartMath.powerZoneFor(180.0, ftp))  // 0.72
        assertEquals(3, ChartMath.powerZoneFor(210.0, ftp))  // 0.84
        assertEquals(4, ChartMath.powerZoneFor(230.0, ftp))  // 0.92
        assertEquals(5, ChartMath.powerZoneFor(260.0, ftp))  // 1.04
        assertEquals(6, ChartMath.powerZoneFor(295.0, ftp))  // 1.18
        assertEquals(7, ChartMath.powerZoneFor(350.0, ftp))  // 1.40
    }
}
