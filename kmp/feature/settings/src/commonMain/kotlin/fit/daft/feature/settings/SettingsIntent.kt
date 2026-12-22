package fit.daft.feature.settings

import fit.daft.protocol.PrivacyZone
import fit.daft.protocol.ShareSettings
import fit.daft.sync.background.BgSettings
import fit.daft.sync.phonelink.SignRequest
import fit.daft.ui.designsystem.DaftThemeMode
import fit.daft.ui.designsystem.i18n.DaftLocale

sealed interface SettingsIntent {
    data object Load : SettingsIntent
    data class SelectSection(val section: SettingsSection) : SettingsIntent
    /** Phone: back from a section to the section list. */
    data object CloseSection : SettingsIntent
    data object DismissStatus : SettingsIntent

    // Account & Backup
    data class ExportNcryptsec(val passphrase: String) : SettingsIntent
    data object DismissExportedKey : SettingsIntent
    data object OpenRecoverDialog : SettingsIntent
    data object DismissRecoverDialog : SettingsIntent
    data class ConfirmRecoverAccount(val ncryptsec: String, val passphrase: String) : SettingsIntent
    data class UpdateBackupSchedule(val enabled: Boolean, val intervalHours: Int) : SettingsIntent

    // PhoneLink & Sign Requests
    data class RequestForgetPhone(val phoneId: String) : SettingsIntent
    data object CancelForgetPhone : SettingsIntent
    data class ConfirmForgetPhone(val phoneId: String) : SettingsIntent
    data class EnqueueSignRequest(val request: SignRequest) : SettingsIntent
    data class ApproveSignRequest(val requestId: String) : SettingsIntent
    data class RejectSignRequest(val requestId: String) : SettingsIntent

    // Connectors & AI
    /** [thenSync]: Sync now was pressed with a key still typed in, so seal it first, then sync. */
    data class SaveGarminCredentials(val apiKey: String, val expiresOn: String? = null, val thenSync: Boolean = false) : SettingsIntent
    data object ClearGarminCredentials : SettingsIntent
    data object SyncGarminNow : SettingsIntent
    data class SaveIntervalsCredentials(val apiKey: String, val athleteId: String = "0", val thenSync: Boolean = false) : SettingsIntent
    data object ClearIntervalsCredentials : SettingsIntent
    data object SyncIntervalsNow : SettingsIntent
    data class ToggleIntervalsTwoWayPlanSync(val enabled: Boolean) : SettingsIntent
    /** Settings > Connectors > Get history: `3m`, `6m`, `1y`, `2y` or `all`. */
    data class GetGarminHistory(val range: String) : SettingsIntent
    data object OpenCreateAiGrantDialog : SettingsIntent
    data object DismissCreateAiGrantDialog : SettingsIntent
    data class CreateAiGrant(val name: String, val scopes: List<String>) : SettingsIntent
    data object DismissOneTimeAiToken : SettingsIntent
    data class RevokeAiGrant(val id: String) : SettingsIntent

    // Sharing, Relays & Background
    data class AddRelay(val url: String) : SettingsIntent
    data class RemoveRelay(val url: String) : SettingsIntent
    data class AddBlossomServer(val url: String) : SettingsIntent
    data class RemoveBlossomServer(val url: String) : SettingsIntent
    data class SetOnlyMyHosts(val enabled: Boolean) : SettingsIntent
    data class SetPeerRelaysEnabled(val enabled: Boolean) : SettingsIntent
    data class AddPrivacyZone(val zone: PrivacyZone) : SettingsIntent
    data class RemovePrivacyZone(val index: Int) : SettingsIntent
    data class UpdateShareSettings(val settings: ShareSettings) : SettingsIntent
    data class UpdateBackgroundSettings(val settings: BgSettings) : SettingsIntent
    data class SetNotificationsEnabled(val enabled: Boolean) : SettingsIntent

    // Profile, Gear, Ride Behaviour, Language & Theme
    data class SaveProfile(val profile: RiderProfileState) : SettingsIntent
    data class OpenGearEditor(val isBike: Boolean, val editingId: String? = null) : SettingsIntent
    data object DismissGearEditor : SettingsIntent
    data class UpdateGearEditor(val transform: (GearEditorState) -> GearEditorState) : SettingsIntent
    data object SaveGearItem : SettingsIntent
    data class DeleteBike(val id: String) : SettingsIntent
    data class DeleteShoe(val id: String) : SettingsIntent
    data class SetDefaultBike(val id: String) : SettingsIntent
    data class SetDefaultShoe(val id: String) : SettingsIntent
    data class UpdateRideBehaviour(val behaviour: RideBehaviourState) : SettingsIntent
    data class SelectLocale(val locale: DaftLocale) : SettingsIntent
    data class SelectThemeMode(val mode: DaftThemeMode) : SettingsIntent
    data class SelectSeedColor(val argb: Long) : SettingsIntent
    data class UpdateMapBasemap(val basemap: fit.daft.ui.maps.MapBasemapSettings) : SettingsIntent
}
