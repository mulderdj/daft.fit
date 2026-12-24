package fit.daft.app.shared

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.runDesktopComposeUiTest
import androidx.compose.ui.unit.Density
import fit.daft.training.model.PlanEntry
import fit.daft.training.model.SimpleWorkout
import fit.daft.training.model.SimpleWorkoutInterval
import fit.daft.training.model.SimpleWorkoutMeta
import fit.daft.ui.designsystem.DaftChipSelect
import fit.daft.ui.designsystem.DaftMenuItem
import fit.daft.ui.designsystem.DaftOverflowMenu
import fit.daft.ui.designsystem.DaftSegmentedControl
import fit.daft.ui.designsystem.DaftTheme
import fit.daft.ui.designsystem.DaftWindowSizeClass
import fit.daft.ui.designsystem.i18n.DaftLocale
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.EncodedImageFormat
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Batch 3 of the UI audit: keyboard use on desktop (arrow keys inside segmented controls, Esc
 * closes menus), and the key screens in French and Dutch (the longest labels) at phone portrait,
 * phone landscape and desktop sizes, with the 48dp / no-overlap touch check. PNGs go to
 * `build/ui-batch3/`.
 */
@OptIn(ExperimentalTestApi::class)
class Batch3UiTest {
    private lateinit var dir: File
    private lateinit var container: AppContainer
    private val out = File(System.getProperty("user.dir"), "build/ui-batch3").apply { mkdirs() }
    private val rider get() = container.rider.value!!

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("daft-batch3-").toFile()
        container = AppContainer(TestPlatformServices(dir))
        runBlocking {
            container.boot()
            rider.feed.importActivityFile("fit-roundtrip.fit", fixturesDir().resolve("fit-roundtrip.fit").readBytes())
            val workout = SimpleWorkout(
                meta = SimpleWorkoutMeta(name = "Sweet spot 3x12"),
                intervals = listOf(SimpleWorkoutInterval(duration = 600.0, power = 0.6), SimpleWorkoutInterval(duration = 720.0, power = 0.9)),
            )
            rider.repo.savePlanEntry(PlanEntry(id = "today", day = rider.todayIso(), workout = workout))
        }
    }

    @After
    fun tearDown() {
        container.close()
        dir.deleteRecursively()
    }

    @Test
    fun arrowKeysMoveTheSegmentedSelection() = runDesktopComposeUiTest(width = 600, height = 200) {
        var selected by mutableStateOf("Days")
        setContent {
            DaftTheme {
                DaftSegmentedControl(options = listOf("Days", "Week", "Year"), selected = selected, onSelect = { selected = it }, labelOf = { it })
            }
        }
        onNodeWithText("Days").requestFocus()
        onNodeWithText("Days").performKeyInput { pressKey(Key.DirectionRight) }
        waitForIdle()
        assertEquals("Week", selected)
        onNodeWithText("Week").performKeyInput { pressKey(Key.DirectionRight) }
        onNodeWithText("Year").performKeyInput { pressKey(Key.DirectionRight) }
        waitForIdle()
        assertEquals("Year", selected, "the last option stays selected at the end")
        onNodeWithText("Year").performKeyInput { pressKey(Key.DirectionLeft) }
        waitForIdle()
        assertEquals("Week", selected)
        onNodeWithText("Week").assertIsSelected()
    }

    @Test
    fun escapeClosesAnOpenChipSelect() = runDesktopComposeUiTest(width = 600, height = 400) {
        setContent {
            DaftTheme {
                DaftChipSelect(options = listOf("Calm", "Drill sergeant"), selected = "Calm", onSelect = {}, labelOf = { it }, contentDescription = "Tone")
            }
        }
        onNodeWithContentDescription("Tone", substring = true).performClick()
        waitForIdle()
        assertEquals(1, onAllNodesWithTextCount("Drill sergeant"), "the menu is open")
        onNodeWithText("Drill sergeant").performKeyInput { pressKey(Key.Escape) }
        waitForIdle()
        assertEquals(0, onAllNodesWithTextCount("Drill sergeant"), "Esc closed the menu")
    }

    @Test
    fun escapeClosesAnOpenOverflowMenu() = runDesktopComposeUiTest(width = 600, height = 400) {
        setContent {
            DaftTheme {
                DaftOverflowMenu(items = listOf(DaftMenuItem("Export FIT") {}, DaftMenuItem("Crop") {}), contentDescription = "More ride actions")
            }
        }
        onNodeWithContentDescription("More ride actions").performClick()
        waitForIdle()
        assertEquals(1, onAllNodesWithTextCount("Export FIT"))
        onNodeWithText("Export FIT").performKeyInput { pressKey(Key.Escape) }
        waitForIdle()
        assertEquals(0, onAllNodesWithTextCount("Export FIT"))
    }

    private fun androidx.compose.ui.test.ComposeUiTest.onAllNodesWithTextCount(text: String) =
        onAllNodes(androidx.compose.ui.test.hasText(text)).fetchSemanticsNodes().size

    private val tabs = listOf(DaftTabs.RIDE, DaftTabs.FEED, DaftTabs.PLAN, DaftTabs.PROGRESS, DaftTabs.YOU, DaftTabs.SETTINGS)

    @Test
    fun frenchAndDutchKeepEveryTarget48dpWithoutOverlap() {
        // Phone portrait and landscape, each also 4000px tall so a scrolling screen is measured whole.
        val phones = listOf(
            Triple(390, 844, DaftWindowSizeClass.COMPACT),
            Triple(844, 390, DaftWindowSizeClass.MEDIUM),
            Triple(390, 4000, DaftWindowSizeClass.COMPACT),
            Triple(844, 4000, DaftWindowSizeClass.MEDIUM),
        )
        for (locale in listOf(DaftLocale.FR, DaftLocale.NL)) {
            container.localeController.select(locale)
            for ((w, h, cls) in phones) for (tab in tabs) {
                runDesktopComposeUiTest(width = w, height = h) {
                    setContent { DaftApp(container = container, initialTab = tab, forcedSizeClass = cls, preferNativeMap = false) }
                    assertTouchTargets("${locale.name} $tab ${w}x$h", minTargets = 3)
                }
            }
        }
    }

    @Test
    fun savesFrenchAndDutchCapturesAtThreeSizes() {
        val sizes = listOf(
            Triple("390x844", 390 to 844, DaftWindowSizeClass.COMPACT),
            Triple("844x390", 844 to 390, DaftWindowSizeClass.MEDIUM),
            Triple("1280x800", 1280 to 800, DaftWindowSizeClass.EXPANDED),
        )
        var n = 0
        for (locale in listOf(DaftLocale.FR, DaftLocale.NL)) {
            container.localeController.select(locale)
            for ((size, wh, cls) in sizes) for (tab in tabs) {
                capture("${locale.name.lowercase()}-$tab-$size", wh.first, wh.second) {
                    DaftApp(container = container, initialTab = tab, forcedSizeClass = cls, preferNativeMap = false)
                }
                n++
            }
        }
        assertEquals(36, n)
        assertTrue(File(out, "nl-settings-1280x800.png").length() > 0)
    }

    private fun capture(name: String, w: Int, h: Int, content: @Composable () -> Unit) {
        val scene = ImageComposeScene(width = w, height = h, density = Density(1f), content = content)
        try {
            scene.render(nanoTime = 0L)
            scene.render(nanoTime = 16_000_000L)
            val img = scene.render(nanoTime = 32_000_000L)
            File(out, "$name.png").writeBytes(img.encodeToData(EncodedImageFormat.PNG)!!.bytes)
        } finally {
            scene.close()
        }
    }

    private fun fixturesDir(): File {
        var d: File? = File(System.getProperty("user.dir")).absoluteFile
        while (d != null) {
            val f = File(d, "test-fixtures")
            if (File(f, "fit-roundtrip.fit").isFile) return f
            d = d.parentFile
        }
        error("kmp/test-fixtures not found")
    }
}
