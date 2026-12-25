package fit.daft.feature.settings

import fit.daft.training.history.RunPower
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonNull
import fit.daft.storage.vault.KeyVaultError
import fit.daft.connectors.IntervalsMappers
import fit.daft.connectors.GarminMappers
import fit.daft.ui.designsystem.i18n.DaftStrings
import fit.daft.ui.designsystem.DaftPalette
import fit.daft.sync.background.ScheduledBackupCoordinator
import fit.daft.sync.background.NotifySettings
import fit.daft.sync.background.NotifyPermission
import fit.daft.domain.fuelling.Fuelling
import fit.daft.domain.partner.PartnerMode
import fit.daft.sync.background.NotifyStore
import fit.daft.ui.designsystem.DaftUnits
import fit.daft.domain.powermatch.PowerMatchPrefs
import fit.daft.ai.coach.CoachContract
import fit.daft.protocol.ProtocolValidation
import fit.daft.protocol.crypto.CryptoPrimitives
import fit.daft.protocol.crypto.Nip19
import fit.daft.protocol.crypto.Nip49
import fit.daft.storage.db.DaftStore
import fit.daft.storage.vault.ConnectorVault
import fit.daft.storage.vault.VaultKeyValue
import fit.daft.sync.background.BackgroundSettingsStore
import fit.daft.sync.identity.DaftIdentityManager
import fit.daft.ui.designsystem.DaftThemeMode
import fit.daft.ui.designsystem.i18n.DaftLocale
import fit.daft.ui.designsystem.i18n.DaftLocaleController
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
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
 * - Sign requests always re-grade locally and flag any mismatch against untrusted claims;
 *   signing executes only on explicit user approval.
 */
class SettingsController(
    private val store: DaftStore,
    private val vaultStorage: VaultKeyValue,
    private val identityManager: DaftIdentityManager,
    private val connectorVault: ConnectorVault,
    private val backgroundSettingsStore: BackgroundSettingsStore,
    private val localeController: DaftLocaleController,
    private val riderId: String = "default",
    private val availableRiders: List<String> = listOf("default"),
    private val garminSyncAction: (suspend () -> Result<String>)? = null,
    private val garminHistoryAction: (suspend (String) -> Result<String>)? = null,
    private val intervalsSyncAction: (suspend () -> Result<String>)? = null,
    private val brandActions: BrandActions? = null,
    /** Long-lived scope for intents (connector syncs outlive the Settings screen); null = caller's scope. */
    private val actionScope: CoroutineScope? = null,
    private val aiGrantStore: AiAccessGrantStore? = null,
    private val exportLogN: Int = Nip49.DEFAULT_LOG_N,
    private val onThemeChanged: ((DaftThemeMode, DaftPalette, Long) -> Unit)? = null,
    private val onPowerMatchChanged: ((Boolean) -> Unit)? = null,
    private val onRideBehaviourChanged: ((RideBehaviourState) -> Unit)? = null,
    private val onProfileChanged: ((RiderProfileState) -> Unit)? = null,
    private val notifyPermission: () -> NotifyPermission = { NotifyPermission.UNSUPPORTED },
    private val askNotifyPermission: suspend () -> Unit = {},
    /** The interval or the reminder's time changed: a platform that planned the next run plans it again. */
    private val onBackgroundChanged: () -> Unit = {},
    private val runsWhenClosed: Boolean = false,
    private val nowMs: () -> Long = { CryptoPrimitives.currentEpochSeconds() * 1000L },
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
        explicitNulls = false
    }

    private val _state = MutableStateFlow(SettingsUiState(isLoading = true))
    val state: StateFlow<SettingsUiState> = _state.asStateFlow()

    /** Distances in the gear editor are typed in the rider's units. */
    private val units: DaftUnits get() = DaftUnits.of(_state.value.rideBehaviour.units)

    private val notifyStore = NotifyStore(vaultStorage)

    private fun tr(key: String, params: Map<String, Any?> = emptyMap()): String = DaftStrings.t(key, params, localeController.locale)

    private fun say(key: String, params: Map<String, Any?> = emptyMap()) =
        _state.update { it.copy(statusMessage = tr(key, params), errorMessage = null) }

    private fun fail(key: String) = _state.update { it.copy(errorMessage = tr(key)) }

    /**
     * The notifications switch of the rider's background jobs. Earlier versions wrote it where no job
     * read it: a rider who had turned it off there gets that choice now.
     */
    private suspend fun notifySettings(): NotifySettings {
        val old = store.kvGet(NOTIFICATIONS_KV_KEY)
        if (old != null) {
            if (old == "false") notifyStore.setSettings(notifyStore.settings().copy(on = false))
            store.kvDelete(NOTIFICATIONS_KV_KEY)
        }
        return notifyStore.settings()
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

        val bg = backgroundSettingsStore.getSettings()
        val twoWay = store.kvGet(INTERVALS_TWO_WAY_KV_KEY)?.toBooleanStrictOrNull() ?: true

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
            runningPower = store.kvGet(RunPower.KEY)?.toIntOrNull(),
            runningPowerEstimate = RunPower.decode(store.kvGet(RunPower.ESTIMATE_KEY)),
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
            soundVolume = store.kvGet(VOLUME_KV_KEY)?.toIntOrNull()?.coerceIn(0, 100) ?: 0,
            autoStart = store.kvGet(AUTO_START_KV_KEY)?.toBooleanStrictOrNull() ?: true,
            autoPauseKmh = store.kvGet(AUTO_PAUSE_KMH_KV_KEY)?.toDoubleOrNull() ?: 3.0,
            speedFrom = store.kvGet(SPEED_FROM_KV_KEY)?.takeIf { it == "speed" } ?: "power",
        )
        val backup = BackupScheduleState(
            every = backupEvery(store),
            lastBackupAt = store.kvGet(BACKUP_LAST_KV_KEY)?.toLongOrNull(),
            lastSize = store.kvGet(ScheduledBackupCoordinator.LAST_SIZE_KV_KEY)?.toLongOrNull(),
            lastError = store.kvGet(ScheduledBackupCoordinator.LAST_ERROR_KV_KEY)?.ifBlank { null },
        )
        val savedLocale = store.kvGet(LOCALE_KV_KEY)?.let { DaftLocale.normalize(it) } ?: localeController.locale
        localeController.select(savedLocale)

        val savedTheme = store.kvGet(THEME_MODE_KV_KEY)?.let { name ->
            DaftThemeMode.entries.firstOrNull { it.name.equals(name, ignoreCase = true) }
        } ?: _state.value.themeMode
        val savedSeed = store.kvGet(SEED_COLOR_KV_KEY)?.toLongOrNull() ?: _state.value.seedColorArgb
        val palette = loadPalette(store)
        val notify = notifySettings()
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
                garmin = garminStatus(it.garmin),
                intervals = intervalsStatus(it.intervals).copy(twoWayPlanSync = twoWay),
                brands = brandActions?.offered.orEmpty().associateWith { s -> brandStatus(s, it.brands[s] ?: ConnectorUiStatus()) },
                aiAccessAvailable = aiAvailable,
                aiGrants = aiGrants,
                oneTimeAiToken = null,
                bgSettings = bg,
                notify = notify,
                notifyPermission = notifyPermission(),
                lastBackgroundRun = backgroundSettingsStore.getLastRun(),
                runsWhenClosed = runsWhenClosed,
                profile = profile,
                rideBehaviour = rideBehaviour,
                locale = savedLocale,
                themeMode = savedTheme,
                palette = palette,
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
            is SettingsIntent.SetBackupEvery -> {
                store.kvPut(BACKUP_ON_KV_KEY, (intent.every != "off").toString())
                if (intent.every != "off") store.kvPut(BACKUP_INTERVAL_KV_KEY, if (intent.every == "daily") "24" else "168")
                _state.update { it.copy(backup = it.backup.copy(every = intent.every)) }
            }

            is SettingsIntent.SaveGarminCredentials -> {
                saveGarminCredentials(intent.apiKey, intent.expiresOn)
                if (intent.thenSync && _state.value.garmin.connected) runGarminSync()
            }
            SettingsIntent.ClearGarminCredentials -> {
                connectorVault.wipeCredentials("garmin")
                _state.update { it.copy(garmin = garminStatus()) }
                say("kmp.settings.disconnected", mapOf("service" to "Garmin"))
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
                _state.update { it.copy(intervals = intervalsStatus().copy(twoWayPlanSync = it.intervals.twoWayPlanSync)) }
                say("kmp.settings.disconnected", mapOf("service" to "intervals.icu"))
            }
            SettingsIntent.SyncIntervalsNow -> runIntervalsSync()
            is SettingsIntent.ConnectBrand -> connectBrand(intent)
            SettingsIntent.CancelConnectBrand -> brandActions?.cancelConnect()
            is SettingsIntent.DisconnectBrand -> brandActions?.let { brands ->
                brands.disconnect(intent.service)
                setBrand(intent.service) { brandStatus(intent.service) }
                say("kmp.settings.disconnected", mapOf("service" to brands.titleOf(intent.service)))
            }
            is SettingsIntent.SyncBrand -> syncBrand(intent.service)
            is SettingsIntent.ToggleIntervalsTwoWayPlanSync -> {
                store.kvPut(INTERVALS_TWO_WAY_KV_KEY, intent.enabled.toString())
                _state.update { it.copy(intervals = it.intervals.copy(twoWayPlanSync = intent.enabled)) }
            }

            SettingsIntent.OpenCreateAiGrantDialog -> _state.update { it.copy(showCreateAiGrantDialog = true) }
            SettingsIntent.DismissCreateAiGrantDialog -> _state.update { it.copy(showCreateAiGrantDialog = false) }
            is SettingsIntent.CreateAiGrant -> createAiGrant(intent.name, intent.scopes)
            SettingsIntent.DismissOneTimeAiToken -> _state.update { it.copy(oneTimeAiToken = null, aiConnectCommand = null, showCreateAiGrantDialog = false) }
            is SettingsIntent.RevokeAiGrant -> revokeAiGrant(intent.id)

            is SettingsIntent.UpdateBackgroundSettings -> {
                val saved = backgroundSettingsStore.setSettings(intent.settings)
                _state.update { it.copy(bgSettings = saved) }
                onBackgroundChanged()
            }
            is SettingsIntent.UpdateNotifications -> {
                val before = _state.value.notify
                notifyStore.setSettings(intent.settings)
                val saved = notifyStore.settings()
                _state.update { it.copy(notify = saved) }
                onBackgroundChanged()
                // Switched on: the platform asks the first time.
                val turnedOn = saved.on && (!before.on || saved.kinds.any { (kind, on) -> on && before.kinds[kind] == false })
                if (turnedOn && notifyPermission() != NotifyPermission.GRANTED) allowNotifications()
            }
            SettingsIntent.AllowNotifications -> allowNotifications()

            is SettingsIntent.SaveProfile -> saveProfile(intent.profile)
            is SettingsIntent.UpdateRideBehaviour -> saveRideBehaviour(intent.behaviour)
            is SettingsIntent.SelectLocale -> selectLocale(intent.locale)
            is SettingsIntent.SelectThemeMode -> {
                store.kvPut(THEME_MODE_KV_KEY, intent.mode.name)
                _state.update { it.copy(themeMode = intent.mode) }
                onThemeChanged?.invoke(intent.mode, _state.value.palette, _state.value.seedColorArgb)
            }
            is SettingsIntent.SelectPalette -> {
                store.kvPut(PALETTE_KV_KEY, intent.palette.id)
                _state.update { it.copy(palette = intent.palette) }
                onThemeChanged?.invoke(_state.value.themeMode, intent.palette, _state.value.seedColorArgb)
            }
            is SettingsIntent.SelectSeedColor -> {
                store.kvPut(SEED_COLOR_KV_KEY, intent.argb.toString())
                _state.update { it.copy(seedColorArgb = intent.argb) }
                onThemeChanged?.invoke(_state.value.themeMode, _state.value.palette, intent.argb)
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
            fail("kmp.settings.needPassphrase")
            return
        }
        runCatching { identityManager.exportBackup(passphrase, logN = exportLogN) }
            .onSuccess { ncryptsec ->
                _state.update { it.copy(exportedNcryptsec = ncryptsec) }
                say("kmp.settings.keyReady")
            }
            .onFailure { fail("kmp.settings.keyExportFailed") }
    }

    private suspend fun recoverAccount(ncryptsec: String, passphrase: String) {
        if (ncryptsec.isBlank() || passphrase.isEmpty()) {
            fail("kmp.settings.needKeyAndPassphrase")
            return
        }
        runCatching {
            val imported = identityManager.importBackup(ncryptsec.trim(), passphrase, maxLogNOverride = exportLogN.coerceAtLeast(Nip49.MAX_LOG_N))
            imported.wipe()
        }.onSuccess {
            _state.update { it.copy(showRecoverDialog = false) }
            load()
            say("kmp.settings.recovered")
        }.onFailure { t ->
            fail(if (t is KeyVaultError) "rider.vaultUnavailable" else "welcome.mismatch")
        }
    }

    private suspend fun saveGarminCredentials(apiKey: String, expiresOn: String?) {
        val clean = apiKey.trim()
        if (clean.isEmpty()) {
            fail("kmp.settings.needApiKey")
            return
        }
        runCatching {
            val secrets = buildJsonObject { put("apiKey", clean) }
            val meta = buildJsonObject {
                put("expiresOn", expiresOn?.takeIf { it.isNotBlank() })
                newKey()
            }
            connectorVault.saveCredentials("garmin", secrets, meta)
        }.onSuccess {
            _state.update { it.copy(garmin = garminStatus(it.garmin)) }
            say("kmp.settings.keySaved", mapOf("service" to "Garmin"))
        }.onFailure { t ->
            fail("kmp.settings.sealFailed")
        }
    }

    private suspend fun saveIntervalsCredentials(apiKey: String, athleteId: String) {
        val clean = apiKey.trim()
        if (clean.isEmpty()) {
            fail("kmp.settings.needApiKey")
            return
        }
        val cleanAthlete = athleteId.trim().ifBlank { "0" }
        runCatching {
            val secrets = buildJsonObject { put("apiKey", clean) }
            val meta = buildJsonObject {
                put("athleteId", cleanAthlete)
                newKey()
            }
            connectorVault.saveCredentials("intervals", secrets, meta)
        }.onSuccess {
            _state.update { it.copy(intervals = intervalsStatus(it.intervals)) }
            say("kmp.settings.keySaved", mapOf("service" to "intervals.icu"))
        }.onFailure { t ->
            fail("kmp.settings.sealFailed")
        }
    }

    /** A key just typed in starts clean: what the old one ran into no longer counts. */
    private fun JsonObjectBuilder.newKey() {
        put("revoked", false)
        put("lastError", JsonNull)
        put("rateLimitedUntil", JsonNull)
    }

    /** The connection as the vault's metadata has it; what is only in the screen ([now]) stays. */
    private fun garminStatus(now: ConnectorUiStatus = ConnectorUiStatus()): ConnectorUiStatus {
        val s = GarminMappers.computeStatus(connectorVault.getMeta("garmin"), nowMs())
        return now.copy(
            connected = s.connected, state = s.state, expiresOn = s.expiresOn, daysRemaining = s.daysRemaining,
            retryAt = s.rateLimitedUntil, lastSyncAt = s.lastSyncAt, lastError = s.lastError, history = garminHistory(),
        )
    }

    private fun intervalsStatus(now: ConnectorUiStatus = ConnectorUiStatus()): ConnectorUiStatus {
        val s = IntervalsMappers.computeStatus(connectorVault.getMeta("intervals"), nowMs())
        return now.copy(
            connected = s.connected, state = s.state, athleteId = s.athleteId,
            retryAt = s.rateLimitedUntil, lastSyncAt = s.lastSyncAt, lastError = s.lastError,
        )
    }

    private fun brandStatus(service: String, now: ConnectorUiStatus = ConnectorUiStatus()): ConnectorUiStatus {
        val s = brandActions?.status(service) ?: return now
        return now.copy(connected = s.connected, state = s.state, retryAt = s.rateLimitedUntil, lastSyncAt = s.lastSyncAt, lastError = s.lastError)
    }

    private fun setBrand(service: String, change: (ConnectorUiStatus) -> ConnectorUiStatus) =
        _state.update { it.copy(brands = it.brands + (service to change(it.brands[service] ?: ConnectorUiStatus()))) }

    private suspend fun connectBrand(intent: SettingsIntent.ConnectBrand) {
        val brands = brandActions ?: return
        setBrand(intent.service) { it.copy(connecting = true, lastError = null, lastResult = null) }
        try {
            brands.connect(intent.service, intent.clientId, intent.clientSecret)
        } catch (e: CancellationException) {
            setBrand(intent.service) { brandStatus(intent.service, it).copy(connecting = false) }
            currentCoroutineContext().ensureActive()
            return
        } catch (e: Exception) {
            setBrand(intent.service) { brandStatus(intent.service, it).copy(connecting = false, lastError = e.message ?: tr("kmp.settings.syncFailed")) }
            return
        }
        setBrand(intent.service) { brandStatus(intent.service, it).copy(connecting = false) }
        syncBrand(intent.service)
    }

    private suspend fun syncBrand(service: String) {
        val brands = brandActions ?: return
        setBrand(service) { it.copy(syncing = true) }
        try {
            val line = brands.sync(service)
            setBrand(service) { brandStatus(service, it).copy(syncing = false, lastResult = line) }
            _state.update { it.copy(statusMessage = line) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            setBrand(service) { brandStatus(service, it).copy(syncing = false, lastError = e.message ?: tr("kmp.settings.syncFailed"), lastResult = null) }
        }
    }

    private suspend fun allowNotifications() {
        askNotifyPermission()
        _state.update { it.copy(notifyPermission = notifyPermission()) }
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
            _state.update { it.copy(garmin = garminStatus(it.garmin).copy(syncing = false, lastSyncAt = nowMs(), lastError = null, lastResult = msg), statusMessage = msg) }
        }.onFailure { t ->
            _state.update { it.copy(garmin = garminStatus(it.garmin).copy(syncing = false, lastError = t.message ?: tr("kmp.settings.syncFailed"), lastResult = null), errorMessage = t.message) }
        }
    }

    private suspend fun runIntervalsSync() {
        val action = intervalsSyncAction ?: run {
            _state.update { it.copy(statusMessage = "intervals.icu sync handler not attached") }
            return
        }
        _state.update { it.copy(intervals = it.intervals.copy(syncing = true)) }
        action().onSuccess { msg ->
            _state.update { it.copy(intervals = intervalsStatus(it.intervals).copy(syncing = false, lastSyncAt = nowMs(), lastError = null, lastResult = msg), statusMessage = msg) }
        }.onFailure { t ->
            _state.update { it.copy(intervals = intervalsStatus(it.intervals).copy(syncing = false, lastError = t.message ?: tr("kmp.settings.syncFailed"), lastResult = null), errorMessage = t.message) }
        }
    }

    private fun createAiGrant(name: String, scopes: List<String>) {
        val store = aiGrantStore ?: run {
            fail("kmp.settings.aiDesktopOnly")
            return
        }
        val cleanScopes = scopes.filter { it in CoachContract.SCOPES }
        runCatching { store.create(name.trim(), cleanScopes, riderId) }
            .onSuccess { created ->
                _state.update {
                    it.copy(
                        aiGrants = store.list(riderId),
                        oneTimeAiToken = created.oneTimeToken,
                        aiConnectCommand = store.connectCommand(created.oneTimeToken),
                        showCreateAiGrantDialog = true,
                        errorMessage = null,
                        statusMessage = tr("kmp.settings.aiCreated"),
                    )
                }
            }
            .onFailure { t ->
                _state.update { it.copy(errorMessage = t.message ?: tr("kmp.settings.aiFailed")) }
            }
    }

    private fun revokeAiGrant(id: String) {
        val store = aiGrantStore ?: return
        store.revoke(id, riderId)
        _state.update {
            it.copy(
                aiGrants = store.list(riderId),
                oneTimeAiToken = null,
                aiConnectCommand = null,
                statusMessage = tr("kmp.settings.aiRevoked"),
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
        kvPutOrDelete(RunPower.KEY, profile.runningPower?.coerceIn(RunPower.RANGE))
        _state.update { it.copy(profile = profile, statusMessage = tr("kmp.settings.profileSaved")) }
        onProfileChanged?.invoke(profile)
    }

    private suspend fun kvPutOrDelete(key: String, value: Int?) {
        if (value != null) store.kvPut(key, value.toString()) else store.kvDelete(key)
    }

    private suspend fun saveRideBehaviour(b: RideBehaviourState) {
        val norm = b.copy(
            voiceCoachTone = b.voiceCoachTone.coerceIn(1, 5),
            voiceCoachChattiness = b.voiceCoachChattiness.coerceIn(0, 3),
            autoPauseMode = b.autoPauseMode.takeIf { it in AUTO_PAUSE_MODES } ?: "auto",
            units = if (b.units == "imperial") "imperial" else "metric",
            voiceEngine = b.voiceEngine.takeIf { it in VOICE_ENGINES } ?: "device",
            partnerSpeedKmh = b.partnerSpeedKmh.coerceIn(5.0, 80.0),
            soundVolume = b.soundVolume.coerceIn(0, 100),
            autoPauseKmh = b.autoPauseKmh.coerceIn(0.0, 30.0),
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
        store.kvPut(VOLUME_KV_KEY, norm.soundVolume.toString())
        store.kvPut(AUTO_START_KV_KEY, norm.autoStart.toString())
        store.kvPut(AUTO_PAUSE_KMH_KV_KEY, norm.autoPauseKmh.toString())
        store.kvPut(SPEED_FROM_KV_KEY, norm.speedFrom)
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
        const val VOLUME_KV_KEY = "daft.ride.volume"
        const val AUTO_START_KV_KEY = "daft.ride.autoStart"
        const val AUTO_PAUSE_KMH_KV_KEY = "daft.ride.autoPauseKmh"
        const val SPEED_FROM_KV_KEY = "daft.ride.speedFrom"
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
        const val PALETTE_KV_KEY = "daft.ui.palette"
        /** Saved instead of a colour: take the one of the phone's wallpaper, whatever it becomes. */
        const val SEED_FROM_WALLPAPER = 0L
        const val SEED_COLOR_KV_KEY = "daft.ui.seedColor"

        /** The rider's palette. Earlier versions had only the seed colour, so a stored one means Material You. */
        suspend fun loadPalette(store: DaftStore): DaftPalette = DaftPalette.of(store.kvGet(PALETTE_KV_KEY))
            ?: if (store.kvGet(SEED_COLOR_KV_KEY) != null) DaftPalette.MATERIAL else DaftPalette.DEFAULT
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
        /** `off`, `daily` or `weekly` (also without a choice yet). */
        suspend fun backupEvery(store: DaftStore): String = when {
            store.kvGet(BACKUP_ON_KV_KEY) == "false" -> "off"
            (store.kvGet(BACKUP_INTERVAL_KV_KEY)?.toIntOrNull() ?: 168) < 168 -> "daily"
            else -> "weekly"
        }

        const val BACKUP_ON_KV_KEY = "daft.backup.enabled"
        const val BACKUP_INTERVAL_KV_KEY = "daft.backup.intervalH"
        const val BACKUP_LAST_KV_KEY = "daft.backup.lastAt"
        const val INTERVALS_TWO_WAY_KV_KEY = "daft.intervals.twoWayPlanSync"
        const val NOTIFICATIONS_KV_KEY = "daft.notifications.enabled"

        val SEED_COLOR_PRESETS: List<Pair<String, Long>> = listOf(
            "kmp.colour.teal" to 0xFF006874L,
            "kmp.colour.cyan" to 0xFF0E7490L,
            "kmp.colour.emerald" to 0xFF047857L,
            "kmp.colour.amber" to 0xFFB45309L,
            "kmp.colour.crimson" to 0xFFB91C1CL,
            "kmp.colour.indigo" to 0xFF4338CAL,
        )
    }
}
