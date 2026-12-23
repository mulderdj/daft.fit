package fit.daft.feature.settings

import fit.daft.protocol.Proof
import fit.daft.protocol.SharePrivacy
import fit.daft.protocol.ShareSettings
import fit.daft.sync.background.BgSettings
import fit.daft.sync.identity.VaultStatus
import fit.daft.sync.phonelink.SignRequest
import fit.daft.training.model.Bike
import fit.daft.training.model.Shoe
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

/** Rider views that live under You (not Settings) in the Capacitor app; their content comes from Settings state. */
enum class YouSettingsView { PROFILE, EQUIPMENT }

data class SignRequestItem(
    val request: SignRequest,
    val regradedProof: Proof? = null,
    val regradeError: String? = null,
    val claimMismatch: Boolean = false,
    val mismatchDetail: String? = null,
)

data class ConnectorUiStatus(
    val connected: Boolean = false,
    val stateLabel: String = "Disconnected",
    val athleteId: String = "",
    val lastSyncAt: Long? = null,
    val lastError: String? = null,
    val twoWayPlanSync: Boolean = true,
    /** A Sync now is running; the card shows "Syncing…" next to its buttons. */
    val syncing: Boolean = false,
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

data class PhonePairingInfo(
    val uri: String,
    val verificationCode: String,
    val hosts: List<String>,
    val port: Int,
    val accessLocalNetworkNotice: String = "On Android 17+, grant Local Network Access so desktop devices can reach this phone on LAN or Tailscale.",
)

data class PairedPhoneItem(
    val phoneId: String,
    val name: String,
    val lastSyncAt: Long? = null,
    val scopes: List<String> = listOf("read"),
)

data class BackupScheduleState(
    val enabled: Boolean = true,
    val intervalHours: Int = 24,
    val folderLabel: String? = null,
    val lastBackupAt: Long? = null,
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
)

/** One platform TTS voice the Voice Coach can use. */
data class CoachVoiceOption(val id: String, val name: String)

data class GearEditorState(
    val isOpen: Boolean = false,
    val isBike: Boolean = true,
    val editingId: String? = null,
    val name: String = "",
    val subtitle: String = "",
    val isDefault: Boolean = false,
    val serviceIntervalKm: String = "3000",
)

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
    val pairingInfo: PhonePairingInfo? = null,
    val pairedPhones: List<PairedPhoneItem> = emptyList(),
    val confirmForgetPhoneId: String? = null,
    val pendingSignRequests: List<SignRequestItem> = emptyList(),
    // Connectors & AI
    val garmin: ConnectorUiStatus = ConnectorUiStatus(),
    val intervals: ConnectorUiStatus = ConnectorUiStatus(),
    val aiAccessAvailable: Boolean = false,
    val aiGrants: List<AiAccessGrant> = emptyList(),
    val showCreateAiGrantDialog: Boolean = false,
    val oneTimeAiToken: String? = null,
    // Sharing, Relays & Background
    val relays: List<String> = emptyList(),
    val blossomServers: List<String> = emptyList(),
    val onlyMyHosts: Boolean = true,
    val peerRelaysEnabled: Boolean = true,
    val shareSettings: ShareSettings = SharePrivacy.defaultShareSettings(),
    val bgSettings: BgSettings = BgSettings(),
    val notificationsEnabled: Boolean = true,
    // Profile, Gear, Ride Behaviour, Language & Theme
    val profile: RiderProfileState = RiderProfileState(),
    val bikes: List<Bike> = emptyList(),
    val shoes: List<Shoe> = emptyList(),
    val gearEditor: GearEditorState = GearEditorState(),
    val rideBehaviour: RideBehaviourState = RideBehaviourState(),
    val locale: DaftLocale = DaftLocale.EN,
    val themeMode: DaftThemeMode = DaftThemeMode.DARK,
    val seedColorArgb: Long = 0xFF006874L,
    /** Map style, colours and provider keys (Settings > Appearance), as every map draws them. */
    val mapBasemap: fit.daft.ui.maps.MapBasemapSettings = fit.daft.ui.maps.MapBasemapSettings(),
)
