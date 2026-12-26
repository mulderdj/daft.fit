package fit.daft.app

import fit.daft.sync.background.NotifyPermission
import android.provider.Settings
import fit.daft.sync.social.PhotoUpload
import fit.daft.app.shared.PostPhoto
import android.Manifest
import fit.daft.ui.designsystem.i18n.DaftStrings
import fit.daft.ui.designsystem.i18n.DaftLocale
import fit.daft.sync.background.NotificationSink
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import androidx.sqlite.SQLiteDriver
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import fit.daft.app.shared.PickedFile
import fit.daft.app.shared.PlatformAppServices
import fit.daft.connectors.HealthSource
import fit.daft.app.shared.RiderPhoto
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

    override val healthSource: HealthSource = AndroidHealthSource(context.applicationContext) { bridge?.requestHealth(it).orEmpty() }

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

    override suspend fun pickImportFiles(): List<suspend () -> PickedFile?> =
        bridge?.openDocuments(arrayOf("*/*")).orEmpty().map { uri -> suspend { readUri(uri) } }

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

    override suspend fun pickRiderPhoto(): Result<String>? {
        val uri = bridge?.pickImage() ?: return null
        return withContext(Dispatchers.IO) {
            runCatching {
                val photo = checkNotNull(decodePhoto(uri) { w, h -> minOf(w, h) / (RiderPhoto.SIZE_PX * 2) })
                val side = minOf(photo.width, photo.height)
                val px = RiderPhoto.SIZE_PX
                val square = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(square)
                canvas.drawColor(Color.WHITE)
                val left = (photo.width - side) / 2
                val top = (photo.height - side) / 2
                canvas.drawBitmap(photo, Rect(left, top, left + side, top + side), Rect(0, 0, px, px), Paint(Paint.FILTER_BITMAP_FLAG))
                checkNotNull(
                    RiderPhoto.toDataUrl { q ->
                        java.io.ByteArrayOutputStream().use { out ->
                            square.compress(Bitmap.CompressFormat.JPEG, q, out)
                            out.toByteArray()
                        }
                    },
                )
            }
        }
    }

    override suspend fun pickPhotos(max: Int): List<PhotoUpload> {
        val picked = bridge?.pickImages().orEmpty().take(max)
        return withContext(Dispatchers.IO) { picked.mapNotNull { uri -> runCatching { shrinkPhoto(uri) }.getOrNull() } }
    }

    private fun shrinkPhoto(uri: Uri): PhotoUpload? {
        val photo = decodePhoto(uri) { w, h -> maxOf(w, h) / PostPhoto.LONG_SIDE } ?: return null
        return PostPhoto.shrink(photo.width, photo.height) { w, h, q ->
            val small = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            Canvas(small).run {
                drawColor(Color.WHITE)
                drawBitmap(photo, null, Rect(0, 0, w, h), Paint(Paint.FILTER_BITMAP_FLAG))
            }
            java.io.ByteArrayOutputStream().use { out ->
                small.compress(Bitmap.CompressFormat.JPEG, q, out)
                out.toByteArray()
            }
        }
    }

    /** A camera photo scaled down by [by] while it is read, turned upright from API 28. */
    private fun decodePhoto(uri: Uri, by: (w: Int, h: Int) -> Int): Bitmap? {
        fun sample(w: Int, h: Int) = maxOf(1, by(w, h))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            return ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.setTargetSampleSize(sample(info.size.width, info.size.height))
            }
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        val options = BitmapFactory.Options().apply { inSampleSize = sample(bounds.outWidth, bounds.outHeight) }
        return context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
    }

    override suspend fun scanQrCode(): String? {
        val b = bridge ?: return null
        if (b.requestPermission(Manifest.permission.CAMERA)) {
            val locale = notifyLocale()
            when (val scan = b.scanQr(DaftStrings.t("kmp.phone.scanHelp", locale = locale), DaftStrings.t("kmp.phone.openPicture", locale = locale))) {
                is QrScan.Code -> return scan.text
                QrScan.Cancelled -> return null
                QrScan.Picture -> Unit
            }
        }
        val uri = b.pickImage() ?: return null
        return withContext(Dispatchers.Default) {
            runCatching {
                val bmp = context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) } ?: return@runCatching null
                val px = IntArray(bmp.width * bmp.height)
                bmp.getPixels(px, 0, bmp.width, 0, 0, bmp.width, bmp.height)
                QrDecoder.decodeArgb(bmp.width, bmp.height, px)
            }.getOrNull()
        }
    }

    override fun setFullScreen(on: Boolean) {
        bridge?.setFullScreen(on)
    }

    override suspend fun requestNotifications() {
        if (Build.VERSION.SDK_INT >= 33) bridge?.requestPermission(Manifest.permission.POST_NOTIFICATIONS)
        // Said no before, or an older Android: only the system's own page can allow it now.
        if (notifications.permission() != NotifyPermission.GRANTED) {
            val page = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            runCatching { context.startActivity(page.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }
    }

    /** Plans the background runs again (set by the application). */
    @Volatile
    var onBackgroundSettings: () -> Unit = {}

    override fun backgroundSettingsChanged() = onBackgroundSettings()

    override val runsWhenClosed: Boolean = true

    override fun freeSpace(): Long? = context.filesDir.usableSpace.takeIf { it > 0 }

    override fun wallpaperColour(): Long? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) context.getColor(android.R.color.system_accent1_500).toLong() and 0xFFFFFFFFL else null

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
