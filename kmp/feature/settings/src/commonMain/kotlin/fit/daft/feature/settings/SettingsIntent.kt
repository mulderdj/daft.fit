package fit.daft.feature.settings

import fit.daft.ui.designsystem.DaftPalette
import fit.daft.sync.background.NotifySettings
import fit.daft.sync.background.BgSettings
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
    /** `off`, `daily` or `weekly`. */
    data class SetBackupEvery(val every: String) : SettingsIntent

    // Connectors & AI
    /** [thenSync]: Sync now was pressed with a key still typed in, so seal it first, then sync. */
    data class SaveGarminCredentials(val apiKey: String, val expiresOn: String? = null, val thenSync: Boolean = false) : SettingsIntent
    data object ClearGarminCredentials : SettingsIntent
    data object SyncGarminNow : SettingsIntent
    data class SaveIntervalsCredentials(val apiKey: String, val athleteId: String = "0", val thenSync: Boolean = false) : SettingsIntent
    data object ClearIntervalsCredentials : SettingsIntent
    data object SyncIntervalsNow : SettingsIntent
    /** Signs in to a brand in the browser (or asks for Health Connect), then syncs. */
    data class ConnectBrand(val service: String, val clientId: String = "", val clientSecret: String = "") : SettingsIntent
    data object CancelConnectBrand : SettingsIntent
    data class DisconnectBrand(val service: String) : SettingsIntent
    data class SyncBrand(val service: String) : SettingsIntent
    data class ToggleIntervalsTwoWayPlanSync(val enabled: Boolean) : SettingsIntent
    /** Settings > Connectors > Get history: `3m`, `6m`, `1y`, `2y` or `all`. */
    data class GetGarminHistory(val range: String) : SettingsIntent
    data object OpenCreateAiGrantDialog : SettingsIntent
    data object DismissCreateAiGrantDialog : SettingsIntent
    data class CreateAiGrant(val name: String, val scopes: List<String>) : SettingsIntent
    data object DismissOneTimeAiToken : SettingsIntent
    data class RevokeAiGrant(val id: String) : SettingsIntent

    // Background
    data class UpdateBackgroundSettings(val settings: BgSettings) : SettingsIntent
    data class UpdateNotifications(val settings: NotifySettings) : SettingsIntent
    data object AllowNotifications : SettingsIntent

    // Profile, Ride Behaviour, Language & Theme
    data class SaveProfile(val profile: RiderProfileState) : SettingsIntent
    data class UpdateRideBehaviour(val behaviour: RideBehaviourState) : SettingsIntent
    data class SelectLocale(val locale: DaftLocale) : SettingsIntent
    data class SelectThemeMode(val mode: DaftThemeMode) : SettingsIntent
    data class SelectPalette(val palette: DaftPalette) : SettingsIntent
    data class SelectSeedColor(val argb: Long) : SettingsIntent
    data class UpdateMapBasemap(val basemap: fit.daft.ui.maps.MapBasemapSettings) : SettingsIntent
}
