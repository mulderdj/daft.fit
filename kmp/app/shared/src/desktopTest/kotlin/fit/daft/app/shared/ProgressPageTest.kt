package fit.daft.app.shared

import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SkikoComposeUiTest
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runDesktopComposeUiTest
import fit.daft.domain.date.LocalDates
import fit.daft.feature.training.progress.ProgressLayoutStore
import fit.daft.training.model.RideSummary
import fit.daft.training.model.WellnessDay
import fit.daft.ui.designsystem.DaftWindowSizeClass
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import java.io.File
import java.nio.file.Files
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.swipe
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Progress in the whole app, with half a year of rides, runs and nights. */
@OptIn(ExperimentalTestApi::class)
class ProgressPageTest {
    private lateinit var dir: File
    private lateinit var container: AppContainer
    private val out = File("build/progress").apply { mkdirs() }

    @BeforeTest
    fun setUp() = runBlocking {
        dir = Files.createTempDirectory("daft-progress").toFile()
        container = AppContainer(TestPlatformServices(dir))
        val rider = container.boot()
        rider.vault.setItem("setup:done", "1")
        val today = rider.todayIso()
        for (i in 0 until 180 step 2) {
            val day = LocalDates.addDays(today, -i)
            val run = i % 8 == 4
            val up = 1.0 + (180 - i) / 1800.0
            rider.repo.saveSummary(
                RideSummary(
                    id = "r$i", day = day, start = 1_766_000_000_000L - i * 86_400_000L, name = if (run) "Easy run" else "Ride $i", sport = if (run) "running" else "cycling",
                    subSport = if (run) null else if (i % 6 == 0) "virtual" else "road",
                    duration = 3600.0, distance = if (run) 11_000.0 else 32_000.0, tss = 50.0 + i % 40, avgPower = if (run) null else 200.0, avgHr = 142.0,
                    best = if (run) emptyMap() else mapOf(5 to 820 * up, 60 to 450 * up, 120 to 350 * up, 300 to 292 * up, 600 to 275 * up, 1200 to 262 * up, 3600 to 240 * up),
                    zoneSeconds = listOf(600.0, 1500.0, 700.0, 500.0, 200.0, 80.0, 20.0),
                ),
            )
        }
        for (i in 0 until 90) {
            rider.repo.upsertWellnessDay(
                WellnessDay(
                    day = LocalDates.addDays(today, -i), rider = "default", hrv = 55.0 + i % 7, rhr = 50.0 + i % 3, sleepSeconds = 26_000.0, sleepScore = 82.0,
                    bodyBattery = 71.0, weight = 72.0, source = "garmin",
                ),
            )
        }
        rider.progress.refresh()
    }

    @AfterTest
    fun tearDown() {
        container.close()
        dir.deleteRecursively()
    }

    private fun SkikoComposeUiTest.shot(name: String) =
        File(out, "$name.png").writeBytes(Image.makeFromBitmap(onRoot().captureToImage().asSkiaBitmap()).encodeToData(EncodedImageFormat.PNG)!!.bytes)

    @Test
    fun theCardsAndTheEditorOnEveryScreen() {
        for ((name, w, h, cls) in listOf(
            Screen("phone", 390, 9000, DaftWindowSizeClass.COMPACT),
            Screen("landscape", 844, 5000, DaftWindowSizeClass.MEDIUM),
            Screen("desktop", 1280, 8000, DaftWindowSizeClass.EXPANDED),
        )) runDesktopComposeUiTest(width = w, height = h) {
            setContent { DaftApp(container = container, initialTab = DaftTabs.PROGRESS, forcedSizeClass = cls, preferNativeMap = false) }
            waitForIdle()
            for (title in listOf("Form", "Health", "Power curve", "CP and W′", "Running fitness", "Personal bests")) {
                assertTrue(onAllNodes(hasText(title)).fetchSemanticsNodes().isNotEmpty(), "$title on $name")
            }
            shot(name)
            assertTouchTargets("Progress $name", minTargets = 20)
            onNodeWithContentDescription("Edit layout").performClick()
            waitForIdle()
            shot("$name-edit")
            assertTouchTargets("Edit layout $name", minTargets = 6)
        }
    }

    private data class Screen(val name: String, val w: Int, val h: Int, val cls: DaftWindowSizeClass)

    @Test
    fun aCardIsRemovedMovedAndUndone() = runDesktopComposeUiTest(width = 1280, height = 4500) {
        setContent { DaftApp(container = container, initialTab = DaftTabs.PROGRESS, forcedSizeClass = DaftWindowSizeClass.EXPANDED, preferNativeMap = false) }
        waitForIdle()
        onNodeWithContentDescription("Edit layout").performClick()
        waitForIdle()
        for (name in listOf("Health", "CP and W′")) {
            onNodeWithContentDescription(name).performClick()
            onNodeWithText("Remove").performClick()
        }
        onNodeWithContentDescription("Undo").performClick()
        // Form is dropped on the other side of Weekly volume.
        val to = onNodeWithContentDescription("Weekly volume").getBoundsInRoot()
        onNodeWithContentDescription("Form").performTouchInput {
            down(center)
            advanceEventTime(600)
            moveBy(Offset(40f, 0f))
            repeat(10) { moveBy(Offset((to.right.toPx() - 40f) / 12f, 0f)) }
            up()
        }
        waitForIdle()
        onNodeWithContentDescription("Done").performClick()
        waitForIdle()
        val saved = ProgressLayoutStore(container.rider.value!!.kvStore).layouts.value.getValue(DaftWindowSizeClass.EXPANDED)
        assertEquals(listOf("health"), saved.filter { it.hidden }.map { it.id })
        assertTrue(saved.indexOfFirst { it.id == "form" } > saved.indexOfFirst { it.id == "volume" })
        assertEquals(0, onAllNodes(hasText("Last night", substring = true)).fetchSemanticsNodes().size)
        assertEquals(0, onAllNodes(hasContentDescription("Undo")).fetchSemanticsNodes().size)
    }

    /** A card is as high while it is edited as after, and as high as the rider pulls it. */
    @Test
    fun aCardIsPulledHigher() {
        for (it in listOf(Screen("phone", 412, 892, DaftWindowSizeClass.COMPACT), Screen("desktop", 1280, 1000, DaftWindowSizeClass.EXPANDED))) {
            runDesktopComposeUiTest(width = it.w, height = it.h) {
                setContent { DaftApp(container = container, initialTab = DaftTabs.PROGRESS, forcedSizeClass = it.cls, preferNativeMap = false) }
                waitForIdle()
                fun form() = ProgressLayoutStore(container.rider.value!!.kvStore).layouts.value.getValue(it.cls).first { it.id == "form" }
                onNodeWithContentDescription("Edit layout").performClick()
                waitForIdle()
                fun card() = onNodeWithContentDescription("Form").getBoundsInRoot()
                val usual = card()
                onNodeWithContentDescription("Form").performClick()
                waitForIdle()
                shot("${it.name}-real-size")
                fun pull(by: Float) {
                    val from = card().let { r -> Offset(r.left.value + 60, r.bottom.value - 2) }
                    onRoot().performTouchInput { down(from) }
                    for (n in 1..10) {
                        onRoot().performTouchInput { moveTo(from + Offset(0f, by * n / 10)) }
                        mainClock.advanceTimeBy(32)
                    }
                    onRoot().performTouchInput { up() }
                    waitForIdle()
                }
                pull(192f)
                assertEquals(usual.bottom + 192.dp - usual.top, card().bottom - card().top)
                assertEquals(usual.right, card().right)
                shot("${it.name}-higher")
                onNodeWithContentDescription("Done").performClick()
                waitForIdle()
                shot("${it.name}-higher-done")
                val rows = form().h!!
                // Back to its usual height, and then no lower than its content.
                onNodeWithContentDescription("Edit layout").performClick()
                waitForIdle()
                onNodeWithContentDescription("Form").performClick()
                pull(-600f)
                shot("${it.name}-lowest")
                assertTrue(form().h!! < rows)
                assertTrue(card().bottom < usual.bottom && card().bottom - card().top > 150.dp)
                assertEquals(1, container.rider.value!!.kvStore.let { kv -> ProgressLayoutStore(kv).layouts.value.getValue(it.cls).count { c -> c.h != null } })
            }
        }
    }

    /** Far down the page, a card's title is held: the edit opens with that card in the hand, and a swipe only scrolls. */
    @Test
    fun aHeldTitleStartsTheEditWhereThePageWas() = runDesktopComposeUiTest(width = 412, height = 892) {
        setContent { DaftApp(container = container, initialTab = DaftTabs.PROGRESS, forcedSizeClass = DaftWindowSizeClass.COMPACT, preferNativeMap = false) }
        waitForIdle()
        fun editing() = onAllNodes(hasContentDescription("Done")).fetchSemanticsNodes().isNotEmpty()
        onNodeWithText("Weekly volume").performScrollTo()
        onRoot().performTouchInput { swipe(Offset(200f, 700f), Offset(200f, 500f), 300) }
        waitForIdle()
        assertTrue(!editing())
        val title = onNodeWithText("Weekly volume").getBoundsInRoot().let { Offset(it.left.value + 20, it.top.value + 8) }
        onRoot().performTouchInput { down(title) }
        mainClock.advanceTimeBy(500)
        for (n in 1..8) {
            onRoot().performTouchInput { moveTo(title + Offset(0f, n * 3f)) }
            mainClock.advanceTimeBy(32)
        }
        waitForIdle()
        shot("held-title")
        assertTrue(editing())
        onRoot().performTouchInput { up() }
        waitForIdle()
        shot("held-title-dropped")
        val shown = ProgressLayoutStore(container.rider.value!!.kvStore).layouts.value.getValue(DaftWindowSizeClass.COMPACT)
        assertEquals(ProgressLayoutStore.defaults(DaftWindowSizeClass.COMPACT), shown)
    }
}
