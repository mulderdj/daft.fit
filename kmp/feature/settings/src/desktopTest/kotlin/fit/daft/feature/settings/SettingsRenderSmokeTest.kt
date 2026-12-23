package fit.daft.feature.settings

import fit.daft.training.history.Gear
import androidx.compose.runtime.Composable
import androidx.compose.ui.ImageComposeScene
import fit.daft.protocol.PrivacyZone
import fit.daft.protocol.Proof
import fit.daft.protocol.SharePrivacy
import fit.daft.sync.identity.VaultStatus
import fit.daft.sync.phonelink.SignRequest
import fit.daft.training.model.Bike
import fit.daft.training.model.Shoe
import fit.daft.ui.designsystem.DaftTheme
import fit.daft.ui.designsystem.DaftThemeMode
import fit.daft.ui.designsystem.DaftWindowSizeClass
import org.junit.Assert.assertEquals
import org.junit.Test

class SettingsRenderSmokeTest {
    private fun render(width: Int, height: Int, mode: DaftThemeMode, content: @Composable () -> Unit) {
        val scene = ImageComposeScene(width = width, height = height) {
            DaftTheme(mode = mode) { content() }
        }
        try {
            val img = scene.render(nanoTime = 1_000_000L)
            assertEquals(width, img.width)
            assertEquals(height, img.height)
        } finally {
            scene.close()
        }
    }

    /** Batch 2 captures: build/ui-batch2/<name>.png (real 1x pixels, so the 390 and 1280 layouts read as on a device). */
    private fun capture(name: String, width: Int, height: Int, content: @Composable () -> Unit) {
        val out = java.io.File(System.getProperty("user.dir"), "build/ui-batch2").apply { mkdirs() }
        val scene = ImageComposeScene(width = width, height = height, density = androidx.compose.ui.unit.Density(1f)) {
            DaftTheme(mode = DaftThemeMode.DARK) { content() }
        }
        try {
            scene.render(nanoTime = 0L)
            val img = scene.render(nanoTime = 16_000_000L)
            java.io.File(out, "$name.png").writeBytes(img.encodeToData(org.jetbrains.skia.EncodedImageFormat.PNG)!!.bytes)
        } finally {
            scene.close()
        }
    }

    private val sizes = listOf(
        Triple(390, 844, DaftWindowSizeClass.COMPACT),
        Triple(844, 390, DaftWindowSizeClass.MEDIUM),
        Triple(1280, 800, DaftWindowSizeClass.EXPANDED),
    )
    private val themes = listOf(DaftThemeMode.DARK, DaftThemeMode.LIGHT)

    private fun baseState(): SettingsUiState = SettingsUiState(
        isLoading = false,
        pubkey = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef",
        npub = "npub1example00000000000000000000000000000000000000000000000",
        vaultStatus = VaultStatus.READY,
        quarantinedKeys = listOf("daftfit:nostr:identity.v1.unopened.1000"),
        replacedArchiveCount = 1,
        backup = BackupScheduleState(enabled = true, intervalHours = 24, folderLabel = "Backups", lastBackupAt = 1000L),
        pairingInfo = PhonePairingInfo(
            uri = "daftfit://pair?v=2&h=192.168.1.42&p=8443",
            verificationCode = "4829 1034",
            hosts = listOf("192.168.1.42"),
            port = 8443,
        ),
        pairedPhones = listOf(PairedPhoneItem("ph1", "Pixel 9", 1000L, listOf("read", "write"))),
        pendingSignRequests = listOf(
            SignRequestItem(
                request = SignRequest("sr1", "claim", "ride_1", "30078:abc:climb"),
                regradedProof = Proof(medal = "silver", fitSha256Prefix = "0123456789abcdef", completedAt = "2026-12-20", durationS = 600, compliancePct = 92, cardiacDriftPct = 3.0, minWbalPct = 60),
                claimMismatch = true,
                mismatchDetail = "Claimed medal \"gold\" differs from locally verified \"silver\"",
            ),
        ),
        garmin = ConnectorUiStatus(connected = true, stateLabel = "Connected"),
        intervals = ConnectorUiStatus(connected = true, stateLabel = "Connected", athleteId = "i12345", twoWayPlanSync = true),
        aiAccessAvailable = true,
        aiGrants = listOf(AiAccessGrant("g1", "Coach MCP", listOf("read", "notes"), 1000L)),
        relays = listOf("wss://relay.example"),
        blossomServers = listOf("https://blossom.example"),
        shareSettings = SharePrivacy.defaultShareSettings().copy(zones = listOf(PrivacyZone(45.0, 6.0, 500.0))),
    )

    private val gear = GearUiState(
        today = "2026-12-23",
        bikes = Gear.bikeTotals(
            listOf(
                Bike("b1", "Aero Road", "road", isDefault = true, startDate = "2026-01-02", initialKm = 3700.0, serviceKm = 4000.0),
                Bike("b2", "Smart trainer", "indoor", isDefault = true, initialKm = 5200.0, serviceKm = 5000.0),
                Bike("b3", "Old commuter", "gravel", retiredAt = "2025-02-01"),
            ),
            emptyList(),
        ),
        shoes = Gear.shoeTotals(listOf(Shoe("s1", "Tempo Racer", "BrandX", isDefault = true, startMeters = 500_000.0, retireMeters = 600_000.0)), emptyList()),
        serviceLogged = ServiceLogged("b2", null),
    )

    @Test
    fun renderAllSettingsSectionsAcrossSizesAndThemes() {
        val base = baseState()
        for (section in SettingsSection.entries) {
            val st = base.copy(activeSection = section, compactSectionOpen = true)
            for ((w, h, cls) in sizes) {
                for (mode in themes) {
                    render(w, h, mode) {
                        SettingsContent(state = st, windowSizeClass = cls)
                    }
                }
            }
        }
    }

    @Test
    fun renderSettingsDialogsAcrossSizesAndThemes() {
        val dialogs: List<@Composable () -> Unit> = listOf(
            { RecoverAccountDialogContent(onDismiss = {}, onConfirm = { _, _ -> }) },
            { AiGrantRevealDialogContent(oneTimeToken = null, onCreate = { _, _ -> }, onDismiss = {}) },
            { AiGrantRevealDialogContent(oneTimeToken = "dft_preview_one_time_token_1234567890", onCreate = { _, _ -> }, onDismiss = {}) },
            { EquipmentContent(gear, {}) },
            { EquipmentContent(gear, {}, editing = "bike") },
            { EquipmentContent(gear, {}, editing = "s1") },
            { RideBikeContent(gear, indoor = false, onPick = {}, onOpenEquipment = {}) },
            { ForgetPhoneConfirmDialogContent("ph1", {}, {}) },
        )
        for (dlg in dialogs) {
            for ((w, h, _) in sizes) {
                for (mode in themes) {
                    render(w, h, mode, dlg)
                }
            }
        }
    }

    @Test
    fun savesEverySettingsSectionAtPhoneAndDesktop() {
        val base = baseState()
        val voices = listOf(CoachVoiceOption("en-gb-1", "Daniel (en-GB)"), CoachVoiceOption("nl-1", "Xander (nl-NL)"))
        // Drop captures left by an earlier section list so the count below only sees this run.
        java.io.File(System.getProperty("user.dir"), "build/ui-batch2").listFiles { f -> f.name.startsWith("settings-") }?.forEach { it.delete() }
        capture("settings-list-phone", 390, 844) { SettingsContent(state = base, windowSizeClass = DaftWindowSizeClass.COMPACT) }
        for (section in SettingsSection.entries) {
            val st = base.copy(activeSection = section, compactSectionOpen = true)
            val key = section.name.lowercase()
            capture("settings-$key-phone", 390, 844) {
                SettingsContent(state = st, windowSizeClass = DaftWindowSizeClass.COMPACT, coachVoices = voices)
            }
            capture("settings-$key-desktop", 1280, 800) {
                SettingsContent(state = st, windowSizeClass = DaftWindowSizeClass.EXPANDED, coachVoices = voices)
            }
        }
        val dir = java.io.File(System.getProperty("user.dir"), "build/ui-batch2")
        assertEquals(1 + 2 * SettingsSection.entries.size, dir.listFiles { f -> f.name.startsWith("settings-") }!!.size)
    }
}
