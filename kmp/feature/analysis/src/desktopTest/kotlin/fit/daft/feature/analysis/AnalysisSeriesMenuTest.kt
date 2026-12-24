package fit.daft.feature.analysis

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Alignment
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import fit.daft.ui.charts.RideSeriesToggles
import fit.daft.ui.designsystem.DaftTheme
import fit.daft.ui.designsystem.DaftThemeTokens
import org.jetbrains.skia.EncodedImageFormat
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

/** The chart series sit behind one "Series · n/total" button whose popover holds check-mark filter chips. */
@OptIn(ExperimentalTestApi::class)
class AnalysisSeriesMenuTest {
    private val state = AnalysisUiState(isLoading = false, rideId = "r1", hasHr = true, hasCadence = true)

    @Test
    fun seriesListFollowsTheRideData() {
        assertEquals(listOf("power", "wbal", "speed", "hr", "cadence"), availableSeries(state).map { it.key })
        assertEquals(listOf("speed", "gap"), availableSeries(state.copy(isRun = true, hasHr = false, hasCadence = false)).map { it.key })
    }

    @Test
    fun menuShowsCountAndTogglesASeries() = runComposeUiTest {
        var toggles = RideSeriesToggles()
        val series = availableSeries(state)
        setContent {
            DaftTheme { SeriesMenu(series, toggles, onIntent = { if (it is AnalysisIntent.ToggleSeries) toggles = it.transform(toggles) }) }
        }
        val on = series.count { it.isOn(toggles) }
        onNodeWithText("Series · $on/${series.size}").performClick()
        val hrWasOn = toggles.heartRate
        val hr = onNodeWithText("HR")
        if (hrWasOn) hr.assertIsOn() else hr.assertIsOff()
        hr.performClick()
        assertEquals(!hrWasOn, toggles.heartRate)
    }

    @Test
    fun savesOpenMenuCapture() {
        val out = File(System.getProperty("user.dir"), "build/ui-batch2").apply { mkdirs() }
        val scene = ImageComposeScene(width = 390, height = 420, density = Density(1f)) {
            DaftTheme {
                Box(Modifier.fillMaxSize().background(DaftThemeTokens.colors.bg).padding(12.dp), contentAlignment = Alignment.TopEnd) {
                    SeriesMenu(availableSeries(state), RideSeriesToggles(), onIntent = {}, initiallyOpen = true)
                }
            }
        }
        try {
            // The popover fades in: step the clock past its enter animation before capturing.
            for (frame in 0..30) scene.render(nanoTime = frame * 16_000_000L)
            val img = scene.render(nanoTime = 31 * 16_000_000L)
            File(out, "analysis-series-menu-phone.png").writeBytes(img.encodeToData(EncodedImageFormat.PNG)!!.bytes)
        } finally {
            scene.close()
        }
    }
}
