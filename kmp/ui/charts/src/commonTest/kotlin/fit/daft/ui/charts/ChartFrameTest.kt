package fit.daft.ui.charts

import kotlin.test.Test
import kotlin.test.assertEquals

class ChartFrameTest {
    @Test
    fun niceTicks() {
        assertEquals(listOf(0.0, 100.0, 200.0, 300.0), ChartFrame.ticks(0.0, 315.0))
        assertEquals(listOf(140.0, 160.0, 180.0), ChartFrame.ticks(133.0, 186.0))
        assertEquals(listOf(0.0, 1200.0, 2400.0, 3600.0), ChartFrame.timeTicks(0.0, 4500.0, 4))
    }

    @Test
    fun labelsAsCapacitor() {
        assertEquals("0:17", ChartFrame.clock(1020.0))
        assertEquals("1:07", ChartFrame.clock(4020.0))
        assertEquals("1:30", ChartFrame.clock(90.0, withSeconds = true))
        assertEquals("1:02:05", ChartFrame.exactClock(3725.0))
        assertEquals("10", ChartFrame.kmLabel(10.0))
        assertEquals("12.5", ChartFrame.format(12.49, 1))
    }

    @Test
    fun smoothingSharpensWhenZoomed() {
        assertEquals(1, ChartFrame.smoothWindow(60.0))
        assertEquals(15, ChartFrame.smoothWindow(4500.0))
        assertEquals(listOf(1.0, 1.5, 2.5, null, 5.0), ChartFrame.smooth(listOf(1.0, 2.0, 3.0, null, 5.0), 2))
    }

    @Test
    fun focusFractionsZoomsToASelection() {
        val v = ChartViewportState()
        v.focusFractions(0.25f, 0.5f)
        assertEquals(4f, v.zoom)
        assertEquals(0.25f, v.panOffset)
        v.focusFractions(0f, 1f)
        assertEquals(1f, v.zoom)
    }
}
