package fit.daft.feature.settings

import fit.daft.training.history.RunPower
import fit.daft.ui.designsystem.DaftPalette
import fit.daft.sync.background.BgRunResult
import fit.daft.sync.background.NotifyPermission
import fit.daft.sync.background.NotifySettings
import fit.daft.sync.background.BgSettings
import fit.daft.sync.identity.VaultStatus
import fit.daft.ui.designsystem.DaftThemeMode
import fit.daft.ui.designsystem.i18n.DaftLocale

/** The nine Settings sections, in the Capacitor app's order (Settings > section). */
enum class SettingsSection(val label: String, val labelKey: String, val hintKey: String) {
    CONNECTORS("Connectors", "connectors.title", "settings.hint.connectors"),
    DEVICES("Devices & sync", "settings.devicesSync", "settings.hint.devices"),
    RIDE("Ride behaviour", "settings.rideBehaviour", "settings.hint.ride"),
    NOTIFICATIONS("Notifications", "notify.title", "notify.hint"),
    SHARING("Sharing & privacy", "settings.sharingPrivacy", "settings.hint.sharing"),
    ACCOUNT("Account & backup", "settings.accountBackup", "settings.hint.account"),
    APPEARANCE("Appearance", "settings.appearance", "settings.hint.appearance"),
    STORAGE("Storage", "settings.storage", "settings.hint.storage"),
    ABOUT("About", "settings.about", "settings.hint.about"),
}

data class ConnectorUiStatus(
    val connected: Boolean = false,
    /** `disconnected`, `active`, `expiring-soon`, `revoked` or `rate-limited`. */
    val state: String = "disconnected",
    /** Garmin only: the day the key ends (`YYYY-MM-DD`), as the rider wrote it down. */
    val expiresOn: String? = null,
    val daysRemaining: Int? = null,
    val retryAt: Long? = null,
    val athleteId: String = "",
    val lastSyncAt: Long? = null,
    val lastError: String? = null,
    val twoWayPlanSync: Boolean = true,
    /** A Sync now is running; the card shows "Syncing…" next to its buttons. */
    val syncing: Boolean = false,
    /** The browser is open for the sign-in. */
    val connecting: Boolean = false,
    /** What the last Sync now brought in (e.g. "Garmin: 3 imported, 14 wellness days"). */
    val lastResult: String? = null,
    /** Garmin only: older history the rider asked for (range `3m`/`6m`/`1y`/`2y`/`all`) and how far it got. */
    val history: ConnectorHistoryUi = ConnectorHistoryUi(),
)

data class ConnectorHistoryUi(
    val range: String = "1y",
    val from: String? = null,
    val done: Boolean = false,
    val activitiesOldest: String? = null,
    val healthOldest: String? = null,
)

data class BackupScheduleState(
    /** `off`, `daily` or `weekly`. */
    val every: String = "weekly",
    val lastBackupAt: Long? = null,
    val lastSize: Long? = null,
    val lastError: String? = null,
)

data class RiderProfileState(
    val riderId: String = "default",
    val availableRiders: List<String> = listOf("default"),
    val ftp: Double = 250.0,
    val wprime: Double = 20_000.0,
    val weightKg: Double = 75.0,
    /** Own threshold heart rates (cycling, running) and running threshold pace (s/km); null = not set. */
    val lthr: Int? = null,
    val lthrRunning: Int? = null,
    val maxHr: Int = 185,
    val runningThresholdPaceSec: Int? = null,
    /** Own running threshold power (W); null = the estimate is used. */
    val runningPower: Int? = null,
    val runningPowerEstimate: RunPower.Threshold? = null,
)

data class RideBehaviourState(
    val powerMatchEnabled: Boolean = true,
    val autoPauseMode: String = "auto",
    val voiceCoachTone: Int = 2,
    val voiceCoachChattiness: Int = 2,
    val units: String = "metric",
    /** `device` (platform TTS) or `gemini` (own-key cloud voices; not built into the KMP app yet). */
    val voiceEngine: String = "device",
    /** Platform voice id; blank = the device voice for the rider's language. */
    val voiceId: String = "",
    /** On a route: `best` (the rider's best ride of it), `steady` ([partnerSpeedKmh]) or `off`. */
    val partnerMode: String = "best",
    val partnerSpeedKmh: Double = 25.0,
    /** Minutes between two fuelling reminders; 0 is off. */
    val fuelReminderMin: Int = 0,
    /** Loudness of the beeps, 0 (off) to 100. */
    val soundVolume: Int = 0,
    val autoStart: Boolean = true,
    /** Below this speed the ride pauses by itself (auto-pause on speed). */
    val autoPauseKmh: Double = 3.0,
    /** On the trainer, speed and distance from `power` (worked out) or `speed` (the trainer's or a sensor's own). */
    val speedFrom: String = "power",
)

/** One platform TTS voice the Voice Coach can use. */
data class CoachVoiceOption(val id: String, val name: String)

data class SettingsUiState(
    val isLoading: Boolean = true,
    val activeSection: SettingsSection = SettingsSection.CONNECTORS,
    /** Phone only: false shows the section list, true shows [activeSection] (drill-in). */
    val compactSectionOpen: Boolean = false,
    val errorMessage: String? = null,
    val statusMessage: String? = null,
    // Account, Identity & Backup
    val pubkey: String = "",
    val npub: String = "",
    val vaultStatus: VaultStatus = VaultStatus.UNLOCKING,
    val quarantinedKeys: List<String> = emptyList(),
    val replacedArchiveCount: Int = 0,
    val exportedNcryptsec: String? = null,
    val showRecoverDialog: Boolean = false,
    val backup: BackupScheduleState = BackupScheduleState(),
    // Sync, PhoneLink & Sign Requests
    // Connectors & AI
    val garmin: ConnectorUiStatus = ConnectorUiStatus(),
    val intervals: ConnectorUiStatus = ConnectorUiStatus(),
    /** The brands and Health Connect, by service; only what this device can connect to. */
    val brands: Map<String, ConnectorUiStatus> = emptyMap(),
    val aiAccessAvailable: Boolean = false,
    val aiGrants: List<AiAccessGrant> = emptyList(),
    val showCreateAiGrantDialog: Boolean = false,
    val oneTimeAiToken: String? = null,
    /** Gives Claude Code the access of [oneTimeAiToken]. */
    val aiConnectCommand: String? = null,
    // Background
    val bgSettings: BgSettings = BgSettings(),
    val notify: NotifySettings = NotifySettings(),
    val notifyPermission: NotifyPermission = NotifyPermission.UNSUPPORTED,
    val lastBackgroundRun: BgRunResult? = null,
    /** Background work also runs with the app closed (Android), not only while it is open. */
    val runsWhenClosed: Boolean = false,
    // Profile, Ride Behaviour, Language & Theme
    val profile: RiderProfileState = RiderProfileState(),
    val rideBehaviour: RideBehaviourState = RideBehaviourState(),
    val locale: DaftLocale = DaftLocale.EN,
    val themeMode: DaftThemeMode = DaftThemeMode.DARK,
    val palette: DaftPalette = DaftPalette.DEFAULT,
    val seedColorArgb: Long = 0xFF006874L,
    /** Map style, colours and provider keys (Settings > Appearance), as every map draws them. */
    val mapBasemap: fit.daft.ui.maps.MapBasemapSettings = fit.daft.ui.maps.MapBasemapSettings(),
)
