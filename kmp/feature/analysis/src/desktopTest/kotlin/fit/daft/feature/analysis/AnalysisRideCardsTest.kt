package fit.daft.feature.analysis

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.runComposeUiTest
import fit.daft.training.analysis.Insights
import fit.daft.training.analysis.RideAnalysis
import fit.daft.training.model.MatchInfo
import fit.daft.ui.designsystem.DaftTheme
import kotlin.test.Test
import kotlin.test.assertEquals

/** The Capacitor ride cards: each shows its data, and a W′ match puts its seconds on the chart. */
@OptIn(ExperimentalTestApi::class)
class AnalysisRideCardsTest {
    private val wbal = RideAnalysis.WbalResult(
        series = listOf(20_000, 15_000, 9_900, 12_000),
        min = 9_900,
        wprime = 20_000.0,
        cp = 199.0,
        matches = listOf(MatchInfo(900, 1140, 7_200), MatchInfo(1380, 1620, 7_100)),
    )

    @Test
    fun cardsShowTheirDataAndAMatchFocusesTheChart() = runComposeUiTest {
        var focused: Pair<Int, Int>? = null
        setContent {
            DaftTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    RepByRepCard(
                        efforts = listOf(Insights.EffortSummary(0, 240, 240, 229, 115, 150, 90), Insights.EffortSummary(480, 720, 240, 228, 114, 155, 90)),
                        reps = emptyList(),
                    )
                    HrRecoveryCard(listOf(Insights.HrRecoveryItem(0, 240, 170, 140, 30)))
                    PowerHrCard(List(8) { Insights.PowerHrPoint(it * 30, 150.0 + it, 130.0 + it) })
                    EnduranceCard(ef = 1.06, decoupling = 3.2)
                    WbalCard(wbal, ftp = 199.0) { a, b -> focused = a to b }
                    BestEffortsCard(listOf(RideAnalysis.BestEffortEntry(30, "30 s", 233, record = "all")))
                    TimeInZonesCard(
                        power = listOf(RideAnalysis.ZoneBucket("Z1", "Recovery", 1800)),
                        hr = listOf(RideAnalysis.ZoneBucket("Z2", "Endurance", 1968)),
                    )
                }
            }
        }
        listOf("Rep by rep", "Heart-rate recovery", "Power and heart rate", "Endurance", "W′ balance and hard efforts", "Best efforts", "Best ever", "Time in zones", "Z2 Endurance", "32:48")
            .forEach { onNodeWithText(it).assertExists() }
        onNodeWithText("Match 2").performScrollTo().performClick()
        waitForIdle()
        assertEquals(1380 to 1620, focused)
    }

    @Test
    fun cardsWithoutDataStayHidden() = runComposeUiTest {
        setContent {
            DaftTheme {
                Column {
                    RepByRepCard(emptyList(), emptyList())
                    HrRecoveryCard(emptyList())
                    PowerHrCard(emptyList())
                    EnduranceCard(null, null)
                    WbalCard(null, 200.0) { _, _ -> }
                    BestEffortsCard(emptyList())
                    TimeInZonesCard(null, null)
                }
            }
        }
        listOf("Rep by rep", "Endurance", "Best efforts", "Time in zones").forEach { onNodeWithText(it).assertDoesNotExist() }
    }
}
