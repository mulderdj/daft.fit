package fit.daft.feature.devices

import fit.daft.ui.designsystem.i18n.DaftStrings
import fit.daft.hardware.ble.BleLog
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.builtins.MapSerializer
import fit.daft.domain.powermatch.PowerMatchPrefs
import fit.daft.domain.model.ControlMode as DomainControlMode
import fit.daft.domain.powermatch.PowerMatchActivationState
import fit.daft.domain.powermatch.isExternalPowerActive
import fit.daft.domain.spindown.SpinDown
import fit.daft.domain.spindown.SpinDownEntry
import fit.daft.hardware.ble.BleAdvertisement
import fit.daft.hardware.ble.BleDeviceManager
import fit.daft.hardware.ble.BleRoleFilters
import fit.daft.hardware.ble.BleTransport
import fit.daft.hardware.ble.ConnectionStatus
import fit.daft.hardware.ble.SensorEvent
import fit.daft.hardware.ble.SensorRole
import fit.daft.training.history.KeyValueStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Sensor pairing, role assignment, dropout recovery, Power Match eligibility,
 * and FTMS spin-down calibration controller backed by `:core:hardware`'s [BleDeviceManager].
 */
class DevicesController(
    private val scope: CoroutineScope,
    private val bleManager: BleDeviceManager,
    private val transport: BleTransport,
    private val kvStore: KeyValueStore,
    private val onPowerMatchChanged: (Boolean) -> Unit = {},
    private val todayLocalIso: () -> String = { "2026-01-01" },
    private val json: Json = Json { ignoreUnknownKeys = true; encodeDefaults = true },
) {
    @Serializable
    private data class StoredSpinDown(
        val name: String = "",
        val every: Int = 0,
        val rides: Int = 0,
        val at: String? = null,
    )

    /** Texts in the rider's language; the app sets it. */
    var text: (key: String, params: Map<String, Any?>) -> String = { key, params -> DaftStrings.t(key, params) }

    /** Shows a short message over whatever page is open; the app sets it. */
    var onMessage: (String) -> Unit = {}

    private fun tr(key: String, vararg params: Pair<String, Any?>): String = text(key, params.toMap())

    /** The trainer the ride being recorded counts for: the last one connected since the ride before. */
    private var rideTrainer: Pair<String, String>? = null

    private val roleById: Map<String, SensorRole> = SensorRole.entries.associateBy { it.identifier }
    private val savedSensors = LinkedHashMap<SensorRole, SavedSensorRecord>()

    private val _state = MutableStateFlow(buildInitialState())
    val state: StateFlow<DevicesUiState> = _state.asStateFlow()

    private var eventJob: Job? = null
    private var scanJob: Job? = null

    init {
        eventJob = scope.launch {
            bleManager.events.collect { handleSensorEvent(it) }
        }
    }

    private fun buildInitialState(): DevicesUiState {
        loadSavedSensors()
        val autoReconnect = kvStore.getString(AUTO_RECONNECT_KV_KEY)?.toBooleanStrictOrNull() ?: true
        val pmEnabled = kvStore.getString(POWER_MATCH_KV_KEY) == "true"
        val entry = currentTrainer()?.let { (id, name) -> trainerEntry(id, name) }
        val roleMap = SensorRole.entries.associateWith { role ->
            val saved = savedSensors[role]
            SensorRoleUiState(
                role = role,
                status = bleManager.session(role).status.value,
                savedDeviceId = saved?.deviceId,
                savedDeviceName = saved?.name,
                supportsSpinDown = role == SensorRole.CONTROLLABLE && bleManager.controllable.supportsFtmsControl,
            )
        }
        return DevicesUiState(
            bleAvailable = transport.isAvailable(),
            roles = roleMap,
            autoReconnectEnabled = autoReconnect,
            powerMatchEnabled = pmEnabled,
            spinDown = SpinDownUiState(
                reminderEntry = entry,
                reminderDue = SpinDown.reminderDue(entry),
            ),
        )
    }

    fun dispose() {
        scanJob?.cancel()
        scanJob = null
        eventJob?.cancel()
        eventJob = null
    }

    fun dispatch(intent: DevicesIntent) {
        scope.launch { handleIntent(intent) }
    }

    suspend fun handleIntent(intent: DevicesIntent) {
        when (intent) {
            is DevicesIntent.StartScan -> startScan(intent.role)
            DevicesIntent.StopScan -> stopScan()
            is DevicesIntent.ConnectDevice -> connectDevice(intent.role, intent.deviceId, intent.name)
            is DevicesIntent.DisconnectRole -> disconnectRole(intent.role)
            is DevicesIntent.ForgetRole -> forgetRole(intent.role)
            is DevicesIntent.SetAutoReconnect -> setAutoReconnect(intent.enabled)
            DevicesIntent.ReconnectSaved -> reconnectSaved()
            is DevicesIntent.SetPowerMatchEnabled -> setPowerMatchEnabled(intent.enabled)
            DevicesIntent.OpenSpinDown -> _state.update { it.copy(showSpinDownDialog = true) }
            DevicesIntent.CloseSpinDown -> {
                if (_state.value.spinDown.phase in setOf(SpinDownPhase.REQUESTING, SpinDownPhase.PEDAL_UP, SpinDownPhase.COASTING)) {
                    bleManager.controllable.cancelSpinDown()
                }
                _state.update { it.copy(showSpinDownDialog = false, spinDown = it.spinDown.copy(phase = SpinDownPhase.IDLE, message = null)) }
            }
            DevicesIntent.StartSpinDown -> startSpinDown()
            DevicesIntent.CancelSpinDown -> cancelSpinDown()
            DevicesIntent.CycleSpinDownReminder -> cycleSpinDownReminder()
            is DevicesIntent.SetSpinDownReminder -> setSpinDownReminder(intent.every)
            DevicesIntent.MarkSpinDownDone -> {
                markSpinDownDone()
                onMessage(tr("kmp.devices.spinDownMarked"))
            }
            is DevicesIntent.ChooseSource -> chooseSource(intent.metric, intent.identifier)
            DevicesIntent.DismissError -> _state.update { it.copy(errorMessage = null) }
        }
    }

    fun startScan(role: SensorRole) {
        stopScan()
        if (!transport.isAvailable()) {
            _state.update { it.copy(bleAvailable = false, errorMessage = tr("kmp.devices.noBluetooth")) }
            return
        }
        val filter = BleRoleFilters.forRole(role)
        val seen = LinkedHashMap<String, BleAdvertisement>()
        _state.update {
            it.copy(
                bleAvailable = true,
                scanning = true,
                scanRole = role,
                discoveredDevices = emptyList(),
                errorMessage = null,
            )
        }
        scanJob = scope.launch {
            runCatching {
                transport.scan(filter).collect { ad ->
                    seen[ad.id] = ad
                    _state.update { it.copy(discoveredDevices = seen.values.toList()) }
                }
            }.onFailure { err ->
                _state.update { it.copy(scanning = false, errorMessage = tr("kmp.devices.scanFailed", "why" to err.message.orEmpty())) }
            }
        }
    }

    fun stopScan() {
        scanJob?.cancel()
        scanJob = null
        _state.update { it.copy(scanning = false, scanRole = null) }
    }

    suspend fun connectDevice(role: SensorRole, deviceId: String, name: String?): Boolean {
        stopScan()
        updateRole(role) { it.copy(status = ConnectionStatus.CONNECTING, deviceId = deviceId, deviceName = name ?: it.deviceName) }
        val ok = bleManager.session(role).connect(deviceId, advertisedName = name)
        if (ok) {
            val resolvedName = bleManager.session(role).connectedDeviceName ?: name ?: deviceId
            savedSensors[role] = SavedSensorRecord(roleKey = role.key, deviceId = deviceId, name = resolvedName)
            persistSavedSensors()
            if (role == SensorRole.CONTROLLABLE) {
                val entry = trainerEntry(deviceId, resolvedName)
                rideTrainer = deviceId to resolvedName
                saveEntry(deviceId, entry)
                if (SpinDown.reminderDue(entry)) onMessage(tr("spin.due", "n" to entry.rides))
            }
            updateRole(role) {
                it.copy(
                    status = ConnectionStatus.CONNECTED,
                    deviceId = deviceId,
                    deviceName = resolvedName,
                    savedDeviceId = deviceId,
                    savedDeviceName = resolvedName,
                    isDroppedOut = false,
                    supportsSpinDown = role == SensorRole.CONTROLLABLE && bleManager.controllable.supportsFtmsControl,
                )
            }
        } else {
            updateRole(role) { it.copy(status = ConnectionStatus.DISCONNECTED) }
            _state.update { it.copy(errorMessage = tr("kmp.devices.noConnection", "name" to (name ?: deviceId))) }
        }
        refreshPowerMatchAndDropouts()
        return ok
    }

    suspend fun disconnectRole(role: SensorRole) {
        bleManager.session(role).disconnect()
        updateRole(role) {
            it.copy(
                status = ConnectionStatus.DISCONNECTED,
                isDroppedOut = false,
                liveValueText = null,
                batteryPercent = null,
                supportsSpinDown = false,
            )
        }
        refreshPowerMatchAndDropouts()
    }

    suspend fun forgetRole(role: SensorRole) {
        disconnectRole(role)
        savedSensors.remove(role)
        persistSavedSensors()
        updateRole(role) {
            it.copy(
                savedDeviceId = null,
                savedDeviceName = null,
                deviceId = null,
                deviceName = null,
            )
        }
        refreshPowerMatchAndDropouts()
    }

    private fun setAutoReconnect(enabled: Boolean) {
        kvStore.putString(AUTO_RECONNECT_KV_KEY, enabled.toString())
        _state.update { it.copy(autoReconnectEnabled = enabled) }
    }

    suspend fun reconnectSaved() {
        val map = savedSensors.mapValues { it.value.deviceId }
        if (map.isEmpty()) return
        bleManager.reconnectSaved(map)
        refreshPowerMatchAndDropouts()
    }

    private fun setPowerMatchEnabled(enabled: Boolean) {
        kvStore.putString(POWER_MATCH_KV_KEY, enabled.toString())
        _state.update { it.copy(powerMatchEnabled = enabled) }
        onPowerMatchChanged(enabled)
        refreshPowerMatchAndDropouts()
    }

    suspend fun startSpinDown(): Boolean {
        _state.update {
            it.copy(
                showSpinDownDialog = true,
                spinDown = it.spinDown.copy(
                    phase = SpinDownPhase.REQUESTING,
                    message = tr("kmp.devices.requestingSpinDownControl"),
                ),
            )
        }
        val ok = bleManager.controllable.startSpinDown()
        if (!ok) {
            _state.update {
                it.copy(
                    spinDown = it.spinDown.copy(
                        phase = SpinDownPhase.ERROR,
                        message = tr("kmp.devices.spinDownRefused"),
                    ),
                )
            }
        }
        return ok
    }

    suspend fun cancelSpinDown() {
        bleManager.controllable.cancelSpinDown()
        _state.update {
            it.copy(
                spinDown = it.spinDown.copy(
                    phase = SpinDownPhase.IDLE,
                    targetSpeedLowKmh = null,
                    targetSpeedHighKmh = null,
                    message = null,
                ),
            )
        }
    }

    private fun cycleSpinDownReminder() {
        val (id, name) = currentTrainer() ?: return
        setSpinDownReminder(SpinDown.nextSetting(trainerEntry(id, name).every))
    }

    private fun setSpinDownReminder(every: Int) {
        if (every !in SpinDown.STEPS) return
        val (id, name) = currentTrainer() ?: return
        saveEntry(id, trainerEntry(id, name).copy(every = every))
    }

    /** A spin-down done here or in the trainer maker's app: the count starts again. */
    private fun markSpinDownDone() {
        val (id, name) = currentTrainer() ?: return
        saveEntry(id, SpinDown.markDone(trainerEntry(id, name), todayLocalIso()))
    }

    /** A saved ride of ten minutes or more counts towards its trainer's next spin-down. */
    fun rideSaved(elapsedSec: Double) {
        rideTrainer?.let { (id, name) -> saveEntry(id, SpinDown.recordSavedRide(trainerEntry(id, name), elapsedSec)) }
        rideTrainer = bleManager.controllable.connectedDeviceId?.let { it to bleManager.controllable.connectedDeviceName.orEmpty() }
    }

    /** The connected trainer, or else the saved one: its id and name. */
    private fun currentTrainer(): Pair<String, String>? {
        val connected = bleManager.controllable.takeIf { it.status.value == ConnectionStatus.CONNECTED }
        val id = connected?.connectedDeviceId
        if (id != null) return id to connected.connectedDeviceName.orEmpty()
        return savedSensors[SensorRole.CONTROLLABLE]?.let { it.deviceId to it.name }
    }

    private fun saveEntry(id: String, entry: SpinDownEntry) {
        persistSpinDownEntry(id, entry)
        if (currentTrainer()?.first.let { it == null || it == id }) {
            _state.update { it.copy(spinDown = it.spinDown.copy(reminderEntry = entry, reminderDue = SpinDown.reminderDue(entry))) }
        }
    }

    private fun handleSensorEvent(event: SensorEvent) {
        val role = roleById[event.identifier] ?: return
        when (event) {
            is SensorEvent.StatusChanged -> {
                updateRole(role) {
                    it.copy(
                        status = event.status,
                        isDroppedOut = if (event.status == ConnectionStatus.CONNECTED) false else it.isDroppedOut,
                        supportsSpinDown = role == SensorRole.CONTROLLABLE && bleManager.controllable.supportsFtmsControl,
                    )
                }
                if (event.status != ConnectionStatus.CONNECTED) dropProvider(event.identifier)
                resolveSources()
                refreshPowerMatchAndDropouts()
            }
            is SensorEvent.Lost -> {
                updateRole(role) { it.copy(isDroppedOut = true) }
                refreshPowerMatchAndDropouts()
            }
            is SensorEvent.NameResolved -> {
                updateRole(role) { it.copy(deviceName = event.name, isDroppedOut = false) }
            }
            is SensorEvent.Battery -> {
                updateRole(role) { it.copy(batteryPercent = event.percent) }
            }
            is SensorEvent.Power -> {
                updateRole(role) { it.copy(liveValueText = "${event.watts} W") }
                provide("power", event.identifier, event.watts.toDouble())
            }
            is SensorEvent.HeartRate -> {
                updateRole(role) { it.copy(liveValueText = "${event.bpm} bpm") }
                provide("heartRate", event.identifier, event.bpm.toDouble())
            }
            is SensorEvent.Cadence -> {
                updateRole(role) { it.copy(liveValueText = "${event.rpm} rpm") }
                provide("cadence", event.identifier, event.rpm.toDouble())
            }
            is SensorEvent.Speed -> {
                val kmh = event.mps * 3.6
                provide("speed", event.identifier, event.mps)
                updateRole(role) { it.copy(liveValueText = "${formatOneDecimal(kmh)} km/h") }
                if (role == SensorRole.CONTROLLABLE) {
                    _state.update { it.copy(spinDown = it.spinDown.copy(currentSpeedKmh = kmh)) }
                }
            }
            is SensorEvent.Metric -> {
                val formatted = when (event.name) {
                    "smo2" -> "${formatOneDecimal(event.value)}% SmO2"
                    "coreBodyTemperature" -> "${formatOneDecimal(event.value)} °C"
                    else -> formatOneDecimal(event.value)
                }
                updateRole(role) { it.copy(liveValueText = formatted) }
            }
            is SensorEvent.SpinDownStatus -> handleSpinDownEvent(event)
            else -> Unit
        }
    }

    private fun handleSpinDownEvent(event: SensorEvent.SpinDownStatus) {
        when (event.statusCode) {
            0x01 -> _state.update {
                val low = event.targetSpeedLowKmh ?: it.spinDown.targetSpeedLowKmh
                val high = event.targetSpeedHighKmh ?: it.spinDown.targetSpeedHighKmh
                val targetDesc = if (low != null && high != null) {
                    tr("kmp.devices.pedalTo", "low" to formatOneDecimal(low), "high" to formatOneDecimal(high))
                } else {
                    tr("kmp.devices.pedalSteadily")
                }
                it.copy(
                    spinDown = it.spinDown.copy(
                        phase = SpinDownPhase.PEDAL_UP,
                        targetSpeedLowKmh = low,
                        targetSpeedHighKmh = high,
                        message = targetDesc,
                    ),
                )
            }
            0x04 -> _state.update {
                it.copy(
                    spinDown = it.spinDown.copy(
                        phase = SpinDownPhase.COASTING,
                        message = tr("kmp.devices.stopPedalingAndCoast"),
                    ),
                )
            }
            0x02 -> {
                markSpinDownDone()
                _state.update {
                    it.copy(
                        spinDown = it.spinDown.copy(
                            phase = SpinDownPhase.SUCCESS,
                            message = tr("kmp.devices.calibrationSucceeded"),
                        ),
                    )
                }
            }
            0x03 -> _state.update {
                it.copy(
                    spinDown = it.spinDown.copy(
                        phase = SpinDownPhase.ERROR,
                        message = tr("kmp.devices.spinDownFailed"),
                    ),
                )
            }
        }
    }

    private fun refreshPowerMatchAndDropouts() {
        val cur = _state.value
        val ctrl = bleManager.controllable
        val pm = bleManager.powerMeter
        val eligible = isExternalPowerActive(
            PowerMatchActivationState(
                enabled = true,
                mode = DomainControlMode.ERG,
                target = 100.0,
                controllableConnected = ctrl.status.value == ConnectionStatus.CONNECTED,
                powerMeterConnected = pm.status.value == ConnectionStatus.CONNECTED,
                powerSource = bleManager.sources.sourceOf("power") ?: SensorRole.CONTROLLABLE.identifier,
                controllableId = ctrl.connectedDeviceId,
                powerMeterId = pm.connectedDeviceId,
            ),
        )
        val statusText = when {
            !eligible -> tr("kmp.devices.pmConnect")
            cur.powerMatchEnabled -> tr("kmp.devices.pmActive")
            else -> tr("kmp.devices.pmReady")
        }
        val dropouts = cur.roles.values.filter { it.isDroppedOut }.map { it.role }
        _state.update {
            it.copy(
                powerMatchEligible = eligible,
                powerMatchStatusText = statusText,
                dropoutRoles = dropouts,
            )
        }
    }

    // --- which sensor counts for a measurement ---

    private val chosenSources: MutableMap<String, String> = loadChosenSources()

    private fun loadChosenSources(): MutableMap<String, String> =
        kvStore.getString(SOURCES_KV_KEY)?.let { raw -> runCatching { json.decodeFromString(SOURCES_SERIALIZER, raw) }.getOrNull() }.orEmpty().toMutableMap()

    private fun chooseSource(metric: String, identifier: String) {
        chosenSources[metric] = identifier
        kvStore.putString(SOURCES_KV_KEY, json.encodeToString(SOURCES_SERIALIZER, chosenSources.toMap()))
        resolveSources()
        refreshPowerMatchAndDropouts()
    }

    private fun provide(metric: String, identifier: String, value: Double) {
        val known = _state.value.provided[metric]?.containsKey(identifier) == true
        _state.update { s -> s.copy(provided = s.provided + (metric to (s.provided[metric].orEmpty() + (identifier to value)))) }
        if (!known) resolveSources()
    }

    private fun dropProvider(identifier: String) {
        _state.update { s -> s.copy(provided = s.provided.mapValues { (_, by) -> by - identifier }) }
    }

    /**
     * The rider's choice counts while that sensor is connected. Else the first connected sensor that
     * gives the measurement does, so a cadence sensor or foot pod without a trainer is not left unused.
     */
    private fun resolveSources() {
        for ((metric, preferred) in SOURCE_ORDER) {
            val giving = _state.value.provided[metric].orEmpty().keys.toMutableSet()
            // A power meter counts from the moment it connects, before its first reading.
            if (metric == "power" && bleManager.powerMeter.status.value == ConnectionStatus.CONNECTED) giving += SensorRole.POWER_METER.identifier
            val next = chosenSources[metric]?.takeIf { it in giving } ?: preferred.firstOrNull { it in giving } ?: continue
            if (bleManager.sources.sourceOf(metric) != next) bleManager.sources.assign(metric, next)
        }
        _state.update { it.copy(sources = bleManager.sources.state.value) }
    }

    /** The connection log of every sensor, and its packet recorder. */
    val log: BleLog get() = bleManager.log

    private fun updateRole(role: SensorRole, transform: (SensorRoleUiState) -> SensorRoleUiState) {
        _state.update { cur ->
            val existing = cur.roles[role] ?: SensorRoleUiState(role = role)
            cur.copy(roles = cur.roles + (role to transform(existing)))
        }
    }

    private fun loadSavedSensors() {
        savedSensors.clear()
        val raw = kvStore.getString(SAVED_SENSORS_KV_KEY) ?: return
        runCatching {
            val list = json.decodeFromString(ListSerializer(SavedSensorRecord.serializer()), raw)
            for (rec in list) {
                val role = SensorRole.entries.firstOrNull { it.key == rec.roleKey } ?: continue
                savedSensors[role] = rec
            }
        }
    }

    private fun persistSavedSensors() {
        kvStore.putString(
            SAVED_SENSORS_KV_KEY,
            json.encodeToString(ListSerializer(SavedSensorRecord.serializer()), savedSensors.values.toList()),
        )
    }

    private fun storedSpinDowns(): Map<String, StoredSpinDown> =
        kvStore.getString(SPIN_DOWN_TRAINERS_KV_KEY)
            ?.let { runCatching { json.decodeFromString(SPIN_DOWNS_SERIALIZER, it) }.getOrNull() }.orEmpty()

    /** What is kept for a trainer, or its default. The first versions kept one entry for all trainers. */
    private fun trainerEntry(id: String, name: String): SpinDownEntry {
        val stored = storedSpinDowns()[id] ?: kvStore.getString(SPIN_DOWN_KV_KEY)
            ?.let { runCatching { json.decodeFromString(StoredSpinDown.serializer(), it) }.getOrNull() }
            ?.takeIf { it.name == name }
        return SpinDown.resolveEntry(stored?.let { SpinDownEntry(name = it.name, every = it.every, rides = it.rides, at = it.at) }, name)
    }

    private fun persistSpinDownEntry(id: String, entry: SpinDownEntry) {
        val stored = StoredSpinDown(name = entry.name, every = entry.every, rides = entry.rides, at = entry.at)
        kvStore.putString(SPIN_DOWN_TRAINERS_KV_KEY, json.encodeToString(SPIN_DOWNS_SERIALIZER, storedSpinDowns() + (id to stored)))
    }

    companion object {
        const val SOURCES_KV_KEY: String = "daft.devices.sources.v1"
        private val SOURCES_SERIALIZER = MapSerializer(String.serializer(), String.serializer())
        private val SOURCE_ORDER: Map<String, List<String>> = mapOf(
            "power" to listOf(SensorRole.POWER_METER, SensorRole.CONTROLLABLE),
            "cadence" to listOf(SensorRole.CONTROLLABLE, SensorRole.SPEED_CADENCE_SENSOR, SensorRole.POWER_METER, SensorRole.FOOT_POD),
            "speed" to listOf(SensorRole.CONTROLLABLE, SensorRole.SPEED_CADENCE_SENSOR, SensorRole.FOOT_POD),
            "heartRate" to listOf(SensorRole.HEART_RATE_MONITOR),
        ).mapValues { (_, roles) -> roles.map { it.identifier } }
        const val SAVED_SENSORS_KV_KEY: String = "daft.devices.saved.v1"
        const val AUTO_RECONNECT_KV_KEY: String = "daft.devices.autoReconnect"
        const val POWER_MATCH_KV_KEY: String = PowerMatchPrefs.KV_KEY
        const val SPIN_DOWN_KV_KEY: String = "daft.devices.spindown.v1"
        const val SPIN_DOWN_TRAINERS_KV_KEY: String = "daft.devices.spinDownTrainers.v1"
        private val SPIN_DOWNS_SERIALIZER = MapSerializer(String.serializer(), StoredSpinDown.serializer())

        private fun formatOneDecimal(v: Double): String {
            val scaled = (v * 10.0).roundToInt()
            val sign = if (scaled < 0) "-" else ""
            val a = abs(scaled)
            return "$sign${a / 10}.${a % 10}"
        }
    }
}
