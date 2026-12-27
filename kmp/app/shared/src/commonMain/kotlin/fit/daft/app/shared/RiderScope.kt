package fit.daft.app.shared

import fit.daft.feature.training.plan.PlanIntent
import fit.daft.sync.identity.VaultStatus
import fit.daft.feature.training.progress.ProgressLayoutStore
import fit.daft.training.history.RiderModelStore
import fit.daft.training.history.RiderModel
import fit.daft.ui.designsystem.DaftPalette
import fit.daft.feature.social.ChallengesController
import fit.daft.sync.social.SignRequest
import fit.daft.sync.social.Witnessing
import kotlin.math.roundToInt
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
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import fit.daft.ui.designsystem.i18n.DaftStrings
import fit.daft.training.model.RideSummary
import fit.daft.training.model.PlanEntry
import fit.daft.sync.background.NotifyingJobsData
import fit.daft.sync.background.NotifyingJobs
import fit.daft.sync.background.NotifyStore
import fit.daft.sync.background.Notifier
import fit.daft.sync.background.EarnedMedal
import fit.daft.sync.background.ChallengeInfo
import fit.daft.sync.background.ChallengeGrading
import fit.daft.sync.background.BgJobContext
import fit.daft.protocol.DateWindow
import fit.daft.protocol.BlockSpec
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.MutableStateFlow
import fit.daft.connectors.ActivityFiles
import fit.daft.connectors.BrandConnector
import fit.daft.connectors.WeightRead
import fit.daft.connectors.HealthConnector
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
import fit.daft.feature.social.ProfilesController
import fit.daft.feature.social.SocialController
import fit.daft.feature.training.feed.FeedController
import fit.daft.feature.training.plan.PlanController
import fit.daft.feature.training.progress.ProgressController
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
import fit.daft.sync.relay.BlossomClient
import fit.daft.sync.relay.PeerRelays
import fit.daft.sync.relay.RelayClient
import fit.daft.sync.relay.ShareOutbox
import fit.daft.sync.relay.SharingController
import fit.daft.sync.social.ChallengesManager
import fit.daft.sync.social.ClubsManager
import fit.daft.sync.social.FollowsManager
import fit.daft.sync.social.RiderCards
import fit.daft.sync.social.RiderFigures
import fit.daft.sync.social.ShareCirclesManager
import fit.daft.sync.social.SharePosts
import fit.daft.training.fit.FileSummary
import fit.daft.training.history.RiderThresholds
import fit.daft.ui.designsystem.DaftThemeMode
import fit.daft.ui.designsystem.i18n.DaftLocaleController
import fit.daft.ui.designsystem.i18n.LocalizedPhraseProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.job
import kotlinx.coroutines.withTimeoutOrNull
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
    private val hardware: AppHardware,
    val localeController: DaftLocaleController,
    val pendingDeepLinks: PendingDeepLinkStore,
    availableRiders: List<String>,
    riderName: () -> String = { "Rider" },
    riderPhoto: () -> String? = { null },
    onThemeChanged: (DaftThemeMode, DaftPalette, Long) -> Unit,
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
        onWitness = { challenges.takeWitness(it) },
        onCoach = { from, msg -> cards.takeCoachNotice(from, msg) },
    )
    val follows: FollowsManager = FollowsManager(vault, sharing, getSecretKey, getPubkey, circles, peerRelays, nowMs)
    /** The figures that go to mutual followers and a coach, and those received. */
    val cards: RiderCards = RiderCards(
        sharing = sharing,
        storage = vault,
        circles = circles,
        getSecretKey = getSecretKey,
        getPubkey = getPubkey,
        getFollows = { FollowsManager.readFollows(vault).map { it.pubkey } },
        figures = {
            progress.history().let { RiderFigures.of(it.rides, it.plan, it.wellness, todayIso(), it.ftp, it.ftpSet, it.thresholdPace) }
        },
        nowMs = nowMs,
    )
    val clubs: ClubsManager = ClubsManager(
        storage = vault,
        sharing = sharing,
        getSecretKey = getSecretKey,
        getPubkey = getPubkey,
        getCircleLeaders = { circles.list().filter { it.isActive }.flatMap { c -> (c.admins.orEmpty() + c.owner).map { it to c.name } }.toMap() },
        nowMs = nowMs,
    )
    val challenges: ChallengesManager = ChallengesManager(
        storage = vault,
        sharing = sharing,
        clubs = clubs,
        getPubkey = getPubkey,
        getKnownPeers = { circles.peers() },
        assets = KvChallengeAssets(store, nowMs),
        nowMs = nowMs,
    )
    private val witnessing = Witnessing(circles, challenges, getPubkey, getSecretKey) { id, bytes ->
        runCatching { RiderChallengesHost.readRideFile(id, bytes) }.getOrNull()
    }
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
        StorePhoneDataSource(store, vault, { riderId }, riderRecords, { thresholds.current(ftp) }, nowMs, ::socialRecords)

    /** What paired computers change or ask on this phone. */
    val phoneWrites: PhoneWrites = PhoneWrites(
        store = store,
        records = riderRecords,
        riderId = riderId,
        isDeleted = phoneDataSource::isDeleted,
        onChange = { _, _ ->
            scope.launch {
                loadShareRequests()
                loadSignRequests()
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
        applyAthlete()
    }

    /** CP and W′ for W′bal, when a test or the model gave them (Progress, CP and W′). */
    private val riderModel = RiderModelStore(kvStore)

    private fun wbalWprime(): Double = riderModel.inUse()?.wprime
        ?: kvStore.getString(SettingsController.WPRIME_KV_KEY)?.toDoubleOrNull() ?: AnalyticsConstants.DEFAULT_WPRIME

    private fun applyAthlete() = ride.applyAthlete(ftp = ftp, weightKg = weightKg, wprime = wbalWprime(), cp = riderModel.inUse()?.cp)

    // --- Connectors ---
    private val http = services.httpClient()
    val wellness: WellnessStore = WellnessStore(store)
    val garmin: GarminConnector = GarminConnector(http, connectorVault, store, wellness, now = nowMs)
    val intervals: IntervalsConnector = IntervalsConnector(http, connectorVault, store, wellness, now = nowMs)
    private val brands = RiderBrands(
        brands = BrandConnector.all(http, connectorVault, store, wellness, nowMs),
        health = services.healthSource?.let { HealthConnector(it, connectorVault, store, wellness, nowMs, zone = { timeZone }) },
        riderId = riderId,
        today = { todayIso() },
        openBrowser = services::openExternalUri,
        profileByDay = { profileByDay() },
        refresh = { refreshAfterSync() },
        line = { service, r ->
            listOfNotNull(syncLine(service, r.activities, r.files.stored, r.healthDays, r.files.missing, r.files.problem), r.weight?.let(::weightLine)).joinToString(" ")
        },
    )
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
        getRiderAvatar = riderPhoto,
        riderId = riderId,
        connectorVault = connectorVault,
        nowMs = nowMs,
        intervalMs = {
            when (SettingsController.backupEvery(store)) {
                "off" -> null
                "daily" -> 24L * 3_600_000L
                else -> 7 * 24L * 3_600_000L
            }
        },
    )
    /** Per-rider notification switches, seen ledger and job state (rider-scoped vault keys). */
    val notifyStore: NotifyStore = NotifyStore(vault)
    private val notifySink = services.notificationSink()
    val notifier: Notifier = Notifier(
        store = notifyStore,
        sink = notifySink,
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
                profiles.sync()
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
        wprime = wbalWprime(),
        cp = riderModel.inUse()?.cp,
        onTestResult = { newFtp, cp, wprime ->
            newFtp?.let { kvStore.putString(SettingsController.FTP_KV_KEY, it.toString()) }
            if (cp != null && wprime != null) riderModel.set(riderModel.get().copy(mode = "ask", use = RiderModel.CpParams(cp, wprime)))
            scope.launch {
                settings.load()
                progress.refresh()
            }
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
    val progressLayout = ProgressLayoutStore(kvStore)
    val progress: ProgressController = ProgressController(
        scope = scope,
        repo = repo,
        kvStore = kvStore,
        todayProvider = ::todayIso,
        riderId = riderId,
        initialFtp = ftp,
        clockMs = nowMs,
        initialWeight = weightKg,
        onAthleteChanged = {
            applyAthlete()
            scope.launch { settings.load() }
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
            val (stored, problem) = fetchActivityFile(id)
            if (stored) refreshAfterSync()
            fit.daft.feature.analysis.RideFileResult(stored, problem)
        }
    }
    /** Gets one activity's file from the service it came from: whether it is here now, else why not. */
    internal suspend fun fetchActivityFile(id: String): Pair<Boolean, String?> {
        brands.fetchActivityFile(id)?.let { return it }
        val profile = profileByDay()
        garmin.profileOn = profile
        intervals.profileOn = profile
        return if (id.startsWith("icu-")) intervals.fetchActivityFile(id) else garmin.fetchActivityFile(id)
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
    /** Challenges, medals and organisers: what You, the circles and the activity page work with. */
    val challengesUi: ChallengesController = ChallengesController(
        scope = scope,
        challenges = challenges,
        clubs = clubs,
        ui = circlesUi,
        witnessing = witnessing,
        host = RiderChallengesHost(this),
        kv = vault,
        getPubkey = getPubkey,
        nowMs = nowMs,
    )

    /** Rider profiles, what others see, and coaching. */
    val profiles: ProfilesController = ProfilesController(cards, challenges, circlesUi)

    /** What a paired computer gets to see of them. */
    private fun socialRecords(collection: String): List<Pair<String, JsonObject>> = when (collection) {
        "challenges" -> challenges.replicaRecords()
        "clubs" -> clubs.list().map { it.pubkey to JsonObject(mapOf("name" to JsonPrimitive(it.name))) }
        "circle-directory" -> circles.list().filter { it.isActive }.map { c ->
            c.id to JsonObject(mapOf("name" to JsonPrimitive(c.name), "canPostChallenges" to JsonPrimitive(circles.mayI(c.id, "challenges"))))
        }
        else -> emptyList()
    }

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
                    profiles.sync()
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

    private val _signRequests = MutableStateFlow<List<SignRequest>>(emptyList())

    /** What a paired computer asked this phone to sign; the rider answers each once. */
    val signRequests: StateFlow<List<SignRequest>> = _signRequests.asStateFlow()

    suspend fun loadSignRequests() {
        _signRequests.value = if (phoneHost == null) emptyList() else runCatching { phoneWrites.signRequests() }.getOrDefault(emptyList())
    }

    /** Answered once: the phone grades again from its own rides before it signs, and the computer can ask again. */
    fun answerSignRequest(r: SignRequest, yes: Boolean) {
        scope.launch {
            try {
                if (yes) challengesUi.sign(r)
            } finally {
                phoneWrites.dropSignRequest(r.id)
                loadSignRequests()
            }
        }
    }

    val social: SocialController = SocialController(
        pendingDeepLinks = pendingDeepLinks,
        getPubkey = getPubkey,
        onCircleInvite = { invite, relays ->
            peerRelays.learn(invite.owner, relays)
            circlesUi.accept(invite)
        },
        // The pairing screen shows its own preview; the rider connects from there.
        onDeepLinkPairConfirmed = services.phoneLinkClient?.let { { preview -> phoneLink.showLink(preview.uri) } },
        onChallengeLink = challengesUi::openLink,
    )
    val settings: SettingsController = SettingsController(
        store = store,
        vaultStorage = vault,
        identityManager = identity,
        connectorVault = connectorVault,
        backgroundSettingsStore = backgroundSettings,
        localeController = localeController,
        riderId = riderId,
        availableRiders = availableRiders,
        garminSyncAction = { runCatching { syncGarmin() } },
        garminHistoryAction = { range -> runCatching { getGarminHistory(range) } },
        intervalsSyncAction = { runCatching { syncIntervals() } },
        brandActions = brands,
        actionScope = scope,
        aiGrantStore = services.aiGrantStore,
        onThemeChanged = onThemeChanged,
        onPowerMatchChanged = { enabled -> ride.dispatch(RideIntent.SetPowerMatchEnabled(enabled)) },
        onRideBehaviourChanged = { applyRideBehaviour(it) },
        notifyPermission = { notifySink.permission() },
        askNotifyPermission = services::requestNotifications,
        onBackgroundChanged = services::backgroundSettingsChanged,
        runsWhenClosed = services.runsWhenClosed,
        nowMs = nowMs,
        onProfileChanged = {
            applyAthlete()
            // The library's loads and run times go by the new FTP and threshold pace.
            plan.dispatch(PlanIntent.Refresh)
        },
    )

    /** Who sees what (You > Privacy): reads and writes the rider's persisted share settings. */
    val privacy: PrivacyMatrixController = PrivacyMatrixController(
        save = sharePosts::setSettings,
        sharing = sharing,
        outbox = outbox,
        sharesPhoto = { sharesPhoto },
        onSharesPhoto = ::setSharesPhoto,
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
        ride.imperial = b.units == "imperial"
        ride.applyStartAndSpeed(autoStart = b.autoStart, autoPauseKmh = b.autoPauseKmh, sensorSpeed = b.speedFrom == "speed")
        hardware.sound?.volume = b.soundVolume
        ride.applyRouteAndFuel(partnerMode = b.partnerMode, partnerSpeedKmh = b.partnerSpeedKmh, fuelReminderMin = b.fuelReminderMin)
    }

    /** Re-reads persisted share settings into the Privacy editor (after the vault opens). */
    fun refreshShareSettings() {
        privacy.reload(sharePosts.getSettings())
    }

    /**
     * Opens the rider's vault with the platform sealers. A first launch creates the identity
     * (sealed, written plaintext-first for crash safety); with no sealer it stays absent.
     */
    private val _accountKey = MutableStateFlow(VaultStatus.UNLOCKING)
    /** Whether this device could open the rider's account key. */
    val accountKey: StateFlow<VaultStatus> = _accountKey.asStateFlow()

    /** Opens the account key with this device's secure storage; again when the rider has unlocked that. */
    suspend fun unlockAccount() {
        runCatching { identity.unlockIdentity(sealers) }
        _accountKey.value = identity.vaultStatus
    }

    suspend fun open() {
        unlockAccount()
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
        syncLine("Garmin", r.activitiesImported, r.fitFilesImported, r.wellnessDaysSaved, r.fitFilesMissing, r.fitProblem)
    }

    private suspend fun syncIntervals(): String = intervalsSync().let { r ->
        refreshAfterSync()
        syncLine("intervals.icu", r.activitiesImported, r.fitFilesImported, r.wellnessDaysSaved, r.fitFilesMissing, r.fitProblem)
    }

    private fun weightLine(w: WeightRead): String {
        val kg = w.kg
        return when {
            kg != null -> DaftStrings.t("kmp.sync.weight", mapOf("kg" to ((kg * 10).roundToInt() / 10.0)), localeController.locale)
            w.allowed -> DaftStrings.t("kmp.sync.noWeight", mapOf("day" to w.since), localeController.locale)
            else -> DaftStrings.t("kmp.sync.weightNotAllowed", locale = localeController.locale)
        }
    }

    private fun syncLine(service: String, rides: Int, files: Int, days: Int, missing: Int, why: String?): String = listOfNotNull(
        DaftStrings.t("kmp.sync.done", mapOf("service" to service, "rides" to rides, "files" to files, "days" to days), localeController.locale),
        if (missing > 0) DaftStrings.t("kmp.sync.noFile", mapOf("n" to missing, "why" to why.orEmpty()), localeController.locale) else null,
    ).joinToString(" ")

    /** A ride recorded here: the bike picked for it, the plan entry it did, and everything that counts it. */
    private suspend fun rideSaved(rideId: String) {
        val summary = repo.ownSummaries().firstOrNull { it.id == rideId } ?: return
        runCatching { devices.rideSaved(summary.duration) }
        runCatching { gear.onRideSaved(rideId, isRun = RunAnalysis.isRunSport(summary.sport)) }
        runCatching {
            Plan.matchRide(summary, repo.planEntries())?.let { repo.savePlanEntry(it.copy(rideId = rideId, updatedAt = nowMs(), dirty = true)) }
        }
        runCatching { ridesKept().takeIf { it > 0 }?.let { store.trimActivityBlobs(it) } }
        refreshAfterSync()
    }

    /** How many of the rides recorded here keep their file; 0 is all of them. */
    suspend fun ridesKept(): Int = store.kvGet(RIDES_KEPT_KV_KEY)?.toIntOrNull() ?: 0

    suspend fun keepRides(n: Int) {
        store.kvPut(RIDES_KEPT_KV_KEY, n.toString())
        if (n > 0) store.trimActivityBlobs(n)
    }

    /** Synced rides, wellness and plan entries only reach Feed, Plan and Progress once they reload. */
    private suspend fun refreshAfterSync() {
        runCatching { feed.refresh() }
        runCatching { plan.refresh() }
        runCatching { progress.refresh() }
        challengesUi.gradeSoon()
    }

    /** Background "sync" job: each connected service syncs on its own; one failing never blocks the other. */
    suspend fun syncConnectors(): Int {
        var firstError: Throwable? = null
        var imported = 0
        if (garmin.status().connected && !garminLock.isLocked) runCatching { imported += garminSync(manual = false).activitiesImported }.onFailure { firstError = firstError ?: it }
        if (intervals.status().connected && !intervalsLock.isLocked) runCatching { imported += intervalsSync(manual = false).activitiesImported }.onFailure { firstError = firstError ?: it }
        imported += brands.syncAll { firstError = firstError ?: it }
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

        override fun challenges(): List<ChallengeInfo> = challenges.definitions().map { c ->
            val spec = c.spec
            ChallengeInfo(
                coordinate = c.coordinate,
                title = c.rules.title,
                hasBests = spec?.block is BlockSpec.Segment || spec?.block is BlockSpec.BestEffort,
                lowerIsBetter = spec != null && ChallengesManager.lowerIsBetter(spec),
                // only what the rider joined is worth a reminder
                endsOn = (spec?.window as? DateWindow.Dates)?.to?.takeIf { challenges.isJoined(c.coordinate) },
            )
        }

        override fun ftp(): Double = ftp

        override suspend fun gradeChallenges(): ChallengeGrading {
            val progress = challengesUi.refreshProgress().mapValues { it.value.value }
            return ChallengeGrading(challengesUi.takeNewMedals().map { EarnedMedal(it.coordinate, it.medal) }, progress)
        }
    }

    /** Runs the rider's background jobs (WorkManager on Android, coroutine timer on Desktop). */
    suspend fun runBackground(reason: String): BgRunResult = backgroundJobs.run(reason)

    /** Ends this rider graph: stops the beacon, cancels jobs, and closes the rider database. */
    fun close() {
        runCatching { runBlocking { beaconBridge.onRideEnded() } }
        runCatching { ride.dispose() }
        runCatching { devices.dispose() }
        runCatching { phoneHost?.let { runBlocking { it.stop() } } }
        scope.cancelAndWait()
        dbManager.close(riderId)
    }

    init {
        val words = { key: String, params: Map<String, Any?> -> DaftStrings.t(key, params, localeController.locale) }
        ride.text = words
        val pace = { kvStore.getString(SettingsController.RUN_PACE_KV_KEY)?.toDoubleOrNull() }
        ride.thresholdPace = pace
        plan.thresholdPace = pace
        ride.onThresholdPace = { sec ->
            kvStore.putString(SettingsController.RUN_PACE_KV_KEY, sec.toString())
            scope.launch {
                settings.load()
                plan.refresh()
                progress.refresh()
            }
        }
        devices.text = words
        feed.text = words
        plan.text = words
        progress.text = words
        analysis.text = words
        rideDay.start()
        circlesUi.onMentions = { found -> circleNews.mentioned(found, inView) { circlesUi.titleOf(it.post) } }
        scope.launch {
            loadShareRequests()
            loadSignRequests()
        }
        challengesUi.gradeSoon()
    }

    companion object {
        const val RIDES_KEPT_KV_KEY: String = "daft.rides.kept"
        /** The web app's key for the same record; device-only, so it is never inside a backup. */
        const val BACKUP_NCRYPTSEC_KEY: String = "daftfit:backup:ncryptsec.v1"
        /** The web app's key for the port computers found this phone on. */
        const val PHONE_PORT_KEY: String = "daftfit:phone-port.v1"
        /** What this app syncs with a computer beyond rides, workouts, plan and ratings. */
        val PHONE_FEATURES: List<String> = listOf("shoes", "bikes", "notes", "share", "sign", "challenges", "studio-sign")
        /** The web app asks the circles for news this often while it is open. */
        private const val CIRCLES_EVERY_MS: Long = 5 * 60_000L
        /** RideController's key for the last chosen activity. */
        const val ACTIVITY_KIND_KV_KEY: String = "activityKind"
    }
}

/** Longest wait for work that doesn't stop when it is cancelled, or needs the thread that is closing. */
private const val CLOSE_WAIT_MS = 2_000L

/** Cancels everything in the scope and waits for it: closing a database that is still being read crashes the app. */
internal fun CoroutineScope.cancelAndWait() {
    val job = coroutineContext.job
    job.cancel()
    runBlocking { withTimeoutOrNull(CLOSE_WAIT_MS) { job.join() } }
}
