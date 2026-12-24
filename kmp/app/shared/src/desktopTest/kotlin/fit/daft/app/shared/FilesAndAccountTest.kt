package fit.daft.app.shared

import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SkikoComposeUiTest
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runDesktopComposeUiTest
import fit.daft.domain.date.LocalDates
import fit.daft.storage.vault.PlatformSealer
import fit.daft.sync.identity.VaultStatus
import fit.daft.training.model.RideSummary
import fit.daft.ui.designsystem.DaftWindowSizeClass
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import java.io.File
import java.nio.file.Files
import java.time.Instant
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Files that come in (chosen on the Feed, or opened with the app) and an account key that won't open. */
@OptIn(ExperimentalTestApi::class)
class FilesAndAccountTest {
    private lateinit var dir: File
    private lateinit var services: TestPlatformServices
    private val out = File("build/files").apply { mkdirs() }

    @BeforeTest
    fun setUp() {
        dir = Files.createTempDirectory("daft-files").toFile()
        services = TestPlatformServices(dir)
    }

    @AfterTest
    fun tearDown() {
        dir.deleteRecursively()
    }

    private fun gpx(startMs: Long): ByteArray = buildString {
        append("""<?xml version="1.0"?><gpx version="1.1" creator="t"><trk><name>Dunes</name><type>cycling</type><trkseg>""")
        for (t in 0..600 step 5) {
            append("""<trkpt lat="${52.6 + t / 40_000.0}" lon="4.7"><ele>${10 + t % 20}</ele><time>${Instant.ofEpochMilli(startMs + t * 1000L)}</time></trkpt>""")
        }
        append("</trkseg></trk></gpx>")
    }.encodeToByteArray()

    private fun ComposeUiTest.has(text: String) = onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()
    private fun ComposeUiTest.awaitText(text: String) = waitUntil("shows \"$text\"", 10_000) { has(text) }
    private fun SkikoComposeUiTest.shot(name: String) =
        File(out, "$name.png").writeBytes(Image.makeFromBitmap(onRoot().captureToImage().asSkiaBitmap()).encodeToData(EncodedImageFormat.PNG)!!.bytes)

    @Test
    fun manyFilesAtOnce() = runDesktopComposeUiTest(width = 390, height = 1600) {
        val container = AppContainer(services)
        val rider = runBlocking { container.boot() }
        val today = rider.todayIso()
        runBlocking {
            rider.repo.saveSummary(
                RideSummary(
                    id = "r1", day = LocalDates.addDays(today, -1), start = services.clock - 86_400_000L, name = "Threshold", sport = "cycling", duration = 3600.0,
                    distance = 32_000.0, tss = 95.0, np = 251.0, avgHr = 158.0, kj = 820.0, zoneSeconds = listOf(600.0, 900.0, 700.0, 1100.0, 200.0, 80.0, 20.0),
                ),
            )
            rider.feed.refresh()
        }
        setContent { DaftApp(container = container, initialTab = DaftTabs.FEED, forcedSizeClass = DaftWindowSizeClass.COMPACT, preferNativeMap = false) }
        val asked = ArrayList<Int>()
        runBlocking {
            container.importFiles(
                listOf(gpx(services.clock - 7_200_000), gpx(services.clock - 7_200_000), gpx(services.clock - 180_000_000), "no".encodeToByteArray()).mapIndexed { i, bytes ->
                    suspend {
                        asked += rider.feed.state.value.importing!!.first
                        PickedFile("dunes-$i.gpx", bytes)
                    }
                },
            )
        }
        assertEquals(listOf(0, 1, 2, 3), asked, "each file is read when its turn comes")
        awaitText("Imported 2 rides. 1 was already there. Could not read: dunes-3.gpx.")
        assertEquals(3, rider.feed.state.value.rides.size)
        awaitText("251 W")
        awaitText("Connect Garmin in Connectors")
        shot("feed-phone")
        assertTouchTargets("Feed", minTargets = 6)
        container.close()
    }

    @Test
    fun aFileOpenedWithTheAppAsksWhatItIs() = runDesktopComposeUiTest(width = 390, height = 844) {
        val container = AppContainer(services)
        val rider = runBlocking { container.boot().also { container.openFile("dunes.gpx", gpx(services.clock - 7_200_000)) } }
        setContent { DaftApp(container = container, initialTab = DaftTabs.RIDE, forcedSizeClass = DaftWindowSizeClass.COMPACT, preferNativeMap = false) }
        awaitText("Add dunes.gpx as an activity you did, or as a workout to ride?")
        onNodeWithText("Activity").performClick()
        awaitText("Imported 1 ride.")
        assertNull(container.openedFile.value)
        assertEquals(1, rider.feed.state.value.rides.size)

        runBlocking { container.openFile("dunes.gpx", gpx(services.clock - 7_200_000)) }
        awaitText("Open file")
        onNodeWithText("Workout").performClick()
        awaitText("added to your workouts")
        container.close()
    }

    @Test
    fun aLockedAccountKeySaysSoUntilItOpens() = runDesktopComposeUiTest(width = 390, height = 1200) {
        runBlocking { AppContainer(services).run { boot(); close() } }
        var locked = true
        val container = AppContainer(
            object : PlatformAppServices by services {
                override suspend fun sealers(): List<PlatformSealer> = services.sealers().map { real ->
                    object : PlatformSealer by real {
                        override suspend fun open(data: String): String = if (locked) error("keyring locked") else real.open(data)
                    }
                }
            },
        )
        val rider = runBlocking { container.boot() }
        assertEquals(VaultStatus.LOCKED, rider.accountKey.value)
        setContent { DaftApp(container = container, initialTab = DaftTabs.YOU, forcedSizeClass = DaftWindowSizeClass.COMPACT, preferNativeMap = false) }
        awaitText("Circles")
        onAllNodes(hasText("Circles"))[0].performClick()
        awaitText("Account key is locked")
        shot("locked")
        onNodeWithText("Retry unlock").performClick()
        waitForIdle()
        awaitText("Account key is locked")
        onNodeWithText("Recover Account").performClick()
        awaitText("Account & backup")
        awaitText("Account key is locked")
        locked = false
        onNodeWithText("Retry unlock").performClick()
        waitUntil("the notice goes", 10_000) { !has("Account key is locked") }
        assertEquals(VaultStatus.READY, rider.accountKey.value)
        container.close()
    }
}
