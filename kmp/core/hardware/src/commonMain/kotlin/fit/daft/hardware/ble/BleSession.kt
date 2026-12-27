package fit.daft.hardware.ble

import fit.daft.domain.math.jsRoundInt
import fit.daft.hardware.gatt.BatteryCodec
import fit.daft.hardware.gatt.CoreTempCodec
import fit.daft.hardware.gatt.CscDecoder
import fit.daft.hardware.gatt.CyclingPowerDecoder
import fit.daft.hardware.gatt.FecCodec
import fit.daft.hardware.gatt.FtmsCodec
import fit.daft.hardware.gatt.HeartRateCodec
import fit.daft.hardware.gatt.MoxyCodec
import fit.daft.hardware.gatt.OpenBikeControlCodec
import fit.daft.hardware.gatt.RscCodec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.max

sealed class SensorEvent {
    abstract val identifier: String

    data class StatusChanged(override val identifier: String, val status: ConnectionStatus) : SensorEvent()
    data class Lost(override val identifier: String) : SensorEvent()
    data class NameResolved(override val identifier: String, val name: String) : SensorEvent()
    data class Connected(override val identifier: String, val deviceId: String, val name: String) : SensorEvent()
    data class ReconnectResult(override val identifier: String, val ok: Boolean) : SensorEvent()
    data class Power(override val identifier: String, val watts: Int, val isPrimary: Boolean) : SensorEvent()
    data class Cadence(override val identifier: String, val rpm: Int, val isPrimary: Boolean) : SensorEvent()
    data class Speed(override val identifier: String, val mps: Double, val isPrimary: Boolean) : SensorEvent()
    data class HeartRate(override val identifier: String, val bpm: Int, val isPrimary: Boolean) : SensorEvent()
    data class RrIntervals(override val identifier: String, val intervalsSec: List<Double>) : SensorEvent()
    data class Metric(override val identifier: String, val name: String, val value: Double, val isPrimary: Boolean) : SensorEvent()
    data class Battery(override val identifier: String, val percent: Int) : SensorEvent()
    data class ObcButtons(
        override val identifier: String,
        val messages: List<OpenBikeControlCodec.ObcButtonMessage>,
    ) : SensorEvent()
    data class SpinDownStatus(
        override val identifier: String,
        val statusCode: Int,
        val targetSpeedLowKmh: Double? = null,
        val targetSpeedHighKmh: Double? = null,
    ) : SensorEvent()
}

/**
 * Pure-Kotlin port of `src/ble/session.js` running cleanly over [BleTransport].
 *
 * Preserves:
 * - Service discovery priority: FTMS -> FE-C -> CPS -> CSC -> RSC -> HRS -> Moxy -> CORE -> OBC -> Battery.
 * - `SensorSources` routing + controllable priority (`ble:controllable` vs `ant:controllable`).
 * - Power Match isolation (`effectiveErgWatts()` adds offset without mutating `powerTarget`).
 * - `releaseTrainer()` with level-road fallback on ride stop/disconnect.
 * - `controlPermissionLost` regain with `REGAIN_PAUSE_MS = 5000`.
 * - Unexpected dropout auto-reconnect backoff + `RequestControl` re-acquisition on reconnect.
 */
class BleSession(
    val role: SensorRole,
    private val transport: BleTransport,
    private val scope: CoroutineScope,
    private val sources: SensorSources = SensorSources(),
    private val log: BleLog = BleLog(),
    private val reconnectDelaysMs: List<Long> = DEFAULT_RECONNECT_DELAYS_MS,
    private val lostAfterMs: Long = LOST_AFTER_MS,
    private val controlTimeoutMs: Long = TrainerControl.CONTROL_TIMEOUT_MS,
    private val nowMs: () -> Long = { 0L },
) {
    val identifier: String = role.identifier
    val controllable: Boolean = role == SensorRole.CONTROLLABLE

    private val _status = MutableStateFlow(ConnectionStatus.DISCONNECTED)
    val status: StateFlow<ConnectionStatus> = _status.asStateFlow()

    private val _events = MutableSharedFlow<SensorEvent>(extraBufferCapacity = 128)
    val events: SharedFlow<SensorEvent> = _events.asSharedFlow()

    private val cpsDecoder = CyclingPowerDecoder()
    private val cscDecoder = CscDecoder()

    private var connection: BleConnection? = null
    private var deviceId: String? = null
    private var deviceName: String? = null
    private var observeJobs = ArrayList<Job>()
    private var stateJob: Job? = null
    private var reconnectJob: Job? = null
    private var token: Int = 0
    private var userDisconnected = false
    private var settingUp = false
    private var recovering = false

    private var control: TrainerControl? = null
    private var controlIsFtms = false
    private var regainedAtMs = Long.MIN_VALUE / 2

    private var supportedPowerRange: FtmsCodec.NumericRange? = null
    private var supportedResistanceRange: FtmsCodec.NumericRange? = null
    private var supportedSpeedRange: FtmsCodec.NumericRange? = null
    private var supportedInclinationRange: FtmsCodec.NumericRange? = null
    private var isTreadmill = false

    var mode: ControlMode = ControlMode.ERG
        private set
    var powerTarget: Double = 0.0
        private set
    private var powerMatchOffset: Double = 0.0
    private var powerMatchActive: Boolean = false
    var resistanceTarget: Double = 0.0
        private set
    var slopeTarget: Double = 0.0
        private set
    var speedTarget: Double = 0.0
        private set
    var inclineTarget: Double = 0.0
        private set
    private var released: Boolean = false

    /** The belt has moved for [BELT_SETTLE_MS]: only then may a workout set its speed. The app never starts a belt. */
    private var beltReady = false
    private var beltJob: Job? = null

    /** The run is paused: the belt keeps the speed the runner gave it. */
    private var beltHeld = false

    val connectedDeviceId: String? get() = deviceId
    val connectedDeviceName: String? get() = deviceName
    val isTreadmillMode: Boolean get() = isTreadmill

    private fun emit(event: SensorEvent) {
        _events.tryEmit(event)
    }

    private fun setStatus(next: ConnectionStatus) {
        _status.value = next
        emit(SensorEvent.StatusChanged(identifier, next))
    }

    private fun emitPower(watts: Double) {
        if (!watts.isFinite()) return
        val clean = jsRoundInt(watts).coerceIn(0, 2500)
        emit(SensorEvent.Power(identifier, clean, sources.isSource("power", identifier)))
    }

    private fun emitCadence(rpm: Double) {
        if (!rpm.isFinite()) return
        val clean = jsRoundInt(rpm).coerceIn(0, 255)
        emit(SensorEvent.Cadence(identifier, clean, sources.isSource("cadence", identifier)))
    }

    private fun emitSpeed(mps: Double) {
        if (!mps.isFinite()) return
        val clean = mps.coerceIn(0.0, 120.0)
        emit(SensorEvent.Speed(identifier, clean, sources.isSource("speed", identifier)))
    }

    private fun emitHeartRate(bpm: Int, rrIntervals: List<Double> = emptyList()) {
        val isPrimary = sources.isSource("heartRate", identifier)
        if (bpm > 0) {
            emit(SensorEvent.HeartRate(identifier, bpm.coerceIn(0, 255), isPrimary))
        }
        if (rrIntervals.isNotEmpty() && isPrimary) {
            emit(SensorEvent.RrIntervals(identifier, rrIntervals))
        }
    }

    private fun emitMetric(name: String, value: Double) {
        if (!value.isFinite()) return
        emit(SensorEvent.Metric(identifier, name, value, sources.isSource(name, identifier)))
    }

    fun canControlTrainer(): Boolean {
        if (!controllable || _status.value != ConnectionStatus.CONNECTED) return false
        if (control == null) return false
        return sources.isSource("control", identifier) || !sources.isSource("control", SensorRole.ANT_CONTROLLABLE_ID)
    }

    /**
     * Computes ERG watts sent to the trainer without ever mutating [powerTarget].
     */
    fun effectiveErgWatts(): Int {
        val base = if (powerTarget.isFinite() && powerTarget > 0.0) powerTarget else 0.0
        if (base <= 0.0) return 0
        val offset = if (powerMatchActive && powerMatchOffset.isFinite()) powerMatchOffset else 0.0
        return max(0, jsRoundInt(base + offset))
    }

    fun setControlMode(next: ControlMode) {
        mode = next
        if (next != ControlMode.ERG) {
            powerMatchOffset = 0.0
            powerMatchActive = false
        }
        released = false
        scope.launch { applyCurrentControlTarget() }
    }

    fun setPowerTarget(watts: Double) {
        powerTarget = if (watts.isFinite()) watts else 0.0
        if (mode == ControlMode.ERG) {
            if (powerTarget > 0.0) released = false
            if (!released) scope.launch { applyCurrentControlTarget() }
        }
    }

    fun updatePowerMatchOffset(offset: Double, active: Boolean) {
        powerMatchOffset = if (offset.isFinite()) offset else 0.0
        powerMatchActive = active
        if (mode == ControlMode.ERG && !released) {
            scope.launch { applyCurrentControlTarget() }
        }
    }

    fun setResistanceTarget(percent: Double) {
        resistanceTarget = if (percent.isFinite()) percent else 0.0
        if (mode == ControlMode.RESISTANCE) {
            if (resistanceTarget != 0.0) released = false
            if (!released) scope.launch { applyCurrentControlTarget() }
        }
    }

    fun setSlopeTarget(grade: Double) {
        slopeTarget = if (grade.isFinite()) grade else 0.0
        if (mode == ControlMode.SIM) {
            if (slopeTarget != 0.0) released = false
            if (!released) scope.launch { applyCurrentControlTarget() }
        }
    }

    fun setTreadmillTargets(speedMps: Double, inclinePercent: Double) {
        speedTarget = if (speedMps.isFinite() && speedMps > 0.0) speedMps else 0.0
        inclineTarget = if (inclinePercent.isFinite()) inclinePercent else 0.0
        if (isTreadmill && speedTarget > 0.0) {
            released = false
            scope.launch { applyCurrentControlTarget() }
        }
    }

    /** Holds the workout's speeds back while the run is paused, and gives the current one again after it. */
    fun holdTreadmill(held: Boolean) {
        if (beltHeld == held) return
        beltHeld = held
        if (!held && isTreadmill) scope.launch { applyCurrentControlTarget() }
    }

    private fun onBeltSpeed(mps: Double) {
        if (mps < BELT_MOVES_MPS) {
            beltJob?.cancel()
            beltJob = null
            beltReady = false
        } else if (beltJob == null) {
            beltJob = scope.launch {
                delay(BELT_SETTLE_MS)
                beltReady = true
                applyCurrentControlTarget()
            }
        }
    }

    suspend fun onRideStopped(): Boolean {
        released = true
        if (isTreadmill) speedTarget = 0.0
        return releaseTrainer()
    }

    suspend fun releaseTrainer(): Boolean {
        val ch = control ?: return false
        if (!canControlTrainer() || isTreadmill) return false
        val cmd = if (controlIsFtms) {
            TrainerControl.Command(
                bytes = FtmsCodec.encodeResistancePercent(0.0, supportedResistanceRange),
                what = "Release resistance",
                fallback = TrainerControl.Command(
                    bytes = FtmsCodec.encodeIndoorBikeSimulation(grade = 0.0),
                    what = "Release: level road",
                ),
            )
        } else {
            TrainerControl.Command(bytes = FecCodec.encodeFecBasicResistance(0.0), what = "Release resistance")
        }
        return ch.target(cmd)
    }

    suspend fun applyCurrentControlTarget(): Boolean {
        val ch = control ?: return false
        if (!canControlTrainer()) return false
        if (isTreadmill) {
            if (released || beltHeld || !beltReady || !(speedTarget > 0.0)) return false
            ch.target(
                TrainerControl.Command(
                    bytes = FtmsCodec.encodeTargetSpeed(speedTarget, supportedSpeedRange),
                    what = "Speed ${jsRoundInt(speedTarget * 36.0) / 10.0} km/h",
                ),
            )
            return ch.target(
                TrainerControl.Command(
                    bytes = FtmsCodec.encodeTargetInclination(inclineTarget, supportedInclinationRange),
                    what = "Incline ${jsRoundInt(inclineTarget * 10.0) / 10.0} %",
                ),
            )
        }
        if (released) return releaseTrainer()
        return when (mode) {
            ControlMode.RESISTANCE -> {
                val bytes = if (controlIsFtms) {
                    FtmsCodec.encodeResistancePercent(resistanceTarget, supportedResistanceRange)
                } else {
                    FecCodec.encodeFecBasicResistance(resistanceTarget)
                }
                ch.target(TrainerControl.Command(bytes, "Resistance ${jsRoundInt(resistanceTarget)} %"))
            }
            ControlMode.SIM -> {
                val bytes = if (controlIsFtms) {
                    FtmsCodec.encodeIndoorBikeSimulation(grade = slopeTarget, windSpeed = 0.0, crr = 0.004, cw = 0.51)
                } else {
                    FecCodec.encodeFecTrackResistance(grade = slopeTarget, crr = 0.004)
                }
                ch.target(TrainerControl.Command(bytes, "Slope ${jsRoundInt(slopeTarget * 10.0) / 10.0} %"))
            }
            ControlMode.ERG -> {
                val watts = effectiveErgWatts()
                val bytes = if (controlIsFtms) {
                    FtmsCodec.encodeTargetPower(watts.toDouble(), supportedPowerRange)
                } else {
                    FecCodec.encodeFecTargetPower(watts.toDouble())
                }
                ch.target(TrainerControl.Command(bytes, "ERG $watts W"))
            }
        }
    }

    val supportsFtmsControl: Boolean
        get() = controlIsFtms && canControlTrainer() && !isTreadmill

    suspend fun resetTrainer(): Boolean {
        val ch = control ?: return false
        if (!controlIsFtms || !canControlTrainer() || isTreadmill) return false
        log.add(identifier, "control", "Reset trainer (FTMS)")
        return ch.again(listOf(FtmsCodec.encodeRequestControl(), FtmsCodec.encodeReset(), FtmsCodec.encodeRequestControl()))
    }

    suspend fun startSpinDown(): Boolean {
        val ch = control ?: return false
        if (!controlIsFtms || !canControlTrainer() || isTreadmill) return false
        log.add(identifier, "control", "Start spin-down (FTMS)")
        return ch.request(FtmsCodec.encodeSpinDownControl(start = true))
    }

    suspend fun cancelSpinDown(): Boolean {
        val ch = control ?: return false
        if (!controlIsFtms || !canControlTrainer() || isTreadmill) return false
        log.add(identifier, "control", "Cancel spin-down (FTMS)")
        return ch.request(FtmsCodec.encodeSpinDownControl(start = false))
    }

    private fun clearListeners() {
        for (job in observeJobs) job.cancel()
        observeJobs.clear()
        control?.close()
        control = null
        controlIsFtms = false
        supportedPowerRange = null
        supportedResistanceRange = null
        supportedSpeedRange = null
        supportedInclinationRange = null
        cpsDecoder.reset()
        cscDecoder.reset()
    }

    private fun observeChar(
        conn: BleConnection,
        serviceUuid: String,
        charUuid: String,
        onValue: (ByteArray) -> Unit,
    ) {
        val job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            conn.observe(serviceUuid, charUuid).collect { bytes ->
                log.packet(identifier, charUuid, bytes, "in")
                onValue(bytes)
            }
        }
        observeJobs.add(job)
    }

    private fun findService(services: List<BleDiscoveredService>, uuid: String): BleDiscoveredService? =
        services.firstOrNull { BleUuids.normalizeUuid(it.uuid) == uuid }

    private fun hasChar(service: BleDiscoveredService?, uuid: String): Boolean =
        service?.characteristics?.any { BleUuids.normalizeUuid(it.uuid) == uuid } == true

    private suspend fun readOrNull(conn: BleConnection, serviceUuid: String, charUuid: String): ByteArray? =
        runCatching { conn.read(serviceUuid, charUuid) }.getOrNull()

    private suspend fun setupServices(conn: BleConnection, activeToken: Int): String {
        clearListeners()
        val services = conn.discoverServices()
        if (activeToken != token) throw IllegalStateException("Connection cancelled")

        var resolvedName = conn.deviceName?.trim().orEmpty()
        if (resolvedName.isEmpty()) {
            val gap = findService(services, BleUuids.Services.genericAccess)
            if (hasChar(gap, BleUuids.Characteristics.deviceName)) {
                val raw = readOrNull(conn, BleUuids.Services.genericAccess, BleUuids.Characteristics.deviceName)
                if (raw != null) {
                    resolvedName = raw.decodeToString().trimEnd('\u0000').trim()
                }
            }
        }
        if (resolvedName.isEmpty()) resolvedName = "Bluetooth Sensor"

        var hasFtmsTelemetry = false
        var hasCpsTelemetry = false
        isTreadmill = false
        beltJob?.cancel()
        beltJob = null
        beltReady = false
        val found = ArrayList<String>()

        // 1. FTMS (0x1826)
        val ftms = findService(services, BleUuids.Services.fitnessMachine)
        if (ftms != null) {
            if (hasChar(ftms, BleUuids.Characteristics.supportedPowerRange)) {
                readOrNull(conn, BleUuids.Services.fitnessMachine, BleUuids.Characteristics.supportedPowerRange)
                    ?.let { supportedPowerRange = FtmsCodec.decodeSupportedPowerRange(it) }
            }
            if (hasChar(ftms, BleUuids.Characteristics.supportedResistanceLevelRange)) {
                readOrNull(conn, BleUuids.Services.fitnessMachine, BleUuids.Characteristics.supportedResistanceLevelRange)
                    ?.let { supportedResistanceRange = FtmsCodec.decodeSupportedResistanceRange(it) }
            }
            val hasBike = hasChar(ftms, BleUuids.Characteristics.indoorBikeData)
            val hasTm = !hasBike && hasChar(ftms, BleUuids.Characteristics.treadmillData)
            found.add(if (hasTm) "FTMS treadmill" else "FTMS")
            isTreadmill = hasTm

            if (hasTm) {
                hasFtmsTelemetry = true
                if (hasChar(ftms, BleUuids.Characteristics.supportedSpeedRange)) {
                    readOrNull(conn, BleUuids.Services.fitnessMachine, BleUuids.Characteristics.supportedSpeedRange)
                        ?.let { supportedSpeedRange = FtmsCodec.decodeSupportedSpeedRange(it) }
                }
                if (hasChar(ftms, BleUuids.Characteristics.supportedInclinationRange)) {
                    readOrNull(conn, BleUuids.Services.fitnessMachine, BleUuids.Characteristics.supportedInclinationRange)
                        ?.let { supportedInclinationRange = FtmsCodec.decodeSupportedInclinationRange(it) }
                }
                observeChar(conn, BleUuids.Services.fitnessMachine, BleUuids.Characteristics.treadmillData) { raw ->
                    val d = FtmsCodec.decodeTreadmillData(raw)
                    d.speed?.let {
                        onBeltSpeed(it)
                        emitSpeed(it)
                    }
                    d.inclination?.let { emitMetric("incline", it) }
                    d.power?.let { emitPower(it.toDouble()) }
                    d.heartRate?.takeIf { it > 0 }?.let { emitHeartRate(it) }
                }
            }
            if (hasBike) {
                hasFtmsTelemetry = true
                observeChar(conn, BleUuids.Services.fitnessMachine, BleUuids.Characteristics.indoorBikeData) { raw ->
                    val d = FtmsCodec.decodeIndoorBikeData(raw)
                    d.power?.let { emitPower(it.toDouble()) }
                    d.cadence?.let(::emitCadence)
                    d.speed?.let(::emitSpeed)
                    d.heartRate?.takeIf { it > 0 }?.let { emitHeartRate(it) }
                }
            }
            if (controllable && hasChar(ftms, BleUuids.Characteristics.fitnessMachineControlPoint)) {
                val ch = TrainerControl(
                    scope = scope,
                    replies = true,
                    timeoutMs = controlTimeoutMs,
                    log = { k, t -> log.add(identifier, k, if (k == "control") "$t (FTMS)" else t) },
                    write = { bytes ->
                        log.packet(identifier, BleUuids.Characteristics.fitnessMachineControlPoint, bytes, "out")
                        conn.write(
                            BleUuids.Services.fitnessMachine,
                            BleUuids.Characteristics.fitnessMachineControlPoint,
                            bytes,
                            BleWriteType.WITH_RESPONSE,
                        )
                    },
                )
                control = ch
                controlIsFtms = true
                observeChar(conn, BleUuids.Services.fitnessMachine, BleUuids.Characteristics.fitnessMachineControlPoint) { raw ->
                    val reply = FtmsCodec.decodeControlPointResponse(raw) ?: return@observeChar
                    ch.onReply(reply)
                    if (reply.ok && reply.requestOpCode == FtmsCodec.OpCode.REQUEST_CONTROL) {
                        log.add(identifier, "reply", "Trainer gave control")
                    }
                    if (reply.requestOpCode == FtmsCodec.OpCode.SPIN_DOWN_CONTROL) {
                        if (reply.ok) {
                            emit(
                                SensorEvent.SpinDownStatus(
                                    identifier = identifier,
                                    statusCode = 0x01,
                                    targetSpeedLowKmh = reply.spinDownTargetLowKmh,
                                    targetSpeedHighKmh = reply.spinDownTargetHighKmh,
                                ),
                            )
                        } else {
                            emit(SensorEvent.SpinDownStatus(identifier = identifier, statusCode = 0x03))
                        }
                    }
                }
                runCatching {
                    ch.request(FtmsCodec.encodeRequestControl())
                    if (!isTreadmill) ch.request(FtmsCodec.encodeStartOrResume())
                }.onFailure { err ->
                    log.add(identifier, "error", "Request control failed: ${err.message}")
                }

                if (hasChar(ftms, BleUuids.Characteristics.fitnessMachineStatus)) {
                    observeChar(conn, BleUuids.Services.fitnessMachine, BleUuids.Characteristics.fitnessMachineStatus) { raw ->
                        val st = FtmsCodec.decodeFitnessMachineStatus(raw) ?: return@observeChar
                        val sd = st.spinDownStatus
                        if (sd != null) {
                            emit(SensorEvent.SpinDownStatus(identifier = identifier, statusCode = sd))
                        }
                        if (st.controlLost == true) {
                            val now = nowMs()
                            if (now - regainedAtMs < REGAIN_PAUSE_MS) {
                                log.add(identifier, "status", "Trainer took control back again; left until the next target")
                                scope.launch { ch.again(emptyList()) }
                            } else {
                                regainedAtMs = now
                                log.add(identifier, "status", "Trainer took control back; asking again")
                                scope.launch { ch.again(listOf(FtmsCodec.encodeRequestControl()), resend = true) }
                            }
                        }
                    }
                }
            }
        }

        // 2. Tacx FE-C over BLE fallback
        if (ftms == null) {
            val fec = findService(services, BleUuids.Services.fec)
            if (fec != null) {
                found.add("FE-C")
                if (hasChar(fec, BleUuids.Characteristics.fecNotify)) {
                    observeChar(conn, BleUuids.Services.fec, BleUuids.Characteristics.fecNotify) { raw ->
                        val f = FecCodec.decodeFecFrame(raw) ?: return@observeChar
                        f.power?.let { emitPower(it.toDouble()) }
                        f.cadence?.let { emitCadence(it.toDouble()) }
                        f.speed?.let(::emitSpeed)
                        f.heartRate?.takeIf { it > 0 }?.let { emitHeartRate(it) }
                    }
                }
                if (controllable && hasChar(fec, BleUuids.Characteristics.fecWrite)) {
                    val ch = TrainerControl(
                        scope = scope,
                        replies = false,
                        timeoutMs = controlTimeoutMs,
                        log = { k, t -> log.add(identifier, k, if (k == "control") "$t (FE-C)" else t) },
                        write = { bytes ->
                            log.packet(identifier, BleUuids.Characteristics.fecWrite, bytes, "out")
                            conn.write(
                                BleUuids.Services.fec,
                                BleUuids.Characteristics.fecWrite,
                                bytes,
                                BleWriteType.WITHOUT_RESPONSE,
                            )
                        },
                    )
                    control = ch
                    controlIsFtms = false
                }
            }
        }

        // 3. Cycling Power Service (0x1818)
        if (!hasFtmsTelemetry) {
            val cps = findService(services, BleUuids.Services.cyclingPower)
            if (cps != null && hasChar(cps, BleUuids.Characteristics.cyclingPowerMeasurement)) {
                hasCpsTelemetry = true
                found.add("Cycling Power")
                observeChar(conn, BleUuids.Services.cyclingPower, BleUuids.Characteristics.cyclingPowerMeasurement) { raw ->
                    val d = cpsDecoder.decode(raw, nowMs()) ?: return@observeChar
                    emitPower(d.power.toDouble())
                    d.cadence?.let { emitCadence(it.toDouble()) }
                    d.speed?.let(::emitSpeed)
                }
            }
        }

        // 4. Cycling Speed & Cadence (0x1816)
        if (!hasFtmsTelemetry && !hasCpsTelemetry) {
            val csc = findService(services, BleUuids.Services.cyclingSpeedCadence)
            if (csc != null && hasChar(csc, BleUuids.Characteristics.cscMeasurement)) {
                found.add("Speed & Cadence")
                observeChar(conn, BleUuids.Services.cyclingSpeedCadence, BleUuids.Characteristics.cscMeasurement) { raw ->
                    val d = cscDecoder.decode(raw, nowMs()) ?: return@observeChar
                    d.cadence?.let { emitCadence(it.toDouble()) }
                    d.speed?.let(::emitSpeed)
                }
            }
        }

        // 4b. Running Speed & Cadence (0x1814)
        if (!hasFtmsTelemetry) {
            val rsc = findService(services, BleUuids.Services.runningSpeedCadence)
            if (rsc != null && hasChar(rsc, BleUuids.Characteristics.rscMeasurement)) {
                found.add("Running Speed & Cadence")
                observeChar(conn, BleUuids.Services.runningSpeedCadence, BleUuids.Characteristics.rscMeasurement) { raw ->
                    val d = RscCodec.decodeRscMeasurement(raw) ?: return@observeChar
                    emitSpeed(d.speed)
                    emitCadence(d.cadence.toDouble())
                    d.strideLength?.let { emitMetric("strideLength", it) }
                }
            }
        }

        // 5. Heart Rate (0x180D)
        val hrs = findService(services, BleUuids.Services.heartRate)
        if (hrs != null && hasChar(hrs, BleUuids.Characteristics.heartRateMeasurement)) {
            found.add("Heart Rate")
            observeChar(conn, BleUuids.Services.heartRate, BleUuids.Characteristics.heartRateMeasurement) { raw ->
                val d = HeartRateCodec.decodeHeartRateMeasurement(raw) ?: return@observeChar
                emitHeartRate(d.heartRate, d.rrIntervals)
            }
        }

        // 6. Moxy SmO2
        val moxy = findService(services, BleUuids.Services.smo2)
        if (moxy != null && hasChar(moxy, BleUuids.Characteristics.smo2Measurement)) {
            found.add("Moxy")
            observeChar(conn, BleUuids.Services.smo2, BleUuids.Characteristics.smo2Measurement) { raw ->
                val d = MoxyCodec.decodeMoxyMeasurement(raw) ?: return@observeChar
                d.smo2?.let { emitMetric("smo2", it) }
                d.thb?.let { emitMetric("thb", it) }
            }
        }

        // 7. CORE Body Temp
        val core = findService(services, BleUuids.Services.coreTemp)
        if (core != null && hasChar(core, BleUuids.Characteristics.coreTempMeasurement)) {
            found.add("CORE")
            observeChar(conn, BleUuids.Services.coreTemp, BleUuids.Characteristics.coreTempMeasurement) { raw ->
                val d = CoreTempCodec.decodeCoreTemperature(raw) ?: return@observeChar
                d.coreBodyTemperature?.let { emitMetric("coreBodyTemperature", it) }
                d.skinTemperature?.let { emitMetric("skinTemperature", it) }
                if (hrs == null) d.heartRate?.let { emitHeartRate(it) }
            }
        }

        // 8. OpenBikeControl
        val obc = findService(services, BleUuids.Services.openBikeControl)
        if (obc != null && hasChar(obc, BleUuids.Characteristics.openBikeControlButtonState)) {
            found.add("OpenBikeControl")
            observeChar(conn, BleUuids.Services.openBikeControl, BleUuids.Characteristics.openBikeControlButtonState) { raw ->
                val msgs = OpenBikeControlCodec.decodeOpenBikeControlButtonState(raw)
                if (msgs.isNotEmpty()) emit(SensorEvent.ObcButtons(identifier, msgs))
            }
        }

        // 9. Battery (0x180F)
        val bat = findService(services, BleUuids.Services.battery)
        if (bat != null && hasChar(bat, BleUuids.Characteristics.batteryLevel)) {
            found.add("Battery")
            readOrNull(conn, BleUuids.Services.battery, BleUuids.Characteristics.batteryLevel)
                ?.let { BatteryCodec.decodeBatteryLevel(it) }
                ?.let { emit(SensorEvent.Battery(identifier, it)) }
            observeChar(conn, BleUuids.Services.battery, BleUuids.Characteristics.batteryLevel) { raw ->
                BatteryCodec.decodeBatteryLevel(raw)?.let { emit(SensorEvent.Battery(identifier, it)) }
            }
        }

        log.setName(identifier, resolvedName)
        log.add(identifier, "services", if (found.isNotEmpty()) "Services: ${found.joinToString(", ")}" else "No known services found")
        return resolvedName
    }

    private fun watchConnectionState(conn: BleConnection, activeToken: Int) {
        stateJob?.cancel()
        stateJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            conn.state.collect { st ->
                if (activeToken != token || userDisconnected) return@collect
                if (st is BleConnectionState.Disconnected && _status.value == ConnectionStatus.CONNECTED && !settingUp && !recovering) {
                    handleUnexpectedDrop(activeToken)
                }
            }
        }
    }

    private fun handleUnexpectedDrop(activeToken: Int) {
        val targetId = deviceId ?: return
        val knownName = deviceName
        clearListeners()
        recovering = true
        log.add(identifier, "drop", "Connection lost")
        setStatus(ConnectionStatus.CONNECTING)

        val lostTimer = scope.launch {
            if (lostAfterMs > 0L) delay(lostAfterMs)
            if (recovering && activeToken == token) {
                emit(SensorEvent.Lost(identifier))
            }
        }

        reconnectJob?.cancel()
        reconnectJob = scope.launch {
            for ((idx, waitMs) in reconnectDelaysMs.withIndex()) {
                if (waitMs > 0L) delay(waitMs)
                if (activeToken != token || userDisconnected) {
                    lostTimer.cancel()
                    return@launch
                }
                log.add(identifier, "reconnect", "Reconnecting, attempt ${idx + 1} of ${reconnectDelaysMs.size}")
                try {
                    val conn = transport.connect(targetId, knownName)
                    if (activeToken != token || userDisconnected) {
                        lostTimer.cancel()
                        runCatching { conn.disconnect() }
                        return@launch
                    }
                    connection = conn
                    watchConnectionState(conn, activeToken)
                    val resolved = setupServices(conn, activeToken)
                    deviceName = resolved
                    lostTimer.cancel()
                    recovering = false
                    setStatus(ConnectionStatus.CONNECTED)
                    log.add(identifier, "connect", "Reconnected to $resolved")
                    emit(SensorEvent.NameResolved(identifier, resolved))
                    if (controllable) applyCurrentControlTarget()
                    return@launch
                } catch (t: Throwable) {
                    log.add(identifier, "error", "Attempt ${idx + 1} failed: ${t.message}")
                }
            }
            lostTimer.cancel()
            clearListeners()
            recovering = false
            setStatus(ConnectionStatus.DISCONNECTED)
            log.add(identifier, "drop", "Gave up after ${reconnectDelaysMs.size} attempts")
        }
    }

    suspend fun connect(targetDeviceId: String, advertisedName: String? = null, isReconnect: Boolean = false): Boolean {
        if (!transport.isAvailable()) {
            setStatus(ConnectionStatus.DISCONNECTED)
            if (isReconnect) emit(SensorEvent.ReconnectResult(identifier, false))
            return false
        }
        val activeToken = ++token
        userDisconnected = false
        recovering = false
        settingUp = true
        reconnectJob?.cancel()
        stateJob?.cancel()
        clearListeners()
        setStatus(ConnectionStatus.CONNECTING)

        return try {
            val conn = transport.connect(targetDeviceId, advertisedName)
            if (activeToken != token || userDisconnected) {
                runCatching { conn.disconnect() }
                return false
            }
            connection = conn
            deviceId = targetDeviceId
            val resolved = setupServices(conn, activeToken)
            deviceName = resolved
            watchConnectionState(conn, activeToken)
            settingUp = false
            setStatus(ConnectionStatus.CONNECTED)
            log.add(identifier, "connect", "Connected to $resolved")
            emit(SensorEvent.NameResolved(identifier, resolved))
            emit(SensorEvent.Connected(identifier, targetDeviceId, resolved))
            if (isReconnect) emit(SensorEvent.ReconnectResult(identifier, true))
            if (controllable) applyCurrentControlTarget()
            true
        } catch (t: Throwable) {
            if (activeToken == token) {
                settingUp = false
                clearListeners()
                setStatus(ConnectionStatus.DISCONNECTED)
            }
            log.add(identifier, "error", "Connect failed: ${t.message}")
            if (isReconnect) emit(SensorEvent.ReconnectResult(identifier, false))
            false
        }
    }

    suspend fun disconnect() {
        val prev = _status.value
        if (prev != ConnectionStatus.DISCONNECTED) {
            log.add(identifier, "disconnect", "Disconnected in the app")
        }
        userDisconnected = true
        recovering = false
        settingUp = false
        token += 1
        reconnectJob?.cancel()
        stateJob?.cancel()

        val activeCtrl = if (canControlTrainer()) control else null
        if (activeCtrl != null && !isTreadmill) {
            withTimeoutOrNull(GOODBYE_MS) { releaseTrainer() }
        }
        clearListeners()
        val conn = connection
        connection = null
        if (conn != null) {
            runCatching { conn.disconnect() }
        }
        setStatus(ConnectionStatus.DISCONNECTED)
    }

    companion object {
        val DEFAULT_RECONNECT_DELAYS_MS: List<Long> = listOf(300L, 800L, 1800L, 4000L, 8000L, 15000L, 30000L)
        const val LOST_AFTER_MS: Long = 3000L
        const val GOODBYE_MS: Long = 1500L
        const val REGAIN_PAUSE_MS: Long = 5000L
        const val BELT_SETTLE_MS: Long = 5000L
        /** Slower than this (0.36 km/h) the belt stands still. */
        const val BELT_MOVES_MPS: Double = 0.1
    }
}
