package fit.daft.app.shared

import androidx.compose.runtime.Composable
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import fit.daft.domain.model.TimerStatus
import fit.daft.feature.ride.RideScreen
import fit.daft.feature.ride.RideUiState
import fit.daft.ui.charts.WorkoutProfileBlock
import fit.daft.feature.ride.layout.RideTileCatalog
import fit.daft.training.model.PlanEntry
import fit.daft.training.model.SimpleWorkout
import fit.daft.training.model.SimpleWorkoutInterval
import fit.daft.training.model.SimpleWorkoutMeta
import fit.daft.ui.designsystem.DaftTheme
import fit.daft.ui.designsystem.DaftThemeMode
import fit.daft.ui.designsystem.DaftWindowSizeClass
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
 * Renders the full DaftApp for every tab at COMPACT, MEDIUM and EXPANDED sizes, empty and with data,
 * plus the Ride HUD mid-workout in DARK, LIGHT and OUTDOOR. Every frame is saved as a PNG under
 * `build/daft-render/` so each UI batch leaves before/after images to compare.
 */
class DaftAppRenderTest {
    private lateinit var dir: File
    private lateinit var container: AppContainer
    private val out = File(System.getProperty("user.dir"), "build/daft-render").apply { mkdirs() }

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("daft-app-render-").toFile()
        container = AppContainer(TestPlatformServices(dir))
        runBlocking { container.boot() }
    }

    @After
    fun tearDown() {
        container.close()
        dir.deleteRecursively()
    }

    private data class Size(val name: String, val w: Int, val h: Int, val cls: DaftWindowSizeClass)

    private val sizes = listOf(
        Size("phone", 390, 844, DaftWindowSizeClass.COMPACT),
        Size("landscape", 844, 390, DaftWindowSizeClass.MEDIUM),
        Size("desktop", 1280, 800, DaftWindowSizeClass.EXPANDED),
    )

    private fun render(name: String, size: Size, content: @Composable () -> Unit) {
        val scene = ImageComposeScene(width = size.w, height = size.h, density = Density(1f), content = content)
        try {
            scene.render(nanoTime = 0L)
            scene.render(nanoTime = 16_000_000L)
            val img = scene.render(nanoTime = 32_000_000L)
            assertEquals(size.w, img.width, name)
            assertEquals(size.h, img.height, name)
            File(out, "$name.png").writeBytes(img.encodeToData(EncodedImageFormat.PNG)!!.bytes)
        } finally {
            scene.close()
        }
    }

    private fun renderTabs(prefix: String): Int {
        var rendered = 0
        for (size in sizes) {
            // The four tabs and You, plus Settings (pinned on the rail, gear on You).
            for (tab in DaftTabs.ALL + DaftTabs.SETTINGS) {
                render("$prefix-$tab-${size.name}", size) {
                    DaftApp(container = container, initialTab = tab, forcedSizeClass = size.cls, preferNativeMap = false)
                }
                rendered++
            }
        }
        return rendered
    }

    @Test
    fun rendersAllTabsAndSettingsAtAllSizeClasses() {
        assertEquals(18, renderTabs("empty"))
    }

    @Test
    fun rendersTabsWithDataAndRideHudInEveryTheme() = runBlocking {
        val rider = container.rider.value!!
        val fit = fixturesDir().resolve("fit-roundtrip.fit")
        rider.feed.importActivityFile("fit-roundtrip.fit", fit.readBytes())
        val workout = SimpleWorkout(
            meta = SimpleWorkoutMeta(name = "Sweet spot 3x12"),
            intervals = listOf(
                SimpleWorkoutInterval(duration = 600.0, power = 0.6),
                SimpleWorkoutInterval(duration = 720.0, power = 0.9),
                SimpleWorkoutInterval(duration = 300.0, power = 0.55),
                SimpleWorkoutInterval(duration = 720.0, power = 0.9),
            ),
        )
        rider.repo.savePlanEntry(PlanEntry(id = "today", day = rider.todayIso(), workout = workout))
        assertEquals(18, renderTabs("data"))

        val riding = RideUiState(
            watchStatus = TimerStatus.STARTED, workoutStatus = TimerStatus.STARTED,
            workoutBlocks = listOf(600 to 0.55).plus(List(4) { listOf(240 to 1.1, 180 to 0.5) }.flatten()).plus(600 to 0.5)
                .map { (sec, pct) -> WorkoutProfileBlock(sec, pct, pct) },
            workoutPlayheadSec = 1500.0,
            power = 231.0, heartRate = 148.0, cadence = 91.0, speedMps = 9.4, distanceM = 18_400.0,
            elapsedSec = 2710, lapTimeSec = 312, powerTarget = 230.0, effectiveErgSetpoint = 230,
        )
        val states = mapOf("stopped" to RideUiState(), "riding" to riding, "paused" to riding.copy(watchStatus = TimerStatus.PAUSED))
        var hud = 0
        for (mode in listOf(DaftThemeMode.DARK, DaftThemeMode.LIGHT, DaftThemeMode.OUTDOOR)) {
            for ((label, state) in states) {
                for (size in sizes) {
                    render("ride-${mode.name.lowercase()}-$label-${size.name}", size) {
                        DaftTheme(mode = mode) {
                            RideScreen(
                                state = state,
                                layoutScreens = RideTileCatalog.defaultScreensFor(size.cls),
                                windowSizeClass = size.cls,
                                onIntent = {},
                                preferNativeMap = false,
                            )
                        }
                    }
                    hud++
                }
            }
        }
        assertEquals(27, hud)
        assertTrue(File(out, "ride-outdoor-riding-landscape.png").length() > 0)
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
