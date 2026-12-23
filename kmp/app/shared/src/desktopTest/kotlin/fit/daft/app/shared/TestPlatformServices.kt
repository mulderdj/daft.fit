package fit.daft.app.shared

import fit.daft.sync.relay.RelaySocketFactory
import fit.daft.sync.FakeNetwork
import fit.daft.sync.phonelink.PhoneTransport
import fit.daft.sync.phonelink.NativePhoneLink
import fit.daft.protocol.CertificatePin
import fit.daft.sync.background.NotificationSink
import fit.daft.sync.background.NotifyPermission
import fit.daft.sync.background.SystemNotification
import androidx.sqlite.SQLiteDriver
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import fit.daft.feature.settings.AiAccessGrantStore
import fit.daft.hardware.audio.AudioOutput
import fit.daft.hardware.ble.BleAdvertisement
import fit.daft.hardware.ble.BleConnection
import fit.daft.hardware.ble.BleRoleFilter
import fit.daft.hardware.ble.BleTransport
import fit.daft.hardware.gps.GpsProvider
import fit.daft.hardware.tts.TtsEngine
import fit.daft.hardware.wake.PlatformWakeLock
import fit.daft.storage.backup.BackupFolder
import fit.daft.storage.backup.DesktopBackupFolder
import fit.daft.storage.db.PlatformStorageContext
import fit.daft.storage.vault.InMemoryVaultKeyValue
import fit.daft.storage.vault.PlatformSealer
import fit.daft.storage.vault.VaultKeyValue
import io.ktor.client.HttpClient
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import java.io.File
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/** Reversible stand-in for an OS keyring so tests can create a sealed identity. */
@OptIn(ExperimentalEncodingApi::class)
class FakeSealer : PlatformSealer {
    override val kind: String = "fake-os-keyring"
    override suspend fun isAvailable(): Boolean = true
    override suspend fun seal(plaintext: String): String {
        val raw = plaintext.encodeToByteArray()
        return "SEALED:" + Base64.encode(ByteArray(raw.size) { i -> (raw[i].toInt() xor 0x5A).toByte() })
    }
    override suspend fun open(data: String): String {
        require(data.startsWith("SEALED:")) { "Invalid sealed envelope" }
        val d = Base64.decode(data.removePrefix("SEALED:"))
        return ByteArray(d.size) { i -> (d[i].toInt() xor 0x5A).toByte() }.decodeToString()
    }
}

class NoBleTransport : BleTransport {
    override fun isAvailable(): Boolean = false
    override fun scan(filter: BleRoleFilter): Flow<BleAdvertisement> = emptyFlow()
    override suspend fun connect(deviceId: String, advertisedName: String?): BleConnection =
        error("No Bluetooth in tests")
}

class TestPlatformServices(
    val dir: File,
    override val vaultStorage: VaultKeyValue = InMemoryVaultKeyValue(),
    var clock: Long = 1_766_300_000_000L,
    /** True: a device nobody used yet, so the welcome screen and the setup show first. */
    newDevice: Boolean = false,
    override val phoneLinkServerFactory: (() -> NativePhoneLink)? = null,
    override val phoneLinkClient: (suspend (CertificatePin) -> PhoneTransport)? = null,
    /** The relay and file server this device shares with others; without one it is on its own. */
    private val net: FakeNetwork = FakeNetwork(),
) : PlatformAppServices {
    init {
        if (!newDevice) {
            vaultStorage.setItem(AppContainer.WELCOMED_KEY, "1")
            vaultStorage.setItem(AppContainer.SETUP_DONE_KEY, "1")
        }
    }

    /** What the photo picker returns. */
    var photo: Result<String>? = null
    override suspend fun pickRiderPhoto(): Result<String>? = photo
    var backupFile: PickedFile? = null
    val opened = ArrayList<String>()
    override suspend fun pickImportFile(): PickedFile? = null
    override suspend fun exportFile(suggestedName: String, mimeType: String, bytes: ByteArray): Boolean = false
    override suspend fun pickBackupFolder(): String? = null
    /** Last backup handed to the "save" dialog. */
    var exportedBackup: ByteArray? = null
    override suspend fun exportBackupFile(suggestedName: String, bytes: ByteArray): Boolean {
        exportedBackup = bytes
        return true
    }
    override suspend fun importBackupFile(): PickedFile? = backupFile
    override suspend fun scanQrCode(): String? = null
    override fun openExternalUri(uri: String) { opened += uri }
    override val isDesktop: Boolean get() = true
    override val storageContext: PlatformStorageContext = PlatformStorageContext(File(dir, "db"))
    override val sqliteDriver: SQLiteDriver = BundledSQLiteDriver()
    override suspend fun sealers(): List<PlatformSealer> = listOf(FakeSealer())
    override fun backupFolder(): BackupFolder = DesktopBackupFolder(File(dir, "backup"))
    override fun bleTransport(): BleTransport = NoBleTransport()
    override fun gpsProvider(): GpsProvider? = null
    override fun audioOutput(): AudioOutput? = null
    override fun ttsEngine(): TtsEngine? = null
    override fun wakeLock(): PlatformWakeLock? = null
    override fun httpClient(): HttpClient = HttpClient()
    override fun relaySockets(): RelaySocketFactory = net.sockets
    override fun fileServerClient(): HttpClient = net.http()
    override val aiGrantStore: AiAccessGrantStore? = null
    /** Every notification the background jobs showed. */
    val shownNotifications = ArrayList<SystemNotification>()
    override fun notificationSink(): NotificationSink = object : NotificationSink {
        override fun permission() = NotifyPermission.GRANTED
        override suspend fun show(notification: SystemNotification): Boolean = shownNotifications.add(notification)
    }

    override fun nowMs(): Long = clock
}
