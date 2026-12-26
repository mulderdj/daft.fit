package fit.daft.app.shared

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.runDesktopComposeUiTest
import androidx.compose.ui.graphics.asSkiaBitmap
import fit.daft.domain.model.ActivityKind
import fit.daft.domain.model.SportsChoice
import fit.daft.feature.settings.SettingsController
import fit.daft.storage.vault.InMemoryVaultKeyValue
import fit.daft.ui.designsystem.DaftWindowSizeClass
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import org.jetbrains.skia.Surface
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Athletes on this device, the welcome screen and the setup, as in the Capacitor app. */
@OptIn(ExperimentalTestApi::class)
class AthletesAndSetupTest {
    private lateinit var dir: File
    private val open = ArrayList<AppContainer>()

    @BeforeTest
    fun setUp() { dir = Files.createTempDirectory("daft-athletes-").toFile() }

    @AfterTest
    fun tearDown() {
        open.forEach { it.close() }
        dir.deleteRecursively()
    }

    private fun services(name: String = "a", newDevice: Boolean = false) = TestPlatformServices(File(dir, name), newDevice = newDevice)
    private fun container(s: TestPlatformServices) = AppContainer(s).also { open += it; runBlocking { it.boot() } }

    private fun photo(): String {
        val square = Surface.makeRasterN32Premul(128, 128).apply { canvas.clear(0xFF2266AA.toInt()) }.makeImageSnapshot()
        return assertNotNull(RiderPhoto.toDataUrl { q -> square.encodeToData(EncodedImageFormat.JPEG, q)?.bytes })
    }

    private fun ComposeUiTest.show(c: AppContainer) {
        setContent { DaftApp(container = c, forcedSizeClass = DaftWindowSizeClass.COMPACT, preferNativeMap = false) }
        waitForIdle()
    }

    private fun ComposeUiTest.has(text: String) = onAllNodes(hasText(text, substring = true, ignoreCase = true), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun ComposeUiTest.awaitText(text: String) = waitUntil("shows \"$text\"", 10_000) { has(text) }

    private fun ComposeUiTest.shot(name: String) {
        val out = File(System.getProperty("user.dir"), "build/daft-render").apply { mkdirs() }
        val image = Image.makeFromBitmap(onRoot().captureToImage().asSkiaBitmap())
        File(out, "$name.png").writeBytes(image.encodeToData(EncodedImageFormat.PNG)!!.bytes)
    }

    @Test
    fun newDeviceWelcomesThenSetsUpTheAthlete() = runDesktopComposeUiTest(width = 390, height = 844) {
        val s = services(newDevice = true)
        s.photo = Result.success(photo())
        val c = container(s)
        show(c)
        assertTrue(has("Recover Account"))
        shot("setup-0-welcome")
        onNodeWithText("Start").performClick()
        awaitText("About you")
        onNode(hasSetTextAction() and hasText("Your name")).performTextReplacement("DJ")
        onNodeWithText("Your photo (optional)").performClick()
        awaitText("Photo set.")
        assertTouchTargets("setup you", 6)
        shot("setup-1-you")
        onNodeWithText("Next").performClick()
        awaitText("I train for")
        shot("setup-2-sport")
        onNodeWithText("Next").performClick()
        awaitText("Threshold pace")
        assertFalse(has("250"), "a default FTP is not shown as the athlete's own")
        onNode(hasSetTextAction() and hasText("Weight")).performTextReplacement("72")
        onNode(hasSetTextAction() and hasText("FTP (functional", substring = true)).performTextReplacement("281")
        onNode(hasSetTextAction() and hasText("Threshold pace")).performScrollTo().performTextReplacement("4:75")
        onNodeWithText("Next").performClick()
        waitForIdle()
        assertTrue(has("Your numbers"), "a pace that is no time keeps the step open")
        onNode(hasSetTextAction() and hasText("Threshold pace")).performTextReplacement("4:20")
        onNode(hasSetTextAction() and hasText("Threshold heart rate, running")).performScrollTo().performTextReplacement("171")
        shot("setup-3-numbers")
        onNodeWithText("Next").performClick()
        awaitText("When you share a ride")
        shot("setup-4-privacy")
        onNodeWithText("Next").performClick()
        awaitText("How it looks")
        shot("setup-5-look")
        onNodeWithText("Done").performClick()
        waitUntil("the app shows", 10_000) { c.firstStart.value == FirstStart.NONE && has("Progress") }

        val rider = assertNotNull(c.rider.value)
        val kv = runBlocking { listOf(SettingsController.FTP_KV_KEY, SettingsController.WEIGHT_KV_KEY, SettingsController.RUN_PACE_KV_KEY, SettingsController.LTHR_RUNNING_KV_KEY, SettingsController.LTHR_KV_KEY).map { rider.store.kvGet(it) } }
        assertEquals(listOf("281.0", "72.0", "260", "171", null), kv)
        assertEquals(281.0, rider.ride.state.value.ftp, "Ride uses the new FTP without a restart")
        assertEquals("DJ", c.riders.currentEntry().name)
        assertTrue(RiderPhoto.isValid(c.riders.currentEntry().avatar))
        // The next start goes straight to the app.
        c.close(); open.remove(c)
        assertEquals(FirstStart.NONE, container(s).firstStart.value)
    }

    @Test
    fun oneSportHidesTheOthersCardsAndSettings() = runDesktopComposeUiTest(width = 390, height = 2400) {
        val s = services()
        val c = container(s)
        val rider = assertNotNull(c.rider.value)
        show(c)
        onNodeWithText("Progress").performClick()
        awaitText("CP and W′")
        fun topic(name: String) = hasText(name) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
        onNode(topic("Cycling")).assertExists()
        onNode(topic("Running")).performClick()
        waitForIdle()

        // Settings > Appearance > Sports
        onNode(hasContentDescription("profile, equipment and athletes", substring = true)).performClick()
        waitForIdle()
        onNodeWithContentDescription("Settings").performClick()
        waitForIdle()
        onNodeWithText("Appearance").performClick()
        waitForIdle()
        onNodeWithText("Cycling and running").performScrollTo().performClick()
        waitForIdle()
        onNodeWithText("Cycling only").performClick()
        waitForIdle()
        assertEquals(SportsChoice.CYCLING, rider.sports.value)
        shot("sports-setting")

        onNodeWithText("Progress").performClick()
        awaitText("CP and W′")
        onNode(topic("Running")).assertDoesNotExist()
        // Personal bests are for both sports.
        assertFalse(has("Running fitness") || has("Pace curve") || has("Running form"))
        shot("sports-cycling-progress")
        rider.saveSports(SportsChoice.RUNNING)
        waitUntil("the running cards replace the cycling ones", 10_000) { !has("CP and W′") && has("Running fitness") }
        onNode(topic("Cycling")).assertDoesNotExist()
        assertEquals("run-outdoor", rider.kvStore.getString(RiderScope.ACTIVITY_KIND_KV_KEY))
        waitUntil("the Ride tab follows without a restart", 5_000) { rider.ride.state.value.activityKind == ActivityKind.RUN_OUTDOOR }
        shot("sports-running-progress")

        onNode(hasContentDescription("profile, equipment and athletes", substring = true)).performClick()
        waitForIdle()
        onNodeWithText("Profile & thresholds", ignoreCase = true).performClick()
        awaitText("Save thresholds")
        assertTrue(has("Threshold pace"))
        assertTrue(has("Threshold HR, running"))
        assertFalse(has("Threshold HR, cycling"))
        shot("sports-running-profile")

        // The choice belongs to the athlete and outlives a restart.
        c.close(); open.remove(c)
        assertEquals(SportsChoice.RUNNING, container(s).rider.value?.sports?.value)
    }

    @Test
    fun athletesPageAddsSwitchesAndRemoves() = runDesktopComposeUiTest(width = 390, height = 844) {
        val c = container(services())
        c.riders.rename("default", "DJ")
        val firstKey = c.rider.value!!.identity.publicKey()
        show(c)
        fun openAthletes() {
            onNode(hasContentDescription("profile, equipment and athletes", substring = true)).performClick()
            waitForIdle()
            onNodeWithText("Athletes on this device").performScrollTo().performClick()
            waitForIdle()
        }
        openAthletes()
        assertFalse(has("store.db"))
        onNode(hasSetTextAction() and hasText("Name")).performTextReplacement("Sam")
        onNodeWithText("Add athlete").performClick()
        awaitText("Sam is added")
        assertTouchTargets("athletes", 6)
        shot("athletes")
        val sam = c.riders.read().riders.last().id

        // The screen that asks for the switch goes away with the old rider; the new one must still open.
        onNodeWithText("Switch").performClick()
        awaitText("About you")
        assertEquals(sam, c.rider.value?.riderId)
        assertNotEquals(firstKey, c.rider.value!!.identity.publicKey())
        onNodeWithText("Later").performClick()
        waitUntil("the app shows", 10_000) { c.firstStart.value == FirstStart.NONE && has("Progress") }

        openAthletes()
        onNodeWithText("Switch").performClick()
        waitUntil("DJ is back", 10_000) { c.rider.value?.riderId == "default" }
        assertEquals(firstKey, c.rider.value!!.identity.publicKey())
        waitForIdle()
        openAthletes()
        onNode(hasContentDescription(": Sam", substring = true)).performClick()
        onNodeWithText("Remove").performClick()
        awaitText("Remove Sam?")
        onNodeWithText("Remove").performClick()
        awaitText("removed from this device")
        assertEquals(listOf("default"), c.riders.ids())
        assertTrue(c.services.vaultStorage.keys().none { it.startsWith("rider:$sam:") }, "their key and settings are gone")
        assertTrue(File(dir, "a").walk().none { sam in it.name }, "their database is gone")
    }

    @Test
    fun profileShowsNameAndThresholds() = runDesktopComposeUiTest(width = 390, height = 1500) {
        val c = container(services())
        c.riders.rename("default", "DJ")
        show(c)
        onNode(hasContentDescription("profile, equipment and athletes", substring = true)).performClick()
        waitForIdle()
        onNodeWithText("Profile & Thresholds").performClick()
        waitForIdle()
        onNode(hasSetTextAction() and hasText("Threshold HR, cycling")).performTextReplacement("168")
        shot("profile")
        onNodeWithText("Save thresholds").performClick()
        waitForIdle()
        val store = c.rider.value!!.store
        waitUntil("saved", 5_000) { runBlocking { store.kvGet(SettingsController.LTHR_KV_KEY) } == "168" }
        assertNull(runBlocking { store.kvGet(SettingsController.RUN_PACE_KV_KEY) }, "an empty pace is not stored as a default")
    }

    @Test
    fun registryKeepsTheWebShapeAndGuardsTheActiveAthlete() {
        val kv = InMemoryVaultKeyValue()
        val avatar = photo()
        kv.setItem(RiderRegistry.REGISTRY_KEY, """{"current":"x1","riders":[{"id":"default","name":"DJ","avatar":"$avatar"},{"id":"x1","name":"Sam"}]}""")
        val reg = RiderRegistry(kv)
        reg.setCurrent("default")
        assertEquals(avatar, RiderRegistry(kv).currentEntry().avatar, "switching keeps photos")
        reg.rename("x1", "   ")
        assertEquals("Sam", reg.read().find("x1")?.name)
        assertFailsWith<IllegalArgumentException> { reg.remove("default") }
        assertFailsWith<IllegalArgumentException> { reg.setAvatar("x1", "data:text/html;base64,AAAA") }
        assertFalse("\"avatar\":null" in kv.getItem(RiderRegistry.REGISTRY_KEY)!!)
    }

    @Test
    fun aBackupBringsNameKeyAndPhotoToANewDevice() = runBlocking {
        val from = services("a")
        val c1 = container(from)
        c1.riders.rename("default", "DJ")
        c1.riders.setAvatar("default", photo())
        val key = c1.rider.value!!.identity.publicKey()
        c1.setBackupPassphrase("correct horse")
        assertNotNull(c1.backupNow())

        val c2 = container(services("b", newDevice = true))
        assertEquals(FirstStart.WELCOME, c2.firstStart.value)
        assertFalse(c2.riderHasRecords())
        val before = c2.rider.value!!.identity.publicKey()
        assertTrue(c2.importBackup(from.exportedBackup!!, "wrong").isFailure)
        assertEquals(before, c2.rider.value!!.identity.publicKey())
        c2.importBackup(from.exportedBackup!!, "correct horse").getOrThrow()
        assertEquals(key, c2.rider.value!!.identity.publicKey())
        assertEquals(c1.riders.currentEntry(), c2.riders.currentEntry())
        // FTP and weight are not in the file, so the setup asks for them.
        assertEquals(FirstStart.SETUP, c2.firstStart.value)
    }
}
