package fit.daft.app.shared

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runDesktopComposeUiTest
import fit.daft.ui.designsystem.DaftWindowSizeClass
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.runBlocking

/**
 * The shell matches the Capacitor app: four tabs, You from the photo pill (six rows), Settings
 * from the gear on You and pinned at the bottom of the desktop rail, with nine sections.
 */
@OptIn(ExperimentalTestApi::class)
class CapacitorLayoutTest {
    private lateinit var dir: File
    private lateinit var container: AppContainer

    @BeforeTest
    fun setUp() {
        dir = Files.createTempDirectory("daft-layout-").toFile()
        container = AppContainer(TestPlatformServices(dir))
        runBlocking { container.boot() }
    }

    @AfterTest
    fun tearDown() {
        container.close()
        dir.deleteRecursively()
    }

    private fun count(t: androidx.compose.ui.test.ComposeUiTest, text: String) =
        t.onAllNodes(hasText(text), useUnmergedTree = true).fetchSemanticsNodes().size

    @Test
    fun phoneHasFourTabsAndPhotoPillOpensYouWithSixRows() = runDesktopComposeUiTest(width = 390, height = 1600) {
        setContent { DaftApp(container = container, initialTab = DaftTabs.FEED, forcedSizeClass = DaftWindowSizeClass.COMPACT, preferNativeMap = false) }
        waitForIdle()
        for (tab in listOf("Ride", "Feed", "Plan", "Progress")) assertEquals(true, count(this, tab) >= 1, "tab $tab")
        assertEquals(0, count(this, "You"), "no You tab on the bar")
        assertEquals(0, count(this, "Settings"), "no Settings tab on the phone bar")
        onNode(hasContentDescription("profile, equipment and athletes", substring = true)).performClick()
        waitForIdle()
        for (row in listOf("Profile & Thresholds", "Equipment", "Challenges & Trophy Case", "Following", "Circles", "Athletes on this device")) {
            assertEquals(1, count(this, row), "You row $row")
        }
        onNodeWithContentDescription("Settings").performClick()
        waitForIdle()
        for (section in listOf("Connectors", "Devices & sync", "Ride behaviour", "Notifications", "Sharing & privacy", "Account & backup", "Appearance", "Storage", "About")) {
            assertEquals(true, count(this, section) >= 1, "Settings section $section")
        }
    }

    @Test
    fun desktopRailPinsSettingsAndHasNoYou() = runDesktopComposeUiTest(width = 1280, height = 800) {
        setContent { DaftApp(container = container, initialTab = DaftTabs.FEED, forcedSizeClass = DaftWindowSizeClass.EXPANDED, preferNativeMap = false) }
        waitForIdle()
        assertEquals(0, count(this, "You"))
        onNodeWithText("Settings").performClick()
        waitForIdle()
        assertEquals(true, count(this, "About") >= 1)
    }
}
