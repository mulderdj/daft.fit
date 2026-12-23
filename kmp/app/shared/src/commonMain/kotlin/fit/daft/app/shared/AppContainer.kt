package fit.daft.app.shared

import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.BufferOverflow
import fit.daft.training.fit.FitImport
import fit.daft.ui.designsystem.i18n.DaftStrings
import fit.daft.ui.designsystem.DaftPalette
import fit.daft.hardware.ble.BleLog
import fit.daft.sync.background.Notifier
import fit.daft.domain.model.TimerStatus
import fit.daft.feature.ride.RideIntent
import fit.daft.feature.settings.SettingsController
import fit.daft.hardware.audio.SoundController
import fit.daft.hardware.ble.BleDeviceManager
import fit.daft.hardware.ble.BleTransport
import fit.daft.hardware.gps.GpsTracker
import fit.daft.hardware.tts.TtsEngine
import fit.daft.hardware.wake.WakeLockController
import fit.daft.protocol.crypto.Nip01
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
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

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

/** What a new device or athlete sees before the app: the welcome screen, then the setup. */
enum class FirstStart { NONE, WELCOME, SETUP }

data class ThemeState(
    val mode: DaftThemeMode = DaftThemeMode.DARK,
    val palette: DaftPalette = DaftPalette.DEFAULT,
    val seedColorArgb: Long? = null,
)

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

    private val _openedFile = MutableStateFlow<PickedFile?>(null)
    val openedFile: StateFlow<PickedFile?> = _openedFile.asStateFlow()

    private val _messages = Channel<String>(8, BufferOverflow.DROP_OLDEST)
    /** What [say] wants shown; kept until a window is there to show it. */
    val messages: Flow<String> = _messages.receiveAsFlow()

    private val _firstStart = MutableStateFlow(FirstStart.NONE)
    val firstStart: StateFlow<FirstStart> = _firstStart.asStateFlow()

    /** Opens the current rider (or [riderId]) and restores locale, theme and any unfinished ride. */
    suspend fun boot(riderId: String = riders.current()): RiderScope = switchLock.withLock { openRider(riderId) }

    /** Closes the active rider graph and opens [riderId]; data of the previous rider is never reachable afterwards. */
    suspend fun switchRider(riderId: String): RiderScope = switchLock.withLock {
        if (_rider.value?.riderId == riderId) return@withLock _rider.value!!
        replaceRider(riderId)
    }

    /** Opens the active rider again, so every controller starts from what is stored now. */
    suspend fun reopenRider(): RiderScope = switchLock.withLock { replaceRider(_rider.value?.riderId ?: riders.current()) }

    /**
     * Not cancellable: closing the old graph takes the screen that asked for the switch (and its
     * coroutine scope) away, and the next rider must still open.
     */
    private suspend fun replaceRider(riderId: String): RiderScope = withContext(NonCancellable) {
        _rider.value?.let { old ->
            _rider.value = null
            withContext(Dispatchers.Default) { old.close() }
        }
        openRider(riderId)
    }

    /** Removes an athlete (never the active or the first one) and everything stored for them on this device. */
    suspend fun removeRider(riderId: String) = switchLock.withLock {
        withContext(NonCancellable + Dispatchers.Default) {
            riders.remove(riderId)
            services.aiGrantStore?.takeIf { it.isAvailable }?.let { grants ->
                runCatching { grants.list(riderId).forEach { grants.revoke(it.id, riderId) } }
            }
            val vault = RiderScopedVaultKeyValue(services.vaultStorage, riderId)
            vault.keys().forEach(vault::removeItem)
            dbManager.deleteRider(riderId)
            Unit
        }
    }

    // --- First start (the web app's welcome.js and rider-setup.js, same storage keys) ---

    private fun updateFirstStart(scope: RiderScope) {
        _firstStart.value = when {
            scope.ride.state.value.watchStatus != TimerStatus.STOPPED -> FirstStart.NONE // riding comes first
            services.vaultStorage.getItem(WELCOMED_KEY) != "1" -> FirstStart.WELCOME
            scope.vault.getItem(SETUP_DONE_KEY) != "1" -> FirstStart.SETUP
            else -> FirstStart.NONE
        }
    }

    /** Welcome > Start (or an account recovered there): on to the setup, unless this athlete had it. */
    fun leaveWelcome() {
        services.vaultStorage.setItem(WELCOMED_KEY, "1")
        _rider.value?.let(::updateFirstStart)
    }

    /** Setup done or put off. The rider opens again so the ride, zones and cards use the new numbers. */
    suspend fun finishSetup() {
        _rider.value?.vault?.setItem(SETUP_DONE_KEY, "1")
        reopenRider()
    }

    /** Settings > About. */
    fun showWelcome() { _firstStart.value = FirstStart.WELCOME }

    /** Settings > About. */
    fun setUpAgain() { _firstStart.value = FirstStart.SETUP }

    /** Whether a restore would replace rides, plans or other records of the active rider. */
    suspend fun riderHasRecords(): Boolean {
        val store = (_rider.value ?: boot()).store
        return DaftStore.DEFAULT_STORES.any { store.getAll(it).isNotEmpty() }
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
            riderName = { riders.read().find(riderId)?.name ?: "Rider" },
            riderPhoto = { riders.read().find(riderId)?.avatar },
            onThemeChanged = { mode, palette, seed -> _theme.value = ThemeState(mode, palette, seed) },
        )
        scope.open()
        scope.devices.onMessage = ::say
        scope.refreshAutoBackup()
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
        updateFirstStart(scope)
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
        _theme.value = ThemeState(mode, SettingsController.loadPalette(store), seed)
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
        if (scope.phoneConnection != null && raw.trim().startsWith("daftfit://pair", ignoreCase = true)) {
            // the computer's pairing screen has its own preview
            scope.phoneLink.showLink(raw)
            openTarget("settings/devices")
            return
        }
        if (raw.trim().startsWith("daftfit://rider", ignoreCase = true)) {
            // only on this device, and one tap undoes it
            scope.circlesUi.follow(raw)
            openTarget("you/following")
            return
        }
        scope.social.handle(SocialIntent.StageDeepLink(raw))
        // a challenge or organiser: its page shows it, with its own Join
        if (scope.social.state.value.pendingDeepLink == null) openTarget("challenges")
    }

    /**
     * Imports a `.fit/.gpx/.tcx` activity or a `.zwo/.erg/.mrc/.txt` workout opened from outside the app.
     * With [toLibrary] a `.fit/.gpx/.tcx` is a workout or a route to ride instead.
     */
    suspend fun importFile(name: String, bytes: ByteArray, toLibrary: Boolean = false): Result<String> {
        val scope = _rider.value ?: boot()
        return runCatching {
            when (importTargetOf(name).let { if (toLibrary && it == ImportTarget.ACTIVITY) ImportTarget.WORKOUT else it }) {
                ImportTarget.ACTIVITY -> FitImport.importMessage(scope.feed.importActivityFile(name, bytes), ::tr)
                ImportTarget.WORKOUT -> {
                    val w = scope.plan.importWorkoutFile(name, bytes) ?: error(tr("open.failed"))
                    tr("open.workoutAdded", mapOf("name" to w.meta.name))
                }
                ImportTarget.UNSUPPORTED -> error(tr("kmp.import.unsupported", mapOf("name" to name)))
            }
        }
    }

    /** The activity files the rider chose, one after the other; the Feed shows how far it is and what came of it. */
    suspend fun importFiles(files: List<suspend () -> PickedFile?>) {
        val scope = _rider.value ?: return
        if (files.size == 1) {
            val only = files.single()()
            if (only != null && importTargetOf(only.name) != ImportTarget.ACTIVITY) return say(importFile(only.name, only.bytes))
            scope.feed.importActivityFiles(listOf(suspend { only?.let { it.name to it.bytes } }))
        } else if (files.isNotEmpty()) {
            scope.feed.importActivityFiles(files.map { open -> suspend { open()?.let { it.name to it.bytes } } })
        }
    }

    /** A file the app was opened with: a `.fit/.gpx/.tcx` may be a ride done or one to do, so the app asks ([openedFile]). */
    suspend fun openFile(name: String, bytes: ByteArray) {
        if (_rider.value == null) boot()
        if (importTargetOf(name) == ImportTarget.ACTIVITY) _openedFile.value = PickedFile(name, bytes) else say(importFile(name, bytes))
    }

    /** The rider's answer: an activity they did, a workout (or route) to ride, or null for neither. */
    suspend fun answerOpenedFile(asActivity: Boolean?) {
        val file = _openedFile.value ?: return
        _openedFile.value = null
        if (asActivity == null) return
        val done = importFile(file.name, file.bytes, toLibrary = !asActivity)
        if (done.isSuccess) openTarget(if (asActivity) "feed" else "plan")
        say(done)
    }

    /** Something to tell the rider on whichever page is open. */
    fun say(text: String) {
        _messages.trySend(text)
    }

    private fun say(result: Result<String>) = say(result.getOrElse { it.message ?: tr("open.failed") })

    /** Keeps the account key locked with [passphrase]: every backup from now on opens with it. The text itself is never kept. */
    suspend fun setBackupPassphrase(passphrase: String) = withContext(Dispatchers.Default) {
        require(passphrase.length >= BackupFileCodec.MIN_PASSPHRASE_LENGTH) { "Passphrase too short" }
        val scope = _rider.value ?: boot()
        val sk = scope.identity.ensureIdentity().secretKey
        try {
            scope.keepBackupNcryptsec(BackupFileCodec.makeNcryptsec(sk, passphrase), Nip01.derivePublicKey(sk))
        } finally {
            sk.fill(0)
        }
    }

    /** Writes a backup to the folder, or without one to where the rider says; its name, or null when cancelled. */
    suspend fun backupNow(): String? {
        val scope = _rider.value ?: boot()
        val backups = scope.scheduledBackup
        val name = if (backups.ready()) {
            backups.writeNow()
        } else {
            val (name, bytes) = backups.create()
            if (!services.exportBackupFile(name, bytes)) return null
            backups.noteWritten(bytes.size)
            name
        }
        scope.settings.load()
        return name
    }

    /**
     * Restores a backup file into the active rider with the passphrase the rider just typed: records,
     * settings, sign-ins, account key, name and photo. What was here is kept first where there is a folder
     * for it. The rider opens again on the restored data.
     */
    suspend fun importBackup(bytes: ByteArray, passphrase: String): Result<String> = runCatching {
        require(passphrase.isNotEmpty()) { "Enter the backup passphrase." }
        val scope = _rider.value ?: boot()
        val opened = BackupFileCodec.openBackupFile(bytes, passphrase)
        val kept = if (riderHasRecords()) scope.scheduledBackup.keepBeforeRestore() else null
        val previousKey = runCatching { scope.identity.ensureIdentity().secretKey.copyOf() }.getOrNull()
        val result = try {
            // The key first, as the web app: if it can't be kept safely here, nothing else changes.
            scope.identity.setSecretKey(opened.secretKey)
            try {
                RiderBackupData.applyRider(
                    payload = opened.payload,
                    local = services.vaultStorage,
                    store = scope.store,
                    connectorVault = scope.connectorVault,
                    riderId = scope.riderId,
                )
            } catch (err: Throwable) {
                previousKey?.let { runCatching { scope.identity.setSecretKey(it) } }
                throw err
            }
        } finally {
            opened.secretKey.fill(0)
            previousKey?.fill(0)
        }
        scope.keepBackupNcryptsec(opened.header.ncryptsec, opened.pubkey)
        val profile = opened.payload["rider"] as? JsonObject
        riders.rename(scope.riderId, (profile?.get("name") as? JsonPrimitive)?.contentOrNull ?: opened.header.riderName)
        if (profile != null) {
            riders.setAvatar(scope.riderId, (profile["avatar"] as? JsonPrimitive)?.contentOrNull?.takeIf(RiderPhoto::isValid))
        }
        // The restore replaced the rider's settings, these marks with them. A file without
        // an FTP (an older backup) still gets the setup.
        services.vaultStorage.setItem(WELCOMED_KEY, "1")
        if (scope.store.kvGet(SettingsController.FTP_KV_KEY) != null) {
            scope.vault.setItem(SETUP_DONE_KEY, "1")
        } else {
            scope.vault.removeItem(SETUP_DONE_KEY)
        }
        reopenRider()
        listOfNotNull(
            kept?.let { tr("backup.keptBefore", mapOf("file" to it)) },
            tr(if (result.connectorsFailed.isEmpty()) "kmp.backup.restored" else "kmp.backup.restoredSignIn"),
        ).joinToString(" ")
    }

    private fun tr(key: String, params: Map<String, Any?> = emptyMap()): String = DaftStrings.t(key, params, localeController.locale)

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
        /** On this device, for every athlete: the welcome screen was left. */
        const val WELCOMED_KEY: String = "daft:welcome-skipped"
        /** Per athlete: the setup was finished or put off. */
        const val SETUP_DONE_KEY: String = "setup:done"

        private val ACTIVITY_EXT = setOf("fit", "gpx", "tcx")
        private val WORKOUT_EXT = setOf("zwo", "erg", "mrc", "txt")

        fun importTargetOf(name: String): ImportTarget {
            val ext = name.substringAfterLast('.', "").lowercase()
            return when {
                ext in ACTIVITY_EXT || name.lowercase().endsWith(".fit.gz") -> ImportTarget.ACTIVITY
                ext in WORKOUT_EXT -> ImportTarget.WORKOUT
                else -> ImportTarget.UNSUPPORTED
            }
        }

        fun defaultHardware(services: PlatformAppServices, scope: CoroutineScope): AppHardware {
            val transport = services.bleTransport()
            return AppHardware(
                transport = transport,
                bleManager = BleDeviceManager(transport, scope, log = BleLog(nowMs = { services.nowMs() }), nowMs = { services.nowMs() }),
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
