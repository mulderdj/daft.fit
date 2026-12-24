package fit.daft.app.shared

import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.runDesktopComposeUiTest
import androidx.compose.ui.test.withKeyDown
import fit.daft.domain.model.ControlMode
import fit.daft.domain.model.TimerStatus
import fit.daft.ui.designsystem.DaftGlossary
import fit.daft.ui.designsystem.DaftWindowSizeClass
import fit.daft.ui.designsystem.i18n.DaftLocale
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The keyboard shortcuts of the web app, and the figures that explain themselves on a tap. */
@OptIn(ExperimentalTestApi::class)
class ShortcutsAndTermsTest {
    private lateinit var dir: File
    private lateinit var container: AppContainer
    private lateinit var rider: RiderScope
    private val out = File("build/shortcuts").apply { mkdirs() }

    @BeforeTest
    fun setUp() {
        dir = Files.createTempDirectory("daft-keys").toFile()
        container = AppContainer(TestPlatformServices(dir))
        rider = runBlocking { container.boot() }
    }

    @AfterTest
    fun tearDown() {
        container.close()
        dir.deleteRecursively()
    }

    private fun ComposeUiTest.has(text: String) = onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()
    private fun ComposeUiTest.press(key: Key, with: Key? = null) = onAllNodes(isRoot()).onLast().performKeyInput {
        if (with == null) pressKey(key) else withKeyDown(with) { pressKey(key) }
    }
    private fun ComposeUiTest.awaitThat(what: String, check: () -> Boolean) = waitUntil(what, 10_000) { check() }
    private val ride get() = rider.ride.state.value

    @Test
    fun theRideIsRiddenFromTheKeyboard() = runDesktopComposeUiTest(width = 1280, height = 800) {
        setContent { DaftApp(container = container, initialTab = DaftTabs.RIDE, forcedSizeClass = DaftWindowSizeClass.EXPANDED, preferNativeMap = false) }
        waitForIdle()
        press(Key.L)
        press(Key.R)
        awaitThat("resistance") { ride.controlMode == ControlMode.RESISTANCE }
        awaitThat("says so") { has("Resistance mode") }
        val before = ride.resistanceTarget
        press(Key.DirectionUp)
        awaitThat("a step up") { ride.resistanceTarget == before + 5.0 }
        press(Key.E)
        awaitThat("ERG") { ride.controlMode == ControlMode.ERG }
        val watts = ride.powerTarget
        press(Key.DirectionUp)
        press(Key.DirectionUp)
        press(Key.DirectionDown)
        awaitThat("one step up in all") { ride.powerTarget == watts + 5.0 }
        press(Key.DirectionRight)
        awaitThat("next screen") { ride.selectedScreenIndex == 1 }
        press(Key.DirectionLeft)
        awaitThat("back") { ride.selectedScreenIndex == 0 }
        assertEquals(0, ride.lapCount, "no lap before the ride")

        press(Key.Spacebar)
        awaitThat("riding") { ride.watchStatus == TimerStatus.STARTED }
        press(Key.L)
        awaitThat("a lap") { ride.lapCount == 1 }
        awaitThat("says which lap") { has("Lap 1 · 00:0") }
        press(Key.Spacebar)
        awaitThat("paused") { ride.watchStatus == TimerStatus.PAUSED }

        // Ride keys belong to the Ride page.
        press(Key.Two, Key.AltLeft)
        awaitThat("Feed") { has("Import") }
        press(Key.R)
        waitForIdle()
        assertEquals(ControlMode.ERG, ride.controlMode)
        press(Key.Comma, Key.CtrlLeft)
        awaitThat("Settings") { has("Appearance") }
        press(Key.One, Key.CtrlLeft)
        press(Key.Slash, Key.ShiftLeft)
        awaitThat("the list of shortcuts") { has("Keyboard shortcuts") }
        press(Key.R)
        waitForIdle()
        assertEquals(ControlMode.ERG, ride.controlMode, "not while a dialog is open")
        File(out, "dialog.png").writeBytes(Image.makeFromBitmap(onAllNodes(isRoot()).onLast().captureToImage().asSkiaBitmap()).encodeToData(EncodedImageFormat.PNG)!!.bytes)
        onNodeWithText("Close").performClick()
        awaitThat("closed") { !has("Keyboard shortcuts") }
        press(Key.R)
        awaitThat("the keys work again") { ride.controlMode == ControlMode.RESISTANCE }
    }

    @Test
    fun typingIsNotAShortcut() = runDesktopComposeUiTest(width = 1280, height = 1400) {
        setContent { DaftApp(container = container, initialTab = DaftTabs.SETTINGS, forcedSizeClass = DaftWindowSizeClass.EXPANDED, preferNativeMap = false) }
        waitForIdle()
        awaitThat("a field") { onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
        onAllNodes(hasSetTextAction()).onFirst().performClick()
        waitForIdle()
        press(Key.Slash, Key.ShiftLeft)
        waitForIdle()
        assertTrue(!has("Keyboard shortcuts"))
    }

    @Test
    fun aFigureExplainsItself() = runDesktopComposeUiTest(width = 390, height = 2400) {
        runBlocking { rider.progress.refresh() }
        setContent { DaftApp(container = container, initialTab = DaftTabs.PROGRESS, forcedSizeClass = DaftWindowSizeClass.COMPACT, preferNativeMap = false) }
        awaitThat("Form card") { has("Fatigue") }
        onAllNodesWithText("Fatigue").onFirst().performClick()
        awaitThat("explained") { onAllNodes(isPopup()).fetchSemanticsNodes().isNotEmpty() }
        press(Key.Escape)
        awaitThat("closed") { onAllNodes(isPopup()).fetchSemanticsNodes().isEmpty() }
        File(out, "progress.png").writeBytes(Image.makeFromBitmap(onRoot().captureToImage().asSkiaBitmap()).encodeToData(EncodedImageFormat.PNG)!!.bytes)
        assertTouchTargets("Progress", minTargets = 4)
    }

    @Test
    fun labelsAreFoundInEachLanguage() {
        assertEquals("ef", DaftGlossary.keyOf("Efficiency (NP/HR)", DaftLocale.EN))
        assertEquals("fitness", DaftGlossary.keyOf("CTL", DaftLocale.NL))
        assertEquals("wprime", DaftGlossary.keyOf("W′", DaftLocale.FR))
        assertNull(DaftGlossary.keyOf("Name", DaftLocale.EN))
        for (locale in DaftLocale.entries) for (key in DaftGlossary.KEYS) {
            assertTrue(fit.daft.ui.designsystem.i18n.DaftStrings.t("term.$key.text", locale = locale).length > 20, "$key in $locale")
        }
    }
}
