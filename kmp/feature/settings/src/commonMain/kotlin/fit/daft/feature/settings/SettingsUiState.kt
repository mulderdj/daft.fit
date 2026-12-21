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

enum class SettingsSection(val label: String, val labelKey: String, val hintKey: String) {
    ACCOUNT("Account & Backups", "kmp.settings.section.account", "kmp.settings.hint.account"),
    SYNC("PhoneLink & Sign Requests", "kmp.settings.section.sync", "kmp.settings.hint.sync"),
    CONNECTORS("Connectors & AI", "kmp.settings.section.connectors", "kmp.settings.hint.connectors"),
    SHARING("Sharing & Relays", "kmp.settings.section.sharing", "kmp.settings.hint.sharing"),
    RIDE("Ride & Voice Coach", "kmp.settings.section.ride", "kmp.settings.hint.ride"),
    PROFILE("Profile, Gear & Theme", "kmp.settings.section.profile", "kmp.settings.hint.profile"),
}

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
    val lthr: Int = 165,
    val maxHr: Int = 185,
    val runningThresholdPaceSec: Int = 270,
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
    val activeSection: SettingsSection = SettingsSection.ACCOUNT,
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
)
