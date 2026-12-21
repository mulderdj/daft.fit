package fit.daft.feature.analysis

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runComposeUiTest
import fit.daft.training.model.RideSummary
import fit.daft.ui.charts.ChartCursorState
import fit.daft.ui.charts.ChartViewportState
import fit.daft.ui.designsystem.DaftTheme
import fit.daft.ui.designsystem.DaftWindowSizeClass
import kotlin.test.Test
import kotlin.test.assertEquals

/** Delete has its own header button (as in the Capacitor app) and never runs without the confirm dialog. */
@OptIn(ExperimentalTestApi::class)
class AnalysisDeleteConfirmTest {
    @Test
    fun deleteAsksFirstAndCancelKeepsTheRide() = runComposeUiTest {
        var deletes = 0
        val state = AnalysisUiState(
            isLoading = true,
            rideId = "ride_1",
            summary = RideSummary(id = "ride_1", day = "2026-12-19", name = "Morning ride"),
        )
        setContent {
            DaftTheme {
                AnalysisContent(
                    state = state,
                    cursorState = ChartCursorState(),
                    viewportState = ChartViewportState(),
                    windowSizeClass = DaftWindowSizeClass.COMPACT,
                    onDeleteRide = { deletes++ },
                    preferNativeMap = false,
                )
            }
        }
        // One tap on the header's Delete button only opens the confirm dialog.
        onNodeWithContentDescription("Delete ride").performClick()
        waitForIdle()
        assertEquals(0, deletes, "Delete ran without confirmation")
        onNodeWithText("Delete this ride?").assertExists()
        onNodeWithText("Cancel").performClick()
        waitForIdle()
        assertEquals(0, deletes, "Cancel must keep the ride")
        onNodeWithText("Delete this ride?").assertDoesNotExist()

        // Confirming deletes exactly once.
        onNodeWithContentDescription("Delete ride").performClick()
        onNodeWithText("Delete").performClick()
        waitForIdle()
        assertEquals(1, deletes)
    }
}
