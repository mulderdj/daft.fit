package fit.daft.app.shared

import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.test.DesktopComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runDesktopComposeUiTest
import fit.daft.feature.social.CirclesController
import fit.daft.protocol.ShareEndpoints
import fit.daft.sync.FakeNetwork
import fit.daft.sync.social.CircleRide
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import org.junit.After
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Two riders, each with the whole app, who only share a relay and a file server. PNGs go to `build/circles/`. */
@OptIn(ExperimentalTestApi::class)
class CirclesInAppTest {
    private val net = FakeNetwork()
    private val dirs = ArrayList<File>()
    private val apps = ArrayList<AppContainer>()
    private val out = File(System.getProperty("user.dir"), "build/circles").apply { mkdirs() }

    private class Device(val services: TestPlatformServices, val app: AppContainer) {
        val rider get() = app.rider.value!!
        val ui: CirclesController get() = rider.circlesUi
    }

    private fun device(name: String): Device {
        val dir = Files.createTempDirectory("daft-circles-").toFile().also(dirs::add)
        val services = TestPlatformServices(dir, net = net)
        val app = AppContainer(services).also(apps::add)
        runBlocking { app.boot() }
        app.riders.rename("default", name)
        app.rider.value!!.sharing.setEndpoints(ShareEndpoints(relays = listOf("wss://relay.example"), blossom = listOf("https://files.example")))
        return Device(services, app)
    }

    @After
    fun tearDown() {
        apps.forEach { it.close() }
        dirs.forEach { it.deleteRecursively() }
    }

    private suspend fun until(what: String, check: suspend () -> Boolean) =
        runCatching { withTimeout(20_000) { while (!check()) delay(20) } }.getOrElse { error("waited in vain for $what") }

    private fun DesktopComposeUiTest.shot(name: String) {
        waitForIdle()
        val image = Image.makeFromBitmap(onAllNodes(isRoot()).onLast().captureToImage().asSkiaBitmap())
        File(out, "$name.png").writeBytes(image.encodeToData(EncodedImageFormat.PNG)!!.bytes)
    }

    /** Twenty minutes past Alkmaar with power and heart rate. */
    private fun gpx(startMs: Long): ByteArray = buildString {
        append("""<?xml version="1.0"?><gpx version="1.1" creator="t"><trk><name>Dune loop</name><type>cycling</type><trkseg>""")
        for (t in 0..1200 step 2) {
            val a = t / 1200.0 * 6.283
            append("""<trkpt lat="${52.6 + 0.03 * kotlin.math.sin(a)}" lon="${4.7 + 0.04 * kotlin.math.cos(a)}"><ele>${10 + 8 * kotlin.math.sin(3 * a)}</ele>""")
            append("<time>${Instant.ofEpochMilli(startMs + t * 1000L)}</time><extensions><power>${200 + (t / 60 % 5) * 20}</power><hr>${130 + t / 60}</hr></extensions></trkpt>")
        }
        append("</trkseg></trk></gpx>")
    }.encodeToByteArray()

    @Test
    fun aRideGoesFromOneRiderToTheOther() {
        val anna = device("Anna")
        val bram = device("Bram")
        runBlocking {
            // Anna makes a circle; Bram follows the link and Anna says yes.
            anna.ui.create("Sunday club", mutual = true)
            until("the circle") { anna.ui.active().any { it.epoch != null } }
            val circle = anna.ui.active().single().id
            bram.app.handleDeepLink(assertNotNull(anna.ui.inviteUrl(circle)))
            bram.rider.social.handle(fit.daft.feature.social.SocialIntent.ConfirmPendingDeepLink)
            until("Bram's request") { anna.ui.refresh(force = true); anna.ui.circles.get(circle)!!.pendingKeys.isNotEmpty() }
            anna.ui.approve(circle, bram.ui.myKey())
            until("the yes") { bram.services.clock += 1000; bram.ui.refresh(force = true); bram.ui.active().isNotEmpty() }

            anna.rider.feed.importActivityFile("dunes.gpx", gpx(anna.services.clock - 7_200_000))
            anna.rider.feed.refresh()
            val rideId = anna.rider.feed.state.value.rides.first().summary.id
            val draft = assertNotNull(anna.ui.shareDraft(rideId))
            assertTrue(draft.relevant!!.containsAll(listOf("power", "hr", "gps", "elevation", "file")), "${draft.relevant}")
            // Bram looked before: news counts from then on.
            bram.rider.runBackground("test")
            bram.services.clock += 5_000
            anna.services.clock = bram.services.clock
            anna.ui.share(draft, listOf("circle:$circle"), mapOf("file" to true, "gps" to true, "power" to true, "hr" to true), emptyList())
            assertEquals(listOf("Sunday club"), anna.ui.sharedIndex()[rideId]!!.map { it.short })

            bram.services.clock += 120_000
            bram.rider.runBackground("test")
            val got = bram.ui.feed().items.single() as CircleRide
            assertEquals("Anna", got.who)
            assertTrue(bram.services.shownNotifications.any { it.title.contains("Anna") && it.body == "Sunday club" }, "${bram.services.shownNotifications}")
            assertTrue(assertNotNull(bram.ui.trackOf(got)).size > 50)

            // A group ride lands in Bram's calendar and leaves it again.
            anna.ui.postRide(circle, "Coffee ride", bram.services.clock + 86_400_000, "Station", "Easy pace", null, listOf(bram.ui.myKey())).getOrThrow()
            bram.ui.refresh(force = true)
            val plan = bram.ui.feed().items.filterIsInstance<fit.daft.sync.social.CircleNote>().single()
            bram.ui.answer(plan, going = true)
            until("the calendar entry") { bram.rider.repo.planEntries().any { it.groupRide == bram.ui.idOf(plan) && it.event?.name == "Coffee ride" } }
            bram.ui.answer(plan, going = false)
            until("it gone") { bram.rider.repo.planEntries().none { it.groupRide != null && !it.deleted } }
            bram.ui.setFeedView("circles")
        }

        runDesktopComposeUiTest(width = 412, height = 1500) {
            setContent { DaftApp(bram.app, initialTab = DaftTabs.FEED, preferNativeMap = false) }
            waitUntil("the ride's tile", 10_000) { onAllNodesWithText("dunes").fetchSemanticsNodes().isNotEmpty() }
            assertTouchTargets("circles", 5)
            shot("feed")
            onNodeWithText("dunes").performClick()
            waitUntil("the shared ride's analysis", 20_000) { !bram.rider.analysis.state.value.isLoading && bram.rider.analysis.state.value.readOnly }
            shot("post")
        }
        runDesktopComposeUiTest(width = 412, height = 1800) {
            setContent { DaftApp(anna.app, initialTab = DaftTabs.YOU, preferNativeMap = false) }
            onNodeWithText("Circles").performClick()
            shot("circles")
            assertTouchTargets("circles", 5)
        }
        runDesktopComposeUiTest(width = 412, height = 1200) {
            setContent { DaftApp(anna.app, initialTab = DaftTabs.FEED, preferNativeMap = false) }
            waitForIdle()
            shot("anna-feed")
            onAllNodesWithText("dunes").onFirst().performClick()
            waitForIdle()
            onNodeWithContentDescription("Share", substring = true).performClick()
            waitUntil("the Share window", 10_000) { onAllNodesWithText("Public").fetchSemanticsNodes().isNotEmpty() || onAllNodesWithText("Sunday club").fetchSemanticsNodes().size > 0 }
            shot("share")
        }
    }
}
