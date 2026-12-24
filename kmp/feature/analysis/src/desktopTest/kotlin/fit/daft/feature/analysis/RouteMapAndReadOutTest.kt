package fit.daft.feature.analysis

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.click
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import fit.daft.ui.charts.ChartCursorState
import fit.daft.ui.charts.RideAnalysisChart
import fit.daft.ui.charts.RideAnalysisSample
import fit.daft.ui.charts.RideSeriesToggles
import fit.daft.ui.charts.hidesReadOut
import fit.daft.ui.designsystem.DaftTheme
import fit.daft.ui.maps.RouteMapPanel
import fit.daft.ui.maps.RouteMapStyle
import fit.daft.ui.maps.RouteTrack
import fit.daft.ui.maps.RouteTrackPoint
import kotlin.test.Test
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class RouteMapAndReadOutTest {
    private val track = RouteTrack(List(200) { i ->
        RouteTrackPoint(45.18 + i * 1e-4, 5.76 + i * 1e-4, distanceM = i * 10.0, altitudeM = 210.0 + i % 9, heartRate = 140.0 + i % 40, speedMps = 3.0 + i % 3, sampleIndex = i)
    })

    @Test
    fun aFingerOnTheMapScrollsThePage() = runComposeUiTest {
        val scroll = ScrollState(0)
        setContent {
            DaftTheme {
                Column(Modifier.size(390.dp, 600.dp).verticalScroll(scroll)) {
                    RouteMapPanel(track, RouteMapStyle.DARK, Modifier.fillMaxWidth().height(280.dp).testTag("map"), preferNativeMap = false)
                    Spacer(Modifier.height(900.dp))
                }
            }
        }
        onNodeWithTag("map").performTouchInput { swipeUp() }
        waitForIdle()
        assertTrue(scroll.value > 100, "scrolled ${scroll.value}")
    }

    @Test
    fun aFingerDownTheChartScrollsThePageAndOneAlongItReads() = runComposeUiTest {
        val scroll = ScrollState(0)
        val cursor = ChartCursorState()
        setContent {
            DaftTheme {
                Column(Modifier.size(390.dp, 600.dp).verticalScroll(scroll)) {
                    Spacer(Modifier.height(200.dp))
                    RideAnalysisChart(List(600) { RideAnalysisSample(heartRate = 150.0) }, 200.0, Modifier.height(190.dp).testTag("chart"), cursorState = cursor)
                    Spacer(Modifier.height(900.dp))
                }
            }
        }
        onNodeWithTag("chart").performTouchInput { swipe(Offset(50f, 100f), Offset(300f, 110f)) }
        waitForIdle()
        assertTrue(cursor.activeIndex!! > 300 && scroll.value == 0, "${cursor.activeIndex} ${scroll.value}")
        cursor.clear()
        onNodeWithTag("chart").performTouchInput { swipeUp() }
        waitForIdle()
        assertTrue(scroll.value > 100 && cursor.activeIndex == null, "${scroll.value} ${cursor.activeIndex}")
    }

    @Test
    fun fullScreenChartShowsThePickedSeries() = runComposeUiTest {
        setContent { DaftTheme { RouteMapPanel(track, RouteMapStyle.DARK, Modifier.size(390.dp, 280.dp), preferNativeMap = false) } }
        onNodeWithContentDescription("Full screen").performClick()
        // heights and what the trace is coloured by (heart rate), of heart rate, speed, grade and elevation
        onNodeWithText("Series · 2/4").performClick()
        onAllNodesWithText("Speed")[0].performClick()
        onNodeWithText("Series · 3/4").assertExists()
    }

    @Test
    fun theReadOutStandsAboveTheChartUntilATouchElsewhere() = runComposeUiTest {
        val cursor = ChartCursorState()
        val samples = List(600) { i -> RideAnalysisSample(heartRate = 150.0, speedMps = 3.0, elevationM = 200.0, distanceM = i * 3.0) }
        setContent {
            DaftTheme {
                Column(Modifier.size(390.dp, 600.dp).hidesReadOut(cursor)) {
                    Spacer(Modifier.fillMaxWidth().height(200.dp).testTag("above"))
                    RideAnalysisChart(samples, 200.0, Modifier.height(190.dp).testTag("chart"), RideSeriesToggles(power = false, heartRate = true, speed = true, elevation = true), cursorState = cursor)
                }
            }
        }
        onNodeWithTag("chart").performTouchInput { click(Offset(width / 2f, height / 2f)) }
        mainClock.advanceTimeBy(500)
        val chartTop = onNodeWithTag("chart").fetchSemanticsNode().boundsInRoot.top
        val value = onNodeWithText("150 bpm").fetchSemanticsNode().boundsInRoot
        assertTrue(value.bottom < chartTop && value.top > 0f, "$value over a chart at $chartTop")
        onNodeWithTag("above").performTouchInput { click(Offset(5f, 5f)) }
        mainClock.advanceTimeBy(500)
        onAllNodesWithText("150 bpm").assertCountEquals(0)
    }

    @Test
    fun aRunShowsPaceOnTheChartAndTheMap() = runComposeUiTest {
        val cursor = ChartCursorState()
        val samples = List(600) { i -> RideAnalysisSample(heartRate = 150.0, cadence = 86.0, speedMps = if (i < 300) 2.5 else 4.0, gapSpeedMps = 3.0, distanceM = i * 3.0) }
        val run = RouteTrack(List(200) { i -> RouteTrackPoint(48.0 + i * 1e-4, 7.0, i * 10.0, speedMps = if (i < 100) 2.5 else 4.0, sampleIndex = i) }, isRun = true)
        setContent {
            DaftTheme {
                Column(Modifier.size(390.dp, 700.dp)) {
                    RouteMapPanel(run, RouteMapStyle.DARK, Modifier.fillMaxWidth().height(280.dp), preferNativeMap = false)
                    Spacer(Modifier.height(100.dp))
                    RideAnalysisChart(samples, 200.0, Modifier.height(250.dp).testTag("chart"), RideSeriesToggles(power = false, heartRate = true, cadence = true, speed = true, gap = true, elevation = false), cursorState = cursor, isRun = true)
                }
            }
        }
        onNodeWithTag("chart").performTouchInput { click(Offset(width * 0.75f, height / 2f)) }
        mainClock.advanceTimeBy(500)
        // the read-out, and the fast end of the map's colour scale
        onAllNodesWithText("4:10 /km").assertCountEquals(2)
        onNodeWithText("5:33 /km").assertExists()
        onNodeWithText("172 spm").assertExists()
        // slowest first
        onNodeWithContentDescription("6:40 – 4:10 /km").assertExists()
        onAllNodesWithText("Speed").assertCountEquals(0)
    }
}
