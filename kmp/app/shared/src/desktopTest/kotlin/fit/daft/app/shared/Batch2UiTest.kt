package fit.daft.app.shared

import androidx.compose.runtime.Composable
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.runDesktopComposeUiTest
import androidx.compose.ui.unit.Density
import fit.daft.feature.devices.DevicesScreen
import fit.daft.feature.devices.DevicesUiState
import fit.daft.feature.devices.SensorRoleUiState
import fit.daft.feature.settings.CoachVoiceOption
import fit.daft.feature.settings.SettingsContent
import fit.daft.feature.settings.SettingsController
import fit.daft.feature.settings.SettingsSection
import fit.daft.feature.social.PrivacyMatrixContent
import fit.daft.hardware.ble.ConnectionStatus
import fit.daft.hardware.ble.SensorRole
import fit.daft.protocol.PrivacyZone
import fit.daft.protocol.SharePrivacy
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
 * Batch 2 of the UI audit: the converted screens keep every touch target at 48dp with no overlaps
 * (phone portrait and landscape), Power Match has one switch that Settings links to, and the
 * new screens leave PNG captures in `build/ui-batch2/`.
 */
@OptIn(ExperimentalTestApi::class)
class Batch2UiTest {
    private lateinit var dir: File
    private lateinit var container: AppContainer
    private val out = File(System.getProperty("user.dir"), "build/ui-batch2").apply { mkdirs() }
    /**
     * Phone portrait and landscape, each also at a 4000px-tall viewport of the same width so that
     * every row of a scrolling screen is on screen (and measured) at once.
     */
    private val phones = listOf(
        Triple(390, 844, DaftWindowSizeClass.COMPACT),
        Triple(844, 390, DaftWindowSizeClass.MEDIUM),
        Triple(390, 4000, DaftWindowSizeClass.COMPACT),
        Triple(844, 4000, DaftWindowSizeClass.MEDIUM),
    )
    private val voices = listOf(CoachVoiceOption("en-gb-1", "Daniel (en-GB)"), CoachVoiceOption("nl-1", "Xander (nl-NL)"))
    private val rider get() = container.rider.value!!

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("daft-batch2-").toFile()
        container = AppContainer(TestPlatformServices(dir))
        runBlocking { container.boot() }
    }

    @After
    fun tearDown() {
        container.close()
        dir.deleteRecursively()
    }

    private fun devicesSample() = DevicesUiState(
        roles = SensorRole.entries.associateWith { role ->
            when (role) {
                SensorRole.CONTROLLABLE -> SensorRoleUiState(
                    role = role, status = ConnectionStatus.CONNECTED, deviceId = "trn-1", deviceName = "Kickr Core",
                    savedDeviceId = "trn-1", savedDeviceName = "Kickr Core", batteryPercent = 85, liveValueText = "218 W", supportsSpinDown = true,
                )
                SensorRole.POWER_METER -> SensorRoleUiState(role = role, savedDeviceId = "pm-1", savedDeviceName = "Assioma Duo")
                SensorRole.HEART_RATE_MONITOR -> SensorRoleUiState(
                    role = role, status = ConnectionStatus.CONNECTED, deviceId = "hrm-1", deviceName = "Polar H10", liveValueText = "151 bpm",
                )
                else -> SensorRoleUiState(role = role)
            }
        },
        powerMatchEnabled = true,
        powerMatchEligible = true,
        powerMatchStatusText = "Matching ERG to Assioma Duo",
    )

    private fun privacySample() = SharePrivacy.defaultShareSettings().copy(
        defaultAudience = "circle",
        zones = listOf(PrivacyZone(48.8566, 2.3522, 500.0)),
    )

    @Test
    fun settingsSectionsKeep48dpTargetsWithoutOverlap() {
        for ((w, h, cls) in phones) {
            for (section in listOf<SettingsSection?>(null) + SettingsSection.entries) {
                val base = rider.settings.state.value
                val st = if (section == null) base.copy(compactSectionOpen = false) else base.copy(activeSection = section, compactSectionOpen = true)
                runDesktopComposeUiTest(width = w, height = h) {
                    setContent { DaftTheme { SettingsContent(state = st, windowSizeClass = cls, coachVoices = voices) } }
                    // Storage's list comes from the app shell and About is text only: just Back here.
                    val min = if (section == SettingsSection.STORAGE || section == SettingsSection.ABOUT) 1 else 2
                    assertTouchTargets("Settings ${section ?: "list"} ${w}x$h", minTargets = min)
                }
            }
        }
    }

    @Test
    fun privacyEditorKeeps48dpTargetsWithoutOverlap() {
        for ((w, h, cls) in phones) {
            for (column in listOf("circle", "public")) {
                runDesktopComposeUiTest(width = w, height = h) {
                    setContent { DaftTheme { PrivacyMatrixContent(settings = privacySample(), column = column, windowSizeClass = cls, onBack = {}) } }
                    assertTouchTargets("Privacy $column ${w}x$h", minTargets = 8)
                }
            }
        }
    }

    @Test
    fun devicesRoleCardsKeep48dpTargetsWithoutOverlap() {
        for ((w, h, _) in phones) {
            runDesktopComposeUiTest(width = w, height = h) {
                setContent { DaftTheme { DevicesScreen(state = devicesSample(), onIntent = {}) } }
                assertTouchTargets("Devices ${w}x$h", minTargets = 5)
            }
        }
    }

    @Test
    fun youAndSettingsPagesKeep48dpTargetsWithoutOverlap() {
        for ((w, h, cls) in phones) {
            for (tab in listOf(DaftTabs.YOU, DaftTabs.SETTINGS)) {
                runDesktopComposeUiTest(width = w, height = h) {
                    setContent { DaftApp(container = container, initialTab = tab, forcedSizeClass = cls, preferNativeMap = false) }
                    assertTouchTargets("You/$tab ${w}x$h", minTargets = 5)
                }
            }
        }
    }

    @Test
    fun powerMatchHasOneSwitchInDevicesThatSettingsLinksTo() = runDesktopComposeUiTest(width = 1280, height = 800) {
        val before = rider.devices.state.value.powerMatchEnabled
        setContent { DaftApp(container = container, initialTab = DaftTabs.SETTINGS, forcedSizeClass = DaftWindowSizeClass.EXPANDED, preferNativeMap = false) }
        waitForIdle()
        onNodeWithText("Ride behaviour").performClick()
        waitForIdle()
        val powerMatchSwitch = hasText("Power Match") and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch)
        assertEquals(0, onAllNodes(powerMatchSwitch).fetchSemanticsNodes().size, "Settings must not have its own Power Match switch")
        onNodeWithText("Open Devices").performScrollTo().performClick()
        waitForIdle()
        assertEquals(1, onAllNodes(powerMatchSwitch).fetchSemanticsNodes().size, "Devices has exactly one Power Match switch")
        onNode(powerMatchSwitch).performScrollTo().performClick()
        waitForIdle()
        val after = rider.devices.state.value.powerMatchEnabled
        assertEquals(!before, after)
        assertEquals(after.toString(), runBlocking { rider.store.kvGet(SettingsController.POWER_MATCH_KV_KEY) })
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

    @Test
    fun savesYouPrivacyAndDevicesCaptures() {
        val sizes = listOf(Triple("phone", 390 to 844, DaftWindowSizeClass.COMPACT), Triple("desktop", 1280 to 800, DaftWindowSizeClass.EXPANDED))
        for ((name, wh, cls) in sizes) {
            val (w, h) = wh
            capture("you-$name", w, h) { DaftApp(container = container, initialTab = DaftTabs.YOU, forcedSizeClass = cls, preferNativeMap = false) }
            capture("you-settings-$name", w, h) { DaftApp(container = container, initialTab = DaftTabs.SETTINGS, forcedSizeClass = cls, preferNativeMap = false) }
            for (column in listOf("circle", "public")) {
                capture("privacy-$column-$name", w, h) {
                    DaftTheme { PrivacyMatrixContent(settings = privacySample(), column = column, windowSizeClass = cls, onBack = {}) }
                }
            }
            capture("devices-$name", w, h) { DaftTheme { DevicesScreen(state = devicesSample(), onIntent = {}) } }
            capture("devices-light-$name", w, h) { DaftTheme(mode = DaftThemeMode.LIGHT) { DevicesScreen(state = devicesSample(), onIntent = {}) } }
        }
        assertTrue(File(out, "privacy-public-phone.png").length() > 0)
    }
}
