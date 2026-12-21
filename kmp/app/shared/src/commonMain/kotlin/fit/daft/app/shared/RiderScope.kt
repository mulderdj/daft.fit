package fit.daft.app.shared

import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.MutableStateFlow
import fit.daft.connectors.GarminConnector
import fit.daft.connectors.IntervalsConnector
import fit.daft.connectors.WellnessStore
import fit.daft.feature.analysis.AnalysisController
import fit.daft.feature.devices.DevicesController
import fit.daft.feature.ride.RideController
import fit.daft.feature.ride.RideIntent
import fit.daft.feature.ride.layout.RideLayoutStore
import fit.daft.feature.settings.SettingsController
import fit.daft.feature.social.SocialController
import fit.daft.feature.social.SocialIntent
import fit.daft.protocol.CertificatePin
import fit.daft.protocol.PairingV2
import fit.daft.protocol.RideToShare
import fit.daft.sync.deeplink.DeepLinkPreview
import fit.daft.protocol.SampleToShare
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
import fit.daft.sync.phonelink.PhoneLayer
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
import fit.daft.training.fit.FitRecords
import fit.daft.ui.designsystem.DaftThemeMode
import fit.daft.ui.designsystem.i18n.DaftLocaleController
import fit.daft.ui.designsystem.i18n.LocalizedPhraseProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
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

    // --- Relays / sharing ---
    val outbox: ShareOutbox = ShareOutbox(database.syncOutboxDao(), clockMs = nowMs)
    val sharing: SharingController = SharingController(storage = vault, outbox = outbox, getSecretKey = getSecretKey)
    val relayClient: RelayClient get() = sharing.relayClient
    val blossomClient: BlossomClient get() = sharing.blossomClient
    val peerRelays: PeerRelays = PeerRelays(storage = vault, sharing = sharing, nowMs = nowMs).also { sharing.setPeerRelays(it) }
    val sharePosts: SharePosts = SharePosts(sharing = sharing, storage = vault)
    val circles: ShareCirclesManager = ShareCirclesManager(
        sharing = sharing,
        getSecretKey = getSecretKey,
        getPubkey = getPubkey,
        getSettings = { sharePosts.getSettings() },
    )
    val follows: FollowsManager = FollowsManager(vault, sharing, getSecretKey, getPubkey)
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
        nowMs = nowMs,
    )
    val beaconBridge: AppRideBeaconBridge = AppRideBeaconBridge(liveBeacon, circles)

    // --- Phone link (both sides) ---
    val phoneGrants: PhoneGrantStore = PhoneGrantStore(vault, nowMs)
    val pairedPhones: PairedPhoneStore = PairedPhoneStore(vault)
    val deviceKeys: DeviceKeyStore = DeviceKeyStore(keyVault)
    val replicaStore: PhoneReplicaStore = PhoneReplicaStore(replicaManager, nowMs)
    val phoneQueue: PhoneQueue = PhoneQueue(vault, replicaStore, nowMs = nowMs)
    val phoneLayer: PhoneLayer = PhoneLayer(
        phoneId = { pairedPhones.list().firstOrNull()?.rider },
        replica = replicaStore,
        queue = phoneQueue,
        scopes = { pairedPhones.list().firstOrNull()?.scopes ?: listOf("read") },
    )
    val phoneDataSource: StorePhoneDataSource = StorePhoneDataSource(store, vault, { riderId }, nowMs)
    val phoneHost: PhoneHost? = services.phoneLinkServerFactory?.let { factory ->
        PhoneHost(
            link = factory(),
            riderPubkey = { identity.publicKey() },
            source = phoneDataSource,
            grants = phoneGrants,
        )
    }
    val signRequestProcessorFactory: (approveDecision: () -> Boolean) -> SignRequestProcessor = { approve ->
        SignRequestProcessor(
            loadLocalRide = { rideId -> loadRideById(rideId) },
            challengeLookup = { challenges.getChallenge(it) },
            confirmWithUser = { approve() },
        )
    }

    // --- Connectors ---
    private val http = services.httpClient()
    val wellness: WellnessStore = WellnessStore(store)
    val garmin: GarminConnector = GarminConnector(http, connectorVault, store, wellness, now = nowMs)
    val intervals: IntervalsConnector = IntervalsConnector(http, connectorVault, store, wellness, now = nowMs)

    // --- Background work ---
    /**
     * Session-only passphrase for scheduled backups. It lives in memory only, is never written to kv
     * or logged, and is gone when the app closes; scheduled runs skip ("no passphrase") until it is set.
     */
    private var backupPassphrase: String? = null
    private val _autoBackupPassphraseSet = MutableStateFlow(false)
    val autoBackupPassphraseSet: StateFlow<Boolean> = _autoBackupPassphraseSet.asStateFlow()

    fun setAutoBackupPassphrase(passphrase: String?) {
        backupPassphrase = passphrase?.takeIf { it.isNotEmpty() }
        _autoBackupPassphraseSet.value = backupPassphrase != null
    }
    val backgroundSettings: BackgroundSettingsStore = BackgroundSettingsStore(vault)
    val scheduledBackup: ScheduledBackupCoordinator = ScheduledBackupCoordinator(
        // Backup collection applies the `rider:<id>:` prefix itself, so it gets the app-level storage.
        localKv = services.vaultStorage,
        store = store,
        folder = services.backupFolder(),
        getSecretKey = getSecretKey,
        getPassphrase = { backupPassphrase },
        riderId = riderId,
        connectorVault = connectorVault,
        nowMs = nowMs,
    )
    val backgroundJobs: BackgroundJobRunner = BackgroundJobRunner(
        kv = vault,
        settingsStore = backgroundSettings,
        jobs = mapOf(
            "sync" to { syncConnectors() },
            "circles" to { sharing.flush() },
            "backup" to { scheduledBackup.runIfDue() },
        ),
        riderReady = { identity.publicKey() != null },
        clockMs = nowMs,
    )

    // --- Feature controllers ---
    val ftp: Double get() = runBlocking { store.kvGet(SettingsController.FTP_KV_KEY) }?.toDoubleOrNull() ?: 250.0
    val weightKg: Double get() = runBlocking { store.kvGet(SettingsController.WEIGHT_KV_KEY) }?.toDoubleOrNull() ?: 75.0

    val layoutStore: RideLayoutStore = RideLayoutStore(kvStore)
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
    val plan: PlanController = PlanController(scope, store, repo, ::todayIso, { ftp }, nowMs)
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
        },
    )
    val analysis: AnalysisController = AnalysisController(store, kvStore, timeZone)
    val social: SocialController = SocialController(
        circlesManager = circles,
        followsManager = follows,
        clubsManager = clubs,
        pendingDeepLinks = pendingDeepLinks,
        getShareSettings = { sharePosts.getSettings() },
        getPubkey = getPubkey,
        witnessEngine = witness,
        peerRelayLookup = { pk -> peerRelays.relaysFor(pk) },
        // Pairing runs only after the rider confirms the preview, and only where a pinned client exists.
        onDeepLinkPairConfirmed = services.phoneLinkClient?.let { { preview -> pairWithPhone(preview) } },
        initialChallenges = challenges.listChallenges(),
    )
    val settings: SettingsController = SettingsController(
        store = store,
        vaultStorage = vault,
        identityManager = identity,
        connectorVault = connectorVault,
        sharingController = sharing,
        backgroundSettingsStore = backgroundSettings,
        replicaManager = replicaManager,
        localeController = localeController,
        riderId = riderId,
        availableRiders = availableRiders,
        phoneGrantStore = phoneGrants,
        signRequestProcessorFactory = signRequestProcessorFactory,
        garminSyncAction = { runCatching { syncGarmin() } },
        intervalsSyncAction = { runCatching { syncIntervals() } },
        aiGrantStore = services.aiGrantStore,
        onThemeChanged = onThemeChanged,
        onPowerMatchChanged = { enabled -> ride.dispatch(RideIntent.SetPowerMatchEnabled(enabled)) },
    )

    /**
     * Opens the rider's vault with the platform sealers. A first launch creates the identity
     * (sealed, written plaintext-first for crash safety); with no sealer it stays absent.
     */
    suspend fun open() {
        runCatching { identity.unlockIdentity(sealers) }
    }

    /** Stages a privacy-redacted share preview of [rideId] for the selected circle; the rider still confirms. */
    suspend fun prepareRideShare(rideId: String): Boolean {
        val bytes = store.getActivityFitBlob(rideId) ?: return false
        val circleId = social.state.value.selectedCircleId ?: circles.list().firstOrNull()?.id ?: return false
        val decoded = FitRecords.readRide(bytes)
        val samples = decoded.samples.mapIndexed { t, s ->
            SampleToShare(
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
        }
        val powers = decoded.samples.mapNotNull { it.power }
        val hrs = decoded.samples.mapNotNull { it.heartRate }
        val ride = RideToShare(
            sport = decoded.sport,
            startMs = (decoded.start ?: 0L).toDouble(),
            durationS = decoded.samples.size.toDouble(),
            distanceM = decoded.distance,
            avgPowerW = powers.takeIf { it.isNotEmpty() }?.average(),
            avgHrBpm = hrs.takeIf { it.isNotEmpty() }?.average(),
            maxHrBpm = hrs.maxOrNull(),
        )
        social.handle(SocialIntent.PrepareCircleSharePreview(circleId, ride, samples))
        return true
    }

    /** Computer side of `pairing-v2`: pinned WSS to the phone, then the code-confirmed handshake. */
    suspend fun pairWithPhone(preview: DeepLinkPreview.Pair) {
        val connect = services.phoneLinkClient ?: return
        val link = PairingV2.parsePairingLinkV2(preview.uri, nowMs() / 1000L)
        val transport = connect(CertificatePin(link.hosts, link.port, link.fingerprint))
        fit.daft.sync.phonelink.pairWithPhone(
            uri = preview.uri,
            deviceKeys = deviceKeys,
            deviceName = services.deviceName,
            transport = transport,
            phones = pairedPhones,
            replica = replicaStore,
            nowS = nowMs() / 1000L,
        )
    }

    @OptIn(ExperimentalTime::class)
    fun todayIso(): String = Instant.fromEpochMilliseconds(nowMs()).toLocalDateTime(timeZone).date.toString()

    @OptIn(ExperimentalTime::class)
    private fun dayOffsetIso(days: Int): String =
        Instant.fromEpochMilliseconds(nowMs() + days * 86_400_000L).toLocalDateTime(timeZone).date.toString()

    private suspend fun syncGarmin(): String {
        val r = garmin.sync(rider = riderId, fromDay = dayOffsetIso(-SYNC_WINDOW_DAYS), toDay = todayIso(), ftp = ftp, weight = weightKg)
        return "Garmin: ${r.activitiesImported} imported, ${r.wellnessDaysSaved} wellness days"
    }

    private suspend fun syncIntervals(): String {
        val twoWay = store.kvGet(SettingsController.INTERVALS_TWO_WAY_KV_KEY)?.toBooleanStrictOrNull() ?: true
        val r = intervals.sync(rider = riderId, oldestDay = dayOffsetIso(-SYNC_WINDOW_DAYS), newestDay = todayIso(), syncPlan = twoWay)
        return "intervals.icu: ${r.activitiesImported} imported, ${r.wellnessDaysSaved} wellness days"
    }

    /** Background "sync" job: each connected service syncs on its own; one failing never blocks the other. */
    suspend fun syncConnectors() {
        var firstError: Throwable? = null
        if (garmin.status().connected) runCatching { syncGarmin() }.onFailure { firstError = firstError ?: it }
        if (intervals.status().connected) runCatching { syncIntervals() }.onFailure { firstError = firstError ?: it }
        firstError?.let { throw it }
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
        setAutoBackupPassphrase(null)
        runCatching { runBlocking { beaconBridge.onRideEnded() } }
        runCatching { ride.dispose() }
        runCatching { devices.dispose() }
        runCatching { phoneHost?.let { runBlocking { it.stop() } } }
        scope.cancel()
        dbManager.close(riderId)
    }

    companion object {
        const val SYNC_WINDOW_DAYS: Int = 14
    }
}
