package fit.daft.desktop

import fit.daft.ui.designsystem.i18n.DaftStrings
import fit.daft.sync.social.PhotoUpload
import fit.daft.app.shared.PostPhoto
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowState
import fit.daft.sync.background.NotificationSink
import androidx.sqlite.SQLiteDriver
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import fit.daft.ai.bridge.AiGrants
import fit.daft.app.shared.PickedFile
import fit.daft.app.shared.PlatformAppServices
import fit.daft.app.shared.RiderPhoto
import fit.daft.feature.settings.AiAccessGrantStore
import fit.daft.feature.settings.DesktopAiAccessGrantStore
import fit.daft.hardware.audio.AudioOutput
import fit.daft.hardware.audio.PlatformAudioOutputs
import fit.daft.hardware.ble.BleTransport
import fit.daft.hardware.ble.PlatformBleTransports
import fit.daft.hardware.gps.GpsProvider
import fit.daft.hardware.gps.PlatformGpsProviders
import fit.daft.hardware.qr.QrDecoder
import fit.daft.hardware.tts.PlatformTtsEngines
import fit.daft.hardware.tts.TtsEngine
import fit.daft.hardware.wake.PlatformWakeLock
import fit.daft.hardware.wake.PlatformWakeLocks
import fit.daft.protocol.CertificatePin
import fit.daft.storage.backup.BackupFolder
import fit.daft.storage.backup.DesktopBackupFolder
import fit.daft.storage.db.PlatformStorageContext
import fit.daft.storage.vault.PlatformSealer
import fit.daft.storage.vault.PlatformSealers
import fit.daft.storage.vault.VaultKeyValue
import fit.daft.sync.phonelink.PhoneTransport
import fit.daft.sync.phonelink.PinnedWssClient
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.skia.Color
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import org.jetbrains.skia.Rect
import org.jetbrains.skia.SamplingMode
import org.jetbrains.skia.Surface
import java.awt.Desktop
import java.awt.FileDialog
import java.awt.Frame
import java.awt.GraphicsEnvironment
import java.io.File
import java.net.URI
import javax.imageio.ImageIO
import javax.swing.JFileChooser

/**
 * Desktop services: Kable (btleplug) BLE, GPS stub, javax.sound audio, OS TTS, wake lock,
 * Secret Service / DPAPI sealer (degrades safely when headless), owner-only vault file,
 * native file dialogs, pinned WSS phone client and the local AI grants store.
 */
class DesktopPlatformServices(
    val dataDir: File = defaultDataDir(),
    override val vaultStorage: VaultKeyValue = FileVaultKeyValue(File(dataDir, "vault.json")),
    private val sealerProvider: suspend () -> List<PlatformSealer> = { PlatformSealers.available() },
) : PlatformAppServices {
    val headless: Boolean = GraphicsEnvironment.isHeadless()
    override val appVersion: String = System.getProperty("jpackage.app-version").orEmpty()
    val aiGrants: AiGrants = AiGrants(File(dataDir, "ai/grants.json").toPath())

    /** Texts of the file dialogs, in the rider's language once the app runs. */
    var text: (String) -> String = { DaftStrings.t(it) }

    private suspend fun chooseFiles(titleKey: String, save: Boolean = false, suggested: String? = null, many: Boolean = false): List<File> =
        if (headless) emptyList() else withContext(Dispatchers.Main) {
            val dialog = FileDialog(null as Frame?, text(titleKey), if (save) FileDialog.SAVE else FileDialog.LOAD)
            if (suggested != null) dialog.file = suggested
            dialog.isMultipleMode = many
            dialog.isVisible = true
            dialog.files.toList()
        }

    private suspend fun chooseFile(titleKey: String, save: Boolean = false, suggested: String? = null): File? =
        chooseFiles(titleKey, save, suggested).firstOrNull()

    private suspend fun readPicked(file: File?): PickedFile? = withContext(Dispatchers.IO) {
        file?.takeIf { it.isFile && it.length() <= MAX_IMPORT_BYTES }?.let { PickedFile(it.name, it.readBytes()) }
    }

    private suspend fun writeTo(file: File?, bytes: ByteArray): Boolean = withContext(Dispatchers.IO) {
        file ?: return@withContext false
        runCatching { file.writeBytes(bytes); true }.getOrDefault(false)
    }

    override suspend fun pickImportFile(): PickedFile? = readPicked(chooseFile("kmp.desktop.import"))

    override suspend fun pickImportFiles(): List<suspend () -> PickedFile?> =
        chooseFiles("kmp.desktop.import", many = true).map { file -> suspend { readPicked(file) } }

    override suspend fun exportFile(suggestedName: String, mimeType: String, bytes: ByteArray): Boolean =
        writeTo(chooseFile("kmp.desktop.save", save = true, suggested = suggestedName), bytes)

    override suspend fun pickBackupFolder(): String? {
        if (headless) return null
        val dir = withContext(Dispatchers.Main) {
            val chooser = JFileChooser().apply {
                fileSelectionMode = JFileChooser.DIRECTORIES_ONLY
                dialogTitle = text("kmp.desktop.backupFolder")
            }
            if (chooser.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) chooser.selectedFile else null
        } ?: return null
        vaultStorage.setItem(BACKUP_DIR_KEY, dir.absolutePath)
        return dir.name
    }

    override suspend fun exportBackupFile(suggestedName: String, bytes: ByteArray): Boolean =
        exportFile(suggestedName, "application/octet-stream", bytes)

    override suspend fun importBackupFile(): PickedFile? = readPicked(chooseFile("kmp.desktop.restore"))

    override suspend fun pickRiderPhoto(): Result<String>? {
        val file = chooseFile("kmp.desktop.photo") ?: return null
        return withContext(Dispatchers.IO) {
            runCatching {
                require(file.length() <= MAX_IMPORT_BYTES)
                val img = Image.makeFromEncoded(file.readBytes())
                val side = minOf(img.width, img.height).toFloat()
                val px = RiderPhoto.SIZE_PX
                val surface = Surface.makeRasterN32Premul(px, px)
                surface.canvas.clear(Color.WHITE)
                surface.canvas.drawImageRect(
                    img,
                    Rect.makeXYWH((img.width - side) / 2f, (img.height - side) / 2f, side, side),
                    Rect.makeWH(px.toFloat(), px.toFloat()),
                    SamplingMode.MITCHELL,
                    null,
                    true,
                )
                val square = surface.makeImageSnapshot()
                checkNotNull(RiderPhoto.toDataUrl { q -> square.encodeToData(EncodedImageFormat.JPEG, q)?.bytes })
            }
        }
    }

    override suspend fun pickPhotos(max: Int): List<PhotoUpload> {
        val files = if (headless) emptyList() else withContext(Dispatchers.Main) {
            FileDialog(null as Frame?, text("kmp.desktop.photo"), FileDialog.LOAD).apply { isMultipleMode = true; isVisible = true }.files.toList()
        }
        return withContext(Dispatchers.IO) { files.take(max).mapNotNull { f -> runCatching { shrinkPhoto(f) }.getOrNull() } }
    }

    private fun shrinkPhoto(file: File): PhotoUpload? {
        require(file.length() <= MAX_IMPORT_BYTES)
        val img = Image.makeFromEncoded(file.readBytes())
        return PostPhoto.shrink(img.width, img.height) { w, h, q ->
            val surface = Surface.makeRasterN32Premul(w, h)
            surface.canvas.clear(Color.WHITE)
            surface.canvas.drawImageRect(img, Rect.makeWH(img.width.toFloat(), img.height.toFloat()), Rect.makeWH(w.toFloat(), h.toFloat()), SamplingMode.MITCHELL, null, true)
            surface.makeImageSnapshot().encodeToData(EncodedImageFormat.JPEG, q)?.bytes
        }
    }

    override suspend fun scanQrCode(): String? {
        val file = chooseFile("kmp.desktop.qr") ?: return null
        return withContext(Dispatchers.Default) {
            runCatching {
                val img = ImageIO.read(file) ?: return@runCatching null
                val px = img.getRGB(0, 0, img.width, img.height, null, 0, img.width)
                QrDecoder.decodeArgb(img.width, img.height, px)
            }.getOrNull()
        }
    }

    /** The app window, so that Ride can fill the screen. */
    val windowState: WindowState = WindowState(size = DpSize(1280.dp, 800.dp))
    private var placementBefore = WindowPlacement.Floating

    override fun setFullScreen(on: Boolean) {
        val full = windowState.placement == WindowPlacement.Fullscreen
        if (on == full) return
        if (on) placementBefore = windowState.placement
        windowState.placement = if (on) WindowPlacement.Fullscreen else placementBefore
    }

    override fun openExternalUri(uri: String) {
        val parsed = runCatching { URI(uri) }.getOrNull() ?: return
        if (parsed.scheme != "https" || headless) return
        runCatching { if (Desktop.isDesktopSupported()) Desktop.getDesktop().browse(parsed) }
    }

    override val isDesktop: Boolean get() = true
    override val storageContext: PlatformStorageContext = PlatformStorageContext(File(dataDir, "db"))
    override val sqliteDriver: SQLiteDriver = BundledSQLiteDriver()
    override suspend fun sealers(): List<PlatformSealer> = runCatching { sealerProvider() }.getOrDefault(emptyList())

    override fun backupFolder(): BackupFolder =
        DesktopBackupFolder(vaultStorage.getItem(BACKUP_DIR_KEY)?.let(::File) ?: File(dataDir, "backups"))

    override fun bleTransport(): BleTransport = PlatformBleTransports.create()
    override fun gpsProvider(): GpsProvider? = PlatformGpsProviders.create()
    override fun audioOutput(): AudioOutput? = PlatformAudioOutputs.create()
    override fun ttsEngine(): TtsEngine? = PlatformTtsEngines.create()
    override fun wakeLock(): PlatformWakeLock? = PlatformWakeLocks.create()

    override fun httpClient(): HttpClient = HttpClient(OkHttp) { followRedirects = false }
    override val aiGrantStore: AiAccessGrantStore = DesktopAiAccessGrantStore(aiGrants, dataDir.toPath())
    override val phoneLinkClient: (suspend (CertificatePin) -> PhoneTransport) = { pin -> PinnedWssClient().connect(pin) }
    override fun freeSpace(): Long? = dataDir.usableSpace.takeIf { it > 0 }
    override val deviceName: String = "DAFT.fit on ${System.getProperty("os.name") ?: "desktop"}"
    /** Tray balloons where there is a tray; an in-app queue otherwise (headless included). */
    val notifications: DesktopNotificationSink = DesktopNotificationSink(onOpen = { open -> notificationOpened(open) })

    /** Set by Main once the container exists: a tray-balloon click opens its in-app page. */
    @Volatile
    var notificationOpened: (String?) -> Unit = {}

    override fun notificationSink(): NotificationSink = notifications

    override fun nowMs(): Long = System.currentTimeMillis()

    companion object {
        const val BACKUP_DIR_KEY: String = "daftfit:backup:desktop-dir.v1"
        const val MAX_IMPORT_BYTES: Long = 64L * 1024 * 1024

        fun defaultDataDir(): File {
            val os = System.getProperty("os.name").orEmpty().lowercase()
            val home = File(System.getProperty("user.home"))
            return when {
                // Not "DAFT.fit": the old app (0.2) keeps its own files in that folder.
                os.startsWith("win") -> File(System.getenv("APPDATA") ?: home.path, "daft-fit")
                os.contains("mac") -> File(home, "Library/Application Support/DAFT.fit")
                else -> File(System.getenv("XDG_DATA_HOME") ?: File(home, ".local/share").path, "daft-fit")
            }
        }
    }
}
