package fit.daft.app.shared

import fit.daft.sync.background.Notifier
import fit.daft.feature.ride.RideIntent
import fit.daft.feature.settings.SettingsController
import fit.daft.hardware.audio.SoundController
import fit.daft.hardware.ble.BleDeviceManager
import fit.daft.hardware.ble.BleTransport
import fit.daft.hardware.gps.GpsTracker
import fit.daft.hardware.tts.TtsEngine
import fit.daft.hardware.wake.WakeLockController
import fit.daft.protocol.crypto.Nip01
import fit.daft.protocol.crypto.Nip49
import fit.daft.storage.backup.BackupFileCodec
import fit.daft.storage.backup.RiderBackupData
import fit.daft.storage.db.DaftStore
import fit.daft.storage.db.ReplicaDatabaseManager
import fit.daft.storage.db.RiderDatabaseManager
import fit.daft.storage.vault.PlatformSealer
import fit.daft.sync.background.BgRunResult
import fit.daft.sync.deeplink.PendingDeepLinkStore
import fit.daft.feature.social.SocialIntent
import fit.daft.ui.designsystem.DaftThemeMode
import fit.daft.ui.designsystem.i18n.DaftLocale
import fit.daft.ui.designsystem.i18n.DaftLocaleController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** App-wide hardware, shared by every rider (sensors are not rider data). */
class AppHardware(
    val transport: BleTransport,
    val bleManager: BleDeviceManager,
    val gpsTracker: GpsTracker?,
    val sound: SoundController?,
    val tts: TtsEngine?,
    val wakeLock: WakeLockController?,
)

/** Where an incoming file goes after routing by extension. */
enum class ImportTarget { ACTIVITY, WORKOUT, UNSUPPORTED }

data class ThemeState(val mode: DaftThemeMode = DaftThemeMode.DARK, val seedColorArgb: Long? = null)

/**
 * Root of the dependency graph. Owns app-level services (hardware, locale, theme, pending deep
 * links) and exactly one [RiderScope] at a time. [switchRider] closes the current rider graph and
 * opens the next one in-process, without restarting the app.
 */
class AppContainer(
    val services: PlatformAppServices,
    hardwareFactory: (CoroutineScope) -> AppHardware = { scope -> defaultHardware(services, scope) },
) {
    val appScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val localeController: DaftLocaleController = DaftLocaleController()
    val pendingDeepLinks: PendingDeepLinkStore = PendingDeepLinkStore()
    val riders: RiderRegistry = RiderRegistry(services.vaultStorage)
    val hardware: AppHardware = hardwareFactory(appScope)

    private val dbManager = RiderDatabaseManager(services.storageContext, services.sqliteDriver)
    private val replicaManager = ReplicaDatabaseManager(services.storageContext, services.sqliteDriver)
    private val switchLock = Mutex()
    private var sealers: List<PlatformSealer>? = null

    private val _theme = MutableStateFlow(ThemeState())
    val theme: StateFlow<ThemeState> = _theme.asStateFlow()

    private val _rider = MutableStateFlow<RiderScope?>(null)
    val rider: StateFlow<RiderScope?> = _rider.asStateFlow()

    /** Opens the current rider (or [riderId]) and restores locale, theme and any unfinished ride. */
    suspend fun boot(riderId: String = riders.current()): RiderScope = switchLock.withLock { openRider(riderId) }

    /** Closes the active rider graph and opens [riderId]; data of the previous rider is never reachable afterwards. */
    suspend fun switchRider(riderId: String): RiderScope = switchLock.withLock {
        if (_rider.value?.riderId == riderId) return@withLock _rider.value!!
        _rider.value?.let { old ->
            _rider.value = null
            withContext(Dispatchers.Default) { old.close() }
        }
        openRider(riderId)
    }

    private suspend fun openRider(riderId: String): RiderScope = withContext(Dispatchers.Default) {
        _rider.value?.let { return@withContext it }
        val sealersNow = sealers ?: runCatching { services.sealers() }.getOrDefault(emptyList()).also { sealers = it }
        riders.setCurrent(riderId)
        val scope = RiderScope(
            riderId = riderId,
            services = services,
            dbManager = dbManager,
            replicaManager = replicaManager,
            sealers = sealersNow,
            hardware = hardware,
            localeController = localeController,
            pendingDeepLinks = pendingDeepLinks,
            availableRiders = riders.ids(),
            onThemeChanged = { mode, seed -> _theme.value = ThemeState(mode, seed) },
        )
        scope.open()
        restoreUiPrefs(scope.store)
        runCatching { scope.settings.load() }
        runCatching { scope.refreshShareSettings() }
        runCatching { scope.applyRideBehaviour(scope.settings.state.value.rideBehaviour) }
        runCatching { scope.social.refresh() }
        runCatching { scope.feed.refresh() }
        runCatching { scope.plan.refresh() }
        runCatching { scope.progress.refresh() }
        // Resume an unfinished ride (session_samples non-empty) after a crash or process kill.
        if (scope.store.read(DaftStore.STORE_SESSION).isNotEmpty()) {
            runCatching { scope.ride.recoverActiveSession() }
        }
        _rider.value = scope
        scope
    }

    /** Locale and theme come from the rider's kv_store, before the first frame of that rider. */
    private suspend fun restoreUiPrefs(store: DaftStore) {
        localeController.select(store.kvGet(SettingsController.LOCALE_KV_KEY)?.let { DaftLocale.normalize(it) } ?: DaftLocale.EN)
        val mode = store.kvGet(SettingsController.THEME_MODE_KV_KEY)?.let { name ->
            DaftThemeMode.entries.firstOrNull { it.name.equals(name, ignoreCase = true) }
        } ?: DaftThemeMode.DARK
        val seed = store.kvGet(SettingsController.SEED_COLOR_KV_KEY)?.toLongOrNull()
        _theme.value = ThemeState(mode, seed)
    }

    private val _openRequest = MutableStateFlow<String?>(null)

    /** An in-app page a notification tap asked for (`plan`, `challenges`, `settings/...`); DaftApp consumes it. */
    val openRequest: StateFlow<String?> = _openRequest.asStateFlow()

    /** Opens a notification's target: in-app pages only, anything else is dropped. */
    fun openTarget(open: String?) {
        _openRequest.value = Notifier.sanitizeOpen(open) ?: return
    }

    fun consumeOpenRequest(): String? = _openRequest.value.also { _openRequest.value = null }

    /**
     * Routes a `daftfit://` link to a preview only. It never joins, pairs or follows by itself:
     * the rider must confirm in DeepLinkPreviewDialog.
     */
    suspend fun handleDeepLink(raw: String) {
        val scope = _rider.value ?: boot()
        scope.social.handle(SocialIntent.StageDeepLink(raw))
    }

    /** Imports a `.fit/.gpx/.tcx` activity or a `.zwo` workout opened from outside the app. */
    suspend fun importFile(name: String, bytes: ByteArray): Result<String> {
        val scope = _rider.value ?: boot()
        return runCatching {
            when (importTargetOf(name)) {
                ImportTarget.ACTIVITY -> {
                    val result = scope.feed.importActivityFile(name, bytes)
                    scope.feed.refresh()
                    fit.daft.training.fit.FitImport.importMessage(result)
                }
                ImportTarget.WORKOUT -> {
                    val w = scope.plan.importWorkoutFile(name, bytes) ?: error("Could not read workout $name")
                    scope.plan.refresh()
                    "Imported workout ${w.meta.name}"
                }
                ImportTarget.UNSUPPORTED -> error("Unsupported file type: $name")
            }
        }
    }

    /**
     * Writes an encrypted backup of the active rider and hands it to the platform's save dialog.
     * [passphrase] comes from the Settings prompt and is used once; with [useForAutoBackup] it is also
     * kept in memory (never in kv) for scheduled backups until the app closes.
     */
    suspend fun exportBackup(passphrase: String, useForAutoBackup: Boolean = false): Result<String> = runCatching {
        require(passphrase.length >= Nip49.MIN_BACKUP_PASSWORD_LENGTH) {
            "Use a backup passphrase of at least ${Nip49.MIN_BACKUP_PASSWORD_LENGTH} characters."
        }
        val scope = _rider.value ?: boot()
        if (useForAutoBackup) scope.setAutoBackupPassphrase(passphrase)
        val payload = RiderBackupData.collectRider(
            local = services.vaultStorage,
            store = scope.store,
            connectorVault = scope.connectorVault,
            riderId = scope.riderId,
        )
        val sk = scope.identity.ensureIdentity().secretKey
        val pubkey: String
        val written = try {
            pubkey = Nip01.derivePublicKey(sk)
            BackupFileCodec.writeBackupFile(
                secretKey = sk,
                pubkey = pubkey,
                ncryptsec = BackupFileCodec.makeNcryptsec(sk, passphrase),
                payload = payload,
            )
        } finally {
            sk.fill(0)
        }
        val name = BackupFileCodec.backupFileName(riderName = "Rider", pubkey = pubkey, epochMs = services.nowMs())
        if (!services.exportBackupFile(name, written.bytes)) error("Backup export cancelled")
        name
    }

    /** Restores a backup file into the active rider with the passphrase the rider just typed. */
    suspend fun importBackup(bytes: ByteArray, passphrase: String): Result<String> = runCatching {
        require(passphrase.isNotEmpty()) { "Enter the backup passphrase." }
        val scope = _rider.value ?: boot()
        val opened = BackupFileCodec.openBackupFile(bytes, passphrase)
        try {
            RiderBackupData.applyRider(
                payload = opened.payload,
                local = services.vaultStorage,
                store = scope.store,
                connectorVault = scope.connectorVault,
                riderId = scope.riderId,
            )
        } finally {
            opened.secretKey.fill(0)
        }
        scope.feed.refresh()
        "Backup restored"
    }

    /** Background entry point (WorkManager worker / Desktop timer): runs the current rider's due jobs. */
    suspend fun runBackgroundJobs(reason: String = "timer"): BgRunResult {
        val scope = _rider.value ?: boot()
        return scope.runBackground(reason)
    }

    /** Ends the active ride side effects (beacon) when the ride screen reports the ride is over. */
    fun onRideFinished() {
        val scope = _rider.value ?: return
        scope.scope.launchSafe { scope.beaconBridge.onRideEnded() }
    }

    fun startWorkout(workout: fit.daft.domain.model.Workout) {
        _rider.value?.ride?.dispatch(RideIntent.SelectWorkout(workout))
    }

    fun close() {
        _rider.value?.close()
        _rider.value = null
        replicaManager.closeAll()
        dbManager.closeAll()
        appScope.cancel()
    }

    companion object {
        private val ACTIVITY_EXT = setOf("fit", "gpx", "tcx")

        fun importTargetOf(name: String): ImportTarget {
            val ext = name.substringAfterLast('.', "").lowercase()
            return when {
                ext in ACTIVITY_EXT || name.lowercase().endsWith(".fit.gz") -> ImportTarget.ACTIVITY
                ext == "zwo" -> ImportTarget.WORKOUT
                else -> ImportTarget.UNSUPPORTED
            }
        }

        fun defaultHardware(services: PlatformAppServices, scope: CoroutineScope): AppHardware {
            val transport = services.bleTransport()
            return AppHardware(
                transport = transport,
                bleManager = BleDeviceManager(transport, scope, nowMs = { services.nowMs() }),
                gpsTracker = services.gpsProvider()?.let { GpsTracker(it, scope) },
                sound = services.audioOutput()?.let { SoundController(it) },
                tts = services.ttsEngine(),
                wakeLock = services.wakeLock()?.let { WakeLockController(it) },
            )
        }
    }
}

private fun CoroutineScope.launchSafe(block: suspend () -> Unit) {
    launch { runCatching { block() } }
}
