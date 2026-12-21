package fit.daft.app

import fit.daft.ui.designsystem.i18n.DaftStrings
import fit.daft.ui.designsystem.i18n.DaftLocale
import fit.daft.sync.background.NotificationSink
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import androidx.sqlite.SQLiteDriver
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import fit.daft.app.shared.PickedFile
import fit.daft.app.shared.PlatformAppServices
import fit.daft.feature.settings.AiAccessGrantStore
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
import fit.daft.storage.backup.AndroidBackupFolder
import fit.daft.storage.backup.BackupFolder
import fit.daft.storage.db.PlatformStorageContext
import fit.daft.storage.vault.PlatformSealer
import fit.daft.storage.vault.PlatformSealers
import fit.daft.storage.vault.VaultKeyValue
import fit.daft.sync.phonelink.AndroidPhoneLinkHost
import fit.daft.sync.phonelink.NativePhoneLink
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Android services for the shared shell: Kable BLE, fused GPS, AudioTrack, system TTS,
 * PowerManager wake lock, Keystore sealer (`daftfit.identity.wrap.v1`), SAF backup folder,
 * document pickers and the phone-side link server. Pickers need an attached [ActivityBridge].
 */
class AndroidPlatformServices(
    private val context: Context,
    override val vaultStorage: VaultKeyValue = SharedPreferencesVaultKeyValue(context),
    override val sqliteDriver: SQLiteDriver = BundledSQLiteDriver(),
    private val sealerProvider: suspend () -> List<PlatformSealer> = { PlatformSealers.available() },
) : PlatformAppServices {
    @Volatile
    var bridge: ActivityBridge? = null

    override val appVersion: String =
        runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull().orEmpty()

    init {
        val app = context.applicationContext
        PlatformBleTransports.appContext = app
        PlatformGpsProviders.appContext = app
        PlatformTtsEngines.appContext = app
        PlatformWakeLocks.appContext = app
    }

    private fun displayName(uri: Uri): String? =
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull() ?: uri.lastPathSegment

    suspend fun readUri(uri: Uri, nameHint: String? = null): PickedFile? = withContext(Dispatchers.IO) {
        val bytes = runCatching {
            context.contentResolver.openInputStream(uri)?.use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(64 * 1024)
                var total = 0
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > MAX_IMPORT_BYTES) error("File too large")
                    out.write(buf, 0, n)
                }
                out.toByteArray()
            }
        }.getOrNull() ?: return@withContext null
        PickedFile(name = displayName(uri) ?: nameHint ?: "import.fit", bytes = bytes)
    }

    private suspend fun writeUri(uri: Uri, bytes: ByteArray): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            context.contentResolver.openOutputStream(uri, "wt")?.use { it.write(bytes) } != null
        }.getOrDefault(false)
    }

    override suspend fun pickImportFile(): PickedFile? {
        val uri = bridge?.openDocument(arrayOf("*/*")) ?: return null
        return readUri(uri)
    }

    override suspend fun exportFile(suggestedName: String, mimeType: String, bytes: ByteArray): Boolean {
        val uri = bridge?.createDocument(suggestedName) ?: return false
        return writeUri(uri, bytes)
    }

    override suspend fun pickBackupFolder(): String? {
        val tree = bridge?.openDocumentTree() ?: return null
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        runCatching { context.contentResolver.takePersistableUriPermission(tree, flags) }
        context.getSharedPreferences(AndroidBackupFolder.PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putString(AndroidBackupFolder.TREE_KEY, tree.toString()).apply()
        return backupFolder().label()
    }

    override suspend fun exportBackupFile(suggestedName: String, bytes: ByteArray): Boolean =
        exportFile(suggestedName, "application/octet-stream", bytes)

    override suspend fun importBackupFile(): PickedFile? = pickImportFile()

    override suspend fun scanQrCode(): String? {
        val uri = bridge?.pickImage() ?: return null
        return withContext(Dispatchers.Default) {
            runCatching {
                val bmp = context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) } ?: return@runCatching null
                val px = IntArray(bmp.width * bmp.height)
                bmp.getPixels(px, 0, bmp.width, 0, 0, bmp.width, bmp.height)
                QrDecoder.decodeArgb(bmp.width, bmp.height, px)
            }.getOrNull()
        }
    }

    override fun openExternalUri(uri: String) {
        val parsed = Uri.parse(uri)
        if (parsed.scheme != "https") return
        runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, parsed).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    override val storageContext: PlatformStorageContext = PlatformStorageContext(context.applicationContext)
    override suspend fun sealers(): List<PlatformSealer> = sealerProvider()
    override fun backupFolder(): BackupFolder = AndroidBackupFolder(context.applicationContext)

    override fun bleTransport(): BleTransport = PlatformBleTransports.create()
    override fun gpsProvider(): GpsProvider? = PlatformGpsProviders.create()
    override fun audioOutput(): AudioOutput? = PlatformAudioOutputs.create()
    override fun ttsEngine(): TtsEngine? = PlatformTtsEngines.create()
    override fun wakeLock(): PlatformWakeLock? = PlatformWakeLocks.create()

    override fun httpClient(): HttpClient = HttpClient(OkHttp) { followRedirects = false }
    override val aiGrantStore: AiAccessGrantStore? = null
    override val phoneLinkServerFactory: (() -> NativePhoneLink)? = {
        RuntimeGatedPhoneLink(AndroidPhoneLinkHost(context.applicationContext)) { permission ->
            bridge?.requestPermission(permission) ?: false
        }
    }

    /** The rider's language for the notification channel names (set once the container exists). */
    @Volatile
    var notifyLocale: () -> DaftLocale = { DaftLocale.EN }

    val notifications: AndroidNotificationSink by lazy {
        AndroidNotificationSink(context.applicationContext) { kind ->
            val locale = notifyLocale()
            DaftStrings.t("notify.kind.${kind.id}", locale = locale) to DaftStrings.t("notify.kind.${kind.id}.hint", locale = locale)
        }
    }

    override fun notificationSink(): NotificationSink = notifications

    override fun nowMs(): Long = System.currentTimeMillis()

    companion object {
        const val MAX_IMPORT_BYTES: Int = 64 * 1024 * 1024
    }
}
