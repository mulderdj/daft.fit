package fit.daft.app.shared

import fit.daft.sync.relay.RelaySocketFactory
import fit.daft.sync.relay.KtorRelaySocketFactory
import fit.daft.sync.social.PhotoUpload
import fit.daft.sync.background.NoNotificationSink
import fit.daft.sync.background.NotificationSink
import androidx.sqlite.SQLiteDriver
import fit.daft.feature.settings.AiAccessGrantStore
import fit.daft.connectors.HealthSource
import fit.daft.hardware.audio.AudioOutput
import fit.daft.hardware.ble.BleTransport
import fit.daft.hardware.gps.GpsProvider
import fit.daft.hardware.tts.TtsEngine
import fit.daft.hardware.wake.PlatformWakeLock
import fit.daft.storage.backup.BackupFolder
import fit.daft.storage.db.PlatformStorageContext
import fit.daft.storage.vault.PlatformSealer
import fit.daft.storage.vault.VaultKeyValue
import fit.daft.protocol.CertificatePin
import fit.daft.sync.phonelink.NativePhoneLink
import fit.daft.sync.phonelink.PhoneTransport
import io.ktor.client.HttpClient

/** A file the rider picked through the platform's document picker. */
class PickedFile(
    val name: String,
    val bytes: ByteArray,
)

/**
 * Everything the shared shell needs from the platform. Android and Desktop implement this once;
 * [AppContainer] wires it into every rider graph so navigation and DI live only in :app:shared.
 *
 * Pickers and launchers are suspend/fire-and-forget so the shared UI never blocks on platform UI.
 */
interface PlatformAppServices {
    // --- Platform pickers / launchers ---
    suspend fun pickImportFile(): PickedFile?
    /** Lets the rider choose any number of files; each is read when its turn comes (null: unreadable). */
    suspend fun pickImportFiles(): List<suspend () -> PickedFile?> = listOfNotNull(pickImportFile()).map { file -> suspend { file } }
    suspend fun exportFile(suggestedName: String, mimeType: String, bytes: ByteArray): Boolean
    /** Lets the rider choose the backup folder; returns its label, or null if cancelled. */
    suspend fun pickBackupFolder(): String?
    /** The app version shown in Settings > About ("" when unknown). */
    val appVersion: String get() = ""
    suspend fun exportBackupFile(suggestedName: String, bytes: ByteArray): Boolean
    suspend fun importBackupFile(): PickedFile?
    suspend fun scanQrCode(): String?
    /** Lets the rider choose a photo and returns it as a [RiderPhoto] data URL: null if cancelled, a failure if unreadable. */
    suspend fun pickRiderPhoto(): Result<String>? = null
    /** Lets the rider choose up to [max] photos for a post, each made small and without the camera's data. */
    suspend fun pickPhotos(max: Int): List<PhotoUpload> = emptyList()
    fun openExternalUri(uri: String)
    /** Hides or shows the system bars (Android), or makes the window fill the screen (desktop). */
    fun setFullScreen(on: Boolean) {}

    /** Asks the rider to allow notifications, where the platform asks. */
    suspend fun requestNotifications() {}
    /** The background interval or the reminder's time changed: plan the next runs again. */
    fun backgroundSettingsChanged() {}
    /** Background work also runs with the app closed. */
    val runsWhenClosed: Boolean get() = false

    /** The computer app: Ctrl+1–5 opens the pages too. */
    val isDesktop: Boolean get() = false
    /** Free space where the rides are kept, in bytes; null when unknown. */
    fun freeSpace(): Long? = null
    /** The main colour of the phone's wallpaper (Android 12 and up); null elsewhere. */
    fun wallpaperColour(): Long? = null

    // --- Storage ---
    val storageContext: PlatformStorageContext
    val sqliteDriver: SQLiteDriver
    /** App-level persistent key/value store backing the vault (identity, connectors, grants). */
    val vaultStorage: VaultKeyValue
    suspend fun sealers(): List<PlatformSealer>
    fun backupFolder(): BackupFolder

    // --- Hardware ---
    fun bleTransport(): BleTransport
    fun gpsProvider(): GpsProvider?
    fun audioOutput(): AudioOutput?
    fun ttsEngine(): TtsEngine?
    fun wakeLock(): PlatformWakeLock?

    /** The phone's store of health data that other apps share (Health Connect, Android); null elsewhere. */
    val healthSource: HealthSource? get() = null

    // --- Networking / AI / phone link ---
    fun httpClient(): HttpClient
    /** How the rider's relays and file servers are reached. */
    fun relaySockets(): RelaySocketFactory = KtorRelaySocketFactory()
    fun fileServerClient(): HttpClient = HttpClient { followRedirects = false }
    val aiGrantStore: AiAccessGrantStore?
    /** Phone side: serves this device's data to paired computers (Android). */
    val phoneLinkServerFactory: (() -> NativePhoneLink)?
        get() = null

    /** Computer side: opens a certificate-pinned link to a paired phone (Desktop). */
    val phoneLinkClient: (suspend (CertificatePin) -> PhoneTransport)?
        get() = null

    /** System notifications for the background jobs (reminder, challenges, sync summary). */
    fun notificationSink(): NotificationSink = NoNotificationSink

    /** Name this device shows on the phone's pairing screen. */
    val deviceName: String
        get() = "DAFT.fit"

    /** Current wall clock in ms (overridable in tests). */
    fun nowMs(): Long
}
