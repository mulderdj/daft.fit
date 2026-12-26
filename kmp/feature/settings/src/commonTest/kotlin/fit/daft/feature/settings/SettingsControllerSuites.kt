package fit.daft.feature.settings

import fit.daft.connectors.IntervalsStatus
import fit.daft.ui.designsystem.DaftPalette
import kotlinx.datetime.LocalDate
import fit.daft.storage.db.RoomKeyValueStore
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.Json
import fit.daft.training.model.RideSummary
import fit.daft.storage.db.RoomTrainingHistoryRepository
import fit.daft.sync.background.NotifyStore
import fit.daft.protocol.crypto.Nip01
import fit.daft.protocol.crypto.Nip49
import fit.daft.storage.db.DaftStore
import fit.daft.storage.db.ReplicaDatabaseManager
import fit.daft.storage.vault.ConnectorVault
import fit.daft.storage.vault.InMemoryVaultKeyValue
import fit.daft.storage.vault.KeyVault
import fit.daft.storage.vault.PlatformSealer
import fit.daft.sync.background.BackgroundSettingsStore
import fit.daft.sync.identity.DaftIdentityManager
import fit.daft.ui.designsystem.i18n.DaftLocale
import fit.daft.ui.designsystem.i18n.DaftLocaleController
import fit.daft.ui.designsystem.i18n.DaftStrings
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

    private class Harness(
        val store: DaftStore,
        val replicaManager: ReplicaDatabaseManager,
        val kvStorage: InMemoryVaultKeyValue = InMemoryVaultKeyValue(),
        val sealer: FakeSealer = FakeSealer(),
        val localeController: DaftLocaleController = DaftLocaleController(),
        val aiGrantStore: AiAccessGrantStore? = null,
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
        val bgStore = BackgroundSettingsStore(kvStorage)

        fun createController(
            garminSyncAction: (suspend () -> Result<String>)? = null,
            actionScope: kotlinx.coroutines.CoroutineScope? = null,
            brandActions: BrandActions? = null,
            onPowerMatchChanged: ((Boolean) -> Unit)? = null,
            onRideBehaviourChanged: ((RideBehaviourState) -> Unit)? = null,
        ): SettingsController = SettingsController(
            store = store,
            vaultStorage = kvStorage,
            identityManager = identityManager,
            connectorVault = connectorVault,
            backgroundSettingsStore = bgStore,
            localeController = localeController,
            aiGrantStore = aiGrantStore,
            exportLogN = Nip49.MIN_LOG_N,
            garminSyncAction = garminSyncAction,
            actionScope = actionScope,
            brandActions = brandActions,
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
        fresh.handle(SettingsIntent.UpdateNotifications(fresh.state.value.notify.copy(on = false)))
        assertEquals(false, NotifyStore(h.kvStorage).settings().on)
        fresh.handle(SettingsIntent.UpdateNotifications(fresh.state.value.notify.copy(on = true)))
        assertEquals(true, NotifyStore(h.kvStorage).settings().on)
        store.kvPut(SettingsController.NOTIFICATIONS_KV_KEY, "false")
        fresh.load()
        assertEquals(false, fresh.state.value.notify.on)
        assertNull(store.kvGet(SettingsController.NOTIFICATIONS_KV_KEY))

        // Weekly until the rider chooses, as the web app; sound, start and speed choices are kept too.
        assertEquals("weekly", SettingsController.backupEvery(store))
        fresh.handle(SettingsIntent.SetBackupEvery("daily"))
        fresh.handle(SettingsIntent.SelectPalette(DaftPalette.FOREST))
        fresh.handle(SettingsIntent.UpdateRideBehaviour(fresh.state.value.rideBehaviour.copy(soundVolume = 60, autoStart = false, autoPauseKmh = 5.0, speedFrom = "speed")))
        fresh.load()
        assertEquals("daily", SettingsController.backupEvery(store))
        assertEquals(DaftPalette.FOREST, SettingsController.loadPalette(store))
        fresh.state.value.rideBehaviour.let {
            assertEquals(60, it.soundVolume)
            assertEquals(false, it.autoStart)
            assertEquals(5.0, it.autoPauseKmh)
            assertEquals("speed", it.speedFrom)
        }

        assertEquals("voice-nl-1", fresh.state.value.rideBehaviour.voiceId)
        assertEquals(false, fresh.state.value.rideBehaviour.powerMatchEnabled)

        // Phone drill-in: picking a section opens it, back returns to the list.
        ctrl.handle(SettingsIntent.SelectSection(SettingsSection.RIDE))
        assertEquals(SettingsSection.RIDE, ctrl.state.value.activeSection)
        assertTrue(ctrl.state.value.compactSectionOpen)
        ctrl.handle(SettingsIntent.CloseSection)
        assertFalse(ctrl.state.value.compactSectionOpen)
    }

    /** Signing in to a brand syncs it right away; a cancelled or refused sign-in connects nothing and frees the buttons. */
    suspend fun runBrandSignInTest(store: DaftStore, replicaManager: ReplicaDatabaseManager) {
        val brands = object : BrandActions {
            var answer: () -> Unit = {}
            var connected = false
            override val offered = listOf("coros", "polar")
            override fun titleOf(service: String) = service.uppercase()
            override fun status(service: String): IntervalsStatus {
                val on = connected && service == "coros"
                return IntervalsStatus(if (on) "active" else "disconnected", on, "", null, null, null)
            }
            override suspend fun connect(service: String, clientId: String, clientSecret: String) { answer(); connected = true }
            override fun cancelConnect() = Unit
            override fun disconnect(service: String) { connected = false }
            override suspend fun sync(service: String) = "3 imported"
        }
        val ctrl = Harness(store, replicaManager).createController(brandActions = brands)
        ctrl.handle(SettingsIntent.Load)
        fun coros() = ctrl.state.value.brands.getValue("coros")
        assertEquals(listOf("coros", "polar"), ctrl.state.value.brands.keys.toList())

        brands.answer = { throw kotlinx.coroutines.CancellationException("closed") }
        ctrl.handle(SettingsIntent.ConnectBrand("coros"))
        assertEquals(ConnectorUiStatus(), coros())
        brands.answer = { error("not allowed") }
        ctrl.handle(SettingsIntent.ConnectBrand("coros"))
        assertEquals("not allowed" to false, coros().lastError to coros().connecting)

        brands.answer = {}
        ctrl.handle(SettingsIntent.ConnectBrand("coros"))
        assertEquals(listOf(true, "3 imported", null, false), listOf(coros().connected, coros().lastResult, coros().lastError, coros().syncing))
        ctrl.handle(SettingsIntent.DisconnectBrand("coros"))
        assertEquals(ConnectorUiStatus(), coros())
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
