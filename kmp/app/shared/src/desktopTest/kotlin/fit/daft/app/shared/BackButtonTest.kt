package fit.daft.app.shared

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runDesktopComposeUiTest
import androidx.compose.ui.unit.dp
import fit.daft.ui.designsystem.DaftBackActions
import fit.daft.ui.designsystem.DaftWindowSizeClass
import fit.daft.ui.designsystem.LocalDaftBack
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

/** The phone's Back button goes back one page at a time and only leaves the app from the first page. */
@OptIn(ExperimentalTestApi::class)
class BackButtonTest {
    private lateinit var dir: File
    private lateinit var container: AppContainer
    private val back = DaftBackActions()

    @BeforeTest
    fun setUp() {
        dir = Files.createTempDirectory("daft-back-").toFile()
        container = AppContainer(TestPlatformServices(dir))
        runBlocking { container.boot() }
    }

    @AfterTest
    fun tearDown() {
        container.close()
        dir.deleteRecursively()
    }

    private fun ComposeUiTest.shows(text: String) = onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()

    private fun ComposeUiTest.goBack() {
        assertTrue(runOnIdle { back.goBack() })
        waitForIdle()
    }

    @Test
    fun backClosesOnePageAtATime() = runDesktopComposeUiTest(width = 390, height = 1600) {
        setContent {
            CompositionLocalProvider(LocalDaftBack provides back) {
                DaftApp(container = container, initialTab = DaftTabs.FEED, forcedSizeClass = DaftWindowSizeClass.COMPACT, preferNativeMap = false)
            }
        }
        waitForIdle()
        assertFalse(back.canGoBack, "nothing to close on the first page")

        onNode(hasContentDescription("profile, equipment and athletes", substring = true)).performClick()
        onNodeWithText("Equipment").performClick()
        waitForIdle()
        assertFalse(shows("Challenges & Trophy Case"))
        goBack()
        assertTrue(shows("Challenges & Trophy Case"), "Equipment goes back to You")

        onNodeWithContentDescription("Settings").performClick()
        onNodeWithText("Appearance").performClick()
        waitForIdle()
        assertFalse(shows("Storage"))
        goBack()
        waitUntil("a section goes back to the list of sections", 5_000) { shows("Storage") }
        goBack()
        assertTrue(shows("Challenges & Trophy Case"), "Settings goes back to You")
        goBack()
        assertFalse(shows("Challenges & Trophy Case"), "You goes back to Feed")
        assertEquals(false, back.canGoBack)
    }

    @Test
    fun aMessageOnTheRidePageStaysClearOfTheRideButtons() = runDesktopComposeUiTest(width = 390, height = 800) {
        setContent {
            DaftApp(container = container, initialTab = DaftTabs.RIDE, forcedSizeClass = DaftWindowSizeClass.COMPACT, preferNativeMap = false)
        }
        waitForIdle()
        container.say("Lap 1")
        waitUntil("the message shows", 5_000) { shows("Lap 1") }
        assertTrue(onNodeWithText("Lap 1").getUnclippedBoundsInRoot().bottom < 400.dp)
    }
}
