package fit.daft.app.shared

import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.runDesktopComposeUiTest
import androidx.compose.ui.unit.dp
import fit.daft.domain.model.ActivityKind
import fit.daft.domain.model.SportsChoice
import fit.daft.ui.designsystem.LocalSportsChoice
import androidx.compose.runtime.CompositionLocalProvider
import fit.daft.domain.model.ControlMode
import fit.daft.domain.model.TimerStatus
import fit.daft.feature.ride.RideBeaconCircle
import fit.daft.feature.ride.RideIntent
import fit.daft.feature.ride.RideScreen
import fit.daft.feature.ride.RideUiState
import fit.daft.feature.ride.layout.RideScreenConfig
import fit.daft.feature.ride.layout.RideTileCatalog
import fit.daft.feature.ride.layout.RideTilePlacement
import fit.daft.ui.designsystem.DaftTheme
import fit.daft.ui.designsystem.DaftThemeMode
import fit.daft.ui.designsystem.DaftWindowSizeClass
import kotlinx.coroutines.runBlocking
import org.junit.Test
import java.nio.file.Files
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The floating ride controls, the hold menu on Start, the trainer's panel and the trainer tile. */
@OptIn(ExperimentalTestApi::class)
class RideControlsTest {
    private val start = "Start ride"

    private fun ride(
        state: RideUiState,
        screens: List<RideScreenConfig> = RideTileCatalog.defaultCompactScreens(),
        sports: SportsChoice = SportsChoice.BOTH,
        block: ComposeUiTest.(sent: MutableList<RideIntent>) -> Unit,
    ) = runDesktopComposeUiTest(width = 390, height = 760) {
        val sent = mutableListOf<RideIntent>()
        mainClock.autoAdvance = false
        setContent {
            DaftTheme(mode = DaftThemeMode.DARK) {
                CompositionLocalProvider(LocalSportsChoice provides sports) {
                    RideScreen(state, screens, DaftWindowSizeClass.COMPACT, { sent += it }, Modifier.size(390.dp, 760.dp), preferNativeMap = false)
                }
            }
        }
        mainClock.advanceTimeBy(300)
        block(sent)
    }

    private fun ComposeUiTest.controls(label: String, count: Int) = onAllNodesWithContentDescription(label).assertCountEquals(count)

    @Test
    fun controlsStepAwayAndComeBackAtATouch() = ride(RideUiState()) { sent ->
        controls(start, 1)
        // The wait runs on real time here, not on the test's frame clock.
        mainClock.autoAdvance = true
        waitUntil(timeoutMillis = 10_000) { onAllNodesWithContentDescription(start).fetchSemanticsNodes().isEmpty() }
        // The touch that wakes them lands where Start appears, and must not start the ride.
        onRoot().performTouchInput { down(Offset(195f, 715f)); up() }
        waitUntil(timeoutMillis = 1_500) { onAllNodesWithContentDescription(start).fetchSemanticsNodes().size == 1 }
        assertFalse(RideIntent.Start in sent)
        onNodeWithContentDescription(start).performClick()
        assertTrue(RideIntent.Start in sent)
    }

    @Test
    fun holdPicksTheActivityOrACircleAndDoesNotStart() {
        val state = RideUiState(beaconCircles = listOf(RideBeaconCircle("c1", "Crew"), RideBeaconCircle("c2", "Family")))
        ride(state) { sent ->
            onNodeWithContentDescription(start).performTouchInput { longClick(durationMillis = 700) }
            mainClock.advanceTimeBy(400)
            onNodeWithText("Run on a treadmill").performClick()
            assertTrue(RideIntent.SetActivityKind(ActivityKind.RUN_INDOOR) in sent)
            mainClock.advanceTimeBy(400)
            onNodeWithContentDescription(start).performTouchInput { longClick(durationMillis = 700) }
            mainClock.advanceTimeBy(3_000)
            onNodeWithText("Family").performClick()
            assertTrue(RideIntent.SetLiveBeacon(true, "c2") in sent)
            assertFalse(RideIntent.Start in sent)
        }
    }

    @Test
    fun holdOffersOnlyTheChosenSport() = ride(RideUiState(activityKind = ActivityKind.RIDE_INDOOR), sports = SportsChoice.CYCLING) {
        onNodeWithContentDescription(start).performTouchInput { longClick(durationMillis = 700) }
        mainClock.advanceTimeBy(400)
        onNodeWithText("Run on a treadmill").assertDoesNotExist()
        onNodeWithText("Ride outdoors").assertExists()
    }

    @Test
    fun stopShowsOnlyWhilePaused() {
        ride(RideUiState(watchStatus = TimerStatus.STARTED)) {
            controls("Pause ride", 1)
            controls("Lap", 1)
            controls("End ride", 0)
        }
        ride(RideUiState(watchStatus = TimerStatus.PAUSED)) { sent ->
            controls("Resume", 1)
            onNodeWithContentDescription("End ride").performClick()
            assertTrue(RideIntent.RequestFinish in sent)
        }
    }

    @Test
    fun trainerTileIsOptionalAndAdjustsTheTarget() {
        val all = DaftWindowSizeClass.entries.flatMap { RideTileCatalog.defaultScreensFor(it) }
        assertTrue(all.none { s -> s.tiles.any { it.id == "trainer" } }, "off until the rider adds it")
        val screens = listOf(RideScreenConfig("ride", "Ride", listOf(RideTilePlacement("trainer", "wide"))))
        ride(RideUiState(controlMode = ControlMode.RESISTANCE, resistanceTarget = 20.0), screens) { sent ->
            onNodeWithContentDescription("Increase Resistance by 5 %").performTouchInput { down(center); up() }
            assertTrue(RideIntent.SetResistanceTarget(25.0) in sent)
        }
    }

    @Test
    fun trainerPillOpensTheTrainersModeAndTarget() {
        val dir = Files.createTempDirectory("daft-trainer-").toFile()
        val container = AppContainer(TestPlatformServices(dir))
        try {
            val rider = runBlocking { container.boot() }
            runDesktopComposeUiTest(width = 390, height = 844) {
                setContent {
                    DaftApp(container, initialTab = DaftTabs.RIDE, forcedSizeClass = DaftWindowSizeClass.COMPACT, preferNativeMap = false)
                }
                waitForIdle()
                onAllNodesWithContentDescription("Lock trainer mode").assertCountEquals(0)
                onNodeWithText("TRN").performClick()
                waitForIdle()
                onNodeWithContentDescription("Lock trainer mode").assertExists()
                onNodeWithText("Slope").performClick()
                waitUntil(timeoutMillis = 5_000) { rider.ride.state.value.controlMode == ControlMode.SIM }
            }
            assertEquals(ControlMode.SIM, rider.ride.state.value.controlMode)
        } finally {
            container.close()
            dir.deleteRecursively()
        }
    }
}
