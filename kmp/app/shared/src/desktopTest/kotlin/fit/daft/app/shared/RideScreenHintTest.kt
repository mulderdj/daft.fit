package fit.daft.app.shared

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.unit.dp
import fit.daft.feature.ride.RideScreen
import fit.daft.feature.ride.RideUiState
import fit.daft.feature.ride.layout.RideTileCatalog
import fit.daft.ui.designsystem.DaftTheme
import fit.daft.ui.designsystem.DaftThemeMode
import fit.daft.ui.designsystem.DaftWindowSizeClass
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test

/** The Ride screens have no titles; a swipe shows the next one's name for a moment, as in the Capacitor app. */
@OptIn(ExperimentalTestApi::class)
class RideScreenHintTest {
    @Test
    fun aSwipeShowsTheScreensNameForAMoment() = runComposeUiTest {
        setContent {
            DaftTheme(mode = DaftThemeMode.LIGHT) {
                Box(Modifier.size(390.dp, 844.dp)) {
                    RideScreen(
                        state = RideUiState(),
                        layoutScreens = RideTileCatalog.defaultScreensFor(DaftWindowSizeClass.COMPACT),
                        windowSizeClass = DaftWindowSizeClass.COMPACT,
                        onIntent = {},
                        preferNativeMap = false,
                    )
                }
            }
        }
        onNodeWithText("Big numbers").assertDoesNotExist()
        onNodeWithText("Free ride").assertDoesNotExist()
        onRoot().performTouchInput { swipeLeft(startX = 350f, endX = 60f) }
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("Big numbers").fetchSemanticsNodes().isNotEmpty() }
        val out = File(System.getProperty("user.dir"), "build/daft-render").apply { mkdirs() }
        ImageIO.write(onRoot().captureToImage().toAwtImage(), "png", File(out, "ride-hint-phone.png"))
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("Big numbers").fetchSemanticsNodes().isEmpty() }
    }
}
