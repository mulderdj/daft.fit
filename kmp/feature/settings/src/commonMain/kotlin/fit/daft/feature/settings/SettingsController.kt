package fit.daft.feature.settings

import fit.daft.domain.fuelling.Fuelling
import fit.daft.domain.partner.PartnerMode
import kotlin.math.roundToInt
import fit.daft.sync.background.NotifyStore
import fit.daft.ui.designsystem.DaftUnits
import fit.daft.domain.powermatch.PowerMatchPrefs
import fit.daft.ai.coach.CoachContract
import fit.daft.protocol.PrivacyZone
import fit.daft.protocol.Proof
import fit.daft.protocol.ProtocolValidation
import fit.daft.protocol.ShareEndpoints
import fit.daft.protocol.SharePrivacy
import fit.daft.protocol.ShareSettings
import fit.daft.protocol.crypto.CryptoPrimitives
import fit.daft.protocol.crypto.Nip19
import fit.daft.protocol.crypto.Nip49
import fit.daft.storage.db.DaftStore
import fit.daft.storage.db.ReplicaDatabaseManager
import fit.daft.storage.vault.ConnectorVault
import fit.daft.storage.vault.VaultKeyValue
import fit.daft.sync.background.BackgroundSettingsStore
import fit.daft.sync.background.BgSettings
import fit.daft.sync.identity.DaftIdentityManager
import fit.daft.sync.phonelink.PhoneGrantStore
import fit.daft.sync.phonelink.SignConfirmationPreview
import fit.daft.sync.phonelink.SignRequest
import fit.daft.sync.phonelink.SignRequestOutcome
import fit.daft.sync.phonelink.SignRequestProcessor
import fit.daft.sync.relay.SharingController
import fit.daft.training.model.Bike
import fit.daft.training.model.Shoe
import fit.daft.ui.designsystem.DaftThemeMode
import fit.daft.ui.designsystem.i18n.DaftLocale
import fit.daft.ui.designsystem.i18n.DaftLocaleController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/**
 * Unidirectional controller for `:feature:settings`.
 *
 * Security invariants:
 * - Recover Account delegates to [DaftIdentityManager.importBackup], archiving any prior
 *   identity to `<key>.replaced.<ts>`.
 * - NIP-49 export and AI `dft_...` grant tokens stay strictly in transient memory and
 *   are cleared on dismiss and on reload (never persisted into Room `kv_store`).
 * - Garmin and intervals.icu credentials route strictly through [ConnectorVault]
 *   (fail-closed; never written to Room `kv_store`).
 * - Forgetting a paired phone calls [ReplicaDatabaseManager.forget] cleanly without
 *   touching rider `ride_summaries` or `kv_store`.
 * - Sign requests always re-grade locally and flag any mismatch against untrusted claims;
 *   signing executes only on explicit user approval.
 */
class SettingsController(
    private val store: DaftStore,
    private val vaultStorage: VaultKeyValue,
    private val identityManager: DaftIdentityManager,
    private val connectorVault: ConnectorVault,
    private val sharingController: SharingController,
    private val backgroundSettingsStore: BackgroundSettingsStore,
    private val replicaManager: ReplicaDatabaseManager,
    private val localeController: DaftLocaleController,
    private val riderId: String = "default",
    private val availableRiders: List<String> = listOf("default"),
    private val phoneGrantStore: PhoneGrantStore? = null,
    private val signRequestProcessorFactory: ((approveDecision: () -> Boolean) -> SignRequestProcessor)? = null,
    private val regradeSignRequest: (suspend (SignRequest) -> Result<Proof>)? = null,
    private val garminSyncAction: (suspend () -> Result<String>)? = null,
    private val garminHistoryAction: (suspend (String) -> Result<String>)? = null,
    private val intervalsSyncAction: (suspend () -> Result<String>)? = null,
    /** Long-lived scope for intents (connector syncs outlive the Settings screen); null = caller's scope. */
    private val actionScope: CoroutineScope? = null,
    private val aiGrantStore: AiAccessGrantStore? = null,
    private val initialPairingInfo: PhonePairingInfo? = null,
    private val initialPairedPhones: List<PairedPhoneItem> = emptyList(),
    private val exportLogN: Int = Nip49.DEFAULT_LOG_N,
    private val onThemeChanged: ((DaftThemeMode, Long) -> Unit)? = null,
    private val onPowerMatchChanged: ((Boolean) -> Unit)? = null,
    private val onRideBehaviourChanged: ((RideBehaviourState) -> Unit)? = null,
    private val onProfileChanged: ((RiderProfileState) -> Unit)? = null,
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
        explicitNulls = false
    }

    private val _state = MutableStateFlow(SettingsUiState(isLoading = true))
    val state: StateFlow<SettingsUiState> = _state.asStateFlow()

    private val pairedPhonesList = initialPairedPhones.toMutableList()
    private val signRequestQueue = LinkedHashMap<String, SignRequestItem>()
    private var shareSettingsCache: ShareSettings = SharePrivacy.defaultShareSettings()

    /** Distances in the gear editor are typed in the rider's units. */
    private val units: DaftUnits get() = DaftUnits.of(_state.value.rideBehaviour.units)

    private val notifyStore = NotifyStore(vaultStorage)

    /**
     * The notifications switch of the rider's background jobs. Earlier versions wrote it where no job
     * read it: a rider who had turned it off there gets that choice now.
     */
    private suspend fun notificationsOn(): Boolean {
        val old = store.kvGet(NOTIFICATIONS_KV_KEY)
        if (old != null) {
            if (old == "false") notifyStore.setSettings(notifyStore.settings().copy(on = false))
            store.kvDelete(NOTIFICATIONS_KV_KEY)
        }
        return notifyStore.settings().on
    }

    suspend fun load() {
        val pk = identityManager.publicKey().orEmpty().lowercase()
        val npub = if (ProtocolValidation.isPubkeyHex(pk)) {
            runCatching { Nip19.npubEncode(pk) }.getOrDefault("")
        } else {
            ""
        }
        val allVaultKeys = vaultStorage.keys()
        val quarantined = allVaultKeys.filter { it.contains(".unopened.") }
        val replacedCount = allVaultKeys.count { it.contains(".replaced.") }

        val endpoints = sharingController.getEndpoints()
        val bg = backgroundSettingsStore.getSettings()
        val garminMeta = connectorVault.getMeta("garmin")
        val intervalsMeta = connectorVault.getMeta("intervals")
        val garminStatus = ConnectorUiStatus(
            connected = garminMeta?.get("hasSecret")?.jsonPrimitive?.booleanOrNull == true,
            stateLabel = if (garminMeta?.get("hasSecret")?.jsonPrimitive?.booleanOrNull == true) "Connected" else "Disconnected",
            lastSyncAt = garminMeta?.get("lastSyncAt")?.jsonPrimitive?.longOrNull,
            lastError = garminMeta?.get("lastError")?.jsonPrimitive?.contentOrNull,
            history = garminHistory(),
        )
        val intervalsTwoWay = store.kvGet(INTERVALS_TWO_WAY_KV_KEY)?.toBooleanStrictOrNull() ?: true
        val intervalsStatus = ConnectorUiStatus(
            connected = intervalsMeta?.get("hasSecret")?.jsonPrimitive?.booleanOrNull == true,
            stateLabel = if (intervalsMeta?.get("hasSecret")?.jsonPrimitive?.booleanOrNull == true) "Connected" else "Disconnected",
            athleteId = intervalsMeta?.get("athleteId")?.jsonPrimitive?.contentOrNull.orEmpty(),
            lastSyncAt = intervalsMeta?.get("lastSyncAt")?.jsonPrimitive?.longOrNull,
            lastError = intervalsMeta?.get("lastError")?.jsonPrimitive?.contentOrNull,
            twoWayPlanSync = intervalsTwoWay,
        )

        val bikes = store.getAll(DaftStore.STORE_BIKES).mapNotNull { runCatching { json.decodeFromJsonElement(Bike.serializer(), it) }.getOrNull() }
        val shoes = store.getAll(DaftStore.STORE_SHOES).mapNotNull { runCatching { json.decodeFromJsonElement(Shoe.serializer(), it) }.getOrNull() }

        val profile = RiderProfileState(
            riderId = riderId,
            availableRiders = availableRiders,
            ftp = store.kvGet(FTP_KV_KEY)?.toDoubleOrNull() ?: 250.0,
            wprime = store.kvGet(WPRIME_KV_KEY)?.toDoubleOrNull() ?: 20_000.0,
            weightKg = store.kvGet(WEIGHT_KV_KEY)?.toDoubleOrNull() ?: 75.0,
            lthr = store.kvGet(LTHR_KV_KEY)?.toIntOrNull(),
            lthrRunning = store.kvGet(LTHR_RUNNING_KV_KEY)?.toIntOrNull(),
            maxHr = store.kvGet(MAX_HR_KV_KEY)?.toIntOrNull() ?: 185,
            runningThresholdPaceSec = store.kvGet(RUN_PACE_KV_KEY)?.toIntOrNull(),
        )
        val rideBehaviour = RideBehaviourState(
            powerMatchEnabled = store.kvGet(POWER_MATCH_KV_KEY)?.toBooleanStrictOrNull() ?: PowerMatchPrefs.DEFAULT_ENABLED,
            autoPauseMode = store.kvGet(AUTO_PAUSE_KV_KEY) ?: "auto",
            voiceCoachTone = store.kvGet(VOICE_TONE_KV_KEY)?.toIntOrNull() ?: 2,
            voiceCoachChattiness = store.kvGet(VOICE_CHAT_KV_KEY)?.toIntOrNull() ?: 2,
            units = store.kvGet(UNITS_KV_KEY) ?: "metric",
            voiceEngine = store.kvGet(VOICE_ENGINE_KV_KEY)?.takeIf { it in VOICE_ENGINES } ?: "device",
            voiceId = store.kvGet(VOICE_ID_KV_KEY).orEmpty(),
            partnerMode = PartnerMode.fromWire(store.kvGet(PARTNER_MODE_KV_KEY)).wireName,
            partnerSpeedKmh = store.kvGet(PARTNER_SPEED_KV_KEY)?.toDoubleOrNull() ?: 25.0,
            fuelReminderMin = store.kvGet(FUEL_REMINDER_KV_KEY)?.toIntOrNull()?.takeIf { it in Fuelling.REMINDER_INTERVALS } ?: 0,
        )
        val backup = BackupScheduleState(
            enabled = store.kvGet(BACKUP_ON_KV_KEY)?.toBooleanStrictOrNull() ?: true,
            intervalHours = store.kvGet(BACKUP_INTERVAL_KV_KEY)?.toIntOrNull() ?: 24,
            folderLabel = store.kvGet(BACKUP_FOLDER_KV_KEY),
            lastBackupAt = store.kvGet(BACKUP_LAST_KV_KEY)?.toLongOrNull(),
        )
        val savedLocale = store.kvGet(LOCALE_KV_KEY)?.let { DaftLocale.normalize(it) } ?: localeController.locale
        localeController.select(savedLocale)

        val savedTheme = store.kvGet(THEME_MODE_KV_KEY)?.let { name ->
            DaftThemeMode.entries.firstOrNull { it.name.equals(name, ignoreCase = true) }
        } ?: _state.value.themeMode
        val savedSeed = store.kvGet(SEED_COLOR_KV_KEY)?.toLongOrNull() ?: _state.value.seedColorArgb
        val notifications = notificationsOn()
        val mapBasemap = loadMapBasemap(store)

        val aiAvailable = aiGrantStore?.isAvailable == true
        val aiGrants = if (aiGrantStore != null && aiGrantStore.isAvailable) aiGrantStore.list(riderId) else emptyList()

        // Always clear transient secrets on reload so one-time tokens & ncryptsec never persist.
        _state.update {
            it.copy(
                isLoading = false,
                errorMessage = null,
                pubkey = pk,
                npub = npub,
                vaultStatus = identityManager.vaultStatus,
                quarantinedKeys = quarantined,
                replacedArchiveCount = replacedCount,
                exportedNcryptsec = null,
                backup = backup,
                pairingInfo = initialPairingInfo,
                pairedPhones = pairedPhonesList.toList(),
                pendingSignRequests = signRequestQueue.values.toList(),
                garmin = garminStatus,
                intervals = intervalsStatus,
                aiAccessAvailable = aiAvailable,
                aiGrants = aiGrants,
                oneTimeAiToken = null,
                relays = endpoints.relays,
                blossomServers = endpoints.blossom,
                onlyMyHosts = endpoints.onlyMyHosts,
                peerRelaysEnabled = endpoints.peerRelays,
                shareSettings = shareSettingsCache,
                bgSettings = bg,
                notificationsEnabled = notifications,
                profile = profile,
                bikes = bikes,
                shoes = shoes,
                rideBehaviour = rideBehaviour,
                locale = savedLocale,
                themeMode = savedTheme,
                seedColorArgb = savedSeed,
                mapBasemap = mapBasemap,
            )
        }
    }

    /** Runs [intent] in [actionScope] when set, so leaving Settings mid-sync doesn't cancel it. */
    fun dispatch(intent: SettingsIntent, fallback: CoroutineScope) {
        (actionScope ?: fallback).launch { handle(intent) }
    }

    suspend fun handle(intent: SettingsIntent) {
        when (intent) {
            SettingsIntent.Load -> load()
            is SettingsIntent.SelectSection -> _state.update { it.copy(activeSection = intent.section, compactSectionOpen = true) }
            SettingsIntent.CloseSection -> _state.update { it.copy(compactSectionOpen = false) }
            SettingsIntent.DismissStatus -> _state.update { it.copy(statusMessage = null, errorMessage = null) }

            is SettingsIntent.ExportNcryptsec -> exportNcryptsec(intent.passphrase)
            SettingsIntent.DismissExportedKey -> _state.update { it.copy(exportedNcryptsec = null) }
            SettingsIntent.OpenRecoverDialog -> _state.update { it.copy(showRecoverDialog = true) }
            SettingsIntent.DismissRecoverDialog -> _state.update { it.copy(showRecoverDialog = false) }
            is SettingsIntent.ConfirmRecoverAccount -> recoverAccount(intent.ncryptsec, intent.passphrase)
            is SettingsIntent.UpdateBackupSchedule -> {
                store.kvPut(BACKUP_ON_KV_KEY, intent.enabled.toString())
                store.kvPut(BACKUP_INTERVAL_KV_KEY, intent.intervalHours.coerceIn(1, 168).toString())
                _state.update {
                    it.copy(
                        backup = it.backup.copy(enabled = intent.enabled, intervalHours = intent.intervalHours.coerceIn(1, 168)),
                        statusMessage = "Backup schedule saved",
                    )
                }
            }

            is SettingsIntent.RequestForgetPhone -> _state.update { it.copy(confirmForgetPhoneId = intent.phoneId) }
            SettingsIntent.CancelForgetPhone -> _state.update { it.copy(confirmForgetPhoneId = null) }
            is SettingsIntent.ConfirmForgetPhone -> forgetPhone(intent.phoneId)
            is SettingsIntent.EnqueueSignRequest -> enqueueSignRequest(intent.request)
            is SettingsIntent.ApproveSignRequest -> decideSignRequest(intent.requestId, approve = true)
            is SettingsIntent.RejectSignRequest -> decideSignRequest(intent.requestId, approve = false)

            is SettingsIntent.SaveGarminCredentials -> {
                saveGarminCredentials(intent.apiKey, intent.expiresOn)
                if (intent.thenSync && _state.value.garmin.connected) runGarminSync()
            }
            SettingsIntent.ClearGarminCredentials -> {
                connectorVault.wipeCredentials("garmin")
                _state.update {
                    it.copy(garmin = ConnectorUiStatus(connected = false, stateLabel = "Disconnected"), statusMessage = "Garmin disconnected")
                }
            }
            SettingsIntent.SyncGarminNow -> runGarminSync()
            is SettingsIntent.GetGarminHistory -> {
                val action = garminHistoryAction
                if (action == null) {
                    _state.update { it.copy(statusMessage = "Garmin sync handler not attached") }
                } else {
                    _state.update { it.copy(garmin = it.garmin.copy(history = it.garmin.history.copy(range = intent.range))) }
                    runGarminSync { action(intent.range) }
                }
            }
            is SettingsIntent.SaveIntervalsCredentials -> {
                saveIntervalsCredentials(intent.apiKey, intent.athleteId)
                if (intent.thenSync && _state.value.intervals.connected) runIntervalsSync()
            }
            SettingsIntent.ClearIntervalsCredentials -> {
                connectorVault.wipeCredentials("intervals")
                _state.update {
                    it.copy(intervals = ConnectorUiStatus(connected = false, stateLabel = "Disconnected"), statusMessage = "intervals.icu disconnected")
                }
            }
            SettingsIntent.SyncIntervalsNow -> runIntervalsSync()
            is SettingsIntent.ToggleIntervalsTwoWayPlanSync -> {
                store.kvPut(INTERVALS_TWO_WAY_KV_KEY, intent.enabled.toString())
                _state.update { it.copy(intervals = it.intervals.copy(twoWayPlanSync = intent.enabled)) }
            }

            SettingsIntent.OpenCreateAiGrantDialog -> _state.update { it.copy(showCreateAiGrantDialog = true) }
            SettingsIntent.DismissCreateAiGrantDialog -> _state.update { it.copy(showCreateAiGrantDialog = false) }
            is SettingsIntent.CreateAiGrant -> createAiGrant(intent.name, intent.scopes)
            SettingsIntent.DismissOneTimeAiToken -> _state.update { it.copy(oneTimeAiToken = null, showCreateAiGrantDialog = false) }
            is SettingsIntent.RevokeAiGrant -> revokeAiGrant(intent.id)

            is SettingsIntent.AddRelay -> updateEndpoints { it.copy(relays = (it.relays + intent.url.trim()).filter { u -> u.isNotBlank() }.distinct()) }
            is SettingsIntent.RemoveRelay -> updateEndpoints { it.copy(relays = it.relays.filterNot { u -> u == intent.url }) }
            is SettingsIntent.AddBlossomServer -> updateEndpoints { it.copy(blossom = (it.blossom + intent.url.trim()).filter { u -> u.isNotBlank() }.distinct()) }
            is SettingsIntent.RemoveBlossomServer -> updateEndpoints { it.copy(blossom = it.blossom.filterNot { u -> u == intent.url }) }
            is SettingsIntent.SetOnlyMyHosts -> updateEndpoints { it.copy(onlyMyHosts = intent.enabled) }
            is SettingsIntent.SetPeerRelaysEnabled -> updateEndpoints { it.copy(peerRelays = intent.enabled) }
            is SettingsIntent.AddPrivacyZone -> {
                val nextZones = (shareSettingsCache.zones + intent.zone).take(SharePrivacy.SHARE_MAX_ZONES)
                shareSettingsCache = shareSettingsCache.copy(zones = nextZones)
                _state.update { it.copy(shareSettings = shareSettingsCache, statusMessage = "Privacy zone added") }
            }
            is SettingsIntent.RemovePrivacyZone -> {
                val nextZones = shareSettingsCache.zones.filterIndexed { i, _ -> i != intent.index }
                shareSettingsCache = shareSettingsCache.copy(zones = nextZones)
                _state.update { it.copy(shareSettings = shareSettingsCache) }
            }
            is SettingsIntent.UpdateShareSettings -> {
                shareSettingsCache = SharePrivacy.normalizeShareSettings(intent.settings)
                _state.update { it.copy(shareSettings = shareSettingsCache, statusMessage = "Share privacy updated") }
            }
            is SettingsIntent.UpdateBackgroundSettings -> {
                val saved = backgroundSettingsStore.setSettings(intent.settings)
                _state.update { it.copy(bgSettings = saved, statusMessage = "Background settings saved") }
            }
            is SettingsIntent.SetNotificationsEnabled -> {
                notifyStore.setSettings(notifyStore.settings().copy(on = intent.enabled))
                _state.update { it.copy(notificationsEnabled = intent.enabled) }
            }

            is SettingsIntent.SaveProfile -> saveProfile(intent.profile)
            is SettingsIntent.OpenGearEditor -> openGearEditor(intent.isBike, intent.editingId)
            SettingsIntent.DismissGearEditor -> _state.update { it.copy(gearEditor = GearEditorState()) }
            is SettingsIntent.UpdateGearEditor -> _state.update { it.copy(gearEditor = intent.transform(it.gearEditor)) }
            SettingsIntent.SaveGearItem -> saveGearItem()
            is SettingsIntent.DeleteBike -> deleteBike(intent.id)
            is SettingsIntent.DeleteShoe -> deleteShoe(intent.id)
            is SettingsIntent.SetDefaultBike -> setDefaultBike(intent.id)
            is SettingsIntent.SetDefaultShoe -> setDefaultShoe(intent.id)
            is SettingsIntent.UpdateRideBehaviour -> saveRideBehaviour(intent.behaviour)
            is SettingsIntent.SelectLocale -> selectLocale(intent.locale)
            is SettingsIntent.SelectThemeMode -> {
                store.kvPut(THEME_MODE_KV_KEY, intent.mode.name)
                _state.update { it.copy(themeMode = intent.mode) }
                onThemeChanged?.invoke(intent.mode, _state.value.seedColorArgb)
            }
            is SettingsIntent.SelectSeedColor -> {
                store.kvPut(SEED_COLOR_KV_KEY, intent.argb.toString())
                _state.update { it.copy(seedColorArgb = intent.argb) }
                onThemeChanged?.invoke(_state.value.themeMode, intent.argb)
            }
            is SettingsIntent.UpdateMapBasemap -> {
                val m = intent.basemap
                store.kvPut(MAP_STYLE_KV_KEY, m.style.id)
                store.kvPut(MAP_TONE_KV_KEY, m.tone.id)
                store.kvPut(MAP_KEYS_KV_KEY, m.keys)
                store.kvPut(MAP_CUSTOM_URL_KV_KEY, m.customUrl.trim())
                _state.update { it.copy(mapBasemap = m) }
            }
        }
    }

    private fun exportNcryptsec(passphrase: String) {
        if (passphrase.isEmpty()) {
            _state.update { it.copy(errorMessage = "Enter a passphrase to encrypt your key") }
            return
        }
        runCatching { identityManager.exportBackup(passphrase, logN = exportLogN) }
            .onSuccess { ncryptsec ->
                _state.update { it.copy(exportedNcryptsec = ncryptsec, errorMessage = null, statusMessage = "Encrypted key ready — store safely") }
            }
            .onFailure { t ->
                _state.update { it.copy(errorMessage = t.message ?: "Failed to export encrypted key") }
            }
    }

    private suspend fun recoverAccount(ncryptsec: String, passphrase: String) {
        if (ncryptsec.isBlank() || passphrase.isEmpty()) {
            _state.update { it.copy(errorMessage = "Provide both ncryptsec1 key and passphrase") }
            return
        }
        runCatching {
            val imported = identityManager.importBackup(ncryptsec.trim(), passphrase, maxLogNOverride = exportLogN.coerceAtLeast(Nip49.MAX_LOG_N))
            imported.wipe()
        }.onSuccess {
            _state.update { it.copy(showRecoverDialog = false, statusMessage = "Account recovered; previous key archived") }
            load()
        }.onFailure { t ->
            _state.update { it.copy(errorMessage = t.message ?: "Failed to recover account") }
        }
    }

    private fun forgetPhone(phoneId: String) {
        replicaManager.forget(phoneId)
        phoneGrantStore?.let { gs ->
            gs.list(_state.value.pubkey).filter { it.device == phoneId || it.id == phoneId }.forEach { gs.revoke(it.id) }
        }
        pairedPhonesList.removeAll { it.phoneId == phoneId }
        _state.update {
            it.copy(
                confirmForgetPhoneId = null,
                pairedPhones = pairedPhonesList.toList(),
                statusMessage = "Forgot phone and removed local replica",
            )
        }
    }

    private suspend fun enqueueSignRequest(request: SignRequest) {
        var regraded: Proof? = null
        var err: String? = null
        var mismatch = false
        var detail: String? = null

        val regrader = regradeSignRequest
        if (regrader != null && request.type in setOf("claim", "block-claim", "quest-claim")) {
            val result = regrader(request)
            if (result.isSuccess) {
                regraded = result.getOrNull()
                val claimed = request.claimedProof
                if (claimed != null && regraded != null && claimed.medal != regraded.medal) {
                    mismatch = true
                    detail = "Claimed medal \"${claimed.medal ?: "none"}\" differs from locally verified \"${regraded.medal ?: "none"}\""
                }
            } else {
                err = result.exceptionOrNull()?.message ?: "Local re-grade failed"
                if (request.claimedProof != null) {
                    mismatch = true
                    detail = "Claimed \"${request.claimedProof?.medal ?: "pass"}\" failed local re-grade: $err"
                }
            }
        }

        signRequestQueue[request.id] = SignRequestItem(
            request = request,
            regradedProof = regraded,
            regradeError = err,
            claimMismatch = mismatch,
            mismatchDetail = detail,
        )
        _state.update { it.copy(pendingSignRequests = signRequestQueue.values.toList()) }
    }

    private suspend fun decideSignRequest(requestId: String, approve: Boolean) {
        val item = signRequestQueue[requestId] ?: return
        val factory = signRequestProcessorFactory
        if (factory == null) {
            signRequestQueue.remove(requestId)
            _state.update {
                it.copy(
                    pendingSignRequests = signRequestQueue.values.toList(),
                    statusMessage = if (approve) "Approved request $requestId" else "Rejected request $requestId",
                )
            }
            return
        }
        val processor = factory { approve }
        val outcome = processor.process(item.request)
        signRequestQueue.remove(requestId)
        val msg = when (outcome) {
            is SignRequestOutcome.Signed -> "Signed locally verified ${item.request.type}"
            is SignRequestOutcome.Declined -> "Declined request"
            is SignRequestOutcome.Rejected -> "Rejected: ${outcome.reason}"
        }
        _state.update {
            it.copy(
                pendingSignRequests = signRequestQueue.values.toList(),
                statusMessage = msg,
                errorMessage = if (outcome is SignRequestOutcome.Rejected) msg else null,
            )
        }
    }

    private suspend fun saveGarminCredentials(apiKey: String, expiresOn: String?) {
        val clean = apiKey.trim()
        if (clean.isEmpty()) {
            _state.update { it.copy(errorMessage = "Enter a Garmin Personal API key") }
            return
        }
        runCatching {
            val secrets = buildJsonObject { put("apiKey", clean) }
            val meta = buildJsonObject {
                expiresOn?.takeIf { it.isNotBlank() }?.let { put("expiresOn", it) }
            }
            connectorVault.saveCredentials("garmin", secrets, meta)
        }.onSuccess {
            _state.update {
                it.copy(
                    garmin = it.garmin.copy(connected = true, stateLabel = "Connected", lastError = null),
                    errorMessage = null,
                    statusMessage = "Garmin credentials sealed",
                )
            }
        }.onFailure { t ->
            _state.update { it.copy(errorMessage = t.message ?: "Failed to seal Garmin credentials") }
        }
    }

    private suspend fun saveIntervalsCredentials(apiKey: String, athleteId: String) {
        val clean = apiKey.trim()
        if (clean.isEmpty()) {
            _state.update { it.copy(errorMessage = "Enter an intervals.icu API key") }
            return
        }
        val cleanAthlete = athleteId.trim().ifBlank { "0" }
        runCatching {
            val secrets = buildJsonObject { put("apiKey", clean) }
            val meta = buildJsonObject { put("athleteId", cleanAthlete) }
            connectorVault.saveCredentials("intervals", secrets, meta)
        }.onSuccess {
            _state.update {
                it.copy(
                    intervals = it.intervals.copy(connected = true, stateLabel = "Connected", athleteId = cleanAthlete, lastError = null),
                    errorMessage = null,
                    statusMessage = "intervals.icu credentials sealed",
                )
            }
        }.onFailure { t ->
            _state.update { it.copy(errorMessage = t.message ?: "Failed to seal intervals.icu credentials") }
        }
    }

    /** Garmin history fields from the connector's metadata. */
    private fun garminHistory(): ConnectorHistoryUi {
        val m = connectorVault.getMeta("garmin")
        fun str(k: String) = m?.get(k)?.jsonPrimitive?.contentOrNull
        return ConnectorHistoryUi(
            range = str("historyRange") ?: "1y",
            from = str("historyFrom"),
            done = str("historyDone") == "true",
            activitiesOldest = str("actOldest"),
            healthOldest = str("healthOldest"),
        )
    }

    private suspend fun runGarminSync(override: (suspend () -> Result<String>)? = null) {
        val action = override ?: garminSyncAction ?: run {
            _state.update { it.copy(statusMessage = "Garmin sync handler not attached") }
            return
        }
        _state.update { it.copy(garmin = it.garmin.copy(syncing = true)) }
        action().onSuccess { msg ->
            _state.update { it.copy(garmin = it.garmin.copy(syncing = false, lastSyncAt = CryptoPrimitives.currentEpochSeconds() * 1000L, lastError = null, lastResult = msg, history = garminHistory()), statusMessage = msg) }
        }.onFailure { t ->
            _state.update { it.copy(garmin = it.garmin.copy(syncing = false, lastError = t.message ?: "Sync failed", lastResult = null, history = garminHistory()), errorMessage = t.message) }
        }
    }

    private suspend fun runIntervalsSync() {
        val action = intervalsSyncAction ?: run {
            _state.update { it.copy(statusMessage = "intervals.icu sync handler not attached") }
            return
        }
        _state.update { it.copy(intervals = it.intervals.copy(syncing = true)) }
        action().onSuccess { msg ->
            _state.update { it.copy(intervals = it.intervals.copy(syncing = false, lastSyncAt = CryptoPrimitives.currentEpochSeconds() * 1000L, lastError = null, lastResult = msg), statusMessage = msg) }
        }.onFailure { t ->
            _state.update { it.copy(intervals = it.intervals.copy(syncing = false, lastError = t.message ?: "Sync failed", lastResult = null), errorMessage = t.message) }
        }
    }

    private fun createAiGrant(name: String, scopes: List<String>) {
        val store = aiGrantStore ?: run {
            _state.update { it.copy(errorMessage = "Local AI access is only available on Desktop") }
            return
        }
        val cleanScopes = scopes.filter { it in CoachContract.SCOPES }
        runCatching { store.create(name.trim(), cleanScopes, riderId) }
            .onSuccess { created ->
                _state.update {
                    it.copy(
                        aiGrants = store.list(riderId),
                        oneTimeAiToken = created.oneTimeToken,
                        showCreateAiGrantDialog = true,
                        errorMessage = null,
                        statusMessage = "AI grant created — copy token now",
                    )
                }
            }
            .onFailure { t ->
                _state.update { it.copy(errorMessage = t.message ?: "Failed to create AI grant") }
            }
    }

    private fun revokeAiGrant(id: String) {
        val store = aiGrantStore ?: return
        store.revoke(id, riderId)
        _state.update {
            it.copy(
                aiGrants = store.list(riderId),
                oneTimeAiToken = null,
                statusMessage = "AI grant revoked",
            )
        }
    }

    private fun updateEndpoints(transform: (ShareEndpoints) -> ShareEndpoints) {
        val next = sharingController.setEndpoints(transform(sharingController.getEndpoints()))
        _state.update {
            it.copy(
                relays = next.relays,
                blossomServers = next.blossom,
                onlyMyHosts = next.onlyMyHosts,
                peerRelaysEnabled = next.peerRelays,
            )
        }
    }

    private suspend fun saveProfile(profile: RiderProfileState) {
        store.kvPut(FTP_KV_KEY, profile.ftp.coerceAtLeast(1.0).toString())
        store.kvPut(WPRIME_KV_KEY, profile.wprime.coerceAtLeast(1000.0).toString())
        store.kvPut(WEIGHT_KV_KEY, profile.weightKg.coerceAtLeast(20.0).toString())
        kvPutOrDelete(LTHR_KV_KEY, profile.lthr?.coerceIn(60, 230))
        kvPutOrDelete(LTHR_RUNNING_KV_KEY, profile.lthrRunning?.coerceIn(60, 230))
        store.kvPut(MAX_HR_KV_KEY, profile.maxHr.coerceIn(80, 250).toString())
        kvPutOrDelete(RUN_PACE_KV_KEY, profile.runningThresholdPaceSec?.coerceIn(120, 900))
        _state.update { it.copy(profile = profile, statusMessage = "Rider profile saved") }
        onProfileChanged?.invoke(profile)
    }

    private suspend fun kvPutOrDelete(key: String, value: Int?) {
        if (value != null) store.kvPut(key, value.toString()) else store.kvDelete(key)
    }

    private fun openGearEditor(isBike: Boolean, editingId: String?) {
        val editor = if (isBike) {
            val existing = editingId?.let { id -> _state.value.bikes.firstOrNull { it.id == id } }
            GearEditorState(
                isOpen = true,
                isBike = true,
                editingId = existing?.id,
                name = existing?.name.orEmpty(),
                subtitle = existing?.type ?: "road",
                isDefault = existing?.isDefault ?: _state.value.bikes.isEmpty(),
                serviceIntervalKm = existing?.serviceKm?.let { units.ofKm(it).roundToInt().toString() } ?: if (units == DaftUnits.IMPERIAL) "2000" else "3000",
            )
        } else {
            val existing = editingId?.let { id -> _state.value.shoes.firstOrNull { it.id == id } }
            GearEditorState(
                isOpen = true,
                isBike = false,
                editingId = existing?.id,
                name = existing?.name.orEmpty(),
                subtitle = existing?.brand.orEmpty(),
                isDefault = existing?.isDefault ?: _state.value.shoes.isEmpty(),
                serviceIntervalKm = existing?.let { units.ofMeters(it.retireMeters).roundToInt().toString() } ?: if (units == DaftUnits.IMPERIAL) "450" else "700",
            )
        }
        _state.update { it.copy(gearEditor = editor) }
    }

    private suspend fun saveGearItem() {
        val ed = _state.value.gearEditor
        val cleanName = ed.name.trim()
        if (cleanName.isEmpty()) {
            _state.update { it.copy(errorMessage = "Enter a name for the gear item") }
            return
        }
        val now = CryptoPrimitives.currentEpochSeconds() * 1000L
        if (ed.isBike) {
            val id = ed.editingId ?: "bike_${now}_${_state.value.bikes.size + 1}"
            val km = ed.serviceIntervalKm.toDoubleOrNull()?.takeIf { it > 0.0 }?.let(units::toKm)
            val current = _state.value.bikes
            val nextBike = Bike(
                id = id,
                name = cleanName,
                type = ed.subtitle.trim().ifBlank { "road" },
                isDefault = ed.isDefault,
                serviceKm = km,
                updatedAt = now,
            )
            if (ed.isDefault) {
                current.filter { it.id != id && it.isDefault }.forEach { other ->
                    store.put(DaftStore.STORE_BIKES, json.encodeToJsonElement(other.copy(isDefault = false)).jsonObject)
                }
            }
            store.put(DaftStore.STORE_BIKES, json.encodeToJsonElement(nextBike).jsonObject)
            val refreshed = store.getAll(DaftStore.STORE_BIKES).mapNotNull { runCatching { json.decodeFromJsonElement(Bike.serializer(), it) }.getOrNull() }
            _state.update { it.copy(bikes = refreshed, gearEditor = GearEditorState(), statusMessage = "Bike saved") }
        } else {
            val id = ed.editingId ?: "shoe_${now}_${_state.value.shoes.size + 1}"
            val retireM = (ed.serviceIntervalKm.toDoubleOrNull()?.takeIf { it > 0.0 }?.let(units::toKm) ?: 700.0) * 1000.0
            val current = _state.value.shoes
            val nextShoe = Shoe(
                id = id,
                name = cleanName,
                brand = ed.subtitle.trim().ifBlank { null },
                retireMeters = retireM,
                isDefault = ed.isDefault,
                updatedAt = now,
            )
            if (ed.isDefault) {
                current.filter { it.id != id && it.isDefault }.forEach { other ->
                    store.put(DaftStore.STORE_SHOES, json.encodeToJsonElement(other.copy(isDefault = false)).jsonObject)
                }
            }
            store.put(DaftStore.STORE_SHOES, json.encodeToJsonElement(nextShoe).jsonObject)
            val refreshed = store.getAll(DaftStore.STORE_SHOES).mapNotNull { runCatching { json.decodeFromJsonElement(Shoe.serializer(), it) }.getOrNull() }
            _state.update { it.copy(shoes = refreshed, gearEditor = GearEditorState(), statusMessage = "Shoe saved") }
        }
    }

    private suspend fun deleteBike(id: String) {
        store.remove(DaftStore.STORE_BIKES, id)
        val refreshed = store.getAll(DaftStore.STORE_BIKES).mapNotNull { runCatching { json.decodeFromJsonElement(Bike.serializer(), it) }.getOrNull() }
        _state.update { it.copy(bikes = refreshed, statusMessage = "Bike deleted") }
    }

    private suspend fun deleteShoe(id: String) {
        store.remove(DaftStore.STORE_SHOES, id)
        val refreshed = store.getAll(DaftStore.STORE_SHOES).mapNotNull { runCatching { json.decodeFromJsonElement(Shoe.serializer(), it) }.getOrNull() }
        _state.update { it.copy(shoes = refreshed, statusMessage = "Shoe deleted") }
    }

    private suspend fun setDefaultBike(id: String) {
        _state.value.bikes.forEach { b ->
            store.put(DaftStore.STORE_BIKES, json.encodeToJsonElement(b.copy(isDefault = b.id == id)).jsonObject)
        }
        val refreshed = store.getAll(DaftStore.STORE_BIKES).mapNotNull { runCatching { json.decodeFromJsonElement(Bike.serializer(), it) }.getOrNull() }
        _state.update { it.copy(bikes = refreshed) }
    }

    private suspend fun setDefaultShoe(id: String) {
        _state.value.shoes.forEach { s ->
            store.put(DaftStore.STORE_SHOES, json.encodeToJsonElement(s.copy(isDefault = s.id == id)).jsonObject)
        }
        val refreshed = store.getAll(DaftStore.STORE_SHOES).mapNotNull { runCatching { json.decodeFromJsonElement(Shoe.serializer(), it) }.getOrNull() }
        _state.update { it.copy(shoes = refreshed) }
    }

    /** Mirrors the rider's share settings (edited in the You tab's Privacy editor) without a status message. */
    fun setShareSettingsSnapshot(settings: ShareSettings) {
        shareSettingsCache = SharePrivacy.normalizeShareSettings(settings)
        _state.update { it.copy(shareSettings = shareSettingsCache) }
    }

    private suspend fun saveRideBehaviour(b: RideBehaviourState) {
        val norm = b.copy(
            voiceCoachTone = b.voiceCoachTone.coerceIn(1, 5),
            voiceCoachChattiness = b.voiceCoachChattiness.coerceIn(0, 3),
            autoPauseMode = b.autoPauseMode.takeIf { it in AUTO_PAUSE_MODES } ?: "auto",
            units = if (b.units == "imperial") "imperial" else "metric",
            voiceEngine = b.voiceEngine.takeIf { it in VOICE_ENGINES } ?: "device",
            partnerSpeedKmh = b.partnerSpeedKmh.coerceIn(5.0, 80.0),
        )
        val powerMatchChanged = norm.powerMatchEnabled != _state.value.rideBehaviour.powerMatchEnabled
        // Power Match has one switch (Devices); only write it here when a caller really changed it,
        // so saving voice or units never overwrites the Devices choice with a stale copy.
        if (powerMatchChanged) store.kvPut(POWER_MATCH_KV_KEY, norm.powerMatchEnabled.toString())
        store.kvPut(AUTO_PAUSE_KV_KEY, norm.autoPauseMode)
        store.kvPut(VOICE_TONE_KV_KEY, norm.voiceCoachTone.toString())
        store.kvPut(VOICE_CHAT_KV_KEY, norm.voiceCoachChattiness.toString())
        store.kvPut(UNITS_KV_KEY, norm.units)
        store.kvPut(VOICE_ENGINE_KV_KEY, norm.voiceEngine)
        store.kvPut(VOICE_ID_KV_KEY, norm.voiceId)
        store.kvPut(PARTNER_MODE_KV_KEY, norm.partnerMode)
        store.kvPut(PARTNER_SPEED_KV_KEY, norm.partnerSpeedKmh.toString())
        store.kvPut(FUEL_REMINDER_KV_KEY, norm.fuelReminderMin.toString())
        _state.update { it.copy(rideBehaviour = norm, statusMessage = null) }
        if (powerMatchChanged) onPowerMatchChanged?.invoke(norm.powerMatchEnabled)
        onRideBehaviourChanged?.invoke(norm)
    }

    private suspend fun selectLocale(locale: DaftLocale) {
        localeController.select(locale)
        store.kvPut(LOCALE_KV_KEY, locale.code)
        _state.update { it.copy(locale = locale, statusMessage = null) }
    }

    companion object {
        const val FTP_KV_KEY = "daft.rider.ftp"
        const val WPRIME_KV_KEY = "daft.rider.wprime"
        const val WEIGHT_KV_KEY = "daft.rider.weight"
        const val LTHR_KV_KEY = "daft.rider.lthr"
        const val LTHR_RUNNING_KV_KEY = "daft.rider.lthrRunning"
        const val MAX_HR_KV_KEY = "daft.rider.maxHr"
        const val RUN_PACE_KV_KEY = "daft.rider.runningPace"
        const val POWER_MATCH_KV_KEY = PowerMatchPrefs.KV_KEY
        const val PARTNER_MODE_KV_KEY = "daft.partner.mode"
        const val PARTNER_SPEED_KV_KEY = "daft.partner.speed"
        const val FUEL_REMINDER_KV_KEY = "daft.ride.fuelReminder"
        const val AUTO_PAUSE_KV_KEY = "daft.ride.autoPause"
        const val VOICE_TONE_KV_KEY = "daft.voice.tone"
        const val VOICE_CHAT_KV_KEY = "daft.voice.chattiness"
        const val VOICE_ENGINE_KV_KEY = "daft.voice.engine"
        const val VOICE_ID_KV_KEY = "daft.voice.voiceId"
        val VOICE_ENGINES: List<String> = listOf("device")
        /** `off` plus the [fit.daft.domain.watch.AutoPauseMode] wire names. */
        val AUTO_PAUSE_MODES: List<String> = listOf("off", "auto", "power", "cadence", "speed")
        const val UNITS_KV_KEY = "daft.ui.units"
        const val LOCALE_KV_KEY = "daft.ui.locale"
        const val THEME_MODE_KV_KEY = "daft.ui.themeMode"
        const val SEED_COLOR_KV_KEY = "daft.ui.seedColor"
        const val MAP_STYLE_KV_KEY = "daft.ui.mapStyle"
        const val MAP_TONE_KV_KEY = "daft.ui.mapTone"
        /** One JSON setting with a key per map provider, like the Capacitor app's mapApiKey. Never logged. */
        const val MAP_KEYS_KV_KEY = "daft.ui.mapApiKey"
        const val MAP_CUSTOM_URL_KV_KEY = "daft.ui.mapCustomUrl"

        /** The rider's map settings as stored (also read by the app before Settings opens). */
        suspend fun loadMapBasemap(store: DaftStore): fit.daft.ui.maps.MapBasemapSettings = fit.daft.ui.maps.MapBasemapSettings(
            style = fit.daft.ui.maps.MapStyleId.of(store.kvGet(MAP_STYLE_KV_KEY)),
            tone = fit.daft.ui.maps.MapTone.of(store.kvGet(MAP_TONE_KV_KEY)),
            keys = store.kvGet(MAP_KEYS_KV_KEY).orEmpty(),
            customUrl = store.kvGet(MAP_CUSTOM_URL_KV_KEY).orEmpty(),
        )
        const val BACKUP_ON_KV_KEY = "daft.backup.enabled"
        const val BACKUP_INTERVAL_KV_KEY = "daft.backup.intervalH"
        const val BACKUP_FOLDER_KV_KEY = "daft.backup.folderLabel"
        const val BACKUP_LAST_KV_KEY = "daft.backup.lastAt"
        const val INTERVALS_TWO_WAY_KV_KEY = "daft.intervals.twoWayPlanSync"
        const val NOTIFICATIONS_KV_KEY = "daft.notifications.enabled"

        val SEED_COLOR_PRESETS: List<Pair<String, Long>> = listOf(
            "Teal" to 0xFF006874L,
            "Cyan" to 0xFF0E7490L,
            "Emerald" to 0xFF047857L,
            "Amber" to 0xFFB45309L,
            "Crimson" to 0xFFB91C1CL,
            "Indigo" to 0xFF4338CAL,
        )
    }
}
