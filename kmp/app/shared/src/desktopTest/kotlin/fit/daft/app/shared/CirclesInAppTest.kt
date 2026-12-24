package fit.daft.app.shared

import fit.daft.sync.social.WitnessCheck
import fit.daft.sync.social.DryRun
import fit.daft.sync.social.CircleNote
import fit.daft.sync.social.ChallengesManager
import fit.daft.protocol.grading.SegmentMatcher
import fit.daft.protocol.grading.GradeAssetsV2
import fit.daft.protocol.MedalThresholds
import fit.daft.protocol.LatLon
import fit.daft.protocol.Challenges
import fit.daft.protocol.ChallengeV2Input
import fit.daft.protocol.ChallengeSpecV2
import fit.daft.protocol.BlockSpec
import fit.daft.feature.social.Made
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

    /** Anna makes a circle; Bram follows the link and Anna says yes. */
    private suspend fun club(anna: Device, bram: Device): String {
        anna.ui.create("Sunday club", mutual = true)
        until("the circle") { anna.ui.active().any { it.epoch != null } }
        val circle = anna.ui.active().single().id
        bram.app.handleDeepLink(assertNotNull(anna.ui.inviteUrl(circle)))
        bram.rider.social.handle(fit.daft.feature.social.SocialIntent.ConfirmPendingDeepLink)
        until("Bram's request") { anna.ui.refresh(force = true); anna.ui.circles.get(circle)!!.pendingKeys.isNotEmpty() }
        anna.ui.approve(circle, bram.ui.myKey())
        until("the yes") { bram.services.clock += 1000; bram.ui.refresh(force = true); bram.ui.active().isNotEmpty() }
        return circle
    }

    @Test
    fun aRideGoesFromOneRiderToTheOther() {
        val anna = device("Anna")
        val bram = device("Bram")
        runBlocking {
            val circle = club(anna, bram)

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

    @Test
    fun aChallengeIsMadeJoinedRiddenAndVerified() {
        val anna = device("Anna")
        val bram = device("Bram")
        val tick = { ms: Long -> bram.services.clock = maxOf(anna.services.clock, bram.services.clock) + ms; anna.services.clock = bram.services.clock }
        lateinit var coordinate: String
        lateinit var bramsRide: String
        runBlocking {
            val circle = club(anna, bram)
            tick(5_000)
            // Anna cuts a segment out of a ride of hers and posts it to the circle.
            anna.rider.feed.importActivityFile("dunes.gpx", gpx(anna.services.clock - 90_000_000))
            val annas = anna.rider.challengesUi
            val source = annas.cropCandidates().single()
            val line = annas.trackOf(source.id).filter { it.d in 1000.0..6000.0 }
            val seg = SegmentMatcher.segmentFromTrack(line.map { LatLon(it.lat, it.lon) })
            val spec = ChallengeSpecV2(
                block = BlockSpec.Segment(
                    polyline = seg.polyline, lengthM = seg.lengthM, startBearingDeg = seg.startBearingDeg, finishBearingDeg = seg.finishBearingDeg,
                    gateM = 20, corridorM = 20, minCoveragePct = seg.minCoveragePct, medals = MedalThresholds(bronze = 1200.0, gold = 60.0),
                ),
            )
            assertTrue((annas.dryRun("cycling", spec, GradeAssetsV2(segmentPolyline = seg.polyline)) as DryRun.PerRide).hits.isNotEmpty(), "her own ride has it")
            val made = annas.publishStudio(ChallengeV2Input(ChallengesManager.newId(), "Dune sprint", sport = "cycling", spec = spec), null, listOf(circle), "Who is first?").getOrThrow()
            coordinate = (made as Made.Published).challenge.coordinate

            // Bram sees it in the circle and joins there; the next ride along it earns the medal by itself.
            tick(60_000)
            bram.ui.refresh(force = true)
            val post = bram.ui.feed().items.single() as CircleNote
            assertEquals("Who is first?", post.text)
            bram.rider.challengesUi.joinFrom(post)
            until("Bram in the challenge") { bram.rider.challenges.isJoined(coordinate) }
            tick(3_600_000)
            bram.rider.feed.importActivityFile("dunes.gpx", gpx(bram.services.clock - 1_500_000))
            bram.rider.feed.refresh()
            bramsRide = bram.rider.feed.state.value.rides.first().summary.id
            bram.rider.runBackground("test")
            assertEquals("bronze", bram.rider.challenges.earnedFor(coordinate)?.medal)
            assertTrue(bram.services.shownNotifications.any { it.body == "Dune sprint" }, "${bram.services.shownNotifications}")
            assertTrue(bram.rider.challenges.awards().isEmpty(), "nothing goes out by itself")

            // He publishes it and shares the ride; Anna's device rides it again and signs what it found.
            bram.rider.challengesUi.publishAward(coordinate)
            until("the medal published") { bram.rider.challenges.awards(bram.ui.myKey()).isNotEmpty() }
            tick(5_000)
            val draft = assertNotNull(bram.ui.shareDraft(bramsRide))
            bram.ui.share(draft, listOf("circle:$circle"), mapOf("file" to true, "gps" to true, "power" to true, "hr" to true), emptyList())
            tick(60_000)
            annas.checkCircles()
            until("the check") { annas.verifiable.value != null }
            val claim = annas.verifiable.value!!.single()
            assertEquals(WitnessCheck.OK, claim.result)
            annas.verify(claim)
            until("the mark sent") { annas.verifiable.value!!.single().done }
            tick(60_000)
            until("the mark received") { bram.ui.refresh(force = true); bram.rider.challenges.awards(bram.ui.myKey()).any { it.award.witnesses.isNotEmpty() } }
            until("the standings") { annas.standings(circle, anna.rider.challenges.definition(coordinate)!!).any { it.athlete == bram.ui.myKey() && it.medal == "bronze" } }
            bram.ui.setFeedView("circles")
        }

        runDesktopComposeUiTest(width = 412, height = 1800) {
            setContent { DaftApp(bram.app, initialTab = DaftTabs.FEED, preferNativeMap = false) }
            waitUntil("the challenge's tile", 10_000) { onAllNodesWithText("Dune sprint").fetchSemanticsNodes().isNotEmpty() }
            assertTouchTargets("challenge feed", 5)
            shot("challenge-feed")
            onAllNodesWithText("Dune sprint").onFirst().performClick()
            waitForIdle()
            shot("challenge-post")
        }
        runDesktopComposeUiTest(width = 412, height = 2600) {
            setContent { DaftApp(bram.app, initialTab = DaftTabs.YOU, preferNativeMap = false) }
            waitForIdle()
            onNodeWithText("Challenges & Trophy Case").performClick()
            waitUntil("the joined challenge", 10_000) { onAllNodesWithText("Dune sprint").fetchSemanticsNodes().isNotEmpty() }
            assertTouchTargets("challenges", 5)
            shot("challenges")
            onNodeWithText("Challenge Studio", substring = true).performClick()
            waitForIdle()
            assertTouchTargets("studio", 5)
            shot("studio")
        }
        runDesktopComposeUiTest(width = 412, height = 2600) {
            setContent { DaftApp(bram.app, initialTab = DaftTabs.FEED, preferNativeMap = false) }
            runBlocking { bram.ui.setFeedView("mine") }
            waitUntil("the ride", 10_000) { onAllNodesWithText("dunes").fetchSemanticsNodes().isNotEmpty() }
            onAllNodesWithText("dunes").onFirst().performClick()
            waitUntil("its medal", 20_000) { onAllNodesWithText("Dune sprint", substring = true).fetchSemanticsNodes().isNotEmpty() }
            shot("ride-medal")
        }
        // A link only shows the challenge, on its own page.
        runBlocking { anna.app.handleDeepLink(Challenges.inviteLink(bram.rider.challenges.definition(coordinate)!!.event)) }
        assertEquals("challenges", anna.app.openRequest.value)
    }
}
