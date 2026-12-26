package fit.daft.app.shared

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SkikoComposeUiTest
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.runDesktopComposeUiTest
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import fit.daft.domain.model.TimerStatus
import fit.daft.feature.ride.RideIntent
import fit.daft.feature.ride.layout.RideTilePlacement
import fit.daft.ui.designsystem.DaftWindowSizeClass
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Edit layout on Ride with a finger, in the whole app: hold, drag, pull an edge, add, remove, other screens. */
@OptIn(ExperimentalTestApi::class)
class TileEditTest {
    private lateinit var dir: File
    private lateinit var container: AppContainer
    private val out = File("build/tile-edit").apply { mkdirs() }
    private val phone = DaftWindowSizeClass.COMPACT

    @BeforeTest
    fun setUp() = runBlocking {
        dir = Files.createTempDirectory("daft-tiles").toFile()
        container = AppContainer(TestPlatformServices(dir))
        container.boot().vault.setItem("setup:done", "1")
    }

    @AfterTest
    fun tearDown() {
        container.close()
        dir.deleteRecursively()
    }

    private fun screens() = container.rider.value!!.layoutStore.screensFor(phone)
    private fun tiles(screen: Int = 0): List<RideTilePlacement> = screens()[screen].tiles
    private fun ids(screen: Int = 0) = tiles(screen).map { it.id }
    private fun tile(id: String) = tiles().first { it.id == id }

    private fun page(w: Int = 412, h: Int = 892, cls: DaftWindowSizeClass = phone, block: SkikoComposeUiTest.() -> Unit) =
        runDesktopComposeUiTest(width = w, height = h) {
            setContent { DaftApp(container = container, initialTab = DaftTabs.RIDE, forcedSizeClass = cls, preferNativeMap = false) }
            waitForIdle()
            block()
        }

    private fun SkikoComposeUiTest.shot(name: String) =
        File(out, "$name.png").writeBytes(Image.makeFromBitmap(onRoot().captureToImage().asSkiaBitmap()).encodeToData(EncodedImageFormat.PNG)!!.bytes)

    private fun SkikoComposeUiTest.middle(name: String) = onNodeWithContentDescription(name).getBoundsInRoot().let { Offset((it.left + it.right).value / 2, (it.top + it.bottom).value / 2) }

    /** Down at [from], held for [hold] ms, along to [to]; stays down. */
    private fun SkikoComposeUiTest.drag(from: Offset, to: Offset, hold: Long = 0) {
        onRoot().performTouchInput { down(from) }
        if (hold > 0) mainClock.advanceTimeBy(hold)
        for (i in 1..12) {
            onRoot().performTouchInput { moveTo(from + (to - from) * (i / 12f)) }
            mainClock.advanceTimeBy(32)
        }
        waitForIdle()
    }

    private fun SkikoComposeUiTest.letGo() {
        onRoot().performTouchInput { up() }
        waitForIdle()
    }

    private fun SkikoComposeUiTest.there(name: String) = onAllNodes(hasContentDescription(name)).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun aHeldTileIsMovedAndTheEditStaysOpen() = page {
        val before = ids()
        shot("1-view")
        val from = onNodeWithText("Cadence").getBoundsInRoot().let { Offset(it.left.value + 20, it.top.value + 20) }
        drag(from, from + Offset(-120f, 0f), hold = 500)
        shot("2-in-hand")
        letGo()
        assertTrue(there("Done"))
        assertEquals(before.toSet(), ids().toSet())
        assertTrue(ids().indexOf("cadence") < ids().indexOf("heart-rate"), "${ids()}")
        shot("3-dropped")
        onNodeWithContentDescription("Undo").performClick()
        waitForIdle()
        assertEquals(before, ids())
        onNodeWithContentDescription("Done").performClick()
        waitForIdle()
        assertFalse(there("Undo"))
        assertTrue(there("Edit layout"))
    }

    @Test
    fun aHoldWithoutAMoveLeavesTheOrder() = page {
        val before = ids()
        for (name in listOf("Cadence", "Distance", "Power")) {
            val from = onNodeWithText(name).getBoundsInRoot().let { Offset(it.left.value + 20, it.top.value + 20) }
            drag(from, from + Offset(3f, 3f), hold = 500)
            letGo()
            assertEquals(before, ids(), name)
            onNodeWithContentDescription("Done").performClick()
            waitForIdle()
        }
    }

    @Test
    fun edgesArePulled() = page {
        onNodeWithContentDescription("Edit layout").performClick()
        waitForIdle()
        onNodeWithContentDescription("Power").performClick()
        waitForIdle()
        shot("4-picked")
        fun power() = onNodeWithContentDescription("Power").getBoundsInRoot()
        val row = power().height + 8.dp
        // Right: the two tiles beside it give way together.
        power().let { drag(Offset(it.right.value, it.top.value + 90), Offset(it.right.value - 66, it.top.value + 90)) }
        shot("5-pulling")
        letGo()
        assertEquals(listOf(6, 6, 6), listOf("power", "target", "interval-time").map { tile(it).w })
        // Down, one row.
        power().let { drag(Offset(it.left.value + 60, it.bottom.value), Offset(it.left.value + 60, it.bottom.value + row.value / 2)) }
        letGo()
        assertEquals(3, tile("power").h)
        shot("6-taller")
        // The top edge back.
        power().let { drag(Offset(it.left.value + 60, it.top.value), Offset(it.left.value + 60, it.top.value + 90)) }
        letGo()
        assertEquals(2, tile("power").h)
        // Left edge of the neighbour moves the same line.
        onNodeWithContentDescription("Target").performClick()
        waitForIdle()
        onNodeWithContentDescription("Target").getBoundsInRoot().let { drag(Offset(it.left.value, it.top.value + 40), Offset(it.left.value + 66, it.top.value + 40)) }
        letGo()
        assertEquals(listOf(8, 4, 4), listOf("power", "target", "interval-time").map { tile(it).w })
        assertTouchTargets("Edit layout phone", minTargets = 8)
    }

    @Test
    fun tilesAreRemovedAddedAndTakenToAnotherScreen() = page {
        onNodeWithContentDescription("Edit layout").performClick()
        waitForIdle()
        drag(middle("Cadence"), Offset(206f, 870f), hold = 350)
        shot("7-bin")
        letGo()
        assertFalse("cadence" in ids())
        assertTrue(onAllNodes(hasText("Cadence removed")).fetchSemanticsNodes().isNotEmpty())

        onNodeWithContentDescription("Add a tile").performClick()
        waitForIdle()
        shot("8-sheet")
        onNodeWithText("Graphs & Map").performScrollTo().performClick()
        waitForIdle()
        onNodeWithText("Live chart").assertExists()
        shot("8-sheet-graphs")
        onNodeWithText("All").performScrollTo().performClick()
        waitForIdle()
        onNodeWithContentDescription("Add Lap Power").performClick()
        waitForIdle()
        assertEquals("power-lap", ids().last())
        // Held and dragged out of the sheet, in front of the Power tile.
        drag(middle("Add 3s Power"), Offset(60f, 150f), hold = 350)
        shot("9-from-sheet")
        letGo()
        assertEquals("power-3s", ids().first(), "${ids()}")

        // At the side: to the next screen.
        val two = ids(1)
        val at = middle("Distance")
        drag(at, Offset(408f, at.y), hold = 350)
        waitUntil(timeoutMillis = 5_000) { container.rider.value!!.ride.state.value.selectedScreenIndex == 1 }
        onRoot().performTouchInput { moveTo(Offset(250f, 500f)) }
        waitForIdle()
        shot("10-next-screen")
        letGo()
        assertFalse("distance" in ids())
        assertEquals((two + "distance").toSet(), ids(1).toSet())
        assertEquals(1, container.rider.value!!.ride.state.value.selectedScreenIndex)
        onNodeWithContentDescription("Undo").performClick()
        waitForIdle()
        assertTrue("distance" in ids())
        assertEquals(two, ids(1))
    }

    @Test
    fun theTextGrowsWithTheTile() {
        for ((name, w, h, cls) in listOf(Win("phone", 412, 892, phone), Win("desktop", 1280, 800, DaftWindowSizeClass.EXPANDED))) page(w, h, cls) {
            fun label() = onNodeWithText("Heart Rate").getBoundsInRoot().height
            val before = label()
            val store = container.rider.value!!.layoutStore
            // Two rows high, and at least as wide as it was.
            store.save(cls, store.screensFor(cls).mapIndexed { i, s -> if (i > 0) s else s.copy(tiles = s.tiles.map { if (it.id in setOf("heart-rate", "cadence", "elapsed", "speed", "target")) it.copy(w = 6, h = 2) else it }) })
            waitForIdle()
            shot("12-text-$name")
            assertTrue(label() > before * 1.2f, "$name: $before -> ${label()}")
        }
    }

    @Test
    fun nothingIsHeldWhileRiding() = page {
        container.rider.value!!.ride.dispatch(RideIntent.Start)
        waitUntil(timeoutMillis = 5_000) { container.rider.value!!.ride.state.value.watchStatus != TimerStatus.STOPPED }
        waitForIdle()
        val from = onNodeWithText("Cadence").getBoundsInRoot().let { Offset(it.left.value + 20, it.top.value + 20) }
        drag(from, from + Offset(-120f, 0f), hold = 600)
        letGo()
        assertFalse(container.rider.value!!.ride.state.value.showLayoutEditor)
    }

    @Test
    fun wideWindowsAndLandscape() {
        for ((name, w, h, cls) in listOf(Win("landscape", 844, 390, DaftWindowSizeClass.MEDIUM), Win("desktop", 1280, 800, DaftWindowSizeClass.EXPANDED))) {
            container.rider.value!!.ride.dispatch(RideIntent.ToggleLayoutEditor(true))
            page(w, h, cls) {
                onNodeWithContentDescription("Power").performClick()
                waitForIdle()
                shot("11-$name")
                assertTouchTargets("Edit layout $name", minTargets = 8)
            }
        }
    }

    private data class Win(val name: String, val w: Int, val h: Int, val cls: DaftWindowSizeClass)
}
