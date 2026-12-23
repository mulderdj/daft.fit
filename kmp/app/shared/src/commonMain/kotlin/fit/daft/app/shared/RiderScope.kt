package fit.daft.app.shared

import kotlinx.coroutines.delay
import kotlinx.coroutines.coroutineScope
import fit.daft.training.model.ThresholdValues
import fit.daft.sync.phonelink.ShareRequest
import fit.daft.feature.social.SocialDates
import fit.daft.feature.social.CirclesController
import fit.daft.sync.beacon.LiveConditions
import fit.daft.domain.model.TimerStatus
import kotlinx.serialization.json.doubleOrNull
import fit.daft.feature.settings.PhoneLinkController
import fit.daft.sync.phonelink.PhoneMirror
import fit.daft.sync.phonelink.PhoneConnection
import fit.daft.sync.phonelink.PhonePort
import fit.daft.sync.phonelink.PhoneWrites
import fit.daft.sync.phonelink.RiderRecords
import fit.daft.training.history.Plan
import fit.daft.training.analysis.RunAnalysis
import fit.daft.feature.settings.GearController
import fit.daft.domain.analytics.AnalyticsConstants
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import fit.daft.ui.designsystem.i18n.DaftStrings
import fit.daft.training.model.RideSummary
import fit.daft.training.model.PlanEntry
import fit.daft.sync.social.ChallengeGraderAdapters
import fit.daft.sync.background.NotifyingJobsData
import fit.daft.sync.background.NotifyingJobs
import fit.daft.sync.background.NotifyStore
import fit.daft.sync.background.Notifier
import fit.daft.sync.background.EarnedMedal
import fit.daft.sync.background.ChallengeInfo
import fit.daft.sync.background.ChallengeGrading
import fit.daft.sync.background.BgJobContext
import fit.daft.protocol.grading.GradeAthlete
import fit.daft.protocol.DateWindow
import fit.daft.protocol.BlockSpec
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.MutableStateFlow
import fit.daft.connectors.ActivityFiles
import fit.daft.connectors.GarminConnector
import fit.daft.connectors.GarminSyncResult
import fit.daft.connectors.IntervalsConnector
import fit.daft.connectors.IntervalsSyncResult
import fit.daft.connectors.WellnessStore
import fit.daft.feature.analysis.AnalysisController
import fit.daft.feature.devices.DevicesController
import fit.daft.domain.model.ActivityKind
import fit.daft.domain.model.SportsChoice
import fit.daft.feature.ride.RideController
import fit.daft.feature.ride.RideIntent
import fit.daft.feature.ride.layout.RideLayoutStore
import fit.daft.feature.settings.SettingsController
import fit.daft.feature.settings.CoachVoiceOption
import fit.daft.feature.settings.RideBehaviourState
import fit.daft.feature.social.PrivacyMatrixController
import fit.daft.hardware.tts.TtsEngine
import fit.daft.hardware.tts.TtsPriority
import fit.daft.hardware.tts.TtsSpeakOptions
import fit.daft.feature.social.SocialController
import fit.daft.protocol.CertificatePin
import fit.daft.protocol.PairingV2
import fit.daft.sync.deeplink.DeepLinkPreview
import fit.daft.feature.training.feed.FeedController
import fit.daft.feature.training.plan.PlanController
import fit.daft.feature.training.progress.ProgressController
import fit.daft.protocol.crypto.CryptoPrimitives
import fit.daft.protocol.grading.GradePause
import fit.daft.protocol.grading.GradeRideInput
import fit.daft.protocol.grading.GradeSample
import fit.daft.storage.db.DaftStore
import fit.daft.storage.db.ReplicaDatabaseManager
import fit.daft.storage.db.RiderDatabaseManager
import fit.daft.storage.db.RoomKeyValueStore
import fit.daft.storage.db.RoomTrainingHistoryRepository
import fit.daft.storage.vault.ConnectorVault
import fit.daft.storage.vault.KeyVault
import fit.daft.storage.vault.PlatformSealer
import fit.daft.sync.background.BackgroundJobRunner
import fit.daft.sync.background.BackgroundSettingsStore
import fit.daft.sync.background.BgRunResult
import fit.daft.sync.background.ScheduledBackupCoordinator
import fit.daft.sync.beacon.LiveBeaconController
import fit.daft.sync.deeplink.PendingDeepLinkStore
import fit.daft.sync.identity.DaftIdentityManager
import fit.daft.sync.phonelink.DeviceKeyStore
import fit.daft.sync.phonelink.PairedPhoneStore
import fit.daft.sync.phonelink.PhoneGrantStore
import fit.daft.sync.phonelink.PhoneHost
import fit.daft.sync.phonelink.PhoneQueue
import fit.daft.sync.phonelink.PhoneReplicaStore
import fit.daft.sync.phonelink.SignRequestProcessor
import fit.daft.sync.relay.BlossomClient
import fit.daft.sync.relay.PeerRelays
import fit.daft.sync.relay.RelayClient
import fit.daft.sync.relay.ShareOutbox
import fit.daft.sync.relay.SharingController
import fit.daft.sync.social.ChallengesManager
import fit.daft.sync.social.ClubsManager
import fit.daft.sync.social.FollowsManager
import fit.daft.sync.social.ShareCirclesManager
import fit.daft.sync.social.SharePosts
import fit.daft.sync.social.WitnessEngine
import fit.daft.training.fit.FileSummary
import fit.daft.training.fit.FitRecords
import fit.daft.training.history.RiderThresholds
import fit.daft.ui.designsystem.DaftThemeMode
import fit.daft.ui.designsystem.i18n.DaftLocaleController
import fit.daft.ui.designsystem.i18n.LocalizedPhraseProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

/**
 * One isolated graph per rider: its own Room database (`store.db` for the default rider,
 * `store_<id>.db` otherwise), its own vault key space, and its own sync/social/connector
 * subsystems and feature controllers. Closing it cancels its coroutines, stops any live beacon
 * and closes the database, so a rider switch never leaks data across riders.
 */
class RiderScope internal constructor(
    val riderId: String,
    private val services: PlatformAppServices,
    private val dbManager: RiderDatabaseManager,
    val replicaManager: ReplicaDatabaseManager,
    private val sealers: List<PlatformSealer>,
    hardware: AppHardware,
    localeController: DaftLocaleController,
    val pendingDeepLinks: PendingDeepLinkStore,
    availableRiders: List<String>,
    riderName: () -> String = { "Rider" },
    riderPhoto: () -> String? = { null },
    onThemeChanged: (DaftThemeMode, Long) -> Unit,
    private val timeZone: TimeZone = TimeZone.currentSystemDefault(),
) {
    val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val nowMs: () -> Long = { services.nowMs() }

    // --- Storage ---
    private val database = dbManager.open(riderId)
    val store: DaftStore = DaftStore(database)
    val kvStore: RoomKeyValueStore = RoomKeyValueStore(store, nowMs)
    val repo: RoomTrainingHistoryRepository = RoomTrainingHistoryRepository(store)
    val vault: RiderScopedVaultKeyValue = RiderScopedVaultKeyValue(services.vaultStorage, riderId)
    private val _sports = MutableStateFlow(SportsChoice.of(vault.getItem(SportsChoice.KEY)))
    val sports: StateFlow<SportsChoice> = _sports.asStateFlow()
    val keyVault: KeyVault = KeyVault(
        base = vault,
        isSecret = { k -> k == DaftIdentityManager.STORAGE_KEY_IDENTITY || k == DeviceKeyStore.DEVICE_KEY },
        initialSealers = sealers,
        clockMs = nowMs,
    )
    val identity: DaftIdentityManager = DaftIdentityManager(vault = keyVault, clockMs = nowMs)
    val connectorVault: ConnectorVault = ConnectorVault(storage = vault, initialSealers = sealers)

    private val getSecretKey: () -> ByteArray = { identity.ensureIdentity().secretKey }
    private val getPubkey: () -> String = { identity.publicKey().orEmpty() }

    /** With one sport, the Ride page also starts with that sport; a rider who does both keeps the one used last. */
    fun saveSports(v: SportsChoice) {
        vault.setItem(SportsChoice.KEY, v.id)
        _sports.value = v
        val kind = ActivityKind.fromWire(kvStore.getString(ACTIVITY_KIND_KV_KEY))
        if (v != SportsChoice.BOTH && (kind == null || kind.isRun != v.running)) {
            val start = ActivityKind.defaultForSportsChoice(v.id)
            kvStore.putString(ACTIVITY_KIND_KV_KEY, start.wireName)
            // The Ride tab only reads the stored kind when it is created.
            ride.dispatch(RideIntent.SetActivityKind(start))
        }
    }

    // --- Relays / sharing ---
    val outbox: ShareOutbox = ShareOutbox(database.syncOutboxDao(), clockMs = nowMs)
    val sharing: SharingController = SharingController(
        storage = vault,
        outbox = outbox,
        getSecretKey = getSecretKey,
        socketFactory = services.relaySockets(),
        httpClient = services.fileServerClient(),
        nowS = { nowMs() / 1000 },
    )
    val relayClient: RelayClient get() = sharing.relayClient
    val blossomClient: BlossomClient get() = sharing.blossomClient
    val peerRelays: PeerRelays = PeerRelays(
        storage = vault,
        sharing = sharing,
        nowMs = nowMs,
        getPeers = { FollowsManager.readFollows(vault).map { it.pubkey } + circles.peers() },
    ).also { sharing.setPeerRelays(it) }
    val sharePosts: SharePosts = SharePosts(
        sharing = sharing,
        storage = vault,
        getFollows = { FollowsManager.readFollows(vault).map { it.pubkey } },
        nowMs = nowMs,
    )
    val circles: ShareCirclesManager = ShareCirclesManager(
        sharing = sharing,
        storage = vault,
        getSecretKey = getSecretKey,
        getPubkey = getPubkey,
        getSettings = { sharePosts.getSettings() },
        getName = riderName,
        getFollows = { FollowsManager.readFollows(vault).map { it.pubkey } },
        nowMs = nowMs,
    )
    val follows: FollowsManager = FollowsManager(vault, sharing, getSecretKey, getPubkey, circles, peerRelays, nowMs)
    val clubs: ClubsManager = ClubsManager(
        storage = vault,
        sharing = sharing,
        getSecretKey = getSecretKey,
        getCircleLeaders = { circles.list().associate { it.id to it.owner } },
    )
    val challenges: ChallengesManager = ChallengesManager(sharing)
    val witness: WitnessEngine = WitnessEngine(
        getPubkey = getPubkey,
        getSecretKey = getSecretKey,
        challengeLookup = { challenges.getChallenge(it) },
        loadFitAndRide = { sha -> loadRideBySha(sha) },
    )
    val liveBeacon: LiveBeaconController = LiveBeaconController(
        sharing = sharing,
        getSecretKey = getSecretKey,
        getSettings = { sharePosts.getSettings() },
        keyOf = circles::liveKeyOf,
        categoriesOf = circles::categoriesOf,
        keys = circles::liveKeys,
        getPubkey = getPubkey,
        conditions = { LiveConditions(background = !inView) },
        nowMs = nowMs,
    )

    /** Whether the rider has the app in front of them. */
    @kotlin.concurrent.Volatile
    var inView: Boolean = false
        private set
    val beaconBridge: AppRideBeaconBridge = AppRideBeaconBridge(
        controller = liveBeacon,
        circles = circles,
        hasPrivateArea = { sharePosts.getSettings().zones.isNotEmpty() },
        ftp = { ftp },
        lthr = { running -> thresholds.current(ftp).let { if (running) it.running else it.cycling } },
    )

    // --- Phone link (both sides) ---
    val phoneGrants: PhoneGrantStore = PhoneGrantStore(vault, nowMs)
    val pairedPhones: PairedPhoneStore = PairedPhoneStore(vault)
    val deviceKeys: DeviceKeyStore = DeviceKeyStore(keyVault)
    val replicaStore: PhoneReplicaStore = PhoneReplicaStore(replicaManager, nowMs)
    val phoneQueue: PhoneQueue = PhoneQueue(vault, replicaStore, nowMs = nowMs)
    private val riderRecords: RiderRecords = RiderRecords(store, riderId, nowMs)
    private val thresholds = RiderThresholds(kvStore, ::todayIso)
    val phoneDataSource: StorePhoneDataSource =
        StorePhoneDataSource(store, vault, { riderId }, riderRecords, { thresholds.current(ftp) }, nowMs)

    /** What paired computers change or ask on this phone. */
    val phoneWrites: PhoneWrites = PhoneWrites(
        store = store,
        records = riderRecords,
        riderId = riderId,
        isDeleted = phoneDataSource::isDeleted,
        onChange = { _, _ ->
            scope.launch {
                loadShareRequests()
                refreshAfterSync()
            }
        },
        nowMs = nowMs,
        timeZone = timeZone,
    )
    val phoneHost: PhoneHost? = services.phoneLinkServerFactory?.let { factory ->
        PhoneHost(
            link = factory(),
            riderPubkey = { identity.publicKey() },
            source = phoneDataSource,
            grants = phoneGrants,
            writes = phoneWrites,
            port = object : PhonePort {
                override fun get(): Int = vault.getItem(PHONE_PORT_KEY)?.toIntOrNull()?.takeIf { it in 1024..65535 } ?: 0
                override fun set(port: Int) = vault.setItem(PHONE_PORT_KEY, port.toString())
            },
            features = PHONE_FEATURES,
            nowMs = nowMs,
            onStatus = { phoneLink.onHostStatus(it) },
        )
    }

    /** The computer's side: keeps this computer in step with the paired phone. */
    val phoneConnection: PhoneConnection? = services.phoneLinkClient?.let { connect ->
        PhoneConnection(
            scope = scope,
            phones = pairedPhones,
            replica = replicaStore,
            queue = phoneQueue,
            mirror = PhoneMirror(
                store = store,
                records = riderRecords,
                replica = replicaStore,
                notice = { collection, id, reason, data ->
                    pairedPhones.list().firstOrNull()?.let { phoneQueue.addNotice(it.rider, PhoneConnection.noticeOf(collection, id, reason, data, nowMs())) }
                },
                onProfile = ::takeProfile,
                nowMs = nowMs,
            ),
            deviceKeys = deviceKeys,
            connect = connect,
            writes = store::writes,
            resting = { ride.state.value.watchStatus != TimerStatus.STOPPED },
            onData = {
                gear.load()
                refreshAfterSync()
            },
            nowMs = nowMs,
        )
    }
    val phoneLink: PhoneLinkController = PhoneLinkController(
        scope = scope,
        host = phoneHost,
        grants = phoneGrants,
        riderPubkey = { identity.publicKey() },
        connection = phoneConnection,
        connect = services.phoneLinkClient,
        deviceName = services.deviceName,
        profile = riderId,
        nowMs = nowMs,
    )

    /** The rider's numbers as the phone has them: they count on this computer too. */
    private suspend fun takeProfile(p: JsonObject) {
        fun number(el: Any?) = (el as? JsonPrimitive)?.doubleOrNull?.takeIf { it > 0 }
        number(p["ftp"])?.let { store.kvPut(SettingsController.FTP_KV_KEY, it.toString(), nowMs()) }
        number(p["weight"])?.let { store.kvPut(SettingsController.WEIGHT_KV_KEY, it.toString(), nowMs()) }
        (p["lthr"] as? JsonObject)?.let { l ->
            number(l["cycling"])?.let { store.kvPut(SettingsController.LTHR_KV_KEY, it.toInt().toString(), nowMs()) }
            number(l["running"])?.let { store.kvPut(SettingsController.LTHR_RUNNING_KV_KEY, it.toInt().toString(), nowMs()) }
        }
        settings.load()
        ride.applyAthlete(ftp = ftp, weightKg = weightKg, wprime = kvStore.getString(SettingsController.WPRIME_KV_KEY)?.toDoubleOrNull() ?: AnalyticsConstants.DEFAULT_WPRIME)
    }

    // --- Connectors ---
    private val http = services.httpClient()
    val wellness: WellnessStore = WellnessStore(store)
    val garmin: GarminConnector = GarminConnector(http, connectorVault, store, wellness, now = nowMs)
    val intervals: IntervalsConnector = IntervalsConnector(http, connectorVault, store, wellness, now = nowMs)
    private val activityFiles = ActivityFiles(store)
    // A first Sync now can take minutes: the background sync leaves a service alone that is syncing already.
    private val garminLock = Mutex()
    private val intervalsLock = Mutex()

    // --- Background work ---
    /**
     * Scheduled backups keep what the web app keeps: the account key locked with the backup passphrase
     * (`ncryptsec`), never the passphrase itself. It counts only for the key it was made from.
     */
    private fun backupNcryptsec(): String? {
        val rec = vault.getItem(BACKUP_NCRYPTSEC_KEY)
            ?.let { runCatching { Json.parseToJsonElement(it) as? JsonObject }.getOrNull() } ?: return null
        fun text(k: String) = (rec[k] as? JsonPrimitive)?.contentOrNull
        return text("ncryptsec")?.takeIf { text("pubkey") == identity.publicKey() }
    }

    private val _autoBackupPassphraseSet = MutableStateFlow(false)
    val autoBackupPassphraseSet: StateFlow<Boolean> = _autoBackupPassphraseSet.asStateFlow()

    fun refreshAutoBackup() {
        _autoBackupPassphraseSet.value = backupNcryptsec() != null
    }

    fun keepBackupNcryptsec(ncryptsec: String, pubkey: String) {
        vault.setItem(
            BACKUP_NCRYPTSEC_KEY,
            JsonObject(mapOf("ncryptsec" to JsonPrimitive(ncryptsec), "pubkey" to JsonPrimitive(pubkey))).toString(),
        )
        refreshAutoBackup()
    }
    val backgroundSettings: BackgroundSettingsStore = BackgroundSettingsStore(vault)
    val scheduledBackup: ScheduledBackupCoordinator = ScheduledBackupCoordinator(
        // Backup collection applies the `rider:<id>:` prefix itself, so it gets the app-level storage.
        localKv = services.vaultStorage,
        store = store,
        folder = services.backupFolder(),
        getSecretKey = getSecretKey,
        getNcryptsec = ::backupNcryptsec,
        getRiderName = riderName,
        riderId = riderId,
        connectorVault = connectorVault,
        nowMs = nowMs,
        intervalMs = {
            val on = store.kvGet(SettingsController.BACKUP_ON_KV_KEY)?.toBooleanStrictOrNull() ?: true
            val hours = store.kvGet(SettingsController.BACKUP_INTERVAL_KV_KEY)?.toLongOrNull() ?: 24L
            if (on) hours * 3_600_000L else null
        },
    )
    /** Per-rider notification switches, seen ledger and job state (rider-scoped vault keys). */
    val notifyStore: NotifyStore = NotifyStore(vault)
    val notifier: Notifier = Notifier(
        store = notifyStore,
        sink = services.notificationSink(),
        localize = { key, params -> DaftStrings.t(key, params, localeController.locale) },
    )
    val notifyingJobs: NotifyingJobs = NotifyingJobs(
        data = RiderJobsData(),
        store = notifyStore,
        notifier = notifier,
        nowMs = nowMs,
        timeZone = { timeZone },
    )
    val backgroundJobs: BackgroundJobRunner = BackgroundJobRunner(
        kv = vault,
        settingsStore = backgroundSettings,
        jobs = mapOf<String, suspend BgJobContext.() -> Unit>(
            "sync" to { report("rides", syncConnectors()) },
            "circles" to {
                if (!circlesUi.refresh()) sharing.flush()
                circleNews.scan()
                circlePhoto.sync()
                if (!inView) {
                    for (r in liveBeacon.poll()) {
                        if (circlesUi.notifiesFor(r.circle)) circleNews.wentLive(r.beacon, circlesUi.nameOf(r.circle, r.rider), circlesUi.circleName(r.circle))
                    }
                }
            },
            "backup" to { report("written", scheduledBackup.runIfDue() != null) },
        ) + notifyingJobs.asMap(),
        riderReady = { identity.publicKey() != null },
        clockMs = nowMs,
    )

    // --- Feature controllers ---
    val ftp: Double get() = runBlocking { store.kvGet(SettingsController.FTP_KV_KEY) }?.toDoubleOrNull() ?: 250.0
    val weightKg: Double get() = runBlocking { store.kvGet(SettingsController.WEIGHT_KV_KEY) }?.toDoubleOrNull() ?: 75.0

    val layoutStore: RideLayoutStore = RideLayoutStore(kvStore)
    /** Bikes and shoes with their distance, and the bike picked for the next ride. */
    val gear: GearController = GearController(repo, kvStore, ::todayIso, nowMs, onChanged = { feed.refresh() })
    val ride: RideController = RideController(
        scope = scope,
        bleManager = hardware.bleManager,
        store = store,
        kvStore = kvStore,
        gpsTracker = hardware.gpsTracker,
        soundController = hardware.sound,
        ttsEngine = hardware.tts,
        wakeLock = hardware.wakeLock,
        beaconBridge = beaconBridge,
        phraseProvider = LocalizedPhraseProvider { localeController.locale },
        ftp = ftp,
        weightKg = weightKg,
        wprime = kvStore.getString(SettingsController.WPRIME_KV_KEY)?.toDoubleOrNull() ?: AnalyticsConstants.DEFAULT_WPRIME,
        cp = kvStore.getString(WBAL_CP_KV_KEY)?.toDoubleOrNull(),
        onTestResult = { newFtp, cp, wprime ->
            newFtp?.let { kvStore.putString(SettingsController.FTP_KV_KEY, it.toString()) }
            cp?.let { kvStore.putString(WBAL_CP_KV_KEY, it.toString()) }
            wprime?.let { kvStore.putString(SettingsController.WPRIME_KV_KEY, it.toString()) }
            scope.launch { settings.load() }
        },
        onRideSaved = ::rideSaved,
        timeZone = timeZone,
        clockMs = nowMs,
    )
    val devices: DevicesController = DevicesController(
        scope = scope,
        bleManager = hardware.bleManager,
        transport = hardware.transport,
        kvStore = kvStore,
        onPowerMatchChanged = { enabled -> ride.dispatch(RideIntent.SetPowerMatchEnabled(enabled)) },
        todayLocalIso = ::todayIso,
    )
    val feed: FeedController = FeedController(
        scope = scope,
        store = store,
        repo = repo,
        kvStore = kvStore,
        todayProvider = ::todayIso,
        ftpProvider = { ftp },
        weightProvider = { weightKg },
        timeZone = timeZone,
        clockMs = nowMs,
    )
    val plan: PlanController = PlanController(
        scope, store, repo, ::todayIso, { ftp }, nowMs,
        thresholds = thresholds,
        onRidesChanged = {
            feed.refresh()
            progress.refresh()
        },
        onLibraryChanged = { ride.setAvailableWorkouts(it) },
    )
    /** Today's planned workout on Ride, and the note before a hard one. */
    val rideDay: RideDay = RideDay(scope, kvStore, ride, feed, plan, ::todayIso) { ftp }
    val progress: ProgressController = ProgressController(
        scope = scope,
        repo = repo,
        kvStore = kvStore,
        todayProvider = ::todayIso,
        riderId = riderId,
        initialFtp = ftp,
        clockMs = nowMs,
        onThresholdsAccepted = { cp, wprime ->
            kvStore.putString(SettingsController.FTP_KV_KEY, cp.toDouble().toString())
            kvStore.putString(SettingsController.WPRIME_KV_KEY, wprime.toDouble().toString())
            ride.applyAthlete(ftp = cp.toDouble(), weightKg = weightKg, wprime = wprime.toDouble())
        },
    )
    val analysis: AnalysisController = AnalysisController(store, kvStore, timeZone).also { a ->
        a.onGearChanged = {
            gear.load()
            feed.refresh()
        }
        // Opening a Garmin activity imported without its .fit gets the file then (Capacitor: ensureRideFile).
        // Called with the ride's Garmin copy first, then its intervals.icu copy (Capacitor: ensureRideFile).
        a.fileFetcher = { id ->
            val profile = profileByDay()
            garmin.profileOn = profile
            intervals.profileOn = profile
            val (stored, problem) = if (id.startsWith("icu-")) {
                intervals.fetchActivityFile(id)
            } else {
                garmin.fetchActivityFile(id)
            }
            if (stored) refreshAfterSync()
            fit.daft.feature.analysis.RideFileResult(stored, problem)
        }
    }
    /** Circles, following and sharing: what the Feed, You and the Share window work with. */
    val circlesUi: CirclesController = CirclesController(
        scope = scope,
        circles = circles,
        follows = follows,
        posts = sharePosts,
        peerRelays = peerRelays,
        sharing = sharing,
        beacon = liveBeacon,
        kv = vault,
        host = RiderCirclesHost(this, timeZone, nowMs),
        getPubkey = getPubkey,
        getName = riderName,
        nowMs = nowMs,
        dates = SocialDates({ timeZone }) { DaftStrings.t(it, emptyMap(), localeController.locale) },
        t = { key, params -> DaftStrings.t(key, params, localeController.locale) },
    )
    private val circleNews = CircleNews(circles, notifyStore, notifier, getPubkey, nowMs)
    private val circlePhoto = CirclePhoto(circles, vault, riderPhoto)
    val sharesPhoto: Boolean get() = circlePhoto.on

    /** Whether the rider's photo goes to their circles. */
    fun setSharesPhoto(on: Boolean) {
        circlePhoto.on = on
        syncCirclePhoto()
    }

    /** The rider's photo changed, or a circle got a new key. */
    fun syncCirclePhoto() {
        scope.launch { runCatching { circlePhoto.sync() } }
    }

    /**
     * Runs while the app is in front of the rider: asks the circles for news now and then, and
     * follows who rides live. Ends (cancelled) when the app goes away.
     */
    suspend fun whileInView() = coroutineScope {
        inView = true
        try {
            launch { circles.changes.collect { runCatching { circlePhoto.sync() } } }
            launch {
                while (true) {
                    circlesUi.refresh()
                    runCatching { circleNews.scan() }
                    delay(CIRCLES_EVERY_MS)
                }
            }
            circlesUi.followLive()
        } finally {
            inView = false
        }
    }

    private val _shareRequests = MutableStateFlow<List<ShareRequest>>(emptyList())

    /** Rides a paired computer asked this phone to share; the rider answers each once. */
    val shareRequests: StateFlow<List<ShareRequest>> = _shareRequests.asStateFlow()

    suspend fun loadShareRequests() {
        _shareRequests.value = if (phoneHost == null) emptyList() else runCatching { phoneWrites.shareRequests() }.getOrDefault(emptyList())
    }

    /** Answered once, even when sharing fails: the computer can ask again. */
    fun answerShareRequest(r: ShareRequest, yes: Boolean) {
        scope.launch {
            try {
                if (yes) circlesUi.shareForComputer(r.rideId, r.circle.takeIf { r.audience != "public" }, r.withFile).onFailure { circlesUi.tell(it.message ?: it.toString()) }
            } finally {
                phoneWrites.dropShareRequest(r.id)
                loadShareRequests()
            }
        }
    }

    val social: SocialController = SocialController(
        clubsManager = clubs,
        pendingDeepLinks = pendingDeepLinks,
        getPubkey = getPubkey,
        witnessEngine = witness,
        onCircleInvite = { invite, relays ->
            peerRelays.learn(invite.owner, relays)
            circlesUi.accept(invite)
        },
        // The pairing screen shows its own preview; the rider connects from there.
        onDeepLinkPairConfirmed = services.phoneLinkClient?.let { { preview -> phoneLink.showLink(preview.uri) } },
        initialChallenges = challenges.listChallenges(),
    )
    val settings: SettingsController = SettingsController(
        store = store,
        vaultStorage = vault,
        identityManager = identity,
        connectorVault = connectorVault,
        sharingController = sharing,
        backgroundSettingsStore = backgroundSettings,
        localeController = localeController,
        riderId = riderId,
        availableRiders = availableRiders,
        garminSyncAction = { runCatching { syncGarmin() } },
        garminHistoryAction = { range -> runCatching { getGarminHistory(range) } },
        intervalsSyncAction = { runCatching { syncIntervals() } },
        actionScope = scope,
        aiGrantStore = services.aiGrantStore,
        onThemeChanged = onThemeChanged,
        onPowerMatchChanged = { enabled -> ride.dispatch(RideIntent.SetPowerMatchEnabled(enabled)) },
        onRideBehaviourChanged = { applyRideBehaviour(it) },
        onProfileChanged = { ride.applyAthlete(ftp = it.ftp, weightKg = it.weightKg, wprime = it.wprime) },
    )

    /** Who sees what (You > Privacy): reads and writes the rider's persisted share settings. */
    val privacy: PrivacyMatrixController = PrivacyMatrixController(
        save = { next -> sharePosts.setSettings(next).also { settings.setShareSettingsSnapshot(it) } },
    )

    private val tts: TtsEngine? = hardware.tts

    /** Platform voices for the Voice Coach picker (empty where the platform has no TTS). */
    fun coachVoices(): List<CoachVoiceOption> =
        runCatching { tts?.voices().orEmpty().map { CoachVoiceOption(it.id, it.name.ifBlank { it.id }) } }.getOrDefault(emptyList())

    /** Speaks a sample line with the chosen voice and tone (Settings > Voice Coach > Preview). */
    fun previewCoachVoice(text: String, voiceId: String, tone: Int) {
        val engine = tts ?: return
        scope.launch { runCatching { engine.say(text, TtsSpeakOptions(priority = TtsPriority.HIGH, voice = voiceId, tone = tone)) } }
    }

    /** Pushes the saved Voice Coach / auto-pause choices into the ride (at start-up and on every change). */
    fun applyRideBehaviour(b: RideBehaviourState) {
        ride.applyRideBehaviour(chattiness = b.voiceCoachChattiness, tone = b.voiceCoachTone, voiceId = b.voiceId, autoPause = b.autoPauseMode)
        ride.applyRouteAndFuel(partnerMode = b.partnerMode, partnerSpeedKmh = b.partnerSpeedKmh, fuelReminderMin = b.fuelReminderMin)
    }

    /** Re-reads persisted share settings into the Privacy editor and Settings (after the vault opens). */
    fun refreshShareSettings() {
        val current = sharePosts.getSettings()
        privacy.reload(current)
        settings.setShareSettingsSnapshot(current)
    }

    /**
     * Opens the rider's vault with the platform sealers. A first launch creates the identity
     * (sealed, written plaintext-first for crash safety); with no sealer it stays absent.
     */
    suspend fun open() {
        runCatching { identity.unlockIdentity(sealers) }
        scope.launch { runCatching { recalcFiles() } }
        phoneLink.reload()
        phoneLink.wake()
        phoneConnection?.start()
    }

    @OptIn(ExperimentalTime::class)
    fun todayIso(): String = Instant.fromEpochMilliseconds(nowMs()).toLocalDateTime(timeZone).date.toString()

    @OptIn(ExperimentalTime::class)
    fun dayOf(ms: Long): String = Instant.fromEpochMilliseconds(ms).toLocalDateTime(timeZone).date.toString()

    @OptIn(ExperimentalTime::class)
    private fun dayOffsetIso(days: Int): String =
        Instant.fromEpochMilliseconds(nowMs() + days * 86_400_000L).toLocalDateTime(timeZone).date.toString()

    /** The thresholds the rider had on a day. */
    internal suspend fun thresholdsOn(day: String): ThresholdValues {
        thresholds.update(repo.ownSummaries(), ftp)
        return thresholds.byDay(ftp)(day)
    }

    /** The rider's FTP and weight on a day, which activity files are read with. */
    private suspend fun profileByDay(): (String) -> FileSummary.Profile {
        thresholds.update(repo.ownSummaries(), ftp)
        val on = thresholds.byDay(ftp)
        val weight = weightKg
        return { day -> FileSummary.Profile(on(day).ftp, weight) }
    }

    /** Activity files that are here but were read with older maths, or without a run's figures, are read again. */
    private suspend fun recalcFiles() {
        activityFiles.recalc(profileByDay(), onBatch = ::refreshAfterSync)
    }

    private suspend fun garminSync(manual: Boolean = true): GarminSyncResult = garminLock.withLock {
        val from = garmin.syncFrom(todayIso())
        val recent = garmin.sync(riderId, fromDay = from.activities, toDay = todayIso(), fetchFitFiles = false, healthFromDay = from.health)
        garmin.noteSyncedFrom(from.activities, from.health)
        // Older history the rider asked for (Settings > Connectors > Get history) continues a step per sync.
        val older = garmin.backfillHistory(riderId, defaultOldest = from.activities, manual = manual)
        // What came in shows at once; the files can take a while the first time.
        refreshAfterSync()
        garmin.profileOn = profileByDay()
        val files = garmin.downloadMissingFiles(if (manual) Int.MAX_VALUE else GarminConnector.FILES_BACKGROUND, onBatch = ::refreshAfterSync)
        recent.copy(
            activitiesImported = recent.activitiesImported + older.activitiesImported,
            wellnessDaysSaved = recent.wellnessDaysSaved + older.wellnessDaysSaved,
            fitFilesImported = files.stored,
            fitFilesMissing = files.missing,
            fitProblem = files.problem,
        )
    }

    /** Settings > Connectors > Get history: how far back, then a sync that starts on it. */
    private suspend fun getGarminHistory(range: String): String {
        garmin.setHistory(range, todayIso())
        return syncGarmin()
    }

    private suspend fun intervalsSync(manual: Boolean = true): IntervalsSyncResult = intervalsLock.withLock {
        val from = intervals.syncFrom(todayIso())
        val recent = intervals.sync(
            rider = riderId,
            oldestDay = from.activities,
            newestDay = todayIso(),
            syncPlan = store.kvGet(SettingsController.INTERVALS_TWO_WAY_KV_KEY)?.toBooleanStrictOrNull() ?: true,
            fetchFitFiles = false,
            wellnessOldestDay = from.health,
        )
        intervals.noteBackfilled()
        refreshAfterSync()
        intervals.profileOn = profileByDay()
        val files = intervals.downloadMissingFiles(if (manual) Int.MAX_VALUE else GarminConnector.FILES_BACKGROUND, onBatch = ::refreshAfterSync)
        recent.copy(fitFilesImported = files.stored, fitFilesMissing = files.missing, fitProblem = files.problem)
    }

    private suspend fun syncGarmin(): String = garminSync().let { r ->
        refreshAfterSync()
        "Garmin: ${r.activitiesImported} imported, ${r.fitFilesImported} files, ${r.wellnessDaysSaved} wellness days" +
            if (r.fitFilesMissing > 0) ". ${r.fitFilesMissing} without a .fit file (no map or charts): ${r.fitProblem}" else ""
    }

    private suspend fun syncIntervals(): String = intervalsSync().let { r ->
        refreshAfterSync()
        "intervals.icu: ${r.activitiesImported} imported, ${r.fitFilesImported} files, ${r.wellnessDaysSaved} wellness days" +
            if (r.fitFilesMissing > 0) ". ${r.fitFilesMissing} without a .fit file (no map or charts): ${r.fitProblem}" else ""
    }

    /** A ride recorded here: the bike picked for it, the plan entry it did, and everything that counts it. */
    private suspend fun rideSaved(rideId: String) {
        val summary = repo.ownSummaries().firstOrNull { it.id == rideId } ?: return
        runCatching { gear.onRideSaved(rideId, isRun = RunAnalysis.isRunSport(summary.sport)) }
        runCatching {
            Plan.matchRide(summary, repo.planEntries())?.let { repo.savePlanEntry(it.copy(rideId = rideId, updatedAt = nowMs(), dirty = true)) }
        }
        refreshAfterSync()
    }

    /** Synced rides, wellness and plan entries only reach Feed, Plan and Progress once they reload. */
    private suspend fun refreshAfterSync() {
        runCatching { feed.refresh() }
        runCatching { plan.refresh() }
        runCatching { progress.refresh() }
    }

    /** Background "sync" job: each connected service syncs on its own; one failing never blocks the other. */
    suspend fun syncConnectors(): Int {
        var firstError: Throwable? = null
        var imported = 0
        if (garmin.status().connected && !garminLock.isLocked) runCatching { imported += garminSync(manual = false).activitiesImported }.onFailure { firstError = firstError ?: it }
        if (intervals.status().connected && !intervalsLock.isLocked) runCatching { imported += intervalsSync(manual = false).activitiesImported }.onFailure { firstError = firstError ?: it }
        if (imported > 0) refreshAfterSync()
        firstError?.let { throw it }
        return imported
    }

    /** The rider's data for the plan / challenges / reminder / notify jobs. */
    private inner class RiderJobsData : NotifyingJobsData {
        override suspend fun summaries(): List<RideSummary> = repo.ownSummaries() + repo.externalRides()
        override suspend fun planEntries(): List<PlanEntry> = repo.planEntries()

        override suspend fun linkRide(entry: PlanEntry, rideId: String) {
            repo.savePlanEntry(entry.copy(rideId = rideId, updatedAt = nowMs(), dirty = true))
        }

        override fun challenges(): List<ChallengeInfo> = challenges.listChallenges().map { c ->
            val block = c.spec?.block
            ChallengeInfo(
                coordinate = c.coordinate,
                title = c.rules.title,
                hasBests = c.version == 2 && (block is BlockSpec.Segment || block is BlockSpec.BestEffort),
                lowerIsBetter = block is BlockSpec.Segment || (block is BlockSpec.BestEffort && block.metric == "run_distance_s"),
                endsOn = (c.spec?.window as? DateWindow.Dates)?.to,
            )
        }

        override fun ftp(): Double = ftp

        /** Grades the held per-ride challenges over the recent rides that have their .fit here. */
        override suspend fun gradeChallenges(): ChallengeGrading {
            val held = challenges.listChallenges().filter { c ->
                val kind = c.spec?.block?.kind
                c.spec == null || kind == "segment" || kind == "best_effort" || kind == "workout"
            }
            if (held.isEmpty()) return ChallengeGrading()
            val since = dayOffsetIso(-GRADE_WINDOW_DAYS)
            val rides = repo.ownSummaries().filter { !it.hidden && it.day >= since }
                .sortedByDescending { it.start }
                .take(GRADE_MAX_RIDES)
                .mapNotNull { s -> store.getActivityFitBlob(s.id)?.let { s.id to it } }
            val athlete = GradeAthlete(ftp = ftp, weight = weightKg)
            val best = HashMap<String, Double?>()
            val medals = HashMap<String, String>()
            for ((id, bytes) in rides) {
                val input = runCatching { gradeInputOf(bytes, id) }.getOrNull() ?: continue
                for (c in held) {
                    val (medal, value) = runCatching {
                        val spec = c.spec
                        if (spec != null) {
                            ChallengeGraderAdapters.gradeRideV2(input, bytes, c.rules.sport, spec, athlete).let { it.medal to it.value }
                        } else {
                            ChallengeGraderAdapters.gradeRideV1(input, bytes, c.rules, athlete).let { g ->
                                (if (g.pass) g.proof.medal else null) to null
                            }
                        }
                    }.getOrNull() ?: continue
                    val lower = c.spec?.block.let { it is BlockSpec.Segment || (it is BlockSpec.BestEffort && it.metric == "run_distance_s") }
                    if (value != null && value.isFinite()) {
                        val cur = best[c.coordinate]
                        if (cur == null || (if (lower) value < cur else value > cur)) best[c.coordinate] = value
                    }
                    if (medal != null && MEDAL_ORDER.indexOf(medal) > MEDAL_ORDER.indexOf(medals[c.coordinate])) medals[c.coordinate] = medal
                }
            }
            val ledger = notifyStore.state().let { st ->
                (st["challengeMedals"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
            }
            val newly = medals.map { (coord, medal) -> EarnedMedal(coord, medal) }.filter { "${it.coordinate}:${it.medal}" !in ledger }
            if (newly.isNotEmpty()) {
                notifyStore.setState(
                    mapOf("challengeMedals" to JsonArray((ledger + newly.map { "${it.coordinate}:${it.medal}" }).map(::JsonPrimitive))),
                )
            }
            return ChallengeGrading(newlyEarned = newly, progress = best)
        }
    }

    /** Runs the rider's background jobs (WorkManager on Android, coroutine timer on Desktop). */
    suspend fun runBackground(reason: String): BgRunResult = backgroundJobs.run(reason)

    private suspend fun loadRideById(rideId: String): Pair<ByteArray, GradeRideInput>? {
        val bytes = store.getActivityFitBlob(rideId) ?: return null
        return bytes to gradeInputOf(bytes, rideId)
    }

    private suspend fun loadRideBySha(sha256: String): Pair<ByteArray, GradeRideInput>? {
        val want = sha256.lowercase()
        for (rec in store.getAll(DaftStore.STORE_ACTIVITY)) {
            val id = (rec["id"] as? kotlinx.serialization.json.JsonPrimitive)?.content ?: continue
            val bytes = store.getActivityFitBlob(id) ?: continue
            if (fit.daft.protocol.crypto.ByteEncoding.bytesToHex(CryptoPrimitives.sha256(bytes)) == want) {
                return bytes to gradeInputOf(bytes, id)
            }
        }
        return null
    }

    private fun gradeInputOf(bytes: ByteArray, id: String): GradeRideInput {
        val ride = FitRecords.readRide(bytes)
        return GradeRideInput(
            startMs = ride.start ?: 0L,
            sport = ride.sport,
            subSport = ride.subSport,
            ftp = ride.ftp,
            samples = ride.samples.mapIndexed { t, s ->
                GradeSample(
                    t = t.toDouble(),
                    power = s.power,
                    heartRate = s.heartRate,
                    cadence = s.cadence,
                    speed = s.speed,
                    distance = s.distance,
                    altitude = s.altitude,
                    lat = s.lat,
                    lon = s.lon,
                )
            },
            pauses = ride.pauses.map { GradePause(it.start.toDouble(), it.end.toDouble()) },
            workoutIntervalDurations = ride.workout?.intervals?.map { (it.duration ?: 0.0).toInt() },
            source = "daft",
            id = id,
        )
    }

    /** Ends this rider graph: stops the beacon, cancels jobs, and closes the rider database. */
    fun close() {
        runCatching { runBlocking { beaconBridge.onRideEnded() } }
        runCatching { ride.dispose() }
        runCatching { devices.dispose() }
        runCatching { phoneHost?.let { runBlocking { it.stop() } } }
        scope.cancel()
        dbManager.close(riderId)
    }

    init {
        rideDay.start()
        circlesUi.onMentions = { found -> circleNews.mentioned(found, inView) { circlesUi.titleOf(it.post) } }
        scope.launch { loadShareRequests() }
    }

    companion object {
        /** The power W′bal drains above, when a 3 + 12 min test set it apart from the FTP. */
        const val WBAL_CP_KV_KEY: String = "daft.rider.wbalCp"
        /** Challenge grading looks at the own rides of these last days, newest first, at most [GRADE_MAX_RIDES]. */
        const val GRADE_WINDOW_DAYS: Int = 60
        const val GRADE_MAX_RIDES: Int = 30
        /** The web app's key for the same record; device-only, so it is never inside a backup. */
        const val BACKUP_NCRYPTSEC_KEY: String = "daftfit:backup:ncryptsec.v1"
        /** The web app's key for the port computers found this phone on. */
        const val PHONE_PORT_KEY: String = "daftfit:phone-port.v1"
        /** What this app syncs with a computer beyond rides, workouts, plan and ratings. */
        val PHONE_FEATURES: List<String> = listOf("shoes", "bikes", "notes", "share")
        /** The web app asks the circles for news this often while it is open. */
        private const val CIRCLES_EVERY_MS: Long = 5 * 60_000L
        /** RideController's key for the last chosen activity. */
        const val ACTIVITY_KIND_KV_KEY: String = "activityKind"
        private val MEDAL_ORDER: List<String?> = listOf(null, "bronze", "silver", "gold", "signature")
    }
}
