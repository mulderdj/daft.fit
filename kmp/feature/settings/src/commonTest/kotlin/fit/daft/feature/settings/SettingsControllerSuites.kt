package fit.daft.feature.settings

import kotlinx.datetime.LocalDate
import fit.daft.storage.db.RoomKeyValueStore
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.Json
import fit.daft.training.model.RideSummary
import fit.daft.storage.db.RoomTrainingHistoryRepository
import fit.daft.sync.background.NotifyStore
import fit.daft.protocol.Challenge
import fit.daft.protocol.ChallengeRules
import fit.daft.protocol.Challenges
import fit.daft.protocol.Proof
import fit.daft.protocol.crypto.ByteEncoding
import fit.daft.protocol.crypto.CryptoPrimitives
import fit.daft.protocol.crypto.Nip01
import fit.daft.protocol.crypto.Nip49
import fit.daft.protocol.grading.GradeRideInput
import fit.daft.protocol.grading.GradeSample
import fit.daft.storage.db.DaftStore
import fit.daft.storage.db.ReplicaDatabaseManager
import fit.daft.storage.db.ReplicaRecordEntity
import fit.daft.storage.db.SyncOutboxDao
import fit.daft.storage.db.SyncOutboxEntity
import fit.daft.storage.vault.ConnectorVault
import fit.daft.storage.vault.InMemoryVaultKeyValue
import fit.daft.storage.vault.KeyVault
import fit.daft.storage.vault.PlatformSealer
import fit.daft.sync.background.BackgroundSettingsStore
import fit.daft.sync.identity.DaftIdentityManager
import fit.daft.sync.phonelink.PhoneGrantStore
import fit.daft.sync.phonelink.SignRequest
import fit.daft.sync.phonelink.SignRequestProcessor
import fit.daft.sync.relay.ShareOutbox
import fit.daft.sync.relay.SharingController
import fit.daft.ui.designsystem.i18n.DaftLocale
import fit.daft.ui.designsystem.i18n.DaftLocaleController
import fit.daft.ui.designsystem.i18n.DaftStrings
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first

/**
 * Shared Room-backed test suite for `:feature:settings` executed identically on
 * Desktop (`BundledSQLiteDriver`) and Android Robolectric (`AndroidSQLiteDriver`, SDK 35).
 */
@OptIn(ExperimentalEncodingApi::class)
object SettingsControllerSuites {

    private class FakeSealer : PlatformSealer {
        override val kind: String = "fake-os-keyring"
        override suspend fun isAvailable(): Boolean = true
        override suspend fun seal(plaintext: String): String {
            val raw = plaintext.encodeToByteArray()
            val xored = ByteArray(raw.size) { i -> (raw[i].toInt() xor 0x5A).toByte() }
            return "SEALED:" + Base64.encode(xored)
        }
        override suspend fun open(data: String): String {
            require(data.startsWith("SEALED:")) { "Invalid sealed envelope" }
            val decoded = Base64.decode(data.removePrefix("SEALED:"))
            val plain = ByteArray(decoded.size) { i -> (decoded[i].toInt() xor 0x5A).toByte() }
            return plain.decodeToString()
        }
    }

    private class FakeSyncOutboxDao : SyncOutboxDao {
        private val rows = LinkedHashMap<String, SyncOutboxEntity>()
        override suspend fun getAll(): List<SyncOutboxEntity> = rows.values.toList()
        override suspend fun due(nowMs: Long): List<SyncOutboxEntity> = rows.values.filter { it.nextAttemptAt <= nowMs }
        override suspend fun put(entity: SyncOutboxEntity) { rows[entity.id] = entity }
        override suspend fun deleteById(id: String) { rows.remove(id) }
        override suspend fun clear() { rows.clear() }
    }

    private class Harness(
        val store: DaftStore,
        val replicaManager: ReplicaDatabaseManager,
        val kvStorage: InMemoryVaultKeyValue = InMemoryVaultKeyValue(),
        val sealer: FakeSealer = FakeSealer(),
        val localeController: DaftLocaleController = DaftLocaleController(),
        val aiGrantStore: AiAccessGrantStore? = null,
        val initialPairedPhones: List<PairedPhoneItem> = emptyList(),
        val signRequestProcessorFactory: ((() -> Boolean) -> SignRequestProcessor)? = null,
        val regradeSignRequest: (suspend (SignRequest) -> Result<Proof>)? = null,
    ) {
        val keyVault = KeyVault(
            base = kvStorage,
            isSecret = { k -> k == DaftIdentityManager.STORAGE_KEY_IDENTITY || k.endsWith(":${DaftIdentityManager.STORAGE_KEY_IDENTITY}") },
            initialSealers = listOf(sealer),
            clockMs = { 1_766_000_000_000L },
        )
        val identityManager = DaftIdentityManager(
            vault = keyVault,
            maxLogN = { 16 },
        )
        val connectorVault = ConnectorVault(
            storage = kvStorage,
            initialSealers = listOf(sealer),
        )
        val sharing = SharingController(
            storage = kvStorage,
            outbox = ShareOutbox(FakeSyncOutboxDao()),
            getSecretKey = { identityManager.ensureIdentity().secretKey },
        )
        val bgStore = BackgroundSettingsStore(kvStorage)
        val phoneGrants = PhoneGrantStore(kvStorage)

        fun createController(
            garminSyncAction: (suspend () -> Result<String>)? = null,
            actionScope: kotlinx.coroutines.CoroutineScope? = null,
            onPowerMatchChanged: ((Boolean) -> Unit)? = null,
            onRideBehaviourChanged: ((RideBehaviourState) -> Unit)? = null,
        ): SettingsController = SettingsController(
            store = store,
            vaultStorage = kvStorage,
            identityManager = identityManager,
            connectorVault = connectorVault,
            sharingController = sharing,
            backgroundSettingsStore = bgStore,
            replicaManager = replicaManager,
            localeController = localeController,
            phoneGrantStore = phoneGrants,
            signRequestProcessorFactory = signRequestProcessorFactory,
            regradeSignRequest = regradeSignRequest,
            aiGrantStore = aiGrantStore,
            initialPairedPhones = initialPairedPhones,
            exportLogN = Nip49.MIN_LOG_N,
            garminSyncAction = garminSyncAction,
            actionScope = actionScope,
            onPowerMatchChanged = onPowerMatchChanged,
            onRideBehaviourChanged = onRideBehaviourChanged,
        )
    }

    /**
     * Voice Coach settings: every control writes its kv key, is clamped/normalized, and reaches the ride
     * through onRideBehaviourChanged. Power Match has one switch (Devices): saving voice or units from
     * Settings never rewrites the Power Match key or fires its callback.
     */
    suspend fun runVoiceCoachAndPowerMatchLinkTest(
        store: DaftStore,
        replicaManager: ReplicaDatabaseManager,
    ) {
        val pushed = mutableListOf<RideBehaviourState>()
        val powerMatchCalls = mutableListOf<Boolean>()
        val ctrl = Harness(store, replicaManager).createController(
            onPowerMatchChanged = { powerMatchCalls += it },
            onRideBehaviourChanged = { pushed += it },
        )
        ctrl.load()
        val start = ctrl.state.value.rideBehaviour
        assertEquals("device", start.voiceEngine)
        assertEquals("", start.voiceId)

        // Devices turns Power Match off behind Settings' back.
        store.kvPut(SettingsController.POWER_MATCH_KV_KEY, "false")

        ctrl.handle(SettingsIntent.UpdateRideBehaviour(start.copy(voiceCoachTone = 5, voiceCoachChattiness = 3, voiceId = "voice-nl-1", autoPauseMode = "cadence")))
        val saved = ctrl.state.value.rideBehaviour
        assertEquals(5, saved.voiceCoachTone)
        assertEquals(3, saved.voiceCoachChattiness)
        assertEquals("device", saved.voiceEngine)
        assertEquals("voice-nl-1", saved.voiceId)
        assertEquals("cadence", saved.autoPauseMode)
        assertEquals("5", store.kvGet(SettingsController.VOICE_TONE_KV_KEY))
        assertEquals("3", store.kvGet(SettingsController.VOICE_CHAT_KV_KEY))
        assertEquals("device", store.kvGet(SettingsController.VOICE_ENGINE_KV_KEY))
        assertEquals("voice-nl-1", store.kvGet(SettingsController.VOICE_ID_KV_KEY))
        assertEquals("cadence", store.kvGet(SettingsController.AUTO_PAUSE_KV_KEY))
        assertEquals(saved, pushed.last())
        assertNull(ctrl.state.value.statusMessage, "chip changes must not raise a banner")

        // Single Power Match toggle: Settings didn't touch it.
        assertEquals("false", store.kvGet(SettingsController.POWER_MATCH_KV_KEY))
        assertTrue(powerMatchCalls.isEmpty())

        // Out-of-range and unknown values are normalized.
        ctrl.handle(SettingsIntent.UpdateRideBehaviour(saved.copy(voiceCoachTone = 9, voiceCoachChattiness = -1, voiceEngine = "robot", autoPauseMode = "bogus", units = "furlongs")))
        val norm = ctrl.state.value.rideBehaviour
        assertEquals(5, norm.voiceCoachTone)
        assertEquals(0, norm.voiceCoachChattiness)
        assertEquals("device", norm.voiceEngine)
        assertEquals("auto", norm.autoPauseMode)
        assertEquals("metric", norm.units)

        // Off is a valid auto-pause choice; reload reads everything back.
        ctrl.handle(SettingsIntent.UpdateRideBehaviour(norm.copy(autoPauseMode = "off", units = "imperial")))
        val h = Harness(store, replicaManager)
        val fresh = h.createController()
        fresh.load()
        assertEquals("off", fresh.state.value.rideBehaviour.autoPauseMode)
        assertEquals("imperial", fresh.state.value.rideBehaviour.units)
        // The notifications switch is the one the background jobs read; an off from before this fix counts.
        fresh.handle(SettingsIntent.SetNotificationsEnabled(false))
        assertEquals(false, NotifyStore(h.kvStorage).settings().on)
        fresh.handle(SettingsIntent.SetNotificationsEnabled(true))
        assertEquals(true, NotifyStore(h.kvStorage).settings().on)
        store.kvPut(SettingsController.NOTIFICATIONS_KV_KEY, "false")
        fresh.load()
        assertEquals(false, fresh.state.value.notificationsEnabled)
        assertNull(store.kvGet(SettingsController.NOTIFICATIONS_KV_KEY))

        assertEquals("voice-nl-1", fresh.state.value.rideBehaviour.voiceId)
        assertEquals(false, fresh.state.value.rideBehaviour.powerMatchEnabled)

        // Phone drill-in: picking a section opens it, back returns to the list.
        ctrl.handle(SettingsIntent.SelectSection(SettingsSection.RIDE))
        assertEquals(SettingsSection.RIDE, ctrl.state.value.activeSection)
        assertTrue(ctrl.state.value.compactSectionOpen)
        ctrl.handle(SettingsIntent.CloseSection)
        assertFalse(ctrl.state.value.compactSectionOpen)
    }

    /** Leaving Settings mid-sync (its composition scope cancelled) must not cancel or fail the sync. */
    suspend fun runSyncOutlivesScreenScopeTest(
        store: DaftStore,
        replicaManager: ReplicaDatabaseManager,
    ) {
        val release = kotlinx.coroutines.CompletableDeferred<Unit>()
        val started = kotlinx.coroutines.CompletableDeferred<Unit>()
        val riderScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob())
        val screenScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob())
        val ctrl = Harness(store, replicaManager).createController(
            garminSyncAction = { runCatching { started.complete(Unit); release.await(); "Imported 2 rides" } },
            actionScope = riderScope,
        )
        ctrl.dispatch(SettingsIntent.SyncGarminNow, screenScope)
        started.await()
        screenScope.cancel()
        release.complete(Unit)
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            kotlinx.coroutines.withTimeout(5_000) { ctrl.state.first { it.statusMessage == "Imported 2 rides" } }
        }
        assertNull(ctrl.state.value.errorMessage)
        assertNull(ctrl.state.value.garmin.lastError)
        riderScope.cancel()
    }

    /** Sync now with a key still typed in seals it first, shows Syncing while it runs, then the result. */
    suspend fun runSyncNowSavesTypedKeyFirstTest(
        store: DaftStore,
        replicaManager: ReplicaDatabaseManager,
    ) {
        val release = kotlinx.coroutines.CompletableDeferred<Unit>()
        val started = kotlinx.coroutines.CompletableDeferred<Unit>()
        val riderScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob())
        val ctrl = Harness(store, replicaManager).createController(
            garminSyncAction = { runCatching { started.complete(Unit); release.await(); "Garmin: 2 imported, 14 wellness days" } },
            actionScope = riderScope,
        )
        ctrl.dispatch(SettingsIntent.SaveGarminCredentials("garmin-key", thenSync = true), riderScope)
        started.await()
        assertTrue(ctrl.state.value.garmin.connected, "the typed key is sealed before the sync starts")
        assertTrue(ctrl.state.value.garmin.syncing)
        release.complete(Unit)
        // The sync runs on Dispatchers.Default: wait in real time, not the test's virtual time.
        val done = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            kotlinx.coroutines.withTimeout(5_000) { ctrl.state.first { !it.garmin.syncing && it.garmin.lastResult != null } }
        }
        assertEquals("Garmin: 2 imported, 14 wellness days", done.garmin.lastResult)
        assertNull(done.garmin.lastError)
        riderScope.cancel()
    }

    suspend fun runRecoverAccountAndQuarantineTest(
        store: DaftStore,
        replicaManager: ReplicaDatabaseManager,
    ) {
        val h = Harness(store, replicaManager)
        val first = h.identityManager.ensureIdentityAsync()
        val firstPubkey = first.pubkey
        first.wipe()

        // Seed a quarantined unopened vault record to verify banner detection
        h.kvStorage.setItem("${DaftIdentityManager.STORAGE_KEY_IDENTITY}.unopened.1700000000", "{\"v\":2}")

        val ctrl = h.createController()
        ctrl.load()
        assertEquals(firstPubkey, ctrl.state.value.pubkey)
        assertEquals(1, ctrl.state.value.quarantinedKeys.size)

        // Export NIP-49 -> shown transiently, cleared on dismiss, never in Room kv_store
        ctrl.handle(SettingsIntent.ExportNcryptsec("correct-horse"))
        val exported = assertNotNull(ctrl.state.value.exportedNcryptsec)
        assertTrue(exported.startsWith("ncryptsec1"))
        val kvDumpAfterExport = store.kvAll().values.joinToString("\n")
        assertFalse(kvDumpAfterExport.contains("ncryptsec1"))
        assertFalse(kvDumpAfterExport.contains("correct-horse"))
        ctrl.handle(SettingsIntent.DismissExportedKey)
        assertNull(ctrl.state.value.exportedNcryptsec)

        // Recover Account with a second key -> swaps identity & archives old to .replaced.<ts>
        val second = Nip01.generateIdentity()
        val secondNcryptsec = Nip49.encryptSecretKey(second.secretKey, "recover-pass", logN = Nip49.MIN_LOG_N)
        ctrl.handle(SettingsIntent.ConfirmRecoverAccount(secondNcryptsec, "recover-pass"))

        assertEquals(second.pubkey, ctrl.state.value.pubkey)
        assertNotEquals(firstPubkey, ctrl.state.value.pubkey)
        val replacedKeys = h.kvStorage.keys().filter { it.contains(".replaced.") }
        assertTrue(replacedKeys.isNotEmpty(), "Previous identity must be archived to .replaced.<ts>")
        assertEquals(replacedKeys.size, ctrl.state.value.replacedArchiveCount)
        second.secretKey.fill(0)
    }

    suspend fun runForgetPhoneDeletesReplicaOnlyTest(
        store: DaftStore,
        replicaManager: ReplicaDatabaseManager,
    ) {
        val phoneId = "phoneabc123"
        // Seed rider data in store.db
        store.put(
            DaftStore.STORE_RIDE_SUMMARIES,
            JsonObject(
                mapOf(
                    "id" to JsonPrimitive("rider_ride_1"),
                    "day" to JsonPrimitive("2026-12-20"),
                    "name" to JsonPrimitive("Keep Me Safe"),
                    "sport" to JsonPrimitive("cycling"),
                    "duration" to JsonPrimitive(3600.0),
                ),
            ),
        )
        store.kvPut("rider.sentinel", "must-stay-intact")

        // Populate replica_<phoneId>.db
        val replicaDb = replicaManager.open(phoneId)
        replicaDb.replicaDao().putRecord(
            ReplicaRecordEntity(scope = "rides", recordId = "rep_1", seq = 1L, deleted = false, payloadJson = "{}"),
        )
        assertTrue(replicaManager.exists(phoneId))

        val h = Harness(
            store = store,
            replicaManager = replicaManager,
            initialPairedPhones = listOf(PairedPhoneItem(phoneId = phoneId, name = "My Pixel")),
        )
        val ctrl = h.createController()
        ctrl.load()
        assertEquals(1, ctrl.state.value.pairedPhones.size)

        ctrl.handle(SettingsIntent.RequestForgetPhone(phoneId))
        assertEquals(phoneId, ctrl.state.value.confirmForgetPhoneId)
        ctrl.handle(SettingsIntent.ConfirmForgetPhone(phoneId))

        assertFalse(replicaManager.exists(phoneId), "replica_$phoneId.db must be deleted cleanly")
        assertTrue(ctrl.state.value.pairedPhones.isEmpty())
        assertNotNull(store.get(DaftStore.STORE_RIDE_SUMMARIES, "rider_ride_1"), "Rider ride_summaries must stay intact")
        assertEquals("must-stay-intact", store.kvGet("rider.sentinel"), "Rider kv_store must stay intact")
    }

    suspend fun runSignRequestRejectsTamperedClaimTest(
        store: DaftStore,
        replicaManager: ReplicaDatabaseManager,
    ) {
        val issuer = Nip01.generateIdentity()
        val rules = ChallengeRules(
            id = "fedcba9876543210",
            title = "60s Ride",
            tier = "bronze",
            sport = "cycling",
            minDurationS = 60,
        )
        val ev = Nip01.finalizeEvent(Challenges.buildChallengeTemplate(rules, CryptoPrimitives.currentEpochSeconds()), issuer.secretKey)
        val challenge = Challenge(issuer.pubkey, rules.id, "${Challenges.CHALLENGE_KIND}:${issuer.pubkey}:${rules.id}", rules, ev)
        val fitBytes = ByteArray(100) { 0x1A }
        val shaPrefix = ByteEncoding.bytesToHex(CryptoPrimitives.sha256(fitBytes)).take(12)

        val shortRide = GradeRideInput(startMs = 1000L, sport = "cycling", samples = List(15) { GradeSample(power = 180.0) })
        val goodRide = GradeRideInput(startMs = 1000L, sport = "cycling", samples = List(120) { GradeSample(power = 220.0) })

        val signedAwards = mutableListOf<Pair<String, Proof>>()

        val h = Harness(
            store = store,
            replicaManager = replicaManager,
            regradeSignRequest = { req ->
                if (req.rideId == "bad_ride") {
                    Result.failure(IllegalStateException("did-not-pass"))
                } else {
                    Result.success(
                        Proof(
                            medal = "bronze",
                            fitSha256Prefix = shaPrefix,
                            completedAt = "2026-12-20T12:00:00Z",
                            durationS = 120,
                            compliancePct = 95,
                            cardiacDriftPct = 2.0,
                            minWbalPct = 85,
                        ),
                    )
                }
            },
            signRequestProcessorFactory = { decide ->
                SignRequestProcessor(
                    loadLocalRide = { rideId ->
                        when (rideId) {
                            "bad_ride" -> fitBytes to shortRide
                            "good_ride" -> fitBytes to goodRide
                            else -> null
                        }
                    },
                    challengeLookup = { coord -> if (coord == challenge.coordinate) challenge else null },
                    confirmWithUser = { decide() },
                    signAward = { coord, proof -> signedAwards.add(coord to proof) },
                )
            },
        )
        val ctrl = h.createController()
        ctrl.load()

        // 1) Tampered failing claim -> flagged as mismatch AND rejected on approve
        val tamperedReq = SignRequest(
            id = "req_bad",
            type = "claim",
            rideId = "bad_ride",
            coordinate = challenge.coordinate,
            claimedProof = Proof(medal = "gold", fitSha256Prefix = shaPrefix, completedAt = "2026-12-20T12:00:00Z", durationS = 120, compliancePct = 100, cardiacDriftPct = 1.0, minWbalPct = 90),
        )
        ctrl.handle(SettingsIntent.EnqueueSignRequest(tamperedReq))
        val badItem = ctrl.state.value.pendingSignRequests.single()
        assertTrue(badItem.claimMismatch, "Tampered claim must flag claimMismatch")
        ctrl.handle(SettingsIntent.ApproveSignRequest("req_bad"))
        assertTrue(signedAwards.isEmpty(), "Tampered non-passing claim must NEVER be signed")

        // 2) Valid ride with explicit reject -> NOT signed
        val goodReq = SignRequest(id = "req_good_reject", type = "claim", rideId = "good_ride", coordinate = challenge.coordinate)
        ctrl.handle(SettingsIntent.EnqueueSignRequest(goodReq))
        ctrl.handle(SettingsIntent.RejectSignRequest("req_good_reject"))
        assertTrue(signedAwards.isEmpty())

        // 3) Valid ride with explicit approve -> signed with locally re-graded proof
        val goodApprove = SignRequest(id = "req_good_ok", type = "claim", rideId = "good_ride", coordinate = challenge.coordinate)
        ctrl.handle(SettingsIntent.EnqueueSignRequest(goodApprove))
        ctrl.handle(SettingsIntent.ApproveSignRequest("req_good_ok"))
        assertEquals(1, signedAwards.size)
        assertEquals(challenge.coordinate, signedAwards.single().first)
    }

    suspend fun runConnectorCredentialsNoPlaintextLeakTest(
        store: DaftStore,
        replicaManager: ReplicaDatabaseManager,
    ) {
        val h = Harness(store, replicaManager)
        val ctrl = h.createController()
        ctrl.load()

        val garminSecret = "GARMIN-SUPER-SECRET-TOKEN-99999"
        val intervalsSecret = "INTERVALS-SUPER-SECRET-KEY-88888"

        ctrl.handle(SettingsIntent.SaveGarminCredentials(garminSecret, expiresOn = "2027-01-01"))
        ctrl.handle(SettingsIntent.SaveIntervalsCredentials(intervalsSecret, athleteId = "i12345"))

        assertTrue(ctrl.state.value.garmin.connected)
        assertTrue(ctrl.state.value.intervals.connected)
        assertEquals("i12345", ctrl.state.value.intervals.athleteId)

        // Verify ConnectorVault holds them sealed and decrypts properly
        assertEquals(garminSecret, h.connectorVault.openCredentials("garmin")?.get("apiKey")?.jsonPrimitive?.content)
        assertEquals(intervalsSecret, h.connectorVault.openCredentials("intervals")?.get("apiKey")?.jsonPrimitive?.content)

        // Verify ZERO plaintext secrets leaked into Room kv_store
        val kvDump = store.kvAll().entries.joinToString("\n") { "${it.key}=${it.value}" }
        assertFalse(kvDump.contains(garminSecret), "Garmin API key must never enter Room kv_store")
        assertFalse(kvDump.contains(intervalsSecret), "intervals.icu API key must never enter Room kv_store")

        // Verify raw vault storage contains only sealed ciphertext, never plaintext
        val vaultDump = h.kvStorage.keys().mapNotNull { h.kvStorage.getItem(it) }.joinToString("\n")
        assertFalse(vaultDump.contains(garminSecret))
        assertFalse(vaultDump.contains(intervalsSecret))
    }

    suspend fun runAiGrantOneTimeRevealAndRevokeTest(
        store: DaftStore,
        replicaManager: ReplicaDatabaseManager,
        aiGrantStore: AiAccessGrantStore,
    ) {
        val h = Harness(store, replicaManager, aiGrantStore = aiGrantStore)
        val ctrl = h.createController()
        ctrl.load()
        assertTrue(ctrl.state.value.aiAccessAvailable)

        // Create grant -> full dft_... token revealed ONCE
        ctrl.handle(SettingsIntent.CreateAiGrant("Local Coach MCP", listOf("read", "notes")))
        val token = assertNotNull(ctrl.state.value.oneTimeAiToken)
        assertTrue(token.startsWith("dft_"), "Expected dft_ token prefix")
        assertEquals(1, ctrl.state.value.aiGrants.size)
        val grantId = ctrl.state.value.aiGrants.single().id

        // Dismiss clears token
        ctrl.handle(SettingsIntent.DismissOneTimeAiToken)
        assertNull(ctrl.state.value.oneTimeAiToken)

        // Reload fresh controller -> token is omitted while grant persists
        val reloaded = h.createController()
        reloaded.load()
        assertNull(reloaded.state.value.oneTimeAiToken)
        assertEquals(1, reloaded.state.value.aiGrants.size)

        // Revoke immediately removes grant
        reloaded.handle(SettingsIntent.RevokeAiGrant(grantId))
        assertTrue(reloaded.state.value.aiGrants.isEmpty())

        // Also confirm null store reports unavailable cleanly (Android behavior)
        val noAi = Harness(store, replicaManager, aiGrantStore = null).createController()
        noAi.load()
        assertFalse(noAi.state.value.aiAccessAvailable)
    }

    /** Map style, colours, keys and custom URL survive a reload, one key per provider. */
    suspend fun runMapSettingsPersistTest(
        store: DaftStore,
        replicaManager: ReplicaDatabaseManager,
    ) {
        val h = Harness(store, replicaManager)
        val ctrl = h.createController()
        ctrl.load()
        assertEquals(fit.daft.ui.maps.MapBasemapSettings(), ctrl.state.value.mapBasemap)
        var m = ctrl.state.value.mapBasemap.copy(style = fit.daft.ui.maps.MapStyleId.THUNDERFOREST, tone = fit.daft.ui.maps.MapTone.LIGHT)
        m = m.copy(keys = fit.daft.ui.maps.MapKeys.withKey(m.keys, fit.daft.ui.maps.MapStyleId.THUNDERFOREST, "tf-key"))
        m = m.copy(keys = fit.daft.ui.maps.MapKeys.withKey(m.keys, fit.daft.ui.maps.MapStyleId.MAPY, "mapy-key"), customUrl = "https://t.example/{z}/{x}/{y}.png")
        ctrl.handle(SettingsIntent.UpdateMapBasemap(m))

        val reloaded = h.createController()
        reloaded.load()
        val r = reloaded.state.value.mapBasemap
        assertEquals(m, r)
        assertEquals("tf-key", fit.daft.ui.maps.MapKeys.keyFor(r.keys, fit.daft.ui.maps.MapStyleId.THUNDERFOREST))
        assertEquals("mapy-key", fit.daft.ui.maps.MapKeys.keyFor(r.keys, fit.daft.ui.maps.MapStyleId.MAPY))
        assertEquals(r, SettingsController.loadMapBasemap(store))
    }

    suspend fun runGearCrudAndLocaleSwitchTest(
        store: DaftStore,
        replicaManager: ReplicaDatabaseManager,
    ) {
        val localeController = DaftLocaleController(DaftLocale.EN)
        val h = Harness(store, replicaManager, localeController = localeController)
        val ctrl = h.createController()
        ctrl.load()

        val repo = RoomTrainingHistoryRepository(store)
        val kv = RoomKeyValueStore(store)
        var now = 1_798_000_000_000L
        val gear = GearController(repo, kv, { "2026-12-23" }, { now++ })
        store.put(DaftStore.STORE_BIKES, Json.parseToJsonElement("""{"id":"old","name":"Old trainer bike","type":"trainer","isDefault":true}""").jsonObject)
        fun ride(id: String, day: String, km: Double, sport: String = "cycling", sub: String = "road") =
            RideSummary(id = id, day = day, start = LocalDate.parse(day).toEpochDays() * 86_400_000L + km.toLong() * 3_600_000L / 4, name = id, sport = sport, subSport = sub, distance = km * 1000, duration = 3600.0)
        repo.saveSummary(ride("a", "2026-12-20", 40.0))
        repo.saveSummary(ride("b", "2026-11-01", 60.0))
        repo.saveSummary(ride("in", "2026-12-21", 30.0, sub = "indoor"))
        repo.saveSummary(ride("run", "2026-12-21", 10.0, sport = "running"))

        // A default bike from an earlier version, without days, counts again: indoor rides here.
        gear.load()
        assertEquals("indoor", gear.state.value.bikes.single().bike.type)
        assertEquals(30.0, gear.state.value.bikes.single().km)

        // A new default bike with older rides counts from its first ride; the indoor default stays.
        gear.addBike(BikeFields("Aero Road", "road", "2026-12-01", 100.0, 150.0), isDefault = true, olderRides = true)
        fun aero() = gear.state.value.bikes.single { it.bike.name == "Aero Road" }
        assertEquals(140.0, aero().km)
        assertEquals("serviceSoon", aero().warning)
        assertTrue(gear.state.value.bikes.all { it.bike.isDefault })

        // Service: counts from zero, and Undo brings the old count back.
        gear.logService(aero().bike.id)
        assertEquals(0.0, aero().sinceService)
        gear.undoService()
        assertEquals(140.0, aero().sinceService)

        // The rider's own choice for a ride wins, and a rating saved later keeps it.
        repo.putRating("b", mapOf(RoomTrainingHistoryRepository.BIKE to JsonPrimitive(aero().bike.id)))
        repo.putRating("b", mapOf("rpe" to JsonPrimitive(7)))
        gear.load()
        assertEquals(200.0, aero().km)
        assertEquals(7, repo.rideRatings()["b"])

        // The bike picked for the next ride goes to that ride once.
        gear.pickNextBike("none")
        gear.onRideSaved("in", isRun = false)
        assertEquals(null, gear.state.value.nextBike)
        assertEquals("none", repo.chosenGear(RoomTrainingHistoryRepository.BIKE)["in"])

        // Editing keeps what the form doesn't show; retiring ends the default but keeps the distance.
        gear.editBike(aero().bike.id, BikeFields("Aero Road", "gravel", "2026-12-01", 100.0, null))
        assertEquals(200.0, aero().km)
        gear.retireBike(aero().bike.id)
        assertEquals(false, aero().bike.isDefault)
        assertEquals(200.0, aero().km)

        gear.addShoe(ShoeFields("Vapor Racer", "BrandX", 0.0, 12_000.0), isDefault = true, olderRuns = true)
        assertEquals(10_000, gear.state.value.shoes.single().metres)
        assertEquals("near", gear.state.value.shoes.single().warning)

        // Verify persistence across reload
        val again = GearController(repo, kv, { "2026-12-23" }, { now++ })
        again.load()
        assertEquals(gear.state.value.bikes, again.state.value.bikes)
        assertEquals(gear.state.value.shoes, again.state.value.shoes)

        // Switch locale EN -> FR -> NL and confirm instant localized label update
        assertEquals("Language", DaftStrings.t("settings.language", locale = localeController.locale))
        ctrl.handle(SettingsIntent.SelectLocale(DaftLocale.FR))
        assertEquals(DaftLocale.FR, localeController.locale)
        assertEquals("Langue", DaftStrings.t("settings.language", locale = localeController.locale))
        ctrl.handle(SettingsIntent.SelectLocale(DaftLocale.NL))
        assertEquals(DaftLocale.NL, localeController.locale)
        assertEquals("Taal", DaftStrings.t("settings.language", locale = localeController.locale))
    }
}
